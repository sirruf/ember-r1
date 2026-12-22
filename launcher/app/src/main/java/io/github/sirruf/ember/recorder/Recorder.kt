package io.github.sirruf.ember.recorder

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** A recording under way: since when, how long so far, the input level 0..1. */
data class RecLive(val id: Long, val ms: Long, val level: Float)

/**
 * The dictaphone: 16 kHz mono 16-bit PCM straight to files/recordings/<id>.pcm, from a foreground service so
 * it goes on with the screen off. [finished] gets the id when it stops; transcription starts from there.
 */
object Recorder {
    const val RATE = 16_000
    const val MAX_MS = 3 * 60 * 60_000L

    private val _live = MutableStateFlow<RecLive?>(null)
    val live: StateFlow<RecLive?> = _live.asStateFlow()
    @Volatile var finished: ((Long) -> Unit)? = null

    fun dir(c: Context): File = File(c.filesDir, "recordings").apply { mkdirs() }
    fun pcm(c: Context, id: Long) = File(dir(c), "$id.pcm")

    fun start(c: Context): Boolean {
        if (_live.value != null) return false
        val id = System.currentTimeMillis()
        _live.value = RecLive(id, 0, 0f)
        ContextCompat.startForegroundService(c, Intent(c, RecorderService::class.java).putExtra("id", id))
        return true
    }

    fun stop(c: Context) {
        if (_live.value == null) return
        c.startService(Intent(c, RecorderService::class.java).setAction(RecorderService.STOP))
    }

    internal fun progress(id: Long, ms: Long, level: Float) { _live.value = RecLive(id, ms, level) }
    internal fun ended(id: Long) { _live.value = null; finished?.invoke(id) }
}
