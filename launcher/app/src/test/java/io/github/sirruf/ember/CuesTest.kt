package io.github.sirruf.ember

import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.cueFor
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CuesTest {
    private fun cue(s: UiState, e: UiEvent): Cue? = reduce(s, e).let { (next, fx) -> cueFor(s, next, e, fx) }
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private val clock = UiState()
    private val settings = UiState(screen = Screen.Settings)

    @Test fun `wheel ticks, and bumps at the end of a list`() {
        assertEquals(Cue.Tick, cue(settings, hw(R1Event.WheelDown)))
        assertEquals(Cue.Tick, cue(settings, hw(R1Event.WheelUp)))   // onto the header «‹ Настройки»
        assertEquals(Cue.TickEdge, cue(settings.copy(settingsIndex = -1), hw(R1Event.WheelUp))) // already at the top
        assertEquals(Cue.Tick, cue(clock, hw(R1Event.WheelDown)))     // home deck
        assertEquals(Cue.TickEdge, cue(clock, hw(R1Event.WheelUp)))
        // A leftover flash does not turn the bump into a tick.
        assertEquals(Cue.TickEdge, cue(settings.copy(flash = "x", settingsIndex = -1), hw(R1Event.WheelUp)))
        assertTrue(Cue.Tick.wheel && Cue.TickEdge.wheel && !Cue.Select.wheel)
    }

    @Test fun `press selects, back goes back, nothing to go back to is silent`() {
        assertEquals(Cue.Select, cue(clock, hw(R1Event.Press)))
        assertEquals(Cue.Back, cue(settings, hw(R1Event.Back)))
        assertEquals(Cue.Back, cue(settings, UiEvent.SwipeBack))
        assertNull(cue(clock, hw(R1Event.Back)))
        assertNull(cue(clock, UiEvent.SwipeBack))
    }

    @Test fun `camera shutter`() {
        val cam = UiState(screen = Screen.Camera(Screen.Clock))
        assertEquals(Cue.Shutter, cue(cam, hw(R1Event.Press)))
        assertEquals(Cue.Select, cue(clock, hw(R1Event.Double)))
    }

    @Test fun `voice start, end, cancel`() {
        assertEquals(Cue.ListenStart, cue(clock, hw(R1Event.LongStart)))
        val rec = UiState(screen = Screen.Chat, listen = ListenPhase.Recording(""))
        assertEquals(Cue.ListenEnd, cue(rec, hw(R1Event.LongEnd)))
        assertEquals(Cue.Cancel, cue(rec, hw(R1Event.WheelUp)))
        assertEquals(Cue.Cancel, cue(rec, hw(R1Event.Back)))
        // Cleaning the draft on the server, then the wheel: cancelled without a mic effect.
        val confirm = UiState(screen = Screen.Chat, listen = ListenPhase.Confirm("hi"))
        assertEquals(Cue.Cancel, cue(confirm, hw(R1Event.WheelDown)))
        assertNull(cue(rec, UiEvent.SpeechPartial("при")))
    }

    @Test fun `nothing heard or not recognized is an error`() {
        val rec = UiState(screen = Screen.Chat, listen = ListenPhase.Recording(""))
        assertEquals(Cue.Error, cue(rec, UiEvent.SpeechFinal("")))
        assertEquals(Cue.Error, cue(rec, UiEvent.SpeechFailed("x")))
        assertNull(cue(clock, UiEvent.SpeechFailed("x"))) // not listening: no sound
    }

    @Test fun `answer arrives or fails`() {
        val busy = UiState(screen = Screen.Chat, chatBusy = true)
        assertEquals(Cue.Answer, cue(busy, UiEvent.ChatReply("ok")))
        assertEquals(Cue.Error, cue(busy, UiEvent.ChatReply(null, "offline")))
        assertNull(cue(UiState(screen = Screen.Chat), UiEvent.ChatReply("late"))) // nobody waits for it
    }

    @Test fun `notes from outside flash, quiet events stay quiet`() {
        assertEquals(Cue.Flash, cue(clock, UiEvent.Note("Снято")))
        assertNull(cue(clock, UiEvent.ClearFlash))
        assertNull(cue(settings, UiEvent.PageRows(3)))
        assertNull(cue(clock, UiEvent.Deck(io.github.sirruf.ember.app.DeckId.of(portal = true))))
    }
}
