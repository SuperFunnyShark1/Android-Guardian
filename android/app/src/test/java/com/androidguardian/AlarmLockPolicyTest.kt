package com.androidguardian

import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.AlarmMutationCheck
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AlarmLockPolicyTest {

    @Test
    fun computesNextTriggerForOneShotAndRecurringDays() {
        val zone = ZoneId.of("UTC")
        // 2026-12-30 is a Wednesday (DayOfWeek value = 3)
        val nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli()

        // Same day 09:30 -> today 09:30
        val sameDay = AlarmLockPolicy.computeNextTriggerEpochMs(9, 30, emptySet(), nowMs, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 30, 9, 30, 0, 0, zone).toInstant().toEpochMilli(),
            sameDay
        )

        // One-shot earlier time 07:00 -> tomorrow 07:00
        val nextDay = AlarmLockPolicy.computeNextTriggerEpochMs(7, 0, emptySet(), nowMs, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 31, 7, 0, 0, 0, zone).toInstant().toEpochMilli(),
            nextDay
        )

        // Recurring Fridays only (5) -> 2027-01-01 07:00
        val friday = AlarmLockPolicy.computeNextTriggerEpochMs(7, 0, setOf(5), nowMs, zone)
        assertEquals(
            ZonedDateTime.of(2027, 1, 1, 7, 0, 0, 0, zone).toInstant().toEpochMilli(),
            friday
        )
    }

    @Test
    fun enforces20MinuteLockWindowAndBlocksClockRollbackTamper() {
        val triggerMs = 1_800_000_000_000L
        val alarm = GuardianAlarm(
            id = "a1",
            label = "Wake Up",
            hour = 7,
            minute = 0,
            enabled = true,
            type = AlarmType.IMPORTANT,
            nextTriggerEpochMs = triggerMs
        )

        // 25 min before -> unlocked
        val t25m = triggerMs - 25 * 60_000L
        val unlocked = AlarmLockPolicy.evaluateLockStatus(
            alarm = alarm,
            activeRuntime = null,
            effectiveNowEpochMs = t25m,
            rawWallClockMs = t25m,
            elapsedRealtimeMs = 100_000L,
            currentBootCount = 1L,
            monotonicAnchorEpochMs = t25m,
            monotonicAnchorElapsedMs = 100_000L,
            monotonicAnchorBootCount = 1L
        )
        assertFalse(unlocked.isLocked)
        assertTrue(
            AlarmLockPolicy.canMutateAlarm(
                existing = alarm,
                proposed = alarm.copy(enabled = false),
                activeRuntime = null,
                effectiveNowEpochMs = t25m,
                rawWallClockMs = t25m,
                elapsedRealtimeMs = 100_000L,
                currentBootCount = 1L,
                monotonicAnchorEpochMs = t25m,
                monotonicAnchorElapsedMs = 100_000L,
                monotonicAnchorBootCount = 1L
            ) is AlarmMutationCheck.Allowed
        )

        // Exactly 20 min before -> still unlocked (>= 20m)
        val t20m = triggerMs - AlarmConstants.CANCEL_LOCK_WINDOW_MS
        assertFalse(
            AlarmLockPolicy.evaluateLockStatus(
                alarm, null, t20m, t20m, 100_000L, 1L, t20m, 100_000L, 1L
            ).isLocked
        )

        // 19m59s before -> locked (< 20m)
        val t19m = triggerMs - (19 * 60_000L + 59_000L)
        val locked = AlarmLockPolicy.evaluateLockStatus(
            alarm, null, t19m, t19m, 400_000L, 1L, t25m, 100_000L, 1L
        )
        assertTrue(locked.isLocked)

        // Disabling, editing, or deleting is denied when locked
        assertTrue(
            AlarmLockPolicy.canMutateAlarm(
                alarm, alarm.copy(enabled = false), null, t19m, t19m, 400_000L, 1L, t25m, 100_000L, 1L
            ) is AlarmMutationCheck.Denied
        )
        assertTrue(
            AlarmLockPolicy.canMutateAlarm(
                alarm, null, null, t19m, t19m, 400_000L, 1L, t25m, 100_000L, 1L
            ) is AlarmMutationCheck.Denied
        )

        // Anti-clock-tamper: user rolls clock backward 2 hours after anchor, while elapsedRealtime progressed 6 minutes (into lock window!)
        val anchorEpoch = triggerMs - 25 * 60_000L
        val anchorElapsed = 100_000L
        val rolledBackEpoch = anchorEpoch - 2 * 3_600_000L
        val realProgressedElapsed = anchorElapsed + 6 * 60_000L // real remaining is 19m!
        val tamperLocked = AlarmLockPolicy.evaluateLockStatus(
            alarm = alarm,
            activeRuntime = null,
            effectiveNowEpochMs = rolledBackEpoch,
            rawWallClockMs = rolledBackEpoch,
            elapsedRealtimeMs = realProgressedElapsed,
            currentBootCount = 1L,
            monotonicAnchorEpochMs = anchorEpoch,
            monotonicAnchorElapsedMs = anchorElapsed,
            monotonicAnchorBootCount = 1L
        )
        assertTrue("Clock rollback must NOT unlock 20m window", tamperLocked.isLocked)
    }

    @Test
    fun activeRuntimeLocksAlarmEvenOutside20MinuteWindow() {
        val triggerMs = 1_800_000_000_000L
        val alarm = GuardianAlarm(
            id = "a1",
            label = "Golden",
            hour = 7,
            minute = 0,
            enabled = true,
            type = AlarmType.IMPORTANT,
            nextTriggerEpochMs = triggerMs
        )
        val runtime = ActiveAlarmRuntime(
            alarmId = "a1",
            alarmInstanceId = "a1:$triggerMs",
            alarmLabel = "Golden",
            alarmType = AlarmType.IMPORTANT,
            scheduledTriggerEpochMs = triggerMs,
            phase = AlarmRuntimePhase.SNOOZED,
            snoozeUsed = true
        )
        val farEarlier = triggerMs - 2 * 3_600_000L
        val res = AlarmLockPolicy.canMutateAlarm(
            existing = alarm,
            proposed = alarm.copy(enabled = false),
            activeRuntime = runtime,
            effectiveNowEpochMs = farEarlier,
            rawWallClockMs = farEarlier,
            elapsedRealtimeMs = 1_000L,
            currentBootCount = 1L,
            monotonicAnchorEpochMs = farEarlier,
            monotonicAnchorElapsedMs = 1_000L,
            monotonicAnchorBootCount = 1L
        )
        assertTrue(res is AlarmMutationCheck.Denied)
    }
}
