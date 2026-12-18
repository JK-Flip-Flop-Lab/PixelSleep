package tw.wj.pixelsleep

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class DailyTask(
    val id: Long,
    val title: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean = true
)

data class DailyPlan(
    val tasks: List<DailyTask> = emptyList(),
    val bedtimeHour: Int = 23,
    val bedtimeMinute: Int = 0,
    val bedtimeEnabled: Boolean = true
)

class PlanStore(context: Context) {
    private val preferences = context.getSharedPreferences("pixel_sleep_preferences", Context.MODE_PRIVATE)

    fun load(): DailyPlan = runCatching {
        val raw = preferences.getString("plan_v1", null) ?: return@runCatching DailyPlan()
        val data = JSONObject(raw)
        val items = data.optJSONArray("tasks") ?: JSONArray()
        val tasks = buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                add(DailyTask(
                    id = item.getLong("id"),
                    title = item.getString("title"),
                    hour = item.getInt("hour").coerceIn(0,23),
                    minute = item.getInt("minute").coerceIn(0,59),
                    enabled = item.optBoolean("enabled", true)
                ))
            }
        }
        DailyPlan(
            tasks = tasks,
            bedtimeHour = data.optInt("bedtimeHour", 23).coerceIn(0,23),
            bedtimeMinute = data.optInt("bedtimeMinute", 0).coerceIn(0,59),
            bedtimeEnabled = data.optBoolean("bedtimeEnabled", true)
        )
    }.getOrDefault(DailyPlan())

    fun save(plan: DailyPlan) {
        val tasks = JSONArray()
        plan.tasks.forEach { task ->
            tasks.put(JSONObject().apply {
                put("id", task.id)
                put("title", task.title)
                put("hour", task.hour)
                put("minute", task.minute)
                put("enabled", task.enabled)
            })
        }
        val data = JSONObject().apply {
            put("tasks", tasks)
            put("bedtimeHour", plan.bedtimeHour)
            put("bedtimeMinute", plan.bedtimeMinute)
            put("bedtimeEnabled", plan.bedtimeEnabled)
        }
        preferences.edit().putString("plan_v1", data.toString()).apply()
    }
}
