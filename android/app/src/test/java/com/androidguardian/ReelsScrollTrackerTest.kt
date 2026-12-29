package com.androidguardian

import com.androidguardian.data.GuardianStateStore
import com.androidguardian.service.ReelsDecision
import com.androidguardian.service.ReelsScrollTracker
import com.androidguardian.service.ReelsSelectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReelsScrollTrackerTest {

    private val selectors = ReelsSelectors(
        packageName = "com.instagram.android",
        containerViewIds = setOf("com.instagram.android:id/clips_viewer_view_pager"),
        itemViewIds = setOf("com.instagram.android:id/clips_video_container"),
        authorViewIds = setOf("com.instagram.android:id/clips_author_username"),
        scrollDebounceMs = 300L
    )

    @Test
    fun debouncesAndEnforcesHard15LimitAcross6HourWindow() {
        val tracker = ReelsScrollTracker(selectors)
        val container = "com.instagram.android:id/clips_viewer_view_pager"
        val startMs = 1_700_000_000_000L

        // Non-Instagram ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.twitter.android", container, "user0|desc", startMs)
        )

        // First Reel counted
        assertEquals(
            ReelsDecision.Counted(1, GuardianStateStore.REELS_HARD_LIMIT, startMs / 1000L),
            tracker.onScrollEvent("com.instagram.android", container, "user1|desc", startMs)
        )

        // Rapid scroll inside 300 ms debounce ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.instagram.android", container, "user2|desc", startMs + 150L)
        )

        // Duplicate signature after debounce ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.instagram.android", container, "user1|desc", startMs + 500L)
        )

        // Watch Reels 2..15 within the 6-hour window
        var tMs = startMs + 1_000L
        for (i in 2..15) {
            val d = tracker.onScrollEvent("com.instagram.android", container, "user$i|desc", tMs)
            assertEquals(
                ReelsDecision.Counted(i, GuardianStateStore.REELS_HARD_LIMIT, startMs / 1000L),
                d
            )
            tMs += 500L
        }

        // 16th unique Reel in the same 6-hour window exceeds hard limit of 15
        val exceeded = tracker.onScrollEvent("com.instagram.android", container, "user16|desc", tMs)
        assertTrue(exceeded is ReelsDecision.LimitExceeded)
        assertEquals(16, tracker.countInWindow)

        // After 6 hours (21,600 s), window resets and even a previously seen signature counts as 1
        val afterWindowMs = startMs + (GuardianStateStore.REELS_WINDOW_SECS * 1000L)
        val resetCounted = tracker.onScrollEvent("com.instagram.android", container, "user1|desc", afterWindowMs)
        assertEquals(
            ReelsDecision.Counted(1, GuardianStateStore.REELS_HARD_LIMIT, afterWindowMs / 1000L),
            resetCounted
        )
        assertEquals(1, tracker.countInWindow)
    }
}
