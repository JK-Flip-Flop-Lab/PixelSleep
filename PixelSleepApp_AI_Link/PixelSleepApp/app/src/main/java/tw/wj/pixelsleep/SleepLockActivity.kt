package tw.wj.pixelsleep

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val Base = Color(0xFF171218)
private val Grid = Color(0xFF30242D)
private val Ink = Color(0xFF241D24)
private val Brick = Color(0xFFC46652)
private val Blush = Color(0xFFF07A77)
private val Cream = Color(0xFFF4E4C3)
private val Orange = Color(0xFFFFCB38)
private val Mango = Color(0xFFF0A10B)

class SleepLockActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PREVIEW = "sleep_preview_only"
    }

    private var preview by mutableStateOf(false)
    private val screenVoice by lazy { ScreenVoice(this) }
    private var voiceVisible = false
    private val handler = Handler(Looper.getMainLooper())
    private var pinRequested by mutableStateOf(false)
    private val deadlineChecker = object : Runnable {
        override fun run() {
            if (preview) return
            if (SleepSession.isActive(this@SleepLockActivity)) {
                val delayMs = (SleepSession.endAt(this@SleepLockActivity) -
                    System.currentTimeMillis()).coerceIn(100L, 1000L)
                handler.postDelayed(this, delayMs)
            } else {
                endAndClose()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        if (!preview && !SleepSession.isActive(this)) {
            SleepSession.ensureScheduled(this)
            finish()
            return
        }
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
        volumeControlStream = android.media.AudioManager.STREAM_ALARM
        window.statusBarColor = android.graphics.Color.rgb(23, 18, 24)
        window.navigationBarColor = android.graphics.Color.rgb(23, 18, 24)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                BackHandler(enabled = true) {
                    // Do not use Back to dismiss an active bedtime page. The
                    // operating system's emergency exits remain available.
                    if (preview) finish()
                }
                SleepPage(
                    preview = preview,
                    pinning = pinRequested,
                    canRequestPin = !preview && !isCurrentlyPinned(),
                    onPin = { requestPinningWithSystemConsent() },
                    onClosePreview = { finish() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        voiceVisible = true
        startVisibleSession()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        preview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        screenVoice.stop()
        handler.removeCallbacks(deadlineChecker)
        if (voiceVisible) startVisibleSession()
    }

    private fun startVisibleSession() {
        if (!preview) {
            if (!SleepSession.isActive(this)) {
                endAndClose()
                return
            }
            // Dedicated, managed devices may allow true lock task mode. A
            // personal device requires Android's explicit screen-pinning flow.
            val dpm = getSystemService(DevicePolicyManager::class.java)
            val keyguard = getSystemService(KeyguardManager::class.java)
            if (dpm.isLockTaskPermitted(packageName) &&
                !keyguard.isKeyguardLocked && !isCurrentlyPinned()) {
                runCatching { startLockTask() }.onSuccess { pinRequested = true }
            }
            handler.removeCallbacks(deadlineChecker)
            handler.post(deadlineChecker)
        }
        val deadline = SleepSession.endAt(this)
        screenVoice.playLoop(
            clip = R.raw.voice_sleep_lock,
            postedAt = if (preview) 0L else deadline - SleepSession.DURATION_MILLIS,
            canPlay = { voiceVisible && !isFinishing && !isDestroyed &&
                (preview || (SleepSession.isActive(this) && SleepSession.endAt(this) == deadline)) }
        )
    }

    override fun onPause() {
        voiceVisible = false
        screenVoice.stop()
        handler.removeCallbacks(deadlineChecker)
        super.onPause()
    }

    override fun onDestroy() {
        screenVoice.stop()
        handler.removeCallbacks(deadlineChecker)
        super.onDestroy()
    }

    private fun isCurrentlyPinned(): Boolean {
        val am = getSystemService(ActivityManager::class.java)
        return am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }

    private fun requestPinningWithSystemConsent() {
        // On personal devices this invokes a system confirmation prompt, and
        // the user can unpin via the platform's gesture/button combination.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked || isCurrentlyPinned()) return
        runCatching { startLockTask() }.onSuccess { pinRequested = true }
    }

    private fun endAndClose() {
        screenVoice.stop()
        handler.removeCallbacks(deadlineChecker)
        SleepSession.end(this)
        if (isCurrentlyPinned()) runCatching { stopLockTask() }
        finish()
    }
}

@Composable
private fun SleepPage(
    preview: Boolean,
    pinning: Boolean,
    canRequestPin: Boolean,
    onPin: () -> Unit,
    onClosePreview: () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Base)) {
        Canvas(Modifier.fillMaxSize()) {
            val interval = 42.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(Grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += interval
            }
            var y = 0f
            while (y < size.height) {
                drawLine(Grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += interval
            }
            val p = 11.dp.toPx()
            listOf(
                Offset(22.dp.toPx(), 140.dp.toPx()),
                Offset(size.width - 60.dp.toPx(), 195.dp.toPx()),
                Offset(28.dp.toPx(), size.height - 105.dp.toPx()),
                Offset(size.width - 83.dp.toPx(), size.height - 82.dp.toPx())
            ).forEachIndexed { i, o ->
                drawRect(if (i % 2 == 0) Brick.copy(alpha = 0.28f) else Orange.copy(alpha = 0.19f),
                    o, Size(p * 1.5f, p * 1.5f))
                drawRect(Blush.copy(alpha = 0.12f),
                    o + Offset(p * 1.5f, p * 1.5f), Size(p, p))
            }
        }

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .padding(horizontal = 26.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "PIXEL SLEEP / NIGHT MODE",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = Brick,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(7.dp))
                Text("休息時間到了", color = Cream.copy(alpha = 0.76f), fontSize = 13.sp)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AngryPixelFace()
                Spacer(Modifier.height(36.dp))
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF241B20))
                        .border(2.dp, Color(0xFF815549), RoundedCornerShape(24.dp))
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "請乖乖睡覺！",
                        color = Cream,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 32.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(15.dp))
                    Text(
                        "手機先休息，明天再繼續。",
                        color = Color(0xFFC8B8A9),
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "放下手機，好好睡一覺。",
                        color = Color(0xFFC8B8A9),
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    preview -> OutlinedButton(onClick = onClosePreview) {
                        Text("結束畫面預覽", color = Cream)
                    }
                    canRequestPin && !pinning -> {
                        Button(
                            onClick = onPin,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Brick, contentColor = Base
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("釘選睡眠畫面", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "需要系統同意，可透過手機手勢解除釘選。",
                            fontSize = 11.sp,
                            color = Cream.copy(alpha = 0.58f),
                            textAlign = TextAlign.Center
                        )
                    }
                    else -> Text(
                        "晚安，明天見。",
                        color = Cream.copy(alpha = 0.7f),
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun AngryPixelFace() {
    val transition = rememberInfiniteTransition(label = "angry-pixel-face")
    val wiggle by transition.animateFloat(
        initialValue = -3f, targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(480, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "face-wiggle"
    )
    val shift by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1250), RepeatMode.Reverse),
        label = "face-simmer"
    )
    Canvas(Modifier.size(240.dp).offset(x = wiggle.dp)) {
        val cell = size.minDimension / 26f
        fun pixel(x: Int, y: Int, color: Color) =
            drawRect(color, Offset(x * cell, y * cell), Size(cell + .15f, cell + .15f))
        for (y in 2..23) for (x in 2..23) {
            val d = sqrt((x - 12.5f) * (x - 12.5f) + (y - 12.5f) * (y - 12.5f))
            when {
                d <= 11.0f && d > 10.1f -> pixel(x, y, Mango)
                d <= 10.1f -> pixel(x, y, Orange)
            }
        }
        // Inward-leaning eyebrows give the character its angry expression.
        listOf(6 to 9, 7 to 10, 8 to 11, 9 to 11, 10 to 12,
            15 to 12, 16 to 11, 17 to 11, 18 to 10, 19 to 9).forEach { (x, y) ->
            pixel(x, y, Ink)
        }
        for (y in 13..14) for (x in 8..9) pixel(x, y, Ink)
        for (y in 13..14) for (x in 16..17) pixel(x, y, Ink)
        for (y in 15..16) for (x in 4..6) pixel(x, y, Blush)
        for (y in 15..16) for (x in 19..21) pixel(x, y, Blush)
        // A slightly moving frown, with no black silhouette around the face.
        for (x in 10..15) pixel(x, 19, Ink)
        for (x in 9..10) pixel(x, 18, Ink)
        for (x in 15..16) pixel(x, 18, Ink)
        if (shift > .5f) {
            pixel(7, 8, Brick)
            pixel(19, 8, Brick)
        }
        // Pixel comic-style anger marks, not shiny/cystal decorations.
        listOf(19 to 3, 20 to 3, 18 to 4, 19 to 4,
            21 to 4, 20 to 5, 21 to 5).forEach { (x, y) -> pixel(x, y, Brick) }
    }
}
