package com.androidguardian

import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.os.Bundle
import android.service.notification.NotificationListenerService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.ui.ActiveChallengeState
import com.androidguardian.ui.GuardianViewModel
import com.androidguardian.ui.screens.AlarmsScreen
import com.androidguardian.ui.screens.BlocklistScreen
import com.androidguardian.ui.screens.ChallengeRunnerScreen
import com.androidguardian.ui.screens.DashboardScreen
import com.androidguardian.ui.screens.OnboardingScreen
import com.androidguardian.ui.screens.QuoteOfTheDayScreen
import com.androidguardian.ui.screens.YoutubeReelsScreen
import com.androidguardian.ui.theme.AndroidGuardianTheme
import com.androidguardian.ui.theme.AnimatedThemeBackground
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.ui.theme.GuardianIcons
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.LocalThemeEffects
import com.androidguardian.ui.theme.ResolvedAppTheme
import com.androidguardian.ui.theme.ThemeEffectsController
import com.androidguardian.ui.theme.ThemeEffectsOverlay
import com.androidguardian.ui.theme.ThemeSoundEngine
import com.androidguardian.ui.theme.isThemeFxAllowedForTab
import com.androidguardian.ui.theme.isTouchFxAllowed
import com.androidguardian.ui.theme.resolveEffectiveTheme
import com.androidguardian.ui.theme.resolveScreenThemeMode
import kotlinx.coroutines.delay
import java.time.LocalDate

