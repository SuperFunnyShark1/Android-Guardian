package com.androidguardian

import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreJson
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.service.AlarmPowerMenuGuard
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.service.DeviceOwnerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmSnoozeAndPowerGuardTest {

    @Test
    fun snoozeUsedPersistsAcrossJsonRoundTripAndIsSingleUse() {
        assertEquals(10 * 60_000L, AlarmConstants.SNOOZE_DURATION_MS)
        val snap = AlarmStoreSnapshot(
            activeRuntime = ActiveAlarmRuntime(
                alarmId = "alarm_1",
                alarmInstanceId = "alarm_1:1800000000000",
                alarmLabel = "Morning",
                alarmType = AlarmType.IMPORTANT,
                scheduledTriggerEpochMs = 1_800_000_000_000L,
                phase = AlarmRuntimePhase.SNOOZED,
                snoozeUsed = true,
                snoozeUntilEpochMs = 1_800_000_600_000L,
                snoozeUntilElapsedMs = 620_000L,
                simonConfig = SimonSaysConfig.defaultFor(AlarmType.IMPORTANT),
                resolvedPhotoItemKeys = listOf("coffee_machine", "bible"),
                bootCount = 3L
            )
        )
        val encoded = AlarmStoreJson.encodeSnapshot(snap)
        val decoded = AlarmStoreJson.decodeSnapshot(encoded)
        assertEquals(true, decoded.activeRuntime?.snoozeUsed)
        assertEquals(AlarmRuntimePhase.SNOOZED, decoded.activeRuntime?.phase)
        assertEquals(1_800_000_600_000L, decoded.activeRuntime?.snoozeUntilEpochMs)
    }

    @Test
    fun detectsPowerOffMenusWithoutFalsePositivesOnNormalApps() {
        // AOSP GlobalActionsDialog
        assertTrue(
            AlarmPowerMenuGuard.isPowerMenuWindow(
                packageName = "com.android.systemui",
                className = "com.android.systemui.globalactions.GlobalActionsDialogLite\$ActionsDialog",
                visibleTexts = listOf("Emergency", "Power off", "Restart")
            )
        )
        // One UI Spanish power off dialog
        assertTrue(
            AlarmPowerMenuGuard.isPowerMenuWindow(
                packageName = "com.samsung.android.globalactions",
                className = "android.app.Dialog",
                visibleTexts = listOf("Apagar", "Reiniciar")
            )
        )
        // Harmless SystemUI notification shade -> ignored
        assertFalse(
            AlarmPowerMenuGuard.isPowerMenuWindow(
                packageName = "com.android.systemui",
                className = "com.android.systemui.shade.NotificationShadeWindowView",
                visibleTexts = listOf("Wi-Fi", "Bluetooth", "5:30 PM")
            )
        )
        // Unrelated app mentioning "Restart" -> ignored
        assertFalse(
            AlarmPowerMenuGuard.isPowerMenuWindow(
                packageName = "com.example.game",
                className = "android.app.Dialog",
                visibleTexts = listOf("Power off", "Restart")
            )
        )
    }

    @Test
    fun deviceOwnerPlanIncludesMorningFocusChromeRulesWhenActive() {
        val now = 1_700_000_000L
        val state = GuardianState(
            blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES,
            blockedDomains = listOf("tiktok.com"),
            youtubeGuardEnabled = true,
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = "{}",
            setupCompleted = true
        )
        val withoutLock = DeviceOwnerPolicy.computeEnforcementPlan(state, now, morningFocusLockActive = false)
        assertFalse("instagram.com" in withoutLock.chromeUrlBlocklist)
        assertFalse("youtube.com" in withoutLock.chromeUrlBlocklist)

        val withLock = DeviceOwnerPolicy.computeEnforcementPlan(state, now, morningFocusLockActive = true)
        assertTrue("instagram.com" in withLock.chromeUrlBlocklist)
        assertTrue("youtube.com" in withLock.chromeUrlBlocklist)
        assertTrue("youtu.be" in withLock.chromeUrlBlocklist)
    }
}
