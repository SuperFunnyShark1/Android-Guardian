package com.androidguardian

import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.sleep.CompositeSleepStageProvider
import com.androidguardian.alarm.sleep.SleepStageProvider
import com.androidguardian.alarm.sleep.SleepStageReading
import com.androidguardian.alarm.sleep.SmartWakeCoordinator
import com.androidguardian.alarm.sleep.SmartWakeDecision
import com.androidguardian.alarm.sleep.WatchSnoozeRequestValidator
import com.androidguardian.alarm.sleep.WearCompanionSleepProvider
import com.androidguardian.alarm.sleep.WearCompanionSnapshot
import com.androidguardian.alarm.sleep.WearCompanionStore
import com.androidguardian.wear.contract.WatchStatusPayload
import com.androidguardian.wear.contract.WearSensorSourceKind
import com.androidguardian.wear.contract.WearSleepProxyState
import com.androidguardian.wear.contract.WearSleepSamplePayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WearCompanionIntegrationTest {

    @Test
    fun companionFreshDeepSampleDefersGoldenAlarmFor10MinAndStaleWakesOnSchedule() = runBlocking {
        val t0 = 1_800_000_000_000L
        val goldenAlarm = GuardianAlarm(
            id = "golden_watch",
            label = "Golden Rise",
            hour = 7,
            minute = 0,
            enabled = true,
            type = AlarmType.IMPORTANT,
            watchSleepCheckEnabled = true
        )

        val deepSample = WearSleepSamplePayload(
            timestampEpochMs = t0 - 30_000L,
            state = WearSleepProxyState.DEEP_SLEEP_LIKELY,
            motionVar = 0.003,
            hrBpm = 52.0,
            rmssdMs = 58.0,
            hrBaselineBpm = 60.0,
            source = WearSensorSourceKind.STANDARD_SENSORS
        )
        val deepReading = WearCompanionSleepProvider({ deepSample }).readLatestSleepStage(t0)
        assertTrue(deepReading is SleepStageReading.DeepSleep)

        val d1 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = goldenAlarm,
            currentRuntime = null,
            reading = deepReading,
            nowEpochMs = t0,
            nowElapsedMs = 1_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "toothbrush")
        )
        assertTrue(d1 is SmartWakeDecision.DeferRecheck)

        // At +4m with fresh LIGHT companion sample -> Golden alarm MUST still hold for +10m minimum
        val t4m = t0 + 4L * 60_000L
        val lightSample = deepSample.copy(
            timestampEpochMs = t4m - 15_000L,
            state = WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE,
            hrBpm = 63.0
        )
        val lightReading4m = WearCompanionSleepProvider({ lightSample }).readLatestSleepStage(t4m)
        val d2 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = goldenAlarm,
            currentRuntime = d1.updatedRuntime,
            reading = lightReading4m,
            nowEpochMs = t4m,
            nowElapsedMs = 241_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "toothbrush")
        )
        assertTrue(d2 is SmartWakeDecision.DeferRecheck)

        // At +10m with 2nd consecutive LIGHT companion sample -> wakes cleanly
        val t10m = t0 + AlarmConstants.IMPORTANT_DEEP_SLEEP_EXTRA_MS
        val lightSample10m = lightSample.copy(timestampEpochMs = t10m - 10_000L)
        val lightReading10m = WearCompanionSleepProvider({ lightSample10m }).readLatestSleepStage(t10m)
        val d3 = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = goldenAlarm,
            currentRuntime = d2.updatedRuntime,
            reading = lightReading10m,
            nowEpochMs = t10m,
            nowElapsedMs = 601_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "toothbrush")
        )
        assertTrue(d3 is SmartWakeDecision.WakeNow)

        // Stale sample (>10m old) yields UnknownStaleOrUnsynced -> wakes immediately on schedule
        val staleReading = WearCompanionSleepProvider({
            deepSample.copy(timestampEpochMs = t0 - 15L * 60_000L)
        }).readLatestSleepStage(t0)
        assertTrue(staleReading is SleepStageReading.UnknownStaleOrUnsynced)

        val staleDecision = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = goldenAlarm,
            currentRuntime = null,
            reading = staleReading,
            nowEpochMs = t0,
            nowElapsedMs = 1_000L,
            bootCount = 1L,
            scheduledTriggerEpochMs = t0,
            resolvedPhotoItemKeys = listOf("coffee_machine", "toothbrush")
        )
        assertTrue(staleDecision is SmartWakeDecision.WakeNow)
    }

    @Test
    fun compositeProviderPrefersFreshCompanionAndFallsBackWhenStaleOrOffBody() = runBlocking {
        val t0 = 1_800_000_000_000L
        val fallbackProvider = object : SleepStageProvider {
            override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading =
                SleepStageReading.AwakeOrLightOrRem("FALLBACK_LIGHT", nowEpochMs - 5_000L, 0.8f, "hc")
        }

        val freshCompanion = WearCompanionSleepProvider({
            WearSleepSamplePayload(t0 - 10_000L, WearSleepProxyState.DEEP_SLEEP_LIKELY, 0.002, 51.0, null, 60.0)
        })
        val r1 = CompositeSleepStageProvider(freshCompanion, fallbackProvider).readLatestSleepStage(t0)
        assertTrue(r1 is SleepStageReading.DeepSleep)

        val offBodyCompanion = WearCompanionSleepProvider({
            WearSleepSamplePayload(t0 - 10_000L, WearSleepProxyState.OFF_BODY_OR_UNKNOWN, 0.0, 0.0, null, 60.0)
        })
        val r2 = CompositeSleepStageProvider(offBodyCompanion, fallbackProvider).readLatestSleepStage(t0)
        assertTrue(r2 is SleepStageReading.AwakeOrLightOrRem)
        assertEquals("FALLBACK_LIGHT", (r2 as SleepStageReading.AwakeOrLightOrRem).stageName)
    }

    @Test
    fun watchSnoozeRequestCannotBypassSingleUseSnoozeLimit() {
        val ringingFresh = ActiveAlarmRuntime(
            alarmId = "a1",
            alarmInstanceId = "a1:1800000",
            alarmLabel = "Morning",
            alarmType = AlarmType.DEFAULT,
            scheduledTriggerEpochMs = 1_800_000L,
            phase = AlarmRuntimePhase.RINGING,
            snoozeUsed = false
        )
        assertTrue(WatchSnoozeRequestValidator.shouldAcceptSnooze(ringingFresh, "a1:1800000"))

        // Mismatched instance ID rejected
        assertFalse(WatchSnoozeRequestValidator.shouldAcceptSnooze(ringingFresh, "a1:9999999"))

        // Single-use snooze already consumed -> MUST be rejected!
        val snoozeAlreadyUsed = ringingFresh.copy(snoozeUsed = true)
        assertFalse(WatchSnoozeRequestValidator.shouldAcceptSnooze(snoozeAlreadyUsed, "a1:1800000"))

        // Already inside challenge -> snooze rejected
        val inChallenge = ringingFresh.copy(phase = AlarmRuntimePhase.IN_CHALLENGE_SIMON)
        assertFalse(WatchSnoozeRequestValidator.shouldAcceptSnooze(inChallenge, "a1:1800000"))

        // No active runtime -> rejected
        assertFalse(WatchSnoozeRequestValidator.shouldAcceptSnooze(null, "a1:1800000"))
    }

    @Test
    fun wearCompanionStoreSnapshotJsonRoundTrips() {
        val snap = WearCompanionSnapshot(
            lastSample = WearSleepSamplePayload(
                timestampEpochMs = 1_800_000_000_000L,
                state = WearSleepProxyState.DEEP_SLEEP_LIKELY,
                motionVar = 0.005,
                hrBpm = 54.0,
                rmssdMs = 55.0,
                hrBaselineBpm = 62.0,
                source = WearSensorSourceKind.SAMSUNG_SENSOR_SDK
            ),
            lastStatus = WatchStatusPayload(
                batteryPercent = 76,
                sensorSource = WearSensorSourceKind.SAMSUNG_SENSOR_SDK,
                companionVersion = "1.0.0-watch",
                lastSampleEpochMs = 1_800_000_000_000L,
                armedAlarmInstanceId = "a1:100"
            ),
            lastStatusReceivedAtEpochMs = 1_800_000_005_000L,
            companionInstalled = true,
            companionReachable = true,
            companionNodeName = "Galaxy Watch7"
        )
        val decoded = WearCompanionStore.decodeSnapshot(WearCompanionStore.encodeSnapshot(snap))
        assertEquals(snap, decoded)
    }
}
