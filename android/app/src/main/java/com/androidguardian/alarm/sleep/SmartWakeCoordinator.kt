package com.androidguardian.alarm.sleep

import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm

sealed interface SmartWakeDecision {
    val reason: String
    val updatedRuntime: ActiveAlarmRuntime

    data class WakeNow(
        override val reason: String,
        override val updatedRuntime: ActiveAlarmRuntime
    ) : SmartWakeDecision

    data class DeferRecheck(
        val nextCheckEpochMs: Long,
        override val reason: String,
        override val updatedRuntime: ActiveAlarmRuntime
    ) : SmartWakeDecision
}

/**
 * Pure JVM-testable Smart Wake state machine.
 *
 * Rules:
 * 1. If Watch check is disabled, watch missing, permission missing, or sample stale -> wake immediately.
 * 2. If [SleepStageReading.DeepSleep] is detected -> defer silently and re-check every 2 minutes.
 * 3. Exiting deep sleep requires 2 consecutive non-deep readings before waking.
 * 4. [AlarmType.IMPORTANT] (Golden) alarms enforce at least +10 minutes extra deferral once
 *    deep sleep has been detected before permitting wake-up.
 * 5. Hard safety cap ([GuardianAlarm.maxDeepSleepWaitMs], default 45m Default / 60m Important)
 *    always wakes immediately so the user can never oversleep indefinitely.
 */
object SmartWakeCoordinator {
    const val REQUIRED_EXIT_CONFIRMATION_READS = 2

