package com.androidguardian

import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.ui.ActiveChallengeState
import com.androidguardian.ui.GuardianViewModel
import com.androidguardian.ui.PhotoFirstChallengeState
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
import com.androidguardian.ui.theme.GuardianSemanticColors
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.LocalThemeEffects
import com.androidguardian.ui.theme.ResolvedAppTheme
import com.androidguardian.ui.theme.TAB_ALARMS
import com.androidguardian.ui.theme.TAB_BLOCKLIST
import com.androidguardian.ui.theme.TAB_CHALLENGE
import com.androidguardian.ui.theme.TAB_DAILY
import com.androidguardian.ui.theme.TAB_OVERVIEW
import com.androidguardian.ui.theme.TAB_SETUP
import com.androidguardian.ui.theme.TAB_YT_REELS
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
        // Also re-applies Device Owner enforcement once the scan is done
        viewModel.refreshYoutubeBypassScan()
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
            NavTab("Daily", GuardianIcons.WbSunny),
            NavTab("Alarms", GuardianIcons.Alarm),
            NavTab("Overview", GuardianIcons.Dashboard),
            NavTab("Blocklist", GuardianIcons.Block),
            NavTab("Challenge", GuardianIcons.MenuBook),
            NavTab("YT/Reels", GuardianIcons.PlayCircle),
            NavTab("Setup", GuardianIcons.Checklist)
        )

        setContent {
            var selectedTab by rememberSaveable { mutableIntStateOf(TAB_DAILY) }
            val state by viewModel.state.collectAsState()
            val challenge by viewModel.challenge.collectAsState()
            val photoFirstChallenge by viewModel.photoFirstChallenge.collectAsState()
            val launchSystemUninstall by viewModel.launchSystemUninstall.collectAsState()
            val banner by viewModel.bannerMessage.collectAsState()
            val snackbarHostState = remember { SnackbarHostState() }

            val currentMonth = currentMonthState.intValue
            val resolvedAppTheme = resolveEffectiveTheme(state.themePreference, currentMonth)
            val bgFxAllowed = isThemeFxAllowedForTab(selectedTab)
            val touchFxAllowed = isTouchFxAllowed(selectedTab, resolvedAppTheme)
            val themeMode = resolveScreenThemeMode(
                selectedTab = selectedTab,
                hasActiveChallenge = challenge != null || photoFirstChallenge != null,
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

            LaunchedEffect(launchSystemUninstall) {
                if (launchSystemUninstall) {
                    viewModel.consumeLaunchSystemUninstall()
                    val deleteIntent = Intent(
                        Intent.ACTION_DELETE,
                        Uri.parse("package:$packageName")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val fallbackIntent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { startActivity(deleteIntent) }.isFailure) {
                        runCatching { startActivity(fallbackIntent) }
                    }
                }
            }

            LaunchedEffect(selectedTab) {
                viewModel.checkChallengeExpiry()
                when (selectedTab) {
                    TAB_DAILY -> viewModel.ensureQotdArtworkLoaded()
                    TAB_CHALLENGE -> viewModel.ensureChallengeArtworkLoaded()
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
                                    val bottomBarTopY = if (bottomNavHeightPx > 0f) {
                                        rootHeightPx - bottomNavHeightPx
                                    } else {
                                        0f
                                    }
                                    if (!movedTooFar &&
                                        effectsController.fxAllowed &&
                                        bottomBarTopY > 0f &&
                                        downPos.y < bottomBarTopY &&
                                        change.position.y < bottomBarTopY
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
                                ScrollableGuardianBottomBar(
                                    tabs = tabs,
                                    selectedTab = selectedTab,
                                    semantics = semantics,
                                    onTabSelected = { idx ->
                                        if (idx != selectedTab && !isTouchFxAllowed(idx, resolvedAppTheme)) {
                                            effectsController.clearAll()
                                        }
                                        selectedTab = idx
                                    },
                                    onBarMeasuredHeight = { bottomNavHeightPx = it }
                                )
                            }
                        ) { innerPadding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .consumeWindowInsets(innerPadding)
                                    .imePadding()
                            ) {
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
                                    photoFirstChallenge = photoFirstChallenge,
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
private fun ScrollableGuardianBottomBar(
    tabs: List<NavTab>,
    selectedTab: Int,
    semantics: GuardianSemanticColors,
    onTabSelected: (Int) -> Unit,
    onBarMeasuredHeight: (Float) -> Unit
) {
    val listState = rememberLazyListState()

    LaunchedEffect(selectedTab) {
        val visible = listState.layoutInfo.visibleItemsInfo
        val targetInfo = visible.firstOrNull { it.index == selectedTab }
        val viewportEnd = listState.layoutInfo.viewportEndOffset
        val isFullyVisible = targetInfo != null &&
            targetInfo.offset >= 0 &&
            (targetInfo.offset + targetInfo.size) <= viewportEnd
        if (!isFullyVisible) {
            listState.animateScrollToItem(selectedTab)
        }
    }

    Surface(
        color = semantics.navContainer,
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { navSize ->
                onBarMeasuredHeight(navSize.height.toFloat())
            }
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(NavigationBarDefaults.windowInsets)
                .padding(vertical = 8.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(tabs) { idx, tab ->
                val isSelected = selectedTab == idx
                Column(
                    modifier = Modifier
                        .width(92.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Tab) { onTabSelected(idx) }
                        .semantics { selected = isSelected }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(64.dp)
                            .height(36.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isSelected) semantics.navIndicator else Color.Transparent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (isSelected) semantics.navSelectedIcon else semantics.navUnselected,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Text(
                        text = tab.label,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) semantics.navSelectedText else semantics.navUnselected,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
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
    photoFirstChallenge: PhotoFirstChallengeState?,
    resolvedAppTheme: ResolvedAppTheme,
    onSelectThemePreference: (AppThemePreference) -> Unit,
    onToggleThemeSound: (Boolean) -> Unit,
    viewModel: GuardianViewModel
) {
    var nowEpochSec by remember { mutableLongStateOf(viewModel.nowEpochSec()) }
    var nowEpochMs by remember { mutableLongStateOf(viewModel.nowEpochMs()) }
    val needsLiveTicker = when (selectedTab) {
        TAB_OVERVIEW, TAB_YT_REELS, TAB_ALARMS -> true
        TAB_CHALLENGE -> challenge != null
        else -> false
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(selectedTab, needsLiveTicker, lifecycleOwner) {
        // Stop ticking while the app is in the background
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            nowEpochSec = viewModel.nowEpochSec()
            nowEpochMs = viewModel.nowEpochMs()
            viewModel.checkChallengeExpiry()
            while (needsLiveTicker) {
                delay(1_000L)
                nowEpochSec = viewModel.nowEpochSec()
                nowEpochMs = viewModel.nowEpochMs()
                viewModel.checkChallengeExpiry()
            }
        }
    }

    when (selectedTab) {
        TAB_DAILY -> {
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
        TAB_ALARMS -> {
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
                onTestWatchVibration = { viewModel.testWatchVibration() },
                onSendDebugCompanionSample = { viewModel.sendDebugFakeCompanionSample(it) },
                onTriggerDebugAlarmNow = { viewModel.triggerDebugTestAlarm(it, 0L) },
                onTriggerDebugAlarmIn10s = { viewModel.triggerDebugTestAlarm(it, 10_000L) },
                onTriggerDebugWakeUpCheckNow = { viewModel.triggerDebugWakeUpCheckNow() },
                onCreateDebugLockedAlarm = { viewModel.createDebugLockedAlarm() },
                onResetDebugAlarmState = { viewModel.resetDebugAlarmState() }
            )
        }
        TAB_OVERVIEW -> {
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
                    viewModel.startChallenge("pause", "15", "Pause YouTube & Reels (15 min)")
                    onSelectTab(TAB_CHALLENGE)
                },
                onResumeNow = { viewModel.resumePausedYoutubeAndReels() },
                onActivateOverride = { viewModel.activateYoutubeOverride(it) },
                onOpenYoutubeHistory = { onSelectTab(TAB_YT_REELS) }
            )
        }
        TAB_BLOCKLIST -> {
            BlocklistScreen(
                state = state,
                onAddCustomPackage = { viewModel.addCustomPackage(it) },
                onRequestRemovePackage = { pkg ->
                    viewModel.startChallenge("remove_package", pkg, "Remove app $pkg")
                    onSelectTab(TAB_CHALLENGE)
                },
                onAddDomain = { domain, hide -> viewModel.addBlockedDomain(domain, hide) },
                onRequestRemoveDomain = { domain ->
                    viewModel.startChallenge("remove_domain", domain, "Remove domain $domain")
                    onSelectTab(TAB_CHALLENGE)
                },
                onAddUrlPath = { viewModel.addBlockedUrlPath(it) },
                onRequestRemoveUrlPath = { path ->
                    viewModel.startChallenge("remove_url_path", path, "Remove URL path $path")
                    onSelectTab(TAB_CHALLENGE)
                },
                onAddInstagramKeyword = { viewModel.addInstagramBlockedKeyword(it) },
                onRequestRemoveInstagramKeyword = { word ->
                    viewModel.startChallenge("remove_instagram_keyword", word, "Remove Instagram word '$word'")
                    onSelectTab(TAB_CHALLENGE)
                },
                onAddInstagramProfile = { viewModel.addInstagramBlockedProfile(it) },
                onRequestRemoveInstagramProfile = { profile ->
                    viewModel.startChallenge("remove_instagram_profile", profile, "Remove Instagram profile @$profile")
                    onSelectTab(TAB_CHALLENGE)
                }
            )
        }
        TAB_CHALLENGE -> {
            val challengeArtwork by viewModel.challengeArtwork.collectAsState()
            ChallengeRunnerScreen(
                challenge = challenge,
                photoFirstChallenge = photoFirstChallenge,
                artwork = challengeArtwork,
                nowEpochSec = nowEpochSec,
                devSkipEnabled = viewModel.devSkipEnabled,
                photoVerifierStatus = viewModel.photoVerifierStatus(),
                photoVerifierDetail = viewModel.photoVerifierDetail(),
                onVerifyChallengePhoto = { bmp, key -> viewModel.verifyChallengePhoto(bmp, key) },
                onSelectPhotoFirstSlot = { viewModel.selectPhotoFirstSlot(it) },
                onReplacePhotoFirstSlot = { idx, key -> viewModel.replacePhotoFirstSlot(idx, key) },
                onPhotoFirstVerified = { viewModel.markPhotoFirstVerified(it) },
                onSkipPhotoFirst = { viewModel.skipPhotoFirstToQuotes() },
                onCancelPhotoFirst = { viewModel.cancelPhotoFirstChallenge() },
                onUnloadPhotoVerifier = { viewModel.unloadPhotoChallengeVerifier() },
                onAudioListened = { viewModel.submitAudioListened() },
                onSubmitTyped = { viewModel.submitTypedSegment(it) },
                onSubmitSpoken = { t, d -> viewModel.submitSpokenTranscript(t, d) },
                onSkipMicOnce = { viewModel.skipMicOnce() },
                onDevSkip = { viewModel.devSkipStep() },
                onCancel = { viewModel.cancelChallenge() }
            )
        }
        TAB_YT_REELS -> {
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
                onResumePause = { viewModel.resumePausedYoutubeAndReels() },
                onEnableYoutubeGuard = { viewModel.reEnableYoutubeGuard() },
                onManualCheck = { u, t, d -> viewModel.evaluateYoutubeManual(u, t, d) }
            )
        }
        TAB_SETUP -> {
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
                onRequestUninstall = {
                    viewModel.startChallenge("uninstall", "launch_uninstaller", "Uninstall Android Guardian")
                    onSelectTab(TAB_CHALLENGE)
                },
                onRequestReleaseDeviceOwner = {
                    viewModel.startChallenge("uninstall", "release_only", "Release Device Owner")
                    onSelectTab(TAB_CHALLENGE)
                },
                onPrepareFastDevUninstall = { viewModel.prepareFastDevUninstall() }
            )
        }
    }
}