private data class NavTab(val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {
    private val viewModel: GuardianViewModel by viewModels()
    private val currentMonthState = mutableIntStateOf(LocalDate.now().monthValue)
    private var themeSoundEngine: ThemeSoundEngine? = null

    private fun getOrCreateSoundEngine(): ThemeSoundEngine =
        themeSoundEngine ?: ThemeSoundEngine(applicationContext).also { themeSoundEngine = it }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            viewModel.trimMemory()
            themeSoundEngine?.release()
        }
    }

    override fun onDestroy() {
        themeSoundEngine?.release()
        themeSoundEngine = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        currentMonthState.intValue = LocalDate.now().monthValue
        viewModel.refreshFromDisk()
        val state = viewModel.state.value
        val nowSec = viewModel.nowEpochSec()
        if (state.isTamperGuardActive(nowSec)) {
            AccessibilitySelfHealer.attemptSelfHeal(applicationContext, state, nowSec)
        }
        viewModel.refreshServicePermissions()
        viewModel.refreshAlarmReadiness()
        viewModel.refreshYoutubeBypassScan()
        viewModel.syncDeviceOwnerEnforcementAsync()
        if (GuardianRepository.isNotificationListenerEnabled(this)) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(this, GuardianNotificationListenerService::class.java)
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val tabs = listOf(
            NavTab("Overview", GuardianIcons.Dashboard),
            NavTab("Daily", GuardianIcons.WbSunny),
            NavTab("Blocklist", GuardianIcons.Block),
            NavTab("Challenge", GuardianIcons.MenuBook),
            NavTab("YT/Reels", GuardianIcons.PlayCircle),
            NavTab("Setup", GuardianIcons.Checklist),
            NavTab("Alarms", GuardianIcons.Alarm)
        )

        setContent {
            var selectedTab by rememberSaveable { mutableIntStateOf(0) }
            val state by viewModel.state.collectAsState()
            val challenge by viewModel.challenge.collectAsState()
            val banner by viewModel.bannerMessage.collectAsState()
            val snackbarHostState = remember { SnackbarHostState() }

            val currentMonth = currentMonthState.intValue
            val resolvedAppTheme = resolveEffectiveTheme(state.themePreference, currentMonth)
            val bgFxAllowed = isThemeFxAllowedForTab(selectedTab)
            val touchFxAllowed = isTouchFxAllowed(selectedTab, resolvedAppTheme)
            val themeMode = resolveScreenThemeMode(
                selectedTab = selectedTab,
                hasActiveChallenge = challenge != null,
                resolvedAppTheme = resolvedAppTheme
            )

            val effectsController = remember {
                ThemeEffectsController(getOrCreateSoundEngine())
            }
            effectsController.currentTheme = resolvedAppTheme
            effectsController.fxAllowed = touchFxAllowed
            effectsController.soundEnabled = state.themeEffectsSoundEnabled

            LaunchedEffect(touchFxAllowed) {
                if (!touchFxAllowed) {
                    effectsController.clearAll()
                }
            }

            LaunchedEffect(banner) {
                if (banner != null) {
                    snackbarHostState.showSnackbar(banner!!)
                    viewModel.clearBanner()
                }
            }

            LaunchedEffect(selectedTab) {
                viewModel.checkChallengeExpiry()
                when (selectedTab) {
                    1 -> viewModel.ensureQotdArtworkLoaded()
                    3 -> viewModel.ensureChallengeArtworkLoaded()
                }
            }

            var rootWidthPx by remember { mutableFloatStateOf(0f) }
            var rootHeightPx by remember { mutableFloatStateOf(0f) }
            var bottomNavHeightPx by remember { mutableFloatStateOf(0f) }

            val handleThemePreferenceSelect: (AppThemePreference) -> Unit = { pref ->
                viewModel.setThemePreference(pref)
                val nextResolved = resolveEffectiveTheme(pref, currentMonth)
                val nextTouchFx = isTouchFxAllowed(selectedTab, nextResolved)
                effectsController.fxAllowed = nextTouchFx
                if (nextTouchFx) {
                    effectsController.onThemeSelect(
                        newTheme = nextResolved,
                        origin = Offset(
                            x = (rootWidthPx * 0.85f).coerceAtLeast(100f),
                            y = (rootHeightPx * 0.08f).coerceAtLeast(80f)
                        )
                    )
                } else {
                    effectsController.clearAll()
                }
            }

            val handleToggleThemeSound: (Boolean) -> Unit = { enabled ->
                viewModel.setThemeEffectsSoundEnabled(enabled)
                effectsController.soundEnabled = enabled
                if (enabled && isTouchFxAllowed(selectedTab, resolvedAppTheme)) {
                    effectsController.onTap(
                        Offset(
                            x = (rootWidthPx * 0.85f).coerceAtLeast(100f),
                            y = (rootHeightPx * 0.14f).coerceAtLeast(120f)
                        )
                    )
                }
            }

            AndroidGuardianTheme(mode = themeMode) {
                val semantics = LocalGuardianColors.current
                val navItemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = semantics.navSelectedIcon,
                    selectedTextColor = semantics.navSelectedText,
                    unselectedIconColor = semantics.navUnselected,
                    unselectedTextColor = semantics.navUnselected,
                    indicatorColor = semantics.navIndicator
                )

                val rootTapModifier = if (touchFxAllowed) {
                    Modifier.pointerInput(effectsController) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial
                            )
                            val downPos = down.position
                            var movedTooFar = false
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                                if (!change.pressed) {
                                    if (!movedTooFar &&
                                        effectsController.fxAllowed &&
                                        downPos.y < (rootHeightPx - bottomNavHeightPx)
                                    ) {
                                        effectsController.onTap(change.position)
                                    }
                                    break
                                }
                                if ((change.position - downPos).getDistance() > 24f) {
                                    movedTooFar = true
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                }

                CompositionLocalProvider(LocalThemeEffects provides effectsController) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { size ->
                                rootWidthPx = size.width.toFloat()
                                rootHeightPx = size.height.toFloat()
                            }
                            .then(rootTapModifier)
                    ) {
                        if (bgFxAllowed) {
                            AnimatedThemeBackground(theme = resolvedAppTheme)
                        }

                        Scaffold(
                            containerColor = if (bgFxAllowed) Color.Transparent else MaterialTheme.colorScheme.background,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            bottomBar = {
                                NavigationBar(
                                    containerColor = semantics.navContainer,
                                    modifier = Modifier.onSizeChanged { navSize ->
                                        bottomNavHeightPx = navSize.height.toFloat()
                                    }
                                ) {
                                    tabs.forEachIndexed { idx, tab ->
                                        NavigationBarItem(
                                            selected = selectedTab == idx,
                                            onClick = {
                                                if (idx != selectedTab) {
                                                    if (isTouchFxAllowed(idx, resolvedAppTheme)) {
                                                        effectsController.onTabSwitch(
                                                            tabIndex = idx,
                                                            tabCount = tabs.size,
                                                            widthPx = rootWidthPx,
                                                            heightPx = rootHeightPx,
                                                            bottomNavHeightPx = bottomNavHeightPx
                                                        )
                                                    } else {
                                                        effectsController.clearAll()
                                                    }
                                                }
                                                selectedTab = idx
                                            },
                                            colors = navItemColors,
                                            icon = {
                                                Icon(
                                                    tab.icon,
                                                    contentDescription = tab.label,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = tab.label,
                                                    fontSize = 9.sp,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Clip
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        ) { innerPadding ->
                            Box(modifier = Modifier.padding(innerPadding)) {
                                GuardianTabContent(
                                    selectedTab = selectedTab,
                                    onSelectTab = { nextTab ->
                                        if (!isTouchFxAllowed(nextTab, resolvedAppTheme)) {
                                            effectsController.clearAll()
                                        }
                                        selectedTab = nextTab
                                    },
                                    state = state,
                                    challenge = challenge,
                                    resolvedAppTheme = resolvedAppTheme,
                                    onSelectThemePreference = handleThemePreferenceSelect,
                                    onToggleThemeSound = handleToggleThemeSound,
                                    viewModel = viewModel
                                )
                            }
                        }

                        if (touchFxAllowed) {
                            ThemeEffectsOverlay(controller = effectsController)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuardianTabContent(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    state: GuardianState,
    challenge: ActiveChallengeState?,
    resolvedAppTheme: ResolvedAppTheme,
    onSelectThemePreference: (AppThemePreference) -> Unit,
    onToggleThemeSound: (Boolean) -> Unit,
    viewModel: GuardianViewModel
) {
    var nowEpochSec by remember { mutableLongStateOf(viewModel.nowEpochSec()) }
    var nowEpochMs by remember { mutableLongStateOf(viewModel.nowEpochMs()) }
    val needsLiveTicker = when (selectedTab) {
        0, 4, 6 -> true
        3 -> challenge != null
        5 -> state.isPaused(nowEpochSec)
        else -> false
    }

    LaunchedEffect(selectedTab, needsLiveTicker) {
        nowEpochSec = viewModel.nowEpochSec()
        nowEpochMs = viewModel.nowEpochMs()
        if (needsLiveTicker) {
            while (true) {
                delay(1_000L)
                nowEpochSec = viewModel.nowEpochSec()
                nowEpochMs = viewModel.nowEpochMs()
            }
        }
    }

    when (selectedTab) {
        0 -> {
            val activePlayback by viewModel.activePlayback.collectAsState()
            val evalLog by viewModel.evalLog.collectAsState()
            val notificationAccessGranted by viewModel.notificationAccessGranted.collectAsState()
            val notificationListenerConnected by viewModel.notificationListenerConnected.collectAsState()
            val budgetStatus = viewModel.budgetStatusAt(nowEpochSec)
            val morningFocusRemainingMs = if (nowEpochMs >= 0L) viewModel.morningFocusLockRemainingMs() else 0L
            DashboardScreen(
                state = state,
                budgetStatus = budgetStatus,
                nowEpochSec = nowEpochSec,
                activePlayback = activePlayback,
                evalLog = evalLog,
                notificationAccessGranted = notificationAccessGranted,
                notificationListenerConnected = notificationListenerConnected,
                themePreference = state.themePreference,
                resolvedAppTheme = resolvedAppTheme,
                themeSoundEnabled = state.themeEffectsSoundEnabled,
                morningFocusRemainingMs = morningFocusRemainingMs,
                onSelectThemePreference = onSelectThemePreference,
                onToggleThemeSound = onToggleThemeSound,
                onRequestPause = {
                    viewModel.startChallenge("pause", "15", "Pause protection 15m")
                    onSelectTab(3)
                },
                onActivateOverride = { viewModel.activateYoutubeOverride(it) },
                onOpenYoutubeHistory = { onSelectTab(4) }
            )
        }
        1 -> {
            val qotdState by viewModel.qotdState.collectAsState()
            val qotdArtwork by viewModel.qotdArtwork.collectAsState()
            val qotdOffset by viewModel.qotdOffset.collectAsState()
            QuoteOfTheDayScreen(
                qotd = qotdState,
                artwork = qotdArtwork,
                isCarriedToday = qotdState != null && state.qotdCommittedDayNum == qotdState?.dayNum,
                offset = qotdOffset,
                onStepOffset = { viewModel.stepQotdOffset(it) },
                onResetToday = { viewModel.resetQotdToToday() },
                onToggleCarryIntoToday = { viewModel.toggleCarryIntoToday(it) }
            )
        }
        2 -> {
            BlocklistScreen(
                state = state,
                onAddCustomPackage = { viewModel.addCustomPackage(it) },
                onRequestRemovePackage = { pkg ->
                    viewModel.startChallenge("remove_package", pkg, "Remove app $pkg")
                    onSelectTab(3)
                },
                onAddDomain = { viewModel.addBlockedDomain(it) },
                onRequestRemoveDomain = { domain ->
                    viewModel.startChallenge("remove_domain", domain, "Remove domain $domain")
                    onSelectTab(3)
                },
                onAddUrlPath = { viewModel.addBlockedUrlPath(it) },
                onRequestRemoveUrlPath = { path ->
                    viewModel.startChallenge("remove_url_path", path, "Remove URL path $path")
                    onSelectTab(3)
                },
                onAddInstagramKeyword = { viewModel.addInstagramBlockedKeyword(it) },
                onRequestRemoveInstagramKeyword = { word ->
                    viewModel.startChallenge("remove_instagram_keyword", word, "Remove Instagram word '$word'")
                    onSelectTab(3)
                },
                onAddInstagramProfile = { viewModel.addInstagramBlockedProfile(it) },
                onRequestRemoveInstagramProfile = { profile ->
                    viewModel.startChallenge("remove_instagram_profile", profile, "Remove Instagram profile @$profile")
                    onSelectTab(3)
                }
            )
        }
        3 -> {
            val challengeArtwork by viewModel.challengeArtwork.collectAsState()
            ChallengeRunnerScreen(
                challenge = challenge,
                artwork = challengeArtwork,
                nowEpochSec = nowEpochSec,
                devSkipEnabled = viewModel.devSkipEnabled,
                onAudioListened = { viewModel.submitAudioListened() },
                onSubmitTyped = { viewModel.submitTypedSegment(it) },
                onSubmitSpoken = { t, d -> viewModel.submitSpokenTranscript(t, d) },
                onSkipMicOnce = { viewModel.skipMicOnce() },
                onDevSkip = { viewModel.devSkipStep() },
                onCancel = { viewModel.cancelChallenge() },
                onVerifyExternalProof = { payload, isNfc ->
                    viewModel.verifyExternalProof(payload, isNfc).accepted
                },
                onIssueStubProof = { viewModel.issueStubExternalProof() }
            )
        }
        4 -> {
            val evalLog by viewModel.evalLog.collectAsState()
            val activePlayback by viewModel.activePlayback.collectAsState()
            val notificationAccessGranted by viewModel.notificationAccessGranted.collectAsState()
            val notificationListenerConnected by viewModel.notificationListenerConnected.collectAsState()
            val youtubeBypassScan by viewModel.youtubeBypassScan.collectAsState()
            val vpnActive by viewModel.vpnActive.collectAsState()
            val vpnRevoked by viewModel.vpnRevoked.collectAsState()
            val clockTamperDetected by viewModel.clockTamperDetected.collectAsState()
            val budgetStatus = viewModel.budgetStatusAt(nowEpochSec)
            YoutubeReelsScreen(
                state = state,
                budgetStatus = budgetStatus,
                nowEpochSec = nowEpochSec,
                evalLog = evalLog,
                activePlayback = activePlayback,
                notificationAccessGranted = notificationAccessGranted,
                notificationListenerConnected = notificationListenerConnected,
                youtubeBypassScan = youtubeBypassScan,
                vpnActive = vpnActive,
                vpnRevoked = vpnRevoked,
                privateDnsActiveOnNetwork = viewModel.isPrivateDnsActiveOnNetwork(),
                clockTamperDetected = clockTamperDetected,
                onRefreshBypassScan = { viewModel.refreshYoutubeBypassScan() },
                onAllowBypassPackage = { viewModel.allowBypassPackage(it) },
                onBlockBypassPackage = { viewModel.blockBypassPackage(it) },
                onRequestDisableYoutubeGuard = {
                    viewModel.startChallenge("disable_youtube_guard", "", "Disable YouTube Guard")
                    onSelectTab(3)
                },
                onManualCheck = { u, t, d -> viewModel.evaluateYoutubeManual(u, t, d) }
            )
        }
        5 -> {
            val deviceOwnerStatus by viewModel.deviceOwnerStatus.collectAsState()
            val setupCheck by viewModel.setupCheck.collectAsState()
            val accessibilityAccessGranted by viewModel.accessibilityAccessGranted.collectAsState()
            val accessibilityConnected by viewModel.accessibilityConnected.collectAsState()
            val notificationAccessGranted by viewModel.notificationAccessGranted.collectAsState()
            val notificationListenerConnected by viewModel.notificationListenerConnected.collectAsState()
            OnboardingScreen(
                state = state,
                deviceOwnerStatus = deviceOwnerStatus,
                setupCheck = setupCheck,
                nowEpochSec = nowEpochSec,
                accessibilityAccessGranted = accessibilityAccessGranted,
                accessibilityConnected = accessibilityConnected,
                notificationAccessGranted = notificationAccessGranted,
                notificationListenerConnected = notificationListenerConnected,
                themePreference = state.themePreference,
                resolvedAppTheme = resolvedAppTheme,
                themeSoundEnabled = state.themeEffectsSoundEnabled,
                onSelectThemePreference = onSelectThemePreference,
                onToggleThemeSound = onToggleThemeSound,
                onRefreshSetupChecks = { viewModel.refreshServicePermissions() },
                onActivateTamperGuard = { viewModel.activateTamperGuardIfVerified() },
                onSetProductionLockdownDebugging = { viewModel.setProductionLockdownDebugging(it) },
                onSetProductionLockdownFactoryReset = { viewModel.setProductionLockdownFactoryReset(it) },
                onRequestPauseProtection = {
                    viewModel.startChallenge("pause", "15", "Pause protection 15m")
                    onSelectTab(3)
                },
                onRequestReleaseDeviceOwner = {
                    viewModel.startChallenge("uninstall", "", "Release Device Owner")
                    onSelectTab(3)
                },
                onPrepareFastDevUninstall = { viewModel.prepareFastDevUninstall() }
            )
        }
        6 -> {
            val alarmSnapshot by viewModel.alarmSnapshot.collectAsState()
            val alarmReadiness by viewModel.alarmReadiness.collectAsState()
            val deviceOwnerStatus by viewModel.deviceOwnerStatus.collectAsState()
            val morningFocusRemainingMs = if (nowEpochMs >= 0L) viewModel.morningFocusLockRemainingMs() else 0L
            AlarmsScreen(
                snapshot = alarmSnapshot,
                readiness = alarmReadiness,
                deviceOwnerStatus = deviceOwnerStatus,
                nowEpochSec = nowEpochSec,
                nowEpochMs = nowEpochMs,
                morningFocusRemainingMs = morningFocusRemainingMs,
                themePreference = state.themePreference,
                resolvedAppTheme = resolvedAppTheme,
                themeSoundEnabled = state.themeEffectsSoundEnabled,
                onSelectThemePreference = onSelectThemePreference,
                onToggleThemeSound = onToggleThemeSound,
                onRefreshReadiness = { viewModel.refreshAlarmReadiness() },
                onSaveAlarm = { viewModel.saveAlarm(it) },
                onToggleAlarm = { id, en -> viewModel.toggleAlarm(id, en) },
                onDeleteAlarm = { viewModel.deleteAlarm(it) },
                onSetDebugFakeSleepMode = { viewModel.setDebugFakeSleepMode(it) },
                onTriggerDebugAlarmNow = { viewModel.triggerDebugTestAlarm(it, 0L) },
                onTriggerDebugAlarmIn10s = { viewModel.triggerDebugTestAlarm(it, 10_000L) },
                onCreateDebugLockedAlarm = { viewModel.createDebugLockedAlarm() },
                onResetDebugAlarmState = { viewModel.resetDebugAlarmState() }
            )
        }
    }
}
