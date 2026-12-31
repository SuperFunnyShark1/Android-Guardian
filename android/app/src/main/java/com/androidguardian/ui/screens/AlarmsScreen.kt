package com.androidguardian.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.PermissionController
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.AlarmAudioProfile
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.DebugFakeSleepMode
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmNotificationHelper
import com.androidguardian.alarm.scheduler.AlarmReminderPlanner
import com.androidguardian.alarm.sleep.HealthConnectSleepStageProvider
import com.androidguardian.alarm.ui.AlarmRingingActivity
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.ui.AlarmReadinessStatus
import com.androidguardian.ui.theme.AlarmGoldSurface
import com.androidguardian.ui.theme.AlarmMutedGold
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.ui.theme.GuardianIcons
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.OutlinedGuardianText
import com.androidguardian.ui.theme.ResolvedAppTheme
import com.androidguardian.ui.theme.guardianCardColors
import com.androidguardian.wear.contract.WearSleepProxyState
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlarmsScreen(
    snapshot: AlarmStoreSnapshot,
    readiness: AlarmReadinessStatus,
    deviceOwnerStatus: DeviceOwnerStatus,
    nowEpochSec: Long,
    nowEpochMs: Long,
    morningFocusRemainingMs: Long,
    themePreference: AppThemePreference = AppThemePreference.AUTO,
    resolvedAppTheme: ResolvedAppTheme = ResolvedAppTheme.DEFAULT,
    themeSoundEnabled: Boolean = true,
    onSelectThemePreference: (AppThemePreference) -> Unit = {},
    onToggleThemeSound: (Boolean) -> Unit = {},
    onRefreshReadiness: () -> Unit = {},
    onSaveAlarm: (GuardianAlarm) -> Boolean = { false },
    onToggleAlarm: (String, Boolean) -> Boolean = { _, _ -> false },
    onDeleteAlarm: (String) -> Boolean = { false },
    onSetDebugFakeSleepMode: (DebugFakeSleepMode) -> Unit = {},
    onTestWatchVibration: () -> Unit = {},
    onSendDebugCompanionSample: (WearSleepProxyState) -> Unit = {},
    onTriggerDebugAlarmNow: (AlarmType) -> Unit = {},
    onTriggerDebugAlarmIn10s: (AlarmType) -> Unit = {},
    onTriggerDebugWakeUpCheckNow: () -> Unit = {},
    onCreateDebugLockedAlarm: () -> Unit = {},
    onResetDebugAlarmState: () -> Unit = {}
) {
    val context = LocalContext.current
    val semantics = LocalGuardianColors.current
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }

    var editorAlarm by remember { mutableStateOf<GuardianAlarm?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var readinessExpanded by rememberSaveable { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshReadiness()
    }
    val hcPermLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract()
    ) {
        onRefreshReadiness()
    }

    val bootCount = remember(context) { DirectBootAlarmStore.readBootCount(context) }
    val rawWallMs = System.currentTimeMillis()
    val elapsedMs = SystemClock.elapsedRealtime()
    val activeRt = snapshot.activeRuntime?.takeIf { it.isActive() }
    val pendingWakeUp = snapshot.pendingWakeUpCheck
    val nextUpcoming = snapshot.alarms
        .filter { it.enabled && it.nextTriggerEpochMs != null }
        .minByOrNull { it.nextTriggerEpochMs!! }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Compact Top Bar + Theme Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        GuardianIcons.Alarm,
                        contentDescription = null,
                        tint = semantics.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    OutlinedGuardianText(
                        text = "Guardian Alarms",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                CompactThemeSelectorButton(
                    preference = themePreference,
                    resolvedTheme = resolvedAppTheme,
                    onSelectPreference = onSelectThemePreference,
                    soundEnabled = themeSoundEnabled,
                    onToggleSound = onToggleThemeSound
                )
            }

            // Alarmy-Style Hero Countdown Header
            AlarmyHeroCountdownHeader(
                activeRuntime = activeRt,
                nextUpcoming = nextUpcoming,
                nowEpochMs = nowEpochMs
            )

            // Morning Focus Lock banner (first 30 min after dismissal)
            if (morningFocusRemainingMs > 0L) {
                MorningFocusLockCard(remainingMs = morningFocusRemainingMs)
            }

            // Pending 15-min Still-Awake Check banner
            if (pendingWakeUp != null && activeRt == null) {
                val remCheckSecs = ((pendingWakeUp.fireAtEpochMs - nowEpochMs) / 1000L).coerceAtLeast(0L)
                Card(
                    colors = guardianCardColors(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.90f)),
                    border = BorderStroke(1.dp, semantics.accent),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "15-Min Still-Awake Check Armed",
                                style = MaterialTheme.typography.titleSmall,
                                color = semantics.accent
                            )
                            Text(
                                text = formatMmSs(remCheckSecs),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = semantics.accent
                            )
                        }
                        Text(
                            text = "Fires at ${AlarmNotificationHelper.formatHm(pendingWakeUp.fireAtEpochMs)}. Slide within 3 min to confirm you're awake or a normal alarm activates.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Active Alarm / Snooze Runtime Banner
            if (activeRt != null) {
                val isGolden = activeRt.alarmType == AlarmType.IMPORTANT
                Card(
                    colors = guardianCardColors(
                        if (isGolden) AlarmGoldSurface.copy(alpha = 0.94f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)
                    ),
                    border = BorderStroke(1.5.dp, if (isGolden) AlarmMutedGold else semantics.accent),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Active: ${activeRt.alarmLabel}",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isGolden) AlarmMutedGold else semantics.accent
                            )
                            Text(
                                text = activeRt.phase.name.replace('_', ' '),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = semantics.danger
                            )
                        }
                        activeRt.lastSleepCheckReason?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (activeRt.snoozeUntilEpochMs != null) {
                            val remSecs = ((activeRt.snoozeUntilEpochMs - nowEpochMs) / 1000L).coerceAtLeast(0L)
                            Text(
                                text = "Snoozed (single use) • rings again in ${formatMmSs(remSecs)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = semantics.accent
                            )
                        }
                        if (activeRt.isRingingOrChallenged()) {
                            Button(
                                onClick = {
                                    val intent = Intent(context, AlarmRingingActivity::class.java).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                        putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, activeRt.alarmId)
                                        putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, activeRt.alarmInstanceId)
                                    }
                                    runCatching { context.startActivity(intent) }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Open Active Alarm Challenge")
                            }
                        }
                    }
                }
            }

            // Alarms List (Alarmy-Style Cards)
            if (snapshot.alarms.isEmpty()) {
                Card(
                    colors = guardianCardColors(),
                    border = cardBorder,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            editorAlarm = null
                            showEditor = true
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            GuardianIcons.Alarm,
                            contentDescription = null,
                            tint = semantics.accent,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            "No alarms configured",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Create a Default or Important (Golden) alarm with Grid, 4-Sound Order & Morning Photo missions. Edits lock automatically 20 minutes before ringing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        OutlinedButton(
                            onClick = {
                                editorAlarm = null
                                showEditor = true
                            }
                        ) {
                            Icon(GuardianIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Add Alarm")
                        }
                    }
                }
            } else {
                snapshot.alarms.forEach { alarm ->
                    val lockStatus = AlarmLockPolicy.evaluateLockStatus(
                        alarm = alarm,
                        activeRuntime = snapshot.activeRuntime,
                        effectiveNowEpochMs = nowEpochMs,
                        rawWallClockMs = rawWallMs,
                        elapsedRealtimeMs = elapsedMs,
                        currentBootCount = bootCount,
                        monotonicAnchorEpochMs = snapshot.monotonicAnchorEpochMs,
                        monotonicAnchorElapsedMs = snapshot.monotonicAnchorElapsedMs,
                        monotonicAnchorBootCount = snapshot.monotonicAnchorBootCount
                    )
                    AlarmyAlarmCard(
                        alarm = alarm,
                        lockStatus = lockStatus,
                        nowEpochMs = nowEpochMs,
                        deliveredReminderKeys = snapshot.deliveredReminderKeys,
                        defaultBorder = cardBorder,
                        onEdit = {
                            editorAlarm = alarm
                            showEditor = true
                        },
                        onToggle = { checked -> onToggleAlarm(alarm.id, checked) },
                        onDelete = { onDeleteAlarm(alarm.id) }
                    )
                }
            }

            // Sleek Collapsible System & Model Readiness Drawer Card
            val readyCount = listOf(
                readiness.canScheduleExactAlarms,
                readiness.canUseFullScreenIntent,
                readiness.canPostNotifications,
                readiness.cameraPermissionGranted,
                readiness.watchStatus.detected,
                readiness.healthConnectSleepGranted,
                readiness.mobileClipStatus == VerifierStatus.READY
            ).count { it }
            val coreMissing = !readiness.canScheduleExactAlarms ||
                !readiness.canUseFullScreenIntent ||
                !readiness.canPostNotifications ||
                !readiness.cameraPermissionGranted ||
                readiness.mobileClipStatus != VerifierStatus.READY

            Card(
                colors = guardianCardColors(),
                border = cardBorder,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { readinessExpanded = !readinessExpanded }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "System & Model Readiness",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val badgeColor = if (!coreMissing) semantics.success else semantics.accent
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = badgeColor.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f))
                                ) {
                                    Text(
                                        text = "$readyCount/7 Ready",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                                if (coreMissing) {
                                    Text(
                                        text = "Action needed",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantics.accent
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onRefreshReadiness) {
                                Icon(
                                    GuardianIcons.Refresh,
                                    contentDescription = "Refresh readiness",
                                    tint = semantics.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Icon(
                                imageVector = if (readinessExpanded) GuardianIcons.ExpandLess else GuardianIcons.ExpandMore,
                                contentDescription = if (readinessExpanded) "Collapse readiness" else "Expand readiness",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (readinessExpanded) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        ReadinessStatusRow("Exact Alarm Scheduling", readiness.canScheduleExactAlarms)
                        ReadinessStatusRow("Full-Screen Lock-Screen Alert", readiness.canUseFullScreenIntent)
                        ReadinessStatusRow("Pre-Alarm Notifications", readiness.canPostNotifications)
                        ReadinessStatusRow("Camera (Photo Challenge)", readiness.cameraPermissionGranted)
                        ReadinessStatusRow(
                            "Galaxy Watch 7 (${readiness.watchStatus.detail.ifBlank { "Checked" }})",
                            readiness.watchStatus.detected
                        )
                        val companionStateLabel = when {
                            readiness.watchStatus.companionReachable -> "Installed & Reachable"
                            readiness.watchStatus.companionAppInstalled -> "Installed (Offline)"
                            else -> "Not Installed / Unreachable"
                        }
                        ReadinessStatusRow(
                            "Watch Companion ($companionStateLabel)",
                            readiness.watchStatus.companionReachable
                        )
                        val batText = readiness.watchStatus.companionBatteryPercent?.let { "$it%" } ?: "—"
                        val sensorText = readiness.watchStatus.companionSensorSource ?: "Standard"
                        val sampleText = readiness.watchStatus.companionLastSampleAgeMs?.let { ageMs ->
                            val mins = ageMs / 60_000L
                            val st = readiness.watchStatus.companionLastSampleState?.replace('_', ' ') ?: "UNKNOWN"
                            "${mins}m ago · $st"
                        } ?: "No sample yet"
                        Text(
                            text = "Watch Companion: Battery $batText · Sensor: $sensorText · Last Sleep Sample: $sampleText",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ReadinessStatusRow(
                            "Health Connect READ_SLEEP",
                            readiness.healthConnectSleepGranted
                        )
                        ReadinessStatusRow(
                            "MobileCLIP2-S2 (${readiness.mobileClipStatus.name})",
                            readiness.mobileClipStatus == VerifierStatus.READY
                        )

                        Text(
                            text = readiness.mobileClipDetail,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            text = "Watch 7 Note: Samsung Health normally processes sleep stages post-wake. If live Stage 3 data is unavailable or >10m stale, Guardian Alarm wakes on schedule without guessing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            text = if (deviceOwnerStatus.isDeviceOwner) {
                                "Power-Off Protection: Device Owner Lock Task omits Global Actions & Accessibility guards the power menu. If a hardware 7–10s forced reboot occurs, Direct Boot automatically restarts the ringing alarm."
                            } else {
                                "Power-Off Protection: Accessibility guards the software power menu while ringing; provision Device Owner for Lock Task global-actions suppression. Direct Boot recovers active/missed alarms after reboot."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = onTestWatchVibration) {
                                Text("Test Watch Vibration")
                            }
                            val missingRuntimePerms = buildList {
                                if (!readiness.cameraPermissionGranted) add(Manifest.permission.CAMERA)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !readiness.canPostNotifications) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !readiness.watchStatus.bluetoothPermissionGranted) {
                                    add(Manifest.permission.BLUETOOTH_CONNECT)
                                }
                            }
                            if (missingRuntimePerms.isNotEmpty()) {
                                OutlinedButton(onClick = { permLauncher.launch(missingRuntimePerms.toTypedArray()) }) {
                                    Text("Grant Camera/Notif/BT")
                                }
                            }
                            if (readiness.healthConnectAvailable && !readiness.healthConnectSleepGranted) {
                                OutlinedButton(
                                    onClick = {
                                        hcPermLauncher.launch(setOf(HealthConnectSleepStageProvider.READ_SLEEP_PERMISSION))
                                    }
                                ) {
                                    Text("Grant Health Connect Sleep")
                                }
                            }
                            if (!readiness.canScheduleExactAlarms && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                OutlinedButton(onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                                Uri.parse("package:${context.packageName}")
                                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }) {
                                    Text("Allow Exact Alarms")
                                }
                            }
                            if (!readiness.canUseFullScreenIntent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                OutlinedButton(onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                                Uri.parse("package:${context.packageName}")
                                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }) {
                                    Text("Allow Full-Screen Alert")
                                }
                            }
                        }
                    }
                }
            }

            // Debug-only controls (completely stripped in release builds)
            if (BuildConfig.DEBUG) {
                Card(
                    colors = guardianCardColors(),
                    border = cardBorder,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "DEV Alarm Testing Controls (Debug Only)",
                            style = MaterialTheme.typography.titleMedium,
                            color = semantics.accent
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = { onTriggerDebugAlarmNow(AlarmType.DEFAULT) }) {
                                Text("Ring Default Now")
                            }
                            Button(onClick = { onTriggerDebugAlarmNow(AlarmType.IMPORTANT) }) {
                                Text("Ring Golden Now")
                            }
                            OutlinedButton(onClick = { onTriggerDebugAlarmIn10s(AlarmType.DEFAULT) }) {
                                Text("Ring in 10s")
                            }
                            OutlinedButton(onClick = onTriggerDebugWakeUpCheckNow) {
                                Text("Test Still-Awake Check Now")
                            }
                            OutlinedButton(onClick = onCreateDebugLockedAlarm) {
                                Text("Add +15m Locked Alarm")
                            }
                            OutlinedButton(onClick = onResetDebugAlarmState) {
                                Text("Reset Locks/Runtime")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        Text("Simulate Galaxy Watch 7 Sleep Stage:", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            DebugFakeSleepMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = snapshot.debugFakeSleepMode == mode,
                                    onClick = { onSetDebugFakeSleepMode(mode) },
                                    label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onSendDebugCompanionSample(WearSleepProxyState.DEEP_SLEEP_LIKELY) }
                            ) {
                                Text("Fake Watch Sample: Deep", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(
                                onClick = { onSendDebugCompanionSample(WearSleepProxyState.LIGHT_OR_REM_OR_AWAKE) }
                            ) {
                                Text("Fake Watch Sample: Light", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Classic Alarmy Bottom-Right Floating '+' Button
        FloatingActionButton(
            onClick = {
                editorAlarm = null
                showEditor = true
            },
            shape = CircleShape,
            containerColor = semantics.accent,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .size(60.dp)
        ) {
            Icon(
                GuardianIcons.Add,
                contentDescription = "Create Guardian Alarm",
                modifier = Modifier.size(28.dp)
            )
        }
    }

    if (showEditor) {
        AlarmEditorDialog(
            initialAlarm = editorAlarm,
            onDismiss = { showEditor = false },
            onSave = { built ->
                if (onSaveAlarm(built)) {
                    showEditor = false
                }
            }
        )
    }
}

@Composable
private fun AlarmyHeroCountdownHeader(
    activeRuntime: com.androidguardian.alarm.model.ActiveAlarmRuntime?,
    nextUpcoming: GuardianAlarm?,
    nowEpochMs: Long
) {
    val semantics = LocalGuardianColors.current
    val isGoldenHero = (activeRuntime?.alarmType ?: nextUpcoming?.type) == AlarmType.IMPORTANT
    val accentTint = if (isGoldenHero) AlarmMutedGold else semantics.accent
    val bgColor = if (isGoldenHero) AlarmGoldSurface.copy(alpha = 0.85f) else semantics.cardSurface

    val kicker = when {
        activeRuntime != null && activeRuntime.snoozeUntilEpochMs != null -> "SNOOZED"
        activeRuntime != null && activeRuntime.isRingingOrChallenged() -> "ACTIVE ALARM"
        nextUpcoming != null -> "NEXT ALARM"
        else -> "ALARM SCHEDULE"
    }
    val headline = when {
        activeRuntime != null && activeRuntime.snoozeUntilEpochMs != null -> {
            val remSecs = ((activeRuntime.snoozeUntilEpochMs - nowEpochMs) / 1000L).coerceAtLeast(0L)
            "Snoozed · ${formatMmSs(remSecs)}"
        }
        activeRuntime != null && activeRuntime.isRingingOrChallenged() -> "Alarm active now"
        nextUpcoming != null && nextUpcoming.nextTriggerEpochMs != null ->
            formatAlarmyCountdown(nextUpcoming.nextTriggerEpochMs, nowEpochMs)
        else -> "No upcoming alarms"
    }

    Card(
        colors = guardianCardColors(bgColor),
        border = BorderStroke(
            width = 1.dp,
            color = if (isGoldenHero) AlarmMutedGold.copy(alpha = 0.65f) else (semantics.cardBorder ?: accentTint.copy(alpha = 0.35f))
        ),
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = kicker,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
                color = accentTint
            )
            Text(
                text = headline,
                fontSize = 27.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.Bold,
                color = if (isGoldenHero) AlarmMutedGold else MaterialTheme.colorScheme.onSurface
            )
            if (nextUpcoming != null && nextUpcoming.nextTriggerEpochMs != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val dayCtx = formatAlarmyDayContext(nextUpcoming.nextTriggerEpochMs, nowEpochMs)
                    Text(
                        text = "$dayCtx · %02d:%02d · ${nextUpcoming.label.ifBlank { "Guardian Alarm" }}".format(
                            nextUpcoming.hour,
                            nextUpcoming.minute
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (nextUpcoming.type == AlarmType.IMPORTANT) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AlarmMutedGold.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, AlarmMutedGold.copy(alpha = 0.7f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    GuardianIcons.Star,
                                    contentDescription = null,
                                    tint = AlarmMutedGold,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    "Golden",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AlarmMutedGold
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "Tap + to add an alarm with missions",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmyAlarmCard(
    alarm: GuardianAlarm,
    lockStatus: com.androidguardian.alarm.data.AlarmLockStatus,
    nowEpochMs: Long,
    deliveredReminderKeys: Set<String>,
    defaultBorder: BorderStroke?,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val semantics = LocalGuardianColors.current
    val isGolden = alarm.type == AlarmType.IMPORTANT
    val accentTint = if (isGolden) AlarmMutedGold else semantics.accent
    val contentAlpha = if (alarm.enabled) 1f else 0.52f
    val alarmBorder = when {
        lockStatus.isLocked -> BorderStroke(1.25.dp, semantics.danger.copy(alpha = 0.7f))
        isGolden -> BorderStroke(1.25.dp, AlarmMutedGold.copy(alpha = if (alarm.enabled) 0.78f else 0.35f))
        else -> defaultBorder
    }
    val alarmCardBg = if (isGolden) {
        AlarmGoldSurface.copy(alpha = if (alarm.enabled) 0.90f else 0.65f)
    } else {
        semantics.cardSurface
    }

    Card(
        colors = guardianCardColors(alarmCardBg),
        border = alarmBorder,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = !lockStatus.isLocked, onClick = onEdit)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Top Row: Label + Golden/Check badges + Compact M T W T F S S weekday strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = alarm.label.ifBlank { "Guardian Alarm" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isGolden) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AlarmMutedGold.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, AlarmMutedGold.copy(alpha = 0.6f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    GuardianIcons.Star,
                                    contentDescription = null,
                                    tint = AlarmMutedGold,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = "Golden",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AlarmMutedGold
                                )
                            }
                        }
                    }
                }

                // Weekday strip (M T W T F S S) or "Once"
                if (alarm.repeatDays.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                    ) {
                        Text(
                            text = "Once",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        WEEKDAY_LETTERS.forEach { (dayInt, letter) ->
                            val active = dayInt in alarm.repeatDays
                            Text(
                                text = letter,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = if (active) {
                                    accentTint.copy(alpha = contentAlpha)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                }
                            )
                        }
                    }
                }
            }

            // Middle Hero Row: Large Digital Time + Relative Countdown + Right-aligned Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "%02d:%02d".format(alarm.hour, alarm.minute),
                        fontSize = 38.sp,
                        lineHeight = 42.sp,
                        letterSpacing = (-1).sp,
                        fontWeight = FontWeight.Bold,
                        color = (if (isGolden) AlarmMutedGold else MaterialTheme.colorScheme.onSurface)
                            .copy(alpha = contentAlpha)
                    )
                    val subtitle = alarm.nextTriggerEpochMs
                        ?.takeIf { alarm.enabled }
                        ?.let { trig ->
                            "${formatAlarmyCountdown(trig, nowEpochMs)} · ${formatAlarmyDayContext(trig, nowEpochMs)}"
                        } ?: "Off · ${formatRepeatSummary(alarm.repeatDays)}"
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                    )
                }

                Switch(
                    checked = alarm.enabled,
                    enabled = !lockStatus.isLocked,
                    onCheckedChange = onToggle
                )
            }

            // Pre-alarm <20m Lock pill (if locked)
            if (lockStatus.isLocked) {
                val remSecs = ((lockStatus.remainingUntilTriggerMs ?: 0L) / 1000L).coerceAtLeast(0L)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = semantics.danger.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, semantics.danger.copy(alpha = 0.65f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            GuardianIcons.Lock,
                            contentDescription = null,
                            tint = semantics.danger,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (remSecs > 0L) {
                                "Locked — <20m to alarm (${formatMmSs(remSecs)} left)"
                            } else {
                                lockStatus.reason ?: "Locked — alarm active"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = semantics.danger
                        )
                    }
                }
            }

            // Mission Chips Row
            val photoChip = if (alarm.randomizePhotoItems) {
                "${alarm.randomPhotoCount} Photos (Swappable)"
            } else {
                alarm.requiredPhotoItemKeys.joinToString(" + ") { PhotoChallengeCatalog.labelFor(it) }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MissionChip(
                    label = "${alarm.simonSaysConfig.gridSize}×${alarm.simonSaysConfig.gridSize} Grid",
                    accentColor = accentTint,
                    alpha = contentAlpha
                )
                MissionChip(
                    label = "4 Sounds",
                    accentColor = accentTint,
                    alpha = contentAlpha
                )
                MissionChip(
                    label = photoChip,
                    accentColor = accentTint,
                    alpha = contentAlpha
                )
                if (alarm.wakeUpCheckEnabled) {
                    MissionChip(
                        label = "+15m Awake",
                        accentColor = semantics.accent,
                        alpha = contentAlpha,
                        highlighted = alarm.enabled
                    )
                }
                if (alarm.watchSleepCheckEnabled) {
                    MissionChip(
                        label = "Watch 7",
                        accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        alpha = contentAlpha
                    )
                }
            }

            // Compact Footer: Pre-alarm reminders strip + Edit / Delete icons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val nextTrig = alarm.nextTriggerEpochMs
                if (alarm.enabled && nextTrig != null) {
                    val slots = AlarmReminderPlanner.planReminders(
                        alarmId = alarm.id,
                        triggerEpochMs = nextTrig,
                        nowEpochMs = nowEpochMs,
                        deliveredKeys = deliveredReminderKeys
                    )
                    FlowRow(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AlarmConstants.REMINDER_OFFSETS_HOURS.forEach { h ->
                            val planned = slots.any { it.offsetHours == h }
                            val sent = AlarmReminderPlanner.dedupKey(alarm.id, nextTrig, h) in deliveredReminderKeys
                            val chipLabel = when {
                                sent -> "${h}h sent"
                                planned -> "${h}h armed"
                                else -> "${h}h —"
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                            ) {
                                Text(
                                    text = chipLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (planned) semantics.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (lockStatus.isLocked) "Editing locked near alarm" else "Tap card to edit missions",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        enabled = !lockStatus.isLocked,
                        onClick = onEdit,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            GuardianIcons.Edit,
                            contentDescription = "Edit alarm",
                            tint = if (lockStatus.isLocked) {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        enabled = !lockStatus.isLocked,
                        onClick = onDelete,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            GuardianIcons.Delete,
                            contentDescription = "Delete alarm",
                            tint = if (lockStatus.isLocked) {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            } else {
                                semantics.danger
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MissionChip(
    label: String,
    accentColor: Color,
    alpha: Float,
    highlighted: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) {
            accentColor.copy(alpha = 0.16f * alpha)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        },
        border = if (highlighted) BorderStroke(1.dp, accentColor.copy(alpha = 0.55f * alpha)) else null
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = (if (highlighted) accentColor else MaterialTheme.colorScheme.onSurfaceVariant)
                .copy(alpha = alpha),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun MorningFocusLockCard(remainingMs: Long) {
    val semantics = LocalGuardianColors.current
    val totalSecs = (remainingMs / 1000L).coerceAtLeast(0L)
    Card(
        colors = guardianCardColors(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)),
        border = BorderStroke(1.5.dp, semantics.accent),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(GuardianIcons.Bedtime, contentDescription = null, tint = semantics.accent)
                    Text("Morning Focus Lock Active", style = MaterialTheme.typography.titleMedium, color = semantics.accent)
                }
                Text(
                    text = formatMmSs(totalSecs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = semantics.danger
                )
            }
            Text(
                text = "Instagram & YouTube (plus proxies, alt clients, and 1-video override) are locked for the first 30 minutes after wakeup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ReadinessStatusRow(label: String, ready: Boolean) {
    val semantics = LocalGuardianColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        Text(
            text = if (ready) "Ready" else "Missing",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (ready) semantics.success else semantics.accent
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditorDialog(
    initialAlarm: GuardianAlarm?,
    onDismiss: () -> Unit,
    onSave: (GuardianAlarm) -> Unit
) {
    val semantics = LocalGuardianColors.current
    var label by remember(initialAlarm) { mutableStateOf(initialAlarm?.label ?: "Morning Alarm") }
    var hour by remember(initialAlarm) { mutableIntStateOf(initialAlarm?.hour ?: 7) }
    var minute by remember(initialAlarm) { mutableIntStateOf(initialAlarm?.minute ?: 0) }
    var hourText by remember(initialAlarm) { mutableStateOf("%02d".format(initialAlarm?.hour ?: 7)) }
    var minuteText by remember(initialAlarm) { mutableStateOf("%02d".format(initialAlarm?.minute ?: 0)) }
    var alarmType by remember(initialAlarm) { mutableStateOf(initialAlarm?.type ?: AlarmType.DEFAULT) }
    val selectedDays = remember(initialAlarm) {
        mutableStateListOf<Int>().apply {
            addAll(initialAlarm?.repeatDays ?: emptySet())
        }
    }
    var simonGrid by remember(initialAlarm) {
        mutableIntStateOf(initialAlarm?.simonSaysConfig?.gridSize ?: SimonSaysConfig.defaultFor(alarmType).gridSize)
    }
    var simonLen by remember(initialAlarm) {
        mutableIntStateOf(initialAlarm?.simonSaysConfig?.sequenceLength ?: SimonSaysConfig.defaultFor(alarmType).sequenceLength)
    }
    var simonRounds by remember(initialAlarm) {
        mutableIntStateOf(initialAlarm?.simonSaysConfig?.rounds ?: SimonSaysConfig.defaultFor(alarmType).rounds)
    }
    var randomizePhotos by remember(initialAlarm) { mutableStateOf(initialAlarm?.randomizePhotoItems ?: true) }
    var randomCount by remember(initialAlarm) { mutableIntStateOf(initialAlarm?.randomPhotoCount ?: 2) }
    val selectedPhotos = remember(initialAlarm) {
        mutableStateListOf<String>().apply {
            val initKeys = (initialAlarm?.requiredPhotoItemKeys ?: GuardianAlarm.defaultPhotoItemsFor(alarmType))
                .filter { it in PhotoChallengeCatalog.ALARM_POOL_KEYS }
                .ifEmpty { GuardianAlarm.defaultPhotoItemsFor(alarmType) }
            addAll(initKeys)
        }
    }
    var wakeUpCheckEnabled by remember(initialAlarm) { mutableStateOf(initialAlarm?.wakeUpCheckEnabled ?: false) }
    var watchSleepCheck by remember(initialAlarm) { mutableStateOf(initialAlarm?.watchSleepCheckEnabled ?: true) }
    var escalateVol by remember(initialAlarm) { mutableStateOf(initialAlarm?.audioProfile?.escalateVolume ?: true) }
    var vibrate by remember(initialAlarm) { mutableStateOf(initialAlarm?.audioProfile?.vibrate ?: true) }

    val typeAccent = if (alarmType == AlarmType.IMPORTANT) AlarmMutedGold else semantics.accent

    fun applyAdjustedMinutes(deltaMins: Int) {
        val total = ((hour * 60 + minute + deltaMins) % (24 * 60) + (24 * 60)) % (24 * 60)
        hour = total / 60
        minute = total % 60
        hourText = "%02d".format(hour)
        minuteText = "%02d".format(minute)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialAlarm == null) "New Alarm" else "Edit Alarm",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Interactive Alarmy-style HH : MM Stepper & Direct Entry Card
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, typeAccent.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Hour Stepper Column
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                IconButton(
                                    onClick = {
                                        hour = (hour + 1) % 24
                                        hourText = "%02d".format(hour)
                                    }
                                ) {
                                    Icon(GuardianIcons.ExpandLess, contentDescription = "Increase hour", tint = typeAccent)
                                }
                                OutlinedTextField(
                                    value = hourText,
                                    onValueChange = { raw ->
                                        val digits = raw.filter { it.isDigit() }.take(2)
                                        hourText = digits
                                        digits.toIntOrNull()?.let { hour = it.coerceIn(0, 23) }
                                    },
                                    label = { Text("Hour") },
                                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center
                                    ),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                IconButton(
                                    onClick = {
                                        hour = (hour + 23) % 24
                                        hourText = "%02d".format(hour)
                                    }
                                ) {
                                    Icon(GuardianIcons.ExpandMore, contentDescription = "Decrease hour", tint = typeAccent)
                                }
                            }

                            Text(
                                text = ":",
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                color = typeAccent
                            )

                            // Minute Stepper Column
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                IconButton(
                                    onClick = {
                                        minute = (minute + 1) % 60
                                        minuteText = "%02d".format(minute)
                                    }
                                ) {
                                    Icon(GuardianIcons.ExpandLess, contentDescription = "Increase minute", tint = typeAccent)
                                }
                                OutlinedTextField(
                                    value = minuteText,
                                    onValueChange = { raw ->
                                        val digits = raw.filter { it.isDigit() }.take(2)
                                        minuteText = digits
                                        digits.toIntOrNull()?.let { minute = it.coerceIn(0, 59) }
                                    },
                                    label = { Text("Min") },
                                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center
                                    ),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                IconButton(
                                    onClick = {
                                        minute = (minute + 59) % 60
                                        minuteText = "%02d".format(minute)
                                    }
                                ) {
                                    Icon(GuardianIcons.ExpandMore, contentDescription = "Decrease minute", tint = typeAccent)
                                }
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = { applyAdjustedMinutes(-5) }) {
                                Text("-5m", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(onClick = { applyAdjustedMinutes(5) }) {
                                Text("+5m", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                // Circular M T W T F S S Repeat Selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Repeat", style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = formatRepeatSummary(selectedDays.toSet()),
                            style = MaterialTheme.typography.labelSmall,
                            color = typeAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        WEEKDAY_LETTERS.forEach { (isoDay, letter) ->
                            val active = isoDay in selectedDays
                            Surface(
                                shape = CircleShape,
                                color = if (active) typeAccent else MaterialTheme.colorScheme.surfaceVariant,
                                border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        if (active) selectedDays.remove(isoDay) else selectedDays.add(isoDay)
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = letter,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (active) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Alarm Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Alarm Type (Default vs Important Golden)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Alarm Type", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AlarmType.entries.forEach { t ->
                            FilterChip(
                                selected = alarmType == t,
                                onClick = {
                                    alarmType = t
                                    if (initialAlarm == null) {
                                        val preset = SimonSaysConfig.defaultFor(t)
                                        simonGrid = preset.gridSize
                                        simonLen = preset.sequenceLength
                                        simonRounds = preset.rounds
                                        selectedPhotos.clear()
                                        selectedPhotos.addAll(GuardianAlarm.defaultPhotoItemsFor(t))
                                        randomCount = 2
                                    }
                                },
                                leadingIcon = if (t == AlarmType.IMPORTANT) {
                                    {
                                        Icon(
                                            GuardianIcons.Star,
                                            contentDescription = null,
                                            tint = AlarmMutedGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                label = { Text(t.displayName) }
                            )
                        }
                    }
                }

                // Missions Card
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Wake-Up Missions", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("4-Sound Order Included", style = MaterialTheme.typography.labelSmall, color = typeAccent)
                        }

                        Text("Simon Says Grid / Tiles / Rounds", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(3, 4).forEach { g ->
                                FilterChip(selected = simonGrid == g, onClick = { simonGrid = g }, label = { Text("${g}×${g}") })
                            }
                            listOf(5, 6, 7).forEach { l ->
                                FilterChip(selected = simonLen == l, onClick = { simonLen = l }, label = { Text("${l}t") })
                            }
                            listOf(1, 2).forEach { r ->
                                FilterChip(selected = simonRounds == r, onClick = { simonRounds = r }, label = { Text("${r}r") })
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "2 Random Morning Photos (Swappable)",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Switch(checked = randomizePhotos, onCheckedChange = { randomizePhotos = it })
                        }

                        if (randomizePhotos) {
                            Text(
                                text = "Selects 2 distinct items at random from: ${PhotoChallengeCatalog.ALARM_POOL_KEYS.joinToString(", ") { PhotoChallengeCatalog.labelFor(it) }}. You can still swap items manually during verification or skip for 2 quotes.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text("Fixed Photo Items (pick 2 from morning pool)", style = MaterialTheme.typography.labelMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                PhotoChallengeCatalog.ALARM_POOL_KEYS.forEach { poolKey ->
                                    val picked = poolKey in selectedPhotos
                                    FilterChip(
                                        selected = picked,
                                        onClick = {
                                            if (picked) {
                                                if (selectedPhotos.size > 1) selectedPhotos.remove(poolKey)
                                            } else if (selectedPhotos.size < 2) {
                                                selectedPhotos.add(poolKey)
                                            }
                                        },
                                        label = { Text(PhotoChallengeCatalog.labelFor(poolKey), style = MaterialTheme.typography.labelSmall) }
                                    )
                                }
                            }
                        }
                    }
                }

                // 15-Min Still-Awake Check & Audio Options
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "15-Min Still-Awake Check",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Switch(
                                    checked = wakeUpCheckEnabled,
                                    onCheckedChange = { wakeUpCheckEnabled = it }
                                )
                            }
                            Text(
                                text = "Plays a moderate gentle song 15 min after completion. Slide within 3 min to confirm you are awake, or a normal alarm rings.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Galaxy Watch 7 Smart Wake", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = watchSleepCheck, onCheckedChange = { watchSleepCheck = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Escalating Alarm Volume", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = escalateVol, onCheckedChange = { escalateVol = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Vibrate While Ringing", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = vibrate, onCheckedChange = { vibrate = it })
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val h = (hourText.toIntOrNull() ?: hour).coerceIn(0, 23)
                    val m = (minuteText.toIntOrNull() ?: minute).coerceIn(0, 59)
                    val built = GuardianAlarm(
                        id = initialAlarm?.id ?: UUID.randomUUID().toString(),
                        label = label.trim().ifBlank { "Guardian Alarm" },
                        hour = h,
                        minute = m,
                        repeatDays = selectedDays.toSet(),
                        enabled = initialAlarm?.enabled ?: true,
                        type = alarmType,
                        audioProfile = AlarmAudioProfile(
                            ringtoneUri = initialAlarm?.audioProfile?.ringtoneUri,
                            escalateVolume = escalateVol,
                            vibrate = vibrate
                        ),
                        simonSaysConfig = SimonSaysConfig(simonGrid, simonLen, simonRounds).validated(),
                        requiredPhotoItemKeys = selectedPhotos.toList().ifEmpty {
                            GuardianAlarm.defaultPhotoItemsFor(alarmType)
                        },
                        randomizePhotoItems = randomizePhotos,
                        randomPhotoCount = randomCount.coerceIn(2, PhotoChallengeCatalog.ALARM_POOL_KEYS.size),
                        wakeUpCheckEnabled = wakeUpCheckEnabled,
                        watchSleepCheckEnabled = watchSleepCheck,
                        maxDeepSleepWaitMs = GuardianAlarm.defaultMaxDeepSleepWaitMs(alarmType),
                        createdAtEpochMs = initialAlarm?.createdAtEpochMs ?: 0L
                    )
                    onSave(built)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private val WEEKDAY_LETTERS: List<Pair<Int, String>> = listOf(
    1 to "M",
    2 to "T",
    3 to "W",
    4 to "T",
    5 to "F",
    6 to "S",
    7 to "S"
)

private fun formatRepeatSummary(repeatDays: Set<Int>): String {
    if (repeatDays.isEmpty()) return "One-shot"
    if (repeatDays.size == 7) return "Every day"
    if (repeatDays == setOf(1, 2, 3, 4, 5)) return "Weekdays"
    if (repeatDays == setOf(6, 7)) return "Weekends"
    val names = mapOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")
    return repeatDays.sorted().mapNotNull { names[it] }.joinToString(" · ")
}
