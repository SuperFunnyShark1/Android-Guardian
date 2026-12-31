package com.androidguardian.alarm.sleep

/**
 * Clean stub interface for a future lightweight Wear OS Galaxy Watch 7 companion app.
 *
 * When paired with a dedicated Wear OS app reading Samsung Health Sensor SDK / raw HR &
 * accelerometer epochs during sleep, this provider can feed live pre-wake stage estimates
 * over the Wear DataLayer API without waiting for Samsung Health's post-sleep sync.
 */
class WearCompanionSleepProvider : SleepStageProvider {
    override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading =
        SleepStageReading.UnknownStaleOrUnsynced(
            lastSampleAgeMs = null,
            detail = "Wear OS Watch 7 live companion app not installed; falling back to Health Connect."
        )
}
