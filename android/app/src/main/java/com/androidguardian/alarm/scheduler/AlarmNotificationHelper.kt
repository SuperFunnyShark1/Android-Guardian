package com.androidguardian.alarm.scheduler

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.androidguardian.R
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.ui.AlarmRingingActivity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object AlarmNotificationHelper {
    const val CHANNEL_RINGING = "guardian_alarm_ringing"
    const val CHANNEL_REMINDERS = "guardian_alarm_reminders"
    const val CHANNEL_STATUS = "guardian_alarm_status"

    const val NOTIF_ID_RINGING = 7001
    const val NOTIF_ID_DEEP_SLEEP = 7002
    const val NOTIF_ID_SNOOZED = 7003
    const val NOTIF_ID_MORNING_LOCK = 7004

    private val TIME_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val ringing = NotificationChannel(
            CHANNEL_RINGING,
            "Active Guardian Alarms",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Full-screen alarm alerts"
            setSound(null, null) // Audio is managed directly on USAGE_ALARM by AlarmRingingService
            enableVibration(false)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val reminders = NotificationChannel(
            CHANNEL_REMINDERS,
            "Pre-Alarm Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "24h, 12h, 6h, and 2h reminders before Guardian Alarms"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val status = NotificationChannel(
            CHANNEL_STATUS,
            "Smart Wake, Snooze & Focus Lock",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Ongoing status for Smart Wake checks, snooze, and Morning Focus Lock"
            setSound(null, null)
            enableVibration(false)
        }

        nm.createNotificationChannel(ringing)
        nm.createNotificationChannel(reminders)
        nm.createNotificationChannel(status)
    }

    fun canPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return runCatching { nm.canUseFullScreenIntent() }.getOrDefault(false)
    }

    fun buildRingingFullScreenIntent(
        context: Context,
        alarmId: String,
        alarmInstanceId: String
    ): PendingIntent {
        val intent = Intent(context, AlarmRingingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, alarmInstanceId)
        }
        return PendingIntent.getActivity(
            context,
            NOTIF_ID_RINGING,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildRingingNotification(
        context: Context,
        alarmId: String,
        alarmInstanceId: String,
        alarmLabel: String,
        alarmType: AlarmType,
        sleepNote: String? = null,
        isWakeUpCheck: Boolean = false
    ): Notification {
        ensureChannels(context)
        val fullScreenPi = buildRingingFullScreenIntent(context, alarmId, alarmInstanceId)
        val badge = if (alarmType == AlarmType.IMPORTANT) "Important (Golden)" else "Default"
        val body = if (isWakeUpCheck) {
            "15-Min Still-Awake Check — slide within 3 min to confirm you are awake"
        } else {
            buildString {
                append("$badge alarm active")
                if (!sleepNote.isNullOrBlank()) {
                    append(" • $sleepNote")
                }
            }
        }
        return NotificationCompat.Builder(context, CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_guardian_logo)
            .setContentTitle(alarmLabel.ifBlank { "Guardian Alarm" })
            .setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .build()
    }

    fun postPreAlarmReminder(
        context: Context,
        reminder: PlannedAlarmReminder,
        alarmLabel: String,
        alarmType: AlarmType
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val triggerText = formatHm(reminder.triggerEpochMs)
        val lockStartsText = formatHm(AlarmReminderPlanner.lockWindowStartsAtEpochMs(reminder.triggerEpochMs))
        val typeBadge = if (alarmType == AlarmType.IMPORTANT) "Important (Golden)" else "Default"
        val title = "${reminder.offsetHours}h to Alarm • ${alarmLabel.ifBlank { "Guardian Alarm" }}"
        val body = "[$typeBadge] Rings at $triggerText. 20m cancel-lock begins at $lockStartsText."

        val notif = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_guardian_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val notifId = (reminder.dedupKey.hashCode() and 0x3FFFFFFF) + 10_000
        runCatching { nm.notify(notifId, notif) }
    }

    fun postDeepSleepDeferNotification(
        context: Context,
        alarmLabel: String,
        reason: String
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_guardian_logo)
            .setContentTitle("Smart Wake: ${alarmLabel.ifBlank { "Guardian Alarm" }}")
            .setContentText("Deep sleep detected — waiting to exit Stage 3 ($reason)")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { nm.notify(NOTIF_ID_DEEP_SLEEP, notif) }
    }

    fun postSnoozedNotification(
        context: Context,
        alarmLabel: String,
        snoozeUntilEpochMs: Long
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val untilHm = formatHm(snoozeUntilEpochMs)
        val notif = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_guardian_logo)
            .setContentTitle("Snoozed (1-use) — ${alarmLabel.ifBlank { "Guardian Alarm" }}")
            .setContentText("Snoozed — ringing again at $untilHm (10:00 max)")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { nm.notify(NOTIF_ID_SNOOZED, notif) }
    }

    fun postMorningFocusNotification(
        context: Context,
        untilEpochMs: Long
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_guardian_logo)
            .setContentTitle("Morning Focus Lock Active")
            .setContentText("Instagram & YouTube blocked until ${formatHm(untilEpochMs)} (30m post-wakeup)")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { nm.notify(NOTIF_ID_MORNING_LOCK, notif) }
    }

    fun cancelAlarmStatusNotifications(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.cancel(NOTIF_ID_RINGING)
            nm.cancel(NOTIF_ID_DEEP_SLEEP)
            nm.cancel(NOTIF_ID_SNOOZED)
        }
    }

    fun cancelMorningFocusNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIF_ID_MORNING_LOCK) }
    }

    fun formatHm(epochMs: Long): String = runCatching {
        TIME_FMT.format(Instant.ofEpochMilli(epochMs))
    }.getOrDefault("--:--")
}
