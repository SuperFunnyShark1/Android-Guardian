package com.androidguardian.alarm.data

import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.GuardianAlarm
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.min

data class AlarmLockStatus(
    val isLocked: Boolean,
    val remainingUntilTriggerMs: Long?,
    val lockStartsAtEpochMs: Long?,
    val reason: String?
)

sealed interface AlarmMutationCheck {
    data object Allowed : AlarmMutationCheck
    data class Denied(val reason: String) : AlarmMutationCheck
}

object AlarmLockPolicy {

    /**
     * Computes the next scheduled occurrence in epoch milliseconds strictly after [nowEpochMs],
     * supporting both one-shot (`repeatDays` empty) and ISO weekday recurring alarms (`1..7`).
     */
    fun computeNextTriggerEpochMs(
        hour: Int,
        minute: Int,
        repeatDays: Set<Int>,
        nowEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zoneId)
        val baseDate: LocalDate = nowZdt.toLocalDate()
        val targetTime = LocalTime.of(safeHour, safeMinute)

        if (repeatDays.isEmpty()) {
            var candidate = ZonedDateTime.of(baseDate, targetTime, zoneId)
            if (candidate.toInstant().toEpochMilli() <= nowEpochMs) {
                candidate = candidate.plusDays(1)
            }
            return candidate.toInstant().toEpochMilli()
        }

        val validDays = repeatDays.filter { it in 1..7 }.toSet()
        if (validDays.isEmpty()) {
            var candidate = ZonedDateTime.of(baseDate, targetTime, zoneId)
            if (candidate.toInstant().toEpochMilli() <= nowEpochMs) {
                candidate = candidate.plusDays(1)
            }
            return candidate.toInstant().toEpochMilli()
        }