    fun evaluateAtTriggerOrRecheck(
        alarm: GuardianAlarm,
        currentRuntime: ActiveAlarmRuntime?,
        reading: SleepStageReading,
        nowEpochMs: Long,
        nowElapsedMs: Long,
        bootCount: Long,
        scheduledTriggerEpochMs: Long,
        resolvedPhotoItemKeys: List<String>
    ): SmartWakeDecision {
        val baseRuntime = currentRuntime ?: ActiveAlarmRuntime(
            alarmId = alarm.id,
            alarmInstanceId = "${alarm.id}:$scheduledTriggerEpochMs",
            alarmLabel = alarm.label,
            alarmType = alarm.type,
            scheduledTriggerEpochMs = scheduledTriggerEpochMs,
            phase = AlarmRuntimePhase.RINGING,
            simonConfig = alarm.simonSaysConfig.validated(),
            resolvedPhotoItemKeys = resolvedPhotoItemKeys,
            bootCount = bootCount
        )

        if (!alarm.watchSleepCheckEnabled) {
            val reason = "Watch sleep check disabled — woke on schedule"
            return SmartWakeDecision.WakeNow(
                reason = reason,
                updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
            )
        }

        val deferStartedAtMs = baseRuntime.deepSleepDeferStartedAtMs
        if (deferStartedAtMs != null && (nowEpochMs - deferStartedAtMs) >= alarm.maxDeepSleepWaitMs) {
            val waitedMin = (nowEpochMs - deferStartedAtMs) / 60_000L
            val reason = "Smart Wake safety cap reached (${waitedMin}m/${alarm.maxDeepSleepWaitMs / 60_000L}m) — waking now"
            return SmartWakeDecision.WakeNow(
                reason = reason,
                updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
            )
        }

        return when (reading) {
            is SleepStageReading.UnknownNoWatch -> {
                val reason = "Watch check: ${reading.detail} — woke on schedule"
                SmartWakeDecision.WakeNow(
                    reason = reason,
                    updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
                )
            }
            is SleepStageReading.UnknownNoPermission -> {
                val reason = "Watch check: ${reading.detail} — woke on schedule"
                SmartWakeDecision.WakeNow(
                    reason = reason,
                    updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
                )
            }
            is SleepStageReading.UnknownStaleOrUnsynced -> {
                val reason = "Watch check: unavailable/stale (${reading.detail}) — woke on schedule"
                SmartWakeDecision.WakeNow(
                    reason = reason,
                    updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
                )
            }
            is SleepStageReading.DeepSleep -> {
                val effectiveDeferStart = deferStartedAtMs ?: nowEpochMs
                val firstDeepDetectedAt = baseRuntime.deepSleepFirstDetectedAtMs ?: nowEpochMs
                val reason = "Deep sleep detected (${reading.source}) — deferring wake-up & re-checking in 2m"
                val deferred = baseRuntime.copy(
                    phase = AlarmRuntimePhase.DEEP_SLEEP_DEFERRED,
                    deepSleepDeferStartedAtMs = effectiveDeferStart,
                    deepSleepFirstDetectedAtMs = firstDeepDetectedAt,
                    consecutiveNonDeepReads = 0,
                    lastSleepCheckReason = reason
                )
                SmartWakeDecision.DeferRecheck(
                    nextCheckEpochMs = nowEpochMs + AlarmConstants.DEEP_SLEEP_RECHECK_INTERVAL_MS,
                    reason = reason,
                    updatedRuntime = deferred
                )
            }
            is SleepStageReading.AwakeOrLightOrRem -> {
                if (deferStartedAtMs == null) {
                    val reason = "Watch check: ${reading.stageName} (not deep sleep) — woke on schedule"
                    return SmartWakeDecision.WakeNow(
                        reason = reason,
                        updatedRuntime = wakingRuntime(baseRuntime, nowEpochMs, nowElapsedMs, reason)
                    )
                }

                val newConsecutive = baseRuntime.consecutiveNonDeepReads + 1
                val firstDeep = baseRuntime.deepSleepFirstDetectedAtMs ?: deferStartedAtMs
                val sinceFirstDeepMs = (nowEpochMs - firstDeep).coerceAtLeast(0L)

                if (alarm.type == AlarmType.IMPORTANT &&
                    sinceFirstDeepMs < AlarmConstants.IMPORTANT_DEEP_SLEEP_EXTRA_MS
                ) {
                    val remMin = ((AlarmConstants.IMPORTANT_DEEP_SLEEP_EXTRA_MS - sinceFirstDeepMs + 59_999L) / 60_000L)
                    val reason = "Golden alarm +10m deep-sleep deferral (${remMin}m left; ${reading.stageName} read $newConsecutive)"
                    val deferred = baseRuntime.copy(
                        phase = AlarmRuntimePhase.DEEP_SLEEP_DEFERRED,
                        consecutiveNonDeepReads = newConsecutive,
                        lastSleepCheckReason = reason
                    )
                    return SmartWakeDecision.DeferRecheck(
                        nextCheckEpochMs = nowEpochMs + AlarmConstants.DEEP_SLEEP_RECHECK_INTERVAL_MS,
                        reason = reason,
                        updatedRuntime = deferred
                    )
                }

                if (newConsecutive < REQUIRED_EXIT_CONFIRMATION_READS) {
                    val reason = "Exited deep sleep (${reading.stageName}) — awaiting 2nd confirmation ($newConsecutive/$REQUIRED_EXIT_CONFIRMATION_READS)"
                    val deferred = baseRuntime.copy(
                        phase = AlarmRuntimePhase.DEEP_SLEEP_DEFERRED,
                        consecutiveNonDeepReads = newConsecutive,
                        lastSleepCheckReason = reason
                    )
                    return SmartWakeDecision.DeferRecheck(
                        nextCheckEpochMs = nowEpochMs + AlarmConstants.DEEP_SLEEP_RECHECK_INTERVAL_MS,
                        reason = reason,
                        updatedRuntime = deferred
                    )
                }

                val reason = "Confirmed exit from deep sleep (${reading.stageName}, $newConsecutive/$REQUIRED_EXIT_CONFIRMATION_READS reads)"
                SmartWakeDecision.WakeNow(
                    reason = reason,
                    updatedRuntime = wakingRuntime(
                        baseRuntime.copy(consecutiveNonDeepReads = newConsecutive),
                        nowEpochMs,
                        nowElapsedMs,
                        reason
                    )
                )
            }
        }
    }

    private fun wakingRuntime(
        base: ActiveAlarmRuntime,
        nowEpochMs: Long,
        nowElapsedMs: Long,
        reason: String
    ): ActiveAlarmRuntime = base.copy(
        phase = AlarmRuntimePhase.RINGING,
        lastInteractionEpochMs = nowEpochMs,
        lastInteractionElapsedMs = nowElapsedMs,
        challengeDeadlineEpochMs = nowEpochMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
        challengeDeadlineElapsedMs = nowElapsedMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
        lastSleepCheckReason = reason,
        timedOutNotice = false
    )
}
