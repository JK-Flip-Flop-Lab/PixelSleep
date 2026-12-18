package tw.wj.pixelsleep

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Real scheduled alarms are presented by a high-importance notification.
 * Never start an Activity directly from a background BroadcastReceiver:
 * Android restricts background activity launches.
 */
object ReminderAlarm {
    private const val CHANNEL_ID = "pixel_sleep_full_screen_alarm_voice_v4"

    fun canShowFullScreen(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "行程鬧鐘（Pixel 音效）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "行程時間到達時的鬧鐘式提醒、震動與全螢幕通知"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 330L, 220L, 330L, 800L)
            VoicePlayer.setNotificationSound(context, this)
        }
        manager.createNotificationChannel(channel)
    }

    /** Triggers a system-managed full-screen intent when Android allows it.
     * On an unlocked device the OS can display a heads-up notification instead.
     */
    fun show(context: Context, notificationId: Int, title: String, time: String, message: String, isBedtime: Boolean = false) {
        if (!ReminderNotification.hasPermission(context)) return
        createChannel(context)

        val activityIntent = Intent(context, ReminderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(ReminderActivity.EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(ReminderActivity.EXTRA_TITLE, title)
            putExtra(ReminderActivity.EXTRA_TIME, time)
            putExtra(ReminderActivity.EXTRA_MESSAGE, message)
            putExtra(ReminderActivity.EXTRA_IS_BEDTIME, isBedtime)
            putExtra(ReminderActivity.EXTRA_VOICE_EVENT, java.util.UUID.randomUUID().toString())
            putExtra(ReminderActivity.EXTRA_VOICE_POSTED_AT, System.currentTimeMillis())
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("⏰ $title")
            .setContentText("$time · $message")
            .setStyle(Notification.BigTextStyle().bigText("$time · $message"))
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setAutoCancel(false)
            .setOngoing(true)
            // Each show() is a new scheduled reminder, even when the notification ID repeats.
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_MAX)
            .build()

        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(notificationId, notification)
        }
    }

    fun dismiss(context: Context, notificationId: Int) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationId)
    }
}
