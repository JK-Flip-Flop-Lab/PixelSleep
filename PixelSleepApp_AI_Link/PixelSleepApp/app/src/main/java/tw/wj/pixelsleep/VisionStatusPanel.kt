package tw.wj.pixelsleep

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

private data class VisionStatus(
    val session: String, val count: Long, val captured: String, val completed: String,
    val description: String, val phase: String, val error: String,
    val autoEnabled: Boolean, val intervalSeconds: Int, val bedtimeMinutes: Int?,
    val demoEnabled: Boolean, val demoState: String, val demoRemaining: Int, val demoId: String
)

private fun normalizeHost(raw: String): String {
    val value = raw.trim()
    val uri = URI(if (value.contains("://")) value else "http://$value")
    require(uri.scheme == "http" && uri.host != null && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null &&
        (uri.path.isNullOrEmpty() || uri.path == "/")) { "請輸入電腦 IP:8766" }
    val port = if (uri.port == -1) 8766 else uri.port
    require(port in 1..65535)
    return URI("http", null, uri.host, port, null, null, null).toString()
}

private suspend fun getVisionStatus(base: String): VisionStatus = withContext(Dispatchers.IO) {
    val connection = URI("$base/status").toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
    try {
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val data = JSONObject(body)
        VisionStatus(data.getString("session"), data.getLong("count"), data.getString("captured_at"), data.getString("completed_at"),
            data.optString("description", ""), data.optString("phase", "idle"),
            data.optString("error", ""), data.optBoolean("auto_enabled", false),
            data.optInt("interval_seconds", 30),
            data.optInt("bedtime_minutes", -2).takeIf { it in -1..1439 },
            data.optBoolean("demo_enabled", false), data.optString("demo_state", "idle"),
            data.optInt("demo_remaining", 0), data.optString("demo_id", ""))
            .also { require(it.session.isNotBlank() && it.count >= 0) }
    } finally {
        connection.disconnect()
    }
}

// Android is the schedule owner. Send one integer, not a vision decision.
private suspend fun postBedtime(base: String, minutes: Int): Int = withContext(Dispatchers.IO) {
    require(minutes in -1..1439)
    val c = URI("$base/bedtime").toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
    try {
        c.connectTimeout = 2500
        c.readTimeout = 2500
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        val body = minutes.toString().toByteArray(Charsets.UTF_8)
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
        val echoed = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim().toInt()
        check(echoed == minutes)
        echoed
    } finally { c.disconnect() }
}

private suspend fun postDemo(base: String, id: String) = withContext(Dispatchers.IO) {
    val c = URI("$base/demo/true").toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
    try {
        c.connectTimeout = 3000
        c.readTimeout = 3000
        c.instanceFollowRedirects = false
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        val body = id.toByteArray(Charsets.US_ASCII)
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        check(c.responseCode == 202) { "HTTP ${c.responseCode}" }
        check(c.inputStream.bufferedReader().use { it.readText() } == id)
    } finally { c.disconnect() }
}

private fun bedtimeLabel(minutes: Int): String = if (minutes == -1) "已關閉" else
    "%02d:%02d（int=%d）".format(minutes / 60, minutes % 60, minutes)

