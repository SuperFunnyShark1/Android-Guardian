package com.androidguardian.alarm.scheduler

import com.androidguardian.alarm.model.AlarmConstants

data class PlannedAlarmReminder(
    val alarmId: String,
    val triggerEpochMs: Long,
    val offsetHours: Int,
    val fireAtEpochMs: Long,
    val dedupKey: String
)

/**
 * Pure JVM-testable planner for pre-alarm notifications at 24h, 12h, 6h, and 2h.
 * - Strictly excludes past offsets (`fireAtEpochMs <= nowEpochMs`).
 * - Deduplicates deterministically by `(alarmId, triggerEpochMs, offsetHours)`.
 */
object AlarmReminderPlanner {

    fun dedupKey(alarmId: String, triggerEpochMs: Long, offsetHours: Int): String =
        "$alarmId:$triggerEpochMs:${offsetHours}h"

    fun lockWindowStartsAtEpochMs(triggerEpochMs: Long): Long =
        (triggerEpochMs - AlarmConstants.CANCEL_LOCK_WINDOW_MS).coerceAtLeast(0L)

    fun planReminders(
        alarmId: String,
        triggerEpochMs: Long,
        nowEpochMs: Long,
        deliveredKeys: Set<String> = emptySet()
    ): List<PlannedAlarmReminder> {
        if (triggerEpochMs <= nowEpochMs) return emptyList()
        return AlarmConstants.REMINDER_OFFSETS_HOURS
            .mapNotNull { offsetHours ->
                val offsetMs = offsetHours.toLong() * 3_600_000L
                val fireAt = triggerEpochMs - offsetMs
                if (fireAt > nowEpochMs) {
                    val key = dedupKey(alarmId, triggerEpochMs, offsetHours)
                    if (key !in deliveredKeys) {
                        PlannedAlarmReminder(
                            alarmId = alarmId,
                            triggerEpochMs = triggerEpochMs,
                            offsetHours = offsetHours,
                            fireAtEpochMs = fireAt,
                            dedupKey = key
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            .sortedBy { it.fireAtEpochMs }
    }
}
