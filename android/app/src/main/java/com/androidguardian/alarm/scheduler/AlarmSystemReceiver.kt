package com.androidguardian.alarm.scheduler

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.service.AlarmRingingService

/**
 * Reschedules alarms and reminders on TIME_SET / TIMEZONE_CHANGED / exact-alarm permission grant,
 * and recovers active or missed alarms after power-off/reboot.
 */
class AlarmSystemReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in HANDLED_ACTIONS) return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        Thread {
            try {
                recoverAndReschedule(appCtx, action)
            } catch (t: Throwable) {
                Log.w(TAG, "Error in AlarmSystemReceiver for $action", t)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }

    companion object {
        private const val TAG = "AlarmSystemReceiver"
        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )

        fun recoverAndReschedule(context: Context, sourceAction: String) {
            val store = DirectBootAlarmStore(context)
            val nowMs = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val bootCount = DirectBootAlarmStore.readBootCount(context)

            val snap = store.load()
            val rt = snap.activeRuntime
            if (rt != null && rt.isActive()) {
                when (rt.phase) {
                    AlarmRuntimePhase.RINGING,
                    AlarmRuntimePhase.IN_CHALLENGE_SIMON,
                    AlarmRuntimePhase.IN_CHALLENGE_PHOTO -> {
                        Log.w(TAG, "Recovering active alarm ${rt.alarmId} (${rt.phase}) via $sourceAction")
                        AlarmRingingService.startRinging(context, rt.alarmId, rt.alarmInstanceId)
                    }
                    AlarmRuntimePhase.SNOOZED -> {
                        val snoozeUntil = rt.snoozeUntilEpochMs ?: 0L
                        val snoozeRemaining = if (rt.snoozeUntilElapsedMs != null && rt.bootCount == bootCount) {
                            rt.snoozeUntilElapsedMs - nowElapsed
                        } else {
                            snoozeUntil - nowMs
                        }
                        if (snoozeRemaining <= 0L) {
                            AlarmRingingService.startRinging(context, rt.alarmId, rt.alarmInstanceId)
                        } else {
                            AlarmScheduler.scheduleSnoozeWakeup(
                                context = context,
                                alarmId = rt.alarmId,
                                scheduledTriggerEpochMs = rt.scheduledTriggerEpochMs,
                                snoozeUntilEpochMs = nowMs + snoozeRemaining
                            )
                        }
                    }
                    AlarmRuntimePhase.DEEP_SLEEP_DEFERRED -> {
                        val triggerIntent = Intent(context, AlarmTriggerReceiver::class.java).apply {
                            action = AlarmTriggerReceiver.ACTION_DEEP_SLEEP_RECHECK
                            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, rt.alarmId)
                            putExtra(AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, rt.scheduledTriggerEpochMs)
                        }
                        context.sendBroadcast(triggerIntent)
                    }
                    AlarmRuntimePhase.IDLE -> Unit
                }
            } else {
                // Check for missed-while-powered-off alarm within recovery window (6 hours)
                val missed = snap.alarms.firstOrNull { alarm ->
                    val trig = alarm.nextTriggerEpochMs
                    alarm.enabled &&
                        trig != null &&
                        trig != alarm.dismissedOccurrenceTriggerMs &&
                        nowMs >= trig &&
                        (nowMs - trig) <= AlarmConstants.MISSED_ALARM_RECOVERY_WINDOW_MS
                }
                if (missed != null) {
                    val triggerMs = missed.nextTriggerEpochMs!!
                    val instanceId = "${missed.id}:$triggerMs"
                    Log.w(TAG, "Recovering missed-while-off alarm ${missed.id} scheduled at $triggerMs")
                    val missedRt = com.androidguardian.alarm.model.ActiveAlarmRuntime(
                        alarmId = missed.id,
                        alarmInstanceId = instanceId,
                        alarmLabel = missed.label,
                        alarmType = missed.type,
                        scheduledTriggerEpochMs = triggerMs,
                        phase = AlarmRuntimePhase.RINGING,
                        lastInteractionEpochMs = nowMs,
                        lastInteractionElapsedMs = nowElapsed,
                        challengeDeadlineEpochMs = nowMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                        challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                        lastSleepCheckReason = "Recovered after device power-off / reboot",
                        simonConfig = missed.simonSaysConfig.validated(),
                        resolvedPhotoItemKeys = AlarmScheduler.resolvePhotoItemsForAlarm(missed),
                        bootCount = bootCount
                    )
                    store.mutate { cur -> cur.copy(activeRuntime = missedRt) }
                    AlarmRingingService.startRinging(context, missed.id, instanceId)
                }
            }

            AlarmScheduler.rescheduleAll(context, store, nowMs)
        }
    }
}
