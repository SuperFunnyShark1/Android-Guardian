package com.androidguardian.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidguardian.data.GuardianState
import com.androidguardian.ui.EvalLogEntry
import com.androidguardian.ui.theme.AccentEmerald

@Composable
fun YoutubeReelsScreen(
    state: GuardianState,
    evalLog: List<EvalLogEntry>,
    onRequestDisableYoutubeGuard: () -> Unit,
    onManualCheck: (String, String, String) -> Unit,
    onUpdateReelsLimit: (Int) -> Unit
) {
    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var descInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("YouTube AI & Reels Limits", style = MaterialTheme.typography.headlineSmall)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("YouTube AI Guard", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.youtubeGuardEnabled) "Enabled (CatGuard Tier-1 rules + ML Kit translation)"
                    else "Disabled",
                    color = if (state.youtubeGuardEnabled) AccentEmerald else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (state.youtubeGuardEnabled) {
                    OutlinedButton(onClick = onRequestDisableYoutubeGuard) {
                        Text("Disable Guard (Challenge-gated)")
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Instagram Reels Daily Limit", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${state.reelsDailyLimit} Reels / day", style = MaterialTheme.typography.bodyMedium)
                    Text("Watched today: ${state.reelsWatchedToday}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = state.reelsDailyLimit.toFloat(),
                    onValueChange = { onUpdateReelsLimit(it.toInt()) },
                    valueRange = 0f..60f
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Manual Video Check", style = MaterialTheme.typography.titleMedium)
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

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Recent Evaluations", style = MaterialTheme.typography.titleMedium)
                if (evalLog.isEmpty()) {
                    Text("No evaluations yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    evalLog.take(10).forEach { entry ->
                        Text(
                            text = "${if (entry.block) "BLOCK" else "ALLOW"} • ${entry.videoId} — ${entry.reason}",
                            color = if (entry.block) MaterialTheme.colorScheme.error else AccentEmerald,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}
