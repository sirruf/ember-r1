package io.github.sirruf.ember

import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.app.TourStep
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TourTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)

    @Test fun `the tour waits for each gesture and does nothing else with it`() {
        var s = UiState(screen = Screen.Settings2(SettingsPage.Gestures)).go(UiEvent.OpenTutorial).first
        assertEquals(Screen.Tour(TourStep.Wheel, Screen.Settings2(SettingsPage.Gestures)), s.screen)
        // a press on the wheel step does not move it on
        assertEquals(TourStep.Wheel, (s.go(hw(R1Event.Press)).first.screen as Screen.Tour).step)
        s = s.go(hw(R1Event.WheelDown)).first
        assertEquals(TourStep.Press, (s.screen as Screen.Tour).step)
        s = s.go(hw(R1Event.Press)).first
        // two presses: the next step, no camera
        val (d, fx) = s.go(hw(R1Event.Double))
        assertEquals(TourStep.Hold, (d.screen as Screen.Tour).step); assertTrue(fx.isEmpty())
        // hold: the next step, no voice; the release does nothing
        val h = d.go(hw(R1Event.LongStart), hw(R1Event.LongEnd)).first
        assertEquals(TourStep.Top, (h.screen as Screen.Tour).step); assertNull(h.listen); assertEquals(false, h.voice)
        val end = h.go(hw(R1Event.WheelUp), hw(R1Event.Press), hw(R1Event.Press), hw(R1Event.Press)).first
        assertEquals(Screen.Settings2(SettingsPage.Gestures), end.screen)
    }

    @Test fun `back leaves the tour where it was opened`() {
        val s = UiState(screen = Screen.Welcome).go(UiEvent.OpenTutorial, UiEvent.SwipeBack).first
        assertEquals(Screen.Welcome, s.screen)
    }

    @Test fun `first run - pages return to it, camera and voice wait, done saves`() {
        val w = UiState().go(UiEvent.OpenWelcome).first
        assertEquals(Screen.Welcome, w.screen)
        assertEquals(Screen.Welcome, w.go(hw(R1Event.Double)).first.screen)
        assertNull(w.go(hw(R1Event.LongStart)).first.listen)
        val wifi = w.go(UiEvent.WelcomePage(SettingsPage.Wifi)).first
        assertEquals(Screen.Settings2(SettingsPage.Wifi, from = Screen.Welcome), wifi.screen)
        assertEquals(Screen.Welcome, wifi.go(UiEvent.SwipeBack).first.screen)
        val (done, fx) = w.go(UiEvent.WelcomeDone)
        assertEquals(Screen.Clock, done.screen); assertEquals(listOf(Effect.Welcomed), fx)
        // only from the home: never over a screen in use
        assertEquals(Screen.Notes, UiState(screen = Screen.Notes).go(UiEvent.OpenWelcome).first.screen)
    }
}

class HomeDeckTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)

    @Test fun `the deck is a ring with a seam - the end stops once with the edge sound, the next click goes round`() {
        val s = UiState()
        val stop = s.go(hw(R1Event.WheelUp)).first
        assertEquals(0, stop.deckIndex); assertEquals(-1, stop.deckSeam)
        assertEquals(io.github.sirruf.ember.app.Cue.TickEdge, io.github.sirruf.ember.app.cueFor(s, stop, hw(R1Event.WheelUp), emptyList()))
        val round = stop.go(hw(R1Event.WheelUp)).first
        assertEquals(s.home.size - 1, round.deckIndex); assertEquals(0, round.deckSeam)
        // the other way drops the stop
        assertEquals(1, stop.go(hw(R1Event.WheelDown)).first.deckIndex)
        // from the last row down: stop, then the top
        val last = round.go(hw(R1Event.WheelDown)).first
        assertEquals(s.home.size - 1, last.deckIndex)
        assertEquals(0, last.go(hw(R1Event.WheelDown)).first.deckIndex)
    }

    @Test fun `pinned rows - what plays and a missed alarm sit on top, the selection stays on its row`() {
        val onNotes = UiState().go(hw(R1Event.WheelDown), hw(R1Event.WheelDown)).first
        assertEquals(DeckId.Notes, onNotes.deck[onNotes.deckIndex])
        val playing = onNotes.go(UiEvent.PlayerOn(true), UiEvent.MissedOn(true)).first
        assertEquals(listOf(DeckId.Missed, DeckId.Playing, DeckId.Assistant), playing.deck.take(3))
        assertEquals(DeckId.Notes, playing.deck[playing.deckIndex])
        // the press on «Играет» pulls the player sheet out over the home
        val top = playing.copy(deckIndex = 1)
        val (st, fx) = top.go(hw(R1Event.Press))
        assertEquals(Screen.Clock, st.screen); assertEquals(io.github.sirruf.ember.app.SheetAt.Mini, st.player); assertTrue(fx.isEmpty())
        assertEquals(Screen.Alarms, playing.copy(deckIndex = 0).go(hw(R1Event.Press)).first.screen)
        // the sign-in prompt stays above them; an accessory goes to the end, before the settings
        val all = playing.go(UiEvent.Deck(DeckId.of(true, setOf(io.github.sirruf.ember.accessory.AccKind.Mesh)))).first
        assertEquals(listOf(DeckId.Portal, DeckId.Missed, DeckId.Playing), all.deck.take(3))
        assertEquals(listOf(DeckId.Mesh, DeckId.System), all.deck.takeLast(2))
        assertEquals(DeckId.Notes, all.deck[all.deckIndex])
        val gone = all.go(UiEvent.PlayerOn(false), UiEvent.MissedOn(false)).first
        assertEquals(listOf(DeckId.Portal, DeckId.Assistant), gone.deck.take(2))
    }

    @Test fun `player - radio and podcasts come back to it, old open_app names still work`() {
        val p = UiState().go(UiEvent.OpenApp("player")).first
        assertEquals(Screen.Player, p.screen)
        val radio = p.go(UiEvent.OpenApp("radio")).first
        assertEquals(Screen.Radio, radio.screen)
        assertEquals(Screen.Player, radio.go(UiEvent.SwipeBack).first.screen)
        val pod = p.go(UiEvent.Pod(io.github.sirruf.ember.app.PodView.Home)).first
        assertEquals(Screen.Podcasts, pod.screen)
        assertEquals(Screen.Player, pod.go(UiEvent.SwipeBack).first.screen)
        assertEquals(Screen.Netrunner, UiState().go(UiEvent.OpenApp("signals")).first.screen)
        assertEquals(Screen.Netrunner, UiState().go(UiEvent.OpenApp("netrunner")).first.screen)
        assertEquals(Screen.Settings, UiState().go(UiEvent.OpenApp("system")).first.screen)
        assertEquals(Screen.Settings, UiState().go(UiEvent.OpenApp("settings")).first.screen)
    }
}

class SeamPressTest {
    @Test fun `a press drops the seam stop - the next click stops again`() {
        val stop = reduce(UiState(), UiEvent.Hw(R1Event.WheelUp)).first
        val pressed = reduce(stop.copy(deck = listOf(DeckId.Playing) + stop.deck), UiEvent.Hw(R1Event.Press)).first
        assertEquals(0, pressed.deckSeam)
    }
}

class ToolLineTest {
    @Test fun `ids and coordinates do not reach the chat`() {
        assertEquals("[geo] Place «дом» saved on the map", io.github.sirruf.ember.ui.cleanToolLine("[geo] Place «дом» saved on the map (id 1, 36.78886, -119.78554)"))
        assertEquals("[alarm] будильник на 07:30", io.github.sirruf.ember.ui.cleanToolLine("[alarm] будильник на 07:30, id a1b2"))
        assertEquals("location: accuracy ±4 m, now (gps)", io.github.sirruf.ember.ui.cleanToolLine("Latitude 36.78878, longitude -119.78562, accuracy ±4 m, now (gps)"))
        assertEquals("[geo] я здесь:", io.github.sirruf.ember.ui.cleanToolLine("[geo] я здесь: 55.75120, 37.61840"))
        assertEquals("[radio] играет KEXP 90.3", io.github.sirruf.ember.ui.cleanToolLine("[radio] играет KEXP 90.3"))
    }
}
