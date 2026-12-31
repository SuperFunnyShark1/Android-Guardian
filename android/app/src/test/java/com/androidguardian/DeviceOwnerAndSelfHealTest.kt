package com.androidguardian

import android.app.admin.DevicePolicyManager
import android.os.UserManager
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.data.PrivateDnsFilterMode
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.SetupWizardVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceOwnerAndSelfHealTest {

    private fun sampleState(
        pausedUntil: Long? = null,
        dnsMode: PrivateDnsFilterMode = PrivateDnsFilterMode.ADULT,
        setupCompleted: Boolean = true
    ) = GuardianState(
        blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES,
        blockedDomains = listOf("tiktok.com", "https://www.reddit.com/"),
        youtubeGuardEnabled = true,
        reelsWatchedInWindow = 0,
        reelsWindowStartedAtEpochSec = null,
        pausedUntilEpochSec = pausedUntil,
        youtubeBudgetJson = "{}",
        privateDnsFilterMode = dnsMode,
        setupCompleted = setupCompleted
    )

    @Test
    fun buildsNormalizedDeduplicatedChromeUrlBlocklist() {
        val list = DeviceOwnerPolicy.buildChromeUrlBlocklist(
            blockedDomains = listOf("  HTTPS://TikTok.com/ ", "reddit.com", "tiktok.com", ""),
            blockedUrlPaths = listOf("http://youtube.com/shorts", "bad host with space"),
            youtubeProxyDomains = listOf("yewtu.be", "piped.video"),
            hiddenDefaultUrlPaths = listOf("store.steampowered.com/adultonly")
        )
        assertEquals(
            listOf("tiktok.com", "reddit.com", "youtube.com/shorts", "yewtu.be", "piped.video", "store.steampowered.com/adultonly"),
            list
        )
    }

    @Test
    fun enforcementPlanActiveVsPausedKeepsDebuggingAndFactoryResetUnrestricted() {
        val now = 1_700_000_000L

        // Active protection: 4 core restrictions ON, debugging & factory reset always cleared
        val activePlan = DeviceOwnerPolicy.computeEnforcementPlan(sampleState(), now)
        assertTrue(activePlan.uninstallBlocked)
        assertTrue(activePlan.suspendBlockedPackages)
        assertEquals("adult-filter-dns.cleanbrowsing.org", activePlan.privateDnsHost)
        assertEquals(listOf("tiktok.com", "www.reddit.com"), activePlan.chromeUrlBlocklist)
        assertTrue(
            activePlan.userRestrictionsToAdd.containsAll(
                setOf(
                    UserManager.DISALLOW_APPS_CONTROL,
                    UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
                    UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
                    UserManager.DISALLOW_SAFE_BOOT
                )
            )
        )
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in activePlan.userRestrictionsToAdd)
        assertFalse(UserManager.DISALLOW_FACTORY_RESET in activePlan.userRestrictionsToAdd)
        assertTrue(UserManager.DISALLOW_DEBUGGING_FEATURES in activePlan.userRestrictionsToClear)
        assertTrue(UserManager.DISALLOW_FACTORY_RESET in activePlan.userRestrictionsToClear)

        // Adult-only DNS filter (legacy "family" migrates to ADULT)
        assertEquals(listOf(PrivateDnsFilterMode.ADULT), PrivateDnsFilterMode.entries)
        assertEquals(PrivateDnsFilterMode.ADULT, PrivateDnsFilterMode.fromId("family"))
        val migratedDnsPlan = DeviceOwnerPolicy.computeEnforcementPlan(
            sampleState(dnsMode = PrivateDnsFilterMode.fromId("family")),
            now
        )
        assertEquals("adult-filter-dns.cleanbrowsing.org", migratedDnsPlan.privateDnsHost)
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in migratedDnsPlan.userRestrictionsToAdd)
        assertFalse(UserManager.DISALLOW_FACTORY_RESET in migratedDnsPlan.userRestrictionsToAdd)
        assertTrue(UserManager.DISALLOW_DEBUGGING_FEATURES in migratedDnsPlan.userRestrictionsToClear)
        assertTrue(UserManager.DISALLOW_FACTORY_RESET in migratedDnsPlan.userRestrictionsToClear)

        // Temporarily paused (YouTube & IG Reels ONLY): Adult DNS, restrictions, blocked sites/apps NEVER pause
        val activeWithYoutube = DeviceOwnerPolicy.computeEnforcementPlan(
            state = sampleState(),
            nowEpochSec = now,
            youtubeProxyDomains = listOf("yewtu.be", "piped.video"),
            hiddenDefaultUrlPaths = listOf("store.steampowered.com/adultonly"),
            morningFocusLockActive = true
        )
        assertTrue("yewtu.be" in activeWithYoutube.chromeUrlBlocklist)
        assertTrue("instagram.com" in activeWithYoutube.chromeUrlBlocklist)

        val pausedPlan = DeviceOwnerPolicy.computeEnforcementPlan(
            state = sampleState(pausedUntil = now + 900L),
            nowEpochSec = now,
            youtubeProxyDomains = listOf("yewtu.be", "piped.video"),
            hiddenDefaultUrlPaths = listOf("store.steampowered.com/adultonly"),
            morningFocusLockActive = true
        )
        assertTrue(pausedPlan.uninstallBlocked)
        assertTrue(pausedPlan.suspendBlockedPackages)
        assertEquals("adult-filter-dns.cleanbrowsing.org", pausedPlan.privateDnsHost)
        assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in pausedPlan.userRestrictionsToAdd)
        assertTrue(UserManager.DISALLOW_APPS_CONTROL in pausedPlan.userRestrictionsToAdd)
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in pausedPlan.userRestrictionsToAdd)
        assertFalse(UserManager.DISALLOW_FACTORY_RESET in pausedPlan.userRestrictionsToAdd)
        assertTrue(UserManager.DISALLOW_DEBUGGING_FEATURES in pausedPlan.userRestrictionsToClear)
        assertTrue(UserManager.DISALLOW_FACTORY_RESET in pausedPlan.userRestrictionsToClear)
        // Blocked user domains & hidden paths stay enforced; YouTube proxies & Morning Focus domains pause
        assertTrue("tiktok.com" in pausedPlan.chromeUrlBlocklist)
        assertTrue("www.reddit.com" in pausedPlan.chromeUrlBlocklist)
        assertTrue("store.steampowered.com/adultonly" in pausedPlan.chromeUrlBlocklist)
        assertFalse("yewtu.be" in pausedPlan.chromeUrlBlocklist)
        assertFalse("piped.video" in pausedPlan.chromeUrlBlocklist)
        assertFalse("youtube.com" in pausedPlan.chromeUrlBlocklist)
    }

    @Test
    fun devSkipStrictlyRequiresDebugBuildAndCoreFlag() {
        assertTrue(DeviceOwnerPolicy.isDevSkipAllowed(isDebugBuild = true, coreFlag = true))
        assertFalse(DeviceOwnerPolicy.isDevSkipAllowed(isDebugBuild = false, coreFlag = true))
        assertFalse(DeviceOwnerPolicy.isDevSkipAllowed(isDebugBuild = true, coreFlag = false))
        assertFalse(DeviceOwnerPolicy.isDevSkipAllowed(isDebugBuild = false, coreFlag = false))
    }

    @Test
    fun mergesEnabledAccessibilityServicesWithoutClobberingOthers() {
        val pkg = "com.androidguardian"
        val cls = AccessibilitySelfHealer.ACCESSIBILITY_SERVICE_CLASS

        // Empty setting -> sets only our service
        assertEquals(
            "$pkg/$cls",
            AccessibilitySelfHealer.mergeEnabledAccessibilityServices(null, pkg, cls)
        )
        assertEquals(
            "$pkg/$cls",
            AccessibilitySelfHealer.mergeEnabledAccessibilityServices("", pkg, cls)
        )

        // Preserves existing services and appends ours
        val other = "com.google.android.marvin.talkback/.TalkBackService"
        assertEquals(
            "$other:$pkg/$cls",
            AccessibilitySelfHealer.mergeEnabledAccessibilityServices(other, pkg, cls)
        )

        // Idempotent for both full and short component formats
        assertEquals(
            "$other:$pkg/$cls",
            AccessibilitySelfHealer.mergeEnabledAccessibilityServices("$other:$pkg/$cls", pkg, cls)
        )
        assertTrue(
            AccessibilitySelfHealer.isServicePresentInSetting(
                "$other:$pkg/.service.GuardianAccessibilityService",
                pkg,
                cls
            )
        )
        assertEquals(
            "$other:$pkg/.service.GuardianAccessibilityService",
            AccessibilitySelfHealer.mergeEnabledAccessibilityServices(
                "$other:$pkg/.service.GuardianAccessibilityService",
                pkg,
                cls
            )
        )
    }

    @Test
    fun detectsRestrictedSettingsScreensAndAllowsHarmlessScreens() {
        // 1. App Info for Android Guardian -> blocked
        assertNotNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.applications.InstalledAppDetails",
                visibleTexts = listOf("App info", "Android Guardian", "Force stop", "Uninstall")
            )
        )
        // App Info for another app -> allowed
        assertNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.applications.InstalledAppDetails",
                visibleTexts = listOf("App info", "Calculator", "Force stop", "Storage")
            )
        )

        // 2. Accessibility Settings -> blocked
        assertNotNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.accessibility.AccessibilitySettings",
                visibleTexts = listOf("Accessibility", "Android Guardian App & Reels Guard")
            )
        )

        // 3. Notification Access -> blocked
        assertNotNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.SubSettings",
                visibleTexts = listOf("Device & app notifications", "Android Guardian YouTube Media Tracker")
            )
        )

        // 4. Private DNS -> blocked
        assertNotNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "androidx.appcompat.app.AlertDialog",
                visibleTexts = listOf("Private DNS", "Private DNS provider hostname")
            )
        )

        // 5. Device Admin -> blocked
        assertNotNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.applications.specialaccess.deviceadmin.DeviceAdminAdd",
                visibleTexts = listOf("Device admin apps", "Android Guardian", "Deactivate this device admin")
            )
        )

        // Harmless Settings homepage & Wi-Fi/Display screens -> allowed
        assertNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.homepage.SettingsHomepageActivity",
                visibleTexts = listOf("Settings", "Network & internet", "Accessibility", "Display", "Battery")
            )
        )
        assertNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "com.android.settings.Settings\$WifiSettingsActivity",
                visibleTexts = listOf("Internet", "Wi-Fi", "AndroidWifi", "Connected")
            )
        )
        // Homepage RecyclerView content change events should also remain allowed
        assertNull(
            AccessibilitySelfHealer.isRestrictedSettingsScreen(
                className = "androidx.recyclerview.widget.RecyclerView",
                visibleTexts = listOf("Search settings", "Network & internet", "Accessibility", "Display", "Battery")
            )
        )
    }

    @Test
    fun formatsPrivateDnsDescriptionsAndEnforcedPredicate() {
        assertEquals("Not attempted", DeviceOwnerPolicy.describePrivateDnsResult(null))
        assertEquals("OK (0)", DeviceOwnerPolicy.describePrivateDnsResult(DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR))
        assertEquals(
            "Host not serving (1)",
            DeviceOwnerPolicy.describePrivateDnsResult(DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING)
        )
        assertEquals(
            "Failure setting (2)",
            DeviceOwnerPolicy.describePrivateDnsResult(DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING)
        )
        assertEquals("Error (99)", DeviceOwnerPolicy.describePrivateDnsResult(99))

        assertEquals(
            "Strict Hostname",
            DeviceOwnerPolicy.describePrivateDnsMode(DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME)
        )
        assertEquals(
            "Opportunistic",
            DeviceOwnerPolicy.describePrivateDnsMode(DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC)
        )
        assertEquals("Off", DeviceOwnerPolicy.describePrivateDnsMode(DevicePolicyManager.PRIVATE_DNS_MODE_OFF))
        assertEquals("Unknown", DeviceOwnerPolicy.describePrivateDnsMode(DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN))

        assertTrue(
            DeviceOwnerPolicy.isPrivateDnsEnforced(
                mode = DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME,
                host = "adult-filter-dns.cleanbrowsing.org",
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                restrictions = setOf(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            )
        )
        assertFalse(
            DeviceOwnerPolicy.isPrivateDnsEnforced(
                mode = DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC,
                host = null,
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                restrictions = setOf(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            )
        )
        assertFalse(
            DeviceOwnerPolicy.isPrivateDnsEnforced(
                mode = DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME,
                host = "adult-filter-dns.cleanbrowsing.org",
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                restrictions = emptySet()
            )
        )
    }

    @Test
    fun tamperGuardAndAppControlsStayDisarmedUntilSetupCompleted() {
        val now = 1_700_000_000L

        val incomplete = sampleState(setupCompleted = false)
        assertFalse(incomplete.isTamperGuardActive(now))

        val incompletePlan = DeviceOwnerPolicy.computeEnforcementPlan(incomplete, now)
        assertFalse(UserManager.DISALLOW_APPS_CONTROL in incompletePlan.userRestrictionsToAdd)
        assertTrue(UserManager.DISALLOW_APPS_CONTROL in incompletePlan.userRestrictionsToClear)
        assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in incompletePlan.userRestrictionsToAdd)
        assertTrue(incompletePlan.uninstallBlocked)

        val completed = sampleState(setupCompleted = true)
        assertTrue(completed.isTamperGuardActive(now))

        // YouTube/Reels pause must NEVER disarm Tamper Guard
        val pausedAfterSetup = sampleState(pausedUntil = now + 900L, setupCompleted = true)
        assertTrue(pausedAfterSetup.isTamperGuardActive(now))
    }

    @Test
    fun setupWizardVerifierChecksPrivateDnsAndGatesTamperGuard() {
        // Private DNS matching
        assertTrue(
            SetupWizardVerifier.isPrivateDnsConfigured(
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                systemMode = "hostname",
                systemSpecifier = "adult-filter-dns.cleanbrowsing.org",
                deviceOwnerEnforced = false
            )
        )
        assertFalse(
            SetupWizardVerifier.isPrivateDnsConfigured(
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                systemMode = "hostname",
                systemSpecifier = "family-filter-dns.cleanbrowsing.org",
                deviceOwnerEnforced = false
            )
        )
        assertFalse(
            SetupWizardVerifier.isPrivateDnsConfigured(
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                systemMode = "opportunistic",
                systemSpecifier = null,
                deviceOwnerEnforced = false
            )
        )
        assertFalse(
            SetupWizardVerifier.isPrivateDnsConfigured(
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                systemMode = "hostname",
                systemSpecifier = "dns.google",
                deviceOwnerEnforced = false
            )
        )
        assertTrue(
            SetupWizardVerifier.isPrivateDnsConfigured(
                expectedHost = "adult-filter-dns.cleanbrowsing.org",
                systemMode = null,
                systemSpecifier = null,
                deviceOwnerEnforced = true
            )
        )

        // Step gating
        val step0 = SetupWizardVerifier.evaluate(
            accessibilityReady = false,
            notificationAccessReady = false,
            batteryUnrestrictedReady = false,
            expectedPrivateDnsHost = "adult-filter-dns.cleanbrowsing.org",
            systemPrivateDnsMode = null,
            systemPrivateDnsSpecifier = null,
            deviceOwnerPrivateDnsEnforced = false
        )
        assertEquals(0, step0.completedCount)
        assertEquals(0, step0.nextPendingStepIndex)
        assertFalse(SetupWizardVerifier.canArmTamperGuard(step0))

        val step2 = SetupWizardVerifier.evaluate(
            accessibilityReady = true,
            notificationAccessReady = true,
            batteryUnrestrictedReady = false,
            expectedPrivateDnsHost = "adult-filter-dns.cleanbrowsing.org",
            systemPrivateDnsMode = "opportunistic",
            systemPrivateDnsSpecifier = null,
            deviceOwnerPrivateDnsEnforced = false
        )
        assertEquals(2, step2.completedCount)
        assertEquals(2, step2.nextPendingStepIndex)
        assertFalse(SetupWizardVerifier.canArmTamperGuard(step2))

        val step4 = SetupWizardVerifier.evaluate(
            accessibilityReady = true,
            notificationAccessReady = true,
            batteryUnrestrictedReady = true,
            expectedPrivateDnsHost = "adult-filter-dns.cleanbrowsing.org",
            systemPrivateDnsMode = "hostname",
            systemPrivateDnsSpecifier = "adult-filter-dns.cleanbrowsing.org",
            deviceOwnerPrivateDnsEnforced = false
        )
        assertEquals(4, step4.completedCount)
        assertNull(step4.nextPendingStepIndex)
        assertTrue(SetupWizardVerifier.canArmTamperGuard(step4))
    }
}
