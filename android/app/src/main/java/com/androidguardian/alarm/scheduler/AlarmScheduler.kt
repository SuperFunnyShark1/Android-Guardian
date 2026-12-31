package com.androidguardian.alarm.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.androidguardian.MainActivity
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.sleep.WearCompanionClient
import com.androidguardian.wear.contract.WearProtocol
import kotlin.random.Random

object AlarmScheduler {
    private const val DE_PREFS_NAME = "guardian_alarm_scheduler_de"
    private const val KEY_TRACKED_PI_KEYS = "tracked_pi_keys"
    private const val KEY_WAKEUP_CHECK = "wakeup_check"

    fun canScheduleExactAlarms(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun resolvePhotoItemsForAlarm(alarm: GuardianAlarm, rng: Random = Random.Default): List<String> {
        val pool = PhotoChallengeCatalog.ALARM_POOL_KEYS
        if (!alarm.randomizePhotoItems) {
            val clean = alarm.requiredPhotoItemKeys
                .map { it.trim().lowercase() }
                .filter { it in pool }
                .distinct()
            if (clean.size >= 2) return clean.take(2)
            val needed = (2 - clean.size).coerceAtLeast(0)
            val extras = pool.filterNot { it in clean }.shuffled(rng).take(needed)
            return clean + extras
        }
        val count = alarm.randomPhotoCount.coerceIn(2, pool.size)
        return pool.shuffled(rng).take(count)
    }

    fun rescheduleAll(
        context: Context,
        store: DirectBootAlarmStore = DirectBootAlarmStore(context),
        nowEpochMs: Long = System.currentTimeMillis()
    ): AlarmStoreSnapshot {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        cancelAllTrackedPendingIntents(context, am)

        val currentBoot = DirectBootAlarmStore.readBootCount(context)
        val nowElapsed = SystemClock.elapsedRealtime()
        val trackedKeys = LinkedHashSet<String>()

        val updatedSnapshot = store.mutate { cur ->
            val updatedAlarms = cur.alarms.map { alarm ->
                if (!alarm.enabled) {
                    alarm.copy(nextTriggerEpochMs = null)
                } else {
                    val existingTrigger = alarm.nextTriggerEpochMs
                    val keepActiveOccurrence = cur.activeRuntime?.alarmId == alarm.id &&
                        cur.activeRuntime.isActive()
                    val triggerMs = if (keepActiveOccurrence) {
                        cur.activeRuntime!!.scheduledTriggerEpochMs
                    } else if (existingTrigger != null &&
                        existingTrigger > nowEpochMs &&
                        existingTrigger != alarm.dismissedOccurrenceTriggerMs
                    ) {
                        existingTrigger
                    } else {
                        AlarmLockPolicy.computeNextTriggerEpochMs(
                            hour = alarm.hour,
                            minute = alarm.minute,
                            repeatDays = alarm.repeatDays,
                            nowEpochMs = nowEpochMs
                        )
                    }
                    alarm.copy(nextTriggerEpochMs = triggerMs)
                }
            }
            cur.copy(
                alarms = updatedAlarms,
                monotonicAnchorEpochMs = nowEpochMs,
                monotonicAnchorElapsedMs = nowElapsed,
                monotonicAnchorBootCount = currentBoot
            )
        }

        if (am != null) {
            for (alarm in updatedSnapshot.alarms) {
                if (!alarm.enabled) continue
                val triggerMs = alarm.nextTriggerEpochMs ?: continue
                val runtimeMatches = updatedSnapshot.activeRuntime?.alarmId == alarm.id &&
                    updatedSnapshot.activeRuntime.isActive()

                if (!runtimeMatches && triggerMs > nowEpochMs) {
                    val fireKey = "fire:${alarm.id}"
                    val firePi = buildAlarmFirePendingIntent(context, alarm.id, triggerMs, fireKey)
                    scheduleAlarmClock(context, am, triggerMs, firePi)
                    trackedKeys.add(fireKey)

                    if (alarm.watchSleepCheckEnabled) {
                        val armLeadMs = WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES * 60_000L
                        val armAtMs = (triggerMs - armLeadMs).coerceAtLeast(nowEpochMs + 2_000L)
                        if (armAtMs < triggerMs) {
                            val armKey = "watch_arm:${alarm.id}"
                            val armPi = buildWatchSleepArmPendingIntent(
                                context = context,
                                alarmId = alarm.id,
                                triggerEpochMs = triggerMs,
                                requestKey = armKey
                            )
                            scheduleExactOrAllowIdle(am, context, armAtMs, armPi)
                            trackedKeys.add(armKey)
                        }
                    }
                }

                val reminders = AlarmReminderPlanner.planReminders(
                    alarmId = alarm.id,
                    triggerEpochMs = triggerMs,
                    nowEpochMs = nowEpochMs,
                    deliveredKeys = updatedSnapshot.deliveredReminderKeys
                )
                for (rem in reminders) {
                    val remKey = "rem:${rem.dedupKey}"
                    val remPi = buildReminderPendingIntent(
                        context = context,
                        reminder = rem,
                        alarmLabel = alarm.label,
                        alarmTypeName = alarm.type.name,
                        requestKey = remKey
                    )
                    scheduleExactOrAllowIdle(am, context, rem.fireAtEpochMs, remPi)
                    trackedKeys.add(remKey)
                }
            }

            val rt = updatedSnapshot.activeRuntime
            if (rt != null && rt.phase == AlarmRuntimePhase.SNOOZED && rt.snoozeUntilEpochMs != null) {
                if (rt.snoozeUntilEpochMs > nowEpochMs) {
                    val snoozeKey = "snooze:${rt.alarmId}"
                    val pi = buildAlarmFirePendingIntent(
                        context = context,
                        alarmId = rt.alarmId,
                        triggerEpochMs = rt.scheduledTriggerEpochMs,
                        requestKey = snoozeKey,
                        isSnoozeWakeup = true
                    )
                    scheduleAlarmClock(context, am, rt.snoozeUntilEpochMs, pi)
                    trackedKeys.add(snoozeKey)
                }
            }

            val morningLock = updatedSnapshot.morningFocusLock
            val lockRemMs = MorningFocusLockManager.remainingMs(
                lockState = morningLock,
                effectiveNowEpochMs = nowEpochMs,
                nowElapsedMs = nowElapsed,
                currentBootCount = currentBoot
            )
            if (lockRemMs > 0L) {
                val unlockAt = nowEpochMs + lockRemMs
                val lockKey = "morning_lock_expire"
                val pi = buildMorningLockExpiredPendingIntent(context, lockKey)
                scheduleExactOrAllowIdle(am, context, unlockAt, pi)
                trackedKeys.add(lockKey)
            }

            val pendingCheck = updatedSnapshot.pendingWakeUpCheck
            if (pendingCheck != null && pendingCheck.fireAtEpochMs > nowEpochMs) {
                val pi = buildWakeUpCheckPendingIntent(context, pendingCheck)
                scheduleAlarmClock(context, am, pendingCheck.fireAtEpochMs, pi)
                trackedKeys.add(KEY_WAKEUP_CHECK)
            }
        }

        saveTrackedKeys(context, trackedKeys)
        return updatedSnapshot
    }

    fun scheduleDeepSleepRecheck(
        context: Context,
        alarmId: String,
        scheduledTriggerEpochMs: Long,
        recheckAtEpochMs: Long
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val key = "recheck:$alarmId"
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_DEEP_SLEEP_RECHECK
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, scheduledTriggerEpochMs)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            key.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        scheduleExactOrAllowIdle(am, context, recheckAtEpochMs, pi)
        addTrackedKey(context, key)
    }

