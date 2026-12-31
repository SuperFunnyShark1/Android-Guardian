package com.androidguardian

import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.data.GuardianStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningFocusLockTest {

    @Test
    fun blocksInstagramAndYoutubeFor30MinutesAndResistsClockJumpForward() {
        val t0 = 1_800_000_000_000L
        val elapsed0 = 50_000L
        val permanent = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES
        val lock = MorningFocusLockManager.createActiveState(
            nowEpochMs = t0,
            nowElapsedMs = elapsed0,
            bootCount = 4L,
            alarmLabel = "Wake Up",
            permanentlyBlockedPackages = permanent
        )
        assertEquals(t0 + AlarmConstants.POST_WAKEUP_BLOCK_MS, lock.activeUntilEpochMs)
        assertEquals(
            setOf("com.google.android.youtube", "com.instagram.android"),
            lock.previouslySuspendedByAlarm.toSet()
        )

        // Active right after dismiss
        assertTrue(MorningFocusLockManager.isActive(lock, t0 + 60_000L, elapsed0 + 60_000L, 4L))

        // Forward wall clock jump (+2 hours) while same-boot elapsed time is only +5m -> STILL ACTIVE!
        assertTrue(
            MorningFocusLockManager.isActive(
                lockState = lock,
                effectiveNowEpochMs = t0 + 2 * 3_600_000L,
                nowElapsedMs = elapsed0 + 5 * 60_000L,
                currentBootCount = 4L
            )
        )

        // Expires once both epoch and monotonic reach +30m
        assertFalse(
            MorningFocusLockManager.isActive(
                lockState = lock,
                effectiveNowEpochMs = t0 + AlarmConstants.POST_WAKEUP_BLOCK_MS,
                nowElapsedMs = elapsed0 + AlarmConstants.POST_WAKEUP_BLOCK_MS,
                currentBootCount = 4L
            )
        )
    }

    @Test
    fun blocksAppsAndUrlsDuringWindowAndPreservesPermanentBlocksOnExpiry() {
        val bypassApps = setOf("app.revanced.android.youtube")
        assertTrue(MorningFocusLockManager.isPackageBlockedByMorningLock("com.instagram.android", bypassApps, true))
        assertTrue(MorningFocusLockManager.isPackageBlockedByMorningLock("com.google.android.youtube", bypassApps, true))
        assertTrue(MorningFocusLockManager.isPackageBlockedByMorningLock("app.revanced.android.youtube", bypassApps, true))
        assertFalse(MorningFocusLockManager.isPackageBlockedByMorningLock("com.android.calculator2", bypassApps, true))
        assertFalse(MorningFocusLockManager.isPackageBlockedByMorningLock("com.instagram.android", bypassApps, false))

        assertTrue(MorningFocusLockManager.isHostOrUrlBlockedByMorningLock("https://www.instagram.com/reels/abc", true))
        assertTrue(MorningFocusLockManager.isHostOrUrlBlockedByMorningLock("https://m.youtube.com/watch?v=123", true))
        assertTrue(MorningFocusLockManager.isHostOrUrlBlockedByMorningLock("youtu.be/dQw4w9WgXcQ", true))
        assertFalse(MorningFocusLockManager.isHostOrUrlBlockedByMorningLock("https://en.wikipedia.org/wiki/Alarm", true))

        // Suppose user permanently added YouTube or a bypass app is active: NEVER unsuspend permanently blocked packages!
        val customPermanent = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES + "com.google.android.youtube"
        val lock = MorningFocusLockManager.createActiveState(
            nowEpochMs = 1000L,
            nowElapsedMs = 1000L,
            bootCount = 1L,
            alarmLabel = "Test",
            permanentlyBlockedPackages = customPermanent
        )
        val toUnsuspend = MorningFocusLockManager.computePackagesToUnsuspendOnExpiry(
            lockState = lock,
            permanentlyBlockedPackages = customPermanent,
            bypassAutoBlockedPackages = bypassApps
        )
        assertEquals(setOf("com.instagram.android"), toUnsuspend)
    }
}
