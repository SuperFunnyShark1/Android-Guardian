package com.androidguardian.alarm.sleep

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.androidguardian.alarm.model.AlarmConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Reads Watch 7 / Samsung Health sleep stages via Jetpack Health Connect (`connect-client:1.1.0`).
 *
 * Honest Samsung Health caveat:
 * Samsung Health normally processes Galaxy Watch 7 sleep stages on the phone after waking up
 * and syncs them to Health Connect with delay. When no fresh (<10 min old) sample exists,
 * this provider explicitly returns [SleepStageReading.UnknownStaleOrUnsynced] and NEVER
 * synthesizes or fakes deep sleep readings.
 */
class HealthConnectSleepStageProvider(
    private val context: Context,
    private val watchDetector: WatchDetector,
    private val maxSampleAgeMs: Long = AlarmConstants.MAX_SLEEP_SAMPLE_AGE_MS
) : SleepStageProvider {

    fun sdkStatus(): Int = runCatching {
        HealthConnectClient.getSdkStatus(context)
    }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)

    fun isAvailable(): Boolean = sdkStatus() == HealthConnectClient.SDK_AVAILABLE

    suspend fun hasReadSleepPermission(): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) return@withContext false
        runCatching {
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            READ_SLEEP_PERMISSION in granted
        }.getOrDefault(false)
    }

    suspend fun hasBackgroundReadPermission(): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) return@withContext false
        runCatching {
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND in granted
        }.getOrDefault(false)
    }

    override suspend fun readLatestSleepStage(nowEpochMs: Long): SleepStageReading =
        withContext(Dispatchers.IO) {
            val watchStatus = watchDetector.checkWatchStatus()
            if (!watchStatus.detected && !watchStatus.companionInstalled) {
                return@withContext SleepStageReading.UnknownNoWatch(watchStatus.detail)
            }

            if (!isAvailable()) {
                return@withContext SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "Health Connect SDK unavailable on this device (status=${sdkStatus()})"
                )
            }

            val client = runCatching { HealthConnectClient.getOrCreate(context) }.getOrNull()
                ?: return@withContext SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "Unable to open Health Connect client"
                )

            val granted = runCatching { client.permissionController.getGrantedPermissions() }
                .getOrDefault(emptySet())
            if (READ_SLEEP_PERMISSION !in granted) {
                return@withContext SleepStageReading.UnknownNoPermission(
                    "Health Connect READ_SLEEP permission is not granted."
                )
            }

            if (!watchStatus.detected) {
                return@withContext SleepStageReading.UnknownNoWatch(watchStatus.detail)
            }

            return@withContext runCatching {
                val start = Instant.ofEpochMilli((nowEpochMs - LOOKBACK_WINDOW_MS).coerceAtLeast(0L))
                val end = Instant.ofEpochMilli(nowEpochMs)
                val response = client.readRecords(
                    ReadRecordsRequest(
                        recordType = SleepSessionRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(start, end)
                    )
                )
                evaluateSleepRecords(
                    records = response.records,
                    nowEpochMs = nowEpochMs,
                    maxSampleAgeMs = maxSampleAgeMs
                )
            }.getOrElse { err ->
                Log.w(TAG, "Failed reading SleepSessionRecord from Health Connect", err)
                SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "Health Connect read failed: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }

    companion object {
        private const val TAG = "HcSleepStageProvider"
        private const val LOOKBACK_WINDOW_MS = 12L * 3_600_000L

        val READ_SLEEP_PERMISSION: String =
            HealthPermission.getReadPermission(SleepSessionRecord::class)

        val SAMSUNG_HEALTH_ORIGINS: Set<String> = setOf(
            "com.sec.android.app.shealth",
            "com.samsung.android.wear.shealth"
        )

        fun evaluateSleepRecords(
            records: List<SleepSessionRecord>,
            nowEpochMs: Long,
            maxSampleAgeMs: Long = AlarmConstants.MAX_SLEEP_SAMPLE_AGE_MS
        ): SleepStageReading {
            if (records.isEmpty()) {
                return SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "No recent Health Connect sleep sessions found (Samsung Health syncs post-wake)."
                )
            }

            val preferredRecords = records.filter { rec ->
                rec.metadata.dataOrigin.packageName in SAMSUNG_HEALTH_ORIGINS
            }.ifEmpty { records }

            val latestRecord = preferredRecords.maxByOrNull { it.endTime.toEpochMilli() }
                ?: return SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = null,
                    detail = "No sleep sessions available"
                )

            val origin = latestRecord.metadata.dataOrigin.packageName
            val latestStage = latestRecord.stages.maxByOrNull { it.endTime.toEpochMilli() }
            val sampleEndMs = (latestStage?.endTime ?: latestRecord.endTime).toEpochMilli()
            val ageMs = nowEpochMs - sampleEndMs

            if (ageMs > maxSampleAgeMs || ageMs < -60_000L) {
                return SleepStageReading.UnknownStaleOrUnsynced(
                    lastSampleAgeMs = ageMs.coerceAtLeast(0L),
                    detail = "Latest sleep sample from $origin is ${ageMs / 60_000L}m old (>10m freshness limit)."
                )
            }

            if (latestStage == null) {
                return SleepStageReading.AwakeOrLightOrRem(
                    stageName = "SLEEPING",
                    sampleEndEpochMs = sampleEndMs,
                    confidence = 0.6f,
                    source = origin
                )
            }

            return if (latestStage.stage == SleepSessionRecord.STAGE_TYPE_DEEP) {
                SleepStageReading.DeepSleep(
                    sampleEndEpochMs = sampleEndMs,
                    source = origin
                )
            } else {
                SleepStageReading.AwakeOrLightOrRem(
                    stageName = stageTypeLabel(latestStage.stage),
                    sampleEndEpochMs = sampleEndMs,
                    confidence = 0.9f,
                    source = origin
                )
            }
        }

        private fun stageTypeLabel(stage: Int): String = when (stage) {
            SleepSessionRecord.STAGE_TYPE_AWAKE -> "AWAKE"
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "OUT_OF_BED"
            SleepSessionRecord.STAGE_TYPE_LIGHT -> "LIGHT"
            SleepSessionRecord.STAGE_TYPE_REM -> "REM"
            SleepSessionRecord.STAGE_TYPE_DEEP -> "DEEP"
            SleepSessionRecord.STAGE_TYPE_SLEEPING -> "SLEEPING"
            else -> "UNKNOWN"
        }
    }
}