    fun scheduleSnoozeWakeup(
        context: Context,
        alarmId: String,
        scheduledTriggerEpochMs: Long,
        snoozeUntilEpochMs: Long
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val snoozeKey = "snooze:$alarmId"
        val pi = buildAlarmFirePendingIntent(
            context = context,
            alarmId = alarmId,
            triggerEpochMs = scheduledTriggerEpochMs,
            requestKey = snoozeKey,
            isSnoozeWakeup = true
        )
        scheduleAlarmClock(context, am, snoozeUntilEpochMs, pi)
        addTrackedKey(context, snoozeKey)
    }

    fun scheduleMorningLockExpiry(context: Context, unlockAtEpochMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val lockKey = "morning_lock_expire"
        val pi = buildMorningLockExpiredPendingIntent(context, lockKey)
        scheduleExactOrAllowIdle(am, context, unlockAtEpochMs, pi)
        addTrackedKey(context, lockKey)
    }

    fun scheduleWakeUpCheck(
        context: Context,
        pending: com.androidguardian.alarm.model.PendingWakeUpCheck
    ) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildWakeUpCheckPendingIntent(context, pending)
        scheduleAlarmClock(context, am, pending.fireAtEpochMs, pi)
        addTrackedKey(context, KEY_WAKEUP_CHECK)
    }

    fun cancelAllAlarms(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        cancelAllTrackedPendingIntents(context, am)
        saveTrackedKeys(context, emptySet())
        WearCompanionClient.sendSleepDisarmAsync(context, "")
    }

    private fun scheduleAlarmClock(
        context: Context,
        am: AlarmManager,
        triggerEpochMs: Long,
        operationPi: PendingIntent
    ) {
        val showIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val showPi = PendingIntent.getActivity(
            context,
            6999,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerEpochMs, showPi), operationPi)
        }.onFailure {
            scheduleExactOrAllowIdle(am, context, triggerEpochMs, operationPi)
        }
    }

    private fun scheduleExactOrAllowIdle(
        am: AlarmManager,
        context: Context,
        triggerEpochMs: Long,
        operationPi: PendingIntent
    ) {
        if (canScheduleExactAlarms(context)) {
            runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerEpochMs, operationPi)
            }.onFailure {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerEpochMs, operationPi)
            }
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerEpochMs, operationPi)
        }
    }

    private fun buildAlarmFirePendingIntent(
        context: Context,
        alarmId: String,
        triggerEpochMs: Long,
        requestKey: String,
        isSnoozeWakeup: Boolean = false
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_ALARM_FIRE
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, triggerEpochMs)
            putExtra(AlarmTriggerReceiver.EXTRA_IS_SNOOZE_WAKEUP, isSnoozeWakeup)
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildReminderPendingIntent(
        context: Context,
        reminder: PlannedAlarmReminder,
        alarmLabel: String,
        alarmTypeName: String,
        requestKey: String
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_PRE_ALARM_REMINDER
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, reminder.alarmId)
            putExtra(AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, reminder.triggerEpochMs)
            putExtra(AlarmTriggerReceiver.EXTRA_REMINDER_OFFSET_HOURS, reminder.offsetHours)
            putExtra(AlarmTriggerReceiver.EXTRA_REMINDER_DEDUP_KEY, reminder.dedupKey)
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_LABEL, alarmLabel)
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_TYPE, alarmTypeName)
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildMorningLockExpiredPendingIntent(
        context: Context,
        requestKey: String
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_MORNING_LOCK_EXPIRED
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildWakeUpCheckPendingIntent(
        context: Context,
        pending: com.androidguardian.alarm.model.PendingWakeUpCheck
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_WAKEUP_CHECK_FIRE
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, pending.alarmId)
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_LABEL, pending.alarmLabel)
        }
        return PendingIntent.getBroadcast(
            context,
            KEY_WAKEUP_CHECK.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildWatchSleepArmPendingIntent(
        context: Context,
        alarmId: String,
        triggerEpochMs: Long,
        requestKey: String
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_WATCH_SLEEP_ARM
            putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, triggerEpochMs)
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelAllTrackedPendingIntents(context: Context, am: AlarmManager?) {
        val prefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        val keys = prefs.getStringSet(KEY_TRACKED_PI_KEYS, emptySet()).orEmpty()
        if (am != null) {
            for (key in keys) {
                val action = when {
                    key.startsWith("fire:") || key.startsWith("snooze:") -> AlarmTriggerReceiver.ACTION_ALARM_FIRE
                    key.startsWith("recheck:") -> AlarmTriggerReceiver.ACTION_DEEP_SLEEP_RECHECK
                    key.startsWith("rem:") -> AlarmTriggerReceiver.ACTION_PRE_ALARM_REMINDER
                    key.startsWith("watch_arm:") -> AlarmTriggerReceiver.ACTION_WATCH_SLEEP_ARM
                    key == "morning_lock_expire" -> AlarmTriggerReceiver.ACTION_MORNING_LOCK_EXPIRED
                    key == KEY_WAKEUP_CHECK -> AlarmTriggerReceiver.ACTION_WAKEUP_CHECK_FIRE
                    else -> continue
                }
                val pi = PendingIntent.getBroadcast(
                    context,
                    key.hashCode(),
                    Intent(context, AlarmTriggerReceiver::class.java).setAction(action),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) {
                    runCatching { am.cancel(pi) }
                    runCatching { pi.cancel() }
                }
            }
        }
    }

    private fun saveTrackedKeys(context: Context, keys: Set<String>) {
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_TRACKED_PI_KEYS, keys.toSet())
            .apply()
    }

    private fun addTrackedKey(context: Context, key: String) {
        val prefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        val next = (prefs.getStringSet(KEY_TRACKED_PI_KEYS, emptySet()).orEmpty() + key).toSet()
        prefs.edit().putStringSet(KEY_TRACKED_PI_KEYS, next).apply()
    }
}
