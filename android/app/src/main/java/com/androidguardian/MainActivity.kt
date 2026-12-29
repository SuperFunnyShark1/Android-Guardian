package com.androidguardian

import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.os.Bundle
import android.service.notification.NotificationListenerService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.androidguardian.data.GuardianRepository
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.ui.GuardianViewModel
import com.androidguardian.ui.screens.BlocklistScreen
import com.androidguardian.ui.screens.ChallengeRunnerScreen
import com.androidguardian.ui.screens.DashboardScreen
import com.androidguardian.ui.screens.OnboardingScreen
import com.androidguardian.ui.screens.QuoteOfTheDayScreen
import com.androidguardian.ui.screens.YoutubeReelsScreen
import com.androidguardian.ui.theme.AndroidGuardianTheme
import com.androidguardian.ui.theme.ChEmber
import com.androidguardian.ui.theme.ChMuted
import com.androidguardian.ui.theme.ChSidebarBlack
import com.androidguardian.ui.theme.ChText
import com.androidguardian.ui.theme.GuardianThemeMode
import com.androidguardian.ui.theme.QotdGoldDeep
import com.androidguardian.ui.theme.QotdInk
import com.androidguardian.ui.theme.QotdMuted
import com.androidguardian.ui.theme.QotdSidebar
import com.androidguardian.ui.theme.SurfaceSlate
import kotlinx.coroutines.delay

