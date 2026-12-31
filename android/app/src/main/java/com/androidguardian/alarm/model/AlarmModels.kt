package com.androidguardian.alarm.model

object AlarmConstants {
    const val CANCEL_LOCK_WINDOW_MS: Long = 20L * 60_000L
    const val CHALLENGE_IDLE_TIMEOUT_MS: Long = 2L * 60_000L
    const val ALARM_VOLUME_ESCALATION_STEP_INTERVAL_MS: Long = 2_000L
    const val SNOOZE_DURATION_MS: Long = 10L * 60_000L
    const val IMPORTANT_DEEP_SLEEP_EXTRA_MS: Long = 10L * 60_000L
    const val POST_WAKEUP_BLOCK_MS: Long = 30L * 60_000L
    const val WAKEUP_CHECK_DELAY_MS: Long = 15L * 60_000L
    const val WAKEUP_CHECK_CONFIRM_WINDOW_MS: Long = 3L * 60_000L
    const val WAKEUP_CHECK_MODERATE_VOLUME_RATIO: Float = 0.45f
    val REMINDER_OFFSETS_HOURS: List<Int> = listOf(24, 12, 6, 2)
    const val DEEP_SLEEP_RECHECK_INTERVAL_MS: Long = 2L * 60_000L
    const val DEFAULT_MAX_DEEP_SLEEP_WAIT_MS: Long = 45L * 60_000L
    const val IMPORTANT_MAX_DEEP_SLEEP_WAIT_MS: Long = 60L * 60_000L
    const val MAX_SLEEP_SAMPLE_AGE_MS: Long = 10L * 60_000L
    const val MISSED_ALARM_RECOVERY_WINDOW_MS: Long = 6L * 3_600_000L
}

enum class AlarmType(val displayName: String) {
    DEFAULT("Default"),
    IMPORTANT("Important (Golden)");

