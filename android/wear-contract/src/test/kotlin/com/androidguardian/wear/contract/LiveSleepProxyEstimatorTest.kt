package com.androidguardian.wear.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSleepProxyEstimatorTest {

    @Test
    fun insufficientBaselineNeverEmitsDeepSleep() {
        val est = LiveSleepProxyEstimator(
            source = WearSensorSourceKind.STANDARD_SENSORS,
            config = SleepProxyConfig(minBaselineEpochs = 10, minConsecutiveDeepEpochs = 3)
        )
        val t0 = 1_800_000_000_000L
        for (i in 0 until 9) {
            val out = est.processEpoch(
                SleepEpochInput(
                    epochEndEpochMs = t0 + i * 60_000L,
                    motionVar = 0.001,
                    hrBpmSamples = listOf(48.0, 49.0, 48.5)
                )
            )
            assertEquals(
                "Epoch $i must not emit DEEP_SLEEP_LIKELY before min baseline",
                WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE,
                out.state
            )
        }
        assertEquals(9, est.validEpochCount())
    }

    @Test
    fun stillnessAndDepressedHrTransitionsToDeepSleepAndMovementBurstExitsImmediately() {
        val est = LiveSleepProxyEstimator(
            source = WearSensorSourceKind.STANDARD_SENSORS,
            config = SleepProxyConfig(
                minBaselineEpochs = 10,
                minConsecutiveDeepEpochs = 3,
                deepMotionVarThreshold = 0.015,
                exitMotionVarThreshold = 0.04,
                hrDropBelowBaselineBpm = 3.0
            )
        )
        val t0 = 1_800_000_000_000L

        // Establish 10-minute baseline around 64 BPM
        for (i in 0 until 10) {
            val out = est.processEpoch(
                SleepEpochInput(
                    epochEndEpochMs = t0 + i * 60_000L,
                    motionVar = 0.02,
                    hrBpmSamples = listOf(63.0, 64.0, 65.0)
                )
            )
            assertEquals(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE, out.state)
        }

        // 2 consecutive still + low HR epochs (57 BPM vs ~64 baseline) -> still building confirmation
        for (i in 10..11) {
            val out = est.processEpoch(
                SleepEpochInput(
                    epochEndEpochMs = t0 + i * 60_000L,
                    motionVar = 0.003,
                    hrBpmSamples = listOf(56.0, 57.0, 58.0)
                )
            )
            assertEquals(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE, out.state)
        }

        // 3rd consecutive still + low HR epoch -> enters DEEP_SLEEP_LIKELY!
        val deep = est.processEpoch(
            SleepEpochInput(
                epochEndEpochMs = t0 + 12 * 60_000L,
                motionVar = 0.002,
                hrBpmSamples = listOf(56.0, 57.0, 57.0)
            )
        )
        assertEquals(WearSleepProxyState.DEEP_SLEEP_LIKELY, deep.state)
        assertTrue(deep.hrBaselineBpm >= 60.0)

        // Sudden movement burst immediately flips to LIGHT_OR_REM_OR_AWAKE
        val moved = est.processEpoch(
            SleepEpochInput(
                epochEndEpochMs = t0 + 13 * 60_000L,
                motionVar = 0.12,
                hrBpmSamples = listOf(57.0, 58.0)
            )
        )
        assertEquals(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE, moved.state)
    }

    @Test
    fun offBodyOrMissingHrReturnsUnknownAndResetsDeepStreak() {
        val est = LiveSleepProxyEstimator(
            config = SleepProxyConfig(minBaselineEpochs = 4, minConsecutiveDeepEpochs = 2)
        )
        val t0 = 1_800_000_000_000L
        for (i in 0 until 4) {
            est.processEpoch(SleepEpochInput(t0 + i * 60_000L, 0.02, listOf(66.0, 66.0)))
        }
        // 1 deep candidate epoch
        est.processEpoch(SleepEpochInput(t0 + 4 * 60_000L, 0.002, listOf(58.0, 58.0)))
        // Off-body resets streak
        val off = est.processEpoch(
            SleepEpochInput(t0 + 5 * 60_000L, 0.0, listOf(58.0), offBody = true)
        )
        assertEquals(WearSleepProxyState.OFF_BODY_OR_UNKNOWN, off.state)

        // Empty HR samples also returns OFF_BODY_OR_UNKNOWN
        val missingHr = est.processEpoch(
            SleepEpochInput(t0 + 6 * 60_000L, 0.002, emptyList())
        )
        assertEquals(WearSleepProxyState.OFF_BODY_OR_UNKNOWN, missingHr.state)

        // Next single deep candidate epoch should NOT immediately emit DEEP_SLEEP_LIKELY because streak reset
        val after = est.processEpoch(SleepEpochInput(t0 + 7 * 60_000L, 0.002, listOf(58.0, 58.0)))
        assertEquals(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE, after.state)
    }

    @Test
    fun rmssdBonusPathEnablesDeepDetectionWithModerateHrDrop() {
        val est = LiveSleepProxyEstimator(
            source = WearSensorSourceKind.SAMSUNG_SENSOR_SDK,
            config = SleepProxyConfig(
                minBaselineEpochs = 6,
                minConsecutiveDeepEpochs = 2,
                hrDropBelowBaselineBpm = 3.5,
                rmssdBonusHrDropBpm = 1.5,
                highRmssdFloorMs = 45.0,
                rmssdBaselineRatioBonus = 1.10
            )
        )
        val t0 = 1_800_000_000_000L
        // Baseline 6 epochs: HR=62, low RMSSD (~20ms -> ibi alternating 950/970)
        val lowVarIbi = listOf(950.0, 970.0, 950.0, 970.0, 950.0, 970.0)
        for (i in 0 until 6) {
            est.processEpoch(SleepEpochInput(t0 + i * 60_000L, 0.02, listOf(62.0), lowVarIbi))
        }

        // High parasympathetic RMSSD (~70ms -> ibi alternating 960/1030) with only -2.0 BPM HR drop
        val highVarIbi = listOf(960.0, 1030.0, 960.0, 1030.0, 960.0, 1030.0)
        val e1 = est.processEpoch(SleepEpochInput(t0 + 6 * 60_000L, 0.004, listOf(60.0), highVarIbi))
        assertEquals(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE, e1.state)
        assertNotNull(e1.rmssdMs)
        assertTrue(e1.rmssdMs!! >= 60.0)

        val e2 = est.processEpoch(SleepEpochInput(t0 + 7 * 60_000L, 0.003, listOf(60.0), highVarIbi))
        assertEquals(WearSleepProxyState.DEEP_SLEEP_LIKELY, e2.state)
        assertEquals(WearSensorSourceKind.SAMSUNG_SENSOR_SDK, e2.source)
    }

    @Test
    fun wearDataLayerPayloadsRoundTripCleanly() {
        val start = AlarmStartPayload("a1:1234", WearAlarmType.IMPORTANT, 1000L, 300_000L, "Work \"Early\"")
        assertEquals(start, AlarmStartPayload.fromBytes(start.toBytes()))

        val stop = AlarmStopPayload("a1:1234")
        assertEquals(stop, AlarmStopPayload.fromBytes(stop.toBytes()))

        val snooze = AlarmSnoozePayload("a1:1234", 999_000L)
        assertEquals(snooze, AlarmSnoozePayload.fromBytes(snooze.toBytes()))

        val arm = SleepArmPayload("a1:1234", 2_000_000L, 90)
        assertEquals(arm, SleepArmPayload.fromBytes(arm.toBytes()))

        val disarm = SleepDisarmPayload("a1:1234")
        assertEquals(disarm, SleepDisarmPayload.fromBytes(disarm.toBytes()))

        val sample = WearSleepSamplePayload(
            timestampEpochMs = 1_800_000L,
            state = WearSleepProxyState.DEEP_SLEEP_LIKELY,
            motionVar = 0.0045,
            hrBpm = 53.5,
            rmssdMs = 61.2,
            hrBaselineBpm = 61.0,
            source = WearSensorSourceKind.SAMSUNG_SENSOR_SDK
        )
        assertEquals(sample, WearSleepSamplePayload.fromBytes(sample.toBytes()))

        val sampleNoRmssd = sample.copy(rmssdMs = null, source = WearSensorSourceKind.STANDARD_SENSORS)
        val decodedNoRmssd = WearSleepSamplePayload.fromBytes(sampleNoRmssd.toBytes())
        assertEquals(sampleNoRmssd, decodedNoRmssd)
        assertNull(decodedNoRmssd?.rmssdMs)

        val snoozeReq = WatchSnoozeRequestPayload("a1:1234")
        assertEquals(snoozeReq, WatchSnoozeRequestPayload.fromBytes(snoozeReq.toBytes()))

        val status = WatchStatusPayload(
            batteryPercent = 82,
            sensorSource = WearSensorSourceKind.STANDARD_SENSORS,
            companionVersion = "1.0.0-watch",
            lastSampleEpochMs = 1_800_000L,
            armedAlarmInstanceId = "a1:1234"
        )
        assertEquals(status, WatchStatusPayload.fromBytes(status.toBytes()))
    }
}
