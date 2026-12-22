package io.github.sirruf.ember

import io.github.sirruf.ember.app.ChatMsg
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SheetAt
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 3: the voice panel over the screen, the chat's turns, the map offer. */
class VoiceTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private val radio = UiState(screen = Screen.Radio, deck = DeckId.of(false, setOf(io.github.sirruf.ember.accessory.AccKind.Mesh)))
    private fun asked(s: UiState = radio) = s.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("погода")).first

    @Test fun `a refused hold keeps its hint after the release`() {
        val s = radio.go(hw(R1Event.LongStart), UiEvent.SpeechFailed("busy"), UiEvent.Note("mic"), hw(R1Event.LongEnd)).first
        assertEquals("mic", s.flash)
        assertEquals(null, s.listen)
    }

    @Test fun `the panel keeps the screen, the wheel reads the answer, back closes it`() {
        val a = asked().go(UiEvent.ChatReply("Солнце", turn = 1)).first
        assertEquals(Screen.Radio, a.screen); assertTrue(a.voice)
        assertEquals(1, a.go(hw(R1Event.WheelUp)).first.chatScroll)
        assertEquals(0, a.go(hw(R1Event.WheelUp)).first.pageIndex) // the radio's selection is not touched
        val closed = a.go(hw(R1Event.Back)).first
        assertFalse(closed.voice); assertEquals(Screen.Radio, closed.screen)
        // the question and the answer stay in the chat
        assertEquals(listOf("погода", "Солнце"), closed.chat.map { it.text })
    }

    @Test fun `pulled up or pressed, the panel becomes the chat, and back goes where the question was asked`() {
        val a = asked().go(UiEvent.ChatReply("Солнце", turn = 1)).first
        for (e in listOf(hw(R1Event.Press), UiEvent.VoiceAt(SheetAt.Full))) {
            val up = a.go(e).first
            assertEquals(Screen.Radio, up.screen); assertTrue(up.voice); assertTrue(up.voiceFull) // still rising
            assertTrue(up.go(UiEvent.VoiceClose).first.voice)
            assertFalse(up.go(UiEvent.VoiceAt(SheetAt.Mini)).first.voiceFull) // caught and put back
            val chat = up.go(UiEvent.VoiceLanded).first
            assertEquals(Screen.Chat, chat.screen); assertFalse(chat.voice); assertFalse(chat.voiceFull)
            assertEquals(Screen.Radio, chat.go(hw(R1Event.Back)).first.screen)
            // a key on the way is for the chat already
            assertEquals(1, up.go(hw(R1Event.WheelUp)).first.let { assertEquals(Screen.Chat, it.screen); it.chatScroll })
            assertEquals(Screen.Radio, up.go(UiEvent.SwipeBack).first.screen)
        }
        assertFalse(a.go(UiEvent.VoiceAt(SheetAt.Closed)).first.voice)
        // while it listens the finger does not move it
        val rec = radio.go(hw(R1Event.LongStart)).first
        assertEquals(rec, rec.go(UiEvent.VoiceAt(SheetAt.Closed)).first); assertEquals(rec, rec.go(UiEvent.VoiceAt(SheetAt.Full)).first)
        assertEquals(a, a.go(UiEvent.VoiceLanded).first)
    }

    @Test fun `pulled down with a question about deleting, it is a no`() {
        val (s, fx) = asked().go(UiEvent.ToolAsk("Удалить?"), UiEvent.VoiceAt(SheetAt.Closed))
        assertFalse(s.voice); assertNull(s.toolAsk); assertEquals(listOf<Effect>(Effect.ToolAnswer(false)), fx)
    }

    @Test fun `music the assistant started - the panel gives way to the mini-player`() {
        val a = asked().go(UiEvent.VoicePlays(1), UiEvent.ChatReply("Играет джаз", turn = 1)).first
        assertEquals(SheetAt.Mini, a.go(UiEvent.VoiceClose).first.player)
        assertEquals(SheetAt.Closed, a.go(hw(R1Event.Back)).first.player) // closed by the person: nothing more comes
        assertEquals(SheetAt.Closed, asked().go(UiEvent.ChatReply("Солнце", turn = 1), UiEvent.VoiceClose).first.player)
        assertFalse(asked().go(UiEvent.VoicePlays(0)).first.voicePlays) // an older question
        assertFalse(a.go(hw(R1Event.LongStart)).first.voicePlays) // the next question starts anew
        // in the camera there is no player
        assertEquals(SheetAt.Closed, a.copy(screen = Screen.Camera(Screen.Clock)).go(UiEvent.VoiceClose).first.player)
    }

    @Test fun `an answer for an older question is dropped`() {
        val a = asked()
        val again = a.go(UiEvent.ChatCancel).first
        assertFalse(again.chatBusy)
        val late = again.go(UiEvent.ChatReply("поздно", turn = 1)).first
        assertTrue(late.chat.none { it.text == "поздно" })
        // a new question: only its own answer lands
        val b = again.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("а завтра")).first
        assertEquals(b.chat, b.go(UiEvent.ChatReply("старый", turn = 1)).first.chat)
        assertEquals("дождь", b.go(UiEvent.ChatReply("дождь", turn = b.chatTurn)).first.chat.last().text)
    }

    @Test fun `the assistant offers a map - the press opens it, nothing jumps while the answer is read`() {
        val a = asked().go(UiEvent.ChatOffer(UiEvent.MapShow(emptyList())), UiEvent.ChatReply("Вот", turn = 1)).first
        assertEquals(Screen.Radio, a.screen)
        val map = a.go(hw(R1Event.Press)).first
        assertEquals(Screen.Map, map.screen); assertFalse(map.voice); assertNull(map.chatOffer)
    }

    @Test fun `a route asked by voice - the map opens when the panel leaves, or takes it at once if it is open`() {
        val show = UiEvent.MapShow(listOf(io.github.sirruf.ember.ui.MapPin(1.0, 2.0, "Trader Joe's")))
        val a = asked().go(UiEvent.ChatOffer(show), UiEvent.ChatReply("9 минут", turn = 1)).first
        val map = a.go(UiEvent.VoiceClose).first
        assertEquals(Screen.Map, map.screen); assertEquals(show.pins, map.mapPins); assertFalse(map.voice); assertNull(map.chatOffer)
        // closed by the person: they stay, the chat keeps the offer
        val back = a.go(hw(R1Event.Back)).first
        assertEquals(Screen.Radio, back.screen); assertEquals(show, back.chatOffer)
        // over the map: at once, under the panel, which then just leaves
        val on = asked(radio.copy(screen = Screen.Map)).go(UiEvent.ChatOffer(show)).first
        assertEquals(show.pins, on.mapPins); assertTrue(on.voice); assertTrue(on.voiceShown); assertNull(on.chatOffer)
        val left = on.go(UiEvent.ChatReply("9 минут", turn = 1), UiEvent.VoiceClose).first
        assertEquals(Screen.Map, left.screen); assertEquals(show.pins, left.mapPins); assertFalse(left.voice); assertFalse(left.voiceShown)
    }

    @Test fun `the panel closes by itself only when nothing waits`() {
        val rec = radio.go(hw(R1Event.LongStart)).first
        assertTrue(rec.go(UiEvent.VoiceClose).first.voice) // still recording
        val a = asked().go(UiEvent.ChatReply("Солнце", turn = 1)).first
        assertFalse(a.go(UiEvent.VoiceClose).first.voice)
    }

    @Test fun `SOS from the panel closes it`() {
        val rec = radio.go(hw(R1Event.LongStart)).first
        val sos = rec.go(hw(R1Event.Triple)).first
        assertTrue(sos.sos); assertFalse(sos.voice)
    }

    @Test fun `retry asks the failed question again, without a copy`() {
        val chat = UiState(screen = Screen.Chat, chat = listOf(ChatMsg(true, "q"), ChatMsg(false, "нет связи", failed = true)))
        val (r, fx) = chat.go(UiEvent.ChatRetry)
        assertEquals(listOf("q"), r.chat.map { it.text })
        assertTrue(r.chatBusy)
        assertEquals(1, fx.filterIsInstance<Effect.Chat>().size)
    }

    @Test fun `in the chat menu hold asks at once`() {
        val m = UiState(screen = Screen.Chat, chat = listOf(ChatMsg(true, "q"), ChatMsg(false, "a"))).go(hw(R1Event.Press)).first
        assertTrue(m.chatMenu)
        val (s, fx) = m.go(hw(R1Event.LongStart))
        assertFalse(s.chatMenu); assertTrue(fx.contains(Effect.StartListening)); assertFalse(s.voice)
    }
}

class QueueTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private val chat = UiState(screen = Screen.Chat)

    @Test fun `offline - the question waits, goes when the link is back, and the model hears how late`() {
        val (a, _) = chat.go(UiEvent.ChatText("поставь таймер на 5 минут"))
        val q = a.go(UiEvent.ChatQueued(a.chatTurn, at = 1_000)).first
        assertFalse(q.chatBusy); assertEquals(1_000L, q.chat.last().queuedAt)
        val (sent, fx) = q.go(UiEvent.ChatFlush(now = 1_000 + 3 * 60_000))
        assertTrue(sent.chatBusy); assertNull(sent.chat.last().queuedAt)
        assertEquals(3, (fx.single() as Effect.Chat).lateMin)
    }

    @Test fun `offline - a question older than 10 minutes is not asked, three wait at most`() {
        var s = chat
        repeat(4) { i -> s = s.go(UiEvent.ChatText("q$i")).first.let { it.go(UiEvent.ChatQueued(it.chatTurn, at = i.toLong())).first } }
        assertEquals(3, s.chat.count { it.queuedAt != null })
        assertTrue(s.chat.first().failed)
        val (late, fx) = s.go(UiEvent.ChatFlush(now = 11 * 60_000L))
        assertTrue(fx.isEmpty()); assertFalse(late.chatBusy)
        assertTrue(late.chat.none { it.queuedAt != null })
    }
}
