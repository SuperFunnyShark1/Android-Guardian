package com.androidguardian.alarm.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.alarm.sleep.CompositeSleepStageProvider
import com.androidguardian.alarm.sleep.DebugFakeSleepStageProvider
import com.androidguardian.alarm.sleep.GalaxyWatchDetector
import com.androidguardian.alarm.sleep.HealthConnectSleepStageProvider
import com.androidguardian.alarm.sleep.SmartWakeCoordinator
import com.androidguardian.alarm.sleep.SmartWakeDecision
import com.androidguardian.alarm.sleep.WearCompanionClient
import com.androidguardian.alarm.sleep.WearCompanionSleepProvider
import com.androidguardian.wear.contract.WearProtocol
import com.androidguardian.data.GuardianRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Direct-Boot-aware receiver handling alarm firing, 2-min Smart Wake deep-sleep rechecks,
 * 24h/12h/6h/2h pre-alarm reminder notifications, and Morning Focus Lock expiry.
 */
class AlarmTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()

        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AndroidGuardian:AlarmTrigger")
        runCatching { wakeLock?.acquire(15_000L) }

        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                when (action) {
                    ACTION_ALARM_FIRE -> handleAlarmTrigger(appCtx, intent, isRecheck = false)
                    ACTION_DEEP_SLEEP_RECHECK -> handleAlarmTrigger(appCtx, intent, isRecheck = true)
                    ACTION_PRE_ALARM_REMINDER -> handlePreAlarmReminder(appCtx, intent)
                    ACTION_MORNING_LOCK_EXPIRED -> handleMorningLockExpired(appCtx)
                    ACTION_WAKEUP_CHECK_FIRE -> handleWakeUpCheckFire(appCtx, intent)
                    ACTION_WATCH_SLEEP_ARM -> handleWatchSleepArm(appCtx, intent)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Error handling $action", t)
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleAlarmTrigger(context: Context, intent: Intent, isRecheck: Boolean) {
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: return
        val scheduledTriggerMs = intent.getLongExtra(EXTRA_SCHEDULED_TRIGGER_MS, System.currentTimeMillis())
        val isSnoozeWakeup = intent.getBooleanExtra(EXTRA_IS_SNOOZE_WAKEUP, false)

        val store = DirectBootAlarmStore(context)
        val snapshot = store.load()
        val alarm = snapshot.alarms.firstOrNull { it.id == alarmId } ?: return
        if (!alarm.enabled && snapshot.activeRuntime?.alarmId != alarmId) return

        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(context)

        // Snooze wakeup rings immediately without re-entering sleep check
        if (isSnoozeWakeup) {
            val prevRt = snapshot.activeRuntime
            val rt = (prevRt ?: com.androidguardian.alarm.model.ActiveAlarmRuntime(
                alarmId = alarm.id,
                alarmInstanceId = "${alarm.id}:$scheduledTriggerMs",
                alarmLabel = alarm.label,
                alarmType = alarm.type,
                scheduledTriggerEpochMs = scheduledTriggerMs,
                phase = AlarmRuntimePhase.RINGING,
                simonConfig = alarm.simonSaysConfig.validated(),
                resolvedPhotoItemKeys = AlarmScheduler.resolvePhotoItemsForAlarm(alarm),
                bootCount = bootCount
            )).copy(
                phase = AlarmRuntimePhase.RINGING,
                snoozeUsed = true,
                snoozeUntilEpochMs = null,
                snoozeUntilElapsedMs = null,
                lastSleepCheckReason = "Snooze ended (1-use completed)",
                timedOutNotice = false
            )
            store.mutate { cur -> cur.copy(activeRuntime = rt) }
            AlarmNotificationHelper.cancelAlarmStatusNotifications(context)
            AlarmRingingService.startRinging(context, alarm.id, rt.alarmInstanceId)
            return
        }

        val currentRt = snapshot.activeRuntime?.takeIf {
            it.alarmId == alarmId && it.isActive()
        }

        // Prefer live Galaxy Watch 7 Wear companion samples when fresh (<10m);
        // fall back transparently to Health Connect (which degrades cleanly if CE is locked).
        val watchDetector = GalaxyWatchDetector(context)
        val companionProvider = WearCompanionSleepProvider(context)
        val hcProvider = HealthConnectSleepStageProvider(context, watchDetector)
        val compositeProvider = CompositeSleepStageProvider(companionProvider, hcProvider)
        val sleepProvider = DebugFakeSleepStageProvider(compositeProvider, store)
        val reading = sleepProvider.readLatestSleepStage(nowMs)

        val resolvedItems = currentRt?.resolvedPhotoItemKeys?.takeIf { it.isNotEmpty() }
            ?: AlarmScheduler.resolvePhotoItemsForAlarm(alarm)

        val decision = SmartWakeCoordinator.evaluateAtTriggerOrRecheck(
            alarm = alarm,
            currentRuntime = currentRt,
            reading = reading,
            nowEpochMs = nowMs,
            nowElapsedMs = nowElapsed,
            bootCount = bootCount,
            scheduledTriggerEpochMs = currentRt?.scheduledTriggerEpochMs ?: scheduledTriggerMs,
            resolvedPhotoItemKeys = resolvedItems
        )

        store.mutate { cur -> cur.copy(activeRuntime = decision.updatedRuntime) }

        when (decision) {
            is SmartWakeDecision.DeferRecheck -> {
                Log.i(TAG, "Smart Wake deferred alarm=${alarm.id} (recheck=$isRecheck): ${decision.reason}")
                AlarmNotificationHelper.postDeepSleepDeferNotification(
                    context = context,
                    alarmLabel = alarm.label,
                    reason = decision.reason
                )
                AlarmScheduler.scheduleDeepSleepRecheck(
                    context = context,
                    alarmId = alarm.id,
                    scheduledTriggerEpochMs = decision.updatedRuntime.scheduledTriggerEpochMs,
                    recheckAtEpochMs = decision.nextCheckEpochMs
                )
            }
            is SmartWakeDecision.WakeNow -> {
                Log.i(TAG, "Smart Wake firing alarm=${alarm.id}: ${decision.reason}")
                AlarmNotificationHelper.cancelAlarmStatusNotifications(context)
                AlarmRingingService.startRinging(
                    context = context,
                    alarmId = alarm.id,
                    alarmInstanceId = decision.updatedRuntime.alarmInstanceId
                )
            }
        }
    }

    private fun handlePreAlarmReminder(context: Context, intent: Intent) {
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: return
        val triggerMs = intent.getLongExtra(EXTRA_SCHEDULED_TRIGGER_MS, 0L)
        val offsetHours = intent.getIntExtra(EXTRA_REMINDER_OFFSET_HOURS, 0)
        val dedupKey = intent.getStringExtra(EXTRA_REMINDER_DEDUP_KEY)
            ?: AlarmReminderPlanner.dedupKey(alarmId, triggerMs, offsetHours)
        val alarmLabel = intent.getStringExtra(EXTRA_ALARM_LABEL) ?: "Guardian Alarm"
        val alarmType = AlarmType.fromName(intent.getStringExtra(EXTRA_ALARM_TYPE))

        val store = DirectBootAlarmStore(context)
        val snapshot = store.load()
        if (dedupKey in snapshot.deliveredReminderKeys) return
        val matchingAlarm = snapshot.alarms.firstOrNull { it.id == alarmId } ?: return
        if (!matchingAlarm.enabled || matchingAlarm.nextTriggerEpochMs != triggerMs) return

        val reminder = PlannedAlarmReminder(
            alarmId = alarmId,
            triggerEpochMs = triggerMs,
            offsetHours = offsetHours,
            fireAtEpochMs = System.currentTimeMillis(),
            dedupKey = dedupKey
        )
        AlarmNotificationHelper.postPreAlarmReminder(
            context = context,
            reminder = reminder,
            alarmLabel = matchingAlarm.label.ifBlank { alarmLabel },
            alarmType = matchingAlarm.type
        )
        store.mutate { cur ->
            val nextKeys = (cur.deliveredReminderKeys + dedupKey).toList().takeLast(200).toSet()
            cur.copy(deliveredReminderKeys = nextKeys)
        }
    }

    private fun handleMorningLockExpired(context: Context) {
        val store = DirectBootAlarmStore(context)
        val snapshot = store.load()
        val lock = snapshot.morningFocusLock ?: return
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(context)

        val remMs = MorningFocusLockManager.remainingMs(
            lockState = lock,
            effectiveNowEpochMs = nowMs,
            nowElapsedMs = nowElapsed,
            currentBootCount = bootCount
        )
        if (remMs > 0L) {
            AlarmScheduler.scheduleMorningLockExpiry(context, nowMs + remMs)
            return
        }

        store.mutate { cur -> cur.copy(morningFocusLock = null) }
        AlarmNotificationHelper.cancelMorningFocusNotification(context)

        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = runCatching { userManager?.isUserUnlocked == true }.getOrDefault(false)
        if (isUnlocked) {
            val repo = GuardianRepository.getInstance(context)
            repo.refreshAlarmStateFromDisk()
            repo.syncDeviceOwnerEnforcementAsync()
        }
    }

    private fun handleWakeUpCheckFire(context: Context, intent: Intent) {
        val store = DirectBootAlarmStore(context)
        val pending = store.load().pendingWakeUpCheck
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: pending?.alarmId ?: "wakeup_check"
        val alarmLabel = intent.getStringExtra(EXTRA_ALARM_LABEL) ?: pending?.alarmLabel ?: "Guardian Alarm"
        Log.i(TAG, "15-min Still-Awake check firing for alarm=$alarmId")
        AlarmNotificationHelper.cancelAlarmStatusNotifications(context)
        AlarmRingingService.startWakeUpCheck(context, alarmId, alarmLabel)
    }

    private suspend fun handleWatchSleepArm(context: Context, intent: Intent) {
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: return
        val triggerMs = intent.getLongExtra(EXTRA_SCHEDULED_TRIGGER_MS, 0L)
        if (triggerMs <= System.currentTimeMillis()) return
        val store = DirectBootAlarmStore(context)
        val alarm = store.load().alarms.firstOrNull { it.id == alarmId } ?: return
        if (!alarm.enabled || !alarm.watchSleepCheckEnabled) return
        val instanceId = "${alarm.id}:$triggerMs"
        val sent = WearCompanionClient.sendSleepArmIfCompanionReachable(
            context = context,
            alarmInstanceId = instanceId,
            alarmTriggerEpochMs = triggerMs,
            windowMinutes = WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES
        )
        Log.i(TAG, "Watch 7 pre-alarm sleep arm for $instanceId: sent=$sent")
    }

    companion object {
        private const val TAG = "AlarmTriggerReceiver"
        const val ACTION_ALARM_FIRE = "com.androidguardian.alarm.ACTION_ALARM_FIRE"
        const val ACTION_DEEP_SLEEP_RECHECK = "com.androidguardian.alarm.ACTION_DEEP_SLEEP_RECHECK"
        const val ACTION_PRE_ALARM_REMINDER = "com.androidguardian.alarm.ACTION_PRE_ALARM_REMINDER"
        const val ACTION_MORNING_LOCK_EXPIRED = "com.androidguardian.alarm.ACTION_MORNING_LOCK_EXPIRED"
        const val ACTION_WAKEUP_CHECK_FIRE = "com.androidguardian.alarm.ACTION_WAKEUP_CHECK_FIRE"
        const val ACTION_WATCH_SLEEP_ARM = "com.androidguardian.alarm.ACTION_WATCH_SLEEP_ARM"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_SCHEDULED_TRIGGER_MS = "extra_scheduled_trigger_ms"
        const val EXTRA_IS_SNOOZE_WAKEUP = "extra_is_snooze_wakeup"
        const val EXTRA_REMINDER_OFFSET_HOURS = "extra_reminder_offset_hours"
        const val EXTRA_REMINDER_DEDUP_KEY = "extra_reminder_dedup_key"
        const val EXTRA_ALARM_LABEL = "extra_alarm_label"
        const val EXTRA_ALARM_TYPE = "extra_alarm_type"
    }
}
