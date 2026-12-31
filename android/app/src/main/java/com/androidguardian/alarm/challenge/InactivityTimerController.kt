package com.androidguardian.alarm.challenge

import com.androidguardian.alarm.model.AlarmConstants
import kotlin.math.min

/**
 * Tracks the 5-minute resetting inactivity timer inside active alarm challenges.
 * Uses both wall/effective epoch timestamps and monotonic same-boot elapsedRealtime
 * so neither rolling the clock backward nor process restarts can cheat the timeout.
 */
class InactivityTimerController(
    val timeoutMs: Long = AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS
) {
    var deadlineEpochMs: Long = 0L
        private set
    var deadlineElapsedMs: Long = 0L
        private set
    var bootCount: Long = 0L
        private set
    var lastInteractionEpochMs: Long = 0L
        private set
    var lastInteractionElapsedMs: Long = 0L
        private set

    fun restore(
        deadlineEpochMs: Long,
        deadlineElapsedMs: Long,
        bootCount: Long,
        lastInteractionEpochMs: Long,
        lastInteractionElapsedMs: Long
    ) {
        this.deadlineEpochMs = deadlineEpochMs
        this.deadlineElapsedMs = deadlineElapsedMs
        this.bootCount = bootCount
        this.lastInteractionEpochMs = lastInteractionEpochMs
        this.lastInteractionElapsedMs = lastInteractionElapsedMs
    }

    fun reset(nowEpochMs: Long, nowElapsedMs: Long, bootCount: Long) {
        this.bootCount = bootCount
        this.lastInteractionEpochMs = nowEpochMs
        this.lastInteractionElapsedMs = nowElapsedMs
        this.deadlineEpochMs = nowEpochMs + timeoutMs
        this.deadlineElapsedMs = nowElapsedMs + timeoutMs
    }

    fun onUserInteraction(nowEpochMs: Long, nowElapsedMs: Long, bootCount: Long) {
        reset(nowEpochMs, nowElapsedMs, bootCount)
    }

    fun remainingMs(nowEpochMs: Long, nowElapsedMs: Long, currentBootCount: Long): Long {
        if (deadlineEpochMs <= 0L) return 0L
        val epochRemaining = (deadlineEpochMs - nowEpochMs).coerceAtLeast(0L)
        return if (deadlineElapsedMs > 0L && bootCount == currentBootCount) {
            val elapsedRemaining = (deadlineElapsedMs - nowElapsedMs).coerceAtLeast(0L)
            min(epochRemaining, elapsedRemaining)
        } else {
            epochRemaining
        }
    }

    fun isExpired(nowEpochMs: Long, nowElapsedMs: Long, currentBootCount: Long): Boolean =
        remainingMs(nowEpochMs, nowElapsedMs, currentBootCount) <= 0L
}
