package com.androidguardian.alarm.sleep

import com.androidguardian.BuildConfig
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.DebugFakeSleepMode

/**
 * Wraps the production [SleepStageProvider] with a BuildConfig.DEBUG-only simulator
 * so Deep Sleep deferral, 2-consecutive-read confirmation, and the Golden +10m rule
 * can be verified deterministically on the emulator without a physical Galaxy Watch 7.
 */
class DebugFakeSleepStageProvider(
    private val delegate: SleepStageProvider,
    private val store: DirectBootAlarmStore
) : SleepStageProvider {

    override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading {
        if (!BuildConfig.DEBUG) {
            return delegate.readLatestSleepStage(nowEpochMs)
        }
        val snapshot = store.load()
        return when (snapshot.debugFakeSleepMode) {
            DebugFakeSleepMode.OFF -> delegate.readLatestSleepStage(nowEpochMs)
            DebugFakeSleepMode.ALWAYS_DEEP -> SleepStageReading.DeepSleep(
                sampleEndEpochMs = nowEpochMs - 15_000L,
                source = "DebugFakeWatch7"
            )
            DebugFakeSleepMode.DEEP_THEN_LIGHT_AFTER_2 -> {
                val updated = store.mutate { cur ->
                    cur.copy(debugFakeSleepCalls = cur.debugFakeSleepCalls + 1)
                }
                if (updated.debugFakeSleepCalls <= 2) {
                    SleepStageReading.DeepSleep(
                        sampleEndEpochMs = nowEpochMs - 15_000L,
                        source = "DebugFakeWatch7(call=${updated.debugFakeSleepCalls})"
                    )
                } else {
                    SleepStageReading.AwakeOrLightOrRem(
                        stageName = "LIGHT",
                        sampleEndEpochMs = nowEpochMs - 10_000L,
                        confidence = 0.95f,
                        source = "DebugFakeWatch7(call=${updated.debugFakeSleepCalls})"
                    )
                }
            }
            DebugFakeSleepMode.AWAKE -> SleepStageReading.AwakeOrLightOrRem(
                stageName = "AWAKE",
                sampleEndEpochMs = nowEpochMs - 10_000L,
                confidence = 0.98f,
                source = "DebugFakeWatch7"
            )
            DebugFakeSleepMode.STALE -> SleepStageReading.UnknownStaleOrUnsynced(
                lastSampleAgeMs = 25L * 60_000L,
                detail = "Simulated stale Samsung Health sample (25m old)"
            )
        }
    }
}
