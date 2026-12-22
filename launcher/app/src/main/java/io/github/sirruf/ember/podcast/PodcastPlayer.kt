package io.github.sirruf.ember.podcast

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PodPlay(
    val episode: Episode? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val posMs: Long = 0,
    val durMs: Long = 0,
    val error: String? = null,
    /** Sleep timer: it fades out and pauses at this time (epoch ms). */
    val sleepAt: Long? = null,
)

/**
 * Podcasts play here, from where the episode was left; the place is kept every 5 s, on pause and at the end.
 * Radio and podcasts do not play together: one starting stops the other. Call from the main thread.
 */
object PodcastPlayer {
    private val _state = MutableStateFlow(PodPlay())
    val state: StateFlow<PodPlay> = _state.asStateFlow()
    private var player: ExoPlayer? = null
    private lateinit var app: Context
    private var ducked = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    const val BACK_MS = 15_000L
    const val AHEAD_MS = 30_000L
    private const val FADE_MS = 30_000L

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val ep = _state.value.episode ?: return
            val pos = p.currentPosition; val dur = p.duration.takeIf { it > 0 } ?: (ep.durationS * 1000L)
            _state.update { it.copy(posMs = pos, durMs = dur) }
            if (p.isPlaying) Podcasts.setProgress(ep, pos, dur)
            _state.value.sleepAt?.let { at ->
                val left = at - System.currentTimeMillis()
                if (left <= 0) { pause(); p.volume = 1f; _state.update { it.copy(sleepAt = null) } }
                else p.volume = if (left < FADE_MS) left.toFloat() / FADE_MS else 1f
            }
            if (p.isPlaying || _state.value.sleepAt != null) main.postDelayed(this, if (_state.value.sleepAt?.let { it - System.currentTimeMillis() < FADE_MS } == true) 500 else 5000)
        }
    }

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        Downloads.init(app)
        // After a restart: the last episode, paused where it was left.
        Podcasts.last()?.let { ep ->
            val pr = Podcasts.progress(ep.id)
            if (pr != null && !pr.done) _state.value = PodPlay(ep, posMs = pr.posMs, durMs = pr.durMs.takeIf { it > 0 } ?: (ep.durationS * 1000L))
        }
    }

    private fun exo(): ExoPlayer = player ?: ExoPlayer.Builder(app, io.github.sirruf.ember.recorder.StreamRec.renderers(app)).setSeekBackIncrementMs(BACK_MS).setSeekForwardIncrementMs(AHEAD_MS).build().also { p ->
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        p.setWakeMode(C.WAKE_MODE_NETWORK)
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(playing = isPlaying || (ducked && it.playing), buffering = if (isPlaying) false else it.buffering) }
                if (isPlaying) { main.removeCallbacks(tick); main.post(tick) } else save()
            }
            override fun onPlaybackStateChanged(s: Int) {
                _state.update { it.copy(buffering = s == Player.STATE_BUFFERING) }
                if (s == Player.STATE_ENDED) {
                    _state.value.episode?.let { Podcasts.setProgress(it, p.duration.coerceAtLeast(1), p.duration.coerceAtLeast(1)); Downloads.delete(it) }
                    _state.update { it.copy(playing = false, posMs = 0) }
                }
            }
            override fun onPlayerError(e: PlaybackException) {
                save()
                _state.update { it.copy(playing = false, buffering = false, error = e.errorCodeName.removePrefix("ERROR_CODE_").lowercase()) }
            }
        })
        player = p
    }

    private fun save() {
        val p = player ?: return
        val ep = _state.value.episode ?: return
        if (p.playbackState == Player.STATE_ENDED) return
        val dur = p.duration.takeIf { it > 0 } ?: (ep.durationS * 1000L)
        if (p.currentPosition > 0) Podcasts.setProgress(ep, p.currentPosition, dur)
        _state.update { it.copy(posMs = p.currentPosition, durMs = dur) }
    }

    /** From where it was left (from the start when heard to the end). */
    fun play(ep: Episode) {
        io.github.sirruf.ember.radio.RadioPlayer.stop()
        io.github.sirruf.ember.recorder.StreamRec.switched("pod:" + ep.id)
        ducked = false
        val p = exo()
        if (_state.value.episode?.id == ep.id && p.playbackState != Player.STATE_IDLE && p.playbackState != Player.STATE_ENDED) { p.play(); return }
        save()
        val at = Podcasts.progress(ep.id)?.takeIf { !it.done }?.posMs ?: 0
        // The downloaded file when there is one: plays without the network.
        p.setMediaItem(MediaItem.fromUri(Downloads.file(ep)?.let { android.net.Uri.fromFile(it).toString() } ?: ep.url), at)
        Podcasts.setLast(ep)
        p.prepare(); p.play()
        _state.update { PodPlay(ep, playing = true, buffering = true, posMs = at, durMs = ep.durationS * 1000L, sleepAt = it.sleepAt) }
    }

    fun pause() { player?.pause(); ducked = false; save(); _state.update { it.copy(playing = false) } }

    fun toggle(ep: Episode) = if (_state.value.episode?.id == ep.id && _state.value.playing) pause() else play(ep)

    fun seek(deltaMs: Long) {
        val p = player ?: return
        seekTo(p.currentPosition + deltaMs)
    }

    fun seekTo(ms: Long) {
        val p = player ?: return
        p.seekTo(ms.coerceIn(0, ((p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - 1000).coerceAtLeast(0)))
        save()
    }

    fun duck(on: Boolean) {
        val p = player ?: return
        if (on && !ducked && _state.value.playing) { ducked = true; p.pause() }
        else if (!on && ducked) { ducked = false; p.play() }
    }

    /** Minutes until it fades out and pauses; 0 — off. */
    fun sleepIn(minutes: Int) {
        player?.volume = 1f
        _state.update { it.copy(sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null) }
        main.removeCallbacks(tick); main.post(tick)
    }

    /** off → 15 → 30 → 45 → 60 → 90 → off (as the radio). */
    fun nextSleep(): Int {
        val left = _state.value.sleepAt?.let { ((it - System.currentTimeMillis()) / 60_000).toInt() + 1 } ?: 0
        val next = io.github.sirruf.ember.radio.RadioPlayer.SLEEP_STEPS.firstOrNull { it > left } ?: 0
        player?.volume = 1f
        _state.update { it.copy(sleepAt = if (next > 0) System.currentTimeMillis() + next * 60_000L else null) }
        main.removeCallbacks(tick); main.post(tick)
        return next
    }
}
