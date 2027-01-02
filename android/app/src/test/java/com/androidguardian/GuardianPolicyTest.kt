package com.androidguardian

import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.data.PrivateDnsFilterMode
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
    fun permanentBlockedPackagesContainsAllRequiredApps() {
        val permanent = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES
        assertEquals(14, permanent.size)
        assertTrue(permanent.contains("com.zhiliaoapp.musically"))
        assertTrue(permanent.contains("com.ss.android.ugc.trill"))
        assertTrue(permanent.contains("com.twitter.android"))
        assertTrue(permanent.contains("com.reddit.frontpage"))
        assertTrue(permanent.contains("com.ninegag.android.app"))
        assertTrue(permanent.contains("com.patreon.android"))
        assertTrue(permanent.contains("com.tumblr"))
        assertTrue(permanent.contains("xyz.blueskyweb.app"))
        assertTrue(permanent.contains("jp.pxv.android"))
        assertTrue(permanent.contains("com.deviantart.android.damobile"))
        assertTrue(permanent.contains("com.imgur.mobile"))
        assertTrue(permanent.contains("mobi.ifunny"))
        assertTrue(permanent.contains("com.vkontakte.android"))
        assertTrue(permanent.contains("com.fetlife"))

        val merged = GuardianStateStore.enforcePermanentPackages(listOf("com.example.custom", "com.twitter.android"))
        assertEquals(15, merged.size)
        assertTrue(merged.containsAll(permanent))
        assertTrue(merged.contains("com.example.custom"))
    }

    @Test
    fun telegramIsBlockedByDefaultAndRemovableOutsidePermanentList() {
        assertTrue("org.telegram.messenger" in GuardianStateStore.DEFAULT_REMOVABLE_BLOCKED_PACKAGES)
        assertFalse("org.telegram.messenger" in GuardianStateStore.PERMANENT_BLOCKED_PACKAGES)

        val initial = GuardianStateStore.initialBlockedPackages()
        assertTrue("org.telegram.messenger" in initial)
        assertTrue(initial.containsAll(GuardianStateStore.PERMANENT_BLOCKED_PACKAGES))

        // After user removes Telegram via challenge, enforcePermanentPackages must NOT re-add it
        val afterRemoval = GuardianStateStore.enforcePermanentPackages(
            initial.filterNot { it == "org.telegram.messenger" }
        )
        assertFalse("org.telegram.messenger" in afterRemoval)
        assertTrue(afterRemoval.containsAll(GuardianStateStore.PERMANENT_BLOCKED_PACKAGES))
    }

    @Test
    fun reelsWindowStatusEnforces22CapAnd6HourReset() {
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
        assertEquals(22, initial.limit)
        assertNull(initial.windowStartedAtEpochSec)
        assertFalse(initial.limitReached)

        for (i in 1..22) {
            state = state.recordReelWatched(t0 + i * 10L)
        }
        val capped = state.reelsStatusAt(t0 + 500L)
        assertEquals(22, capped.used)
        assertEquals(22, capped.limit)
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

    @Test
    fun youtubeTitleKeyIgnoresStagedArtistUpdates() {
        val stage1 = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.google.android.youtube",
            mediaId = null,
            mediaUri = null,
            title = "How Neural Nets Work",
            artist = "",
            browserHint = null,
            nowMs = 10_000L
        )
        val stage2 = YouTubeIdentityParser.extractYouTubeMediaIdentity(
            packageName = "com.google.android.youtube",
            mediaId = null,
            mediaUri = null,
            title = "  How  Neural Nets Work ",
            artist = "3Blue1Brown",
            browserHint = null,
            nowMs = 10_300L
        )
        assertNotNull(stage1)
        assertNotNull(stage2)
        assertEquals(stage1!!.videoKey, stage2!!.videoKey)
    }

    @Test
    fun evalHistoryDeduplicatesDuplicateYoutubeVerdictsAndEmergencySkips() {
        // 1. Staged text_only -> text+vis collapses into one richer text+vis entry
        val textOnly = EvalLogEntry(
            videoId = "yt_abc123",
            title = "Sample Entertainment Video",
            channelName = "",
            block = true,
            reason = "OnnxModel(text_only,prob=0.987)",
            score = 0.987f,
            timestampEpochSec = 1_000L,
            source = "YouTube"
        )
        val textPlusVis = EvalLogEntry(
            videoId = "dQw4w9WgXcQ",
            title = "Sample Entertainment Video",
            channelName = "Creator",
            block = true,
            reason = "OnnxModel(text+vis,prob=0.986)",
            score = 0.986f,
            timestampEpochSec = 1_002L,
            source = "YouTube"
        )
        var history = GuardianRepository.mergeEvalHistory(emptyList(), textOnly)
        history = GuardianRepository.mergeEvalHistory(history, textPlusVis)
        assertEquals(1, history.size)
        assertEquals("dQw4w9WgXcQ", history[0].videoId)
        assertEquals("OnnxModel(text+vis,prob=0.986)", history[0].reason)
        assertEquals("Creator", history[0].channelName)

        // 2. Duplicate emergency-word verdict (e.g. seizure) collapses into one entry
        val seizure1 = EvalLogEntry(
            videoId = "yt_seiz01",
            title = "Seizure First Aid Guide",
            channelName = "",
            block = false,
            reason = "HardAllowlist",
            score = 0.0f,
            timestampEpochSec = 2_000L,
            source = "YouTube"
        )
        val seizure2 = seizure1.copy(
            channelName = "Medical Aid",
            timestampEpochSec = 2_005L
        )
        history = GuardianRepository.mergeEvalHistory(history, seizure1)
        history = GuardianRepository.mergeEvalHistory(history, seizure2)
        assertEquals(2, history.size)
        assertEquals("Seizure First Aid Guide", history[0].title)
        assertEquals("Medical Aid", history[0].channelName)

        // 3. Re-watching the same video after >120s creates a separate history entry
        val rewatch = textPlusVis.copy(timestampEpochSec = 1_500L)
        history = GuardianRepository.mergeEvalHistory(history, rewatch)
        assertEquals(3, history.size)
    }

    @Test
    fun adultFilterLabelDoesNotContainWordPorn() {
        assertEquals("Adult Filter", PrivateDnsFilterMode.ADULT.label)
        assertFalse(PrivateDnsFilterMode.ADULT.label.contains("porn", ignoreCase = true))
    }
}
