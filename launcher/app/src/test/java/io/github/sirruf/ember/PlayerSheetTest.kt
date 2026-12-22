package io.github.sirruf.ember

import io.github.sirruf.ember.app.*
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetTest {
    private val start = UiState(playerOn = true)
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private fun UiState.go(vararg ev: UiEvent) = ev.fold(this to emptyList<Effect>()) { (s, _), e -> reduce(s, e) }
    private fun UiState.pull(at: SheetAt = SheetAt.Mini) = go(UiEvent.PlayerAt(at)).first

    @Test fun `it comes out over any screen, and the screen under it stays`() {
        for (sc in listOf(Screen.Clock, Screen.Map, Screen.Chat, Screen.Notes, Screen.Settings2(SettingsPage.Wifi))) {
            val s = start.copy(screen = sc).pull()
            assertEquals(SheetAt.Mini, s.player); assertEquals(sc, s.screen)
            assertEquals(SheetAt.Full, s.pull(SheetAt.Full).player)
            // back and a sideways swipe close it, the screen does not move
            for (e in listOf(hw(R1Event.Back), UiEvent.SwipeBack)) s.pull(SheetAt.Full).go(e).first.let {
                assertEquals(SheetAt.Closed, it.player); assertEquals(sc, it.screen)
            }
        }
    }

    @Test fun `not in the camera, while the voice has the screen, in the first run`() {
        for (s in listOf(start.copy(screen = Screen.Camera(Screen.Clock)), start.copy(screen = Screen.Chat, listen = ListenPhase.Recording("")),
            start.copy(voice = true), start.copy(sos = true), start.copy(screen = Screen.Welcome)))
            assertEquals(SheetAt.Closed, s.pull().player)
    }

    @Test fun `the wheel is the volume and the press pauses, short or whole`() {
        for (at in listOf(SheetAt.Mini, SheetAt.Full)) {
            val s = start.pull(at)
            assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Volume, +1)), s.go(hw(R1Event.WheelUp)).second)
            assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Volume, -1)), s.go(hw(R1Event.WheelDown)).second)
            val (n, fx) = s.go(hw(R1Event.Press))
            assertEquals(listOf<Effect>(Effect.PlayPause), fx); assertEquals(at, n.player)
            assertEquals(s.deckIndex, s.go(hw(R1Event.WheelDown)).first.deckIndex)
        }
        // nothing to play: the press goes to choose
        val none = UiState().pull().go(hw(R1Event.Press)).first
        assertEquals(Screen.Player, none.screen); assertEquals(SheetAt.Closed, none.player)
    }

    @Test fun `the voice panel covers it and gives it back`() {
        val asked = start.pull(SheetAt.Full).go(hw(R1Event.LongStart)).first
        assertTrue(asked.voice); assertEquals(SheetAt.Full, asked.player)
        // the wheel there cancels the recording, it is not the volume
        val (off, fx) = asked.go(hw(R1Event.WheelUp))
        assertEquals(listOf<Effect>(Effect.CancelListening), fx)
        assertEquals(false, off.voice); assertEquals(SheetAt.Full, off.player)
        // on into the chat: another screen, no sheet
        val chat = asked.copy(listen = null).go(hw(R1Event.Press), UiEvent.VoiceLanded).first
        assertEquals(Screen.Chat, chat.screen); assertEquals(SheetAt.Closed, chat.player)
    }

    @Test fun `a hold that dictates into the screen closes it first`() {
        for (sc in listOf(Screen.Notes, Screen.Chat)) {
            val s = start.copy(screen = sc).pull().go(hw(R1Event.LongStart)).first
            assertEquals(ListenPhase.Recording(""), s.listen); assertEquals(SheetAt.Closed, s.player); assertEquals(false, s.voice)
        }
    }

    @Test fun `the shade, an alarm, SOS, the camera and another screen close it`() {
        val s = start.copy(deck = start.deck + DeckId.Mesh).pull()
        for (e in listOf(UiEvent.SwipeDown, UiEvent.Ring, hw(R1Event.Triple), hw(R1Event.Double), UiEvent.OpenApp("map"), UiEvent.OpenApp("player")))
            assertEquals("$e", SheetAt.Closed, s.go(e).first.player)
        assertEquals(SheetAt.Closed, s.copy(screen = Screen.Player).go(UiEvent.OpenApp("player")).first.player)
        assertEquals(false, start.copy(shade = true).pull(SheetAt.Closed).shade)
    }

    @Test fun `where a let-go sheet lands`() {
        fun at(y: Float, v: Float = 0f) = sheetTarget(y, v, mini = 280f, full = 640f, flick = 800f)
        assertEquals(SheetAt.Closed, at(100f)); assertEquals(SheetAt.Mini, at(180f)); assertEquals(SheetAt.Mini, at(400f)); assertEquals(SheetAt.Full, at(500f))
        // a short flick goes one stop on; a long throw goes all the way
        assertEquals(SheetAt.Mini, at(40f, 900f)); assertEquals(SheetAt.Full, at(300f, 900f)); assertEquals(SheetAt.Full, at(300f, 3000f))
        assertEquals(SheetAt.Closed, at(260f, -900f)); assertEquals(SheetAt.Mini, at(600f, -900f)); assertEquals(SheetAt.Closed, at(600f, -4000f))
        assertEquals(SheetAt.Full, at(640f, 900f)); assertEquals(SheetAt.Closed, at(0f, -900f))
    }

    @Test fun `the lists of the player go back the way they were opened`() {
        val show = PodView.Open(io.github.sirruf.ember.podcast.Show("https://x/rss", "X"))
        val home = start.copy(screen = Screen.Player)
        // genres - found - a show, and a second search from the results is one step, not two
        var s = home.go(UiEvent.Pod(PodView.Genres), UiEvent.Pod(PodView.Found), UiEvent.Pod(PodView.Found), UiEvent.Pod(show)).first
        assertEquals(show, s.pod)
        s = s.go(hw(R1Event.Back)).first; assertEquals(PodView.Found, s.pod)
        s = s.go(UiEvent.SwipeBack).first; assertEquals(PodView.Genres, s.pod); assertEquals(Screen.Podcasts, s.screen)
        s = s.go(hw(R1Event.Back)).first; assertEquals(Screen.Player, s.screen)
        // entered anew, the old way back is forgotten
        s = s.go(UiEvent.Pod(PodView.Found)).first; assertEquals(Screen.Player, s.go(hw(R1Event.Back)).first.screen)
        // the sheet over a list: back closes the sheet, not the list
        val over = s.pull(); assertEquals(PodView.Found, over.go(hw(R1Event.Back)).first.pod); assertEquals(Screen.Podcasts, over.go(hw(R1Event.Back)).first.screen)
    }

    @Test fun `a long spin runs through a long list, a short list goes row by row`() {
        val long = start.copy(screen = Screen.Podcasts, pageRows = 100)
        assertEquals(listOf(1, 1, 3, 6), listOf(0, 7, 8, 16).map { wheelRows(long, it) })
        assertEquals(3, wheelRows(long.copy(pageRows = 20), 40))
        assertEquals(1, wheelRows(long.copy(pageRows = 14), 40)); assertEquals(1, wheelRows(long.pull(), 40)); assertEquals(1, wheelRows(long.copy(screen = Screen.Settings), 40))
    }

    @Test fun `every genre shown has its tag`() {
        val g = io.github.sirruf.ember.radio.Genres
        for ((ru, tag) in g.shown) { assertEquals(tag, g.tag(ru)); assertEquals(tag, g.tag(tag)) }
    }
}
