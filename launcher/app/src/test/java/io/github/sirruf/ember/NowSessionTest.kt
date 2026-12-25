package io.github.sirruf.ember

import io.github.sirruf.ember.audio.NowSession
import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.PodPlay
import io.github.sirruf.ember.radio.RadioState
import io.github.sirruf.ember.radio.Station
import io.github.sirruf.ember.ui.Playback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowSessionTest {
    private fun st(id: String) = Station(id, "FM $id", "http://$id")
    private val a = st("a"); private val b = st("b"); private val c = st("c")
    private fun shown(r: RadioState, p: PodPlay = PodPlay()) = NowSession.shown(Playback.now(r, p), r, p)

    @Test fun radioShowsTheTrackAndUnderItTheStation() {
        val on = shown(RadioState(station = a, playing = true, track = "Artist — Song", favorites = listOf(a, b)))!!
        assertEquals("Artist — Song" to "FM a", on.title to on.artist)
        assertTrue(on.playing && on.canSkip)
        val quiet = shown(RadioState(station = a, playing = true))!!
        assertEquals("FM a", quiet.title); assertFalse(quiet.canSkip)
        // stopped: still there, so that the car's play brings it back
        assertFalse(shown(RadioState(station = a))!!.playing)
        assertNull(shown(RadioState()))
    }

    @Test fun podcastShowsTheEpisodeTheShowAndThePlace() {
        val s = shown(RadioState(station = a), PodPlay(Episode("e", "f", "Show", "Episode", 0, 600, "u"), playing = true, posMs = 5_000, durMs = 600_000))!!
        assertEquals("Episode" to "Show", s.title to s.artist)
        assertEquals(5_000L to 600_000L, s.posMs to s.durMs); assertFalse(s.radio)
    }

    @Test fun nextStationIsOneOfMineRoundAndRound() {
        val r = RadioState(station = a, favorites = listOf(a, b, c), popular = listOf(st("p")))
        assertEquals(b, NowSession.neighbour(r, 1)); assertEquals(c, NowSession.neighbour(r, -1))
        assertEquals(a, NowSession.neighbour(r.copy(station = c), 1))
        // one that is not mine plays: into mine from either end
        assertEquals(a, NowSession.neighbour(r.copy(station = st("x")), 1)); assertEquals(c, NowSession.neighbour(r.copy(station = st("x")), -1))
        // the only one of mine plays: the popular ones
        assertEquals("p", NowSession.neighbour(r.copy(favorites = listOf(a)), 1)!!.id)
        assertNull(NowSession.neighbour(RadioState(station = a, favorites = listOf(a)), 1))
    }

    @Test fun theServiceRunsWhilePlayingReconnectsIncluded() {
        assertTrue(NowSession.keepsService(shown(RadioState(station = a, playing = true))))
        assertTrue(NowSession.keepsService(shown(RadioState(station = a, playing = true, buffering = true, reconnecting = true))))
        assertFalse(NowSession.keepsService(shown(RadioState(station = a))))
        assertFalse(NowSession.keepsService(null))
    }
}
