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
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import com.androidguardian.data.GuardianRepository
import com.androidguardian.service.AccessibilitySelfHealer
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.ui.GuardianViewModel
import com.androidguardian.ui.screens.BlocklistScreen
import com.androidguardian.ui.screens.ChallengeRunnerScreen
import com.androidguardian.ui.screens.DashboardScreen
import com.androidguardian.ui.screens.OnboardingScreen
import com.androidguardian.ui.screens.YoutubeReelsScreen
import com.androidguardian.ui.theme.AndroidGuardianTheme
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
            NavTab("Blocklist", Icons.Default.Block),
            NavTab("Challenge", Icons.Default.MenuBook),
            NavTab("YT/Reels", Icons.Default.PlayCircle),
            NavTab("Setup", Icons.Default.Checklist)
        )

        setContent {
            AndroidGuardianTheme {
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }
                var nowEpochSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }

                val state by viewModel.state.collectAsState()
                val challenge by viewModel.challenge.collectAsState()
                val evalLog by viewModel.evalLog.collectAsState()
                val activePlayback by viewModel.activePlayback.collectAsState()
                val notificationAccessGranted by viewModel.notificationAccessGranted.collectAsState()
                val notificationListenerConnected by viewModel.notificationListenerConnected.collectAsState()
                val accessibilityAccessGranted by viewModel.accessibilityAccessGranted.collectAsState()
                val accessibilityConnected by viewModel.accessibilityConnected.collectAsState()
                val deviceOwnerStatus by viewModel.deviceOwnerStatus.collectAsState()
                val setupCheck by viewModel.setupCheck.collectAsState()
                val banner by viewModel.bannerMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1_000L)
                        nowEpochSec = System.currentTimeMillis() / 1000L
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

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar {
                            tabs.forEachIndexed { idx, tab ->
                                NavigationBarItem(
                                    selected = selectedTab == idx,
                                    onClick = { selectedTab = idx },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) }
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
                                    selectedTab = 2
                                },
                                onActivateOverride = { viewModel.activateYoutubeOverride(it) },
                                onOpenYoutubeHistory = { selectedTab = 3 }
                            )
                            1 -> BlocklistScreen(
                                state = state,
                                onAddCustomPackage = { viewModel.addCustomPackage(it) },
                                onAddDomain = { viewModel.addBlockedDomain(it) }
                            )
                            2 -> ChallengeRunnerScreen(
                                challenge = challenge,
                                nowEpochSec = nowEpochSec,
                                devSkipEnabled = viewModel.devSkipEnabled,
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
                            3 -> YoutubeReelsScreen(
                                state = state,
                                budgetStatus = budgetStatus,
                                nowEpochSec = nowEpochSec,
                                evalLog = evalLog,
                                activePlayback = activePlayback,
                                notificationAccessGranted = notificationAccessGranted,
                                notificationListenerConnected = notificationListenerConnected,
                                onRequestDisableYoutubeGuard = {
                                    viewModel.startChallenge("disable_youtube_guard", "", "Disable YouTube Guard")
                                    selectedTab = 2
                                },
                                onManualCheck = { u, t, d -> viewModel.evaluateYoutubeManual(u, t, d) }
                            )
                            4 -> OnboardingScreen(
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
                                    selectedTab = 2
                                },
                                onRequestReleaseDeviceOwner = {
                                    viewModel.startChallenge("uninstall", "", "Release Device Owner")
                                    selectedTab = 2
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
