package com.androidguardian.wear

import android.util.Log
import com.androidguardian.wear.contract.AlarmSnoozePayload
import com.androidguardian.wear.contract.AlarmStartPayload
import com.androidguardian.wear.contract.AlarmStopPayload
import com.androidguardian.wear.contract.SleepArmPayload
import com.androidguardian.wear.contract.SleepDisarmPayload
import com.androidguardian.wear.contract.WearProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives Data Layer commands from Android Guardian phone (`:app`) and routes them
 * to [WatchAlarmVibrationService] and [WatchSleepMonitorService].
 */
class GuardianWearListenerService : WearableListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        WatchStateStore.init(applicationContext)
        when (messageEvent.path) {
            WearProtocol.PATH_ALARM_START -> {
                val payload = AlarmStartPayload.fromBytes(messageEvent.data) ?: return
                Log.i(TAG, "Received alarm/start id=${payload.alarmInstanceId} type=${payload.type}")
                WatchAlarmVibrationService.start(
                    context = applicationContext,
                    instanceId = payload.alarmInstanceId,
                    label = payload.label,
                    type = payload.type,
                    maxDurationMs = payload.maxDurationMs
                )
            }
            WearProtocol.PATH_ALARM_STOP -> {
                val payload = AlarmStopPayload.fromBytes(messageEvent.data) ?: return
                Log.i(TAG, "Received alarm/stop id=${payload.alarmInstanceId}")
                WatchAlarmVibrationService.stop(applicationContext, payload.alarmInstanceId)
            }
            WearProtocol.PATH_ALARM_SNOOZE -> {
                val payload = AlarmSnoozePayload.fromBytes(messageEvent.data) ?: return
                Log.i(TAG, "Received alarm/snooze id=${payload.alarmInstanceId}")
                WatchAlarmVibrationService.snooze(
                    applicationContext,
                    payload.alarmInstanceId,
                    payload.snoozeUntilEpochMs
                )
            }
            WearProtocol.PATH_SLEEP_ARM -> {
                val payload = SleepArmPayload.fromBytes(messageEvent.data) ?: return
                Log.i(TAG, "Received sleep/arm id=${payload.alarmInstanceId} trig=${payload.alarmTriggerEpochMs}")
                WatchSleepMonitorService.arm(
                    context = applicationContext,
                    alarmInstanceId = payload.alarmInstanceId,
                    triggerEpochMs = payload.alarmTriggerEpochMs
                )
            }
            WearProtocol.PATH_SLEEP_DISARM -> {
                val payload = SleepDisarmPayload.fromBytes(messageEvent.data) ?: return
                Log.i(TAG, "Received sleep/disarm id=${payload.alarmInstanceId}")
                WatchSleepMonitorService.disarm(applicationContext, payload.alarmInstanceId)
                serviceScope.launch { WatchMessageSender.sendWatchStatus(applicationContext) }
            }
        }
    }

    companion object {
        private const val TAG = "GuardianWearListener"
    }
}
