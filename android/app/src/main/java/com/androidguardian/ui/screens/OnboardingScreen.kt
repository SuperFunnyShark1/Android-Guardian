package com.androidguardian.ui.screens

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.androidguardian.service.GuardianDeviceAdminReceiver
import com.androidguardian.ui.theme.AccentAmber
import com.androidguardian.ui.theme.AccentEmerald

@Composable
fun OnboardingScreen(
    accessibilityAccessGranted: Boolean = false,
    accessibilityConnected: Boolean = false,
    notificationAccessGranted: Boolean = false,
    notificationListenerConnected: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val dpm = remember { context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager }
    val adminComponent = remember { ComponentName(context, GuardianDeviceAdminReceiver::class.java) }
    var deviceAdminActive by remember { mutableStateOf(dpm.isAdminActive(adminComponent)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                deviceAdminActive = dpm.isAdminActive(adminComponent)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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
            description = "Scoped strictly to blocked apps, Instagram Reels, YouTube, and supported browsers.",
            statusText = when {
                accessibilityConnected -> "Enabled & Connected"
                accessibilityAccessGranted -> "Enabled (Connecting...)"
                else -> "Not Enabled"
            },
            statusOk = accessibilityAccessGranted || accessibilityConnected,
            actionLabel = "Open Accessibility Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        ChecklistCard(
            title = "2. Notification Listener",
            description = "Tracks active YouTube MediaSession playback (foreground & background) without wake locks.",
            statusText = when {
                notificationListenerConnected -> "Enabled & Connected"
                notificationAccessGranted -> "Enabled (Connecting...)"
                else -> "Not Enabled"
            },
            statusOk = notificationAccessGranted || notificationListenerConnected,
            actionLabel = "Open Notification Access"
        ) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        ChecklistCard(
            title = "3. Battery Unrestricted",
            description = "Prevents Android from killing the background guards during long sessions.",
            statusText = null,
            statusOk = true,
            actionLabel = "Open Battery Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        ChecklistCard(
            title = "4. Private DNS Setup",
            description = "Configure CleanBrowsing Adult/Family hostname in system Private DNS settings.",
            statusText = null,
            statusOk = true,
            actionLabel = "Open Wireless Settings"
        ) {
            context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("5. Uninstall Friction (Optional)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Opt-in Device Admin toggle (OFF by default). Adds an extra system confirmation before uninstall. No wipe/lock policies requested.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = deviceAdminActive,
                    onCheckedChange = { enable ->
                        if (enable) {
                            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                                putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Optional uninstall friction for Android Guardian. No destructive policies are requested."
                                )
                            }
                            runCatching { context.startActivity(intent) }
                        } else {
                            runCatching { dpm.removeActiveAdmin(adminComponent) }
                            deviceAdminActive = dpm.isAdminActive(adminComponent)
                        }
                    }
                )
            }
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
    statusText: String?,
    statusOk: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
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
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (statusText != null) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (statusOk) AccentEmerald else AccentAmber
                    )
                }
            }
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onClick) {
                Text(actionLabel)
            }
        }
    }
}
