package com.androidguardian.alarm.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.InactivityTimerController
import com.androidguardian.alarm.challenge.SimonSaysPhase
import com.androidguardian.alarm.challenge.SimonSaysStateMachine
import com.androidguardian.alarm.challenge.SimonTapResult
import com.androidguardian.alarm.challenge.photo.ExifBitmapHelper
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.data.GuardianRepository
import com.androidguardian.ui.screens.formatMmSs
import com.androidguardian.ui.theme.AlarmGoldSurface
import com.androidguardian.ui.theme.AlarmMutedGold
import com.androidguardian.ui.theme.AndroidGuardianTheme
import com.androidguardian.ui.theme.ChBgBlack
import com.androidguardian.ui.theme.ChBorder
import com.androidguardian.ui.theme.ChBorderStrong
import com.androidguardian.ui.theme.ChBtnFill
import com.androidguardian.ui.theme.ChCrimson
import com.androidguardian.ui.theme.ChEmber
import com.androidguardian.ui.theme.ChMuted
import com.androidguardian.ui.theme.ChSurface
import com.androidguardian.ui.theme.ChSurfaceDeep
import com.androidguardian.ui.theme.ChText
import com.androidguardian.ui.theme.GuardianIcons
import com.androidguardian.ui.theme.GuardianThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Full-screen lock-screen takeover activity for active Guardian Alarms and Alarm Challenges.
 *
 * Strictly enforces the Pitch-Black Obsidian (#070708) sanctuary aesthetic with ZERO seasonal
 * colors, particles, animations, or SFX. Uses muted gold ONLY for Important (Golden) accents.
 */
class AlarmRingingActivity : ComponentActivity() {
    private lateinit var store: DirectBootAlarmStore
    private val runtimeState = mutableStateOf<ActiveAlarmRuntime?>(null)
    private var lockTaskActive = false

    private val alarmReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AlarmRingingService.BROADCAST_ALARM_DISMISSED,
                AlarmRingingService.BROADCAST_ALARM_SNOOZED -> {
                    exitLockTaskAndFinish()
                }
                AlarmRingingService.BROADCAST_STATE_CHANGED_SAFE,
                AlarmRingingService.BROADCAST_ALARM_STATE_CHANGED,
                AlarmRingingService.BROADCAST_CHALLENGE_TIMED_OUT -> {
                    reloadRuntime()
                }
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = DirectBootAlarmStore(applicationContext)

        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        runCatching { km?.requestDismissKeyguard(this, null) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally suppressed while alarm is active or challenged
            }
        })

        reloadRuntime()
        if (runtimeState.value == null || runtimeState.value?.isActive() != true) {
            finish()
            return
        }

        val filter = IntentFilter().apply {
            addAction(AlarmRingingService.BROADCAST_ALARM_STATE_CHANGED)
            addAction(AlarmRingingService.BROADCAST_ALARM_DISMISSED)
            addAction(AlarmRingingService.BROADCAST_ALARM_SNOOZED)
            addAction(AlarmRingingService.BROADCAST_CHALLENGE_TIMED_OUT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(alarmReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(alarmReceiver, filter)
        }

        if (isUserUnlocked()) {
            val repo = runCatching { GuardianRepository.getInstance(applicationContext) }.getOrNull()
            if (repo != null) {
                lockTaskActive = repo.enterAlarmLockTask(this)
            }
        }

        setContent {
            AndroidGuardianTheme(mode = GuardianThemeMode.ChallengeObsidian) {
                AlarmRingingRoot(
                    runtime = runtimeState.value,
                    onReloadRuntime = { reloadRuntime() },
                    onStartChallenge = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_START_CHALLENGE)
                    },
                    onUserInteraction = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_USER_INTERACTION)
                    },
                    onSnooze = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_SNOOZE)
                    },
                    onAdvanceToPhoto = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_ADVANCE_TO_PHOTO)
                    },
                    onPhotoItemAdvanced = { nextCompletedCount ->
                        store.mutate { cur ->
                            cur.copy(
                                activeRuntime = cur.activeRuntime?.copy(
                                    completedPhotoCount = nextCompletedCount
                                )
                            )
                        }
                        reloadRuntime()
                    },
                    onDismissAfterChallenge = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_DISMISS_AFTER_CHALLENGE)
                    },
                    onDevForceDismiss = {
                        if (BuildConfig.DEBUG) {
                            AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_FORCE_STOP_DEV)
                            exitLockTaskAndFinish()
                        }
                    }
                )
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (runtimeState.value?.isRingingOrChallenged() == true && (
                keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
                )
        ) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reloadRuntime()
    }

    override fun onResume() {
        super.onResume()
        reloadRuntime()
        val rt = runtimeState.value
        if (rt == null || !rt.isRingingOrChallenged()) {
            exitLockTaskAndFinish()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).trimMemory() }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(alarmReceiver) }
        if (isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).alarmPhotoVerifier.unload() }
        }
        if (lockTaskActive && isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).exitAlarmLockTask(this) }
            lockTaskActive = false
        }
        super.onDestroy()
    }

    private fun isUserUnlocked(): Boolean {
        val um = getSystemService(Context.USER_SERVICE) as? UserManager
        return runCatching { um?.isUserUnlocked == true }.getOrDefault(false)
    }

    private fun reloadRuntime() {
        val rt = store.load().activeRuntime
        runtimeState.value = rt?.takeIf { it.isRingingOrChallenged() }
    }

    private fun exitLockTaskAndFinish() {
        if (isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).alarmPhotoVerifier.unload() }
        }
        if (lockTaskActive && isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).exitAlarmLockTask(this) }
            lockTaskActive = false
        }
        finish()
    }

    companion object {
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_INSTANCE_ID = "extra_alarm_instance_id"
    }
}

