package com.androidguardian

import com.androidguardian.service.BlockedPageExit
import com.androidguardian.service.BlockedPageExitPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockedPageExitPolicyTest {
    private val chrome = "com.android.chrome"

    @Test
    fun repeatedEventsForOneNavigationOnlyLeave() {
        val policy = BlockedPageExitPolicy()
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "a.example", 1_000L))
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "a.example", 1_200L))
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "a.example", 2_400L))
    }

    @Test
    fun reopeningTheBrowserOnTheSamePageReplacesItOnce() {
        val policy = BlockedPageExitPolicy()
        policy.onBlocked(chrome, "a.example", 1_000L)
        assertEquals(BlockedPageExit.REPLACE, policy.onBlocked(chrome, "a.example", 6_000L))
        // The safe page is still loading: BACK here would close it again
        assertEquals(BlockedPageExit.WAIT, policy.onBlocked(chrome, "a.example", 6_300L))
        // Replacement did not work (or the user went back to it): start over
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "a.example", 9_000L))
        assertEquals(BlockedPageExit.REPLACE, policy.onBlocked(chrome, "a.example", 11_000L))
    }

    @Test
    fun otherPagesBrowsersAndOldEpisodesStartFresh() {
        val policy = BlockedPageExitPolicy()
        policy.onBlocked(chrome, "a.example", 1_000L)
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "b.example", 6_000L))
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked("org.mozilla.firefox", "b.example", 12_000L))
        assertEquals(
            BlockedPageExit.LEAVE,
            policy.onBlocked("org.mozilla.firefox", "b.example", 12_001L + BlockedPageExitPolicy.EPISODE_GAP_MS)
        )
    }

    @Test
    fun clockMovingBackwardsStartsFresh() {
        val policy = BlockedPageExitPolicy()
        policy.onBlocked(chrome, "a.example", 50_000L)
        assertEquals(BlockedPageExit.LEAVE, policy.onBlocked(chrome, "a.example", 10_000L))
    }
}
