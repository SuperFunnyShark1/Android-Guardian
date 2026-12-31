package com.androidguardian.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidguardian.wear.contract.WearAlarmType
import com.androidguardian.wear.contract.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service driving synchronized wrist vibration alarms on Galaxy Watch 7.
 *
 * - `DEFAULT`: gentle escalating vibration ramping up across ~45 seconds.
 * - `IMPORTANT` (Golden): strong high-contrast waveform immediately.
 * - Holds a scoped `PARTIAL_WAKE_LOCK` strictly while vibrating and always releases on
 *   `/stop`, `/snooze`, or safety auto-timeout (default 5 min) to prevent battery drain
 *   if Bluetooth disconnects.
 */
class WatchAlarmVibrationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var escalationJob: Job? = null
    private var timeoutJob: Job? = null
    private var activeInstanceId: String? = null

    override fun onCreate() {
        super.onCreate()
        WatchStateStore.init(applicationContext)
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                val instanceId = intent?.getStringExtra(EXTRA_INSTANCE_ID) ?: return START_NOT_STICKY
                val type = WearAlarmType.fromName(intent.getStringExtra(EXTRA_ALARM_TYPE))
                val label = intent.getStringExtra(EXTRA_ALARM_LABEL) ?: "Guardian Alarm"
                val maxDurationMs = intent.getLongExtra(
                    EXTRA_MAX_DURATION_MS,
                    WearProtocol.DEFAULT_WATCH_VIBRATION_MAX_DURATION_MS
                ).coerceIn(1_000L, 15L * 60_000L)
                startVibratingAlarm(instanceId, label, type, maxDurationMs)
            }
            ACTION_STOP -> {
                val targetId = intent?.getStringExtra(EXTRA_INSTANCE_ID).orEmpty()
                if (targetId.isBlank() || targetId == activeInstanceId) {
                    WatchStateStore.onAlarmStopped("Alarm stopped")
                    stopCleanly()
                }
            }
            ACTION_SNOOZE -> {
                val targetId = intent?.getStringExtra(EXTRA_INSTANCE_ID).orEmpty()
                val until = intent?.getLongExtra(EXTRA_SNOOZE_UNTIL_MS, 0L) ?: 0L
                if (targetId.isBlank() || targetId == activeInstanceId) {
                    WatchStateStore.onAlarmSnoozed(until)
                    stopCleanly()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startVibratingAlarm(
        instanceId: String,
        label: String,
        type: WearAlarmType,
        maxDurationMs: Long
    ) {
        activeInstanceId = instanceId
        WatchStateStore.onAlarmStarted(instanceId, label, type)

        val notif = buildNotification(label, type)
        ServiceCompat.startForeground(
            this,
            NOTIF_ID_ALARM,
            notif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )

        acquireScopedWakeLock(maxDurationMs + 5_000L)
        startVibrationPattern(type)

        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(maxDurationMs)
            WatchStateStore.onAlarmStopped("Watch alarm safety timeout")
            stopCleanly()
        }

        // Open minimal Watch alarm UI (Complete challenges on phone + optional Snooze 10m; NO Dismiss)
        val uiIntent = Intent(this, WatchMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        runCatching { startActivity(uiIntent) }
    }

    private fun startVibrationPattern(type: WearAlarmType) {
        escalationJob?.cancel()
        val v = vibrator ?: return

        if (type == WearAlarmType.IMPORTANT) {
            // Strong high-contrast pattern right away for Golden alarms
            vibrateWaveform(
                v = v,
                timings = longArrayOf(0L, 650L, 220L, 650L, 380L),
                amplitudes = intArrayOf(0, 255, 0, 255, 0)
            )
            return
        }

        // DEFAULT alarm: gentle escalating pulse ramping up over ~45s
        escalationJob = scope.launch {
            // Stage 1 (0–15s): gentle low-amplitude pulse
            vibrateWaveform(
                v = v,
                timings = longArrayOf(0L, 260L, 950L),
                amplitudes = intArrayOf(0, 95, 0)
            )
            delay(15_000L)
            if (!isActive) return@launch

            // Stage 2 (15–30s): medium pulse
            vibrateWaveform(
                v = v,
                timings = longArrayOf(0L, 420L, 620L),
                amplitudes = intArrayOf(0, 175, 0)
            )
            delay(15_000L)
            if (!isActive) return@launch

            // Stage 3 (30–45s): stronger double pulse
            vibrateWaveform(
                v = v,
                timings = longArrayOf(0L, 520L, 260L, 520L, 500L),
                amplitudes = intArrayOf(0, 225, 0, 225, 0)
            )
            delay(15_000L)
            if (!isActive) return@launch

            // Stage 4 (45s+): full strength repeating
            vibrateWaveform(
                v = v,
                timings = longArrayOf(0L, 650L, 300L),
                amplitudes = intArrayOf(0, 255, 0)
            )
        }
    }

    private fun vibrateWaveform(v: Vibrator, timings: LongArray, amplitudes: IntArray) {
        runCatching {
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, 0)
            } else {
                VibrationEffect.createWaveform(timings, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                v.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                v.vibrate(effect, attrs)
            }
        }
    }

    private fun acquireScopedWakeLock(timeoutMs: Long) {
        releaseWakeLock()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GuardianWatch:AlarmVibration")
        wl.setReferenceCounted(false)
        runCatching { wl.acquire(timeoutMs) }
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun stopCleanly() {
        escalationJob?.cancel()
        escalationJob = null
        timeoutJob?.cancel()
        timeoutJob = null
        activeInstanceId = null
        runCatching { vibrator?.cancel() }
        releaseWakeLock()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        escalationJob?.cancel()
        timeoutJob?.cancel()
        runCatching { vibrator?.cancel() }
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val ch = NotificationChannel(
            CHANNEL_ALARM,
            "Guardian Watch Alarm",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Synchronized wrist alarm vibration"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(label: String, type: WearAlarmType): Notification {
        val openIntent = Intent(this, WatchMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (type == WearAlarmType.IMPORTANT) {
            "Golden Alarm: $label"
        } else {
            "Alarm: $label"
        }
        return NotificationCompat.Builder(this, CHANNEL_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText("Complete challenges on phone")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ALARM = "guardian_watch_alarm"
        private const val NOTIF_ID_ALARM = 4101

        const val ACTION_START = "com.androidguardian.wear.ALARM_START"
        const val ACTION_STOP = "com.androidguardian.wear.ALARM_STOP"
        const val ACTION_SNOOZE = "com.androidguardian.wear.ALARM_SNOOZE"

        const val EXTRA_INSTANCE_ID = "extra_instance_id"
        const val EXTRA_ALARM_TYPE = "extra_alarm_type"
        const val EXTRA_ALARM_LABEL = "extra_alarm_label"
        const val EXTRA_MAX_DURATION_MS = "extra_max_duration_ms"
        const val EXTRA_SNOOZE_UNTIL_MS = "extra_snooze_until_ms"

        fun start(
            context: Context,
            instanceId: String,
            label: String,
            type: WearAlarmType,
            maxDurationMs: Long
        ) {
            val intent = Intent(context, WatchAlarmVibrationService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_INSTANCE_ID, instanceId)
                putExtra(EXTRA_ALARM_LABEL, label)
                putExtra(EXTRA_ALARM_TYPE, type.name)
                putExtra(EXTRA_MAX_DURATION_MS, maxDurationMs)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context, instanceId: String) {
            val intent = Intent(context, WatchAlarmVibrationService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_INSTANCE_ID, instanceId)
            }
            runCatching { context.startService(intent) }
        }

        fun snooze(context: Context, instanceId: String, snoozeUntilEpochMs: Long) {
            val intent = Intent(context, WatchAlarmVibrationService::class.java).apply {
                action = ACTION_SNOOZE
                putExtra(EXTRA_INSTANCE_ID, instanceId)
                putExtra(EXTRA_SNOOZE_UNTIL_MS, snoozeUntilEpochMs)
            }
            runCatching { context.startService(intent) }
        }
    }
}
