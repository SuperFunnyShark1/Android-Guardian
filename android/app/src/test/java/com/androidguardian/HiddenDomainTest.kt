package com.androidguardian

import com.androidguardian.data.GuardianState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenDomainTest {
    private val base = GuardianState(
        blockedPackages = emptyList(),
        blockedDomains = listOf("visible.example"),
        youtubeGuardEnabled = true,
        reelsWatchedInWindow = 0,
        reelsWindowStartedAtEpochSec = null,
        pausedUntilEpochSec = null,
        youtubeBudgetJson = "{}"
    )

    @Test
    fun hiddenSiteIsBlockedButNotListed() {
        val state = base.withBlockedDomain("secret.example", hideForever = true)
        assertTrue("secret.example" in state.blockedDomains)
        assertEquals(listOf("visible.example"), state.visibleBlockedDomains)
    }

    @Test
    fun hiddenSiteCannotBeRemovedButVisibleOnesCan() {
        val state = base.withBlockedDomain("secret.example", hideForever = true)
            .withoutBlockedDomain("secret.example")
            .withoutBlockedDomain("VISIBLE.example")
        assertEquals(listOf("secret.example"), state.blockedDomains)
    }

    @Test
    fun alreadyListedSiteCanBeHiddenAndStaysHidden() {
        val state = base.withBlockedDomain("visible.example", hideForever = true)
            .withBlockedDomain("visible.example", hideForever = false)
        assertEquals(listOf("visible.example"), state.blockedDomains)
        assertTrue(state.visibleBlockedDomains.isEmpty())
    }
}
