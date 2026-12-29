package com.androidguardian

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
    fun debouncesAndCountsUniqueReelsUntilLimit() {
        val tracker = ReelsScrollTracker(selectors, initialCount = 0)
        val container = "com.instagram.android:id/clips_viewer_view_pager"

        // Non-Instagram ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.twitter.android", container, "user1|desc", 1000L, 2)
        )

        // First Reel counted
        assertEquals(
            ReelsDecision.Counted(1, 2),
            tracker.onScrollEvent("com.instagram.android", container, "user1|desc", 1000L, 2)
        )

        // Rapid scroll inside 300 ms debounce ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.instagram.android", container, "user2|desc", 1150L, 2)
        )

        // Duplicate signature after debounce ignored
        assertEquals(
            ReelsDecision.Ignored,
            tracker.onScrollEvent("com.instagram.android", container, "user1|desc", 1500L, 2)
        )

        // Second unique Reel counted
        assertEquals(
            ReelsDecision.Counted(2, 2),
            tracker.onScrollEvent("com.instagram.android", container, "user2|desc", 1600L, 2)
        )

        // Third unique Reel exceeds limit=2
        val exceeded = tracker.onScrollEvent("com.instagram.android", container, "user3|desc", 2000L, 2)
        assertTrue(exceeded is ReelsDecision.LimitExceeded)
        assertEquals(3, tracker.countToday)
    }
}