@Composable
internal fun VisionStatusPanel(foreground: Boolean) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("vision_bridge", Context.MODE_PRIVATE) }
    var active by remember { mutableStateOf(preferences.getString("host", "http://192.168.1.100:8766") ?: "http://192.168.1.100:8766") }
    var address by remember { mutableStateOf(active) }
    var revision by remember { mutableStateOf(0) }
    var connected by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<VisionStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf("") }
    val demoScope = rememberCoroutineScope()
    var demoSending by remember { mutableStateOf(false) }
    var demoMessage by remember { mutableStateOf("") }
    var bedtimeSync by remember { mutableStateOf("等待同步") }

    LaunchedEffect(active, revision, foreground) {
        connected = false
        bedtimeSync = "等待同步"
        if (!foreground) return@LaunchedEffect
        error = ""
        while (true) {
            try {
                val snapshot = getVisionStatus(active)
                last = snapshot
                connected = true
                error = ""
                // Read the saved plan each pass: time picker and enable switch are already persisted.
                // A single sequential worker prevents overlapping writes when changing time rapidly.
                val plan = PlanStore(context).load()
                val desired = if (plan.bedtimeEnabled) plan.bedtimeHour * 60 + plan.bedtimeMinute else -1
                try {
                    if (snapshot.bedtimeMinutes != desired) postBedtime(active, desired)
                    bedtimeSync = "Python 已同步：${bedtimeLabel(desired)}"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    bedtimeSync = "時間同步失敗，將自動重試"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connected = false
                error = "請確認 Python 視窗、電腦 IP、Wi-Fi 網路。"
                bedtimeSync = "尚未連線，等待時間同步"
            }
            delay(1000)
        }
    }

    val status = last
    val text = when {
        !connected && error.isNotEmpty() -> "尚未連線"
        !connected -> "正在連線…"
        status?.demoState == "pending" -> "DEMO 測試等待中"
        status?.demoState == "active" -> "DEMO 模擬 TRUE"
        status?.phase == "capturing" -> "正在拍攝…"
        status?.phase == "recognizing" -> "AI 辨識中…"
        status?.phase == "error" -> "拍攝或辨識失敗"
        status != null && status.count > 0 -> "已拍攝成功"
        else -> "已連線，等待拍攝"
    }
    Text(text, color = when { connected && status?.phase == "error" -> Color(0xFFFFA5AD); text == "已拍攝成功" -> Color(0xFF90E6A7); else -> Color(0xFFFFD14B) }, fontWeight = FontWeight.Bold, fontSize = 20.sp)
    Spacer(Modifier.height(6.dp))
    Text("本次 Python 啟動後成功次數：${status?.count ?: 0}", color = Color(0xFFF7F5FF), fontSize = 13.sp)
    if (connected && status != null) {
        Text(if (status.autoEnabled) "自動拍攝：每 ${status.intervalSeconds} 秒" else "自動拍攝已停止／手動模式", color = Color(0xFFAFB7D4), fontSize = 12.sp)
        if (status.phase == "error" && status.error.isNotBlank()) Text(status.error, color = Color(0xFFFFA5AD), fontSize = 12.sp)
    }
    if (status != null && status.count > 0) {
        Text("最後拍攝：${status.captured}｜AI 完成：${status.completed}", color = Color(0xFFAFB7D4), fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Text("最近一次 AI 視覺回報", color = Color(0xFFFFD14B), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(status.description.ifBlank { "尚未收到辨識文字（請更新 Python）" }, color = Color(0xFFF7F5FF), fontSize = 16.sp)
        if (!connected || status.phase in listOf("capturing", "recognizing", "error")) Text("以上是上次成功收到的紀錄", color = Color(0xFFAFB7D4), fontSize = 12.sp)
    }
    if (error.isNotEmpty()) Text(error, color = Color(0xFFFFA5AD), fontSize = 12.sp)
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(value = address, onValueChange = { address = it; inputError = "" },
        label = { Text("Python 電腦 IP / URL") }, singleLine = true,
        isError = inputError.isNotEmpty(), modifier = Modifier.fillMaxWidth())
    if (inputError.isNotEmpty()) Text(inputError, color = Color(0xFFFFA5AD), fontSize = 12.sp)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = {
        try {
            val host = normalizeHost(address)
            if (active != host) last = null
            active = host
            address = host
            preferences.edit().putString("host", host).apply()
            connected = false
            error = ""
            inputError = ""
            revision++
        } catch (_: Exception) {
            inputError = "請輸入有效的 HTTP 電腦 IP 或 URL，例如 192.168.1.20:8766"
        }
    }, modifier = Modifier.fillMaxWidth()) { Text("儲存並重新連線") }
    Text("睡覺時間同步：$bedtimeSync", color = Color(0xFFFFD14B), fontSize = 12.sp)
    Text("每秒同步最近一次回報；不會額外呼叫 AI。", color = Color(0xFFAFB7D4), fontSize = 11.sp)
    Spacer(Modifier.height(10.dp))
    Text("AI 睡眠監測：${SleepMonitorService.status}", color = Color(0xFFFFD14B), fontSize = 13.sp)
    OutlinedButton(onClick = {
        if (SleepMonitorService.running) SleepMonitorService.stop(context)
        else if (!ReminderNotification.hasPermission(context)) {
            android.widget.Toast.makeText(context, "請先開啟通知權限", android.widget.Toast.LENGTH_LONG).show()
        } else {
            runCatching {
                val host = normalizeHost(address)
                preferences.edit().putString("host", host).apply()
                active = host
                address = host
                revision++
                SleepMonitorService.start(context)
            }.onFailure {
                android.widget.Toast.makeText(context, "無法啟動監測：${it.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }, modifier = Modifier.fillMaxWidth()) {
        Text(if (SleepMonitorService.running) "停止 AI 睡眠監測" else "啟動 AI 睡眠監測")
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = {
        demoSending = true
        val host = active
        val id = UUID.randomUUID().toString().replace("-", "")
        preferences.edit().putString("host", host).putString("demo_request", id)
            .putLong("demo_until", android.os.SystemClock.elapsedRealtime() + 100_000L).commit()
        demoScope.launch {
            try {
                if (!SleepMonitorService.running) SleepMonitorService.start(context)
                postDemo(host, id)
                demoMessage = "測試已送出，30 秒後由電腦發送 TRUE"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                demoMessage = "測試未確認：${e.message}，請查看電腦測試紀錄"
            } finally { demoSending = false }
        }
    }, enabled = connected && status?.demoEnabled == true && !demoSending &&
        status?.demoState !in listOf("pending", "active") &&
        !SleepSession.isActive(context) && ReminderNotification.hasPermission(context),
        modifier = Modifier.fillMaxWidth()) { Text("30 秒後模擬 TRUE（整合測試）") }
    Text(when (status?.demoState) {
        "pending" -> "測試倒數：${status?.demoRemaining ?: 0} 秒"
        "active" -> "DEMO TRUE 已發送（非 AI 辨識）"
        "expired" -> "測試已結束，正常監測恢復"
        else -> if (status?.demoEnabled == true) demoMessage else "需在電腦開啟 DEMO 測試模式"
    }, color = Color(0xFFFFD14B), fontSize = 12.sp)
    Text("睡覺時間起八小時內，新 TRUE 觸發 ${SleepSession.DURATION_MILLIS / 60_000L} 分鐘專注；可停止監測。",
        color = Color(0xFFAFB7D4), fontSize = 11.sp)

}
