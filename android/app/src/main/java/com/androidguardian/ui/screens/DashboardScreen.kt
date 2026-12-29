package com.androidguardian.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidguardian.R
import com.androidguardian.data.ActiveYoutubePlayback
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.ui.theme.AccentAmber
import com.androidguardian.ui.theme.AccentEmerald
import com.androidguardian.ui.theme.DangerCrimson
import uniffi.guardian_bridge.BudgetStatusDto

@Composable
fun DashboardScreen(
    state: GuardianState,
    budgetStatus: BudgetStatusDto,
    nowEpochSec: Long,
    activePlayback: ActiveYoutubePlayback?,
    evalLog: List<EvalLogEntry>,
    notificationAccessGranted: Boolean,
    notificationListenerConnected: Boolean,
    onRequestPause: () -> Unit,
    onActivateOverride: (String) -> Unit,
    onOpenYoutubeHistory: () -> Unit
) {
    val context = LocalContext.current
    val isPaused = state.isPaused(nowEpochSec)
    var overrideUrl by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_guardian_logo),
                contentDescription = "Android Guardian Logo",
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Text("Android Guardian", style = MaterialTheme.typography.headlineSmall)
        }

        if (!notificationAccessGranted) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = AccentAmber
                        )
                        Text(
                            "Notification Access Required for YouTube",
                            style = MaterialTheme.typography.titleMedium,
                            color = AccentAmber
                        )
                    }
                    Text(
                        "Enable Notification Access so Android Guardian can detect YouTube foreground and background playback and run the AI timer.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        }
                    ) {
                        Text("Enable Notification Access")
                    }
                }
            }
        }

        // Protection status card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = if (isPaused) AccentAmber else AccentEmerald
                    )
                    Text(
                        text = if (isPaused) "Protection Paused" else "Protection Active",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = if (isPaused) {
                        val remSecs = ((state.pausedUntilEpochSec ?: nowEpochSec) - nowEpochSec).coerceAtLeast(0L)
                        "Resumes in ${formatMmSs(remSecs)}."
                    } else {
                        val listenerLabel = when {
                            notificationListenerConnected -> "YT tracker connected"
                            notificationAccessGranted -> "YT tracker binding..."
                            else -> "YT tracker needs permission"
                        }
                        "App blocker, YouTube budget, and Reels guard active ($listenerLabel)."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isPaused) {
                    OutlinedButton(onClick = onRequestPause) {
                        Text("Pause 15 min (Challenge-gated)")
                    }
                }
            }
        }

        // YouTube 40m / 6h budget card
        val usedSecs = budgetStatus.usedSecs.toLong().coerceAtLeast(0L)
        val limitSecs = budgetStatus.limitSecs.toLong().coerceAtLeast(1L)
        val progress = (usedSecs.toFloat() / limitSecs.toFloat()).coerceIn(0f, 1f)
        val resetSecs = budgetStatus.resetsAt?.let { it.toLong() - nowEpochSec }?.coerceAtLeast(0L) ?: 0L

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("YouTube Budget (6h window)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${formatMmSs(usedSecs)} / ${formatMmSs(limitSecs)} used" +
                        if (budgetStatus.blockingActive) " • CAP REACHED" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (budgetStatus.blockingActive) DangerCrimson else MaterialTheme.colorScheme.onSurface
                )
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = if (budgetStatus.resetsAt != null) {
                        "Resets in ${formatHhMmSs(resetSecs)}"
                    } else {
                        "Window starts on first unproductive video"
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
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (activePlayback.isPlaying) "NOW PLAYING" else "PAUSED",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (activePlayback.isPlaying) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant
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
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    activePlayback.isClassifying -> "Analyzing with CatGuard AI..."
                                    activePlayback.countsTowardTimer -> "Unproductive • timer counting (+1s/s)"
                                    activePlayback.block == false -> "Productive • timer paused"
                                    else -> activePlayback.reason ?: "Detected"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))
                Text("1-Video Override (4-day cooldown)", style = MaterialTheme.typography.labelMedium)
                if (budgetStatus.overrideAvailable) {
                    OutlinedTextField(
                        value = overrideUrl,
                        onValueChange = { overrideUrl = it },
                        label = { Text("YouTube URL or 11-char ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onActivateOverride(overrideUrl)
                            overrideUrl = ""
                        },
                        enabled = overrideUrl.isNotBlank()
                    ) {
                        Text("Activate 1-Video Override")
                    }
                } else {
                    val cooldownHrs = budgetStatus.overrideAvailableAt?.let {
                        ((it.toLong() - nowEpochSec).coerceAtLeast(0L)) / 3600L
                    } ?: 0L
                    Text(
                        text = "Active: ${budgetStatus.overrideVideoId ?: "none"} • Next available in ~${cooldownHrs}h",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Latest detected videos preview
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Latest Detected Videos", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onOpenYoutubeHistory) {
                        Text("View All")
                    }
                }
                if (evalLog.isEmpty()) {
                    Text(
                        "No YouTube videos detected yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    evalLog.take(3).forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = entry.title.ifBlank { entry.videoId },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "AI ${formatAiProbabilityPercent(entry.score)} • ${formatTimeOfDay(entry.timestampEpochSec)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            VerdictPill(
                                isClassifying = false,
                                block = entry.block,
                                probability = entry.score
                            )
                        }
                    }
                }
            }
        }

        // Blocked apps & Reels summary
        val reelsStatus = state.reelsStatusAt(nowEpochSec)
        val extraPackagesCount = (state.blockedPackages.size - GuardianStateStore.PERMANENT_BLOCKED_PACKAGES.size).coerceAtLeast(0)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Blocked Apps", style = MaterialTheme.typography.titleMedium)
                    Text("${state.blockedPackages.size} locked", style = MaterialTheme.typography.bodyMedium, color = AccentAmber)
                    Text(
                        "4 permanent + $extraPackagesCount custom",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Instagram Reels", style = MaterialTheme.typography.titleMedium)
                    Text("${reelsStatus.used} / ${reelsStatus.limit}", style = MaterialTheme.typography.bodyMedium, color = AccentEmerald)
                    val reelsResetText = reelsStatus.resetsAtEpochSec?.let {
                        "Resets in ${formatHhMmSs((it - nowEpochSec).coerceAtLeast(0L))}"
                    } ?: "6h rolling window"
                    Text(
                        reelsResetText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Private DNS helper card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Private DNS Helper (CleanBrowsing)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Set in Settings -> Connections -> More connection settings -> Private DNS:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DnsCopyRow(context, "Adult Filter", "adult-filter-dns.cleanbrowsing.org")
                DnsCopyRow(context, "Family Filter", "family-filter-dns.cleanbrowsing.org")
            }
        }
    }
}

@Composable
internal fun VerdictPill(
    isClassifying: Boolean,
    block: Boolean?,
    probability: Float?
) {
    val (label, bgColor) = when {
        isClassifying || block == null -> "ANALYZING" to AccentAmber
        block -> "BLOCKED${probability?.let { " ${formatAiProbabilityPercent(it)}" }.orEmpty()}" to DangerCrimson
        else -> "ALLOWED${probability?.let { " ${formatAiProbabilityPercent(it)}" }.orEmpty()}" to AccentEmerald
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor.copy(alpha = 0.18f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = bgColor
        )
    }
}

@Composable
private fun DnsCopyRow(context: Context, label: String, host: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = AccentAmber)
            Text(host, style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(onClick = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, host))
            Toast.makeText(context, "Copied $host", Toast.LENGTH_SHORT).show()
        }) {
            Icon(Icons.Default.ContentCopy, contentDescription = "Copy DNS hostname")
        }
    }
}
