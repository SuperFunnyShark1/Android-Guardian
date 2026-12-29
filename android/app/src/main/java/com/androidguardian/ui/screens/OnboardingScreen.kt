package com.androidguardian.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.androidguardian.data.GuardianState
import com.androidguardian.data.PrivateDnsFilterMode
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.ui.theme.AccentAmber
import com.androidguardian.ui.theme.AccentEmerald
import com.androidguardian.ui.theme.DangerCrimson

@Composable
fun OnboardingScreen(
    state: GuardianState,
    deviceOwnerStatus: DeviceOwnerStatus,
    nowEpochSec: Long,
    accessibilityAccessGranted: Boolean = false,
    accessibilityConnected: Boolean = false,
    notificationAccessGranted: Boolean = false,
    notificationListenerConnected: Boolean = false,
    onSetPrivateDnsFilterMode: (PrivateDnsFilterMode) -> Unit = {},
    onSetProductionLockdownDebugging: (Boolean) -> Unit = {},
    onSetProductionLockdownFactoryReset: (Boolean) -> Unit = {},
    onRequestPauseProtection: () -> Unit = {},
    onRequestReleaseDeviceOwner: () -> Unit = {}
) {
    val context = LocalContext.current
    val isPaused = state.isPaused(nowEpochSec)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Permissions & Setup", style = MaterialTheme.typography.headlineSmall)

        // Protection Tier & Device Owner Enforcement Card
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (deviceOwnerStatus.isDeviceOwner) Icons.Default.Lock else Icons.Default.Shield,
                            contentDescription = null,
                            tint = if (deviceOwnerStatus.isDeviceOwner) AccentEmerald else AccentAmber
                        )
                        Text("Protection Tier", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = if (deviceOwnerStatus.isDeviceOwner) "Device Owner (Locked)" else "Standard (Bypassable)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (deviceOwnerStatus.isDeviceOwner) AccentEmerald else AccentAmber
                    )
                }

                Text(
                    text = if (deviceOwnerStatus.isDeviceOwner && !deviceOwnerStatus.isAdminActive) {
                        "Device Owner record exists but admin component is inactive — re-activate via ADB."
                    } else if (deviceOwnerStatus.isDeviceOwner) {
                        if (isPaused) {
                            "Device Owner active — enforcement temporarily paused."
                        } else {
                            "Tamper-resistant OS enforcement is active."
                        }
                    } else {
                        "Standard mode can be bypassed via Settings/Uninstall. Provision Device Owner via ADB for OS-level lock."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

                EnforcementRow("Uninstall Blocked", deviceOwnerStatus.uninstallBlocked)
                EnforcementRow(
                    "App Controls Locked (DISALLOW_APPS_CONTROL)",
                    UserManager.DISALLOW_APPS_CONTROL in deviceOwnerStatus.activeRestrictions
                )
                EnforcementRow(
                    "Private DNS (${deviceOwnerStatus.privateDnsStatusText})",
                    DeviceOwnerPolicy.isPrivateDnsEnforced(
                        deviceOwnerStatus.privateDnsMode,
                        deviceOwnerStatus.privateDnsHost,
                        state.privateDnsFilterMode.host,
                        deviceOwnerStatus.activeRestrictions
                    )
                )
                if (deviceOwnerStatus.isDeviceOwner &&
                    !isPaused &&
                    deviceOwnerStatus.lastPrivateDnsResultCode != null &&
                    deviceOwnerStatus.lastPrivateDnsResultCode != 0
                ) {
                    Text(
                        text = "Private DNS result: ${DeviceOwnerPolicy.describePrivateDnsResult(deviceOwnerStatus.lastPrivateDnsResultCode)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = AccentAmber
                    )
                }
                EnforcementRow(
                    "Blocked Apps OS-Suspended (${deviceOwnerStatus.suspendedPackagesCount} installed)",
                    deviceOwnerStatus.isDeviceOwner && !isPaused
                )
                EnforcementRow(
                    "Chrome URLBlocklist (${deviceOwnerStatus.chromeBlockedDomainsCount} rules)",
                    deviceOwnerStatus.isDeviceOwner && deviceOwnerStatus.chromeBlockedDomainsCount > 0
                )
                EnforcementRow(
                    "Unknown Sources & Safe Boot Blocked",
                    UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES in deviceOwnerStatus.activeRestrictions &&
                        UserManager.DISALLOW_SAFE_BOOT in deviceOwnerStatus.activeRestrictions
                )
                EnforcementRow(
                    "Accessibility Self-Heal (WRITE_SECURE_SETTINGS)",
                    deviceOwnerStatus.writeSecureSettingsGranted
                )

                if (deviceOwnerStatus.isDeviceOwner) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Text("Managed Private DNS Filter", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrivateDnsFilterMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.privateDnsFilterMode == mode,
                                onClick = { onSetPrivateDnsFilterMode(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                }

                if (!isPaused) {
                    OutlinedButton(
                        onClick = onRequestPauseProtection,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Temporarily Pause Protection (15m — Challenge-gated)")
                    }
                }

                if (deviceOwnerStatus.isDeviceOwner) {
                    Button(
                        onClick = onRequestReleaseDeviceOwner,
                        colors = ButtonDefaults.buttonColors(containerColor = DangerCrimson),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Release Device Owner (Challenge-gated)")
                    }
                }
            }
        }

        // Opt-In Production Lockdown Toggles (OFF by default during dev/testing)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Production Lockdown (Opt-In — OFF by default)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Keep both OFF during development and emulator testing so ADB and recovery remain accessible.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Block USB / ADB Debugging", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "DISALLOW_DEBUGGING_FEATURES",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.productionLockdownDebugging,
                        enabled = deviceOwnerStatus.isDeviceOwner,
                        onCheckedChange = onSetProductionLockdownDebugging
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Block Factory Reset", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "DISALLOW_FACTORY_RESET",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.productionLockdownFactoryReset,
                        enabled = deviceOwnerStatus.isDeviceOwner,
                        onCheckedChange = onSetProductionLockdownFactoryReset
                    )
                }
            }
        }

        // ADB Provisioning Commands
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ADB Provisioning Commands", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Run once from PC (remove Google accounts first if provisioning on a physical phone without factory reset):",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AdbCommandCopyRow(
                    context = context,
                    label = "1. Grant WRITE_SECURE_SETTINGS (Accessibility Self-Heal)",
                    command = "adb shell pm grant com.androidguardian android.permission.WRITE_SECURE_SETTINGS"
                )
                AdbCommandCopyRow(
                    context = context,
                    label = "2. Set Device Owner",
                    command = "adb shell dpm set-device-owner com.androidguardian/.service.GuardianDeviceAdminReceiver"
                )
                AdbCommandCopyRow(
                    context = context,
                    label = "Debug Recovery Only (requires android:testOnly=true)",
                    command = "adb shell dpm remove-active-admin com.androidguardian/.service.GuardianDeviceAdminReceiver"
                )
            }
        }

        ChecklistCard(
            title = "1. Accessibility Service",
            description = "Scoped to blocked apps, Instagram Reels, YouTube, supported browsers, and Settings tamper guard.",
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
            description = "Automatically locked when Device Owner is active; manual CleanBrowsing setup in Standard mode.",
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
private fun EnforcementRow(label: String, active: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Text(
            text = if (active) "Active" else "Off",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (active) AccentEmerald else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AdbCommandCopyRow(context: Context, label: String, command: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = AccentAmber)
            Text(
                text = command,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
            )
        }
        OutlinedButton(onClick = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, command))
            Toast.makeText(context, "Copied ADB command", Toast.LENGTH_SHORT).show()
        }) {
            Icon(Icons.Default.ContentCopy, contentDescription = "Copy command")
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