private val AlarmRingingService.Companion.BROADCAST_STATE_CHANGED_SAFE: String
    get() = BROADCAST_ALARM_STATE_CHANGED

@Composable
private fun AlarmRingingRoot(
    runtime: ActiveAlarmRuntime?,
    onReloadRuntime: () -> Unit,
    onStartChallenge: () -> Unit,
    onUserInteraction: () -> Unit,
    onSnooze: () -> Unit,
    onAdvanceToPhoto: () -> Unit,
    onPhotoItemAdvanced: (Int) -> Unit,
    onDismissAfterChallenge: () -> Unit,
    onDevForceDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isUnlocked = remember {
        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
        runCatching { um?.isUserUnlocked == true }.getOrDefault(false)
    }

    if (runtime == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ChBgBlack),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = ChEmber)
        }
        return
    }

    val isGolden = runtime.alarmType == AlarmType.IMPORTANT
    val primaryAccent = if (isGolden) AlarmMutedGold else ChEmber
    val cardBorderColor = if (isGolden) AlarmMutedGold.copy(alpha = 0.65f) else ChBorder
    val verifier = remember(isUnlocked) {
        if (isUnlocked) {
            GuardianRepository.getInstance(context).alarmPhotoVerifier
        } else {
            OnnxMobileClipPhotoVerifier(context)
        }
    }
    DisposableEffect(verifier, isUnlocked) {
        onDispose {
            if (!isUnlocked) {
                verifier.unload()
            }
        }
    }
    val verifierStatus = remember(runtime.alarmInstanceId) { verifier.status() }
    val verifierDetail = remember(runtime.alarmInstanceId) { verifier.statusDetail() }

    val timerController = remember(runtime.alarmInstanceId) { InactivityTimerController() }
    var remainingTimerMs by remember { mutableLongStateOf(AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS) }
    var lastPointerResetAtMs by remember { mutableLongStateOf(0L) }
    var useBackupHarderSimon by remember(runtime.alarmInstanceId) { mutableStateOf(false) }

    LaunchedEffect(
        runtime.phase,
        runtime.challengeDeadlineEpochMs,
        runtime.challengeDeadlineElapsedMs
    ) {
        if (runtime.challengeDeadlineEpochMs > 0L) {
            timerController.restore(
                deadlineEpochMs = runtime.challengeDeadlineEpochMs,
                deadlineElapsedMs = runtime.challengeDeadlineElapsedMs,
                bootCount = runtime.bootCount,
                lastInteractionEpochMs = runtime.lastInteractionEpochMs,
                lastInteractionElapsedMs = runtime.lastInteractionElapsedMs
            )
        }
        while (true) {
            val nowMs = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val bootCount = DirectBootAlarmStore.readBootCount(context)
            remainingTimerMs = timerController.remainingMs(nowMs, nowElapsed, bootCount)
            delay(1_000L)
        }
    }

    val notifyInteraction: () -> Unit = {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (runtime.isInChallenge() && (nowElapsed - lastPointerResetAtMs) >= 250L) {
            lastPointerResetAtMs = nowElapsed
            val nowMs = System.currentTimeMillis()
            val bootCount = DirectBootAlarmStore.readBootCount(context)
            timerController.onUserInteraction(nowMs, nowElapsed, bootCount)
            remainingTimerMs = AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS
            onUserInteraction()
        }
    }

    val interactionModifier = if (runtime.isInChallenge()) {
        Modifier.pointerInput(runtime.alarmInstanceId, runtime.phase) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                notifyInteraction()
            }
        }
    } else {
        Modifier
    }

    Scaffold(
        containerColor = ChBgBlack,
        modifier = Modifier
            .fillMaxSize()
            .then(interactionModifier)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header with Important (Golden) badge + 5-min countdown when in challenge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isGolden) AlarmGoldSurface else ChSurface,
                    border = BorderStroke(1.dp, if (isGolden) AlarmMutedGold else ChBorderStrong)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isGolden) GuardianIcons.Star else GuardianIcons.Alarm,
                            contentDescription = null,
                            tint = primaryAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isGolden) "IMPORTANT (GOLDEN) ALARM" else "GUARDIAN ALARM",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = primaryAccent
                        )
                    }
                }

                if (runtime.isInChallenge()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ChSurfaceDeep,
                        border = BorderStroke(
                            1.dp,
                            if (remainingTimerMs <= 30_000L) ChCrimson else ChBorderStrong
                        )
                    ) {
                        Text(
                            text = "Idle ${formatMmSs((remainingTimerMs + 999L) / 1000L)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (remainingTimerMs <= 30_000L) ChCrimson else ChText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            when (runtime.phase) {
                AlarmRuntimePhase.RINGING -> {
                    useBackupHarderSimon = false
                    RingingAlertContent(
                        runtime = runtime,
                        primaryAccent = primaryAccent,
                        cardBorderColor = cardBorderColor,
                        onStartChallenge = {
                            onStartChallenge()
                            onReloadRuntime()
                        },
                        onSnooze = onSnooze
                    )
                }

                AlarmRuntimePhase.IN_CHALLENGE_SIMON -> {
                    SimonSaysChallengeView(
                        key = "${runtime.alarmInstanceId}:simon",
                        title = "Challenge 1 / 2 • Flashing Grid (Simon Says)",
                        config = runtime.simonConfig,
                        primaryAccent = primaryAccent,
                        cardBorderColor = cardBorderColor,
                        onInteraction = notifyInteraction,
                        onCompleted = {
                            onAdvanceToPhoto()
                            onReloadRuntime()
                        }
                    )
                }

                AlarmRuntimePhase.IN_CHALLENGE_PHOTO -> {
                    if (useBackupHarderSimon) {
                        SimonSaysChallengeView(
                            key = "${runtime.alarmInstanceId}:backup_simon",
                            title = "Backup Challenge (Model Not Installed) • Harder Grid",
                            config = SimonSaysConfig.BACKUP_NO_MODEL_CONFIG,
                            primaryAccent = primaryAccent,
                            cardBorderColor = cardBorderColor,
                            onInteraction = notifyInteraction,
                            onCompleted = {
                                verifier.unload()
                                onDismissAfterChallenge()
                            }
                        )
                    } else {
                        PhotoVerificationChallengeView(
                            runtime = runtime,
                            verifierStatus = verifierStatus,
                            verifierDetail = verifierDetail,
                            primaryAccent = primaryAccent,
                            cardBorderColor = cardBorderColor,
                            onInteraction = notifyInteraction,
                            onVerifyBitmap = { bmp, itemKey ->
                                verifier.verify(bmp, itemKey, ThresholdProfile.BALANCED)
                            },
                            onPhotoItemAdvanced = onPhotoItemAdvanced,
                            onStartBackupHarderSimon = {
                                notifyInteraction()
                                useBackupHarderSimon = true
                            },
                            onAllPhotosPassed = {
                                verifier.unload()
                                onDismissAfterChallenge()
                            },
                            onDevSimulatePhotoPass = {
                                if (BuildConfig.DEBUG) {
                                    verifier.unload()
                                    onDismissAfterChallenge()
                                }
                            }
                        )
                    }
                }

                else -> Unit
            }

            if (BuildConfig.DEBUG) {
                OutlinedButton(
                    onClick = onDevForceDismiss,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ChMuted),
                    border = BorderStroke(1.dp, ChBorderStrong),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("DEV: Force Dismiss & Exit Lock Task")
                }
            }
        }
    }
}

