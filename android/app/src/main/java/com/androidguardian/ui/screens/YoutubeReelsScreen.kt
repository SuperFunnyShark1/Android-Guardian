package com.androidguardian.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.androidguardian.ui.theme.GuardianIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidguardian.data.ActiveYoutubePlayback
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.service.GuardianDnsVpnService
import com.androidguardian.service.YouTubeBypassScanResult
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.OutlinedGuardianText
import com.androidguardian.ui.theme.guardianCardColors
import uniffi.guardian_bridge.BudgetStatusDto

@Composable
fun YoutubeReelsScreen(
    state: GuardianState,
    budgetStatus: BudgetStatusDto,
    nowEpochSec: Long,
    evalLog: List<EvalLogEntry>,
    activePlayback: ActiveYoutubePlayback?,
    notificationAccessGranted: Boolean,
    notificationListenerConnected: Boolean,
    youtubeBypassScan: YouTubeBypassScanResult = YouTubeBypassScanResult(),
    vpnActive: Boolean = false,
    vpnRevoked: Boolean = false,
    privateDnsActiveOnNetwork: Boolean = false,
    clockTamperDetected: Boolean = false,
    onRefreshBypassScan: () -> Unit = {},
    onAllowBypassPackage: (String) -> Unit = {},
    onBlockBypassPackage: (String) -> Unit = {},
    onResumePause: () -> Unit = {},
    onEnableYoutubeGuard: () -> Unit = {},
    onManualCheck: (String, String, String) -> Unit
) {
    val context = LocalContext.current
    val semantics = LocalGuardianColors.current
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }
    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var descInput by remember { mutableStateOf("") }
    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            runCatching {
                context.startService(
                    Intent(context, GuardianDnsVpnService::class.java).apply {
                        action = GuardianDnsVpnService.ACTION_START
                    }
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedGuardianText("YouTube AI & Reels Limits", style = MaterialTheme.typography.headlineSmall)

        if (!notificationAccessGranted) {
            Card(
                colors = guardianCardColors(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.90f)),
                border = cardBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(GuardianIcons.Warning, contentDescription = null, tint = semantics.accent)
                        Text(
                            "Notification Access Not Enabled",
                            style = MaterialTheme.typography.titleMedium,
                            color = semantics.accent
                        )
                    }
                    Text(
                        "YouTube video detection & background playback timing require Notification Access.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        }
                    ) {
                        Text("Open Notification Access")
                    }
                }
            }
        }

        // YouTube AI Guard & Live Timer card
        val usedSecs = budgetStatus.usedSecs.toLong().coerceAtLeast(0L)
        val limitSecs = budgetStatus.limitSecs.toLong().coerceAtLeast(1L)
        val ytProgress = (usedSecs.toFloat() / limitSecs.toFloat()).coerceIn(0f, 1f)
        val ytResetSecs = budgetStatus.resetsAt?.let { it.toLong() - nowEpochSec }?.coerceAtLeast(0L) ?: 0L

        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("YouTube AI Guard & Live Timer", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.youtubeGuardEnabled) {
                        val conn = if (notificationListenerConnected) "Listener connected" else "Waiting for listener"
                        "Enabled (CatGuard ONNX + ML Kit • $conn)"
                    } else {
                        "Disabled"
                    },
                    color = if (state.youtubeGuardEnabled) semantics.success else semantics.danger,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${formatMmSs(usedSecs)} / ${formatMmSs(limitSecs)} used" +
                        if (budgetStatus.blockingActive) " • CAP REACHED" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (budgetStatus.blockingActive) semantics.danger else MaterialTheme.colorScheme.onSurface
                )
                LinearProgressIndicator(progress = { ytProgress }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = if (budgetStatus.resetsAt != null) {
                        "Resets in ${formatHhMmSs(ytResetSecs)}"
                    } else {
                        "6h window starts on first unproductive video"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (activePlayback != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Currently Detected (${if (activePlayback.isPlaying) "Playing" else "Paused"})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = semantics.accent
                                )
                                VerdictPill(
                                    isClassifying = activePlayback.isClassifying,
                                    block = activePlayback.block,
                                    probability = activePlayback.probability
                                )
                            }
                            Text(
                                text = activePlayback.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (activePlayback.channelName.isNotBlank()) {
                                Text(
                                    text = activePlayback.channelName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = when {
                                    activePlayback.isClassifying -> "Running CatGuard AI..."
                                    activePlayback.countsTowardTimer -> "Counts toward timer (foreground & background)"
                                    activePlayback.block == false -> "Allowed (productive) — timer does not advance"
                                    else -> activePlayback.reason ?: "Detected"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (state.isPaused(nowEpochSec)) {
                    val remSecs = ((state.pausedUntilEpochSec ?: nowEpochSec) - nowEpochSec).coerceAtLeast(0L)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "YouTube & Reels paused (${formatMmSs(remSecs)} left)",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.accent
                        )
                        OutlinedButton(
                            onClick = onResumePause,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.success)
                        ) {
                            Text("Resume Now")
                        }
                    }
                } else if (!state.youtubeGuardEnabled) {
                    OutlinedButton(
                        onClick = onEnableYoutubeGuard,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.success)
                    ) {
                        Text("Enable YouTube Guard")
                    }
                }
            }
        }

        // Six-Layer YouTube Anti-Bypass & Local DNS VPN card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("YouTube Alternative Anti-Bypass", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = onRefreshBypassScan,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent)
                    ) {
                        Text("Re-scan")
                    }
                }
                Text(
                    text = "Blocks ReVanced, Vanced, NewPipe, LibreTube, Grayjay, SmartTube, MicroG/GmsCore, custom YouTube intent handlers, and 49 Invidious/Piped proxy domains.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (clockTamperDetected) {
                    Text(
                        text = "Clock tampering detected (>300s jump) — budget & cooldown clamped to monotonic clock.",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.danger
                    )
                }

                if (vpnRevoked) {
                    Text(
                        text = "Local DNS VPN was revoked by OS or another VPN — Accessibility URL proxy blocking escalated.",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.danger
                    )
                } else if (privateDnsActiveOnNetwork) {
                    Text(
                        text = "Private DNS (DoT) is active on this network. Local DNS VPN is bypassed by DoT; Accessibility + CleanBrowsing DoT remain active.",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.accent
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (vpnActive) {
                                GuardianDnsVpnService.stopIfRunning(context)
                            } else {
                                val prep = VpnService.prepare(context)
                                if (prep == null) {
                                    runCatching {
                                        context.startService(
                                            Intent(context, GuardianDnsVpnService::class.java).apply {
                                                action = GuardianDnsVpnService.ACTION_START
                                            }
                                        )
                                    }
                                } else {
                                    vpnPermissionLauncher.launch(prep)
                                }
                            }
                        }
                    ) {
                        Text(if (vpnActive) "Stop Local DNS Filter" else "Start Local DNS Filter (VPN)")
                    }
                }

                if (youtubeBypassScan.detectedEntries.isEmpty()) {
                    Text(
                        text = "0 YouTube alternative/patcher apps detected on device.",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.success
                    )
                } else {
                    Text(
                        text = "Detected & Blocked Alternatives (${youtubeBypassScan.detectedEntries.size}):",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.danger,
                        fontWeight = FontWeight.SemiBold
                    )
                    youtubeBypassScan.detectedEntries.forEach { app ->
                        Text(
                            text = "• ${app.appLabel} (${app.packageName}) — ${app.reason}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                if (youtubeBypassScan.observeAlerts.isNotEmpty()) {
                    Text(
                        text = "Observe Alerts (Verify before blocking):",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                    youtubeBypassScan.observeAlerts.forEach { alert ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(alert.appLabel, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "${alert.packageName} • ${alert.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { onAllowBypassPackage(alert.packageName) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent)
                                ) {
                                    Text("Allow")
                                }
                                OutlinedButton(
                                    onClick = { onBlockBypassPackage(alert.packageName) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.danger)
                                ) {
                                    Text("Block")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fixed Instagram Reels Limit card (hardcoded 40 / 6h)
        val reelsStatus = state.reelsStatusAt(nowEpochSec)
        val reelsProgress = (reelsStatus.used.toFloat() / GuardianStateStore.REELS_HARD_LIMIT.toFloat()).coerceIn(0f, 1f)
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Instagram Reels Limit (Fixed)", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${reelsStatus.used} / ${reelsStatus.limit} Reels (6h window)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (reelsStatus.limitReached) semantics.danger else semantics.success
                    )
                    Text(
                        if (reelsStatus.limitReached) "LIMIT REACHED" else "Active",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (reelsStatus.limitReached) semantics.danger else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LinearProgressIndicator(progress = { reelsProgress }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = reelsStatus.resetsAtEpochSec?.let {
                        "Resets in ${formatHhMmSs((it - nowEpochSec).coerceAtLeast(0L))}"
                    } ?: "Window starts on first Reel watched",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Hard limit (${GuardianStateStore.REELS_HARD_LIMIT} every 6 hours) — cannot be adjusted.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Detected Video History card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Detected Video History", style = MaterialTheme.typography.titleMedium)
                if (evalLog.isEmpty()) {
                    Text(
                        "No detected videos yet. Play a video in YouTube or run a manual check below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val entries = evalLog.take(25)
                    entries.forEachIndexed { idx, entry ->
                        val statusColor = if (entry.block) semantics.danger else semantics.success
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(statusColor.copy(alpha = 0.18f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = if (entry.block) "BLOCKED" else "ALLOWED",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = statusColor
                                    )
                                }
                                Text(
                                    text = "AI: ${formatAiProbabilityPercent(entry.score)} • ${formatTimeOfDay(entry.timestampEpochSec)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = entry.title.ifBlank { entry.videoId },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val subline = buildString {
                                if (entry.channelName.isNotBlank()) {
                                    append(entry.channelName)
                                    append(" • ")
                                }
                                append(entry.videoId)
                                if (entry.reason.isNotBlank()) {
                                    append(" • ")
                                    append(entry.reason)
                                }
                            }
                            Text(
                                text = subline,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (idx < entries.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        }
                    }
                }
            }
        }

        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Manual Video Check (Full ONNX AI)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("YouTube URL or Video ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("Title (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = descInput,
                    onValueChange = { descInput = it },
                    label = { Text("Description snippet (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onManualCheck(urlInput, titleInput, descInput) },
                    enabled = urlInput.isNotBlank() || titleInput.isNotBlank()
                ) {
                    Text("Evaluate Video")
                }
            }
        }
    }
}
