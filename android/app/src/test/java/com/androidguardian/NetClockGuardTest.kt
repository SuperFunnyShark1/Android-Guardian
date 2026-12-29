package com.androidguardian

import com.androidguardian.service.NetClockGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetClockGuardTest {

    @Test
    fun clampsForwardAndBackwardClockTamperingAbove300Seconds() {
        val guard = NetClockGuard(maxForwardDriftSecs = 300L)
        val t0 = 1_700_000_000L
        guard.updateNetAnchor(netUtcSec = t0, elapsedRealtimeMs = 10_000L)

        // Normal 60s advance -> trusted
        assertEquals(t0 + 60L, guard.effectiveNowSec(wallClockSec = t0 + 60L, elapsedRealtimeMs = 70_000L))
        assertFalse(guard.clockTamperDetected)

        // User jumps phone clock forward by 7 hours (25,200s) -> clamped to expectedUtc (t0 + 60s)
        val clampedForward = guard.effectiveNowSec(
            wallClockSec = t0 + 25_200L,
            elapsedRealtimeMs = 70_000L
        )
        assertEquals(t0 + 60L, clampedForward)
        assertTrue(guard.clockTamperDetected)

        // User jumps clock backward by 2 hours -> clamped to expectedUtc
        val clampedBackward = guard.effectiveNowSec(
            wallClockSec = t0 - 7_200L,
            elapsedRealtimeMs = 70_000L
        )
        assertEquals(t0 + 60L, clampedBackward)
        assertTrue(guard.clockTamperDetected)
    }
}
