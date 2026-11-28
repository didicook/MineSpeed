package vn.tocdo.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Generated tones played as navigation guidance, so the system ducks the music
 * (AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).
 */
class Beeper(context: Context) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val worker = Executors.newSingleThreadExecutor()
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val overSpeed: ShortArray = tone(880.0, 160) + silence(70) + tone(880.0, 160)
    private val ting: ShortArray = tone(1568.0, 260, decay = 9.0)

    fun overSpeed() = play(overSpeed)
    fun ting() = play(ting)

    private fun play(pcm: ShortArray) = worker.execute {
        val focus = if (Build.VERSION.SDK_INT >= 26) {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs).build().also { am.requestAudioFocus(it) }
        } else null
        var track: AudioTrack? = null
        try {
            track = AudioTrack(
                attrs,
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                pcm.size * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(pcm.size * 1000L / RATE + 60)
        } catch (_: Exception) {
        } finally {
            track?.release()
            if (focus != null && Build.VERSION.SDK_INT >= 26) am.abandonAudioFocusRequest(focus)
        }
    }

    fun release() = worker.shutdown()

    private companion object {
        const val RATE = 22050

        fun tone(freq: Double, ms: Int, decay: Double = 0.0): ShortArray {
            val n = RATE * ms / 1000
            val fade = RATE / 200 // 5 ms fade in/out to avoid clicks
            return ShortArray(n) { i ->
                val t = i.toDouble() / RATE
                var a = 0.6 * exp(-decay * t)
                if (i < fade) a *= i.toDouble() / fade
                if (i > n - fade) a *= (n - i).toDouble() / fade
                (a * sin(2 * PI * freq * t) * Short.MAX_VALUE).toInt().toShort()
            }
        }

        fun silence(ms: Int) = ShortArray(RATE * ms / 1000)
    }
}
