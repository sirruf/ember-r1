package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.sirruf.ember.podcast.PodPlay
import io.github.sirruf.ember.podcast.PodcastPlayer
import io.github.sirruf.ember.radio.RadioPlayer
import io.github.sirruf.ember.radio.RadioState

/**
 * What plays — the radio or a podcast — for the player sheet and the home: one place that knows
 * which of the two was last, and pauses or resumes it.
 */
object Playback {
    /** What sounds now (its id), or null: tells whether a tool of the assistant started something. */
    fun sounding(): String? = RadioPlayer.state.value.let { r -> r.station?.id?.takeIf { r.playing } } ?: PodcastPlayer.state.value.let { p -> p.episode?.id?.takeIf { p.playing } }

    data class Now(val radio: Boolean, val title: String, val sub: String?, val playing: Boolean)

    @Volatile private var lastRadio = true

    fun now(r: RadioState = RadioPlayer.state.value, p: PodPlay = PodcastPlayer.state.value): Now? {
        val st = r.station; val ep = p.episode
        if (st != null && (r.playing || r.buffering)) { lastRadio = true; return Now(true, st.name, r.track?.takeIf { it.isNotBlank() }, true) }
        if (ep != null && (p.playing || p.buffering)) { lastRadio = false; return Now(false, ep.title, ep.show.takeIf { it.isNotBlank() }, true) }
        return when {
            lastRadio && st != null -> Now(true, st.name, null, false)
            ep != null -> Now(false, ep.title, ep.show.takeIf { it.isNotBlank() }, false)
            st != null -> Now(true, st.name, null, false)
            else -> null
        }
    }

    /** [play] true — resume, false — stop/pause, null — the other of what it is now. Call from the main thread. */
    fun set(play: Boolean? = null) {
        val n = now() ?: return
        val want = play ?: !n.playing
        if (want == n.playing) return
        if (!want) { if (n.radio) RadioPlayer.stop() else PodcastPlayer.pause() }
        else if (n.radio) RadioPlayer.resume() else PodcastPlayer.state.value.episode?.let { PodcastPlayer.play(it) }
    }
}

/** What the players have, or null when neither has anything (for [onlyPlaying]: when nothing plays). */
@Composable
fun nowPlaying(onlyPlaying: Boolean = false): Playback.Now? {
    val r by RadioPlayer.state.collectAsState()
    val p by PodcastPlayer.state.collectAsState()
    return Playback.now(r, p)?.takeIf { !onlyPlaying || it.playing }
}
