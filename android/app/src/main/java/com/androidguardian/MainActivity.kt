package com.androidguardian

import android.content.ComponentCallbacks2
import android.os.Bundle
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.androidguardian.ui.GuardianViewModel
import com.androidguardian.ui.screens.BlocklistScreen
import com.androidguardian.ui.screens.ChallengeRunnerScreen
import com.androidguardian.ui.screens.DashboardScreen
import com.androidguardian.ui.screens.OnboardingScreen
import com.androidguardian.ui.screens.YoutubeReelsScreen
import com.androidguardian.ui.theme.AndroidGuardianTheme
import com.androidguardian.youtube.MlKitCatGuardPipeline

private data class NavTab(val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {
    private val viewModel: GuardianViewModel by viewModels()
    private val catGuardPipeline: MlKitCatGuardPipeline by lazy {
        MlKitCatGuardPipeline(applicationContext)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            catGuardPipeline.trimMemory()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        catGuardPipeline.close()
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
                val state by viewModel.state.collectAsState()
                val challenge by viewModel.challenge.collectAsState()
                val evalLog by viewModel.evalLog.collectAsState()
                val banner by viewModel.bannerMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(banner) {
                    if (banner != null) {
                        snackbarHostState.showSnackbar(banner!!)
                        viewModel.clearBanner()
                    }
                }

                LaunchedEffect(selectedTab) {
                    viewModel.checkChallengeExpiry()
                }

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
                        val now = viewModel.nowEpochSec()
                        when (selectedTab) {
                            0 -> DashboardScreen(
                                state = state,
                                budgetStatus = viewModel.currentBudgetStatus(),
                                nowEpochSec = now,
                                onRequestPause = {
                                    viewModel.startChallenge("pause", "15", "Pause protection 15m")
                                    selectedTab = 2
                                },
                                onActivateOverride = { viewModel.activateYoutubeOverride(it) }
                            )
                            1 -> BlocklistScreen(
                                state = state,
                                onTogglePackage = { viewModel.toggleBlockedPackage(it) },
                                onAddCustomPackage = { viewModel.addCustomPackage(it) },
                                onAddDomain = { viewModel.addBlockedDomain(it) },
                                onRequestRemoveDomain = { domain ->
                                    viewModel.startChallenge("remove_domain", domain, "Remove $domain")
                                    selectedTab = 2
                                }
                            )
                            2 -> ChallengeRunnerScreen(
                                challenge = challenge,
                                nowEpochSec = now,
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
                                evalLog = evalLog,
                                onRequestDisableYoutubeGuard = {
                                    viewModel.startChallenge("disable_youtube_guard", "", "Disable YouTube Guard")
                                    selectedTab = 2
                                },
                                onManualCheck = { u, t, d -> viewModel.evaluateYoutubeManual(u, t, d) },
                                onUpdateReelsLimit = { viewModel.updateReelsDailyLimit(it) }
                            )
                            4 -> OnboardingScreen()
                        }
                    }
                }
            }
        }
    }
}
