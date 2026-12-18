package tw.wj.pixelsleep

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderScheduler.ACTION_REMINDER) return
        val key = intent.getStringExtra(ReminderScheduler.EXTRA_KEY) ?: return

        if (key == ReminderScheduler.TEST_KEY) {
            ReminderAlarm.show(
                context, key.hashCode(), "測試行程",
                LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                "測試成功！向右滑動就能關閉這則提醒。"
            )
            return  // One-shot test; don't schedule again tomorrow.
        }

        val plan = PlanStore(context).load()
        when {
            key == ReminderScheduler.BED_PRE && plan.bedtimeEnabled ->
                ReminderAlarm.show(
                    context, key.hashCode(), "睡前五分鐘",
                    "%02d:%02d".format(
                        (plan.bedtimeHour * 60 + plan.bedtimeMinute - 5 + 1440) % 1440 / 60,
                        (plan.bedtimeHour * 60 + plan.bedtimeMinute - 5 + 1440) % 60
                    ),
                    "再過五分鐘就要休息了，記得準備睡覺。",
                    isBedtime = true
                )
            key == ReminderScheduler.BED_NOW && plan.bedtimeEnabled -> {
                // The pre-bed reminder is no longer needed at bedtime.
                ReminderAlarm.dismiss(context, ReminderScheduler.BED_PRE.hashCode())
                // Bedtime is only a time gate. A fresh TRUE from the monitor starts a session.
            }
            key.startsWith(ReminderScheduler.TASK_PREFIX) -> {
                val id = key.removePrefix(ReminderScheduler.TASK_PREFIX).toLongOrNull()
                val task = plan.tasks.firstOrNull { it.id == id && it.enabled } ?: return
                if (!SleepSession.isActive(context)) {
                    ReminderAlarm.show(
                        context, key.hashCode(), task.title,
                        "%02d:%02d".format(task.hour, task.minute),
                        "該開始「${task.title}」囉！"
                    )
                }
            }
            else -> return
        }
        ReminderScheduler.scheduleNext(context, key, plan)
    }
}
