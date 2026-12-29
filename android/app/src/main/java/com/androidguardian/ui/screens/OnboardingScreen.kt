package com.androidguardian.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.androidguardian.ui.theme.AccentAmber

@Composable
fun OnboardingScreen() {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Permissions & Setup", style = MaterialTheme.typography.headlineSmall)

        ChecklistCard(
            title = "1. Accessibility Service",
            description = "Scoped strictly to TikTok, X/Twitter, Reddit, Instagram, YouTube, and common mobile browsers.",
            actionLabel = "Open Accessibility Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        ChecklistCard(
            title = "2. Notification Listener",
            description = "Tracks active YouTube MediaSession playback (PLAYING vs PAUSED) without polling or wake locks.",
            actionLabel = "Open Notification Access"
        ) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        ChecklistCard(
            title = "3. Battery Unrestricted",
            description = "Prevents Android from killing the background guards during long sessions.",
            actionLabel = "Open Battery Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        ChecklistCard(
            title = "4. Private DNS Setup",
            description = "Configure CleanBrowsing Adult/Family hostname in system Private DNS settings.",
            actionLabel = "Open Wireless Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Pending Real Galaxy S25 FE Verification",
                    style = MaterialTheme.typography.titleMedium,
                    color = AccentAmber
                )
                Text("• Developer Options -> USB Debugging", style = MaterialTheme.typography.bodyMedium)
                Text("• One UI -> Never auto sleeping apps", style = MaterialTheme.typography.bodyMedium)
                Text("• Offline SpeechRecognizer accuracy (EXTRA_PREFER_OFFLINE)", style = MaterialTheme.typography.bodyMedium)
                Text("• Live Instagram Reels view IDs vs assets/reels_selectors.json", style = MaterialTheme.typography.bodyMedium)
                Text("• arm64-v8a live test & 16 KB page-size runtime check", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ChecklistCard(
    title: String,
    description: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onClick) {
                Text(actionLabel)
            }
        }
    }
}
