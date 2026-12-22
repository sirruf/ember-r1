package io.github.sirruf.ember.radio

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** A station from Radio Browser (through the paired server). */
data class Station(val id: String, val name: String, val url: String, val country: String = "", val tags: String = "", val codec: String = "", val bitrate: Int = 0, val hls: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("country", country)
        .put("tags", tags).put("codec", codec).put("bitrate", bitrate).put("hls", hls)

    companion object {
        fun of(o: JSONObject) = Station(o.getString("id"), o.getString("name"), o.getString("url"), o.optString("country"),
            o.optString("tags"), o.optString("codec"), o.optInt("bitrate"), o.optBoolean("hls"))
    }
}

data class RadioState(
    val station: Station? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    /** Track from the stream (ICY StreamTitle), when the station sends it. */
    val track: String? = null,
    val error: String? = null,
    val favorites: List<Station> = emptyList(),
    /** What the assistant found last. */
    val found: List<Station> = emptyList(),
    /** The popular stations of the country (loaded once). */
    val popular: List<Station> = emptyList(),
    /** Sleep timer: the radio fades out and stops at this time (epoch ms), null — off. */
    val sleepAt: Long? = null,
    /** When it was last stopped (epoch ms): home keeps the card a while to start it again. */
    val stoppedAt: Long? = null,
    /** The stream broke and the player is getting it back (it keeps trying for about 10 minutes). */
    val reconnecting: Boolean = false,
)

/**
 * One player for the whole launcher: radio keeps playing on any screen and with the screen off (the launcher is
 * the home app, its process stays). The stream goes straight from the station; the catalogue comes from our server.
 * Call from the main thread.
 */
object RadioPlayer {
    private val _state = MutableStateFlow(RadioState())
    val state: StateFlow<RadioState> = _state.asStateFlow()
    private var player: ExoPlayer? = null
    private lateinit var app: Context
    private var ducked = false
    /** The person wants it playing: a break of the stream (network, the station) is retried, not shown as a stop. */
    private var want = false
    private var attempt = 0
    private val retry = Runnable { _state.value.station?.let { if (want) start(it) } }
    /** 2, 4, 8, 15, 30 s, then every 30 s; [MAX_ATTEMPTS] in all (about 10 minutes). */
    private const val MAX_ATTEMPTS = 24

