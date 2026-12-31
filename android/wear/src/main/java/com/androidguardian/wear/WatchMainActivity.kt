package com.androidguardian.wear

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.androidguardian.wear.contract.WearAlarmType
import kotlinx.coroutines.launch

private val WatchObsidianBg = Color(0xFF070708)
private val WatchSurface = Color(0xFF141518)
private val WatchAccent = Color(0xFFE07A3F)
private val WatchGold = Color(0xFFC9A24B)
private val WatchMuted = Color(0xFF9EA3AE)

class WatchMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchStateStore.init(applicationContext)
        setContent {
            MaterialTheme {
                WatchCompanionScreen()
            }
        }
    }
}

@Composable
private fun WatchCompanionScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by WatchStateStore.state.collectAsState()
    var healthGranted by remember {
        mutableStateOf(WatchSleepMonitorService.hasRequiredHealthPermission(context))
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        healthGranted = WatchSleepMonitorService.hasRequiredHealthPermission(context)
        scope.launch { WatchMessageSender.sendWatchStatus(context) }
    }

    LaunchedEffect(Unit) {
        WatchMessageSender.sendWatchStatus(context)
    }

    Scaffold(
        timeText = { TimeText() },
        modifier = Modifier
            .fillMaxSize()
            .background(WatchObsidianBg)
    ) {
        if (uiState.isAlarmVibrating) {
            // Minimal Alarm Status Screen — strictly NO Dismiss button!
            val isGolden = uiState.activeAlarmType == WearAlarmType.IMPORTANT
            val accent = if (isGolden) WatchGold else WatchAccent
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(WatchObsidianBg)
                    .padding(horizontal = 16.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
            ) {
                Text(
                    text = if (isGolden) "IMPORTANT (GOLDEN)" else "GUARDIAN ALARM",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = uiState.activeAlarmLabel,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
                Text(
                    text = "Complete challenges on phone",
                    fontSize = 12.sp,
                    color = WatchMuted,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = {
                        val id = uiState.activeAlarmInstanceId ?: return@Button
                        WatchStateStore.markSnoozeRequested()
                        scope.launch {
                            WatchMessageSender.sendSnoozeRequest(context, id)
                        }
                    },
                    enabled = !uiState.snoozeRequested,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = if (uiState.snoozeRequested) WatchSurface else accent,
                        contentColor = if (uiState.snoozeRequested) WatchMuted else Color.Black
                    ),
                    modifier = Modifier.fillMaxWidth(0.85f)
                ) {
                    Text(
                        text = if (uiState.snoozeRequested) "Snooze Sent" else "Snooze 10m",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else {
            ScalingLazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(WatchObsidianBg),
                contentPadding = PaddingValues(top = 28.dp, bottom = 24.dp, start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                item {
                    Text(
                        text = "Guardian Watch",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = WatchAccent,
                        textAlign = TextAlign.Center
                    )
                }
                item {
                    val statusLine = when {
                        uiState.isSleepArmed -> "Sleep Proxy Armed"
                        else -> uiState.lastStatusDetail
                    }
                    Text(
                        text = statusLine,
                        fontSize = 12.sp,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                }
                item {
                    val sampleText = uiState.lastSample?.let { s ->
                        "${s.state.name.replace('_', ' ')} • HR ${s.hrBpm.toInt()} (base ${s.hrBaselineBpm.toInt()})"
                    } ?: "Sensors: ${uiState.activeSensorSource.name.replace('_', ' ')}"
                    Text(
                        text = sampleText,
                        fontSize = 11.sp,
                        color = WatchMuted,
                        textAlign = TextAlign.Center
                    )
                }
                if (!healthGranted) {
                    item {
                        Chip(
                            onClick = {
                                val perms = buildList {
                                    addAll(WatchSleepMonitorService.requiredHealthPermissions())
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                                permLauncher.launch(perms.toTypedArray())
                            },
                            label = { Text("Grant HR Permission", fontSize = 12.sp) },
                            colors = ChipDefaults.primaryChipColors(
                                backgroundColor = WatchAccent,
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                item {
                    Chip(
                        onClick = {
                            WatchStateStore.setCsvLoggingEnabled(context, !uiState.csvLoggingEnabled)
                        },
                        label = {
                            Text(
                                text = if (uiState.csvLoggingEnabled) "CSV Log: ON" else "CSV Log: OFF",
                                fontSize = 12.sp
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors(backgroundColor = WatchSurface),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Chip(
                        onClick = {
                            scope.launch {
                                val ok = WatchMessageSender.sendWatchStatus(context)
                                WatchStateStore.updateStatusDetail(
                                    if (ok) "Synced with phone" else "Phone unreachable"
                                )
                            }
                        },
                        label = { Text("Sync Status", fontSize = 12.sp) },
                        colors = ChipDefaults.secondaryChipColors(backgroundColor = WatchSurface),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
