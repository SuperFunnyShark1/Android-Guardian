package com.androidguardian

import com.androidguardian.alarm.scheduler.AlarmReminderPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmReminderPlannerTest {

    @Test
    fun plansAll4ExactOffsetsInChronologicalOrder() {
        val triggerMs = 1_800_000_000_000L
        val nowMs = triggerMs - 30L * 3_600_000L
        val planned = AlarmReminderPlanner.planReminders("alarm_1", triggerMs, nowMs)
        assertEquals(listOf(24, 12, 6, 2), planned.map { it.offsetHours })
        assertEquals(triggerMs - 24L * 3_600_000L, planned[0].fireAtEpochMs)
        assertEquals(triggerMs - 2L * 3_600_000L, planned[3].fireAtEpochMs)
    }

    @Test
    fun skipsPastOffsetsAndDeduplicatesDeliveredKeys() {
        val triggerMs = 1_800_000_000_000L
        // 3 hours before alarm -> only 2h reminder is still in the future
        val threeHoursOut = triggerMs - 3L * 3_600_000L
        val planned3h = AlarmReminderPlanner.planReminders("alarm_1", triggerMs, threeHoursOut)
        assertEquals(listOf(2), planned3h.map { it.offsetHours })

        // 90 minutes before alarm -> none left
        val ninetyMinOut = triggerMs - 90L * 60_000L
        assertTrue(AlarmReminderPlanner.planReminders("alarm_1", triggerMs, ninetyMinOut).isEmpty())

        // Deduplication skips already delivered 12h key
        val delivered = setOf(AlarmReminderPlanner.dedupKey("alarm_1", triggerMs, 12))
        val plannedWithDedup = AlarmReminderPlanner.planReminders(
            alarmId = "alarm_1",
            triggerEpochMs = triggerMs,
            nowEpochMs = triggerMs - 25L * 3_600_000L,
            deliveredKeys = delivered
        )
        assertEquals(listOf(24, 6, 2), plannedWithDedup.map { it.offsetHours })
    }
}
