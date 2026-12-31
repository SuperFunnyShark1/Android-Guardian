package com.androidguardian.ui.screens

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

private val ALARMY_DAY_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)

internal fun formatAlarmyCountdown(nextTriggerEpochMs: Long, nowEpochMs: Long): String {
    val diffMs = (nextTriggerEpochMs - nowEpochMs).coerceAtLeast(0L)
    val totalMins = diffMs / 60_000L
    if (totalMins < 1L) return "Ring in less than 1 min"
    val days = totalMins / (24L * 60L)
    val remAfterDays = totalMins % (24L * 60L)
    val hrs = remAfterDays / 60L
    val mins = remAfterDays % 60L
    return when {
        days > 0L && hrs > 0L -> "Ring in $days d $hrs hr"
        days > 0L -> "Ring in $days d"
        hrs > 0L && mins > 0L -> "Ring in $hrs hr $mins min"
        hrs > 0L -> "Ring in $hrs hr"
        else -> "Ring in $mins min"
    }
}

internal fun formatAlarmyDayContext(
    triggerEpochMs: Long,
    nowEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String = runCatching {
    val nowDate = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
    val trigDate = Instant.ofEpochMilli(triggerEpochMs).atZone(zoneId).toLocalDate()
    when {
        trigDate == nowDate -> "Today"
        trigDate == nowDate.plusDays(1) -> "Tomorrow"
        else -> ALARMY_DAY_FMT.format(trigDate)
    }
}.getOrDefault("Scheduled")
