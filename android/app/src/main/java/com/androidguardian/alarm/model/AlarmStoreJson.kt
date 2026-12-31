package com.androidguardian.alarm.model

import org.json.JSONArray
import org.json.JSONObject

object AlarmStoreJson {
    private const val SCHEMA_VERSION = 1

    fun encodeSnapshot(snapshot: AlarmStoreSnapshot): String {
        val root = JSONObject()
        root.put("schema_version", SCHEMA_VERSION)
        root.put("alarms", JSONArray().apply {
            snapshot.alarms.forEach { put(encodeAlarm(it)) }
        })
        if (snapshot.activeRuntime != null) {
            root.put("active_runtime", encodeRuntime(snapshot.activeRuntime))
        } else {
            root.put("active_runtime", JSONObject.NULL)
        }
        if (snapshot.morningFocusLock != null) {
            root.put("morning_focus_lock", encodeMorningLock(snapshot.morningFocusLock))
        } else {
            root.put("morning_focus_lock", JSONObject.NULL)
        }
        if (snapshot.pendingWakeUpCheck != null) {
            root.put("pending_wake_up_check", encodePendingWakeUpCheck(snapshot.pendingWakeUpCheck))
        } else {
            root.put("pending_wake_up_check", JSONObject.NULL)
        }
        root.put("delivered_reminder_keys", JSONArray(snapshot.deliveredReminderKeys.toList()))
        root.put("monotonic_anchor_epoch_ms", snapshot.monotonicAnchorEpochMs)
        root.put("monotonic_anchor_elapsed_ms", snapshot.monotonicAnchorElapsedMs)
        root.put("monotonic_anchor_boot_count", snapshot.monotonicAnchorBootCount)
        root.put("debug_fake_sleep_mode", snapshot.debugFakeSleepMode.name)
        root.put("debug_fake_sleep_calls", snapshot.debugFakeSleepCalls)
        return root.toString()
    }

