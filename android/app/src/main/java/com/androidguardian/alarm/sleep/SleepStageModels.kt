package com.androidguardian.alarm.sleep

sealed interface SleepStageReading {
    data class UnknownNoWatch(
        val detail: String = "No paired Galaxy Watch detected"
    ) : SleepStageReading

    data class UnknownNoPermission(
        val detail: String = "Health Connect READ_SLEEP permission not granted"
    ) : SleepStageReading

    data class UnknownStaleOrUnsynced(
        val lastSampleAgeMs: Long?,
        val detail: String
    ) : SleepStageReading

    data class AwakeOrLightOrRem(
        val stageName: String,
        val sampleEndEpochMs: Long,
        val confidence: Float,
        val source: String
    ) : SleepStageReading

    data class DeepSleep(
        val sampleEndEpochMs: Long,
        val source: String
    ) : SleepStageReading
}

data class WatchStatus(
    val detected: Boolean,
    val watchName: String? = null,
    val bluetoothPermissionGranted: Boolean = false,
    val companionInstalled: Boolean = false,
    val detail: String = "",
    val companionAppInstalled: Boolean = false,
    val companionReachable: Boolean = false,
    val companionBatteryPercent: Int? = null,
    val companionSensorSource: String? = null,
    val companionLastSampleAgeMs: Long? = null,
    val companionLastSampleState: String? = null
)

interface WatchDetector {
    fun checkWatchStatus(): WatchStatus
}

interface SleepStageProvider {
    suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading
}
