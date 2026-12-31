package com.androidguardian.wear

import android.content.Context
import com.androidguardian.wear.contract.WearAlarmType
import com.androidguardian.wear.contract.WearSensorSourceKind
import com.androidguardian.wear.contract.WearSleepSamplePayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WatchUiState(
    val activeAlarmInstanceId: String? = null,
    val activeAlarmLabel: String = "Guardian Alarm",
    val activeAlarmType: WearAlarmType = WearAlarmType.DEFAULT,
    val snoozeRequested: Boolean = false,
    val snoozedUntilEpochMs: Long? = null,
    val armedAlarmInstanceId: String? = null,
    val armedTriggerEpochMs: Long? = null,
    val activeSensorSource: WearSensorSourceKind = WearSensorSourceKind.STANDARD_SENSORS,
    val lastSample: WearSleepSamplePayload? = null,
    val csvLoggingEnabled: Boolean = false,
    val lastStatusDetail: String = "Ready"
) {
    val isAlarmVibrating: Boolean get() = !activeAlarmInstanceId.isNullOrBlank()
    val isSleepArmed: Boolean get() = !armedAlarmInstanceId.isNullOrBlank()
}

object WatchStateStore {
    private const val PREFS_NAME = "guardian_watch_prefs"
    private const val KEY_CSV_LOGGING = "csv_logging_enabled"

    private val _state = MutableStateFlow(WatchUiState())
    val state: StateFlow<WatchUiState> = _state.asStateFlow()

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val csv = prefs.getBoolean(KEY_CSV_LOGGING, false)
        _state.value = _state.value.copy(csvLoggingEnabled = csv)
    }

    fun setCsvLoggingEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CSV_LOGGING, enabled)
            .apply()
        _state.value = _state.value.copy(csvLoggingEnabled = enabled)
    }

    fun onAlarmStarted(instanceId: String, label: String, type: WearAlarmType) {
        _state.value = _state.value.copy(
            activeAlarmInstanceId = instanceId,
            activeAlarmLabel = label.ifBlank { "Guardian Alarm" },
            activeAlarmType = type,
            snoozeRequested = false,
            snoozedUntilEpochMs = null,
            lastStatusDetail = "Alarm active on watch"
        )
    }

    fun onAlarmSnoozed(snoozeUntilEpochMs: Long) {
        _state.value = _state.value.copy(
            activeAlarmInstanceId = null,
            snoozeRequested = true,
            snoozedUntilEpochMs = snoozeUntilEpochMs,
            lastStatusDetail = "Snoozed on phone"
        )
    }

    fun onAlarmStopped(detail: String = "Ready") {
        _state.value = _state.value.copy(
            activeAlarmInstanceId = null,
            snoozeRequested = false,
            snoozedUntilEpochMs = null,
            lastStatusDetail = detail
        )
    }

    fun markSnoozeRequested() {
        _state.value = _state.value.copy(
            snoozeRequested = true,
            lastStatusDetail = "Snooze requested..."
        )
    }

    fun onSleepArmed(alarmInstanceId: String, triggerEpochMs: Long, source: WearSensorSourceKind) {
        _state.value = _state.value.copy(
            armedAlarmInstanceId = alarmInstanceId,
            armedTriggerEpochMs = triggerEpochMs,
            activeSensorSource = source,
            lastStatusDetail = "Pre-alarm sleep proxy armed"
        )
    }

    fun onSleepSample(sample: WearSleepSamplePayload) {
        _state.value = _state.value.copy(
            lastSample = sample,
            activeSensorSource = sample.source,
            lastStatusDetail = "${sample.state.name} (HR ${sample.hrBpm.toInt()} bpm)"
        )
    }

    fun onSleepDisarmed(detail: String = "Standby") {
        _state.value = _state.value.copy(
            armedAlarmInstanceId = null,
            armedTriggerEpochMs = null,
            lastStatusDetail = detail
        )
    }

    fun updateStatusDetail(detail: String) {
        _state.value = _state.value.copy(lastStatusDetail = detail)
    }
}
