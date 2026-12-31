package com.androidguardian.alarm.sleep

import android.util.Log
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.wear.contract.WatchSnoozeRequestPayload
import com.androidguardian.wear.contract.WatchStatusPayload
import com.androidguardian.wear.contract.WearProtocol
import com.androidguardian.wear.contract.WearSleepSamplePayload
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Pure JVM-testable guard ensuring a Watch snooze request NEVER bypasses the
 * phone's single-use `snoozeUsed` limit or snoozes an unrelated / non-ringing alarm.
 */
object WatchSnoozeRequestValidator {
    fun shouldAcceptSnooze(
        activeRuntime: ActiveAlarmRuntime?,
        requestedAlarmInstanceId: String
    ): Boolean {
        val rt = activeRuntime ?: return false
        if (requestedAlarmInstanceId.isBlank()) return false
        if (rt.alarmInstanceId != requestedAlarmInstanceId) return false
        if (rt.snoozeUsed) return false
        return rt.phase == AlarmRuntimePhase.RINGING
    }
}

/**
 * Phone-side [WearableListenerService] receiving live sleep proxy samples, watch status,
 * and single-use snooze requests from the Galaxy Watch 7 companion (`:wear`).
 */
class PhoneWearListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val wearStore = WearCompanionStore(applicationContext)
        when (messageEvent.path) {
            WearProtocol.PATH_SLEEP_SAMPLE -> {
                val sample = WearSleepSamplePayload.fromBytes(messageEvent.data) ?: return
                Log.d(TAG, "Watch sleep sample: state=${sample.state} hr=${sample.hrBpm} base=${sample.hrBaselineBpm}")
                wearStore.recordSleepSample(sample)
            }
            WearProtocol.PATH_WATCH_STATUS -> {
                val status = WatchStatusPayload.fromBytes(messageEvent.data) ?: return
                Log.d(TAG, "Watch status: bat=${status.batteryPercent}% src=${status.sensorSource} ver=${status.companionVersion}")
                wearStore.recordWatchStatus(status, System.currentTimeMillis())
            }
            WearProtocol.PATH_WATCH_SNOOZE_REQUEST -> {
                val req = WatchSnoozeRequestPayload.fromBytes(messageEvent.data) ?: return
                val alarmStore = DirectBootAlarmStore(applicationContext)
                val activeRt = alarmStore.load().activeRuntime
                if (WatchSnoozeRequestValidator.shouldAcceptSnooze(activeRt, req.alarmInstanceId)) {
                    Log.i(TAG, "Accepted watch snooze request for ${req.alarmInstanceId}")
                    AlarmRingingService.sendCommand(applicationContext, AlarmRingingService.ACTION_SNOOZE)
                } else {
                    Log.w(
                        TAG,
                        "Rejected watch snooze request for ${req.alarmInstanceId} " +
                            "(active=${activeRt?.alarmInstanceId}, phase=${activeRt?.phase}, snoozeUsed=${activeRt?.snoozeUsed})"
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "PhoneWearListenerSvc"
    }
}
