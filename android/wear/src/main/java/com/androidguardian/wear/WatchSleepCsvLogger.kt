package com.androidguardian.wear

import android.content.Context
import com.androidguardian.wear.contract.WearSleepSamplePayload
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Optional app-private CSV logger for Watch 7 overnight feature calibration against
 * morning Samsung Health SleepSessionRecord stages in Health Connect.
 */
class WatchSleepCsvLogger(context: Context) {
    private val logsDir = File(context.applicationContext.filesDir, "sleep_logs")

    fun appendSample(sample: WearSleepSamplePayload) {
        runCatching {
            logsDir.mkdirs()
            val day = DAY_FMT.format(Instant.ofEpochMilli(sample.timestampEpochMs))
            val file = File(logsDir, "watch_sleep_$day.csv")
            val isNew = !file.exists() || file.length() == 0L
            file.appendText(
                buildString {
                    if (isNew) {
                        appendLine("timestampEpochMs,state,motionVar,hrBpm,rmssdMs,hrBaselineBpm,source")
                    }
                    append(sample.timestampEpochMs).append(',')
                    append(sample.state.name).append(',')
                    append("%.6f".format(sample.motionVar)).append(',')
                    append("%.2f".format(sample.hrBpm)).append(',')
                    append(sample.rmssdMs?.let { "%.2f".format(it) }.orEmpty()).append(',')
                    append("%.2f".format(sample.hrBaselineBpm)).append(',')
                    appendLine(sample.source.name)
                }
            )
        }
    }

    companion object {
        private val DAY_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneId.systemDefault())
    }
}
