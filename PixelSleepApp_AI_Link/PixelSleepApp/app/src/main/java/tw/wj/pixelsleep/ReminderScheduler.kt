package tw.wj.pixelsleep

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.time.LocalDateTime
import java.time.ZoneId

object ReminderScheduler {
    const val ACTION_REMINDER = "tw.wj.pixelsleep.REMINDER"
    const val EXTRA_KEY = "reminder_key"
    const val BED_PRE = "sleep_before"
    const val BED_NOW = "sleep_time"
    const val TASK_PREFIX = "task_"
    const val TEST_KEY = "pixel_sleep_test_alarm_one_shot"
    private const val KEY_IDS = "scheduled_reminder_keys"
    private const val PREF_NAME = "scheduled_keys"

    fun canScheduleExactly(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = context.getSystemService(AlarmManager::class.java)
        return manager.canScheduleExactAlarms()
    }

    fun sync(context: Context, plan: DailyPlan) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val oldKeys = prefs.getStringSet(KEY_IDS, emptySet())?.toSet().orEmpty()
        val keys = buildSet {
            plan.tasks.filter { it.enabled }.forEach { add(TASK_PREFIX + it.id) }
            if (plan.bedtimeEnabled) {
                add(BED_PRE)
                add(BED_NOW)
            }
        }
        // Cancel old schedule and update every new alarm when a setting changes.
        (oldKeys + keys).forEach { cancel(context, it) }
        keys.forEach { scheduleNext(context, it, plan) }
        prefs.edit().putStringSet(KEY_IDS, keys).apply()
    }

    /** End-to-end test: actual AlarmManager -> receiver -> full-screen notification. */
    fun scheduleTest(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val intent = pendingIntent(context, TEST_KEY)
        val whenMillis = System.currentTimeMillis() + 5_000L
        try {
            if (canScheduleExactly(context)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
        }
    }

    fun scheduleNext(context: Context, key: String, plan: DailyPlan) {
        val time: Pair<Int,Int> = when {
            key == BED_NOW && plan.bedtimeEnabled -> plan.bedtimeHour to plan.bedtimeMinute
            key == BED_PRE && plan.bedtimeEnabled -> {
                val total = (plan.bedtimeHour * 60 + plan.bedtimeMinute - 5 + 1440) % 1440
                total / 60 to total % 60
            }
            key.startsWith(TASK_PREFIX) -> {
                val id = key.removePrefix(TASK_PREFIX).toLongOrNull()
                val task = plan.tasks.firstOrNull { it.id == id && it.enabled } ?: return
                task.hour to task.minute
            }
            else -> return
        }

        val now = LocalDateTime.now()
        var occurrence = now.toLocalDate().atTime(time.first, time.second)
        if (!occurrence.isAfter(now)) occurrence = occurrence.plusDays(1)
        val millis = occurrence.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = pendingIntent(context, key)
        try {
            if (canScheduleExactly(context)) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
            } else {
                // Without the user's special exact-alarm permission this is approximate.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
            }
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
        }
    }

    private fun cancel(context: Context, key: String) {
        val manager = context.getSystemService(AlarmManager::class.java)
        manager.cancel(pendingIntent(context, key))
    }

    private fun pendingIntent(context: Context, key: String): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_REMINDER
            putExtra(EXTRA_KEY, key)
        }
        return PendingIntent.getBroadcast(
            context, key.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

object ReminderNotification {
    private const val CHANNEL_ID = "pixel_sleep_daily_reminders_voice_v3"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "行程與睡眠提醒（Pixel 音效）", NotificationManager.IMPORTANCE_HIGH)
        channel.description = "每日行程、睡前五分鐘與睡覺時間通知"
        VoicePlayer.setNotificationSound(context, channel)
        manager.createNotificationChannel(channel)
    }

    fun hasPermission(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }

    fun show(context: Context, id: Int, title: String, message: String) {
        if (!hasPermission(context)) return
        createChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(open)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
    }
}
