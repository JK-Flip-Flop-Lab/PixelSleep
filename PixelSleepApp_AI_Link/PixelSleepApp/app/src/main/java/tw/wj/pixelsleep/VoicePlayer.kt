package tw.wj.pixelsleep

import android.app.NotificationChannel
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log

/** All calls run on the main thread. One player, owned by the current UI. */
internal object VoicePlayer {
    private var player: MediaPlayer? = null
    private var owner: Any? = null
    private var focusManager: AudioManager? = null
    private var focus: AudioFocusRequest? = null
    private var generation: Any? = null
    private var pausedForFocus = false
    private val handler = Handler(Looper.getMainLooper())

    fun setNotificationSound(context: Context, channel: NotificationChannel) {
        // Persistent content URI; Android's notification service can open the MP3
        // even when this app has no visible Activity. No second app-side tone.
        channel.setSound(PixelToneProvider.uri(context), AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
    }

    fun isOwnedBy(source: Any): Boolean = owner === source && player != null

    fun play(context: Context, source: Any, clip: Int,
             usage: Int = AudioAttributes.USAGE_MEDIA, loop: Boolean = false,
             onPermanentFocusLoss: () -> Unit = {}): Boolean {
        stopCurrent()
        val token = Any()
        generation = token
        owner = source
        return try {
            val attrs = AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val manager = context.getSystemService(AudioManager::class.java)
                ?: error("AudioManager unavailable")
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ change ->
                    if (generation === token) {
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS -> {
                                stopCurrent()
                                onPermanentFocusLoss()
                                Log.i("PixelVoice", "Permanent focus loss; voice stopped")
                            }
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                try {
                                    if (player?.isPlaying == true) {
                                        player?.pause()
                                        pausedForFocus = true
                                    }
                                } catch (e: Exception) {
                                    Log.w("PixelVoice", "Pause failed", e)
                                    stopCurrent()
                                }
                            }
                            AudioManager.AUDIOFOCUS_GAIN -> {
                                if (pausedForFocus) {
                                    try {
                                        player?.start()
                                        pausedForFocus = false
                                    } catch (e: Exception) {
                                        Log.w("PixelVoice", "Resume failed", e)
                                        stopCurrent()
                                    }
                                }
                            }
                        }
                    }
                }, handler).build()
            val result = manager.requestAudioFocus(request)
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                Log.w("PixelVoice", "Audio focus not granted: $result")
                stopCurrent()
                return false
            }
            focusManager = manager
            focus = request
            val mp = MediaPlayer.create(context.applicationContext, clip, attrs,
                AudioManager.AUDIO_SESSION_ID_GENERATE) ?: error("Unable to open voice resource")
            player = mp
            mp.isLooping = loop
            mp.setOnCompletionListener { if (generation === token) stopCurrent() }
            mp.setOnErrorListener { _, what, extra ->
                Log.w("PixelVoice", "MediaPlayer error $what/$extra")
                if (generation === token) stopCurrent()
                true
            }
            mp.start()
            Log.i("PixelVoice", "Started clip=$clip loop=$loop usage=$usage")
            true
        } catch (e: Exception) {
            Log.w("PixelVoice", "Voice playback failed", e)
            stopCurrent()
            false
        }
    }

    fun stop(source: Any) {
        if (owner === source) stopCurrent()
    }

    private fun stopCurrent() {
        generation = null
        owner = null
        pausedForFocus = false
        val previous = player
        player = null
        runCatching { previous?.release() }
        val manager = focusManager
        val request = focus
        focusManager = null
        focus = null
        if (manager != null && request != null) runCatching { manager.abandonAudioFocusRequest(request) }
    }
}

/** Loop while the reminder/lock Activity is resumed, never persist a played flag.
 * Retry a failed initial focus request or player error only while the page is valid.
 * A permanent focus loss respects the other audio owner until a new UI resume.
 */
internal class ScreenVoice(private val context: Context) {
    companion object { private var active: ScreenVoice? = null }
    private val handler = Handler(Looper.getMainLooper())
    private var generation: Any? = null
    private var focusLost = false

    fun playLoop(clip: Int, postedAt: Long = 0L, canPlay: () -> Boolean) {
        active?.stop()
        stop()
        active = this
        val token = Any()
        generation = token
        focusLost = false
        val elapsed = System.currentTimeMillis() - postedAt
        // Only wait for a recent system notification; previews start immediately.
        val delay = if (postedAt > 0L && elapsed in 0L..2500L) 2500L - elapsed else 0L
        fun tick() {
            if (generation !== token || active !== this) return
            if (!canPlay()) { stop(); return }
            if (!focusLost && !VoicePlayer.isOwnedBy(this)) {
                VoicePlayer.play(context, this, clip, AudioAttributes.USAGE_ALARM, loop = true,
                    onPermanentFocusLoss = { if (generation === token) focusLost = true })
            }
            handler.postDelayed({ tick() }, 1000L)
        }
        handler.postDelayed({ tick() }, delay)
    }

    fun stop() {
        generation = null
        handler.removeCallbacksAndMessages(null)
        VoicePlayer.stop(this)
        if (active === this) active = null
    }
}
