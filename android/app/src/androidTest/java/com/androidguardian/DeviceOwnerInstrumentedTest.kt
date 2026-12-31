package com.androidguardian

import android.app.admin.DevicePolicyManager
import android.os.UserManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.data.PrivateDnsFilterMode
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.DeviceOwnerManager
import com.androidguardian.service.SelfHealResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceOwnerInstrumentedTest {

    @Test
    fun deviceOwnerStatusAndEnforcementLifecycle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = DeviceOwnerManager(context)
        val state = GuardianState(
            blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES,
            blockedDomains = listOf("tiktok.com", "reddit.com"),
            youtubeGuardEnabled = true,
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = "{}",
            privateDnsFilterMode = PrivateDnsFilterMode.ADULT,
            productionLockdownDebugging = false,
            productionLockdownFactoryReset = false,
            setupCompleted = true
        )

        val initialStatus = manager.readStatus(state)
        Log.i(
            "DeviceOwnerTest",
            "initial isDeviceOwner=${initialStatus.isDeviceOwner} " +
                "writeSecure=${initialStatus.writeSecureSettingsGranted} " +
                "restrictions=${initialStatus.activeRestrictions}"
        )

        if (manager.isDeviceOwner()) {
            val nowSec = System.currentTimeMillis() / 1000L
            val enforced = manager.applyEnforcement(state, nowSec)
            assertTrue("isDeviceOwner must remain true during enforcement", enforced.isDeviceOwner)
            assertTrue("uninstallBlocked must be true", enforced.uninstallBlocked)
            assertTrue(UserManager.DISALLOW_APPS_CONTROL in enforced.activeRestrictions)
            assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in enforced.activeRestrictions)
            assertTrue(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES in enforced.activeRestrictions)
            assertTrue(UserManager.DISALLOW_SAFE_BOOT in enforced.activeRestrictions)
            assertFalse(
                "DISALLOW_DEBUGGING_FEATURES must stay OFF by default",
                UserManager.DISALLOW_DEBUGGING_FEATURES in enforced.activeRestrictions
            )
            assertFalse(
                "DISALLOW_FACTORY_RESET must stay OFF by default",
                UserManager.DISALLOW_FACTORY_RESET in enforced.activeRestrictions
            )
            assertEquals(
                "Private DNS result code must be PRIVATE_DNS_SET_NO_ERROR",
                DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR,
                enforced.lastPrivateDnsResultCode
            )
            assertEquals(
                DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME,
                enforced.privateDnsMode
            )
            assertEquals(PrivateDnsFilterMode.ADULT.host, enforced.privateDnsHost)
            assertEquals(2, enforced.chromeBlockedDomainsCount)

            // Verify paused state (YT & IG Reels only) keeps Adult DNS, restrictions, and blocked sites enforced
            val paused = manager.applyEnforcement(state.copy(pausedUntilEpochSec = nowSec + 900L), nowSec)
            assertTrue("uninstallBlocked must remain true while paused", paused.uninstallBlocked)
            assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in paused.activeRestrictions)
            assertTrue(UserManager.DISALLOW_APPS_CONTROL in paused.activeRestrictions)
            assertEquals(PrivateDnsFilterMode.ADULT.host, paused.privateDnsHost)
            assertEquals(2, paused.chromeBlockedDomainsCount)

            // Re-apply active state and verify Accessibility self-heal when WRITE_SECURE_SETTINGS is granted
            val reEnforced = manager.applyEnforcement(state, nowSec)
            assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in reEnforced.activeRestrictions)
            if (AccessibilitySelfHealer.hasWriteSecureSettingsPermission(context)) {
                val healResult = AccessibilitySelfHealer.attemptSelfHeal(context, state, nowSec)
                assertTrue(
                    "Self-heal should return AlreadyEnabled or Healed, got $healResult",
                    healResult == SelfHealResult.AlreadyEnabled || healResult == SelfHealResult.Healed
                )
            }

            // Final step: verify clean Device Owner exit using clearDeviceOwnerApp() (never removeActiveAdmin())
            val released = manager.releaseDeviceOwnerAfterChallenge(state.blockedPackages)
            assertTrue("releaseDeviceOwnerAfterChallenge must cleanly exit Device Owner", released)
            assertFalse("isDeviceOwner must be false after release", manager.isDeviceOwner())

            val postRelease = manager.readStatus(state)
            assertFalse(postRelease.uninstallBlocked)
            assertTrue(postRelease.activeRestrictions.isEmpty())
        } else {
            assertFalse(initialStatus.uninstallBlocked)
            assertTrue(initialStatus.activeRestrictions.isEmpty())
            val hasWriteSecure = AccessibilitySelfHealer.hasWriteSecureSettingsPermission(context)
            Log.i("DeviceOwnerTest", "Standard mode check passed (writeSecure=$hasWriteSecure)")
        }
    }
}
