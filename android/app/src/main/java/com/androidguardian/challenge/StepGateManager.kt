package com.androidguardian.challenge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class StepGateState(
    val sensorPresent: Boolean = false,
    val permissionGranted: Boolean = false,
    val active: Boolean = false,
    val currentSteps: Int = 0,
    val targetSteps: Int = DEFAULT_TARGET_STEPS,
    val goalReached: Boolean = false,
    val fallbackAvailable: Boolean = false,
    val statusMessage: String = "Idle"
) {
    companion object {
        const val DEFAULT_TARGET_STEPS = 20
    }
}

/**
 * TYPE_STEP_COUNTER step-gate helper with graceful fallback when the sensor is absent,
 * permission is denied, or no sensor events arrive within 3 seconds (e.g. emulator).
 */
class StepGateManager(
    context: Context,
    private val targetSteps: Int = StepGateState.DEFAULT_TARGET_STEPS
) : SensorEventListener {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val stepSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    private val handler = Handler(Looper.getMainLooper())

    private var baselineSteps: Float? = null
    private var receivedAnyEvent = false

    private val _state = MutableStateFlow(
        StepGateState(
            sensorPresent = stepSensor != null,
            permissionGranted = hasActivityRecognitionPermission(),
            targetSteps = targetSteps,
            fallbackAvailable = stepSensor == null,
            statusMessage = if (stepSensor == null) {
                "No TYPE_STEP_COUNTER sensor detected — fallback available."
            } else {
                "Ready ($targetSteps steps)"
            }
        )
    )
    val state: StateFlow<StepGateState> = _state.asStateFlow()

    private val noEventTimeoutRunnable = Runnable {
        if (!receivedAnyEvent && _state.value.active) {
            _state.value = _state.value.copy(
                fallbackAvailable = true,
                statusMessage = "No step events received yet (emulator or stationary device) — quote fallback enabled."
            )
        }
    }

    fun hasActivityRecognitionPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start() {
        val granted = hasActivityRecognitionPermission()
        if (stepSensor == null) {
            _state.value = StepGateState(
                sensorPresent = false,
                permissionGranted = granted,
                active = false,
                targetSteps = targetSteps,
                fallbackAvailable = true,
                statusMessage = "Step counter unavailable on this device — proceed via quote challenge."
            )
            return
        }
        if (!granted) {
            _state.value = StepGateState(
                sensorPresent = true,
                permissionGranted = false,
                active = false,
                targetSteps = targetSteps,
                fallbackAvailable = true,
                statusMessage = "ACTIVITY_RECOGNITION permission not granted — fallback enabled."
            )
            return
        }

        baselineSteps = null
        receivedAnyEvent = false
        val registered = sensorManager?.registerListener(this, stepSensor, SensorManager.SENSOR_DELAY_UI) == true
        if (!registered) {
            _state.value = _state.value.copy(
                active = false,
                fallbackAvailable = true,
                statusMessage = "Could not register step sensor — fallback enabled."
            )
            return
        }

        _state.value = _state.value.copy(
            sensorPresent = true,
            permissionGranted = true,
            active = true,
            currentSteps = 0,
            goalReached = false,
            fallbackAvailable = false,
            statusMessage = "Walk $targetSteps steps to satisfy step-gate..."
        )
        handler.removeCallbacks(noEventTimeoutRunnable)
        handler.postDelayed(noEventTimeoutRunnable, NO_EVENT_TIMEOUT_MS)
    }

    fun stop() {
        handler.removeCallbacks(noEventTimeoutRunnable)
        sensorManager?.unregisterListener(this)
        _state.value = _state.value.copy(active = false)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_STEP_COUNTER) return
        val totalSinceBoot = event.values.firstOrNull() ?: return
        receivedAnyEvent = true
        handler.removeCallbacks(noEventTimeoutRunnable)

        val base = baselineSteps ?: totalSinceBoot.also { baselineSteps = it }
        val delta = (totalSinceBoot - base).toInt().coerceAtLeast(0)
        val reached = delta >= targetSteps
        _state.value = _state.value.copy(
            currentSteps = delta,
            goalReached = reached,
            fallbackAvailable = false,
            statusMessage = if (reached) "Step-gate complete ($delta / $targetSteps steps)!" else "Steps: $delta / $targetSteps"
        )
        if (reached) {
            stop()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val NO_EVENT_TIMEOUT_MS = 3_000L
    }
}