private data class NavTab(val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {
    private val viewModel: GuardianViewModel by viewModels()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            GuardianRepository.getInstance(applicationContext).trimMemory()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshFromDisk()
        val state = viewModel.state.value
        val nowSec = viewModel.nowEpochSec()
        if (state.isTamperGuardActive(nowSec)) {
            AccessibilitySelfHealer.attemptSelfHeal(applicationContext, state, nowSec)
        }
        viewModel.refreshServicePermissions()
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
            NavTab("Overview", Icons.Default.Dashboard),
            NavTab("Daily", Icons.Default.WbSunny),
            NavTab("Blocklist", Icons.Default.Block),
            NavTab("Challenge", Icons.Default.MenuBook),
            NavTab("YT/Reels", Icons.Default.PlayCircle),
            NavTab("Setup", Icons.Default.Checklist)
        )

        setContent {
            var selectedTab by rememberSaveable { mutableIntStateOf(0) }
            val challenge by viewModel.challenge.collectAsState()

            val themeMode = when {
                selectedTab == 1 -> GuardianThemeMode.QotdLight
                selectedTab == 3 && challenge != null -> GuardianThemeMode.ChallengeObsidian
                else -> GuardianThemeMode.DefaultDark
            }

            AndroidGuardianTheme(mode = themeMode) {
                var nowEpochSec by remember { mutableLongStateOf(viewModel.nowEpochSec()) }

                val state by viewModel.state.collectAsState()
                val evalLog by viewModel.evalLog.collectAsState()
                val activePlayback by viewModel.activePlayback.collectAsState()
                val notificationAccessGranted by viewModel.notificationAccessGranted.collectAsState()
                val notificationListenerConnected by viewModel.notificationListenerConnected.collectAsState()
                val accessibilityAccessGranted by viewModel.accessibilityAccessGranted.collectAsState()
                val accessibilityConnected by viewModel.accessibilityConnected.collectAsState()
                val deviceOwnerStatus by viewModel.deviceOwnerStatus.collectAsState()
                val setupCheck by viewModel.setupCheck.collectAsState()
                val youtubeBypassScan by viewModel.youtubeBypassScan.collectAsState()
                val vpnActive by viewModel.vpnActive.collectAsState()
                val vpnRevoked by viewModel.vpnRevoked.collectAsState()
                val clockTamperDetected by viewModel.clockTamperDetected.collectAsState()
                val qotdState by viewModel.qotdState.collectAsState()
                val qotdArtwork by viewModel.qotdArtwork.collectAsState()
                val qotdOffset by viewModel.qotdOffset.collectAsState()
                val challengeArtwork by viewModel.challengeArtwork.collectAsState()
                val banner by viewModel.bannerMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1_000L)
                        nowEpochSec = viewModel.nowEpochSec()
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
                }

                val budgetStatus = viewModel.budgetStatusAt(nowEpochSec)
                val navContainerColor = when (themeMode) {
                    GuardianThemeMode.QotdLight -> QotdSidebar
                    GuardianThemeMode.ChallengeObsidian -> ChSidebarBlack
                    GuardianThemeMode.DefaultDark -> SurfaceSlate
                }
                val navItemColors = when (themeMode) {
                    GuardianThemeMode.QotdLight -> NavigationBarItemDefaults.colors(
                        selectedIconColor = QotdGoldDeep,
                        selectedTextColor = QotdInk,
                        unselectedIconColor = QotdMuted,
                        unselectedTextColor = QotdMuted
                    )
                    GuardianThemeMode.ChallengeObsidian -> NavigationBarItemDefaults.colors(
                        selectedIconColor = ChEmber,
                        selectedTextColor = ChText,
                        unselectedIconColor = ChMuted,
                        unselectedTextColor = ChMuted
                    )
                    GuardianThemeMode.DefaultDark -> NavigationBarItemDefaults.colors()
                }

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar(containerColor = navContainerColor) {
                            tabs.forEachIndexed { idx, tab ->
                                NavigationBarItem(
                                    selected = selectedTab == idx,
                                    onClick = { selectedTab = idx },
                                    colors = navItemColors,
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            fontSize = 10.sp,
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
                        when (selectedTab) {
                            0 -> DashboardScreen(
                                state = state,
                                budgetStatus = budgetStatus,
                                nowEpochSec = nowEpochSec,
                                activePlayback = activePlayback,
                                evalLog = evalLog,
                                notificationAccessGranted = notificationAccessGranted,
                                notificationListenerConnected = notificationListenerConnected,
                                onRequestPause = {
                                    viewModel.startChallenge("pause", "15", "Pause protection 15m")
                                    selectedTab = 3
                                },
                                onActivateOverride = { viewModel.activateYoutubeOverride(it) },
                                onOpenYoutubeHistory = { selectedTab = 4 }
                            )
                            1 -> QuoteOfTheDayScreen(
                                qotd = qotdState,
                                artwork = qotdArtwork,
                                isCarriedToday = qotdState != null && state.qotdCommittedDayNum == qotdState?.dayNum,
                                offset = qotdOffset,
                                onStepOffset = { viewModel.stepQotdOffset(it) },
                                onResetToday = { viewModel.resetQotdToToday() },
                                onToggleCarryIntoToday = { viewModel.toggleCarryIntoToday(it) }
                            )
                            2 -> BlocklistScreen(
                                state = state,
                                onAddCustomPackage = { viewModel.addCustomPackage(it) },
                                onRequestRemovePackage = { pkg ->
                                    viewModel.startChallenge("remove_package", pkg, "Remove app $pkg")
                                    selectedTab = 3
                                },
                                onAddDomain = { viewModel.addBlockedDomain(it) },
                                onRequestRemoveDomain = { domain ->
                                    viewModel.startChallenge("remove_domain", domain, "Remove domain $domain")
                                    selectedTab = 3
                                },
                                onAddUrlPath = { viewModel.addBlockedUrlPath(it) },
                                onRequestRemoveUrlPath = { path ->
                                    viewModel.startChallenge("remove_url_path", path, "Remove URL path $path")
                                    selectedTab = 3
                                }
                            )
                            3 -> ChallengeRunnerScreen(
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
                            4 -> YoutubeReelsScreen(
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
                                    selectedTab = 3
                                },
                                onManualCheck = { u, t, d -> viewModel.evaluateYoutubeManual(u, t, d) }
                            )
                            5 -> OnboardingScreen(
                                state = state,
                                deviceOwnerStatus = deviceOwnerStatus,
                                setupCheck = setupCheck,
                                nowEpochSec = nowEpochSec,
                                accessibilityAccessGranted = accessibilityAccessGranted,
                                accessibilityConnected = accessibilityConnected,
                                notificationAccessGranted = notificationAccessGranted,
                                notificationListenerConnected = notificationListenerConnected,
                                onRefreshSetupChecks = { viewModel.refreshServicePermissions() },
                                onActivateTamperGuard = { viewModel.activateTamperGuardIfVerified() },
                                onSetPrivateDnsFilterMode = { viewModel.setPrivateDnsFilterMode(it) },
                                onSetProductionLockdownDebugging = { viewModel.setProductionLockdownDebugging(it) },
                                onSetProductionLockdownFactoryReset = { viewModel.setProductionLockdownFactoryReset(it) },
                                onRequestPauseProtection = {
                                    viewModel.startChallenge("pause", "15", "Pause protection 15m")
                                    selectedTab = 3
                                },
                                onRequestReleaseDeviceOwner = {
                                    viewModel.startChallenge("uninstall", "", "Release Device Owner")
                                    selectedTab = 3
                                },
                                onPrepareFastDevUninstall = { viewModel.prepareFastDevUninstall() }
                            )
                        }
                    }
                }
            }
        }
    }
}
