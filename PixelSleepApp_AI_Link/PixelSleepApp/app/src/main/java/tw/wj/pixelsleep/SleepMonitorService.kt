package tw.wj.pixelsleep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.time.ZoneId

/** User-started foreground service for the private LAN prototype. */
class SleepMonitorService : Service() {
    companion object {
        private const val CHANNEL = "pixel_sleep_ai_monitor_v1"
        private const val ID = 876323
        private const val STOP = "tw.wj.pixelsleep.STOP_AI_MONITOR"
        internal var running by mutableStateOf(false)
            private set
        internal var status by mutableStateOf("尚未啟動")
            private set

        internal fun start(context: Context) {
            context.startForegroundService(Intent(context, SleepMonitorService::class.java))
        }

        internal fun stop(context: Context) {
            context.stopService(Intent(context, SleepMonitorService::class.java))
            SleepSession.end(context)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var armedAt = 0L
    private val prefs by lazy { getSharedPreferences("pixel_sleep_ai_gate", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            SleepSession.end(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker?.isActive == true) return START_NOT_STICKY
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "AI 睡眠監測", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, ID + 1,
            Intent(this, SleepMonitorService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Pixel Sleep AI 睡眠監測")
            .setContentText("睡覺時間到後才判斷；可隨時停止監測。")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止監測", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, notification)
        }
        armedAt = System.currentTimeMillis()
        running = true
        status = "監測中"
        worker = scope.launch {
            while (isActive) {
                try {
                    checkOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = "連線或資料異常，不觸發鎖定"
                }
                delay(1000)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun checkOnce() {
        val plan = PlanStore(this).load()
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val start = SleepGate.bedtimeStart(now, plan.bedtimeHour, plan.bedtimeMinute, zone)
        val demoPrefs = getSharedPreferences("vision_bridge", MODE_PRIVATE)
        val demoRequest = demoPrefs.getString("demo_request", null)?.takeIf {
            android.os.SystemClock.elapsedRealtime() < demoPrefs.getLong("demo_until", 0L)
        }
        if (demoRequest == null && demoPrefs.contains("demo_request")) demoPrefs.edit().remove("demo_request").remove("demo_until").apply()
        if ((!plan.bedtimeEnabled || !SleepGate.inWindow(now, start)) && demoRequest.isNullOrBlank()) {
            status = if (!plan.bedtimeEnabled) "睡眠排程已關閉" else "等待睡覺時間"
            return
        }
        if (SleepSession.isActive(this)) {
            status = "睡眠鎖定中（不延長倒數）"
            return
        }
        val host = getSharedPreferences("vision_bridge", MODE_PRIVATE).getString("host", "") ?: ""
        if (host.isBlank()) { status = "請先設定 Python 網址"; return }
        val requestStarted = android.os.SystemClock.elapsedRealtime()
        val data = withContext(Dispatchers.IO) { fetch(host) }
        val requestElapsed = android.os.SystemClock.elapsedRealtime() - requestStarted
        val currentHost = getSharedPreferences("vision_bridge", MODE_PRIVATE).getString("host", "") ?: ""
        if (host != currentHost) return
        val current = PlanStore(this).load()
        val t = System.currentTimeMillis()
        val bedtime = SleepGate.bedtimeStart(t, current.bedtimeHour, current.bedtimeMinute, ZoneId.systemDefault())
        val event = data.optString("session", "").takeIf { it.isNotBlank() }?.let {
            val count = data.optLong("count", 0L)
            if (count > 0L) "$it:$count" else ""
        } ?: ""
        val awake = data.opt("awake") as? Boolean
        val serverAge = data.optLong("decision_age_ms", -1L)
        // Conservatively include the entire HTTP round-trip in the age estimate.
        val age = if (serverAge in 0..SleepGate.MAX_AGE_MS) serverAge + requestElapsed else -1L
        if (data.optString("demo_state") == "expired" && data.optString("demo_id") == demoRequest) {
            getSharedPreferences("vision_bridge", MODE_PRIVATE).edit().remove("demo_request").apply()
        }
        if (data.optString("phase") != "success" || awake == null || age !in 0..SleepGate.MAX_AGE_MS) {
            status = "等待有效的新 AI 判斷"
            return
        }
        status = if (awake) "TRUE：等待符合觸發條件的新結果" else "FALSE：不鎖定"
        if (!ReminderNotification.hasPermission(this)) { status = "請先允許通知"; return }
        val isDemo = data.optString("decision_source") == "demo"
        val currentRequest = demoPrefs.getString("demo_request", null)?.takeIf {
            android.os.SystemClock.elapsedRealtime() < demoPrefs.getLong("demo_until", 0L)
        }
        val demoAllowed = isDemo && !currentRequest.isNullOrBlank() &&
            data.optString("demo_id") == currentRequest && event == "$currentRequest:1" &&
            awake == true && !SleepSession.isActive(this) && age in 0..SleepGate.MAX_AGE_MS &&
            event != prefs.getString("used_event", null) && t - age >= armedAt &&
            t - age > SleepSession.lastDeadline(this)
        if (demoAllowed || (!isDemo && SleepGate.shouldStart(t, bedtime, current.bedtimeEnabled,
                SleepSession.isActive(this), awake, age, event, prefs.getString("used_event", null),
                SleepSession.lastDeadline(this), armedAt))) {
            // On the main thread: record the session once, then show the original sleep page.
            prefs.edit().putString("used_event", event).commit()
            if (isDemo) getSharedPreferences("vision_bridge", MODE_PRIVATE).edit().remove("demo_request").commit()
            SleepSession.start(this)
            SleepLockNotification.show(this)
            MainActivity.openSleepIfResumed()
            status = "TRUE：已啟動睡眠鎖定"
        }
    }

    private fun fetch(base: String): JSONObject {
        val uri = URI("$base/status")
        require(uri.scheme == "http" && uri.host != null)
        val c = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            c.connectTimeout = 2500
            c.readTimeout = 2500
            c.instanceFollowRedirects = false
            c.useCaches = false
            check(c.responseCode == 200)
            return JSONObject(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { c.disconnect() }
    }

    override fun onDestroy() {
        scope.cancel()
        running = false
        status = "監測已停止"
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
