package com.androidguardian.wear.contract

import kotlin.math.abs
import kotlin.math.sqrt

data class SleepEpochInput(
    val epochEndEpochMs: Long,
    val motionVar: Double,
    val hrBpmSamples: List<Double>,
    val ibiMsSamples: List<Double> = emptyList(),
    val offBody: Boolean = false
)

data class SleepProxyConfig(
    val minBaselineEpochs: Int = 10,
    val maxBaselineHistoryEpochs: Int = 90,
    val minConsecutiveDeepEpochs: Int = 3,
    val deepMotionVarThreshold: Double = 0.015,
    val exitMotionVarThreshold: Double = 0.04,
    val hrDropBelowBaselineBpm: Double = 3.0,
    val rmssdBonusHrDropBpm: Double = 1.5,
    val highRmssdFloorMs: Double = 45.0,
    val rmssdBaselineRatioBonus: Double = 1.10
)

/**
 * Pure-Kotlin live pre-alarm deep-sleep proxy estimator.
 *
 * Designed to run on 1-minute wrist sensor epochs during the armed pre-alarm window
 * (e.g. 90 minutes before alarm). Conservative by design:
 * - Never emits [WearSleepProxyState.DEEP_SLEEP_LIKELY] until enough valid baseline epochs exist.
 * - Requires sustained stillness + depressed HR relative to session baseline (+ optional RMSSD
 *   parasympathetic bonus) across consecutive epochs before entering deep sleep.
 * - Immediately exits to [WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE] on movement bursts or HR rise.
 * - Emits [WearSleepProxyState.OFF_BODY_OR_UNKNOWN] on off-body or missing HR so the phone never
 *   falsely blocks wake-up.
 */
class LiveSleepProxyEstimator(
    private val source: WearSensorSourceKind = WearSensorSourceKind.STANDARD_SENSORS,
    private val config: SleepProxyConfig = SleepProxyConfig()
) {
    private val hrHistory = ArrayDeque<Double>()
    private val rmssdHistory = ArrayDeque<Double>()
    private var consecutiveDeepEpochs: Int = 0
    private var lastKnownBaselineBpm: Double = 0.0

    fun reset() {
        hrHistory.clear()
        rmssdHistory.clear()
        consecutiveDeepEpochs = 0
        lastKnownBaselineBpm = 0.0
    }

    fun validEpochCount(): Int = hrHistory.size

    fun currentBaselineHrBpm(): Double = lastKnownBaselineBpm

    fun processEpoch(input: SleepEpochInput): WearSleepSamplePayload {
        val validHrs = input.hrBpmSamples.filter { it.isFinite() && it in 30.0..220.0 }
        val rmssdMs = computeRmssdMs(input.ibiMsSamples)

        if (input.offBody || validHrs.isEmpty() || !input.motionVar.isFinite() || input.motionVar < 0.0) {
            consecutiveDeepEpochs = 0
            return WearSleepSamplePayload(
                timestampEpochMs = input.epochEndEpochMs,
                state = WearSleepProxyState.OFF_BODY_OR_UNKNOWN,
                motionVar = if (input.motionVar.isFinite() && input.motionVar >= 0.0) input.motionVar else 0.0,
                hrBpm = 0.0,
                rmssdMs = rmssdMs,
                hrBaselineBpm = lastKnownBaselineBpm,
                source = source
            )
        }

        val medianHr = median(validHrs)
        if (hrHistory.size >= config.maxBaselineHistoryEpochs) {
            hrHistory.removeFirst()
        }
        hrHistory.addLast(medianHr)
        val baselineHr = median(hrHistory.toList())
        lastKnownBaselineBpm = baselineHr

        var baselineRmssd: Double? = null
        if (rmssdMs != null) {
            if (rmssdHistory.size >= config.maxBaselineHistoryEpochs) {
                rmssdHistory.removeFirst()
            }
            rmssdHistory.addLast(rmssdMs)
            baselineRmssd = median(rmssdHistory.toList())
        }

        // Do not emit DEEP_SLEEP_LIKELY until minimum session baseline is established
        if (hrHistory.size < config.minBaselineEpochs) {
            consecutiveDeepEpochs = 0
            return WearSleepSamplePayload(
                timestampEpochMs = input.epochEndEpochMs,
                state = WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE,
                motionVar = input.motionVar,
                hrBpm = medianHr,
                rmssdMs = rmssdMs,
                hrBaselineBpm = baselineHr,
                source = source
            )
        }

        // Immediate exit on movement burst or HR above baseline
        if (input.motionVar > config.exitMotionVarThreshold || medianHr > baselineHr) {
            consecutiveDeepEpochs = 0
            return WearSleepSamplePayload(
                timestampEpochMs = input.epochEndEpochMs,
                state = WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE,
                motionVar = input.motionVar,
                hrBpm = medianHr,
                rmssdMs = rmssdMs,
                hrBaselineBpm = baselineHr,
                source = source
            )
        }

        val rmssdBonusActive = rmssdMs != null && (
            rmssdMs >= config.highRmssdFloorMs &&
                (baselineRmssd == null || rmssdMs >= baselineRmssd * config.rmssdBaselineRatioBonus)
            )
        val requiredHrDrop = if (rmssdBonusActive) {
            config.rmssdBonusHrDropBpm
        } else {
            config.hrDropBelowBaselineBpm
        }

        val isStill = input.motionVar <= config.deepMotionVarThreshold
        val isDepressedHr = medianHr <= (baselineHr - requiredHrDrop)

        val state = if (isStill && isDepressedHr) {
            consecutiveDeepEpochs++
            if (consecutiveDeepEpochs >= config.minConsecutiveDeepEpochs) {
                WearSleepProxyState.DEEP_SLEEP_LIKELY
            } else {
                WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE
            }
        } else {
            consecutiveDeepEpochs = 0
            WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE
        }

        return WearSleepSamplePayload(
            timestampEpochMs = input.epochEndEpochMs,
            state = state,
            motionVar = input.motionVar,
            hrBpm = medianHr,
            rmssdMs = rmssdMs,
            hrBaselineBpm = baselineHr,
            source = source
        )
    }

    companion object {
        fun computeRmssdMs(ibiMsSamples: List<Double>): Double? {
            val clean = ibiMsSamples.filter { it.isFinite() && it in 300.0..2000.0 }
            if (clean.size < 4) return null
            var sumSq = 0.0
            var count = 0
            for (i in 1 until clean.size) {
                val diff = clean[i] - clean[i - 1]
                // Reject physiologically implausible single-beat artifact jumps (>250ms)
                if (abs(diff) <= 250.0) {
                    sumSq += diff * diff
                    count++
                }
            }
            if (count < 3) return null
            return sqrt(sumSq / count.toDouble())
        }

        fun computeMotionVariance(magnitudes: List<Double>): Double {
            val clean = magnitudes.filter { it.isFinite() }
            if (clean.size < 2) return 0.0
            val mean = clean.sum() / clean.size.toDouble()
            var sumSq = 0.0
            for (v in clean) {
                val d = v - mean
                sumSq += d * d
            }
            return sumSq / clean.size.toDouble()
        }

        private fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) {
                sorted[mid]
            } else {
                (sorted[mid - 1] + sorted[mid]) / 2.0
            }
        }
    }
}
