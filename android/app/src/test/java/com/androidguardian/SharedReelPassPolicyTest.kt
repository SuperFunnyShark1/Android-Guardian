package com.androidguardian

import com.androidguardian.service.SharedReelPassPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedReelPassPolicyTest {

    private val igPkg = "com.instagram.android"

    @Test
    fun allowsSingleSharedReelFromWhatsAppAndRevokesOnNextSwipe() {
        val policy = SharedReelPassPolicy()
        val t0 = 10_000L

        // User is in WhatsApp and taps an Instagram Reel link
        policy.onForegroundPackageChanged("com.whatsapp", igPkg, t0)

        // Instagram opens directly into the shared Reel viewer (bottom Reels tab NOT selected)
        assertTrue(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "creator_a|funny clip",
                nowMs = t0 + 1_200L
            )
        )
        assertTrue(policy.isPassActive())

        // Staying on the same shared Reel remains allowed
        assertTrue(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "creator_a|funny clip",
                nowMs = t0 + 4_000L
            )
        )

        // Swiping to a different Reel immediately revokes the single-Reel pass
        assertFalse(
            policy.isScrollCoveredByPass(
                isReelsTabSelected = false,
                reelSignature = "creator_b|second doomscroll reel",
                nowMs = t0 + 5_000L
            )
        )
        assertFalse(policy.isPassActive())
        assertFalse(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "creator_b|second doomscroll reel",
                nowMs = t0 + 5_100L
            )
        )
    }

    @Test
    fun allowsSingleSharedReelFromInstagramDirectMessage() {
        val policy = SharedReelPassPolicy()
        val t0 = 20_000L

        // User is inside an Instagram DM thread and taps a shared Reel
        policy.onInstagramDirectMessageVisible(t0)

        assertTrue(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = null,
                nowMs = t0 + 600L
            )
        )
        // First signature binds to the pass
        assertTrue(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "friend_reel_1",
                nowMs = t0 + 1_100L
            )
        )
        // Swiping away revokes pass
        assertFalse(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "random_reel_2",
                nowMs = t0 + 2_500L
            )
        )
    }

    @Test
    fun neverAllowsMainReelsTabOrLauncherEntry() {
        val policy = SharedReelPassPolicy()
        val t0 = 30_000L

        // Opening Instagram from home launcher does NOT grant a shared Reel pass
        policy.onForegroundPackageChanged("com.sec.android.app.launcher", igPkg, t0)
        assertFalse(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = false,
                currentSignature = "reel_1",
                nowMs = t0 + 500L
            )
        )

        // Even after WhatsApp, switching to Instagram's main Reels tab is NOT a shared link
        policy.onForegroundPackageChanged("com.whatsapp", igPkg, t0 + 2_000L)
        assertFalse(
            policy.shouldAllowReelsViewer(
                isReelsTabSelected = true,
                currentSignature = "reel_1",
                nowMs = t0 + 2_500L
            )
        )
        assertFalse(policy.isPassActive())
    }
}
