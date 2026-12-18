package tw.wj.pixelsleep

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

private val Night = Color(0xFF0B1025)
private val GridLine = Color(0xFF1B2450)
private val Yellow = Color(0xFFFFCE36)
private val FaceOrange = Color(0xFFF7A400)
private val Light = Color(0xFFF7F4EB)
private val Soft = Color(0xFFD0C9B5)
private val CardDark = Color(0xF016171C)
private val CardBorder = Color(0xFF66706D)
private val AccentFrame = Color(0xFF3E5FA6)
private val SliderBlue = Color(0xF0192751)
private val SliderBorder = Color(0xFF2F67E8)
private val Pink = Color(0xFFFF489A)
private val PinkBorder = Color(0xFFFFB2D7)
private val TextMuted = Color(0xFFC8BEA1)
private val BodyText = Color(0xFFD5CFBF)
private val FaceFeature = Color(0xFF231E2E)
private val FaceBlush = Color(0xFFFF79B0)
private val FaceMouth = Color(0xFFFF96B8)

private data class ReminderViewData(
    val title: String,
    val time: String,
    val message: String,
    val notificationId: Int
)

private enum class PixelFaceStyle {
    HAPPY_OPEN,
    O_MOUTH,
    SOFT_SMILE
}

class ReminderActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TITLE = "reminder_title"
        const val EXTRA_TIME = "reminder_time"
        const val EXTRA_MESSAGE = "reminder_message"
        const val EXTRA_NOTIFICATION_ID = "reminder_notification_id"
        const val EXTRA_IS_BEDTIME = "reminder_is_bedtime"
        const val EXTRA_VOICE_EVENT = "reminder_voice_event"
        const val EXTRA_VOICE_POSTED_AT = "reminder_voice_posted_at"
    }

    private var reminder by mutableStateOf(ReminderViewData("行程提醒", "15:00", "該開始今天的行程囉！", -1))
    private var faceStyle by mutableStateOf(PixelFaceStyle.HAPPY_OPEN)
    private var vibrator: Vibrator? = null
    private val screenVoice by lazy { ScreenVoice(this) }
    private var voiceVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateReminder(intent)
        volumeControlStream = android.media.AudioManager.STREAM_ALARM

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                BackHandler(enabled = true) { }
                AlarmScreen(reminder = reminder, faceStyle = faceStyle, onDismiss = { finishReminder() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stopVibration()
        updateReminder(intent)
        if (voiceVisible) {
            startVibration()
            playReminderVoice()
        }
    }

    private fun updateReminder(intent: Intent?) {
        reminder = ReminderViewData(
            title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "行程提醒",
            time = intent?.getStringExtra(EXTRA_TIME)?.takeIf { it.isNotBlank() }
                ?: LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
            message = intent?.getStringExtra(EXTRA_MESSAGE) ?: "該開始今天的行程囉！",
            notificationId = intent?.getIntExtra(EXTRA_NOTIFICATION_ID, -1) ?: -1
        )
        faceStyle = PixelFaceStyle.entries[Random.nextInt(PixelFaceStyle.entries.size)]
    }

    private fun playReminderVoice() {
        val preBed = intent.getBooleanExtra(EXTRA_IS_BEDTIME, false)
        screenVoice.playLoop(
            clip = if (preBed) R.raw.voice_prebed else R.raw.voice_task_due,
            postedAt = intent.getLongExtra(EXTRA_VOICE_POSTED_AT, 0L),
            canPlay = { voiceVisible && !isFinishing && !isDestroyed }
        )
    }

    override fun onResume() {
        super.onResume()
        voiceVisible = true
        startVibration()
        playReminderVoice()
    }

    override fun onPause() {
        voiceVisible = false
        screenVoice.stop()
        stopVibration()
        // A five-minute pre-bed reminder must not reappear underneath the
        // sleep-focus page after the five-minute session has ended.
        if (reminder.title == "睡前五分鐘" && SleepSession.isActive(this)) finish()
        super.onPause()
    }

    override fun onDestroy() {
        screenVoice.stop()
        stopVibration()
        super.onDestroy()
    }

    private fun startVibration() {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        vibrator = v
        if (v.hasVibrator()) {
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 280L, 360L, 280L, 1150L), 0))
        }
    }

    private fun stopVibration() {
        vibrator?.cancel()
    }

    private fun finishReminder() {
        screenVoice.stop()
        stopVibration()
        if (reminder.notificationId != -1) {
            ReminderAlarm.dismiss(this, reminder.notificationId)
        }
        finish()
    }
}

