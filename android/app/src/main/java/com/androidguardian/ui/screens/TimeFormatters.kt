package com.androidguardian.ui.screens

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun formatMmSs(totalSecs: Long): String {
    val safe = totalSecs.coerceAtLeast(0L)
    val mins = safe / 60L
    val secs = safe % 60L
    return "%02d:%02d".format(mins, secs)
}

internal fun formatHhMmSs(totalSecs: Long): String {
    val safe = totalSecs.coerceAtLeast(0L)
    val hrs = safe / 3600L
    val mins = (safe % 3600L) / 60L
    val secs = safe % 60L
    return "${hrs}h %02dm %02ds".format(mins, secs)
}

internal fun formatAiProbabilityPercent(score: Float): String {
    val pct = (score * 100f).coerceIn(0f, 100f)
    return "%.1f%%".format(pct)
}

private val TIME_OF_DAY_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

internal fun formatTimeOfDay(epochSec: Long): String {
    if (epochSec <= 0L) return "--:--:--"
    return runCatching {
        TIME_OF_DAY_FORMATTER.format(Instant.ofEpochSecond(epochSec))
    }.getOrDefault("--:--:--")
}
