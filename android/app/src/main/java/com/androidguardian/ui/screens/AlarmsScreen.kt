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
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedGuardianText(
                    text = "Guardian Alarms",
                    style = MaterialTheme.typography.headlineSmall,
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

        // Morning Focus Lock banner (first 30 min after dismissal)
        if (morningFocusRemainingMs > 0L) {
            MorningFocusLockCard(remainingMs = morningFocusRemainingMs)
        }

        // Pending 15-min Still-Awake Check banner & Active Alarm / Deep Sleep / Snooze status card
        val activeRt = snapshot.activeRuntime?.takeIf { it.isActive() }
        val pendingWakeUp = snapshot.pendingWakeUpCheck
        if (pendingWakeUp != null && activeRt == null) {
            val remCheckSecs = ((pendingWakeUp.fireAtEpochMs - nowEpochMs) / 1000L).coerceAtLeast(0L)
            Card(
                colors = guardianCardColors(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.90f)),
                border = BorderStroke(1.dp, semantics.accent),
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

        if (activeRt != null) {
            val isGolden = activeRt.alarmType == AlarmType.IMPORTANT
            Card(
                colors = guardianCardColors(
                    if (isGolden) AlarmGoldSurface.copy(alpha = 0.94f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)
                ),
                border = BorderStroke(1.5.dp, if (isGolden) AlarmMutedGold else semantics.accent),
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

        // Create Alarm CTA
        Button(
            onClick = {
                editorAlarm = null
                showEditor = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(GuardianIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Create Guardian Alarm")
        }

        // Alarms List
        if (snapshot.alarms.isEmpty()) {
            Card(
                colors = guardianCardColors(),
                border = cardBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No alarms configured", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Create a Default or Important (Golden) alarm. Edits, disabling, and deletion lock automatically 20 minutes before firing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                val isGolden = alarm.type == AlarmType.IMPORTANT
                val alarmBorder = when {
                    isGolden -> BorderStroke(1.25.dp, AlarmMutedGold.copy(alpha = 0.78f))
                    else -> cardBorder
                }
                val alarmCardBg = if (isGolden) {
                    AlarmGoldSurface.copy(alpha = 0.88f)
                } else {
                    semantics.cardSurface
                }

                Card(
                    colors = guardianCardColors(alarmCardBg),
                    border = alarmBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "%02d:%02d".format(alarm.hour, alarm.minute),
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = if (isGolden) AlarmMutedGold else MaterialTheme.colorScheme.onSurface
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isGolden) AlarmMutedGold.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(1.dp, if (isGolden) AlarmMutedGold else MaterialTheme.colorScheme.outline)
                                    ) {
                                        Text(
                                            text = if (isGolden) "Important (Golden)" else "Default",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isGolden) AlarmMutedGold else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (alarm.wakeUpCheckEnabled) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = semantics.accent.copy(alpha = 0.16f),
                                            border = BorderStroke(1.dp, semantics.accent.copy(alpha = 0.65f))
                                        ) {
                                            Text(
                                                text = "+15m Check",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = semantics.accent,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = alarm.label.ifBlank { "Guardian Alarm" },
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }

                            Switch(
                                checked = alarm.enabled,
                                enabled = !lockStatus.isLocked,
                                onCheckedChange = { checked ->
                                    onToggleAlarm(alarm.id, checked)
                                }
                            )
                        }

                        Text(
                            text = formatRepeatSummary(alarm.repeatDays) +
                                (alarm.nextTriggerEpochMs?.takeIf { alarm.enabled }?.let { trig ->
                                    " • Next: ${AlarmNotificationHelper.formatHm(trig)}"
                                } ?: " • Off"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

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

                        // Future pre-alarm reminder badges
                        val nextTrig = alarm.nextTriggerEpochMs
                        if (alarm.enabled && nextTrig != null) {
                            val slots = AlarmReminderPlanner.planReminders(
                                alarmId = alarm.id,
                                triggerEpochMs = nextTrig,
                                nowEpochMs = nowEpochMs,
                                deliveredKeys = snapshot.deliveredReminderKeys
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AlarmConstants.REMINDER_OFFSETS_HOURS.forEach { h ->
                                    val planned = slots.any { it.offsetHours == h }
                                    val sent = AlarmReminderPlanner.dedupKey(alarm.id, nextTrig, h) in snapshot.deliveredReminderKeys
                                    val chipLabel = when {
                                        sent -> "${h}h sent"
                                        planned -> "${h}h armed"
                                        else -> "${h}h —"
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                                    ) {
                                        Text(
                                            text = chipLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (planned) semantics.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }

                        val photoSummary = if (alarm.randomizePhotoItems) {
                            "2 Random (swappable, or skip → 2 quotes)"
                        } else {
                            alarm.requiredPhotoItemKeys.joinToString(", ") { PhotoChallengeCatalog.labelFor(it) }
                        }
                        val wakeCheckNote = if (alarm.wakeUpCheckEnabled) " + 15m Still-Awake Check" else ""
                        Text(
                            text = "Challenges: ${alarm.simonSaysConfig.gridSize}×${alarm.simonSaysConfig.gridSize} Grid → 4-Sound Order → $photoSummary$wakeCheckNote",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                enabled = !lockStatus.isLocked,
                                onClick = {
                                    editorAlarm = alarm
                                    showEditor = true
                                }
                            ) {
                                Icon(GuardianIcons.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Edit")
                            }
                            TextButton(
                                enabled = !lockStatus.isLocked,
                                onClick = { onDeleteAlarm(alarm.id) },
                                colors = ButtonDefaults.textButtonColors(contentColor = semantics.danger)
                            ) {
                                Icon(GuardianIcons.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }

        // Permissions, Watch 7 & MobileCLIP2-S2 Readiness Panel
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
                    Text("Alarm, Watch 7 & Model Readiness", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = onRefreshReadiness) {
                        Icon(GuardianIcons.Refresh, contentDescription = "Refresh readiness", tint = semantics.accent)
                    }
                }

                ReadinessStatusRow("Exact Alarm Scheduling", readiness.canScheduleExactAlarms)
                ReadinessStatusRow("Full-Screen Lock-Screen Alert", readiness.canUseFullScreenIntent)
                ReadinessStatusRow("Pre-Alarm Notifications", readiness.canPostNotifications)
                ReadinessStatusRow("Camera (Photo Challenge)", readiness.cameraPermissionGranted)
                ReadinessStatusRow(
                    "Galaxy Watch 7 (${readiness.watchStatus.detail.ifBlank { "Checked" }})",
                    readiness.watchStatus.detected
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

        // Debug-only controls (completely stripped in release builds)
        if (BuildConfig.DEBUG) {
            Card(
                colors = guardianCardColors(),
                border = cardBorder,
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
                }
            }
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
internal fun MorningFocusLockCard(remainingMs: Long) {
    val semantics = LocalGuardianColors.current
    val totalSecs = (remainingMs / 1000L).coerceAtLeast(0L)
    Card(
        colors = guardianCardColors(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)),
        border = BorderStroke(1.5.dp, semantics.accent),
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
    var label by remember(initialAlarm) { mutableStateOf(initialAlarm?.label ?: "Morning Alarm") }
    var hourText by remember(initialAlarm) { mutableStateOf((initialAlarm?.hour ?: 7).toString()) }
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

    val dayLabels = listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialAlarm == null) "Create Alarm" else "Edit Alarm") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hourText,
                        onValueChange = { hourText = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("Hour (0-23)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = minuteText,
                        onValueChange = { minuteText = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("Min (0-59)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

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
                            label = { Text(t.displayName) }
                        )
                    }
                }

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

                Text("Repeat Days (empty = one-shot)", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    dayLabels.forEach { (isoDay, shortName) ->
                        val active = isoDay in selectedDays
                        FilterChip(
                            selected = active,
                            onClick = {
                                if (active) selectedDays.remove(isoDay) else selectedDays.add(isoDay)
                            },
                            label = { Text(shortName, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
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
                    Text("2 Random Morning Photos (Swappable)", style = MaterialTheme.typography.bodyMedium)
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Galaxy Watch 7 Smart Wake", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = watchSleepCheck, onCheckedChange = { watchSleepCheck = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Escalating Alarm Volume", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = escalateVol, onCheckedChange = { escalateVol = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Vibrate While Ringing", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = vibrate, onCheckedChange = { vibrate = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val h = (hourText.toIntOrNull() ?: 7).coerceIn(0, 23)
                    val m = (minuteText.toIntOrNull() ?: 0).coerceIn(0, 59)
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

private fun formatRepeatSummary(repeatDays: Set<Int>): String {
    if (repeatDays.isEmpty()) return "One-shot"
    if (repeatDays.size == 7) return "Every day"
    if (repeatDays == setOf(1, 2, 3, 4, 5)) return "Weekdays"
    if (repeatDays == setOf(6, 7)) return "Weekends"
    val names = mapOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")
    return repeatDays.sorted().mapNotNull { names[it] }.joinToString(" · ")
}
