package com.androidguardian.service

import com.androidguardian.youtube.InnerTubeClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Layer 5 Anti-Clock-Tamper guard:
 * Anchors UTC epoch seconds against monotonic `elapsedRealtimeMs` (and optional HTTPS Date header),
 * clamping forward local wall-clock jumps (> 300s) so setting device time ahead cannot reset budgets.
 */
class NetClockGuard(
    private val maxForwardDriftSecs: Long = 300L
) {
    private val lock = Any()
    private var anchorUtcSec: Long? = null
    private var anchorElapsedMs: Long? = null

    @Volatile
    var clockTamperDetected: Boolean = false
        private set

    fun seedFromSystem(wallClockSec: Long, elapsedRealtimeMs: Long) {
        synchronized(lock) {
            if (anchorUtcSec == null) {
                anchorUtcSec = wallClockSec
                anchorElapsedMs = elapsedRealtimeMs
            }
        }
    }

    fun updateNetAnchor(netUtcSec: Long, elapsedRealtimeMs: Long) {
        synchronized(lock) {
            anchorUtcSec = netUtcSec
            anchorElapsedMs = elapsedRealtimeMs
            clockTamperDetected = false
        }
    }

    fun effectiveNowSec(wallClockSec: Long, elapsedRealtimeMs: Long): Long {
        synchronized(lock) {
            val baseUtc = anchorUtcSec
            val baseElapsed = anchorElapsedMs
            if (baseUtc == null || baseElapsed == null) {
                anchorUtcSec = wallClockSec
                anchorElapsedMs = elapsedRealtimeMs
                return wallClockSec
            }
            val elapsedDeltaSecs = ((elapsedRealtimeMs - baseElapsed).coerceAtLeast(0L)) / 1000L
            val expectedUtc = baseUtc + elapsedDeltaSecs

            if (wallClockSec > expectedUtc + maxForwardDriftSecs) {
                clockTamperDetected = true
                return expectedUtc
            }
            if (wallClockSec < expectedUtc - maxForwardDriftSecs) {
                clockTamperDetected = true
                return expectedUtc
            }
            clockTamperDetected = false
            return wallClockSec
        }
    }

    companion object {
        private val httpClient: OkHttpClient by lazy {
            InnerTubeClient.sharedHttpClient.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
        }

        fun fetchHttpsDateEpochSec(): Long? =
            runCatching {
                val req = Request.Builder()
                    .url("https://www.google.com/generate_204")
                    .head()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val dateHeader = resp.header("Date") ?: return@use null
                    ZonedDateTime.parse(dateHeader, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toEpochSecond()
                }
            }.getOrNull()
    }
}
