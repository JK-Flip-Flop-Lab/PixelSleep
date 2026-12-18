package tw.wj.pixelsleep

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * One, time-limited sleep-focus session. This is NOT a system/device lock.
 * It provides a focused page and optional Android screen pinning. The person
 * using the device can always exit screen pinning with system controls.
 */
object SleepSession {
    const val DURATION_MILLIS = 60_000L
    const val ACTION_END = "tw.wj.pixelsleep.END_SLEEP_SESSION"
    const val NOTIFICATION_ID = 876321
    private const val PREFS = "pixel_sleep_session_v1"
    private const val END_AT = "end_at"
    private const val LAST_DEADLINE = "last_deadline"
    private const val END_REQUEST_CODE = 876322

    fun endAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(END_AT, 0L)

    fun lastDeadline(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(LAST_DEADLINE, 0L)

    fun isActive(context: Context): Boolean = endAt(context) > System.currentTimeMillis()

    /** Start or replace exactly one session. */
    fun start(context: Context) {
        val deadline = System.currentTimeMillis() + DURATION_MILLIS
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(END_AT, deadline).putLong(LAST_DEADLINE, deadline).commit()
        scheduleEnd(context, deadline)
    }

    fun ensureScheduled(context: Context) {
        val deadline = endAt(context)
        if (deadline <= System.currentTimeMillis()) {
            if (deadline != 0L) end(context)
        } else {
            scheduleEnd(context, deadline)
        }
    }

    fun end(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(END_AT).apply()
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(endIntent(context))
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun scheduleEnd(context: Context, deadline: Long) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = endIntent(context)
        try {
            if (ReminderScheduler.canScheduleExactly(context)) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
            }
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
        }
    }

    private fun endIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        END_REQUEST_CODE,
        Intent(context, SleepEndReceiver::class.java).apply { action = ACTION_END },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

class SleepEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SleepSession.ACTION_END) return
        // Only end if this is the current session's deadline; an older alarm
        // should not end a newer session started from the test button.
        if (SleepSession.endAt(context) <= System.currentTimeMillis()) {
            SleepSession.end(context)
        }
    }
}

/** Background launch uses Android's notification API instead of startActivity(). */
object SleepLockNotification {
    private const val CHANNEL_ID = "pixel_sleep_bedtime_focus_voice_v3"

    fun show(context: Context) {
        if (!ReminderNotification.hasPermission(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID, "睡覺時間提醒（Pixel 音效）", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "睡覺時間到時的睡眠專注畫面"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(true)
                vibrationPattern = longArrayOf(0L, 300L, 180L, 320L)
                VoicePlayer.setNotificationSound(context, this)
            }
            manager.createNotificationChannel(channel)
        }

        val launch = PendingIntent.getActivity(
            context, SleepSession.NOTIFICATION_ID,
            Intent(context, SleepLockActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("請乖乖睡覺！")
            .setContentText("時間到了，把手機放下，讓眼睛好好休息。")
            .setContentIntent(launch)
            .setFullScreenIntent(launch, true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_MAX)
            .setOnlyAlertOnce(false)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

        if (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(SleepSession.NOTIFICATION_ID, notification)
        }
    }
}