    companion object {
        fun fromName(raw: String?): AlarmType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

enum class AlarmRuntimePhase {
    IDLE,
    DEEP_SLEEP_DEFERRED,
    RINGING,
    IN_CHALLENGE_SIMON,
    IN_CHALLENGE_SOUND_ORDER,
    IN_CHALLENGE_PHOTO,
    IN_CHALLENGE_QUOTE_FALLBACK,
    SNOOZED,
    WAKEUP_CHECK_CONFIRM;

    companion object {
        fun fromName(raw: String?): AlarmRuntimePhase =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: IDLE
    }
}

enum class DebugFakeSleepMode(val displayName: String) {
    OFF("Off (Real Watch / Health Connect)"),
    ALWAYS_DEEP("Fake: Always Deep Sleep"),
    DEEP_THEN_LIGHT_AFTER_2("Fake: Deep -> Exit After 2 Light"),
    AWAKE("Fake: Awake / Light"),
    STALE("Fake: Stale (>10m)");

    companion object {
        fun fromName(raw: String?): DebugFakeSleepMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

data class SimonSaysConfig(
    val gridSize: Int = 3,
    val sequenceLength: Int = 5,
    val rounds: Int = 1
) {
    fun validated(): SimonSaysConfig = SimonSaysConfig(
        gridSize = if (gridSize == 4) 4 else 3,
        sequenceLength = sequenceLength.coerceIn(5, 7),
        rounds = rounds.coerceIn(1, 3)
    )

    companion object {
        val BACKUP_NO_MODEL_CONFIG = SimonSaysConfig(gridSize = 4, sequenceLength = 7, rounds = 2)

        fun defaultFor(type: AlarmType): SimonSaysConfig = when (type) {
            AlarmType.DEFAULT -> SimonSaysConfig(gridSize = 3, sequenceLength = 5, rounds = 1)
            AlarmType.IMPORTANT -> SimonSaysConfig(gridSize = 3, sequenceLength = 5, rounds = 2)
        }
    }
}

data class AlarmAudioProfile(
    val ringtoneUri: String? = null,
    val escalateVolume: Boolean = true,
    val vibrate: Boolean = true,
    val minAlarmVolumePercent: Int = 85
)

data class GuardianAlarm(
    val id: String,
    val label: String,
    val hour: Int,
    val minute: Int,
    val repeatDays: Set<Int> = emptySet(), // ISO-8601 day of week 1 (Mon)..7 (Sun); empty = one-shot
    val enabled: Boolean = true,
    val type: AlarmType = AlarmType.DEFAULT,
    val audioProfile: AlarmAudioProfile = AlarmAudioProfile(),
    val simonSaysConfig: SimonSaysConfig = SimonSaysConfig.defaultFor(type),
    val requiredPhotoItemKeys: List<String> = defaultPhotoItemsFor(type),
    val randomizePhotoItems: Boolean = true,
    val randomPhotoCount: Int = 2,
    val wakeUpCheckEnabled: Boolean = false,
    val watchSleepCheckEnabled: Boolean = true,
    val maxDeepSleepWaitMs: Long = defaultMaxDeepSleepWaitMs(type),
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val nextTriggerEpochMs: Long? = null,
    val dismissedOccurrenceTriggerMs: Long? = null
) {
    companion object {
        fun defaultPhotoItemsFor(@Suppress("UNUSED_PARAMETER") type: AlarmType): List<String> =
            listOf("coffee_machine", "toothbrush")

        fun defaultMaxDeepSleepWaitMs(type: AlarmType): Long = when (type) {
            AlarmType.DEFAULT -> AlarmConstants.DEFAULT_MAX_DEEP_SLEEP_WAIT_MS
            AlarmType.IMPORTANT -> AlarmConstants.IMPORTANT_MAX_DEEP_SLEEP_WAIT_MS
        }
    }
}

data class ActiveAlarmRuntime(
    val alarmId: String,
    val alarmInstanceId: String,
    val alarmLabel: String,
    val alarmType: AlarmType,
    val scheduledTriggerEpochMs: Long,
    val phase: AlarmRuntimePhase,
    val snoozeUsed: Boolean = false,
    val snoozeUntilEpochMs: Long? = null,
    val snoozeUntilElapsedMs: Long? = null,
    val lastInteractionEpochMs: Long = 0L,
    val lastInteractionElapsedMs: Long = 0L,
    val challengeDeadlineEpochMs: Long = 0L,
    val challengeDeadlineElapsedMs: Long = 0L,
    val deepSleepDeferStartedAtMs: Long? = null,
    val deepSleepFirstDetectedAtMs: Long? = null,
    val consecutiveNonDeepReads: Int = 0,
    val lastSleepCheckReason: String? = null,
    val simonConfig: SimonSaysConfig = SimonSaysConfig.defaultFor(alarmType),
    val resolvedPhotoItemKeys: List<String> = emptyList(),
    val completedPhotoCount: Int = 0,
    val fallbackQuoteCount: Int = 0,
    val isWakeUpCheckEscalation: Boolean = false,
    val bootCount: Long = 0L,
    val timedOutNotice: Boolean = false
) {
    fun isActive(): Boolean = phase != AlarmRuntimePhase.IDLE

    fun isRingingOrChallenged(): Boolean = phase == AlarmRuntimePhase.RINGING ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_SIMON ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_PHOTO ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK ||
        phase == AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM

    fun isInChallenge(): Boolean = phase == AlarmRuntimePhase.IN_CHALLENGE_SIMON ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_PHOTO ||
        phase == AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK
}

data class PendingWakeUpCheck(
    val alarmId: String,
    val alarmLabel: String,
    val fireAtEpochMs: Long,
    val fireAtElapsedMs: Long,
    val bootCount: Long = 0L
)

data class MorningFocusLockState(
    val activeUntilEpochMs: Long = 0L,
    val activeUntilElapsedMs: Long = 0L,
    val bootCount: Long = 0L,
    val triggeredByAlarmLabel: String = "",
    val previouslySuspendedByAlarm: List<String> = emptyList()
)

data class AlarmStoreSnapshot(
    val alarms: List<GuardianAlarm> = emptyList(),
    val activeRuntime: ActiveAlarmRuntime? = null,
    val morningFocusLock: MorningFocusLockState? = null,
    val pendingWakeUpCheck: PendingWakeUpCheck? = null,
    val deliveredReminderKeys: Set<String> = emptySet(),
    val monotonicAnchorEpochMs: Long = 0L,
    val monotonicAnchorElapsedMs: Long = 0L,
    val monotonicAnchorBootCount: Long = 0L,
    val debugFakeSleepMode: DebugFakeSleepMode = DebugFakeSleepMode.OFF,
    val debugFakeSleepCalls: Int = 0
)
