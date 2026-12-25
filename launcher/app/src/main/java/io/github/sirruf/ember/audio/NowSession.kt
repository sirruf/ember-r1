package io.github.sirruf.ember.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.sirruf.ember.podcast.PodPlay
import io.github.sirruf.ember.podcast.PodcastPlayer
import io.github.sirruf.ember.radio.RadioPlayer
import io.github.sirruf.ember.radio.RadioState
import io.github.sirruf.ember.radio.Station
import io.github.sirruf.ember.ui.Playback
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** What the car's screen (or a headset) is told. [durMs] 0 — live. */
data class Shown(
    val title: String, val artist: String, val album: String, val durMs: Long,
    val radio: Boolean, val playing: Boolean, val buffering: Boolean, val posMs: Long, val canSkip: Boolean,
)

/**
 * The radio and the podcasts as the system's media session: Bluetooth (AVRCP) shows the title on the car's screen and
 * brings its buttons here. Play and pause as on the player sheet; next and previous are the next of my stations for the
 * radio, 30 s ahead and 15 s back for a podcast. Main thread only.
 */
object NowSession {
    private var session: MediaSession? = null

    // ---- Pure (NowSessionTest) ----

    fun shown(n: Playback.Now?, r: RadioState, p: PodPlay): Shown? = when {
        n == null -> null
        // The track is the big line when the station sends it, the station stays under it.
        n.radio -> Shown(n.sub ?: n.title, if (n.sub != null) n.title else t("player.radio"), t("player.radio"), 0,
            true, n.playing, n.playing && r.buffering, 0, canSkip = neighbour(r, 1) != null)
        else -> Shown(n.title, n.sub ?: "", t("player.podcasts"), p.durMs, false, n.playing, n.playing && p.buffering, p.posMs, canSkip = true)
    }

    /** The playback service runs while something plays, a radio getting its stream back included; paused or gone — not. */
    fun keepsService(n: Shown?): Boolean = n?.playing == true

    /** The station [step] away among mine, round and round; the popular ones when I have no other. Null — nowhere to go. */
    fun neighbour(r: RadioState, step: Int): Station? {
        val cur = r.station?.id
        val list = r.favorites.takeIf { l -> l.any { it.id != cur } } ?: r.popular.takeIf { l -> l.any { it.id != cur } } ?: return null
        val i = list.indexOfFirst { it.id == cur }
        return if (i < 0) (if (step > 0) list.first() else list.last()) else list[(i + step).mod(list.size)]
    }

    // ---- On the device ----

    fun init(c: Context) {
        if (session != null) return
        val s = MediaSession(c.applicationContext, "EMBER")
        s.setCallback(buttons, Handler(Looper.getMainLooper()))
        session = s
        // The car or the headphones went away: pause, else it would go on aloud from the R1's own speaker.
        c.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = Playback.set(false)
        }, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        val app = c.applicationContext
        MainScope().launch {
            combine(RadioPlayer.state, PodcastPlayer.state) { r, p -> shown(Playback.now(r, p), r, p) }.distinctUntilChanged().collect {
                publish(s, it)
                // Playing with the screen dark needs a foreground service, else Android cuts the network (PlayService).
                PlayService.want(app, keepsService(it), it?.title ?: "")
            }
        }
    }

    private var told: Shown? = null

    private fun publish(s: MediaSession, n: Shown?) {
        if (n == null) { s.isActive = false; told = null; return }
        // The place moves every 5 s: the title is sent again only when it is another one.
        fun text(x: Shown?) = x?.let { listOf(it.title, it.artist, it.album, it.durMs) }
        if (text(n) != text(told)) s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, n.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, n.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, n.album)
            .apply { if (n.durMs > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, n.durMs) }.build())
        told = n
        val can = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            (if (n.canSkip) PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS else 0L) or
            (if (!n.radio) PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SEEK_TO else 0L)
        // A radio that is getting its stream back still counts as playing; a stopped one is «paused»: the car offers play.
        val state = when { !n.playing -> PlaybackState.STATE_PAUSED; n.buffering && !n.radio -> PlaybackState.STATE_BUFFERING; else -> PlaybackState.STATE_PLAYING }
        s.setPlaybackState(PlaybackState.Builder().setActions(can)
            .setState(state, if (n.radio) PlaybackState.PLAYBACK_POSITION_UNKNOWN else n.posMs, if (state == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime())
            .build())
        if (!s.isActive) s.isActive = true
    }

    private val buttons = object : MediaSession.Callback() {
        override fun onPlay() = Playback.set(true)
        override fun onPause() = Playback.set(false)
        override fun onStop() = Playback.set(false)
        override fun onSkipToNext() = skip(1)
        override fun onSkipToPrevious() = skip(-1)
        override fun onFastForward() { if (told?.radio == false) PodcastPlayer.seek(PodcastPlayer.AHEAD_MS) }
        override fun onRewind() { if (told?.radio == false) PodcastPlayer.seek(-PodcastPlayer.BACK_MS) }
        override fun onSeekTo(pos: Long) { if (told?.radio == false) PodcastPlayer.seekTo(pos) }
    }

    private fun skip(step: Int) {
        val n = told ?: return
        if (n.radio) neighbour(RadioPlayer.state.value, step)?.let { RadioPlayer.play(it) }
        else PodcastPlayer.seek(if (step > 0) PodcastPlayer.AHEAD_MS else -PodcastPlayer.BACK_MS)
    }
}
