package com.androidguardian.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.androidguardian.data.GuardianState
import com.androidguardian.ui.theme.AccentAmber
import com.androidguardian.ui.theme.AccentEmerald
import uniffi.guardian_bridge.BudgetStatusDto

@Composable
fun DashboardScreen(
    state: GuardianState,
    budgetStatus: BudgetStatusDto,
    nowEpochSec: Long,
    onRequestPause: () -> Unit,
    onActivateOverride: (String) -> Unit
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
        Text("Android Guardian", style = MaterialTheme.typography.headlineSmall)

        // Protection status card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        val remMins = ((state.pausedUntilEpochSec ?: nowEpochSec) - nowEpochSec).coerceAtLeast(0) / 60
                        "Resumes in ~${remMins}m."
                    } else {
                        "App blocker, YouTube budget, and Reels guard active."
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
        val usedMins = (budgetStatus.usedSecs / 60uL).toInt()
        val limitMins = (budgetStatus.limitSecs / 60uL).toInt().coerceAtLeast(1)
        val progress = (budgetStatus.usedSecs.toFloat() / budgetStatus.limitSecs.coerceAtLeast(1uL).toFloat()).coerceIn(0f, 1f)
        val resetSecs = budgetStatus.resetsAt?.let { it.toLong() - nowEpochSec }?.coerceAtLeast(0L) ?: 0L
        val resetHrs = resetSecs / 3600L
        val resetMins = (resetSecs % 3600L) / 60L

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("YouTube Budget (6h window)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "$usedMins / $limitMins min used" + if (budgetStatus.blockingActive) " • CAP REACHED" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (budgetStatus.blockingActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = if (budgetStatus.resetsAt != null) "Resets in ${resetHrs}h ${resetMins}m" else "Window starts on first unproductive video",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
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

        // Blocked apps & Reels summary
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Blocked Apps", style = MaterialTheme.typography.titleMedium)
                    Text("${state.blockedPackages.size} apps", style = MaterialTheme.typography.bodyMedium, color = AccentAmber)
                    Text("TikTok, X, Reddit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Instagram Reels", style = MaterialTheme.typography.titleMedium)
                    Text("${state.reelsWatchedToday} / ${state.reelsDailyLimit}", style = MaterialTheme.typography.bodyMedium, color = AccentEmerald)
                    Text("Today's cap", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