@Composable
private fun AlarmScreen(reminder: ReminderViewData, faceStyle: PixelFaceStyle, onDismiss: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().background(Night)) {
        PixelGridBackground()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = "PIXEL SLEEP  •  REMINDER",
                color = Light,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "叮咚！你的行程時間到了",
                color = TextMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(20.dp))
            PixelEmojiFace(
                style = faceStyle,
                modifier = Modifier.size(196.dp),
                customSoftSmile = true // Only alter the central SOFT_SMILE; background is untouched.
            )
            Spacer(Modifier.height(22.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(CardDark)
                    .border(2.dp, CardBorder, RoundedCornerShape(26.dp))
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "行程時間",
                    color = TextMuted,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.2.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = reminder.time,
                    color = Yellow,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 47.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = reminder.title,
                    color = Light,
                    fontWeight = FontWeight.Bold,
                    fontSize = 25.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = reminder.message,
                    color = BodyText,
                    fontSize = 13.sp,
                    maxLines = 3,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = "準備好了就出發吧",
                color = Soft,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(8.dp))
            SlideToDismiss(onDismiss = onDismiss)
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun PixelGridBackground() {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(Night)
            val step = 38.dp.toPx()
            var x = 0f
            while (x <= size.width) {
                drawLine(GridLine, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = 1.2f)
                x += step
            }
            var y = 0f
            while (y <= size.height) {
                drawLine(GridLine, start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = 1.2f)
                y += step
            }
        }

        PixelEmojiFace(
            style = PixelFaceStyle.HAPPY_OPEN,
            modifier = Modifier
                .size(112.dp)
                .align(Alignment.TopStart)
                .offset(x = (-22).dp, y = 72.dp)
                .alpha(0.24f)
        )
        PixelEmojiFace(
            style = PixelFaceStyle.SOFT_SMILE,
            modifier = Modifier
                .size(104.dp)
                .align(Alignment.CenterEnd)
                .offset(x = 26.dp, y = (-12).dp)
                .alpha(0.18f)
        )
        PixelEmojiFace(
            style = PixelFaceStyle.O_MOUTH,
            modifier = Modifier
                .size(106.dp)
                .align(Alignment.BottomStart)
                .offset(x = (-14).dp, y = (-82).dp)
                .alpha(0.2f)
        )
        PixelEmojiFace(
            style = PixelFaceStyle.SOFT_SMILE,
            modifier = Modifier
                .size(106.dp)
                .align(Alignment.BottomEnd)
                .offset(x = 16.dp, y = (-44).dp)
                .alpha(0.17f)
        )
    }
}

