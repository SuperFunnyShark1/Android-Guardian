package com.androidguardian.alarm.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.AlarmChallengeSoundSynth
import com.androidguardian.alarm.challenge.InactivityTimerController
import com.androidguardian.alarm.challenge.SimonSaysPhase
import com.androidguardian.alarm.challenge.SimonSaysStateMachine
import com.androidguardian.alarm.challenge.SimonTapResult
import com.androidguardian.alarm.challenge.SoundCue
import com.androidguardian.alarm.challenge.SoundOrderPhase
import com.androidguardian.alarm.challenge.SoundOrderStateMachine
import com.androidguardian.alarm.challenge.SoundTapResult
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.challenge.ChallengeSessionExpiry
import com.androidguardian.challenge.InAppSpeechController
import com.androidguardian.data.GuardianRepository
import com.androidguardian.ui.components.MobileClipPhotoChallengeView
import com.androidguardian.ui.components.SlideToActionBar
import com.androidguardian.ui.screens.formatMmSs
import com.androidguardian.ui.theme.AccentEmerald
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
import com.androidguardian.ui.theme.QuoteAttributionStyle
import com.androidguardian.ui.theme.QuoteInputStyle
import com.androidguardian.ui.theme.QuotePassageStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import uniffi.guardian_bridge.challengeAdvanceJson
import uniffi.guardian_bridge.challengeDevSkipEnabled
import uniffi.guardian_bridge.challengeStartExactQuoteSessionJson
import uniffi.guardian_bridge.verifySpokenQuoteJson
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val AlarmNoOpTextToolbar = object : TextToolbar {
    override val status: TextToolbarStatus = TextToolbarStatus.Hidden
    override fun hide() {}
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) {}
}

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
    private var audioManager: AudioManager? = null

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
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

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
                    onAdvanceToSoundOrder = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_ADVANCE_TO_SOUND_ORDER)
                    },
                    onAdvanceToPhoto = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_ADVANCE_TO_PHOTO)
                    },
                    onUpdatePhotoItems = { items ->
                        AlarmRingingService.updatePhotoItems(this, items)
                        reloadRuntime()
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
                    onSkipPhotosToQuotes = { quoteCount ->
                        AlarmRingingService.skipPhotoToQuotes(this, quoteCount)
                        reloadRuntime()
                    },
                    onConfirmWakeUpCheck = {
                        AlarmRingingService.sendCommand(this, AlarmRingingService.ACTION_CONFIRM_WAKEUP_CHECK)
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val rt = runtimeState.value
        if (rt?.isRingingOrChallenged() == true) {
            val keyCode = event.keyCode
            if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                val allowVolumeAdjust = rt.phase == AlarmRuntimePhase.RINGING ||
                    rt.phase == AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER ||
                    rt.phase == AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK
                if (allowVolumeAdjust && event.action == KeyEvent.ACTION_DOWN) {
                    val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                        AudioManager.ADJUST_LOWER
                    } else {
                        AudioManager.ADJUST_RAISE
                    }
                    runCatching {
                        audioManager?.adjustStreamVolume(
                            AudioManager.STREAM_ALARM,
                            dir,
                            AudioManager.FLAG_SHOW_UI
                        )
                    }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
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
    onAdvanceToSoundOrder: () -> Unit,
    onAdvanceToPhoto: () -> Unit,
    onUpdatePhotoItems: (List<String>) -> Unit,
    onPhotoItemAdvanced: (Int) -> Unit,
    onSkipPhotosToQuotes: (Int) -> Unit,
    onConfirmWakeUpCheck: () -> Unit,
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
    val isWakeUpConfirm = runtime.phase == AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM
    val primaryAccent = when {
        isGolden -> AlarmMutedGold
        else -> ChEmber
    }
    val cardBorderColor = when {
        isGolden -> AlarmMutedGold.copy(alpha = 0.65f)
        else -> ChBorder
    }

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
    val verifierStatus = remember(runtime.alarmInstanceId, runtime.phase) { verifier.status() }
    val verifierDetail = remember(runtime.alarmInstanceId, runtime.phase) { verifier.statusDetail() }

    val timerController = remember(runtime.alarmInstanceId, runtime.phase) {
        InactivityTimerController(
            if (isWakeUpConfirm) AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS
            else AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS
        )
    }
    var remainingTimerMs by remember(runtime.alarmInstanceId, runtime.phase) {
        mutableLongStateOf(
            if (isWakeUpConfirm) AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS
            else AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS
        )
    }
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header with badge + countdown when in challenge or wakeup check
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
                            text = when {
                                isWakeUpConfirm -> "15-MIN STILL-AWAKE CHECK"
                                isGolden -> "IMPORTANT (GOLDEN) ALARM"
                                else -> "GUARDIAN ALARM"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = primaryAccent
                        )
                    }
                }

                if (runtime.isInChallenge() || isWakeUpConfirm) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ChSurfaceDeep,
                        border = BorderStroke(
                            1.dp,
                            if (remainingTimerMs <= 30_000L) ChCrimson else ChBorderStrong
                        )
                    ) {
                        val timerPrefix = if (isWakeUpConfirm) "Confirm" else "Idle"
                        Text(
                            text = "$timerPrefix ${formatMmSs((remainingTimerMs + 999L) / 1000L)}",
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
                        title = "Stage 1 of 3 · Flashing Grid (3×3 Simon Says)",
                        config = runtime.simonConfig,
                        primaryAccent = primaryAccent,
                        cardBorderColor = cardBorderColor,
                        onInteraction = notifyInteraction,
                        onCompleted = {
                            onAdvanceToSoundOrder()
                            onReloadRuntime()
                        }
                    )
                }

                AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER -> {
                    SoundOrderChallengeView(
                        key = "${runtime.alarmInstanceId}:sound",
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
                        val photoKeys = runtime.resolvedPhotoItemKeys.ifEmpty {
                            GuardianAlarm.defaultPhotoItemsFor(runtime.alarmType)
                        }
                        var verifiedSet by remember(runtime.alarmInstanceId, photoKeys.size) {
                            mutableStateOf(
                                (0 until runtime.completedPhotoCount.coerceIn(0, photoKeys.size)).toSet()
                            )
                        }
                        var activeSlotIdx by remember(runtime.alarmInstanceId, photoKeys.size) {
                            mutableIntStateOf(
                                photoKeys.indices.firstOrNull { it !in verifiedSet } ?: 0
                            )
                        }
                        val remainingPhotoCount = (photoKeys.size - verifiedSet.size).coerceIn(1, 2)

                        MobileClipPhotoChallengeView(
                            headerTitle = "Stage 3 of 3 · Photo Verification",
                            itemKeys = photoKeys,
                            verifiedIndices = verifiedSet,
                            currentIndex = activeSlotIdx,
                            allowedPool = PhotoChallengeCatalog.ALARM_POOL_KEYS,
                            verifierStatus = verifierStatus,
                            verifierDetail = verifierDetail,
                            primaryAccent = primaryAccent,
                            cardBorderColor = cardBorderColor,
                            skipButtonLabel = "Skip Photos (Complete $remainingPhotoCount Quote${if (remainingPhotoCount == 1) "" else "s"} Instead)",
                            backupActionLabel = "Complete Backup Harder Simon Says (4×4 • 7 tiles • 2 rounds)",
                            onInteraction = notifyInteraction,
                            onSelectSlot = { idx ->
                                if (idx in photoKeys.indices && idx !in verifiedSet) {
                                    activeSlotIdx = idx
                                }
                            },
                            onReplaceSlot = { slotIdx, newKey ->
                                val updated = PhotoChallengeCatalog.swapOrReplaceSlot(
                                    currentSlots = photoKeys,
                                    verifiedIndices = verifiedSet,
                                    slotIndex = slotIdx,
                                    newItemKey = newKey,
                                    allowedPool = PhotoChallengeCatalog.ALARM_POOL_KEYS
                                )
                                onUpdatePhotoItems(updated)
                            },
                            onVerifyBitmap = { bmp, itemKey ->
                                verifier.verify(bmp, itemKey, ThresholdProfile.BALANCED)
                            },
                            onSlotVerified = { slotIdx ->
                                val nextVerified = verifiedSet + slotIdx
                                verifiedSet = nextVerified
                                val nextIdx = photoKeys.indices.firstOrNull { it !in nextVerified }
                                if (nextIdx == null) {
                                    verifier.unload()
                                    onDismissAfterChallenge()
                                } else {
                                    activeSlotIdx = nextIdx
                                    onPhotoItemAdvanced(nextVerified.size)
                                }
                            },
                            onSkipPhotos = {
                                verifier.unload()
                                onSkipPhotosToQuotes(remainingPhotoCount)
                            },
                            onBackupAction = {
                                notifyInteraction()
                                useBackupHarderSimon = true
                            },
                            onDevSimulatePhotoPass = {
                                if (BuildConfig.DEBUG) {
                                    val nextVerified = verifiedSet + activeSlotIdx
                                    verifiedSet = nextVerified
                                    val nextIdx = photoKeys.indices.firstOrNull { it !in nextVerified }
                                    if (nextIdx == null) {
                                        verifier.unload()
                                        onDismissAfterChallenge()
                                    } else {
                                        activeSlotIdx = nextIdx
                                        onPhotoItemAdvanced(nextVerified.size)
                                    }
                                }
                            }
                        )
                    }
                }

                AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK -> {
                    val qCount = runtime.fallbackQuoteCount.coerceIn(1, 2)
                    AlarmQuoteFallbackChallengeView(
                        key = "${runtime.alarmInstanceId}:quotes:$qCount",
                        quoteCount = qCount,
                        primaryAccent = primaryAccent,
                        cardBorderColor = cardBorderColor,
                        onInteraction = notifyInteraction,
                        onCompleted = onDismissAfterChallenge
                    )
                }

                AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM -> {
                    WakeUpCheckConfirmContent(
                        runtime = runtime,
                        remainingMs = remainingTimerMs,
                        primaryAccent = primaryAccent,
                        cardBorderColor = cardBorderColor,
                        onConfirmWakeUpCheck = onConfirmWakeUpCheck
                    )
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
                        text = "Challenge timed out after 2 min of inactivity — slide below to retry",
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
                text = "Volume buttons lower sound temporarily (+1 intensity every 2s to max). Sliding stops alarm sound and starts: 3×3 Grid → 4-Sound Order → 2 Photos (or 2 Quotes), with a 2-min inactivity timer.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted,
                textAlign = TextAlign.Center
            )
        }
    }

    SlideToActionBar(
        label = if (runtime.timedOutNotice) "Slide to Retry Wake-Up Challenge" else "Slide to Start Wake-Up Challenge",
        accentColor = primaryAccent,
        resetKey = "${runtime.alarmInstanceId}:${runtime.lastInteractionEpochMs}:${runtime.timedOutNotice}",
        confirmedLabel = "Starting Challenge...",
        onConfirmed = onStartChallenge
    )

    if (!runtime.snoozeUsed) {
        OutlinedButton(
            onClick = onSnooze,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChText),
            border = BorderStroke(1.dp, ChBorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(GuardianIcons.Snooze, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("  Snooze (10 min — 1 use only)")
        }
    } else {
        Text(
            text = "Snooze unavailable for this alarm occurrence.",
            style = MaterialTheme.typography.labelMedium,
            color = ChMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun WakeUpCheckConfirmContent(
    runtime: ActiveAlarmRuntime,
    remainingMs: Long,
    primaryAccent: Color,
    cardBorderColor: Color,
    onConfirmWakeUpCheck: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.5.dp, primaryAccent),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = formatMmSs((remainingMs + 999L) / 1000L),
                fontSize = 52.sp,
                fontWeight = FontWeight.Bold,
                color = if (remainingMs <= 30_000L) ChCrimson else primaryAccent
            )
            Text(
                text = runtime.alarmLabel.ifBlank { "15-Minute Still-Awake Check" },
                style = MaterialTheme.typography.headlineSmall,
                color = ChText,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Slide the confirmation bar below within 3 minutes to prove you are still awake. Otherwise a normal Guardian Alarm will activate and require completing all challenges.",
                style = MaterialTheme.typography.bodyMedium,
                color = ChMuted,
                textAlign = TextAlign.Center
            )
        }
    }

    SlideToActionBar(
        label = "Slide to Confirm I'm Awake",
        accentColor = AccentEmerald,
        resetKey = "${runtime.alarmInstanceId}:wakeup",
        confirmedLabel = "Confirmed!",
        onConfirmed = onConfirmWakeUpCheck
    )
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
                SimonSaysPhase.COMPLETED -> "Stage 1 Complete!"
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
private fun SoundOrderChallengeView(
    key: String,
    primaryAccent: Color,
    cardBorderColor: Color,
    onInteraction: () -> Unit,
    onCompleted: () -> Unit
) {
    val view = LocalView.current
    val machine = remember(key) { SoundOrderStateMachine() }
    val synth = remember(key) { AlarmChallengeSoundSynth() }
    var snap by remember(machine) { mutableStateOf(machine.snapshot()) }
    var playingStepNum by remember(machine) { mutableIntStateOf(0) }
    var previewLitCue by remember(machine) { mutableStateOf<SoundCue?>(null) }
    var isPreviewingAll by remember(machine) { mutableStateOf(false) }

    DisposableEffect(synth) {
        onDispose { synth.release() }
    }

    LaunchedEffect(snap.phase, snap.attemptCount, snap.targetOrder) {
        when (snap.phase) {
            SoundOrderPhase.PLAYING_SEQUENCE -> {
                isPreviewingAll = false
                previewLitCue = null
                delay(350L)
                snap.targetOrder.forEachIndexed { idx, cue ->
                    playingStepNum = idx + 1
                    synth.playCue(cue)
                    delay(synth.durationMs(cue) + 260L)
                }
                playingStepNum = 0
                snap = machine.onSequencePlaybackFinished()
            }
            SoundOrderPhase.ERROR_FLASH -> {
                runCatching { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                delay(700L)
                snap = machine.onErrorFlashFinished()
            }
            SoundOrderPhase.COMPLETED -> {
                delay(260L)
                onCompleted()
            }
            SoundOrderPhase.WAITING_INPUT -> Unit
        }
    }

    LaunchedEffect(isPreviewingAll) {
        if (!isPreviewingAll) return@LaunchedEffect
        for (cue in SoundCue.entries) {
            previewLitCue = cue
            synth.playCue(cue)
            delay(synth.durationMs(cue) + 200L)
        }
        previewLitCue = null
        isPreviewingAll = false
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Stage 2 of 3 · 4-Sound Order Memory",
                style = MaterialTheme.typography.titleMedium,
                color = primaryAccent
            )
            Text(
                text = "Listen to the 4 distinct sounds played in a random order, then tap them back in exact order.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted
            )
            val statusPrompt = when (snap.phase) {
                SoundOrderPhase.PLAYING_SEQUENCE ->
                    "Listening carefully... playing sound $playingStepNum / ${snap.totalCues}"
                SoundOrderPhase.WAITING_INPUT ->
                    "Tap in exact heard order (${snap.inputProgress} / ${snap.totalCues})"
                SoundOrderPhase.ERROR_FLASH ->
                    "Wrong sound! Generating a new random order..."
                SoundOrderPhase.COMPLETED ->
                    "4-Sound Order Complete!"
            }
            Text(
                text = statusPrompt,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (snap.phase == SoundOrderPhase.ERROR_FLASH) ChCrimson else ChText
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    enabled = snap.phase == SoundOrderPhase.WAITING_INPUT && !isPreviewingAll,
                    onClick = {
                        onInteraction()
                        snap = machine.requestReplaySequence()
                    },
                    border = BorderStroke(1.dp, ChBorderStrong),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Replay Target Order", color = ChText)
                }
                OutlinedButton(
                    enabled = snap.phase == SoundOrderPhase.WAITING_INPUT && !isPreviewingAll,
                    onClick = {
                        onInteraction()
                        isPreviewingAll = true
                    },
                    border = BorderStroke(1.dp, ChBorderStrong),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Preview Pads", color = ChEmber)
                }
            }
        }
    }

    val cues = SoundCue.entries
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        cues.chunked(2).forEach { rowCues ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowCues.forEach { cue ->
                    val enteredIdx = snap.enteredOrder.indexOf(cue)
                    val isWrong = snap.phase == SoundOrderPhase.ERROR_FLASH && snap.lastWrongCue == cue
                    val isLit = previewLitCue == cue
                    val isDone = enteredIdx >= 0
                    val bg = when {
                        isWrong -> ChCrimson.copy(alpha = 0.25f)
                        isLit -> primaryAccent.copy(alpha = 0.28f)
                        isDone -> AccentEmerald.copy(alpha = 0.16f)
                        else -> ChBtnFill
                    }
                    val border = when {
                        isWrong -> ChCrimson
                        isLit -> primaryAccent
                        isDone -> AccentEmerald
                        else -> ChBorderStrong
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = bg),
                        border = BorderStroke(1.5.dp, border),
                        modifier = Modifier
                            .weight(1f)
                            .height(104.dp)
                            .clickable(enabled = snap.phase == SoundOrderPhase.WAITING_INPUT && !isPreviewingAll && !isDone) {
                                onInteraction()
                                synth.playCue(cue)
                                runCatching { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                val res = machine.onCueTapped(cue)
                                snap = machine.snapshot()
                                if (res == SoundTapResult.COMPLETED) {
                                    onCompleted()
                                }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = cue.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isDone) AccentEmerald else ChText
                            )
                            Text(
                                text = if (isDone) "Step #${enteredIdx + 1}" else cue.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDone) AccentEmerald else ChMuted
                            )
                        }
                    }
                }
            }
        }
    }

    if (BuildConfig.DEBUG) {
        OutlinedButton(
            onClick = {
                onInteraction()
                onCompleted()
            },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChMuted),
            border = BorderStroke(1.dp, ChBorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("DEV: Pass 4-Sound Order")
        }
    }
}

