use serde::{Deserialize, Serialize};

pub const ALARM_CANCEL_LOCK_WINDOW_MS: u64 = 20 * 60 * 1_000;
pub const ALARM_CHALLENGE_IDLE_TIMEOUT_MS: u64 = 5 * 60 * 1_000;
pub const ALARM_SNOOZE_DURATION_MS: u64 = 10 * 60 * 1_000;
pub const ALARM_IMPORTANT_DEEP_SLEEP_EXTRA_MS: u64 = 10 * 60 * 1_000;
pub const ALARM_POST_WAKEUP_BLOCK_MS: u64 = 30 * 60 * 1_000;
pub const ALARM_REMINDER_OFFSETS_HOURS: &[u32] = &[24, 12, 6, 2];

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AlarmReminderSlot {
    pub offset_hours: u32,
    pub fire_at_epoch_ms: u64,
}

/// Returns true when alarm edits/cancellation/deletion are locked:
/// either an alarm occurrence is currently active (ringing/challenged/snoozed/deferred)
/// or the next scheduled trigger is strictly less than 20 minutes away.
pub fn is_alarm_modification_locked(
    next_trigger_epoch_ms: u64,
    effective_now_epoch_ms: u64,
    runtime_active: bool,
) -> bool {
    if runtime_active {
        return true;
    }
    if next_trigger_epoch_ms == 0 {
        return false;
    }
    next_trigger_epoch_ms.saturating_sub(effective_now_epoch_ms) < ALARM_CANCEL_LOCK_WINDOW_MS
}

pub fn post_wakeup_block_remaining_ms(
    block_until_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> u64 {
    block_until_epoch_ms.saturating_sub(effective_now_epoch_ms)
}

pub fn is_post_wakeup_block_active(
    block_until_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> bool {
    post_wakeup_block_remaining_ms(block_until_epoch_ms, effective_now_epoch_ms) > 0
}

/// Computes strictly future pre-alarm notification slots for the standard
/// `[24h, 12h, 6h, 2h]` offsets, sorted ascending by fire time.
pub fn compute_future_reminder_slots(
    next_trigger_epoch_ms: u64,
    effective_now_epoch_ms: u64,
) -> Vec<AlarmReminderSlot> {
    if next_trigger_epoch_ms <= effective_now_epoch_ms {
        return Vec::new();
    }
    let mut slots: Vec<AlarmReminderSlot> = ALARM_REMINDER_OFFSETS_HOURS
        .iter()
        .filter_map(|&offset_hours| {
            let offset_ms = (offset_hours as u64).saturating_mul(3_600_000);
            let fire_at_epoch_ms = next_trigger_epoch_ms.checked_sub(offset_ms)?;
            if fire_at_epoch_ms > effective_now_epoch_ms {
                Some(AlarmReminderSlot {
                    offset_hours,
                    fire_at_epoch_ms,
                })
            } else {
                None
            }
        })
        .collect();
    slots.sort_by_key(|s| s.fire_at_epoch_ms);
    slots
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cancel_lock_window_boundary() {
        let trigger = 2_000_000_000_000u64;
        // Exactly 20 minutes remaining -> still unlocked (>= 20 minutes)
        assert!(!is_alarm_modification_locked(
            trigger,
            trigger - ALARM_CANCEL_LOCK_WINDOW_MS,
            false
        ));
        // 19m 59.999s remaining -> locked (< 20 minutes)
        assert!(is_alarm_modification_locked(
            trigger,
            trigger - ALARM_CANCEL_LOCK_WINDOW_MS + 1,
            false
        ));
        // Past trigger -> locked
        assert!(is_alarm_modification_locked(trigger, trigger + 1_000, false));
        // Runtime active even if far away -> locked
        assert!(is_alarm_modification_locked(
            trigger,
            trigger - 3_600_000,
            true
        ));
        // Unscheduled disabled alarm (trigger = 0) with inactive runtime -> unlocked
        assert!(!is_alarm_modification_locked(0, 1_700_000_000_000, false));
    }

    #[test]
    fn post_wakeup_block_remaining_and_active() {
        let until = 1_700_001_800_000u64;
        assert_eq!(post_wakeup_block_remaining_ms(until, until - 500), 500);
        assert!(is_post_wakeup_block_active(until, until - 1));
        assert!(!is_post_wakeup_block_active(until, until));
        assert!(!is_post_wakeup_block_active(until, until + 10_000));
    }

    #[test]
    fn reminder_slots_skip_past_and_sort_ascending() {
        let trigger = 100_000_000_000u64;
        // 30 hours before trigger -> all 4 slots are in the future
        let all_slots = compute_future_reminder_slots(trigger, trigger - 30 * 3_600_000);
        assert_eq!(
            all_slots.iter().map(|s| s.offset_hours).collect::<Vec<_>>(),
            vec![24, 12, 6, 2]
        );
        // 3 hours before trigger -> only 2h slot remains in the future
        let near_slots = compute_future_reminder_slots(trigger, trigger - 3 * 3_600_000);
        assert_eq!(near_slots.len(), 1);
        assert_eq!(near_slots[0].offset_hours, 2);
        assert_eq!(near_slots[0].fire_at_epoch_ms, trigger - 2 * 3_600_000);
        // 2 hours before trigger -> 2h slot is now, not strictly in the future
        assert!(compute_future_reminder_slots(trigger, trigger - 2 * 3_600_000).is_empty());
    }
}
