package com.androidguardian

import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.sleep.SleepStageReading
import com.androidguardian.alarm.sleep.SmartWakeCoordinator
import com.androidguardian.alarm.sleep.SmartWakeDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartWakeCoordinatorTest {

    private fun alarm(
        type: AlarmType = AlarmType.DEFAULT,
        watchEnabled: Boolean = true,
        maxWaitMs: Long = GuardianAlarm.defaultMaxDeepSleepWaitMs(type)
    ) = GuardianAlarm(
        id = "alarm_w",
        label = "Morning",
        hour = 7,
        minute = 0,
        enabled = true,
        type = type,
        watchSleepCheckEnabled = watchEnabled,
        maxDeepSleepWaitMs = maxWaitMs
    )

    @Test
    fun wakesImmediatelyWhenWatchMissingNoPermStaleOrLightAtT0() {
        val t0 = 1_800_000_000_000L
        val readings = listOf(
            SleepStageReading.UnknownNoWatch(),
            SleepStageReading.UnknownNoPermission(),
            SleepStageReading.UnknownStaleOrUnsynced(20 * 60_000L, "20m old"),
            SleepStageReading.AwakeOrLightOrRem("LIGHT", t0 - 30_000L, 0.9f, "shealth")
        )
        readings.forEach { reading ->
            val d = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
                alarm = alarm(),
                currentRuntime = null,
                reading = reading,
                nowEpochMs = t0,
                nowElapsedMs = 10_000L,
                bootCount = 1L,
                scheduledTriggerEpochMs = t0,
                resolvedPhotoItemKeys = listOf("toothbrush")
            )
            assertTrue("Expected WakeNow for $reading", d is SmartWakeDecision.WakeNow)
            assertEquals(AlarmRuntimePhase.RINGING, d.updatedRuntime.phase)
        }
    }

    @Test
    fun deepSleepDefersAndRequiresTwoConsecutiveNonDeepReadsToWake() {
        val t0 = 1_800_000_000_000L
        val defaultAlarm = alarm(AlarmType.DEFAULT)

        // T0: Deep sleep -> defer 2m
        val d1 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = defaultAlarm,
            currentRuntime = null,
            reading = SleepStageReading.DeepSleep(t0 - 20_000L, "shealth"),
            nowEpochMs = t0,
            nowElapsedMs = 10_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("toothbrush")
        )
        assertTrue(d1 is SmartWakeDecision.DeferRecheck)
        assertEquals(t0 + AlarmConstants.DEEP_SLEEP_RECHECK_INTERVAL_MS, (d1 as SmartWakeDecision.DeferRecheck).nextCheckEpochMs)
        assertEquals(AlarmRuntimePhase.DEEP_SLEEP_DEFERRED, d1.updatedRuntime.phase)

        // T0 + 2m: 1st light read -> still deferred (1/2)
        val t2m = t0 + 2 * 60_000L
        val d2 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = defaultAlarm,
            currentRuntime = d1.updatedRuntime,
            reading = SleepStageReading.AwakeOrLightOrRem("LIGHT", t2m - 10_000L, 0.9f, "shealth"),
            nowEpochMs = t2m,
            nowElapsedMs = 130_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("toothbrush")
        )
        assertTrue(d2 is SmartWakeDecision.DeferRecheck)
        assertEquals(1, d2.updatedRuntime.consecutiveNonDeepReads)

        // T0 + 4m: brief deep relapse resets consecutive counter to 0
        val t4m = t0 + 4 * 60_000L
        val d3 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = defaultAlarm,
            currentRuntime = d2.updatedRuntime,
            reading = SleepStageReading.DeepSleep(t4m - 10_000L, "shealth"),
            nowEpochMs = t4m,
            nowElapsedMs = 250_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("toothbrush")
        )
        assertTrue(d3 is SmartWakeDecision.DeferRecheck)
        assertEquals(0, d3.updatedRuntime.consecutiveNonDeepReads)

        // T0 + 6m & T0 + 8m: two consecutive light reads -> wakes now!
        val t6m = t0 + 6 * 60_000L
        val d4 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = defaultAlarm,
            currentRuntime = d3.updatedRuntime,
            reading = SleepStageReading.AwakeOrLightOrRem("REM", t6m - 5_000L, 0.9f, "shealth"),
            nowEpochMs = t6m,
            nowElapsedMs = 370_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("toothbrush")
        )
        assertTrue(d4 is SmartWakeDecision.DeferRecheck)
        assertEquals(1, d4.updatedRuntime.consecutiveNonDeepReads)

        val t8m = t0 + 8 * 60_000L
        val d5 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = defaultAlarm,
            currentRuntime = d4.updatedRuntime,
            reading = SleepStageReading.AwakeOrLightOrRem("LIGHT", t8m - 5_000L, 0.9f, "shealth"),
            nowEpochMs = t8m,
            nowElapsedMs = 490_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("toothbrush")
        )
        assertTrue(d5 is SmartWakeDecision.WakeNow)
        assertEquals(AlarmRuntimePhase.RINGING, d5.updatedRuntime.phase)
    }

    @Test
    fun goldenAlarmEnforces10MinuteMinimumDeepSleepDeferralAndSafetyCap() {
        val t0 = 1_800_000_000_000L
        val golden = alarm(AlarmType.IMPORTANT)

        // T0: Deep sleep detected
        var rt = (SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = golden,
            currentRuntime = null,
            reading = SleepStageReading.DeepSleep(t0 - 10_000L, "shealth"),
            nowEpochMs = t0,
            nowElapsedMs = 1_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "bible")
        ) as SmartWakeDecision.DeferRecheck).updatedRuntime

        // Light reads at +2m, +4m, +6m, +8m -> even with 4 consecutive light reads, MUST hold until +10m!
        for (min in listOf(2L, 4L, 6L, 8L)) {
            val t = t0 + min * 60_000L
            val d = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
                alarm = golden,
                currentRuntime = rt,
                reading = SleepStageReading.AwakeOrLightOrRem("LIGHT", t - 5_000L, 0.9f, "shealth"),
                nowEpochMs = t,
                nowElapsedMs = 1_000L + min * 60_000L,
                bootCount = 1L,
                scheduledTriggerEpochMs = t0,
                resolvedPhotoItemKeys = listOf("coffee_machine", "bible")
            )
            assertTrue("Golden alarm must still defer at +${min}m", d is SmartWakeDecision.DeferRecheck)
            rt = d.updatedRuntime
        }

        // At +10m: >=10m satisfied AND >=2 consecutive light reads satisfied -> wakes now!
        val t10 = t0 + 10 * 60_000L
        val wake = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = golden,
            currentRuntime = rt,
            reading = SleepStageReading.AwakeOrLightOrRem("LIGHT", t10 - 5_000L, 0.9f, "shealth"),
            nowEpochMs = t10,
            nowElapsedMs = 601_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "bible")
        )
        assertTrue(wake is SmartWakeDecision.WakeNow)

        // Hard safety cap: even with persistent DeepSleep, hitting maxDeepSleepWaitMs forces WakeNow
        val cappedRt = rt.copy(deepSleepDeferStartedAtMs = t0)
        val tCap = t0 + golden.maxDeepSleepWaitMs
        val capWake = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = golden,
            currentRuntime = cappedRt,
            reading = SleepStageReading.DeepSleep(tCap - 5_000L, "shealth"),
            nowEpochMs = tCap,
            nowElapsedMs = 1_000L + golden.maxDeepSleepWaitMs,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "bible")
        )
        assertTrue(capWake is SmartWakeDecision.WakeNow)
    }
}
