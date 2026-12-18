package tw.wj.pixelsleep

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> {
                ReminderScheduler.sync(context, PlanStore(context).load())
                SleepSession.ensureScheduled(context)
            }
        }
    }
}