    private fun broke(why: String) {
        if (want && attempt < MAX_ATTEMPTS) {
            attempt++
            main.removeCallbacks(retry)
            main.postDelayed(retry, minOf(30_000L, 1000L shl attempt.coerceAtMost(5)).coerceAtLeast(2000))
            _state.update { it.copy(playing = true, buffering = true, reconnecting = true, error = null) }
        } else {
            want = false
            _state.update { it.copy(playing = false, buffering = false, reconnecting = false, error = why) }
        }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val sleepTick = object : Runnable {
        override fun run() {
            val at = _state.value.sleepAt ?: return
            val left = at - System.currentTimeMillis()
            when {
                left <= 0 -> { stop(); player?.volume = 1f; _state.update { it.copy(sleepAt = null) } }
                else -> {
                    player?.volume = if (left < FADE_MS) left.toFloat() / FADE_MS else 1f // fade over the last 30 s
                    main.postDelayed(this, if (left < FADE_MS) 500 else minOf(left - FADE_MS + 10, 30_000))
                }
            }
        }
    }
    private const val FADE_MS = 30_000L
    val SLEEP_STEPS = listOf(15, 30, 45, 60, 90)

    /** Minutes until the radio stops; 0 — off. */
    fun sleepIn(minutes: Int) {
        main.removeCallbacks(sleepTick)
        player?.volume = 1f
        _state.update { it.copy(sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null) }
        if (minutes > 0) main.post(sleepTick)
    }

    /** Tap on the moon: off → 15 → 30 → 45 → 60 → 90 → off. */
    fun nextSleep(): Int {
        val left = _state.value.sleepAt?.let { ((it - System.currentTimeMillis()) / 60_000).toInt() + 1 } ?: 0
        val next = SLEEP_STEPS.firstOrNull { it > left } ?: 0
        sleepIn(next)
        return next
    }

    fun sleepLeftMin(): Int? = _state.value.sleepAt?.let { maxOf(1, ((it - System.currentTimeMillis() + 30_000) / 60_000).toInt()) }

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        _state.update { it.copy(favorites = load("favorites"), station = load("last").firstOrNull()) }
        // The network is back: do not wait for the next retry.
        (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).registerDefaultNetworkCallback(
            object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    main.post { if (want && _state.value.reconnecting) { main.removeCallbacks(retry); retry.run() } }
                }
            })
    }

    private fun prefs() = app.getSharedPreferences("r1-radio", Context.MODE_PRIVATE)
    private fun load(key: String) = runCatching {
        val a = JSONArray(prefs().getString(key, "[]")); (0 until a.length()).map { Station.of(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    private fun save(key: String, list: List<Station>) =
        prefs().edit().putString(key, JSONArray().also { a -> list.forEach { a.put(it.json()) } }.toString()).apply()

    private fun exo(): ExoPlayer = player ?: ExoPlayer.Builder(app, io.github.sirruf.ember.recorder.StreamRec.renderers(app)).build().also { p ->
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        p.setWakeMode(C.WAKE_MODE_NETWORK)
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) { attempt = 0; _state.update { it.copy(reconnecting = false, buffering = false) } }
                _state.update { it.copy(playing = isPlaying || (ducked && it.playing) || want) }
            }
            override fun onPlaybackStateChanged(s: Int) {
                // A live stream does not end: ENDED means the connection closed.
                if (s == Player.STATE_ENDED && want) broke("ended")
                else _state.update { it.copy(buffering = s == Player.STATE_BUFFERING || it.reconnecting) }
            }
            override fun onMediaMetadataChanged(m: MediaMetadata) {
                val t = listOfNotNull(m.artist, m.title).joinToString(" — ").trim().takeIf { it.isNotEmpty() }
                _state.update { it.copy(track = t) }
            }
            override fun onPlayerError(e: PlaybackException) = broke(e.errorCodeName.removePrefix("ERROR_CODE_").lowercase())
        })
        player = p
    }

    fun setFound(list: List<Station>) = _state.update { it.copy(found = list) }
    fun setPopular(list: List<Station>) = _state.update { it.copy(popular = list) }

    fun play(s: Station) {
        io.github.sirruf.ember.podcast.PodcastPlayer.pause() // one at a time
        io.github.sirruf.ember.recorder.StreamRec.switched(key(s))
        want = true; attempt = 0
        main.removeCallbacks(retry)
        start(s)
    }

    private fun start(s: Station) {
        ducked = false
        val p = exo()
        val item = MediaItem.Builder().setUri(s.url).apply { if (s.hls || s.url.contains(".m3u8")) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        p.setMediaItem(item)
        p.prepare()
        p.play()
        _state.update { it.copy(station = s, playing = true, buffering = true, track = null, error = null, reconnecting = attempt > 0) }
        save("last", listOf(s))
    }

    /** Continue the last station. False — nothing to continue. */
    fun resume(): Boolean = _state.value.station?.let { play(it); true } ?: false

    /** What a recording of this station is keyed by (StreamRec). */
    fun key(s: Station) = "radio:" + s.id

    fun stop() {
        io.github.sirruf.ember.recorder.StreamRec.live.value?.takeIf { it.key.startsWith("radio:") }?.let { io.github.sirruf.ember.recorder.StreamRec.stop() }
        val was = _state.value.let { it.playing || it.buffering } // the player's own callbacks clear these during stop()
        if (_state.value.sleepAt != null && _state.value.sleepAt!! > System.currentTimeMillis()) { main.removeCallbacks(sleepTick); _state.update { it.copy(sleepAt = null) } }
        player?.volume = 1f
        ducked = false
        want = false; attempt = 0
        main.removeCallbacks(retry)
        player?.stop()
        _state.update { it.copy(playing = false, buffering = false, reconnecting = false, track = null, stoppedAt = if (was) System.currentTimeMillis() else it.stoppedAt) }
    }

    fun toggle(s: Station) = if (_state.value.playing && _state.value.station?.id == s.id) stop() else play(s)

    /** Quiet while the person speaks (the mic must not hear the radio), back after. */
    fun duck(on: Boolean) {
        io.github.sirruf.ember.podcast.PodcastPlayer.duck(on)
        val p = player ?: return
        if (on && !ducked && _state.value.playing) { ducked = true; p.pause() }
        else if (!on && ducked) { ducked = false; p.play() }
    }

    fun isFavorite(s: Station?) = s != null && _state.value.favorites.any { it.id == s.id }

    /** Add or remove; returns the new favourite state. */
    fun toggleFavorite(s: Station): Boolean {
        val fav = _state.value.favorites
        val on = fav.none { it.id == s.id }
        val next = if (on) fav + s else fav.filterNot { it.id == s.id }
        _state.update { it.copy(favorites = next) }
        save("favorites", next)
        return on
    }
}