@Composable
private fun RingingAlertContent(
    runtime: ActiveAlarmRuntime,
    primaryAccent: Color,
    cardBorderColor: Color,
    onStartChallenge: () -> Unit,
    onSnooze: () -> Unit
) {
    var currentTimeText by remember {
        mutableStateOf(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")))
    }
    LaunchedEffect(Unit) {
        while (true) {
            currentTimeText = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
            delay(5_000L)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = currentTimeText,
                fontSize = 56.sp,
                fontWeight = FontWeight.Bold,
                color = ChText
            )
            Text(
                text = runtime.alarmLabel.ifBlank { "Guardian Alarm" },
                style = MaterialTheme.typography.headlineSmall,
                color = primaryAccent,
                textAlign = TextAlign.Center
            )
            if (runtime.timedOutNotice) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = ChSurfaceDeep,
                    border = BorderStroke(1.dp, ChCrimson)
                ) {
                    Text(
                        text = "Challenge timed out — tap below to retry",
                        style = MaterialTheme.typography.labelMedium,
                        color = ChCrimson,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            if (!runtime.lastSleepCheckReason.isNullOrBlank()) {
                Text(
                    text = runtime.lastSleepCheckReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = ChMuted,
                    textAlign = TextAlign.Center
                )
            }
            Text(
                text = "Complete Simon Says + Photo Verification to dismiss and activate 30m Morning Focus Lock.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted,
                textAlign = TextAlign.Center
            )
        }
    }

    Button(
        onClick = onStartChallenge,
        colors = ButtonDefaults.buttonColors(
            containerColor = primaryAccent,
            contentColor = Color(0xFF0A0803)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        Text(
            text = if (runtime.timedOutNotice) "Retry Wake-Up Challenge" else "Start Wake-Up Challenge",
            fontWeight = FontWeight.Bold
        )
    }

    if (!runtime.snoozeUsed) {
        OutlinedButton(
            onClick = onSnooze,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChText),
            border = BorderStroke(1.dp, ChBorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(GuardianIcons.Snooze, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Snooze (10 min — 1 use only)")
        }
    } else {
        Text(
            text = "Snooze already used for this alarm occurrence.",
            style = MaterialTheme.typography.labelMedium,
            color = ChMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SimonSaysChallengeView(
    key: String,
    title: String,
    config: SimonSaysConfig,
    primaryAccent: Color,
    cardBorderColor: Color,
    onInteraction: () -> Unit,
    onCompleted: () -> Unit
) {
    val view = LocalView.current
    val machine = remember(key, config) { SimonSaysStateMachine(config) }
    var snap by remember(machine) { mutableStateOf(machine.snapshot()) }
    var activeLitTile by remember(machine) { mutableStateOf<Int?>(null) }
    var pressedLitTile by remember(machine) { mutableStateOf<Int?>(null) }

    LaunchedEffect(snap.phase, snap.currentRound, snap.sequence) {
        when (snap.phase) {
            SimonSaysPhase.COUNTDOWN -> {
                activeLitTile = null
                delay(650L)
                snap = machine.startShowingSequence()
            }
            SimonSaysPhase.SHOWING_SEQUENCE -> {
                activeLitTile = null
                delay(280L)
                for (tile in snap.sequence) {
                    activeLitTile = tile
                    runCatching { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    delay(500L)
                    activeLitTile = null
                    delay(220L)
                }
                snap = machine.finishShowingSequence()
            }
            SimonSaysPhase.ERROR_FLASH -> {
                activeLitTile = null
                runCatching { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                delay(650L)
                snap = machine.regenerateAfterError()
            }
            SimonSaysPhase.ROUND_CLEARED -> {
                activeLitTile = null
                delay(550L)
                snap = machine.advanceToNextRound()
            }
            SimonSaysPhase.COMPLETED -> {
                delay(250L)
                onCompleted()
            }
            SimonSaysPhase.AWAITING_INPUT -> Unit
        }
    }

    LaunchedEffect(pressedLitTile) {
        if (pressedLitTile != null) {
            delay(180L)
            pressedLitTile = null
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = primaryAccent)
            Text(
                text = "Round ${snap.currentRound} / ${snap.totalRounds} • ${snap.gridSize}×${snap.gridSize} grid • ${snap.sequenceLength} tiles",
                style = MaterialTheme.typography.labelMedium,
                color = ChMuted
            )
            val statusPrompt = when (snap.phase) {
                SimonSaysPhase.COUNTDOWN -> "Watch closely..."
                SimonSaysPhase.SHOWING_SEQUENCE -> "Watch closely — memorizing sequence..."
                SimonSaysPhase.AWAITING_INPUT -> "Tap in exact order (${snap.inputProgress} / ${snap.sequenceLength})"
                SimonSaysPhase.ERROR_FLASH -> "Wrong tile! Regenerating new sequence..."
                SimonSaysPhase.ROUND_CLEARED -> "Round cleared! Preparing next round..."
                SimonSaysPhase.COMPLETED -> "Simon Says Complete!"
            }
            Text(
                text = statusPrompt,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (snap.phase == SimonSaysPhase.ERROR_FLASH) ChCrimson else ChText
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        for (row in 0 until snap.gridSize) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (col in 0 until snap.gridSize) {
                    val idx = row * snap.gridSize + col
                    val isLit = activeLitTile == idx || pressedLitTile == idx
                    val isWrong = snap.phase == SimonSaysPhase.ERROR_FLASH && snap.lastWrongTile == idx
                    val tileBg = when {
                        isWrong -> ChCrimson
                        isLit -> primaryAccent
                        else -> ChBtnFill
                    }
                    val tileBorder = when {
                        isWrong -> ChCrimson
                        isLit -> Color.White
                        else -> ChBorderStrong
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(tileBg)
                            .border(2.dp, tileBorder, RoundedCornerShape(14.dp))
                            .clickable(enabled = snap.phase == SimonSaysPhase.AWAITING_INPUT) {
                                onInteraction()
                                pressedLitTile = idx
                                runCatching { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                val result = machine.onTileTapped(idx)
                                snap = machine.snapshot()
                                if (result == SimonTapResult.CHALLENGE_COMPLETE) {
                                    onCompleted()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isLit) Color(0xFF0A0803) else ChMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoVerificationChallengeView(
    runtime: ActiveAlarmRuntime,
    verifierStatus: VerifierStatus,
    verifierDetail: String,
    primaryAccent: Color,
    cardBorderColor: Color,
    onInteraction: () -> Unit,
    onVerifyBitmap: suspend (Bitmap, String) -> com.androidguardian.alarm.challenge.photo.PhotoVerificationResult,
    onPhotoItemAdvanced: (Int) -> Unit,
    onStartBackupHarderSimon: () -> Unit,
    onAllPhotosPassed: () -> Unit,
    onDevSimulatePhotoPass: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val itemKeys = remember(runtime.alarmInstanceId) {
        runtime.resolvedPhotoItemKeys.ifEmpty {
            com.androidguardian.alarm.model.GuardianAlarm.defaultPhotoItemsFor(runtime.alarmType)
        }
    }
    var currentIndex by remember(runtime.alarmInstanceId) {
        mutableIntStateOf(runtime.completedPhotoCount.coerceIn(0, (itemKeys.size - 1).coerceAtLeast(0)))
    }
    val targetKey = itemKeys.getOrElse(currentIndex) { itemKeys.first() }
    val targetItem = remember(targetKey) { PhotoChallengeCatalog.find(targetKey) }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        onInteraction()
    }

    var useFrontCamera by remember(targetKey) { mutableStateOf(targetItem?.preferFrontCamera == true) }
    var flashOn by remember { mutableStateOf(false) }
    var capturedBitmap by remember(targetKey) { mutableStateOf<Bitmap?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var feedback by remember(targetKey) { mutableStateOf<String?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { capturedBitmap?.recycle() }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Challenge 2 / 2 • Photo Verification (${currentIndex + 1} / ${itemKeys.size})",
                style = MaterialTheme.typography.titleMedium,
                color = primaryAccent
            )
            Text(
                text = "Target: ${targetItem?.displayName ?: PhotoChallengeCatalog.labelFor(targetKey)}",
                style = MaterialTheme.typography.titleSmall,
                color = ChText
            )
            Text(
                text = targetItem?.hint ?: "Frame the requested object squarely inside the center box.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted
            )
        }
    }

    if (verifierStatus != VerifierStatus.READY) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
            border = BorderStroke(1.dp, ChCrimson),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = verifierDetail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChText
                )
                Text(
                    text = "Camera preview remains available below for framing checks. In release builds, dismissal substitutes a harder backup Simon Says round (4×4 • 7 tiles • 2 rounds).",
                    style = MaterialTheme.typography.bodySmall,
                    color = ChMuted
                )
                Button(
                    onClick = onStartBackupHarderSimon,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryAccent,
                        contentColor = Color(0xFF0A0803)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Complete Backup Harder Simon Says (4×4 • 7 tiles • 2 rounds)")
                }
                if (BuildConfig.DEBUG) {
                    OutlinedButton(
                        onClick = onDevSimulatePhotoPass,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ChText),
                        border = BorderStroke(1.dp, ChBorderStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("DEV: Simulate Photo Pass")
                    }
                }
            }
        }
    }

    if (!hasCameraPerm) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, ChBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Camera permission is needed for live Photo Verification.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChText
                )
                Button(
                    onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Grant Camera Permission")
                }
            }
        }
    } else if (capturedBitmap != null) {
        val bmp = capturedBitmap!!
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, cardBorderColor),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Captured challenge photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onInteraction()
                            runCatching { capturedBitmap?.recycle() }
                            capturedBitmap = null
                            feedback = null
                        },
                        border = BorderStroke(1.dp, ChBorderStrong),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Retake", color = ChText)
                    }
                    Button(
                        enabled = !isVerifying && verifierStatus == VerifierStatus.READY,
                        onClick = {
                            onInteraction()
                            isVerifying = true
                            feedback = null
                            scope.launch {
                                val res = onVerifyBitmap(bmp, targetKey)
                                isVerifying = false
                                if (res.passed) {
                                    runCatching { capturedBitmap?.recycle() }
                                    capturedBitmap = null
                                    if (currentIndex + 1 >= itemKeys.size) {
                                        onAllPhotosPassed()
                                    } else {
                                        currentIndex += 1
                                        onPhotoItemAdvanced(currentIndex)
                                        feedback = "Item verified! Next: ${PhotoChallengeCatalog.labelFor(itemKeys[currentIndex])}"
                                    }
                                } else {
                                    feedback = res.reason
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryAccent,
                            contentColor = Color(0xFF0A0803)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isVerifying) "Verifying..." else "Verify Photo")
                    }
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .border(1.dp, cardBorderColor, RoundedCornerShape(14.dp))
        ) {
            val previewView = remember { PreviewView(context) }

            LaunchedEffect(useFrontCamera, flashOn) {
                val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                cameraProviderFuture.addListener({
                    val provider = runCatching { cameraProviderFuture.get() }.getOrNull() ?: return@addListener
                    val selector = if (useFrontCamera) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val preview = Preview.Builder().build().apply {
                        setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                        .setFlashMode(if (flashOn && !useFrontCamera) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                        .build()
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                        imageCapture = capture
                    }.onFailure { err ->
                        feedback = "Camera unavailable: ${err.message}"
                    }
                }, ContextCompat.getMainExecutor(context))
            }

            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )

            // Centered square encoder crop guide box
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.78f)
                    .aspectRatio(1f)
                    .border(2.dp, primaryAccent.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                    .semantics { contentDescription = "Square photo framing guide" }
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = {
                        onInteraction()
                        flashOn = !flashOn
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(ChBgBlack.copy(alpha = 0.72f))
                ) {
                    Icon(
                        imageVector = if (flashOn) GuardianIcons.FlashOn else GuardianIcons.FlashOff,
                        contentDescription = "Toggle flash",
                        tint = ChText
                    )
                }
                IconButton(
                    onClick = {
                        onInteraction()
                        useFrontCamera = !useFrontCamera
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(ChBgBlack.copy(alpha = 0.72f))
                ) {
                    Icon(
                        imageVector = GuardianIcons.FlipCamera,
                        contentDescription = "Flip camera",
                        tint = ChText
                    )
                }
            }

            Button(
                enabled = imageCapture != null,
                onClick = {
                    onInteraction()
                    val cap = imageCapture ?: return@Button
                    val photoFile = File(
                        context.createDeviceProtectedStorageContext().cacheDir,
                        "alarm_photo_capture.jpg"
                    )
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                    cap.takePicture(
                        outputOptions,
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                scope.launch {
                                    val decoded = withContext(Dispatchers.IO) {
                                        try {
                                            ExifBitmapHelper.decodeAndRotateFile(photoFile)
                                        } finally {
                                            runCatching { photoFile.delete() }
                                        }
                                    }
                                    if (decoded != null) {
                                        runCatching { capturedBitmap?.recycle() }
                                        capturedBitmap = decoded
                                        feedback = null
                                    } else {
                                        feedback = "Failed to decode captured photo."
                                    }
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                runCatching { photoFile.delete() }
                                feedback = "Capture failed: ${exception.message}"
                            }
                        }
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryAccent,
                    contentColor = Color(0xFF0A0803)
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(14.dp)
            ) {
                Icon(GuardianIcons.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Capture Photo", fontWeight = FontWeight.Bold)
            }
        }
    }

    feedback?.let { msg ->
        Text(
            text = msg,
            style = MaterialTheme.typography.bodyMedium,
            color = ChEmber
        )
    }
}