@Composable
private fun PixelEmojiFace(
    style: PixelFaceStyle,
    modifier: Modifier = Modifier,
    customSoftSmile: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "pixel-face-animation")
    val bob by transition.animateFloat(
        initialValue = -5f,
        targetValue = 5f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pixel-bounce"
    )
    val blink by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 2700
                0f at 0
                0f at 1920
                1f at 1990
                1f at 2130
                0f at 2220
                0f at 2700
            },
            repeatMode = RepeatMode.Restart
        ),
        label = "pixel-blink"
    )

    Canvas(modifier = modifier.offset(y = bob.dp)) {
        val unit = size.minDimension / 22f
        val left = (size.width - unit * 22f) / 2
        val top = (size.height - unit * 22f) / 2
        fun pixel(x: Int, y: Int, color: Color) {
            drawRect(color, Offset(left + unit * x, top + unit * y), Size(unit + 0.12f, unit + 0.12f))
        }

        for (y in 1..20) for (x in 1..20) {
            val distance = sqrt((x - 10.5f) * (x - 10.5f) + (y - 10.5f) * (y - 10.5f))
            when {
                distance <= 9.35f && distance > 8.1f -> pixel(x, y, FaceOrange)
                distance <= 8.1f -> pixel(x, y, Yellow)
            }
        }

        when (style) {
            PixelFaceStyle.HAPPY_OPEN -> {
                if (blink < .5f) {
                    listOf(
                        5 to 8, 6 to 7, 7 to 7, 8 to 8,
                        13 to 8, 14 to 7, 15 to 7, 16 to 8
                    ).forEach { (x, y) -> pixel(x, y, FaceFeature) }
                } else {
                    (5..8).forEach { pixel(it, 9, FaceFeature) }
                    (13..16).forEach { pixel(it, 9, FaceFeature) }
                }
                for (y in 11..12) for (x in 4..6) pixel(x, y, FaceBlush)
                for (y in 11..12) for (x in 15..17) pixel(x, y, FaceBlush)
                for (x in 8..13) pixel(x, 12, FaceFeature)
                for (x in 8..13) pixel(x, 13, FaceFeature)
                for (x in 9..12) pixel(x, 14, FaceFeature)
                for (x in 9..12) pixel(x, 13, FaceMouth)
                for (x in 10..11) pixel(x, 14, FaceMouth)
            }

            PixelFaceStyle.O_MOUTH -> {
                if (blink < .5f) {
                    listOf(
                        5 to 8, 6 to 7, 7 to 7, 8 to 8,
                        13 to 8, 14 to 7, 15 to 7, 16 to 8
                    ).forEach { (x, y) -> pixel(x, y, FaceFeature) }
                } else {
                    (5..8).forEach { pixel(it, 9, FaceFeature) }
                    (13..16).forEach { pixel(it, 9, FaceFeature) }
                }
                for (y in 11..12) for (x in 4..6) pixel(x, y, FaceBlush)
                for (y in 11..12) for (x in 15..17) pixel(x, y, FaceBlush)
                listOf(
                    10 to 12, 11 to 12,
                    9 to 13, 12 to 13,
                    10 to 14, 11 to 14
                ).forEach { (x, y) -> pixel(x, y, FaceFeature) }
                listOf(10 to 13, 11 to 13).forEach { (x, y) -> pixel(x, y, FaceMouth) }
            }

            PixelFaceStyle.SOFT_SMILE -> {
                if (customSoftSmile) {
                    // Same warm, filled pixel-face design as before; only this expression's
                    // eyes and smile are adjusted toward the user's reference sketch.
                    if (blink < .5f) {
                        for (y in 7..9) for (x in 6..7) pixel(x, y, FaceFeature)
                        for (y in 7..9) for (x in 14..15) pixel(x, y, FaceFeature)
                    } else {
                        (6..7).forEach { pixel(it, 9, FaceFeature) }
                        (14..15).forEach { pixel(it, 9, FaceFeature) }
                    }
                    for (y in 11..12) for (x in 4..6) pixel(x, y, FaceBlush)
                    for (y in 11..12) for (x in 15..17) pixel(x, y, FaceBlush)
                    // A compact open smile rather than a literal traced outline.
                    for (x in 8..13) pixel(x, 12, FaceFeature)
                    for (x in 9..12) pixel(x, 13, FaceFeature)
                    for (x in 10..11) pixel(x, 14, FaceFeature)
                    for (x in 10..11) pixel(x, 13, FaceMouth)
                } else {
                    // Keep the existing background emoji exactly as it was in V3.
                    if (blink < .5f) {
                        listOf(6 to 8, 7 to 7, 14 to 7, 15 to 8)
                            .forEach { (x, y) -> pixel(x, y, FaceFeature) }
                    } else {
                        (6..8).forEach { pixel(it, 8, FaceFeature) }
                        (13..15).forEach { pixel(it, 8, FaceFeature) }
                    }
                    for (y in 11..12) for (x in 4..6) pixel(x, y, FaceBlush)
                    for (y in 11..12) for (x in 15..17) pixel(x, y, FaceBlush)
                    (8..13).forEach { pixel(it, 13, FaceFeature) }
                    (9..12).forEach { pixel(it, 14, FaceFeature) }
                }
            }
        }
    }
}

@Composable
private fun SlideToDismiss(onDismiss: () -> Unit) {
    val knobSize = 58.dp
    val knobPx = with(LocalDensity.current) { knobSize.toPx() }
    var widthPx by remember { mutableFloatStateOf(0f) }
    var distancePx by remember { mutableFloatStateOf(0f) }
    val maxDistance = (widthPx - knobPx - 12f).coerceAtLeast(0f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .clip(RoundedCornerShape(40.dp))
            .background(SliderBlue)
            .border(3.dp, SliderBorder, RoundedCornerShape(40.dp))
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(widthPx) {
                detectDragGestures(
                    onDragEnd = {
                        if (maxDistance > 0 && distancePx >= maxDistance * .82f) {
                            onDismiss()
                        } else {
                            distancePx = 0f
                        }
                    },
                    onDragCancel = { distancePx = 0f },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        distancePx = (distancePx + dragAmount.x).coerceIn(0f, maxDistance)
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = if (distancePx >= maxDistance * .65f && maxDistance > 0) "放開即可關閉" else "向右滑動關閉",
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 76.dp, end = 18.dp),
            textAlign = TextAlign.Center,
            color = Light,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp
        )
        Box(
            modifier = Modifier
                .padding(start = 7.dp)
                .offset { IntOffset(distancePx.roundToInt(), 0) }
                .size(knobSize)
                .clip(CircleShape)
                .background(Pink)
                .border(3.dp, PinkBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = ">",
                color = Light,
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.offset(y = (-1).dp)
            )
        }
    }
}
