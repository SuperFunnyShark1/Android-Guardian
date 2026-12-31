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
import com.androidguardian.alarm.challenge.InactivityTimerController
import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.AlarmAudioProfile
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.scheduler.AlarmNotificationHelper
import com.androidguardian.alarm.scheduler.AlarmScheduler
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

/**
 * Foreground service driving alarm audio (`USAGE_ALARM`), vibration, a strictly scoped
 * WakeLock (held ONLY while ringing/challenged, never idle), and the 5-minute challenge
 * inactivity watchdog.
 */
class AlarmRingingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: DirectBootAlarmStore
    private val inactivityTimer = InactivityTimerController()

    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var vibrator: Vibrator? = null
    private var escalationJob: Job? = null
    private var watchdogJob: Job? = null
    private var savedAlarmVolume: Int? = null
    private var audioDucked: Boolean = false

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
            ACTION_ADVANCE_TO_PHOTO -> handleAdvanceToPhoto()
            ACTION_SNOOZE -> handleSnooze()
            ACTION_DISMISS_AFTER_CHALLENGE -> handleDismissAfterChallenge()
            ACTION_FORCE_STOP_DEV -> handleForceStopDev()
        }
        return START_STICKY
    }

    private fun handleStartRinging(intent: Intent?) {
        val snapshot = store.load()
        val requestedId = intent?.getStringExtra(EXTRA_ALARM_ID)
        val requestedInstance = intent?.getStringExtra(EXTRA_ALARM_INSTANCE_ID)
        val alarm = snapshot.alarms.firstOrNull { it.id == (requestedId ?: snapshot.activeRuntime?.alarmId) }

        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        val currentRt = snapshot.activeRuntime
        val activeRt = if (currentRt != null && currentRt.isActive() &&
            (requestedId == null || currentRt.alarmId == requestedId)
        ) {
            val resumedPhase = when (currentRt.phase) {
                AlarmRuntimePhase.IN_CHALLENGE_SIMON,
                AlarmRuntimePhase.IN_CHALLENGE_PHOTO -> currentRt.phase
                else -> AlarmRuntimePhase.RINGING
            }
            currentRt.copy(
                phase = resumedPhase,
                bootCount = bootCount
            )
        } else if (alarm != null) {
            val trig = alarm.nextTriggerEpochMs ?: nowMs
            com.androidguardian.alarm.model.ActiveAlarmRuntime(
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
        audioDucked = activeRt.isInChallenge()
        startAlarmAudioAndVibration(profile, ducked = audioDucked)

        if (activeRt.isInChallenge()) {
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
            inactivityTimer.reset(nowMs, nowElapsed, bootCount)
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
            setAudioDucked(true)
            stopVibration()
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
        setAudioDucked(true)
        notifyStateChanged()
    }

    private fun handleAdvanceToPhoto() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(this)

        inactivityTimer.onUserInteraction(nowMs, nowElapsed, bootCount)
        store.mutate { cur ->
            val curRt = cur.activeRuntime ?: return@mutate cur
            cur.copy(
                activeRuntime = curRt.copy(
                    phase = AlarmRuntimePhase.IN_CHALLENGE_PHOTO,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = inactivityTimer.deadlineEpochMs,
                    challengeDeadlineElapsedMs = inactivityTimer.deadlineElapsedMs,
                    bootCount = bootCount
                )
            )
        }
        setAudioDucked(true)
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
                debugFakeSleepCalls = 0
            )
        }

        stopAudioAndWakeLock()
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

    private fun handleForceStopDev() {
        if (!BuildConfig.DEBUG) return
        store.mutate { cur -> cur.copy(activeRuntime = null, debugFakeSleepCalls = 0) }
        stopAudioAndWakeLock()
        AlarmNotificationHelper.cancelAlarmStatusNotifications(this)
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
                if (rt.isInChallenge()) {
                    val nowMs = System.currentTimeMillis()
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val bootCount = DirectBootAlarmStore.readBootCount(this@AlarmRingingService)
                    if (inactivityTimer.isExpired(nowMs, nowElapsed, bootCount)) {
                        Log.w(TAG, "5-minute challenge inactivity timeout reached — blasting full alarm again")
                        store.mutate { cur ->
                            val curRt = cur.activeRuntime ?: return@mutate cur
                            cur.copy(
                                activeRuntime = curRt.copy(
                                    phase = AlarmRuntimePhase.RINGING,
                                    completedPhotoCount = 0,
                                    timedOutNotice = true
                                )
                            )
                        }
                        setAudioDucked(false)
                        startVibration()
                        sendBroadcast(Intent(BROADCAST_CHALLENGE_TIMED_OUT).setPackage(packageName))
                        notifyStateChanged()
                        launchRingingActivity(rt.alarmId, rt.alarmInstanceId)
                    }
                }
            }
        }
    }

    private fun startAlarmAudioAndVibration(profile: AlarmAudioProfile, ducked: Boolean) {
        val am = audioManager
        if (am != null) {
            runCatching {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val curVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
                if (savedAlarmVolume == null) {
                    savedAlarmVolume = curVol
                }
                val minTarget = ((maxVol * profile.minAlarmVolumePercent) / 100).coerceIn(1, maxVol)
                if (curVol < minTarget) {
                    am.setStreamVolume(AudioManager.STREAM_ALARM, minTarget, 0)
                }
            }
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

        if (mediaPlayer == null && toneGenerator == null) {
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
                        val initialGain = when {
                            ducked -> DUCKED_GAIN
                            profile.escalateVolume -> 0.25f
                            else -> 1.0f
                        }
                        setVolume(initialGain, initialGain)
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
                    val tg = ToneGenerator(AudioManager.STREAM_ALARM, if (ducked) 35 else 95)
                    toneGenerator = tg
                    escalationJob?.cancel()
                    escalationJob = serviceScope.launch {
                        while (isActive) {
                            if (!audioDucked) {
                                tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 650)
                            }
                            delay(1_100L)
                        }
                    }
                }
            } else if (profile.escalateVolume && !ducked) {
                startEscalationJob()
            }
        } else {
            setAudioDucked(ducked)
        }

        if (profile.vibrate && !ducked) {
            startVibration()
        }
    }

    private fun startEscalationJob() {
        escalationJob?.cancel()
        escalationJob = serviceScope.launch {
            val steps = 15
            for (i in 1..steps) {
                delay(1_300L)
                if (audioDucked) return@launch
                val gain = (0.25f + (0.75f * i / steps.toFloat())).coerceIn(0.25f, 1.0f)
                runCatching { mediaPlayer?.setVolume(gain, gain) }
            }
        }
    }

    private fun setAudioDucked(ducked: Boolean) {
        audioDucked = ducked
        escalationJob?.cancel()
        val gain = if (ducked) DUCKED_GAIN else 1.0f
        runCatching { mediaPlayer?.setVolume(gain, gain) }
    }

    private fun startVibration() {
        val v = vibrator ?: return
        runCatching {
            val pattern = longArrayOf(0L, 650L, 450L)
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
        escalationJob?.cancel()
        escalationJob = null
        stopVibration()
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
        private const val DUCKED_GAIN = 0.16f

        const val ACTION_START_RINGING = "com.androidguardian.alarm.service.START_RINGING"
        const val ACTION_START_CHALLENGE = "com.androidguardian.alarm.service.START_CHALLENGE"
        const val ACTION_USER_INTERACTION = "com.androidguardian.alarm.service.USER_INTERACTION"
        const val ACTION_ADVANCE_TO_PHOTO = "com.androidguardian.alarm.service.ADVANCE_TO_PHOTO"
        const val ACTION_SNOOZE = "com.androidguardian.alarm.service.SNOOZE"
        const val ACTION_DISMISS_AFTER_CHALLENGE = "com.androidguardian.alarm.service.DISMISS_AFTER_CHALLENGE"
        const val ACTION_FORCE_STOP_DEV = "com.androidguardian.alarm.service.FORCE_STOP_DEV"

        const val BROADCAST_ALARM_STATE_CHANGED = "com.androidguardian.alarm.STATE_CHANGED"
        const val BROADCAST_ALARM_DISMISSED = "com.androidguardian.alarm.DISMISSED"
        const val BROADCAST_ALARM_SNOOZED = "com.androidguardian.alarm.SNOOZED"
        const val BROADCAST_CHALLENGE_TIMED_OUT = "com.androidguardian.alarm.CHALLENGE_TIMED_OUT"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_INSTANCE_ID = "extra_alarm_instance_id"

        fun startRinging(context: Context, alarmId: String, alarmInstanceId: String) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_START_RINGING
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendCommand(context: Context, action: String) {
            val intent = Intent(context, AlarmRingingService::class.java).apply {
                this.action = action
            }
            runCatching { context.startService(intent) }
        }
    }
}
