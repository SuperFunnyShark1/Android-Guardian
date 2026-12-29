package com.androidguardian

import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.service.YouTubeIdentityParser
import com.androidguardian.ui.screens.formatAiProbabilityPercent
import com.androidguardian.ui.screens.formatHhMmSs
import com.androidguardian.ui.screens.formatMmSs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardianPolicyTest {

    @Test
    fun permanentBlockedPackagesContainsAllFourRequiredApps() {
        val permanent = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES
        assertEquals(4, permanent.size)
        assertTrue(permanent.contains("com.zhiliaoapp.musically"))
        assertTrue(permanent.contains("com.ss.android.ugc.trill"))
        assertTrue(permanent.contains("com.twitter.android"))
        assertTrue(permanent.contains("com.reddit.frontpage"))

        val merged = GuardianStateStore.enforcePermanentPackages(listOf("com.example.custom", "com.twitter.android"))
        assertEquals(5, merged.size)
        assertTrue(merged.containsAll(permanent))
        assertTrue(merged.contains("com.example.custom"))
    }

    @Test
    fun reelsWindowStatusEnforces15CapAnd6HourReset() {
        val t0 = 1_700_000_000L
        var state = GuardianState(
            blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES,
            blockedDomains = emptyList(),
            youtubeGuardEnabled = true,
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = "{}"
        )

        val initial = state.reelsStatusAt(t0)
        assertEquals(0, initial.used)
        assertEquals(15, initial.limit)
        assertNull(initial.windowStartedAtEpochSec)
        assertFalse(initial.limitReached)

        for (i in 1..15) {
            state = state.recordReelWatched(t0 + i * 10L)
        }
        val capped = state.reelsStatusAt(t0 + 200L)
        assertEquals(15, capped.used)
        assertEquals(15, capped.limit)
        assertEquals(t0 + 10L, capped.windowStartedAtEpochSec)
        assertEquals(t0 + 10L + GuardianStateStore.REELS_WINDOW_SECS, capped.resetsAtEpochSec)
        assertTrue(capped.limitReached)

        // Exactly at 6h boundary -> resets
        val reset = state.reelsStatusAt(t0 + 10L + GuardianStateStore.REELS_WINDOW_SECS)
        assertEquals(0, reset.used)
        assertNull(reset.windowStartedAtEpochSec)
        assertFalse(reset.limitReached)
    }

    @Test
    fun extractsYoutubeMediaIdentityWithIdUriTitleAndBrowserHint() {
        // 1. Direct 11-char mediaId
        val idDirect = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.google.android.youtube",
            mediaId = "dQw4w9WgXcQ",
            mediaUri = null,
            title = "Test Video",
            artist = "Test Channel",
            browserHint = null,
            nowMs = 10_000L
        )
        assertNotNull(idDirect)
        assertEquals("dQw4w9WgXcQ", idDirect!!.videoId)
        assertEquals("dQw4w9WgXcQ", idDirect.videoKey)

        // 2. YouTube URL in mediaUri
        val idUri = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.google.android.youtube",
            mediaId = null,
            mediaUri = "https://m.youtube.com/watch?v=abcDEF123_-&t=12s",
            title = "Uri Video",
            artist = "Creator",
            browserHint = null,
            nowMs = 10_000L
        )
        assertNotNull(idUri)
        assertEquals("abcDEF123_-", idUri!!.videoId)

        // 3. Missing mediaId/URI but title + channel present (typical real YouTube MediaMetadata)
        val idTitleOnly = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.google.android.youtube",
            mediaId = null,
            mediaUri = null,
            title = "Linear Algebra Lecture 1",
            artist = "MIT OpenCourseWare",
            browserHint = null,
            nowMs = 10_000L
        )
        assertNotNull(idTitleOnly)
        assertNull(idTitleOnly!!.videoId)
        assertTrue(idTitleOnly.videoKey.startsWith("yt_"))
        assertEquals("Linear Algebra Lecture 1", idTitleOnly.title)

        // 4. Browser hint within 30s
        val browserIdentity = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.android.chrome",
            mediaId = null,
            mediaUri = null,
            title = "Browser Video",
            artist = "YouTube",
            browserHint = BrowserYoutubeHint(
                packageName = "com.android.chrome",
                videoId = "xyz98765432",
                title = null,
                updatedAtMs = 9_000L
            ),
            nowMs = 10_000L
        )
        assertNotNull(browserIdentity)
        assertEquals("xyz98765432", browserIdentity!!.videoId)
    }

    @Test
    fun formatsTimerWithSecondsAndProbability() {
        assertEquals("00:00", formatMmSs(0L))
        assertEquals("01:27", formatMmSs(87L))
        assertEquals("40:00", formatMmSs(2400L))
        assertEquals("5h 58m 33s", formatHhMmSs(5 * 3600L + 58 * 60L + 33L))
        assertEquals("87.3%", formatAiProbabilityPercent(0.8734f))
    }
}
