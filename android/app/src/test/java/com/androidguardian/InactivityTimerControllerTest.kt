package com.androidguardian

import com.androidguardian.alarm.challenge.InactivityTimerController
import com.androidguardian.alarm.model.AlarmConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InactivityTimerControllerTest {

    @Test
    fun resetsToFiveMinutesOnEveryInteractionAndResistsClockRollback() {
        val timer = InactivityTimerController()
        val t0 = 1_800_000_000_000L
        timer.reset(nowEpochMs = t0, nowElapsedMs = 10_000L, bootCount = 2L)

        assertEquals(AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS, timer.remainingMs(t0, 10_000L, 2L))
        assertFalse(timer.isExpired(t0, 10_000L, 2L))

        // After 4 minutes of idle -> 1 minute remaining
        val t4m = t0 + 4 * 60_000L
        assertEquals(60_000L, timer.remainingMs(t4m, 10_000L + 4 * 60_000L, 2L))
        assertFalse(timer.isExpired(t4m, 10_000L + 4 * 60_000L, 2L))

        // Tap interaction at 4m -> resets straight back to 5:00
        timer.onUserInteraction(nowEpochMs = t4m, nowElapsedMs = 10_000L + 4 * 60_000L, bootCount = 2L)
        assertEquals(AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS, timer.remainingMs(t4m, 10_000L + 4 * 60_000L, 2L))

        // Rolling device wall clock backward cannot extend monotonic elapsed timer
        val rolledBackEpoch = t4m - 3_600_000L
        val real5mLaterElapsed = 10_000L + 4 * 60_000L + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS
        assertTrue(timer.isExpired(rolledBackEpoch, real5mLaterElapsed, 2L))
    }
}
