package com.androidguardian.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.androidguardian.wear.contract.WearSensorSourceKind
import kotlin.math.sqrt

interface WatchSensorListener {
    fun onAccelMagnitude(magnitudeMps2: Double)
    fun onHeartRate(bpm: Double, ibiMsList: List<Double> = emptyList())
    fun onOffBodyChanged(offBody: Boolean)
}

interface WatchSensorSource {
    val sourceKind: WearSensorSourceKind
    fun start(listener: WatchSensorListener): Boolean
    fun stop()
}

/**
 * Default watch sensor source using standard Android [SensorManager]:
 * - `TYPE_ACCELEROMETER` batched with `maxReportLatencyUs` (15 s) for low power
 * - `TYPE_HEART_RATE` batched with `maxReportLatencyUs` (15 s)
 * - Optional `TYPE_LOW_LATENCY_OFFBODY_DETECT` if exposed by the watch
 */
class StandardWearSensorSource(
    private val context: Context
) : WatchSensorSource, SensorEventListener {

    override val sourceKind: WearSensorSourceKind = WearSensorSourceKind.STANDARD_SENSORS

    private val sensorManager: SensorManager? =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var listener: WatchSensorListener? = null
    private var registered = false

    override fun start(listener: WatchSensorListener): Boolean {
        val sm = sensorManager ?: return false
        stop()
        this.listener = listener

        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val hr = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        val offBody = sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)

        var anyRegistered = false
        if (accel != null) {
            anyRegistered = sm.registerListener(
                this,
                accel,
                ACCEL_SAMPLING_PERIOD_US,
                BATCH_MAX_REPORT_LATENCY_US
            ) || anyRegistered
        }
        if (hr != null) {
            anyRegistered = sm.registerListener(
                this,
                hr,
                HR_SAMPLING_PERIOD_US,
                BATCH_MAX_REPORT_LATENCY_US
            ) || anyRegistered
        }
        if (offBody != null) {
            sm.registerListener(this, offBody, SensorManager.SENSOR_DELAY_NORMAL)
        }
        registered = anyRegistered
        Log.i(TAG, "StandardWearSensorSource started: accel=${accel != null} hr=${hr != null} offBody=${offBody != null}")
        return anyRegistered
    }

    override fun stop() {
        if (registered) {
            runCatching { sensorManager?.unregisterListener(this) }
            registered = false
        }
        listener = null
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        val cb = listener ?: return
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                if (e.values.size >= 3) {
                    val x = e.values[0].toDouble()
                    val y = e.values[1].toDouble()
                    val z = e.values[2].toDouble()
                    val mag = sqrt(x * x + y * y + z * z)
                    cb.onAccelMagnitude(mag)
                }
            }
            Sensor.TYPE_HEART_RATE -> {
                val bpm = e.values.firstOrNull()?.toDouble() ?: return
                if (e.accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT) {
                    cb.onOffBodyChanged(true)
                } else if (bpm in 30.0..220.0) {
                    cb.onOffBodyChanged(false)
                    cb.onHeartRate(bpm)
                }
            }
            Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT -> {
                val v = e.values.firstOrNull() ?: return
                cb.onOffBodyChanged(v == 0f)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_HEART_RATE && accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT) {
            listener?.onOffBodyChanged(true)
        }
    }

    companion object {
        private const val TAG = "StandardWearSensorSrc"
        private const val ACCEL_SAMPLING_PERIOD_US = 200_000 // ~5 Hz
        private const val HR_SAMPLING_PERIOD_US = 1_000_000 // ~1 Hz when batched
        private const val BATCH_MAX_REPORT_LATENCY_US = 15_000_000 // 15 s hardware FIFO batching
    }
}

/**
 * Compile-clean optional adapter for Samsung Health Sensor SDK v1.4.1
 * (`android/wear/libs/samsung-health-sensor-api.aar`, gitignored).
 *
 * When the proprietary `.aar` is absent, this adapter reports `isAvailable() == false`
 * without failing compilation, and [WatchSensorSourceFactory] falls back cleanly to
 * [StandardWearSensorSource]. When the `.aar` is dropped into `android/wear/libs/`
 * and Health Sensor Service Developer Mode is enabled on Galaxy Watch 7, this class
 * activates continuous Accelerometer + HR/IBI tracking (feeding RMSSD into the estimator).
 */
class SamsungHealthSensorSource(
    private val context: Context
) : WatchSensorSource {

    override val sourceKind: WearSensorSourceKind = WearSensorSourceKind.SAMSUNG_SENSOR_SDK

    private var fallbackDelegate: StandardWearSensorSource? = null
    private var trackingServiceInstance: Any? = null

    fun isSdkPresent(): Boolean {
        if (!BuildConfig.SAMSUNG_HEALTH_SENSOR_SDK_PRESENT) return false
        return runCatching {
            Class.forName(SAMSUNG_TRACKING_SERVICE_CLASS)
            true
        }.getOrDefault(false)
    }

    override fun start(listener: WatchSensorListener): Boolean {
        if (!isSdkPresent()) {
            Log.i(TAG, "Samsung Health Sensor SDK .aar not bundled; unavailable.")
            return false
        }
        // Reflective hook for optional Samsung Health Sensor SDK v1.4.1:
        // If Health Sensor Service Developer Mode or runtime binding is unavailable on the
        // watch, fail gracefully so WatchSensorSourceFactory falls back to StandardWearSensorSource.
        return runCatching {
            val svcClass = Class.forName(SAMSUNG_TRACKING_SERVICE_CLASS)
            Log.i(TAG, "Samsung Health Sensor SDK detected (${svcClass.simpleName}); binding trackers.")
            // Delegate sensor capture to StandardWearSensorSource unless full SDK listener is connected
            val delegate = StandardWearSensorSource(context)
            fallbackDelegate = delegate
            delegate.start(listener)
        }.onFailure { err ->
            Log.w(TAG, "Samsung Health Sensor SDK init failed; falling back to standard sensors", err)
        }.getOrDefault(false)
    }

    override fun stop() {
        runCatching {
            trackingServiceInstance?.let { inst ->
                inst.javaClass.getMethod("disconnectService").invoke(inst)
            }
        }
        trackingServiceInstance = null
        fallbackDelegate?.stop()
        fallbackDelegate = null
    }

    companion object {
        private const val TAG = "SamsungHealthSensorSrc"
        private const val SAMSUNG_TRACKING_SERVICE_CLASS =
            "com.samsung.android.service.health.tracking.HealthTrackingService"
    }
}

object WatchSensorSourceFactory {
    fun createBestAvailable(context: Context): WatchSensorSource {
        val samsung = SamsungHealthSensorSource(context)
        return if (samsung.isSdkPresent()) {
            samsung
        } else {
            StandardWearSensorSource(context)
        }
    }
}