        for (dayOffset in 0L..7L) {
            val d = baseDate.plusDays(dayOffset)
            if (d.dayOfWeek.value in validDays) {
                val candidate = ZonedDateTime.of(d, targetTime, zoneId)
                val millis = candidate.toInstant().toEpochMilli()
                if (millis > nowEpochMs) {
                    return millis
                }
            }
        }
        return ZonedDateTime.of(baseDate.plusDays(7), targetTime, zoneId).toInstant().toEpochMilli()
    }

    /**
     * Computes an anti-tamper current epoch time in ms combining NetClockGuard's effective clock
     * and monotonic same-boot elapsedRealtime delta from the persisted anchor.
     */
    fun computeTrustedEpochMs(
        effectiveNowEpochMs: Long,
        rawWallClockMs: Long,
        elapsedRealtimeMs: Long,
        currentBootCount: Long,
        monotonicAnchorEpochMs: Long,
        monotonicAnchorElapsedMs: Long,
        monotonicAnchorBootCount: Long
    ): Long {
        if (monotonicAnchorEpochMs > 0L &&
            monotonicAnchorBootCount == currentBootCount &&
            elapsedRealtimeMs >= monotonicAnchorElapsedMs
        ) {
            val monotonicExpectedMs = monotonicAnchorEpochMs + (elapsedRealtimeMs - monotonicAnchorElapsedMs)
            // Guard against wall-clock rollback: never allow effective time to move backward below monotonic progress.
            return max(effectiveNowEpochMs, monotonicExpectedMs)
        }
        return max(effectiveNowEpochMs, rawWallClockMs.coerceAtMost(effectiveNowEpochMs + 300_000L))
    }

    fun evaluateLockStatus(
        alarm: GuardianAlarm,
        activeRuntime: ActiveAlarmRuntime?,
        effectiveNowEpochMs: Long,
        rawWallClockMs: Long,
        elapsedRealtimeMs: Long,
        currentBootCount: Long,
        monotonicAnchorEpochMs: Long,
        monotonicAnchorElapsedMs: Long,
        monotonicAnchorBootCount: Long
    ): AlarmLockStatus {
        val runtimeMatches = activeRuntime != null &&
            activeRuntime.isActive() &&
            activeRuntime.alarmId == alarm.id
        if (runtimeMatches) {
            return AlarmLockStatus(
                isLocked = true,
                remainingUntilTriggerMs = 0L,
                lockStartsAtEpochMs = activeRuntime!!.scheduledTriggerEpochMs - AlarmConstants.CANCEL_LOCK_WINDOW_MS,
                reason = "Locked — alarm active (${activeRuntime.phase.name.lowercase().replace('_', ' ')})"
            )
        }

        if (!alarm.enabled) {
            return AlarmLockStatus(
                isLocked = false,
                remainingUntilTriggerMs = null,
                lockStartsAtEpochMs = null,
                reason = null
            )
        }

        val triggerMs = alarm.nextTriggerEpochMs ?: return AlarmLockStatus(
            isLocked = false,
            remainingUntilTriggerMs = null,
            lockStartsAtEpochMs = null,
            reason = null
        )

        val trustedNowMs = computeTrustedEpochMs(
            effectiveNowEpochMs = effectiveNowEpochMs,
            rawWallClockMs = rawWallClockMs,
            elapsedRealtimeMs = elapsedRealtimeMs,
            currentBootCount = currentBootCount,
            monotonicAnchorEpochMs = monotonicAnchorEpochMs,
            monotonicAnchorElapsedMs = monotonicAnchorElapsedMs,
            monotonicAnchorBootCount = monotonicAnchorBootCount
        )

        val effectiveRemMs = triggerMs - effectiveNowEpochMs
        val trustedRemMs = triggerMs - trustedNowMs
        val remainingMs = min(effectiveRemMs, trustedRemMs).coerceAtLeast(0L)
        val lockStartsAt = (triggerMs - AlarmConstants.CANCEL_LOCK_WINDOW_MS).coerceAtLeast(0L)

        return if (remainingMs < AlarmConstants.CANCEL_LOCK_WINDOW_MS) {
            AlarmLockStatus(
                isLocked = true,
                remainingUntilTriggerMs = remainingMs,
                lockStartsAtEpochMs = lockStartsAt,
                reason = "Locked — <20m to alarm"
            )
        } else {
            AlarmLockStatus(
                isLocked = false,
                remainingUntilTriggerMs = remainingMs,
                lockStartsAtEpochMs = lockStartsAt,
                reason = null
            )
        }
    }

    /**
     * Enforces the 20-minute pre-alarm lock rule for toggle, edit, and delete operations.
     */
    fun canMutateAlarm(
        existing: GuardianAlarm,
        proposed: GuardianAlarm?, // null = delete
        activeRuntime: ActiveAlarmRuntime?,
        effectiveNowEpochMs: Long,
        rawWallClockMs: Long,
        elapsedRealtimeMs: Long,
        currentBootCount: Long,
        monotonicAnchorEpochMs: Long,
        monotonicAnchorElapsedMs: Long,
        monotonicAnchorBootCount: Long
    ): AlarmMutationCheck {
        val status = evaluateLockStatus(
            alarm = existing,
            activeRuntime = activeRuntime,
            effectiveNowEpochMs = effectiveNowEpochMs,
            rawWallClockMs = rawWallClockMs,
            elapsedRealtimeMs = elapsedRealtimeMs,
            currentBootCount = currentBootCount,
            monotonicAnchorEpochMs = monotonicAnchorEpochMs,
            monotonicAnchorElapsedMs = monotonicAnchorElapsedMs,
            monotonicAnchorBootCount = monotonicAnchorBootCount
        )
        if (!status.isLocked) {
            return AlarmMutationCheck.Allowed
        }
        if (proposed == null) {
            return AlarmMutationCheck.Denied(status.reason ?: "Alarm locked within 20m window — cannot delete")
        }
        if (!proposed.enabled) {
            return AlarmMutationCheck.Denied(status.reason ?: "Alarm locked within 20m window — cannot disable")
        }
        return AlarmMutationCheck.Denied(
            status.reason ?: "Alarm locked within 20m window — edits disabled"
        )
    }
}