private data class EmbeddedQuoteStepState(
    val sessionId: String,
    val currentQuoteIndex: Int,
    val totalQuotes: Int,
    val quoteText: String,
    val quoteAttribution: String,
    val quoteCategory: String,
    val audioFile: String?,
    val stepName: String,
    val segmentIndex: Int,
    val totalSegments: Int,
    val expectedSegmentText: String?,
    val micSkipApplied: Boolean,
    val feedback: String? = null
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlarmQuoteFallbackChallengeView(
    key: String,
    quoteCount: Int,
    primaryAccent: Color,
    cardBorderColor: Color,
    onInteraction: () -> Unit,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    var quoteState by remember(key) { mutableStateOf<EmbeddedQuoteStepState?>(null) }
    var initError by remember(key) { mutableStateOf<String?>(null) }
    var typedInput by remember(quoteState?.sessionId, quoteState?.currentQuoteIndex, quoteState?.stepName, quoteState?.segmentIndex) {
        mutableStateOf("")
    }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    val devSkipAllowed = remember {
        BuildConfig.DEBUG && runCatching { challengeDevSkipEnabled() }.getOrDefault(false)
    }

    DisposableEffect(Unit) {
        onDispose {
            player?.release()
            player = null
        }
    }

    fun parseEmbeddedSession(rawJson: String, feedback: String? = null): EmbeddedQuoteStepState {
        val obj = JSONObject(rawJson)
        val q = obj.getJSONObject("current_quote")
        val segmentsJson = q.optJSONArray("segments")
        val segments = if (segmentsJson != null) {
            List(segmentsJson.length()) { i -> segmentsJson.optString(i) }
        } else {
            emptyList()
        }
        val stepObj = obj.optJSONObject("current_step")
        val stepName = stepObj?.optString("step_type")?.takeIf { it.isNotBlank() } ?: "type_segment"
        val segIdx = stepObj?.optInt("segment_index", 0) ?: 0
        val totalSegs = stepObj?.optInt("total_segments", segments.size.coerceAtLeast(1)) ?: segments.size.coerceAtLeast(1)
        val expectedSegText = stepObj?.optString("expected_text")?.takeIf { it.isNotBlank() }
            ?: segments.getOrNull(segIdx)
        val catRaw = q.optString("category", "bible").lowercase()
        val catDisplay = when (catRaw) {
            "bible" -> "Bible"
            "stoic" -> "Stoic"
            "dostoevsky" -> "Dostoevsky"
            "western_classic" -> "Western Classic"
            else -> catRaw
        }
        return EmbeddedQuoteStepState(
            sessionId = obj.getString("session_id"),
            currentQuoteIndex = obj.optInt("current_quote_index", 0),
            totalQuotes = obj.optInt("total_quotes", quoteCount),
            quoteText = q.optString("text"),
            quoteAttribution = listOfNotNull(
                q.optString("author").takeIf { it.isNotBlank() },
                q.optString("work").takeIf { it.isNotBlank() },
                q.optString("reference").takeIf { it.isNotBlank() }
            ).joinToString(" — "),
            quoteCategory = catDisplay,
            audioFile = q.optString("audio_file").takeIf { it.isNotBlank() },
            stepName = stepName,
            segmentIndex = segIdx,
            totalSegments = totalSegs,
            expectedSegmentText = expectedSegText,
            micSkipApplied = obj.optBoolean("mic_skip_penalty_applied", false),
            feedback = feedback
        )
    }

    fun startSession(feedback: String? = null): Result<Unit> = runCatching {
        val raw = challengeStartExactQuoteSessionJson(
            actionKind = "alarm_photo_skip",
            targetValue = "",
            quoteCount = quoteCount.toUInt(),
            nowSecs = (System.currentTimeMillis() / 1000L).coerceAtLeast(1L).toULong()
        )
        quoteState = parseEmbeddedSession(raw, feedback)
    }

    fun submitJson(submissionJson: String) {
        val cur = quoteState ?: return
        onInteraction()
        val nowSecs = (System.currentTimeMillis() / 1000L).coerceAtLeast(1L).toULong()
        runCatching {
            challengeAdvanceJson(cur.sessionId, submissionJson, nowSecs)
        }.onSuccess { raw ->
            val obj = JSONObject(raw)
            when (obj.optString("status")) {
                "completed" -> onCompleted()
                "in_progress" -> {
                    quoteState = parseEmbeddedSession(obj.getJSONObject("session").toString())
                }
            }
        }.onFailure { err ->
            // The alarm is still ringing-locked, so replace a dead session instead of stranding the user on it
            if (ChallengeSessionExpiry.sessionEndedMessage(err.message) != null) {
                startSession(feedback = ChallengeSessionExpiry.RESTARTED_MESSAGE).onFailure { restartErr ->
                    quoteState = cur.copy(feedback = restartErr.message ?: "Could not restart the challenge")
                }
            } else {
                quoteState = cur.copy(feedback = err.message ?: "Step rejected")
            }
        }
    }

    val speechController = remember(context) {
        InAppSpeechController(
            context = context,
            onInteraction = onInteraction,
            onTranscriptReady = { transcript, duration ->
                val cur = quoteState ?: return@InAppSpeechController
                runCatching {
                    verifySpokenQuoteJson(
                        expectedText = cur.quoteText,
                        transcript = transcript,
                        speechDurationMs = duration.toULong(),
                        totalRecordingMs = duration.toULong(),
                        referenceAudioDurationMs = null,
                        vadSpeechRatio = null,
                        engineName = "android.speech.SpeechRecognizer"
                    )
                }.onSuccess { vRaw ->
                    val parsed = JSONObject(vRaw)
                    if (parsed.optBoolean("passed", false)) {
                        val out = JSONObject().apply {
                            put("transcript", transcript)
                            put("speech_duration_ms", duration)
                            put("total_recording_ms", duration)
                            put("vad_speech_ratio", JSONObject.NULL)
                            put("engine_name", "android.speech.SpeechRecognizer")
                        }
                        submitJson(JSONObject().apply {
                            put("kind", "speech_verified")
                            put("output", out)
                        }.toString())
                    } else {
                        val reason = parsed.optJSONObject("failure")?.optString("reason") ?: "Speech did not match"
                        quoteState = cur.copy(feedback = "Speech check failed ($reason). Try again or skip mic.")
                    }
                }.onFailure {
                    quoteState = cur.copy(feedback = "Speech verify error: ${it.message}")
                }
            }
        )
    }
    val speechUiState by speechController.uiState.collectAsState()
    val stopAlarmQuoteAudio: () -> Unit = {
        runCatching {
            player?.pause()
            player?.seekTo(0L)
        }
    }
    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            stopAlarmQuoteAudio()
            speechController.startListening()
        } else {
            quoteState = quoteState?.copy(feedback = "Microphone permission denied. Use Skip Mic if needed.")
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val typingBringIntoView = remember { BringIntoViewRequester() }
    DisposableEffect(speechController) {
        onDispose { speechController.destroy() }
    }

    LaunchedEffect(key, quoteCount) {
        startSession().onFailure { err ->
            initError = err.message ?: "Failed to initialize quote fallback session"
        }
    }

    if (initError != null) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
            border = BorderStroke(1.dp, ChCrimson),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quote Fallback Unavailable: $initError", color = ChCrimson)
            }
        }
        return
    }

    val cur = quoteState ?: run {
        Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = primaryAccent)
        }
        return
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Stage 3 of 3 · Photo Skip Replacement (${cur.currentQuoteIndex + 1} / ${cur.totalQuotes} • ${cur.quoteCategory})",
                style = MaterialTheme.typography.titleMedium,
                color = primaryAccent
            )
            Text(
                text = "Complete ${cur.totalQuotes} quote${if (cur.totalQuotes == 1) "" else "s"} to dismiss the alarm.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted
            )
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, ChBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        DisableSelection {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(cur.quoteText, style = QuotePassageStyle.copy(color = ChText))
                Text(cur.quoteAttribution, style = QuoteAttributionStyle.copy(color = primaryAccent))
            }
        }
    }

    val normalizedAudioPath = remember(cur.audioFile) {
        cur.audioFile?.trimStart('/')?.let { raw ->
            if (raw.startsWith("audio/")) raw else "audio/$raw"
        }
    }
    val audioAvailable = remember(normalizedAudioPath) {
        if (normalizedAudioPath.isNullOrBlank()) false else runCatching {
            context.assets.open(normalizedAudioPath).use { true }
        }.getOrDefault(false)
    }
    if (audioAvailable && normalizedAudioPath != null) {
        OutlinedButton(
            onClick = {
                onInteraction()
                if (speechUiState.isListening) {
                    speechController.cancel()
                }
                val activePlayer = player ?: ExoPlayer.Builder(context).build().also { player = it }
                activePlayer.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///$normalizedAudioPath")))
                activePlayer.prepare()
                activePlayer.play()
            },
            enabled = !speechUiState.isListening,
            border = BorderStroke(1.dp, ChBorderStrong)
        ) {
            Text(
                if (speechUiState.isListening) "Audio Disabled While Recording" else "Play / Replay Audio",
                color = ChText
            )
        }
    }

    when (cur.stepName) {
        "listen_audio" -> {
            Button(
                onClick = {
                    submitJson(JSONObject().apply { put("kind", "audio_listened") }.toString())
                },
                colors = ButtonDefaults.buttonColors(containerColor = primaryAccent, contentColor = Color(0xFF0A0803)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("I Listened — Continue", fontWeight = FontWeight.Bold)
            }
        }
        "speak_quote" -> {
            Button(
                onClick = {
                    onInteraction()
                    if (speechUiState.isListening) {
                        speechController.finishAndVerify()
                    } else if (!speechController.hasMicrophonePermission()) {
                        stopAlarmQuoteAudio()
                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        stopAlarmQuoteAudio()
                        speechController.startListening()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = primaryAccent, contentColor = Color(0xFF0A0803)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (speechUiState.isListening) "Done Speaking — Verify" else "Start Speaking",
                    fontWeight = FontWeight.Bold
                )
            }
            if (speechUiState.isListening) {
                LinearProgressIndicator(
                    progress = { speechUiState.micLevel.coerceIn(0.04f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = primaryAccent
                )
                OutlinedButton(
                    onClick = { speechController.cancel() },
                    border = BorderStroke(1.dp, ChBorderStrong),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Clear & Restart Recording", color = ChText)
                }
            }
            speechUiState.statusMessage?.let { status ->
                Text(status, style = MaterialTheme.typography.bodySmall, color = primaryAccent)
            }
            if (speechUiState.liveTranscript.isNotBlank()) {
                Text(
                    text = "Heard so far: ${speechUiState.liveTranscript}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ChText
                )
            }
            speechUiState.errorMessage?.let { errMsg ->
                Text(errMsg, style = MaterialTheme.typography.bodySmall, color = ChCrimson)
            }
            OutlinedButton(
                onClick = {
                    speechController.cancel()
                    submitJson(JSONObject().apply { put("kind", "skip_microphone") }.toString())
                },
                border = BorderStroke(1.dp, ChBorderStrong),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (cur.micSkipApplied) "Skip Mic Step"
                    else "Skip Mic (+1 Extra Quote, once per session)",
                    color = ChText
                )
            }
        }
        else -> {
            Text(
                text = "Type Segment ${cur.segmentIndex + 1} / ${cur.totalSegments}",
                style = MaterialTheme.typography.labelMedium,
                color = primaryAccent
            )
            cur.expectedSegmentText?.let { seg ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
                    border = BorderStroke(1.dp, ChBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    DisableSelection {
                        Text(
                            text = seg,
                            style = QuoteInputStyle.copy(color = ChText),
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(typingBringIntoView),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompositionLocalProvider(LocalTextToolbar provides AlarmNoOpTextToolbar) {
                    OutlinedTextField(
                        value = typedInput,
                        onValueChange = {
                            onInteraction()
                            typedInput = it
                        },
                        textStyle = QuoteInputStyle.copy(color = ChText),
                        label = { Text("Type current segment") },
                        minLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusEvent { focusState ->
                                if (focusState.isFocused) {
                                    coroutineScope.launch {
                                        delay(220L)
                                        typingBringIntoView.bringIntoView()
                                    }
                                }
                            }
                    )
                }
                Button(
                    onClick = {
                        submitJson(
                            JSONObject().apply {
                                put("kind", "segment_typed")
                                put("text", typedInput)
                            }.toString()
                        )
                    },
                    enabled = typedInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryAccent, contentColor = Color(0xFF0A0803)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Verify Segment", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    cur.feedback?.let { msg ->
        Text(msg, style = MaterialTheme.typography.bodySmall, color = ChCrimson)
    }

    if (devSkipAllowed) {
        OutlinedButton(
            onClick = {
                submitJson(JSONObject().apply { put("kind", "dev_skip_step") }.toString())
            },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChMuted),
            border = BorderStroke(1.dp, ChBorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("DEV SKIP QUOTE STEP")
        }
    }
}
