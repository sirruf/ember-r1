package io.github.sirruf.ember.audio

import android.content.Context
import android.media.AudioManager

/**
 * Volumes for the Sound page. On the R1 the assistant stream is an alias of media, so answers and the radio
 * share one system level; the voice level is our own gain applied to the TTS samples on top of it.
 */
object Sound {
    private const val PREFS = "r1-settings"
    private const val VOICE = "tts_gain"
    private val STEPS = listOf(20, 40, 60, 80, 100)
    val VOICE_STEPS = listOf(50, 75, 100, 125, 150, 200)

    private fun audio(c: Context) = c.getSystemService(AudioManager::class.java)

    fun percent(c: Context, stream: Int): Int {
        val a = audio(c); val max = a.getStreamMaxVolume(stream).coerceAtLeast(1)
        return a.getStreamVolume(stream) * 100 / max
    }

    /** Next step up, wrapping to the lowest; returns the new percent. */
    fun next(c: Context, stream: Int): Int {
        val now = percent(c, stream)
        val p = STEPS.firstOrNull { it > now + 2 } ?: STEPS.first()
        val a = audio(c); val max = a.getStreamMaxVolume(stream)
        runCatching { a.setStreamVolume(stream, (p * max + 50) / 100, AudioManager.FLAG_PLAY_SOUND) }
        return percent(c, stream)
    }

    /** Raw stream steps for sliders: (current, max). */
    fun steps(c: Context, stream: Int): Pair<Int, Int> = audio(c).let { it.getStreamVolume(stream) to it.getStreamMaxVolume(stream).coerceAtLeast(1) }
    fun setStep(c: Context, stream: Int, step: Int) {
        val a = audio(c)
        val min = if (stream == AudioManager.STREAM_ALARM) 1 else 0 // an alarm must never be silent
        runCatching { a.setStreamVolume(stream, step.coerceIn(min, a.getStreamMaxVolume(stream)), 0) }
    }
    const val VOICE_MIN = 50
    const val VOICE_MAX = 200
    fun setVoice(c: Context, p: Int) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(VOICE, p.coerceIn(VOICE_MIN, VOICE_MAX) / 10 * 10).apply()

    fun media(c: Context) = percent(c, AudioManager.STREAM_MUSIC)
    fun nextMedia(c: Context) = next(c, AudioManager.STREAM_MUSIC)
    fun alarm(c: Context) = percent(c, AudioManager.STREAM_ALARM)
    fun nextAlarm(c: Context) = next(c, AudioManager.STREAM_ALARM)

    /** Voice of the answers, percent of the media level (100 = as is). */
    fun voice(c: Context): Int = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(VOICE, 100)
    fun nextVoice(c: Context): Int {
        val now = voice(c)
        val p = VOICE_STEPS.firstOrNull { it > now } ?: VOICE_STEPS.first()
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(VOICE, p).apply()
        return p
    }
}
