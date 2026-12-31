package com.androidguardian.wear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidguardian.wear.contract.LiveSleepProxyEstimator
import com.androidguardian.wear.contract.SleepEpochInput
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
 * Health foreground service (`FOREGROUND_SERVICE_TYPE_HEALTH`) armed ~90 min before an
 * enabled alarm to stream live 1-minute deep-sleep proxy estimates to the paired phone.
 */
class WatchSleepMonitorService : Service(), WatchSensorListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dataLock = Any()

    private var sensorSource: WatchSensorSource? = null
    private var estimator: LiveSleepProxyEstimator? = null
    private var csvLogger: WatchSleepCsvLogger? = null
    private var epochJob: Job? = null
    private var armedInstanceId: String? = null
    private var armedTriggerEpochMs: Long = 0L

    private val accelMagnitudes = ArrayList<Double>(512)
    private val hrSamples = ArrayList<Double>(128)
    private val ibiSamples = ArrayList<Double>(128)
    private var offBodyDetected = false

    override fun onCreate() {
        super.onCreate()
        WatchStateStore.init(applicationContext)
        csvLogger = WatchSleepCsvLogger(applicationContext)
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_ARM) {
            ACTION_ARM -> {
                val instanceId = intent?.getStringExtra(EXTRA_ALARM_INSTANCE_ID) ?: return START_NOT_STICKY
                val triggerMs = intent.getLongExtra(
                    EXTRA_TRIGGER_EPOCH_MS,
                    System.currentTimeMillis() + WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES * 60_000L
                )
                armMonitoring(instanceId, triggerMs)
            }
            ACTION_DISARM -> {
                val targetId = intent?.getStringExtra(EXTRA_ALARM_INSTANCE_ID).orEmpty()
                if (targetId.isBlank() || targetId == armedInstanceId) {
                    WatchStateStore.onSleepDisarmed("Standby")
                    stopMonitoringCleanly()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun armMonitoring(instanceId: String, triggerEpochMs: Long) {
        if (!hasRequiredHealthPermission(applicationContext)) {
            Log.w(TAG, "Missing heart rate / body sensor permission; cannot start sleep proxy.")
            WatchStateStore.updateStatusDetail("Grant Heart Rate permission on watch")
            scope.launch { WatchMessageSender.sendWatchStatus(applicationContext) }
            stopSelf()
            return
        }

        val source = WatchSensorSourceFactory.createBestAvailable(applicationContext)
        val est = LiveSleepProxyEstimator(source = source.sourceKind)

        armedInstanceId = instanceId
        armedTriggerEpochMs = triggerEpochMs
        sensorSource?.stop()
        sensorSource = source
        estimator = est
        synchronized(dataLock) {
            accelMagnitudes.clear()
            hrSamples.clear()
            ibiSamples.clear()
            offBodyDetected = false
        }

        val notif = buildNotification()
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID_SLEEP,
                notif,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                } else {
                    0
                }
            )
        }.onFailure { err ->
            Log.w(TAG, "startForeground(HEALTH) failed: ${err.message}")
            WatchStateStore.updateStatusDetail("Health FGS denied: check permissions")
            stopSelf()
            return
        }

        val started = source.start(this)
        if (!started) {
            Log.w(TAG, "Watch sensor source failed to register listeners.")
            WatchStateStore.onSleepDisarmed("Sensors unavailable")
            stopMonitoringCleanly()
            return
        }

        WatchStateStore.onSleepArmed(instanceId, triggerEpochMs, source.sourceKind)
        scope.launch { WatchMessageSender.sendWatchStatus(applicationContext, source.sourceKind) }

        epochJob?.cancel()
        epochJob = scope.launch {
            // Auto-disarm 65 min past alarm trigger (beyond max 60m Golden safety cap) so a
            // disconnected phone can never leave the watch sensor service running indefinitely.
            val hardStopEpochMs = triggerEpochMs + 65L * 60_000L
            while (isActive) {
                delay(EPOCH_DURATION_MS)
                val nowMs = System.currentTimeMillis()
                val input = drainEpochInput(nowMs)
                val sample = est.processEpoch(input)
                WatchStateStore.onSleepSample(sample)
                if (WatchStateStore.state.value.csvLoggingEnabled) {
                    csvLogger?.appendSample(sample)
                }
                WatchMessageSender.sendSleepSample(applicationContext, sample)
                WatchMessageSender.sendWatchStatus(applicationContext, source.sourceKind)

                if (nowMs >= hardStopEpochMs) {
                    Log.i(TAG, "Sleep proxy hard stop reached; disarming.")
                    WatchStateStore.onSleepDisarmed("Auto-disarmed after alarm window")
                    stopMonitoringCleanly()
                    break
                }
            }
        }
    }

    private fun drainEpochInput(nowMs: Long): SleepEpochInput = synchronized(dataLock) {
        val motionVar = LiveSleepProxyEstimator.computeMotionVariance(accelMagnitudes)
        val hrs = hrSamples.toList()
        val ibis = ibiSamples.toList()
        val isOffBody = offBodyDetected
        accelMagnitudes.clear()
        hrSamples.clear()
        ibiSamples.clear()
        SleepEpochInput(
            epochEndEpochMs = nowMs,
            motionVar = motionVar,
            hrBpmSamples = hrs,
            ibiMsSamples = ibis,
            offBody = isOffBody
        )
    }

    override fun onAccelMagnitude(magnitudeMps2: Double) {
        synchronized(dataLock) {
            if (accelMagnitudes.size < 2_048) {
                accelMagnitudes.add(magnitudeMps2)
            }
        }
    }

    override fun onHeartRate(bpm: Double, ibiMsList: List<Double>) {
        synchronized(dataLock) {
            if (hrSamples.size < 256) {
                hrSamples.add(bpm)
            }
            if (ibiMsList.isNotEmpty() && ibiSamples.size < 256) {
                ibiSamples.addAll(ibiMsList)
            }
        }
    }

    override fun onOffBodyChanged(offBody: Boolean) {
        synchronized(dataLock) {
            offBodyDetected = offBody
        }
    }

    private fun stopMonitoringCleanly() {
        epochJob?.cancel()
        epochJob = null
        sensorSource?.stop()
        sensorSource = null
        estimator = null
        armedInstanceId = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        epochJob?.cancel()
        sensorSource?.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val ch = NotificationChannel(
            CHANNEL_SLEEP,
            "Guardian Sleep Proxy",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Pre-alarm live deep-sleep proxy monitoring"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_SLEEP)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Smart Wake Armed")
            .setContentText("Monitoring wrist HR & motion before alarm")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        private const val TAG = "WatchSleepMonitorSvc"
        private const val CHANNEL_SLEEP = "guardian_watch_sleep"
        private const val NOTIF_ID_SLEEP = 4102
        private const val EPOCH_DURATION_MS = 60_000L

        const val PERMISSION_READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
        const val PERMISSION_READ_HEALTH_BG = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

        const val ACTION_ARM = "com.androidguardian.wear.SLEEP_ARM"
        const val ACTION_DISARM = "com.androidguardian.wear.SLEEP_DISARM"
        const val EXTRA_ALARM_INSTANCE_ID = "extra_alarm_instance_id"
        const val EXTRA_TRIGGER_EPOCH_MS = "extra_trigger_epoch_ms"

        fun requiredHealthPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 36) {
                arrayOf(PERMISSION_READ_HEART_RATE, PERMISSION_READ_HEALTH_BG)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.BODY_SENSORS, Manifest.permission.BODY_SENSORS_BACKGROUND)
            } else {
                arrayOf(Manifest.permission.BODY_SENSORS)
            }

        fun hasRequiredHealthPermission(context: Context): Boolean {
            val primary = if (Build.VERSION.SDK_INT >= 36) {
                PERMISSION_READ_HEART_RATE
            } else {
                Manifest.permission.BODY_SENSORS
            }
            return ContextCompat.checkSelfPermission(context, primary) == PackageManager.PERMISSION_GRANTED
        }

        fun arm(context: Context, alarmInstanceId: String, triggerEpochMs: Long) {
            val intent = Intent(context, WatchSleepMonitorService::class.java).apply {
                action = ACTION_ARM
                putExtra(EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
                putExtra(EXTRA_TRIGGER_EPOCH_MS, triggerEpochMs)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun disarm(context: Context, alarmInstanceId: String) {
            val intent = Intent(context, WatchSleepMonitorService::class.java).apply {
                action = ACTION_DISARM
                putExtra(EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
            }
            runCatching { context.startService(intent) }
        }
    }
}
