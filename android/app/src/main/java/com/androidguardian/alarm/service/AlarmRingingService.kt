package com.androidguardian.alarm.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.AlarmChallengeSoundSynth
import com.androidguardian.alarm.challenge.InactivityTimerController
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmAudioProfile
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.PendingWakeUpCheck
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmNotificationHelper
import com.androidguardian.alarm.scheduler.AlarmScheduler
import com.androidguardian.alarm.sleep.WearCompanionClient
import com.androidguardian.alarm.ui.AlarmRingingActivity
import com.androidguardian.data.GuardianRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Foreground service driving alarm audio (`USAGE_ALARM`), vibration, a strictly scoped
 * WakeLock (held ONLY while ringing/challenged, never idle), the 2-minute challenge
 * inactivity watchdog, and the optional 15-minute Still-Awake check with 3-minute confirm window.
 */
class AlarmRingingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: DirectBootAlarmStore
    private val inactivityTimer = InactivityTimerController()
    private val wakeUpCheckTimer = InactivityTimerController(AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS)
    private val wakeUpCheckSynth by lazy { AlarmChallengeSoundSynth() }

    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var vibrator: Vibrator? = null
    private var escalationJob: Job? = null
    private var watchdogJob: Job? = null
    private var savedAlarmVolume: Int? = null

    override fun onCreate() {
        super.onCreate()
        store = DirectBootAlarmStore(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START_RINGING
        when (action) {
            ACTION_START_RINGING -> handleStartRinging(intent)
            ACTION_START_CHALLENGE -> handleStartChallenge()
            ACTION_USER_INTERACTION -> handleUserInteraction()
            ACTION_ADVANCE_TO_SOUND_ORDER -> handleAdvanceToSoundOrder()
            ACTION_ADVANCE_TO_PHOTO -> handleAdvanceToPhoto()
            ACTION_UPDATE_PHOTO_ITEMS -> handleUpdatePhotoItems(intent)
            ACTION_SKIP_PHOTO_TO_QUOTES -> handleSkipPhotoToQuotes(intent)
            ACTION_SNOOZE -> handleSnooze()
            ACTION_DISMISS_AFTER_CHALLENGE -> handleDismissAfterChallenge()
            ACTION_START_WAKEUP_CHECK -> handleStartWakeUpCheck(intent)
            ACTION_CONFIRM_WAKEUP_CHECK -> handleConfirmWakeUpCheck()
            ACTION_FORCE_STOP_DEV -> handleForceStopDev()
        }
        return START_STICKY
    }

    private fun handleStartRinging(intent: Intent?) {
        val snapshot = store.load()
        val requestedId = intent?.getStringExtra(EXTRA_ALARM_ID)
        val requestedInstance = intent?.getStringExtra(EXTRA_ALARM_INSTANCE_ID)
        val currentRt = snapshot.activeRuntime

        if (currentRt != null && currentRt.phase == AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM) {
            handleStartWakeUpCheck(
                Intent().apply {
                    putExtra(EXTRA_ALARM_ID, currentRt.alarmId)
                    putExtra(EXTRA_ALARM_LABEL, currentRt.alarmLabel)
                    putExtra(EXTRA_RESUME_EXISTING, true)
                }
            )
            return
        }

        val alarm = snapshot.alarms.firstOrNull { it.id == (requestedId ?: currentRt?.alarmId) }
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        val activeRt = if (currentRt != null && currentRt.isActive() &&
            (requestedId == null || currentRt.alarmId == requestedId)
        ) {
            val resumedPhase = when (currentRt.phase) {
                AlarmRuntimePhase.IN_CHALLENGE_SIMON,
                AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER,
                AlarmRuntimePhase.IN_CHALLENGE_PHOTO,
                AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK -> currentRt.phase
                else -> AlarmRuntimePhase.RINGING
            }
            currentRt.copy(
                phase = resumedPhase,
                bootCount = bootCount
            )
        } else if (alarm != null) {
            val trig = alarm.nextTriggerEpochMs ?: nowMs
            ActiveAlarmRuntime(
                alarmId = alarm.id,
                alarmInstanceId = requestedInstance ?: "${alarm.id}:$trig",
                alarmLabel = alarm.label,
                alarmType = alarm.type,
                scheduledTriggerEpochMs = trig,
                phase = AlarmRuntimePhase.RINGING,
                lastInteractionEpochMs = nowMs,
                lastInteractionElapsedMs = nowElapsed,
                challengeDeadlineEpochMs = nowMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                simonConfig = alarm.simonSaysConfig.validated(),
                resolvedPhotoItemKeys = AlarmScheduler.resolvePhotoItemsForAlarm(alarm),
                bootCount = bootCount
            )
        } else {
            stopSelfCleanly()
            return
        }

        store.mutate { cur -> cur.copy(activeRuntime = activeRt) }

        val notif = AlarmNotificationHelper.buildRingingNotification(
            context = this,
            alarmId = activeRt.alarmId,
            alarmInstanceId = activeRt.alarmInstanceId,
            alarmLabel = activeRt.alarmLabel,
            alarmType = activeRt.alarmType,
            sleepNote = activeRt.lastSleepCheckReason
        )
        ServiceCompat.startForeground(
            this,
            AlarmNotificationHelper.NOTIF_ID_RINGING,
            notif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )

        acquireRingingWakeLock()
        val profile = alarm?.audioProfile ?: AlarmAudioProfile()
        if (activeRt.isInChallenge()) {
            // Audio and vibration MUST remain completely stopped once challenge is in progress
            stopAlarmAudioAndVibrationOnly()
            if (activeRt.challengeDeadlineEpochMs > 0L) {
                inactivityTimer.restore(
                    deadlineEpochMs = activeRt.challengeDeadlineEpochMs,
                    deadlineElapsedMs = activeRt.challengeDeadlineElapsedMs,
                    bootCount = activeRt.bootCount,
                    lastInteractionEpochMs = activeRt.lastInteractionEpochMs,
                    lastInteractionElapsedMs = activeRt.lastInteractionElapsedMs
                )
            } else {
                inactivityTimer.reset(nowMs, nowElapsed, bootCount)
            }
        } else {
            startMainAlarmAudioAndEscalation(profile)
            inactivityTimer.reset(nowMs, nowElapsed, bootCount)
            WearCompanionClient.sendAlarmStartAsync(
                context = applicationContext,
                alarmInstanceId = activeRt.alarmInstanceId,
                alarmType = activeRt.alarmType,
                startedAtEpochMs = nowMs,
                label = activeRt.alarmLabel
            )
        }
        startWatchdogLoop()
        launchRingingActivity(activeRt.alarmId, activeRt.alarmInstanceId)
        notifyStateChanged()
    }

    private fun handleStartChallenge() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        inactivityTimer.reset(nowMs, nowElapsed, bootCount)
        val updated = store.mutate { cur ->
            val rt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = rt.copy(
                    phase = AlarmRuntimePhase.IN_CHALLENGE_SIMON,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount,
                    timedOutNotice = false
                )
            )
        }
        if (updated.activeRuntime != null) {
            // Completely stop alarm sound & vibration once the user accepts the challenge
            stopAlarmAudioAndVibrationOnly()
            WearCompanionClient.sendAlarmStopAsync(
                context = applicationContext,
                alarmInstanceId = updated.activeRuntime.alarmInstanceId
            )
            startWatchdogLoop()
            notifyStateChanged()
        }
    }

    private fun handleUserInteraction() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        val snap = store.load()
        val rt = snap.activeRuntime ?: return
        if (!rt.isInChallenge()) return

        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)
        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = curRt.copy(
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        notifyStateChanged()
    }

    private fun handleAdvanceToSoundOrder() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)
        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = curRt.copy(
                    phase = AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        // Set STREAM_ALARM to the minimum audible level (1 step above mute) so
        // 4-Sound Order cues start quietly instead of blasting at alarm volume.
        audioManager?.let { am ->
            runCatching {
                val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    am.getStreamMinVolume(AudioManager.STREAM_ALARM)
                } else {
                    0
                }
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val targetMinAudible = maxOf(1, minVol).coerceAtMost(maxVol.coerceAtLeast(1))
                am.setStreamVolume(AudioManager.STREAM_ALARM, targetMinAudible, 0)
            }
        }
        stopAlarmAudioAndVibrationOnly()
        notifyStateChanged()
    }

    private fun handleAdvanceToPhoto() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)
        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            val validPhotos = curRt.resolvedPhotoItemKeys
                .filter { it in PhotoChallengeCatalog.ALARM_POOL_KEYS }
                .distinct()
                .ifEmpty { PhotoChallengeCatalog.pickRandomAlarmItems(2) }
            cur.copy(
                activeRuntime = curRt.copy(
                    phase = AlarmRuntimePhase.IN_CHALLENGE_PHOTO,
                    resolvedPhotoItemKeys = validPhotos,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        stopAlarmAudioAndVibrationOnly()
        notifyStateChanged()
    }

    private fun handleUpdatePhotoItems(intent: Intent?) {
        val csv = intent?.getStringExtra(EXTRA_PHOTO_ITEMS_CSV).orEmpty()
        val parsed = csv.split(',')
            .map { it.trim().lowercase() }
            .filter { it in PhotoChallengeCatalog.ALARM_POOL_KEYS }
            .distinct()
        if (parsed.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)
        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)

        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = curRt.copy(
                    resolvedPhotoItemKeys = parsed,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        notifyStateChanged()
    }

    private fun handleSkipPhotoToQuotes(intent: Intent?) {
        val quoteCount = (intent?.getIntExtra(EXTRA_QUOTE_COUNT, 2) ?: 2).coerceIn(1, 2)
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)
        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = curRt.copy(
                    phase = AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK,
                    fallbackQuoteCount = quoteCount,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        if (isUserUnlocked()) {
            runCatching { GuardianRepository.getInstance(applicationContext).alarmPhotoVerifier.unload() }
        }
        stopAlarmAudioAndVibrationOnly()
        notifyStateChanged()
    }

    private fun handleSnooze() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)
        val snap = store.load()
        val rt = snap.activeRuntime ?: run {
            stopSelfCleanly()
            return
        }
        if (rt.snoozeUsed) {
            Log.w(TAG, "Rejected snooze request: single-use snooze already consumed for ${rt.alarmInstanceId}")
            return
        }

        val snoozeUntilEpochMs = nowMs + AlarmConstants.SNOOZE_DURATION_MS
        val snoozeUntilElapsedMs = nowElapsed + AlarmConstants.SNOOZE_DURATION_MS
        val snoozedRt = rt.copy(
            phase = AlarmRuntimePhase.SNOOZED,
            snoozeUsed = true,
            snoozeUntilEpochMs = snoozeUntilEpochMs,
            snoozeUntilElapsedMs = snoozeUntilElapsedMs,
            bootCount = bootCount
        )
        store.mutate { cur -> cur.copy(activeRuntime = snoozedRt) }
        if (isUserUnlocked()) {
            GuardianRepository.getInstance(applicationContext).alarmPhotoVerifier.unload()
        }
        mirrorIfUnlocked()

        stopAudioAndWakeLock()
        WearCompanionClient.sendAlarmSnoozeAsync(
            context = applicationContext,
            alarmInstanceId = snoozedRt.alarmInstanceId,
            snoozeUntilEpochMs = snoozeUntilEpochMs
        )
        AlarmNotificationHelper.cancelAlarmStatusNotifications(this)
        AlarmNotificationHelper.postSnoozedNotification(
            context = this,
            alarmLabel = snoozedRt.alarmLabel,
            snoozeUntilEpochMs = snoozeUntilEpochMs
        )
        AlarmScheduler.scheduleSnoozeWakeup(
            context = this,
            alarmId = snoozedRt.alarmId,
            scheduledTriggerEpochMs = snoozedRt.scheduledTriggerEpochMs,
            snoozeUntilEpochMs = snoozeUntilEpochMs
        )

        sendBroadcast(Intent(BROADCAST_ALARM_SNOOZED).setPackage(packageName))
        notifyStateChanged()
        stopSelfCleanly()
    }

    private fun handleDismissAfterChallenge() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        val snap = store.load()
        val rt = snap.activeRuntime
        val sourceAlarm = snap.alarms.firstOrNull { it.id == rt?.alarmId }
        val scheduleWakeUpCheck = sourceAlarm?.wakeUpCheckEnabled == true && rt?.isWakeUpCheckEscalation != true
        val pendingWakeUp = if (scheduleWakeUpCheck) {
            PendingWakeUpCheck(
                alarmId = rt!!.alarmId,
                alarmLabel = rt.alarmLabel,
                fireAtEpochMs = nowMs + AlarmConstants.WAKEUP_CHECK_DELAY_MS,
                fireAtElapsedMs = nowElapsed + AlarmConstants.WAKEUP_CHECK_DELAY_MS,
                bootCount = bootCount
            )
        } else {
            null
        }
        val blockedPackages = if (isUserUnlocked()) {
            GuardianRepository.getInstance(applicationContext).state.value.blockedPackages
        } else {
            emptyList()
        }

        val morningLock = MorningFocusLockManager.createActiveState(
            nowEpochMs = nowMs,
            nowElapsedMs = nowElapsed,
            bootCount = bootCount,
            alarmLabel = rt?.alarmLabel ?: "Guardian Alarm",
            permanentlyBlockedPackages = blockedPackages
        )

        store.mutate { cur ->
            val updatedAlarms = cur.alarms.map { alarm ->
                if (alarm.id == rt?.alarmId) {
                    if (alarm.repeatDays.isEmpty()) {
                        alarm.copy(
                            enabled = false,
                            nextTriggerEpochMs = null,
                            dismissedOccurrenceTriggerMs = rt.scheduledTriggerEpochMs,
                            updatedAtEpochMs = nowMs
                        )
                    } else {
                        val nextTrig = AlarmLockPolicy.computeNextTriggerEpochMs(
                            hour = alarm.hour,
                            minute = alarm.minute,
                            repeatDays = alarm.repeatDays,
                            nowEpochMs = nowMs
                        )
                        alarm.copy(
                            nextTriggerEpochMs = nextTrig,
                            dismissedOccurrenceTriggerMs = rt.scheduledTriggerEpochMs,
                            updatedAtEpochMs = nowMs
                        )
                    }
                } else {
                    alarm
                }
            }
            cur.copy(
                alarms = updatedAlarms,
                activeRuntime = null,
                morningFocusLock = morningLock,
                pendingWakeUpCheck = pendingWakeUp
                    ?: cur.pendingWakeUpCheck?.takeIf { rt?.isWakeUpCheckEscalation != true },
                debugFakeSleepCalls = 0
            )
        }

        stopAudioAndWakeLock()
        WearCompanionClient.sendAlarmStopAsync(
            context = applicationContext,
            alarmInstanceId = rt?.alarmInstanceId.orEmpty()
        )
        WearCompanionClient.sendSleepDisarmAsync(
            context = applicationContext,
            alarmInstanceId = rt?.alarmInstanceId.orEmpty()
        )
        AlarmNotificationHelper.cancelAlarmStatusNotifications(this)
        AlarmNotificationHelper.postMorningFocusNotification(this, morningLock.activeUntilEpochMs)
        AlarmScheduler.rescheduleAll(this, store, nowMs)
        AlarmScheduler.scheduleMorningLockExpiry(this, morningLock.activeUntilEpochMs)

        if (isUserUnlocked()) {
            val repo = GuardianRepository.getInstance(applicationContext)
            repo.alarmPhotoVerifier.unload()
            repo.refreshAlarmStateFromDisk()
            repo.syncDeviceOwnerEnforcementAsync()
        }

        sendBroadcast(Intent(BROADCAST_ALARM_DISMISSED).setPackage(packageName))
        notifyStateChanged()
        stopSelfCleanly()
    }

    private fun handleStartWakeUpCheck(intent: Intent?) {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)
        val snap = store.load()
        val existing = snap.activeRuntime
        val resumeExisting = intent?.getBooleanExtra(EXTRA_RESUME_EXISTING, false) == true &&
            existing?.phase == AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM

        val activeRt = if (resumeExisting) {
            existing!!.copy(bootCount = bootCount)
        } else {
            val alarmId = intent?.getStringExtra(EXTRA_ALARM_ID)
                ?: snap.pendingWakeUpCheck?.alarmId
                ?: "wakeup_check"
            val rawLabel = intent?.getStringExtra(EXTRA_ALARM_LABEL)
                ?: snap.pendingWakeUpCheck?.alarmLabel
                ?: "Guardian Alarm"
            val checkLabel = if (rawLabel.contains("Still-Awake", ignoreCase = true)) {
                rawLabel
            } else {
                "$rawLabel • Still-Awake Check"
            }
            ActiveAlarmRuntime(
                alarmId = alarmId,
                alarmInstanceId = "wakeup_check:$alarmId:$nowMs",
                alarmLabel = checkLabel,
                alarmType = AlarmType.DEFAULT,
                scheduledTriggerEpochMs = nowMs,
                phase = AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM,
                snoozeUsed = true,
                lastInteractionEpochMs = nowMs,
                lastInteractionElapsedMs = nowElapsed,
                challengeDeadlineEpochMs = nowMs + AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS,
                challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS,
                simonConfig = SimonSaysConfig.defaultFor(AlarmType.DEFAULT),
                resolvedPhotoItemKeys = PhotoChallengeCatalog.pickRandomAlarmItems(2),
                isWakeUpCheckEscalation = true,
                bootCount = bootCount
            )
        }

        store.mutate { cur ->
            cur.copy(
                activeRuntime = activeRt,
                pendingWakeUpCheck = null
            )
        }
        AlarmScheduler.rescheduleAll(this, store, nowMs)

        val notif = AlarmNotificationHelper.buildRingingNotification(
            context = this,
            alarmId = activeRt.alarmId,
            alarmInstanceId = activeRt.alarmInstanceId,
            alarmLabel = activeRt.alarmLabel,
            alarmType = activeRt.alarmType,
            isWakeUpCheck = true
        )
        ServiceCompat.startForeground(
            this,
            AlarmNotificationHelper.NOTIF_ID_RINGING,
            notif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )

        acquireRingingWakeLock()
        wakeUpCheckTimer.restore(
            deadlineEpochMs = activeRt.challengeDeadlineEpochMs,
            deadlineElapsedMs = activeRt.challengeDeadlineElapsedMs,
            bootCount = activeRt.bootCount,
            lastInteractionEpochMs = activeRt.lastInteractionEpochMs,
            lastInteractionElapsedMs = activeRt.lastInteractionElapsedMs
        )
        startWakeUpCheckAudioAndVibration()
        startWatchdogLoop()
        launchRingingActivity(activeRt.alarmId, activeRt.alarmInstanceId)
        mirrorIfUnlocked()
        notifyStateChanged()
    }

    private fun handleConfirmWakeUpCheck() {
        val nowMs = System.currentTimeMillis()
        store.mutate { cur ->
            cur.copy(activeRuntime = null, pendingWakeUpCheck = null)
        }
        stopAudioAndWakeLock()
        WearCompanionClient.sendAlarmStopAsync(applicationContext, "")
        WearCompanionClient.sendSleepDisarmAsync(applicationContext, "")
        AlarmNotificationHelper.cancelAlarmStatusNotifications(this)
        AlarmScheduler.rescheduleAll(this, store, nowMs)
        if (isUserUnlocked()) {
            val repo = GuardianRepository.getInstance(applicationContext)
            repo.refreshAlarmStateFromDisk()
        }
        sendBroadcast(Intent(BROADCAST_ALARM_DISMISSED).setPackage(packageName))
        notifyStateChanged()
        stopSelfCleanly()
    }

    private fun escalateWakeUpCheckToNormalAlarm(currentRt: ActiveAlarmRuntime) {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        stopAlarmAudioAndVibrationOnly()
        val escalated = currentRt.copy(
            alarmType = AlarmType.DEFAULT,
            phase = AlarmRuntimePhase.RINGING,
            snoozeUsed = true,
            isWakeUpCheckEscalation = true,
            lastInteractionEpochMs = nowMs,
            lastInteractionElapsedMs = nowElapsed,
            challengeDeadlineEpochMs = nowMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
            challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
            simonConfig = SimonSaysConfig.defaultFor(AlarmType.DEFAULT),
            resolvedPhotoItemKeys = PhotoChallengeCatalog.pickRandomAlarmItems(2),
            completedPhotoCount = 0,
            fallbackQuoteCount = 0,
            bootCount = bootCount,
            timedOutNotice = false,
            lastSleepCheckReason = "Missed 3-minute Still-Awake check — normal alarm activated"
        )
        store.mutate { cur -> cur.copy(activeRuntime = escalated) }
        inactivityTimer.reset(nowMs, nowElapsed, bootCount)
        startMainAlarmAudioAndEscalation(AlarmAudioProfile(escalateVolume = true, vibrate = true))
        WearCompanionClient.sendAlarmStartAsync(
            context = applicationContext,
            alarmInstanceId = escalated.alarmInstanceId,
            alarmType = escalated.alarmType,
            startedAtEpochMs = nowMs,
            label = escalated.alarmLabel
        )
        sendBroadcast(Intent(BROADCAST_CHALLENGE_TIMED_OUT).setPackage(packageName))
        notifyStateChanged()
        launchRingingActivity(escalated.alarmId, escalated.alarmInstanceId)
    }

    private fun handleForceStopDev() {
        if (!BuildConfig.DEBUG) return
        store.mutate { cur ->
            cur.copy(activeRuntime = null, pendingWakeUpCheck = null, debugFakeSleepCalls = 0)
        }
        stopAudioAndWakeLock()
        WearCompanionClient.sendAlarmStopAsync(applicationContext, "")
        WearCompanionClient.sendSleepDisarmAsync(applicationContext, "")
        AlarmNotificationHelper.cancelAlarmStatusNotifications(this)
        AlarmScheduler.rescheduleAll(this, store, System.currentTimeMillis())
        if (isUserUnlocked()) {
            val repo = GuardianRepository.getInstance(applicationContext)
            repo.alarmPhotoVerifier.unload()
            repo.refreshAlarmStateFromDisk()
        }
        sendBroadcast(Intent(BROADCAST_ALARM_DISMISSED).setPackage(packageName))
        notifyStateChanged()
        stopSelfCleanly()
    }

    private fun startWatchdogLoop() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                val snap = store.load()
                val rt = snap.activeRuntime
                if (rt == null || !rt.isRingingOrChallenged()) {
                    break
                }
                val nowMs = System.currentTimeMillis()
                val nowElapsed = SystemClock.elapsedRealtime()
                val bootCount = DirectBootAlarmStore.readBootCount(this@AlarmRingingService)

                if (rt.phase == AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM) {
                    if (wakeUpCheckTimer.isExpired(nowMs, nowElapsed, bootCount)) {
                        Log.w(TAG, "3-minute Still-Awake confirmation missed — activating normal alarm")
                        escalateWakeUpCheckToNormalAlarm(rt)
                    }
                } else if (rt.isInChallenge() && inactivityTimer.isExpired(nowMs, nowElapsed, bootCount)) {
                    Log.w(TAG, "2-minute challenge inactivity timeout reached — restarting alarm")
                    store.mutate { cur ->
                        val curRt = cur.activeRuntime ?: return@mutate cur
                        cur.copy(
                            activeRuntime = curRt.copy(
                                phase = AlarmRuntimePhase.RINGING,
                                completedPhotoCount = 0,
                                fallbackQuoteCount = 0,
                                timedOutNotice = true
                            )
                        )
                    }
                    val profile = snap.alarms.firstOrNull { it.id == rt.alarmId }?.audioProfile
                        ?: AlarmAudioProfile()
                    startMainAlarmAudioAndEscalation(profile)
                    WearCompanionClient.sendAlarmStartAsync(
                        context = applicationContext,
                        alarmInstanceId = rt.alarmInstanceId,
                        alarmType = rt.alarmType,
                        startedAtEpochMs = nowMs,
                        label = rt.alarmLabel
                    )
                    sendBroadcast(Intent(BROADCAST_CHALLENGE_TIMED_OUT).setPackage(packageName))
                    notifyStateChanged()
                    launchRingingActivity(rt.alarmId, rt.alarmInstanceId)
                }
            }
        }
    }

    private fun startMainAlarmAudioAndEscalation(profile: AlarmAudioProfile) {
        val am = audioManager
        if (am != null) {
            runCatching {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val curVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
                if (savedAlarmVolume == null) {
                    savedAlarmVolume = curVol
                }
                val startFloor = if (profile.escalateVolume) {
                    (maxVol / 4).coerceIn(1, maxVol)
                } else {
                    ((maxVol * profile.minAlarmVolumePercent) / 100).coerceIn(1, maxVol)
                }
                if (curVol < startFloor) {
                    am.setStreamVolume(AudioManager.STREAM_ALARM, startFloor, 0)
                }
            }
            requestAlarmAudioFocus(am)
        }

        stopAlarmAudioPlayersOnly()
        val uri = resolveAlarmUri(profile.ringtoneUri)
        val playerStarted = if (uri != null) {
            runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(applicationContext, uri)
                    isLooping = true
                    prepare()
                    setVolume(1.0f, 1.0f)
                    start()
                }
                mediaPlayer = mp
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (!playerStarted) {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_ALARM, 95)
                toneGenerator = tg
                serviceScope.launch {
                    while (isActive && toneGenerator === tg) {
                        tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 650)
                        delay(1_100L)
                    }
                }
            }
        }

        if (profile.escalateVolume) {
            startStreamVolumeEscalationJob()
        }
        if (profile.vibrate) {
            startVibration(gentle = false)
        }
    }

    private fun startWakeUpCheckAudioAndVibration() {
        val am = audioManager
        if (am != null) {
            runCatching {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val curVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
                if (savedAlarmVolume == null) {
                    savedAlarmVolume = curVol
                }
                val moderateTarget = (maxVol * AlarmConstants.WAKEUP_CHECK_MODERATE_VOLUME_RATIO)
                    .roundToInt()
                    .coerceIn(1, maxVol)
                am.setStreamVolume(AudioManager.STREAM_ALARM, moderateTarget, 0)
            }
            requestAlarmAudioFocus(am)
        }

        stopAlarmAudioAndVibrationOnly()
        // Play distinct gentle chime melody (clearly different song from main alarm) at moderate level
        wakeUpCheckSynth.startWakeUpCheckLoop(gain = 0.78f)
        startVibration(gentle = true)
    }

    private fun requestAlarmAudioFocus(am: AudioManager) {
        if (audioFocusRequest != null) return
        runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setOnAudioFocusChangeListener { }
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        }
    }

    private fun startStreamVolumeEscalationJob() {
        escalationJob?.cancel()
        escalationJob = serviceScope.launch {
            while (isActive) {
                delay(AlarmConstants.ALARM_VOLUME_ESCALATION_STEP_INTERVAL_MS)
                val rt = store.load().activeRuntime
                if (rt == null || rt.phase != AlarmRuntimePhase.RINGING) break
                val am = audioManager ?: break
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val curVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
                if (curVol < maxVol) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, curVol + 1, 0) }
                }
            }
        }
    }

    private fun stopAlarmAudioPlayersOnly() {
        wakeUpCheckSynth.stopWakeUpCheckLoop()
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        runCatching {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        }
        toneGenerator = null
    }

    private fun stopAlarmAudioAndVibrationOnly() {
        escalationJob?.cancel()
        escalationJob = null
        stopAlarmAudioPlayersOnly()
        stopVibration()
    }

    private fun startVibration(gentle: Boolean) {
        val v = vibrator ?: return
        runCatching {
            val pattern = if (gentle) {
                longArrayOf(0L, 350L, 1200L)
            } else {
                longArrayOf(0L, 650L, 450L)
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            v.vibrate(VibrationEffect.createWaveform(pattern, 0), attrs)
        }
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
    }

    private fun resolveAlarmUri(customUri: String?): Uri? {
        if (!customUri.isNullOrBlank()) {
            return runCatching { Uri.parse(customUri) }.getOrNull()
        }
        return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    }

    private fun acquireRingingWakeLock() {
        val existing = wakeLock
        if (existing != null && existing.isHeld) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AndroidGuardian:AlarmRinging")
        wl.setReferenceCounted(false)
        // Safety cap 30m in case of unexpected service lifecycle interruption; always released explicitly
        runCatching { wl.acquire(30L * 60_000L) }
        wakeLock = wl
    }

    private fun stopAudioAndWakeLock() {
        watchdogJob?.cancel()
        watchdogJob = null
        stopAlarmAudioAndVibrationOnly()
        savedAlarmVolume?.let { orig ->
            runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_ALARM, orig, 0) }
        }
        savedAlarmVolume = null
        audioFocusRequest?.let { req ->
            runCatching { audioManager?.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun stopSelfCleanly() {
        stopAudioAndWakeLock()
        runCatching { wakeUpCheckSynth.release() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun launchRingingActivity(alarmId: String, alarmInstanceId: String) {
        val uiIntent = Intent(this, AlarmRingingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
        }
        runCatching { startActivity(uiIntent) }
    }

    private fun isUserUnlocked(): Boolean {
        val um = getSystemService(Context.USER_SERVICE) as? UserManager
        return runCatching { um?.isUserUnlocked == true }.getOrDefault(false)
    }

    private fun mirrorIfUnlocked() {
        if (isUserUnlocked()) {
            GuardianRepository.getInstance(applicationContext).refreshAlarmStateFromDisk()
        }
    }

    private fun notifyStateChanged() {
        sendBroadcast(Intent(BROADCAST_ALARM_STATE_CHANGED).setPackage(packageName))
    }

    override fun onDestroy() {
        stopAudioAndWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlarmRingingService"

        const val ACTION_START_RINGING = "com.androidguardian.alarm.service.START_RINGING"
        const val ACTION_START_CHALLENGE = "com.androidguardian.alarm.service.START_CHALLENGE"
        const val ACTION_USER_INTERACTION = "com.androidguardian.alarm.service.USER_INTERACTION"
        const val ACTION_ADVANCE_TO_SOUND_ORDER = "com.androidguardian.alarm.service.ADVANCE_TO_SOUND_ORDER"
        const val ACTION_ADVANCE_TO_PHOTO = "com.androidguardian.alarm.service.ADVANCE_TO_PHOTO"
        const val ACTION_UPDATE_PHOTO_ITEMS = "com.androidguardian.alarm.service.UPDATE_PHOTO_ITEMS"
        const val ACTION_SKIP_PHOTO_TO_QUOTES = "com.androidguardian.alarm.service.SKIP_PHOTO_TO_QUOTES"
        const val ACTION_SNOOZE = "com.androidguardian.alarm.service.SNOOZE"
        const val ACTION_DISMISS_AFTER_CHALLENGE = "com.androidguardian.alarm.service.DISMISS_AFTER_CHALLENGE"
        const val ACTION_START_WAKEUP_CHECK = "com.androidguardian.alarm.service.START_WAKEUP_CHECK"
        const val ACTION_CONFIRM_WAKEUP_CHECK = "com.androidguardian.alarm.service.CONFIRM_WAKEUP_CHECK"
        const val ACTION_FORCE_STOP_DEV = "com.androidguardian.alarm.service.FORCE_STOP_DEV"

        const val BROADCAST_ALARM_STATE_CHANGED = "com.androidguardian.alarm.STATE_CHANGED"
        const val BROADCAST_ALARM_DISMISSED = "com.androidguardian.alarm.DISMISSED"
        const val BROADCAST_ALARM_SNOOZED = "com.androidguardian.alarm.SNOOZED"
        const val BROADCAST_CHALLENGE_TIMED_OUT = "com.androidguardian.alarm.CHALLENGE_TIMED_OUT"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_INSTANCE_ID = "extra_alarm_instance_id"
        const val EXTRA_ALARM_LABEL = "extra_alarm_label"
        const val EXTRA_RESUME_EXISTING = "extra_resume_existing"
        const val EXTRA_PHOTO_ITEMS_CSV = "extra_photo_items_csv"
        const val EXTRA_QUOTE_COUNT = "extra_quote_count"

        fun startRinging(context: Context, alarmId: String, alarmInstanceId: String) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_START_RINGING
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startWakeUpCheck(
            context: Context,
            alarmId: String,
            alarmLabel: String,
            resumeExisting: Boolean = false
        ) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_START_WAKEUP_CHECK
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_LABEL, alarmLabel)
                putExtra(EXTRA_RESUME_EXISTING, resumeExisting)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun updatePhotoItems(context: Context, items: List<String>) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_UPDATE_PHOTO_ITEMS
                putExtra(EXTRA_PHOTO_ITEMS_CSV, items.joinToString(","))
            }
            runCatching { context.startService(intent) }
        }

        fun skipPhotoToQuotes(context: Context, quoteCount: Int) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_SKIP_PHOTO_TO_QUOTES
                putExtra(EXTRA_QUOTE_COUNT, quoteCount.coerceIn(1, 2))
            }
            runCatching { context.startService(intent) }
        }

        fun sendCommand(context: Context, action: String) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                this.action = action
            }
            runCatching { context.startService(intent) }
        }
    }
}
