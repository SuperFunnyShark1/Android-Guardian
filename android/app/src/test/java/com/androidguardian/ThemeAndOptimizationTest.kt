package com.androidguardian

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.ui.theme.GuardianThemeMode
import com.androidguardian.ui.theme.HallowText
import com.androidguardian.ui.theme.ResolvedAppTheme
import com.androidguardian.ui.theme.TextPrimary
import com.androidguardian.ui.theme.ThemeEffectsController
import com.androidguardian.ui.theme.ThemeSoundPlayer
import com.androidguardian.ui.theme.XmasBg
import com.androidguardian.ui.theme.XmasGold
import com.androidguardian.ui.theme.XmasHollyRed
import com.androidguardian.ui.theme.XmasText
import com.androidguardian.ui.theme.colorSchemeForMode
import com.androidguardian.ui.theme.isThemeFxAllowedForTab
import com.androidguardian.ui.theme.isTouchFxAllowed
import com.androidguardian.ui.theme.resolveEffectiveTheme
import com.androidguardian.ui.theme.resolveScreenThemeMode
import com.androidguardian.ui.theme.semanticColorsForMode
import com.androidguardian.ui.theme.typographyForMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAndOptimizationTest {

    @Test
    fun autoThemeResolvesHalloweenInOctoberAndChristmasInDecember() {
        assertEquals(ResolvedAppTheme.HALLOWEEN, resolveEffectiveTheme(AppThemePreference.AUTO, 10))
        assertEquals(ResolvedAppTheme.CHRISTMAS, resolveEffectiveTheme(AppThemePreference.AUTO, 12))

        for (month in listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 11)) {
            assertEquals(
                "Month $month should resolve to DEFAULT under AUTO",
                ResolvedAppTheme.DEFAULT,
                resolveEffectiveTheme(AppThemePreference.AUTO, month)
            )
        }
    }

    @Test
    fun manualThemeOverridesSeasonalMonth() {
        assertEquals(ResolvedAppTheme.CHRISTMAS, resolveEffectiveTheme(AppThemePreference.CHRISTMAS, 7))
        assertEquals(ResolvedAppTheme.HALLOWEEN, resolveEffectiveTheme(AppThemePreference.HALLOWEEN, 12))
        assertEquals(ResolvedAppTheme.DEFAULT, resolveEffectiveTheme(AppThemePreference.DEFAULT, 10))
        assertEquals(ResolvedAppTheme.DEFAULT, resolveEffectiveTheme(AppThemePreference.DEFAULT, 12))
    }

    @Test
    fun parsesThemePreferenceFromIdWithSafeAutoFallback() {
        assertEquals(AppThemePreference.AUTO, AppThemePreference.fromId("auto"))
        assertEquals(AppThemePreference.DEFAULT, AppThemePreference.fromId("DEFAULT"))
        assertEquals(AppThemePreference.CHRISTMAS, AppThemePreference.fromId(" christmas "))
        assertEquals(AppThemePreference.HALLOWEEN, AppThemePreference.fromId("Halloween"))
        assertEquals(AppThemePreference.AUTO, AppThemePreference.fromId("unknown_theme"))
        assertEquals(AppThemePreference.AUTO, AppThemePreference.fromId(null))
    }

    @Test
    fun sanctuaryTabsNeverReceiveSeasonalThemesOrEffects() {
        // Daily Quote (tab 1) and Challenges (tab 3) must remain strictly serious under every theme.
        for (resolved in ResolvedAppTheme.entries) {
            assertEquals(
                GuardianThemeMode.QotdLight,
                resolveScreenThemeMode(selectedTab = 1, hasActiveChallenge = false, resolvedAppTheme = resolved)
            )
            assertEquals(
                GuardianThemeMode.ChallengeObsidian,
                resolveScreenThemeMode(selectedTab = 3, hasActiveChallenge = true, resolvedAppTheme = resolved)
            )
            assertEquals(
                GuardianThemeMode.DefaultDark,
                resolveScreenThemeMode(selectedTab = 3, hasActiveChallenge = false, resolvedAppTheme = resolved)
            )
        }

        // Fx strictly allowed on Overview(0), Blocklist(2), YT/Reels(4), Setup(5), Alarms(6); disallowed on Daily(1), Challenge(3)
        assertTrue(isThemeFxAllowedForTab(0))
        assertFalse(isThemeFxAllowedForTab(1))
        assertTrue(isThemeFxAllowedForTab(2))
        assertFalse(isThemeFxAllowedForTab(3))
        assertTrue(isThemeFxAllowedForTab(4))
        assertTrue(isThemeFxAllowedForTab(5))
        assertTrue(isThemeFxAllowedForTab(6))

        // Non-sanctuary tabs apply seasonal theme cleanly
        assertEquals(
            GuardianThemeMode.DefaultDark,
            resolveScreenThemeMode(selectedTab = 0, hasActiveChallenge = false, resolvedAppTheme = ResolvedAppTheme.DEFAULT)
        )
        assertEquals(
            GuardianThemeMode.Christmas,
            resolveScreenThemeMode(selectedTab = 0, hasActiveChallenge = false, resolvedAppTheme = ResolvedAppTheme.CHRISTMAS)
        )
        assertEquals(
            GuardianThemeMode.Halloween,
            resolveScreenThemeMode(selectedTab = 2, hasActiveChallenge = false, resolvedAppTheme = ResolvedAppTheme.HALLOWEEN)
        )
    }

    @Test
    fun themePalettesAndSemanticsAreDistinctAndChristmasy() {
        val defaultScheme = colorSchemeForMode(GuardianThemeMode.DefaultDark)
        val xmasScheme = colorSchemeForMode(GuardianThemeMode.Christmas)
        val hallowScheme = colorSchemeForMode(GuardianThemeMode.Halloween)

        assertNotEquals(defaultScheme.background, xmasScheme.background)
        assertNotEquals(defaultScheme.background, hallowScheme.background)
        assertNotEquals(xmasScheme.primary, hallowScheme.primary)
        assertEquals(XmasBg, xmasScheme.background)
        assertEquals(XmasHollyRed, xmasScheme.primary)
        assertEquals(XmasGold, xmasScheme.secondary)

        assertTrue(semanticColorsForMode(GuardianThemeMode.QotdLight).isLight)
        assertFalse(semanticColorsForMode(GuardianThemeMode.Christmas).isLight)
        assertFalse(semanticColorsForMode(GuardianThemeMode.Halloween).isLight)
    }

    @Test
    fun guardianStateDefaultsToAutoThemeAndEnabledSoundEffects() {
        val state = GuardianState(
            blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES,
            blockedDomains = emptyList(),
            youtubeGuardEnabled = true,
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = "{}"
        )
        assertEquals(AppThemePreference.AUTO, state.themePreference)
        assertTrue(state.themeEffectsSoundEnabled)
    }

    @Test
    fun darkModesUsePureWhiteTextAndCrispShadowsWhileLightSanctuaryStaysClean() {
        assertEquals(Color.White, TextPrimary)
        assertEquals(Color.White, XmasText)
        assertEquals(Color.White, HallowText)

        for (mode in listOf(
            GuardianThemeMode.DefaultDark,
            GuardianThemeMode.Christmas,
            GuardianThemeMode.Halloween
        )) {
            val typo = typographyForMode(mode)
            assertNotNull(typo.headlineSmall.shadow)
            assertNotNull(typo.bodyMedium.shadow)
            assertNull("Button labelLarge must remain unshadowed for dark-on-accent contrast", typo.labelLarge.shadow)
        }

        val qotdTypo = typographyForMode(GuardianThemeMode.QotdLight)
        assertNull(qotdTypo.headlineSmall.shadow)
        assertNull(qotdTypo.bodyMedium.shadow)
        assertNull(qotdTypo.labelLarge.shadow)
    }

    @Test
    fun defaultThemeDisablesTouchFxAndSoundsWhileSeasonalThemesKeepThem() {
        for (tab in listOf(0, 1, 2, 3, 4, 5, 6)) {
            assertFalse(
                "Tab $tab must disable touch FX/sounds under DEFAULT theme",
                isTouchFxAllowed(tab, ResolvedAppTheme.DEFAULT)
            )
        }
        assertTrue(isThemeFxAllowedForTab(0))
        assertTrue(isThemeFxAllowedForTab(2))
        assertTrue(isThemeFxAllowedForTab(4))
        assertTrue(isThemeFxAllowedForTab(5))
        assertTrue(isThemeFxAllowedForTab(6))

        for (seasonal in listOf(ResolvedAppTheme.CHRISTMAS, ResolvedAppTheme.HALLOWEEN)) {
            assertTrue(isTouchFxAllowed(0, seasonal))
            assertFalse(isTouchFxAllowed(1, seasonal))
            assertTrue(isTouchFxAllowed(2, seasonal))
            assertFalse(isTouchFxAllowed(3, seasonal))
            assertTrue(isTouchFxAllowed(4, seasonal))
            assertTrue(isTouchFxAllowed(5, seasonal))
            assertTrue(isTouchFxAllowed(6, seasonal))
        }

        class FakeSoundPlayer : ThemeSoundPlayer {
            var clicks = 0
            var tabs = 0
            var selects = 0
            override fun playClick(theme: ResolvedAppTheme) { clicks++ }
            override fun playTabSwitch(theme: ResolvedAppTheme) { tabs++ }
            override fun playThemeSelect(theme: ResolvedAppTheme) { selects++ }
        }

        var fakeClockMs = 1_000L
        val fakeSound = FakeSoundPlayer()
        val controller = ThemeEffectsController(fakeSound) { fakeClockMs }
        controller.fxAllowed = true
        controller.soundEnabled = true
        controller.currentTheme = ResolvedAppTheme.DEFAULT

        controller.onTap(Offset(120f, 300f))
        fakeClockMs += 500L
        controller.onTabSwitch(2, 6, 1080f, 2400f, 180f)
        fakeClockMs += 500L
        controller.onThemeSelect(ResolvedAppTheme.DEFAULT, Offset(800f, 150f))

        assertFalse(controller.hasActiveFx)
        assertEquals(0, fakeSound.clicks)
        assertEquals(0, fakeSound.tabs)
        assertEquals(0, fakeSound.selects)

        for (seasonal in listOf(ResolvedAppTheme.CHRISTMAS, ResolvedAppTheme.HALLOWEEN)) {
            controller.clearAll()
            controller.currentTheme = seasonal
            fakeClockMs += 500L
            controller.onTap(Offset(150f, 400f))
            assertTrue(controller.hasActiveFx)

            fakeClockMs += 500L
            controller.onTabSwitch(0, 6, 1080f, 2400f, 180f)
            assertTrue(controller.hasActiveFx)

            fakeClockMs += 500L
            controller.onThemeSelect(seasonal, Offset(800f, 150f))
            assertTrue(controller.hasActiveFx)
        }

        assertEquals(2, fakeSound.clicks)
        assertEquals(2, fakeSound.tabs)
        assertEquals(2, fakeSound.selects)
    }
}