    fun decodeSnapshot(raw: String): AlarmStoreSnapshot {
        val root = JSONObject(raw)
        val alarmsArr = root.optJSONArray("alarms")
        val alarms = if (alarmsArr != null) {
            List(alarmsArr.length()) { idx -> decodeAlarm(alarmsArr.getJSONObject(idx)) }
        } else {
            emptyList()
        }
        val activeRuntime = if (!root.isNull("active_runtime") && root.has("active_runtime")) {
            decodeRuntime(root.getJSONObject("active_runtime"))
        } else {
            null
        }
        val morningLock = if (!root.isNull("morning_focus_lock") && root.has("morning_focus_lock")) {
            decodeMorningLock(root.getJSONObject("morning_focus_lock"))
        } else {
            null
        }
        val pendingWakeUpCheck = if (!root.isNull("pending_wake_up_check") && root.has("pending_wake_up_check")) {
            decodePendingWakeUpCheck(root.getJSONObject("pending_wake_up_check"))
        } else {
            null
        }
        val reminderArr = root.optJSONArray("delivered_reminder_keys")
        val reminders = if (reminderArr != null) {
            buildSet(reminderArr.length()) {
                for (i in 0 until reminderArr.length()) {
                    val v = reminderArr.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
        } else {
            emptySet()
        }
        return AlarmStoreSnapshot(
            alarms = alarms,
            activeRuntime = activeRuntime,
            morningFocusLock = morningLock,
            pendingWakeUpCheck = pendingWakeUpCheck,
            deliveredReminderKeys = reminders,
            monotonicAnchorEpochMs = root.optLong("monotonic_anchor_epoch_ms", 0L),
            monotonicAnchorElapsedMs = root.optLong("monotonic_anchor_elapsed_ms", 0L),
            monotonicAnchorBootCount = root.optLong("monotonic_anchor_boot_count", 0L),
            debugFakeSleepMode = DebugFakeSleepMode.fromName(root.optString("debug_fake_sleep_mode")),
            debugFakeSleepCalls = root.optInt("debug_fake_sleep_calls", 0).coerceAtLeast(0)
        )
    }

    private fun encodeAlarm(alarm: GuardianAlarm): JSONObject = JSONObject().apply {
        put("id", alarm.id)
        put("label", alarm.label)
        put("hour", alarm.hour)
        put("minute", alarm.minute)
        put("repeat_days", JSONArray(alarm.repeatDays.sorted()))
        put("enabled", alarm.enabled)
        put("type", alarm.type.name)
        put("audio_profile", JSONObject().apply {
            if (alarm.audioProfile.ringtoneUri != null) {
                put("ringtone_uri", alarm.audioProfile.ringtoneUri)
            } else {
                put("ringtone_uri", JSONObject.NULL)
            }
            put("escalate_volume", alarm.audioProfile.escalateVolume)
            put("vibrate", alarm.audioProfile.vibrate)
            put("min_alarm_volume_percent", alarm.audioProfile.minAlarmVolumePercent)
        })
        put("simon_config", encodeSimon(alarm.simonSaysConfig))
        put("required_photo_items", JSONArray(alarm.requiredPhotoItemKeys))
        put("randomize_photo_items", alarm.randomizePhotoItems)
        put("random_photo_count", alarm.randomPhotoCount)
        put("wake_up_check_enabled", alarm.wakeUpCheckEnabled)
        put("watch_sleep_check_enabled", alarm.watchSleepCheckEnabled)
        put("max_deep_sleep_wait_ms", alarm.maxDeepSleepWaitMs)
        put("created_at_epoch_ms", alarm.createdAtEpochMs)
        put("updated_at_epoch_ms", alarm.updatedAtEpochMs)
        if (alarm.nextTriggerEpochMs != null) {
            put("next_trigger_epoch_ms", alarm.nextTriggerEpochMs)
        } else {
            put("next_trigger_epoch_ms", JSONObject.NULL)
        }
        if (alarm.dismissedOccurrenceTriggerMs != null) {
            put("dismissed_occurrence_trigger_ms", alarm.dismissedOccurrenceTriggerMs)
        } else {
            put("dismissed_occurrence_trigger_ms", JSONObject.NULL)
        }
    }

    private fun decodeAlarm(obj: JSONObject): GuardianAlarm {
        val type = AlarmType.fromName(obj.optString("type"))
        val daysArr = obj.optJSONArray("repeat_days")
        val repeatDays = if (daysArr != null) {
            buildSet {
                for (i in 0 until daysArr.length()) {
                    val d = daysArr.optInt(i, -1)
                    if (d in 1..7) add(d)
                }
            }
        } else {
            emptySet()
        }
        val audioObj = obj.optJSONObject("audio_profile")
        val audioProfile = AlarmAudioProfile(
            ringtoneUri = audioObj?.let {
                if (it.isNull("ringtone_uri")) null else it.optString("ringtone_uri").takeIf { s -> s.isNotBlank() }
            },
            escalateVolume = audioObj?.optBoolean("escalate_volume", true) ?: true,
            vibrate = audioObj?.optBoolean("vibrate", true) ?: true,
            minAlarmVolumePercent = audioObj?.optInt("min_alarm_volume_percent", 85)?.coerceIn(20, 100) ?: 85
        )
        val simonObj = obj.optJSONObject("simon_config")
        val simon = if (simonObj != null) {
            decodeSimon(simonObj)
        } else {
            SimonSaysConfig.defaultFor(type)
        }
        val photoArr = obj.optJSONArray("required_photo_items")
        val photoItems = if (photoArr != null) {
            List(photoArr.length()) { i -> photoArr.optString(i) }.filter { it.isNotBlank() }
        } else {
            GuardianAlarm.defaultPhotoItemsFor(type)
        }
        return GuardianAlarm(
            id = obj.getString("id"),
            label = obj.optString("label", "Guardian Alarm"),
            hour = obj.optInt("hour", 7).coerceIn(0, 23),
            minute = obj.optInt("minute", 0).coerceIn(0, 59),
            repeatDays = repeatDays,
            enabled = obj.optBoolean("enabled", true),
            type = type,
            audioProfile = audioProfile,
            simonSaysConfig = simon,
            requiredPhotoItemKeys = photoItems,
            randomizePhotoItems = obj.optBoolean("randomize_photo_items", true),
            randomPhotoCount = obj.optInt("random_photo_count", 2).coerceIn(1, 3),
            wakeUpCheckEnabled = obj.optBoolean("wake_up_check_enabled", false),
            watchSleepCheckEnabled = obj.optBoolean("watch_sleep_check_enabled", true),
            maxDeepSleepWaitMs = obj.optLong(
                "max_deep_sleep_wait_ms",
                GuardianAlarm.defaultMaxDeepSleepWaitMs(type)
            ),
            createdAtEpochMs = obj.optLong("created_at_epoch_ms", 0L),
            updatedAtEpochMs = obj.optLong("updated_at_epoch_ms", 0L),
            nextTriggerEpochMs = if (obj.isNull("next_trigger_epoch_ms") || !obj.has("next_trigger_epoch_ms")) {
                null
            } else {
                obj.optLong("next_trigger_epoch_ms")
            },
            dismissedOccurrenceTriggerMs = if (obj.isNull("dismissed_occurrence_trigger_ms") || !obj.has("dismissed_occurrence_trigger_ms")) {
                null
            } else {
                obj.optLong("dismissed_occurrence_trigger_ms")
            }
        )
    }

    private fun encodeSimon(cfg: SimonSaysConfig): JSONObject = JSONObject().apply {
        val v = cfg.validated()
        put("grid_size", v.gridSize)
        put("sequence_length", v.sequenceLength)
        put("rounds", v.rounds)
    }

    private fun decodeSimon(obj: JSONObject): SimonSaysConfig = SimonSaysConfig(
        gridSize = obj.optInt("grid_size", 3),
        sequenceLength = obj.optInt("sequence_length", 5),
        rounds = obj.optInt("rounds", 1)
    ).validated()

    private fun encodeRuntime(rt: ActiveAlarmRuntime): JSONObject = JSONObject().apply {
        put("alarm_id", rt.alarmId)
        put("alarm_instance_id", rt.alarmInstanceId)
        put("alarm_label", rt.alarmLabel)
        put("alarm_type", rt.alarmType.name)
        put("scheduled_trigger_epoch_ms", rt.scheduledTriggerEpochMs)
        put("phase", rt.phase.name)
        put("snooze_used", rt.snoozeUsed)
        if (rt.snoozeUntilEpochMs != null) put("snooze_until_epoch_ms", rt.snoozeUntilEpochMs) else put("snooze_until_epoch_ms", JSONObject.NULL)
        if (rt.snoozeUntilElapsedMs != null) put("snooze_until_elapsed_ms", rt.snoozeUntilElapsedMs) else put("snooze_until_elapsed_ms", JSONObject.NULL)
        put("last_interaction_epoch_ms", rt.lastInteractionEpochMs)
        put("last_interaction_elapsed_ms", rt.lastInteractionElapsedMs)
        put("challenge_deadline_epoch_ms", rt.challengeDeadlineEpochMs)
        put("challenge_deadline_elapsed_ms", rt.challengeDeadlineElapsedMs)
        if (rt.deepSleepDeferStartedAtMs != null) put("deep_sleep_defer_started_at_ms", rt.deepSleepDeferStartedAtMs) else put("deep_sleep_defer_started_at_ms", JSONObject.NULL)
        if (rt.deepSleepFirstDetectedAtMs != null) put("deep_sleep_first_detected_at_ms", rt.deepSleepFirstDetectedAtMs) else put("deep_sleep_first_detected_at_ms", JSONObject.NULL)
        put("consecutive_non_deep_reads", rt.consecutiveNonDeepReads)
        if (rt.lastSleepCheckReason != null) put("last_sleep_check_reason", rt.lastSleepCheckReason) else put("last_sleep_check_reason", JSONObject.NULL)
        put("simon_config", encodeSimon(rt.simonConfig))
        put("resolved_photo_items", JSONArray(rt.resolvedPhotoItemKeys))
        put("completed_photo_count", rt.completedPhotoCount)
        put("fallback_quote_count", rt.fallbackQuoteCount)
        put("is_wake_up_check_escalation", rt.isWakeUpCheckEscalation)
        put("boot_count", rt.bootCount)
        put("timed_out_notice", rt.timedOutNotice)
    }

    private fun decodeRuntime(obj: JSONObject): ActiveAlarmRuntime {
        val type = AlarmType.fromName(obj.optString("alarm_type"))
        val simonObj = obj.optJSONObject("simon_config")
        val photoArr = obj.optJSONArray("resolved_photo_items")
        val photos = if (photoArr != null) {
            List(photoArr.length()) { i -> photoArr.optString(i) }.filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        return ActiveAlarmRuntime(
            alarmId = obj.getString("alarm_id"),
            alarmInstanceId = obj.optString("alarm_instance_id", ""),
            alarmLabel = obj.optString("alarm_label", "Guardian Alarm"),
            alarmType = type,
            scheduledTriggerEpochMs = obj.optLong("scheduled_trigger_epoch_ms", 0L),
            phase = AlarmRuntimePhase.fromName(obj.optString("phase")),
            snoozeUsed = obj.optBoolean("snooze_used", false),
            snoozeUntilEpochMs = if (obj.isNull("snooze_until_epoch_ms")) null else obj.optLong("snooze_until_epoch_ms"),
            snoozeUntilElapsedMs = if (obj.isNull("snooze_until_elapsed_ms")) null else obj.optLong("snooze_until_elapsed_ms"),
            lastInteractionEpochMs = obj.optLong("last_interaction_epoch_ms", 0L),
            lastInteractionElapsedMs = obj.optLong("last_interaction_elapsed_ms", 0L),
            challengeDeadlineEpochMs = obj.optLong("challenge_deadline_epoch_ms", 0L),
            challengeDeadlineElapsedMs = obj.optLong("challenge_deadline_elapsed_ms", 0L),
            deepSleepDeferStartedAtMs = if (obj.isNull("deep_sleep_defer_started_at_ms")) null else obj.optLong("deep_sleep_defer_started_at_ms"),
            deepSleepFirstDetectedAtMs = if (obj.isNull("deep_sleep_first_detected_at_ms")) null else obj.optLong("deep_sleep_first_detected_at_ms"),
            consecutiveNonDeepReads = obj.optInt("consecutive_non_deep_reads", 0),
            lastSleepCheckReason = if (obj.isNull("last_sleep_check_reason")) null else obj.optString("last_sleep_check_reason").takeIf { it.isNotBlank() },
            simonConfig = if (simonObj != null) decodeSimon(simonObj) else SimonSaysConfig.defaultFor(type),
            resolvedPhotoItemKeys = photos,
            completedPhotoCount = obj.optInt("completed_photo_count", 0).coerceAtLeast(0),
            fallbackQuoteCount = obj.optInt("fallback_quote_count", 0).coerceAtLeast(0),
            isWakeUpCheckEscalation = obj.optBoolean("is_wake_up_check_escalation", false),
            bootCount = obj.optLong("boot_count", 0L),
            timedOutNotice = obj.optBoolean("timed_out_notice", false)
        )
    }

    private fun encodePendingWakeUpCheck(check: PendingWakeUpCheck): JSONObject = JSONObject().apply {
        put("alarm_id", check.alarmId)
        put("alarm_label", check.alarmLabel)
        put("fire_at_epoch_ms", check.fireAtEpochMs)
        put("fire_at_elapsed_ms", check.fireAtElapsedMs)
        put("boot_count", check.bootCount)
    }

    private fun decodePendingWakeUpCheck(obj: JSONObject): PendingWakeUpCheck = PendingWakeUpCheck(
        alarmId = obj.getString("alarm_id"),
        alarmLabel = obj.optString("alarm_label", "Guardian Alarm"),
        fireAtEpochMs = obj.optLong("fire_at_epoch_ms", 0L),
        fireAtElapsedMs = obj.optLong("fire_at_elapsed_ms", 0L),
        bootCount = obj.optLong("boot_count", 0L)
    )

    private fun encodeMorningLock(lock: MorningFocusLockState): JSONObject = JSONObject().apply {
        put("active_until_epoch_ms", lock.activeUntilEpochMs)
        put("active_until_elapsed_ms", lock.activeUntilElapsedMs)
        put("boot_count", lock.bootCount)
        put("triggered_by_alarm_label", lock.triggeredByAlarmLabel)
        put("previously_suspended_by_alarm", JSONArray(lock.previouslySuspendedByAlarm))
    }

    private fun decodeMorningLock(obj: JSONObject): MorningFocusLockState {
        val arr = obj.optJSONArray("previously_suspended_by_alarm")
        val pkgs = if (arr != null) {
            List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        return MorningFocusLockState(
            activeUntilEpochMs = obj.optLong("active_until_epoch_ms", 0L),
            activeUntilElapsedMs = obj.optLong("active_until_elapsed_ms", 0L),
            bootCount = obj.optLong("boot_count", 0L),
            triggeredByAlarmLabel = obj.optString("triggered_by_alarm_label", ""),
            previouslySuspendedByAlarm = pkgs
        )
    }
}
