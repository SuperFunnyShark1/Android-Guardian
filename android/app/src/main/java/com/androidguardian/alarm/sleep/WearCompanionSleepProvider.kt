package com.androidguardian.alarm.sleep

import android.content.Context
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.wear.contract.WearSleepProxyState
import com.androidguardian.wear.contract.WearSleepSamplePayload

/**
 * Reads live pre-alarm deep-sleep proxy samples streamed from the Galaxy Watch 7 Wear OS
 * companion (`:wear`) via [PhoneWearListenerService] and persisted in [WearCompanionStore].
 *
 * Strictly conservative: missing, off-body, or stale (>10 min) samples yield
 * [SleepStageReading.UnknownStaleOrUnsynced] so [SmartWakeCoordinator] falls back or wakes
 * on schedule without guessing.
 */
class WearCompanionSleepProvider(
    private val sampleSupplier: () -> WearSleepSamplePayload?,
    private val maxSampleAgeMs: Long = AlarmConstants.MAX_SLEEP_SAMPLE_AGE_MS
) : SleepStageProvider {

    constructor(
        context: Context,
        maxSampleAgeMs: Long = AlarmConstants.MAX_SLEEP_SAMPLE_AGE_MS
    ) : this(
        sampleSupplier = { WearCompanionStore(context).load().lastSample },
        maxSampleAgeMs = maxSampleAgeMs
    )

    override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading =
        evaluateCompanionSample(
            sample = sampleSupplier(),
            nowEpochMs = nowEpochMs,
            maxSampleAgeMs = maxSampleAgeMs
        )

    companion object {
        fun evaluateCompanionSample(
            sample: WearSleepSamplePayload?,
            nowEpochMs: Long,
            maxSampleAgeMs: Long = AlarmConstants.MAX_SLEEP_SAMPLE_AGE_MS
        ): SleepStageReading {
            if (sample == null) {
                return SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "No live Watch 7 companion sleep sample available yet."
                )
            }
            val ageMs = nowEpochMs - sample.timestampEpochMs
            if (ageMs > maxSampleAgeMs || ageMs < -60_000L) {
                return SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = ageMs.coerceAtLeast(0L),
                    detail = "Watch 7 companion sample is ${ageMs / 60_000L}m old (>10m freshness limit)."
                )
            }
            val sourceLabel = "WearCompanion(${sample.source.name})"
            return when (sample.state) {
                WearSleepProxyState.DEEP_SLEEP_LIKELY -> SleepStageReading.DeepSleep(
                    sampleEndEpochMs = sample.timestampEpochMs,
                    source = sourceLabel
                )
                WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE -> SleepStageReading.AwakeOrLightOrRem(
                    stageName = "LIGHT_OR_AWAKE",
                    sampleEndEpochMs = sample.timestampEpochMs,
                    confidence = 0.88f,
                    source = sourceLabel
                )
                WearSleepProxyState.OFF_BODY_OR_UNKNOWN -> SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = ageMs.coerceAtLeast(0L),
                    detail = "Watch 7 companion reports off-body or missing HR."
                )
            }
        }
    }
}

/**
 * Prefers fresh live readings from [primary] ([WearCompanionSleepProvider]) and falls back
 * transparently to [fallback] ([HealthConnectSleepStageProvider]) when no fresh companion
 * reading is present.
 */
class CompositeSleepStageProvider(
    private val primary: SleepStageProvider,
    private val fallback: SleepStageProvider
) : SleepStageProvider {
    override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading {
        val primaryReading = primary.readLatestSleepStage(nowEpochMs)
        return when (primaryReading) {
            is SleepStageReading.DeepSleep,
            is SleepStageReading.AwakeOrLightOrRem -> primaryReading
            else -> fallback.readLatestSleepStage(nowEpochMs)
        }
    }
}
