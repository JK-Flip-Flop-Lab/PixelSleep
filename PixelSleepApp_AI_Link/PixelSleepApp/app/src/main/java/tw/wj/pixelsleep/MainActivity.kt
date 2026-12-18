package tw.wj.pixelsleep

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime

private val Midnight = Color(0xFF10152E)
private val CardColor = Color(0xF01B2140)
private val SoftWhite = Color(0xFFF7F5FF)
private val HintColor = Color(0xFFAFB7D4)
private val Yellow = Color(0xFFFFD14B)
private val Lavender = Color(0xFFA8A4FF)

class MainActivity : ComponentActivity() {
    companion object {
        private var resumed: java.lang.ref.WeakReference<MainActivity>? = null
        internal fun openSleepIfResumed() {
            resumed?.get()?.let { activity ->
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.startActivity(Intent(activity, SleepLockActivity::class.java))
                }
            }
        }
    }
    private lateinit var store: PlanStore
    private var plan by mutableStateOf(DailyPlan())
    private var permissionRevision by mutableIntStateOf(0)
    private var visionForeground by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PlanStore(this)
        plan = store.load()
        ReminderNotification.createChannel(this)
        ReminderAlarm.createChannel(this)
        ReminderScheduler.sync(this, plan)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Yellow,
                surface = Midnight,
                onSurface = SoftWhite,
                onPrimary = Midnight
            )) {
                val revision = permissionRevision
                val permissionOk = remember(revision) { ReminderNotification.hasPermission(this) }
                val exactOk = remember(revision) { ReminderScheduler.canScheduleExactly(this) }
                val fullScreenOk = remember(revision) { ReminderAlarm.canShowFullScreen(this) }
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) {
                    permissionRevision++
                }
                PixelSleepScreen(
                    plan = plan,
                    visionForeground = visionForeground,
                    notificationAllowed = permissionOk,
                    exactAllowed = exactOk,
                    fullScreenAllowed = fullScreenOk,
                    onPlanChange = { newPlan ->
                        val wasBedtimeEnabled = plan.bedtimeEnabled
                        plan = newPlan
                        store.save(newPlan)
                        if (wasBedtimeEnabled && !newPlan.bedtimeEnabled) SleepSession.end(this)
                        ReminderScheduler.sync(this, newPlan)
                    },
                    onVoice = { clip -> VoicePlayer.play(this, this, clip) },
                    onPreviewSleep = {
                        startActivity(Intent(this, SleepLockActivity::class.java).apply {
                            putExtra(SleepLockActivity.EXTRA_PREVIEW, true)
                        })
                    },
                    onTestSleep = {
                        SleepSession.start(this)
                        SleepLockNotification.show(this)
                        startActivity(Intent(this, SleepLockActivity::class.java))
                    },
                    onPreviewAlarm = {
                        startActivity(Intent(this, ReminderActivity::class.java).apply {
                            putExtra(ReminderActivity.EXTRA_TITLE, "讀書時間")
                            putExtra(ReminderActivity.EXTRA_TIME, "15:00")
                            putExtra(ReminderActivity.EXTRA_MESSAGE, "拿起課本，開始今天的挑戰！")
                        })
                    },
                    onTestAlarm = {
                        ReminderScheduler.scheduleTest(this)
                        Toast.makeText(this, "已安排約 5 秒後測試，請鎖定螢幕等待提醒", Toast.LENGTH_LONG).show()
                    },
                    onAskFullScreen = {
                        if (Build.VERSION.SDK_INT >= 34) {
                            runCatching {
                                startActivity(Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:$packageName")
                                ))
                            }.onFailure {
                                Toast.makeText(this, "請至系統設定開啟 Pixel Sleep 的全螢幕通知權限", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onTestNotification = {
                        ReminderNotification.show(this, 99001, "通知測試成功！", "Pixel Sleep 已經可以在手機上顯示提醒。")
                    },
                    onAskNotification = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onAskExact = {
                        if (Build.VERSION.SDK_INT >= 31) {
                            runCatching {
                                startActivity(Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:$packageName")
                                ))
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visionForeground = true
    }

    override fun onStop() {
        visionForeground = false
        VoicePlayer.stop(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = java.lang.ref.WeakReference(this)
        permissionRevision++
        if (::store.isInitialized) ReminderScheduler.sync(this, store.load())
        if (SleepSession.isActive(this)) {
            startActivity(Intent(this, SleepLockActivity::class.java))
        } else if (SleepSession.endAt(this) != 0L) {
            SleepSession.end(this)
        }
    }
    override fun onPause() {
        if (resumed?.get() === this) resumed = null
        super.onPause()
    }
}

@Composable
private fun PixelSleepScreen(
    plan: DailyPlan,
    visionForeground: Boolean,
    notificationAllowed: Boolean,
    exactAllowed: Boolean,
    fullScreenAllowed: Boolean,
    onPlanChange: (DailyPlan) -> Unit,
    onVoice: (Int) -> Unit,
    onTestNotification: () -> Unit,
    onPreviewAlarm: () -> Unit,
    onTestAlarm: () -> Unit,
    onPreviewSleep: () -> Unit,
    onTestSleep: () -> Unit,
    onAskFullScreen: () -> Unit,
    onAskNotification: () -> Unit,
    onAskExact: () -> Unit
) {
    val context = LocalContext.current
    var editingTask by remember { mutableStateOf<DailyTask?>(null) }
    var addingTask by remember { mutableStateOf(false) }
    val sortedTasks = plan.tasks.sortedWith(compareBy<DailyTask>({ it.hour }, { it.minute }, { it.id }))

    Box(Modifier.fillMaxSize().background(Midnight)) {
        Image(
            painter = painterResource(R.drawable.pixel_emoji_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize()
        )
        Box(Modifier.matchParentSize().background(Color(0xA9081026)))

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Reuse the exact same icon resource used by the installed app launcher.
                Image(
                    painter = painterResource(R.drawable.ic_app),
                    contentDescription = "Pixel Sleep 圖示",
                    modifier = Modifier.size(42.dp),
                    contentScale = ContentScale.Fit
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("PIXEL SLEEP", color = SoftWhite, fontSize = 18.sp,
                        fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, fontFamily = FontFamily.Monospace)
                    Text("終止再滑五分鐘計畫", color = HintColor, fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(28.dp))
            Text("把每一天，安排得剛剛好。", color = SoftWhite, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("設定今日節奏，準時做事、準時休息。", color = HintColor, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))

            SectionLabel("AI", "ESP32-CAM 拍攝狀態")
            Spacer(Modifier.height(10.dp))
            FrostCard { VisionStatusPanel(visionForeground) }
            Spacer(Modifier.height(24.dp))

            SectionLabel("01", "睡覺時間")
            Spacer(Modifier.height(10.dp))
            FrostCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("今晚，早點睡 ☾", color = SoftWhite, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text("睡前 5 分鐘與睡覺時間提醒", color = HintColor, fontSize = 12.sp)
                    }
                    Switch(
                        checked = plan.bedtimeEnabled,
                        onCheckedChange = { onPlanChange(plan.copy(bedtimeEnabled = it)) },
                        colors = pixelSwitchColors()
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    formatTime(plan.bedtimeHour, plan.bedtimeMinute),
                    color = Yellow, fontSize = 49.sp, fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black, letterSpacing = 1.sp
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        TimePickerDialog(context, { _, hour, minute ->
                            onPlanChange(plan.copy(bedtimeHour = hour, bedtimeMinute = minute))
                            onVoice(R.raw.voice_bedtime_saved)
                        }, plan.bedtimeHour, plan.bedtimeMinute, true).show()
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SoftWhite),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF676891)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("調整睡覺時間", fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(25.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) { SectionLabel("02", "每日行程") }
                Button(
                    onClick = { addingTask = true },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 15.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Yellow, contentColor = Midnight)
                ) { Text("＋ 新增行程", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
            }
            Spacer(Modifier.height(10.dp))

            if (sortedTasks.isEmpty()) {
                FrostCard {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("◕‿◕", color = Yellow, fontSize = 35.sp, fontFamily = FontFamily.Monospace)
                            Spacer(Modifier.height(10.dp))
                            Text("還沒有行程", color = SoftWhite, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(5.dp))
                            Text("按「新增行程」建立第一個提醒", color = HintColor, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                sortedTasks.forEachIndexed { index, task ->
                    TaskCard(
                        task = task,
                        onSwitch = { enabled ->
                            onPlanChange(plan.copy(tasks = plan.tasks.map {
                                if (it.id == task.id) it.copy(enabled = enabled) else it
                            }))
                        },
                        onEdit = { editingTask = task },
                        onDelete = { onPlanChange(plan.copy(tasks = plan.tasks.filterNot { it.id == task.id })) }
                    )
                    if (index < sortedTasks.lastIndex) Spacer(Modifier.height(9.dp))
                }
            }

            Spacer(Modifier.height(25.dp))
            SectionLabel("03", "通知狀態")
            Spacer(Modifier.height(10.dp))
            FrostCard {
                if (notificationAllowed) {
                    StatusLine("●", "通知已開啟", "行程與睡眠提醒可以顯示在手機上", Yellow)
                } else {
                    StatusLine("!", "尚未授權通知", "請先開啟通知權限，否則不會跳出提醒", Color(0xFFFFA5AD))
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onAskNotification, modifier = Modifier.fillMaxWidth()) {
                        Text("開啟通知權限")
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (exactAllowed) {
                    StatusLine("✓", "精確提醒已開啟", "系統會盡可能於設定時間提醒", Yellow)
                } else {
                    StatusLine("!", "提醒可能延遲", "Android 需要額外授權精確鬧鐘權限", Color(0xFFFFD891))
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = onAskExact, modifier = Modifier.fillMaxWidth()) {
                        Text("開啟精確提醒")
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (fullScreenAllowed) {
                    StatusLine("✓", "全螢幕提醒已允許", "鎖定螢幕時可顯示鬧鐘頁", Yellow)
                } else {
                    StatusLine("!", "尚未授權全螢幕提醒", "Android 14 以上需開啟特殊應用程式權限", Color(0xFFFFA5AD))
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = onAskFullScreen, modifier = Modifier.fillMaxWidth()) {
                        Text("開啟全螢幕提醒權限")
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = onPreviewAlarm, modifier = Modifier.fillMaxWidth()) {
                    Text("預覽滑動關閉畫面")
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = onTestAlarm, modifier = Modifier.fillMaxWidth()) {
                    Text("5 秒後測試全螢幕行程提醒")
                }
                Spacer(Modifier.height(18.dp))
                Text("睡眠專注頁測試", color = SoftWhite,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onPreviewSleep, modifier = Modifier.fillMaxWidth()) {
                    Text("預覽生氣表情睡眠頁")
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = onTestSleep, modifier = Modifier.fillMaxWidth()) {
                    Text("立即測試睡眠模式（${SleepSession.DURATION_MILLIS / 60_000L} 分鐘）")
                }
                Spacer(Modifier.height(6.dp))
                Text("一般手機需自行同意畫面釘選；系統仍允許使用者解除。",
                    color = HintColor, fontSize = 11.sp)
                if (notificationAllowed) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onTestNotification, modifier = Modifier.fillMaxWidth()) {
                        Text("發送一則一般測試通知")
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("每日重複提醒 · 資料儲存在此手機", modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFB0BAD3), fontSize = 11.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(30.dp))
        }
    }

    if (addingTask || editingTask != null) {
        TaskEditorDialog(
            initial = editingTask,
            onDismiss = { addingTask = false; editingTask = null },
            onSave = { task ->
                val updated = if (editingTask == null) plan.tasks + task
                    else plan.tasks.map { if (it.id == task.id) task else it }
                onPlanChange(plan.copy(tasks = updated))
                onVoice(R.raw.voice_task_saved)
                addingTask = false
                editingTask = null
            }
        )
    }
}

@Composable
private fun FrostCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(CardColor)
            .border(1.dp, Color(0xFF3C4569), RoundedCornerShape(22.dp))
            .padding(18.dp),
        content = content
    )
}

@Composable
private fun SectionLabel(number: String, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(number, color = Yellow, fontFamily = FontFamily.Monospace,
            fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Text(title, color = SoftWhite, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TaskCard(
    task: DailyTask,
    onSwitch: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    FrostCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(54.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF353352)), contentAlignment = Alignment.Center
            ) {
                Text(formatTime(task.hour, task.minute), color = Yellow,
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(task.title, color = if (task.enabled) SoftWhite else HintColor,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(if (task.enabled) "每天提醒" else "提醒已暫停", color = HintColor, fontSize = 11.sp)
            }
            Switch(checked = task.enabled, onCheckedChange = onSwitch, colors = pixelSwitchColors())
        }
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onEdit) { Text("編輯", color = Lavender) }
            TextButton(onClick = onDelete) { Text("刪除", color = Color(0xFFFFA8B7)) }
        }
    }
}

@Composable
private fun StatusLine(mark: String, title: String, subtitle: String, markColor: Color) {
    Row(verticalAlignment = Alignment.Top) {
        Text(mark, color = markColor, fontWeight = FontWeight.Black, fontSize = 19.sp)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = SoftWhite, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, color = HintColor, fontSize = 12.sp)
        }
    }
}

@Composable
private fun pixelSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Midnight,
    checkedTrackColor = Yellow,
    uncheckedThumbColor = HintColor,
    uncheckedTrackColor = Color(0xFF343B5A),
    uncheckedBorderColor = Color(0xFF5A6282)
)

private fun formatTime(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)

@Composable
private fun TaskEditorDialog(
    initial: DailyTask?,
    onDismiss: () -> Unit,
    onSave: (DailyTask) -> Unit
) {
    val context = LocalContext.current
    var title by remember(initial?.id) { mutableStateOf(initial?.title ?: "") }
    var hour by remember(initial?.id) { mutableIntStateOf(initial?.hour ?: 15) }
    var minute by remember(initial?.id) { mutableIntStateOf(initial?.minute ?: 0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增每日行程" else "編輯行程") },
        text = {
            Column {
                Text("行程名稱", color = HintColor, fontSize = 13.sp)
                Spacer(Modifier.height(7.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 40) title = it },
                    placeholder = { Text("例如：讀書、運動") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
                Text("提醒時間", color = HintColor, fontSize = 13.sp)
                Spacer(Modifier.height(9.dp))
                OutlinedButton(
                    onClick = {
                        TimePickerDialog(context, { _, h, m -> hour = h; minute = m },
                            hour, minute, true).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(formatTime(hour, minute), fontFamily = FontFamily.Monospace,
                        fontSize = 19.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                Text("每天在指定時間通知，可隨時關閉。", color = HintColor, fontSize = 11.sp)
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank(),
                onClick = {
                    onSave(DailyTask(
                        id = initial?.id ?: System.currentTimeMillis(),
                        title = title.trim(),
                        hour = hour,
                        minute = minute,
                        enabled = initial?.enabled ?: true
                    ))
                }
            ) { Text("儲存行程") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        containerColor = Midnight,
        titleContentColor = SoftWhite,
        textContentColor = SoftWhite
    )
}
