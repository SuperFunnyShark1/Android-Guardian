package com.androidguardian.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.UserManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidguardian.BuildConfig
import com.androidguardian.challenge.SpeechRecognitionHelper
import com.androidguardian.data.GuardianState
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.service.SetupStepCheck
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.OutlinedGuardianText
import com.androidguardian.ui.theme.ResolvedAppTheme
import com.androidguardian.ui.theme.guardianCardColors

@Composable
fun OnboardingScreen(
    state: GuardianState,
    deviceOwnerStatus: DeviceOwnerStatus,
    setupCheck: SetupStepCheck = SetupStepCheck(),
    nowEpochSec: Long,
    accessibilityAccessGranted: Boolean = false,
    accessibilityConnected: Boolean = false,
    notificationAccessGranted: Boolean = false,
    notificationListenerConnected: Boolean = false,
    themePreference: AppThemePreference = AppThemePreference.AUTO,
    resolvedAppTheme: ResolvedAppTheme = ResolvedAppTheme.DEFAULT,
    themeSoundEnabled: Boolean = true,
    onSelectThemePreference: (AppThemePreference) -> Unit = {},
    onToggleThemeSound: (Boolean) -> Unit = {},
    onRefreshSetupChecks: () -> Unit = {},
    onActivateTamperGuard: () -> Unit = {},
    onSetOneUiNeverSleepingConfirmed: (Boolean) -> Unit = {},
    onRequestUninstall: () -> Unit = {},
    onRequestReleaseDeviceOwner: () -> Unit = {},
    onPrepareFastDevUninstall: () -> Boolean = { false }
) {
    val context = LocalContext.current
    val semantics = LocalGuardianColors.current
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }
    val tamperGuardActive = state.isTamperGuardActive(nowEpochSec)
    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onRefreshSetupChecks()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedGuardianText(
                text = "Guided Setup & Protection",
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            CompactThemeSelectorButton(
                preference = themePreference,
                resolvedTheme = resolvedAppTheme,
                onSelectPreference = onSelectThemePreference,
                soundEnabled = themeSoundEnabled,
                onToggleSound = onToggleThemeSound
            )
        }

        // Setup Progress & Tamper Guard Gate Card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${setupCheck.allStepsCompletedCount} / ${setupCheck.allStepsTotal} Steps Verified",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (tamperGuardActive) "Tamper Guard Active" else "Setup Mode (Tamper Blocking Off)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (tamperGuardActive) semantics.success else semantics.accent
                    )
                }

                LinearProgressIndicator(
                    progress = { setupCheck.allStepsCompletedCount.toFloat() / setupCheck.allStepsTotal.toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (setupCheck.allStepsCompletedCount == setupCheck.allStepsTotal) semantics.success else semantics.accent
                )

                Text(
                    text = if (tamperGuardActive) {
                        "Settings tamper blocking is permanently armed across Accessibility, Notification Access, Battery, Private DNS, and App Info (even while YouTube & Reels are paused)."
                    } else {
                        "Settings tamper blocking stays OFF until core steps 1–4 are verified (${setupCheck.completedCount}/4), so you can configure Battery, Private DNS, Speech, and One UI freely."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRefreshSetupChecks,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Re-check Status")
                    }
                    if (!state.setupCompleted) {
                        Button(
                            onClick = onActivateTamperGuard,
                            enabled = setupCheck.allVerified,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (setupCheck.allVerified) {
                                    "Activate Tamper Guard"
                                } else {
                                    "Complete Steps 1–4 (${setupCheck.completedCount}/4)"
                                }
                            )
                        }
                    }
                }
            }
        }

        // Step 1: Accessibility Service
        GuidedSetupStepCard(
            stepNumber = 1,
            title = "Accessibility Service",
            verified = setupCheck.accessibilityVerified,
            defaultExpanded = !setupCheck.accessibilityVerified && setupCheck.nextPendingStepIndex == 0,
            statusDetail = when {
                accessibilityConnected -> "Verified — Enabled & Connected"
                accessibilityAccessGranted -> "Verified — Enabled (Connecting...)"
                else -> "Action Needed — Service Not Enabled"
            },
            summary = "Monitors blocked apps, Instagram Reels 40/6h cap, browser YouTube URLs, and (after setup) guards Settings against tampering.",
            tutorialSteps = listOf(
                "Tap 'Open Accessibility Settings' below.",
                "Select 'Downloaded apps' or 'Installed apps' (on Samsung One UI).",
                "Tap 'Android Guardian App & Reels Guard'.",
                "Turn the switch ON and tap 'Allow' on the confirmation prompt, then return here."
            ),
            actions = {
                Button(
                    onClick = { launchSettingsIntent(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Accessibility Settings")
                }
            }
        )

        // Step 2: Notification Access
        GuidedSetupStepCard(
            stepNumber = 2,
            title = "Notification Access",
            verified = setupCheck.notificationAccessVerified,
            defaultExpanded = !setupCheck.notificationAccessVerified && setupCheck.nextPendingStepIndex == 1,
            statusDetail = when {
                notificationListenerConnected -> "Verified — Enabled & Connected"
                notificationAccessGranted -> "Verified — Enabled (Connecting...)"
                else -> "Action Needed — Notification Access Off"
            },
            summary = "Reads active YouTube MediaSession playback metadata in foreground and background without wake locks.",
            tutorialSteps = listOf(
                "Tap 'Open Notification Access' below.",
                "Find 'Android Guardian YouTube Media Tracker' in the list.",
                "Toggle it ON and confirm 'Allow', then return here."
            ),
            actions = {
                Button(
                    onClick = { launchSettingsIntent(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Notification Access")
                }
            }
        )

        // Step 3: Battery Unrestricted
        GuidedSetupStepCard(
            stepNumber = 3,
            title = "Battery Unrestricted",
            verified = setupCheck.batteryUnrestrictedVerified,
            defaultExpanded = !setupCheck.batteryUnrestrictedVerified && setupCheck.nextPendingStepIndex == 2,
            statusDetail = if (setupCheck.batteryUnrestrictedVerified) {
                "Verified — Ignoring Battery Optimizations"
            } else {
                "Action Needed — Battery Optimization Active"
            },
            summary = "Stops Android / Samsung One UI from putting Android Guardian's background guards to sleep during long sessions.",
            tutorialSteps = listOf(
                "Tap 'Allow Unrestricted Battery' below and choose 'Allow' in the system prompt.",
                "If the prompt does not appear or shows the full app list: switch the filter to 'All apps', find 'Android Guardian', and set it to 'Don't optimize' / 'Unrestricted'.",
                "On Samsung One UI: also tap 'Open App Battery Settings' -> 'Battery' -> choose 'Unrestricted' (and add Android Guardian under Device care -> Never auto sleeping apps)."
            ),
            actions = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val direct = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            launchSettingsWithFallbacks(context, listOf(direct, fallback))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Unrestricted Battery")
                    }
                    OutlinedButton(
                        onClick = {
                            val appDetails = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            )
                            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            launchSettingsWithFallbacks(context, listOf(appDetails, fallback))
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open App Battery Settings")
                    }
                }
            }
        )

        // Step 4: Private DNS (CleanBrowsing)
        GuidedSetupStepCard(
            stepNumber = 4,
            title = "Private DNS (CleanBrowsing)",
            verified = setupCheck.privateDnsVerified,
            defaultExpanded = !setupCheck.privateDnsVerified && setupCheck.nextPendingStepIndex == 3,
            statusDetail = when {
                setupCheck.privateDnsAutoManagedByDeviceOwner ->
                    "Verified — Auto-locked by Device Owner (${setupCheck.currentPrivateDnsHost ?: state.privateDnsFilterMode.host})"
                setupCheck.privateDnsVerified ->
                    "Verified — ${setupCheck.currentPrivateDnsHost ?: state.privateDnsFilterMode.host}"
                else ->
                    "Action Needed — Current: ${setupCheck.currentPrivateDnsMode ?: "Automatic/Off"} (expected ${state.privateDnsFilterMode.host})"
            },
            summary = "Blocks adult domains system-wide via DNS-over-TLS without a local VPN slot.",
            tutorialSteps = listOf(
                "Tap 'Copy Hostname' below to copy the CleanBrowsing Adult Filter DNS.",
                "Tap 'Open Private DNS Settings' below (if it opens Network/Wireless Settings, tap 'Private DNS' or 'More connection settings' -> 'Private DNS').",
                "Select 'Private DNS provider hostname', paste '${state.privateDnsFilterMode.host}', and tap Save.",
                "Return here and tap 'Re-check Status' (or provision Device Owner so Guardian locks it automatically)."
            ),
            extraContent = {
                Text(state.privateDnsFilterMode.label, style = MaterialTheme.typography.labelMedium)
                Text(
                    text = "Hostname: ${state.privateDnsFilterMode.host}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = semantics.accent
                )
            },
            actions = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(
                                ClipData.newPlainText("Private DNS Hostname", state.privateDnsFilterMode.host)
                            )
                            Toast.makeText(
                                context,
                                "Copied ${state.privateDnsFilterMode.host}",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy Hostname")
                    }
                    Button(
                        onClick = {
                            launchSettingsWithFallbacks(
                                context,
                                listOf(
                                    Intent("android.settings.PRIVATE_DNS_SETTINGS"),
                                    Intent(Settings.ACTION_WIRELESS_SETTINGS),
                                    Intent(Settings.ACTION_SETTINGS)
                                )
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Open Private DNS Settings")
                    }
                }
            }
        )

        // Step 5: Offline Speech Recognition (Voice Model)
        GuidedSetupStepCard(
            stepNumber = 5,
            title = "Offline Speech Recognition",
            verified = setupCheck.speechRecognitionVerified,
            defaultExpanded = !setupCheck.speechRecognitionVerified && setupCheck.allVerified,
            statusDetail = when {
                setupCheck.speechRecognitionVerified && setupCheck.speechOnDeviceAvailable ->
                    "Verified — On-Device Speech & Microphone Ready"
                setupCheck.speechRecognitionVerified ->
                    "Verified — Speech Engine & Microphone Ready (Download offline pack for Airplane Mode)"
                !setupCheck.speechMicGranted ->
                    "Action Needed — Grant Microphone Permission & Download Offline English Model"
                else ->
                    "Action Needed — Enable 'Speech Recognition and Synthesis from Google' in Voice Input"
            },
            summary = "Powers the Speak Quote step in Challenges reliably on-device without triggering 'Voice search isn't available'.",
            tutorialSteps = listOf(
                "Tap 'Grant Microphone Permission' if not granted yet.",
                "Tap 'Download Offline English Model' (Android 13+ starts the on-device English pack download automatically).",
                "If voice recognition still says unavailable, tap 'Open Voice Input Settings', select 'Speech Recognition and Synthesis from Google', and install English (US) offline speech."
            ),
            actions = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!setupCheck.speechMicGranted) {
                        Button(
                            onClick = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Grant Microphone Permission")
                        }
                    }
                    Button(
                        onClick = {
                            val triggered = SpeechRecognitionHelper.triggerOfflineEnglishModelDownload(context)
                            Toast.makeText(
                                context,
                                if (triggered) {
                                    "Offline English speech model download requested."
                                } else {
                                    "Opening Voice Input settings to download offline English pack..."
                                },
                                Toast.LENGTH_LONG
                            ).show()
                            if (!triggered) {
                                SpeechRecognitionHelper.openVoiceInputSettings(context)
                            }
                            onRefreshSetupChecks()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Download Offline English Model")
                    }
                    OutlinedButton(
                        onClick = { SpeechRecognitionHelper.openVoiceInputSettings(context) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Voice Input Settings")
                    }
                }
            }
        )

        // Step 6: Samsung One UI — Never Auto Sleeping Apps
        GuidedSetupStepCard(
            stepNumber = 6,
            title = "One UI: Never Auto Sleeping Apps",
            verified = setupCheck.oneUiNeverSleepingVerified,
            defaultExpanded = !setupCheck.oneUiNeverSleepingVerified && setupCheck.allVerified && setupCheck.speechRecognitionVerified,
            statusDetail = if (setupCheck.oneUiNeverSleepingVerified) {
                "Confirmed — Added to Never Auto Sleeping Apps"
            } else {
                "Recommended (Samsung One UI) — Prevents One UI Device Care from sleeping Guardian"
            },
            summary = "Samsung One UI can still freeze background services unless Android Guardian is added to 'Never auto sleeping apps'. (Android does not let apps verify this automatically.)",
            tutorialSteps = listOf(
                "Tap 'Open Samsung Battery Settings' below.",
                "Go to 'Background usage limits' -> 'Never auto sleeping apps'.",
                "Tap '+' in the top-right corner, select 'Android Guardian', and tap 'Add'.",
                "Return here and tap 'Mark as Added' below."
            ),
            actions = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val samsungBattery = Intent().setComponent(
                                ComponentName(
                                    "com.samsung.android.lool",
                                    "com.samsung.android.sm.battery.ui.BatteryActivity"
                                )
                            )
                            val samsungDeviceCare = Intent("com.samsung.android.sm.ACTION_BATTERY")
                            val appDetails = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            )
                            val batteryOpt = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            launchSettingsWithFallbacks(
                                context,
                                listOf(samsungBattery, samsungDeviceCare, appDetails, batteryOpt)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Samsung Battery Settings")
                    }
                    OutlinedButton(
                        onClick = { onSetOneUiNeverSleepingConfirmed(!setupCheck.oneUiNeverSleepingVerified) },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (setupCheck.oneUiNeverSleepingVerified) semantics.success else semantics.accent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (setupCheck.oneUiNeverSleepingVerified) {
                                "Added (Tap to Undo)"
                            } else {
                                "Mark as Added"
                            }
                        )
                    }
                }
            }
        )

        // Protection Tier & Device Owner Enforcement Card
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (deviceOwnerStatus.isDeviceOwner) GuardianIcons.Lock else GuardianIcons.Shield,
                            contentDescription = null,
                            tint = if (deviceOwnerStatus.isDeviceOwner) semantics.success else semantics.accent
                        )
                        Text("Protection Tier", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = if (deviceOwnerStatus.isDeviceOwner) "Device Owner (Locked)" else "Standard (Bypassable)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (deviceOwnerStatus.isDeviceOwner) semantics.success else semantics.accent
                    )
                }

                Text(
                    text = if (deviceOwnerStatus.isDeviceOwner && !deviceOwnerStatus.isAdminActive) {
                        "Device Owner record exists but admin component is inactive — re-activate via ADB."
                    } else if (deviceOwnerStatus.isDeviceOwner) {
                        if (!state.setupCompleted) {
                            "Device Owner active — App Controls remain unlocked until all 4 setup steps are verified."
                        } else {
                            "Tamper-resistant OS enforcement is active."
                        }
                    } else {
                        "Standard mode relies on Accessibility Tamper Guard once setup completes. Provision Device Owner via ADB for OS-level lock."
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
                    deviceOwnerStatus.lastPrivateDnsResultCode != null &&
                    deviceOwnerStatus.lastPrivateDnsResultCode != 0
                ) {
                    Text(
                        text = "Private DNS result: ${DeviceOwnerPolicy.describePrivateDnsResult(deviceOwnerStatus.lastPrivateDnsResultCode)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = semantics.accent
                    )
                }
                EnforcementRow(
                    "Blocked Apps OS-Suspended (${deviceOwnerStatus.suspendedPackagesCount} installed)",
                    deviceOwnerStatus.isDeviceOwner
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
                    Button(
                        onClick = onRequestReleaseDeviceOwner,
                        colors = ButtonDefaults.buttonColors(containerColor = semantics.danger),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Release Device Owner (Challenge-gated)")
                    }
                }
            }
        }

        // ADB Provisioning Commands
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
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
                if (BuildConfig.DEBUG) {
                    AdbCommandCopyRow(
                        context = context,
                        label = "Debug Recovery Only (requires android:testOnly=true)",
                        command = "adb shell dpm remove-active-admin com.androidguardian/.service.GuardianDeviceAdminReceiver"
                    )
                }
            }
        }

        // Permanent Default Uninstall Card (visible in both debug and release builds, directly above Fast Uninstall)
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Uninstall Android Guardian",
                    style = MaterialTheme.typography.titleMedium,
                    color = semantics.danger
                )
                Text(
                    "Default uninstall flow. Requires completing 3 photos first (swappable within the 7 allowed objects) + 6 quotes (or 9 quotes if all 3 photos are skipped). Once completed, Device Owner / Device Admin, VPN, and Tamper Guard are cleanly disarmed and Android's uninstall dialog opens automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onRequestUninstall,
                    colors = ButtonDefaults.buttonColors(containerColor = semantics.danger),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Uninstall Android Guardian")
                }
            }
        }

        // TODO: remove before final release — development & testing fast uninstall card
        if (BuildConfig.DEBUG) {
            Card(
                colors = guardianCardColors(),
                border = cardBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Developer Testing Only (Remove Before Release)",
                        style = MaterialTheme.typography.titleMedium,
                        color = semantics.accent
                    )
                    Text(
                        "Clears Device Owner / Device Admin, stops local DNS VPN, disarms Tamper Guard, and launches Android uninstall immediately without challenges.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            onPrepareFastDevUninstall()
                            val deleteIntent = Intent(
                                Intent.ACTION_DELETE,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            val fallbackIntent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            launchSettingsWithFallbacks(context, listOf(deleteIntent, fallbackIntent))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = semantics.danger),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Fast Uninstall (Skip All Challenges)")
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidedSetupStepCard(
    stepNumber: Int,
    title: String,
    verified: Boolean,
    defaultExpanded: Boolean,
    statusDetail: String,
    summary: String,
    tutorialSteps: List<String>,
    extraContent: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit
) {
    val semantics = LocalGuardianColors.current
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }
    var tutorialExpanded by rememberSaveable(stepNumber) { mutableStateOf(defaultExpanded) }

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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (verified) {
                        Icon(
                            imageVector = GuardianIcons.CheckCircle,
                            contentDescription = "Verified",
                            tint = semantics.success
                        )
                    }
                    Text(
                        text = "Step $stepNumber: $title",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = if (verified) "Verified" else "Action Needed",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (verified) semantics.success else semantics.accent
                )
            }

            Text(
                text = statusDetail,
                style = MaterialTheme.typography.labelMedium,
                color = if (verified) semantics.success else semantics.accent
            )

            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            TextButton(
                onClick = { tutorialExpanded = !tutorialExpanded },
                colors = ButtonDefaults.textButtonColors(contentColor = semantics.accent),
                modifier = Modifier.align(Alignment.Start)
            ) {
                Text(if (tutorialExpanded) "Hide Tutorial" else "Show Tutorial")
                Icon(
                    imageVector = if (tutorialExpanded) GuardianIcons.ExpandLess else GuardianIcons.ExpandMore,
                    contentDescription = null
                )
            }

            if (tutorialExpanded) {
                Column(
                    modifier = Modifier.padding(start = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tutorialSteps.forEachIndexed { idx, stepText ->
                        Text(
                            text = "${idx + 1}. $stepText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (extraContent != null) {
                extraContent()
            }

            actions()
        }
    }
}

private fun launchSettingsIntent(context: Context, intent: Intent) {
    launchSettingsWithFallbacks(context, listOf(intent, Intent(Settings.ACTION_SETTINGS)))
}

private fun launchSettingsWithFallbacks(context: Context, candidates: List<Intent>) {
    for (intent in candidates) {
        val launched = runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrElse { err ->
            if (err is ActivityNotFoundException || err is SecurityException) {
                false
            } else {
                false
            }
        }
        if (launched) return
    }
    Toast.makeText(context, "Unable to open Settings screen on this device.", Toast.LENGTH_SHORT).show()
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
            color = if (active) LocalGuardianColors.current.success else MaterialTheme.colorScheme.onSurfaceVariant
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
            Text(label, style = MaterialTheme.typography.labelMedium, color = LocalGuardianColors.current.accent)
            Text(
                text = command,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
            )
        }
        OutlinedButton(
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label, command))
                Toast.makeText(context, "Copied ADB command", Toast.LENGTH_SHORT).show()
            },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalGuardianColors.current.accent)
        ) {
            Icon(GuardianIcons.ContentCopy, contentDescription = "Copy command")
        }
    }
}
