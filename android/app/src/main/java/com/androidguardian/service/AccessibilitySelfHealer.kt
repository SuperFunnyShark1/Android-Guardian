package com.androidguardian.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState

sealed interface SelfHealResult {
    data object NoPermission : SelfHealResult
    data object SkippedPaused : SelfHealResult
    data object AlreadyEnabled : SelfHealResult
    data object Healed : SelfHealResult
    data class Failed(val reason: String) : SelfHealResult
}

/**
 * Pure JVM-testable + runtime helper for:
 * 1. Self-healing AccessibilityService via `WRITE_SECURE_SETTINGS` without clobbering other services.
 * 2. Detecting sensitive Android Settings screens (App Info, Accessibility, Notification Access,
 *    Private DNS, Device Admin) to prevent tampering while protection is active.
 */
object AccessibilitySelfHealer {
    const val ACCESSIBILITY_SERVICE_CLASS = "com.androidguardian.service.GuardianAccessibilityService"
    const val ACCESSIBILITY_SERVICE_SHORT_CLASS = ".service.GuardianAccessibilityService"

    private val APP_CONTROL_CUES = listOf(
        "force stop",
        "uninstall",
        "app info",
        "disable",
        "storage"
    )

    private val ACCESSIBILITY_TEXT_CUES = listOf(
        "android guardian app & reels guard",
        "use android guardian",
        "accessibility"
    )

    private val NOTIFICATION_ACCESS_CUES = listOf(
        "notification access",
        "device & app notifications",
        "notification read, reply & control"
    )

    private val PRIVATE_DNS_CUES = listOf(
        "private dns",
        "private dns mode",
        "private dns provider hostname"
    )

    private val DEVICE_ADMIN_CUES = listOf(
        "device admin apps",
        "device admin",
        "deactivate this device admin",
        "deactivate & uninstall"
    )

    private val HOMEPAGE_CATEGORY_CUES = listOf(
        "network & internet",
        "connected devices",
        "battery",
        "display",
        "sound & vibration",
        "storage"
    )

    fun isServicePresentInSetting(
        existingRaw: String?,
        packageName: String,
        className: String = ACCESSIBILITY_SERVICE_CLASS
    ): Boolean {
        val raw = existingRaw?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val shortClass = if (className.startsWith("$packageName.")) {
            className.removePrefix(packageName)
        } else {
            className
        }
        val fullFlat = "$packageName/$className"
        val shortFlat = "$packageName/$shortClass"
        return raw.split(':')
            .map { it.trim() }
            .any { entry ->
                entry.equals(fullFlat, ignoreCase = false) ||
                    entry.equals(shortFlat, ignoreCase = false)
            }
    }

    fun mergeEnabledAccessibilityServices(
        existingRaw: String?,
        packageName: String,
        className: String = ACCESSIBILITY_SERVICE_CLASS
    ): String {
        val existingEntries = existingRaw.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (isServicePresentInSetting(existingRaw, packageName, className)) {
            return existingEntries.joinToString(":")
        }
        val target = "$packageName/$className"
        return (existingEntries + target).joinToString(":")
    }

    /**
     * Returns a short reason string if the current Settings window is a restricted tamper target
     * while protection is active, or `null` if the Settings screen is harmless (Wi-Fi, Display, etc.).
     */
    fun isRestrictedSettingsScreen(
        className: String?,
        visibleTexts: List<String>,
        ourAppLabel: String = "Android Guardian"
    ): String? {
        val cls = className?.trim()?.lowercase().orEmpty()
        val loweredTexts = visibleTexts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val joined = loweredTexts.joinToString(" | ")
        val ourLabelLower = ourAppLabel.lowercase()

        val mentionsOurApp = joined.contains(ourLabelLower)
        val hasAppControlCue = APP_CONTROL_CUES.any { cue -> loweredTexts.any { it.contains(cue) } }

        // 1. App Info for Android Guardian
        if (cls.contains("installedappdetails") || cls.contains("appinfodashboard")) {
            if (mentionsOurApp) return "App Info (Android Guardian)"
            return null
        }

        // Always block our own App Info / Device Admin deactivation dialogs regardless of wrapper class
        if (mentionsOurApp && hasAppControlCue) {
            return "App Info (Android Guardian)"
        }
        if (loweredTexts.any { it.contains("deactivate this device admin") }) {
            return "Device Admin"
        }

        // Don't block the top-level Settings homepage just because row labels mention "Accessibility"
        val isHomepageByClass = cls.contains("settingshomepage") || cls.contains("toplevelsettings")
        val isHomepageByContent = loweredTexts.any { it.contains("search settings") } ||
            HOMEPAGE_CATEGORY_CUES.count { cue -> loweredTexts.any { it == cue || it.startsWith(cue) } } >= 2
        if (isHomepageByClass || isHomepageByContent) return null

        // 2. Accessibility Settings
        if (cls.contains("accessibilitysettings") || cls.contains("toggleaccessibilityservice")) {
            return "Accessibility Settings"
        }

        // 3. Notification Access
        if (cls.contains("notificationaccesssettings") || cls.contains("notificationaccessdetails")) {
            return "Notification Access"
        }

        // 4. Private DNS
        if (cls.contains("privatednssettings") || cls.contains("privatednsmodedialog")) {
            return "Private DNS Settings"
        }

        // 5. Device Admin
        if (cls.contains("deviceadminsettings") || cls.contains("deviceadminadd")) {
            return "Device Admin"
        }

        // Fallback text matching for SubSettings / AlertDialog / OEM Settings wrappers
        return when {
            ACCESSIBILITY_TEXT_CUES.any { cue -> loweredTexts.any { it == cue || it.startsWith(cue) } } ->
                "Accessibility Settings"
            NOTIFICATION_ACCESS_CUES.any { cue -> loweredTexts.any { it.contains(cue) } } ->
                "Notification Access"
            PRIVATE_DNS_CUES.any { cue -> loweredTexts.any { it.contains(cue) } } ->
                "Private DNS Settings"
            DEVICE_ADMIN_CUES.any { cue -> loweredTexts.any { it.contains(cue) } } ->
                "Device Admin"
            else -> null
        }
    }

    fun hasWriteSecureSettingsPermission(context: Context): Boolean =
        runCatching {
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun attemptSelfHeal(
        context: Context,
        state: GuardianState,
        nowEpochSec: Long,
        forceWhenDisconnected: Boolean = false
    ): SelfHealResult {
        if (!hasWriteSecureSettingsPermission(context)) {
            return SelfHealResult.NoPermission
        }
        if (state.isPaused(nowEpochSec)) {
            return SelfHealResult.SkippedPaused
        }
        val alreadyListed = GuardianRepository.isAccessibilityServiceEnabled(context)
        val masterEnabled = runCatching {
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1
        }.getOrDefault(false)
        if (alreadyListed && masterEnabled && !forceWhenDisconnected) {
            return SelfHealResult.AlreadyEnabled
        }

        return runCatching {
            val resolver = context.contentResolver
            val existing = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val merged = mergeEnabledAccessibilityServices(
                existingRaw = existing,
                packageName = context.packageName,
                className = ACCESSIBILITY_SERVICE_CLASS
            )
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                merged
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            SelfHealResult.Healed
        }.getOrElse { err ->
            SelfHealResult.Failed(err.message ?: err.javaClass.simpleName)
        }
    }
}
