package io.github.sirruf.ember

import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SmsView
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.phone.CallNow
import io.github.sirruf.ember.phone.CallPhase
import io.github.sirruf.ember.sms.Sms
import io.github.sirruf.ember.sms.SmsThread
import io.github.sirruf.ember.ui.callRows
import io.github.sirruf.ember.ui.callTime
import io.github.sirruf.ember.ui.smsWhen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Messages and calls: where the wheel and the button go, numbers as typed, one conversation per number. */
class PhoneTest {
    private fun UiState.go(vararg es: UiEvent) = es.fold(this to emptyList<Effect>()) { (s, _), e -> reduce(s, e) }
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private val chat = UiState(screen = Screen.Sms, sms = SmsView.Chat("+15551234567"))

    @Test fun `Messages is on the home right under the assistant`() {
        assertEquals(DeckId.Messages, DeckId.base[1])
        val (s, _) = UiState(deck = DeckId.base, deckIndex = 1).go(hw(R1Event.Press))
        assertEquals(Screen.Sms, s.screen); assertEquals(SmsView.Home, s.sms)
    }

    @Test fun `in a conversation the press opens the menu, back closes it, then the list, then home`() {
        val (m, _) = chat.go(hw(R1Event.Press))
        assertTrue(m.itemMenu)
        val (c, _) = m.go(UiEvent.SwipeBack)
        assertEquals(false, c.itemMenu); assertEquals(chat.sms, c.sms)
        assertEquals(SmsView.Home, c.go(UiEvent.SwipeBack).first.sms)
        assertEquals(Screen.Clock, c.go(UiEvent.SwipeBack, UiEvent.SwipeBack).first.screen)
    }

    @Test fun `a dictated text goes as SMS on the press, the wheel drops it`() {
        val (rec, fx) = chat.go(hw(R1Event.LongStart))
        assertTrue(rec.listen is ListenPhase.Recording); assertTrue(Effect.StartListening in fx)
        val (conf, _) = rec.go(UiEvent.SpeechFinal("Буду в семь"))
        assertTrue(conf.listen is ListenPhase.Confirm)
        val (sent, out) = conf.go(hw(R1Event.Press))
        assertNull(sent.listen)
        assertEquals(listOf(Effect.SmsSend("+15551234567", "Буду в семь")), out)
        assertNull(conf.go(hw(R1Event.WheelDown)).first.listen)
        assertEquals(emptyList<Effect>(), conf.go(hw(R1Event.WheelDown)).second)
    }

    @Test fun `a notification of a text opens its conversation`() {
        val s = UiState().go(UiEvent.Note("✉ +1 555: hi", log = true, mesh = "sms:+1555")).first
            .copy(shade = true, shadeIndex = io.github.sirruf.ember.app.ShadeRow.Log.ordinal, logIndex = 0)
        val (o, _) = s.go(hw(R1Event.Press))
        assertEquals(Screen.Sms, o.screen); assertEquals(SmsView.Chat("+1555"), o.sms)
    }

    @Test fun `a call comes over any screen, holds back and returns when it ends`() {
        val from = UiState(screen = Screen.Notes)
        val (c, _) = from.go(UiEvent.CallShow)
        assertEquals(Screen.Call(Screen.Notes), c.screen)
        assertEquals(c.screen, c.go(UiEvent.SwipeBack).first.screen)
        assertEquals(c.screen, c.go(hw(R1Event.LongStart)).first.screen)
        assertEquals(c.screen, c.go(UiEvent.SmsOpen(SmsView.Home)).first.screen)
        assertEquals(Screen.Notes, c.go(UiEvent.CallGone).first.screen)
    }

    @Test fun `the call screen offers answer first while ringing, hang up first while talking`() {
        assertEquals(listOf("answer", "reject"), callRows(CallNow("1", CallPhase.Ringing, true)))
        assertEquals(listOf("hangup", "mute", "volume"), callRows(CallNow("1", CallPhase.Active, false)))
        assertEquals(listOf("hangup", "mute", "volume", "speaker"), callRows(CallNow("1", CallPhase.Active, false, earpiece = true)))
        assertEquals(emptyList<String>(), callRows(CallNow("1", CallPhase.Ended, false)))
        assertEquals("00:07", callTime(7_400)); assertEquals("04:12", callTime(252_000)); assertEquals("1:02:03", callTime(3_723_000))
    }

    @Test fun `numbers as typed`() {
        assertEquals("+15551234567", Sms.cleanNumber(" +1 (555) 123-45 67 "))
        assertEquals("*611#", Sms.cleanNumber("*611#"))
        assertNull(Sms.cleanNumber("12")); assertNull(Sms.cleanNumber("hello")); assertNull(Sms.cleanNumber("1+555"))
    }

    @Test fun `threads of one number written two ways are one conversation`() {
        val same = { a: String, b: String -> a.takeLast(10) == b.takeLast(10) }
        val ts = listOf(SmsThread("+15551234567", listOf(1), "new", 3, 1, false), SmsThread("5551234567", listOf(2), "old", 2, 2, false),
            SmsThread("611", listOf(3), "x", 1, 0, true))
        val m = Sms.merge(ts, same)
        assertEquals(2, m.size); assertEquals(listOf(1L, 2L), m[0].ids); assertEquals(3, m[0].unread); assertEquals("new", m[0].last)
    }

    @Test fun `times in the list`() {
        val day = LocalDate.of(2026, 12, 21)
        val at = { d: LocalDate, h: Int -> d.atTime(h, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
        assertEquals("14:05", smsWhen(at(day, 14), day)); assertEquals("19.12", smsWhen(at(day.minusDays(2), 9), day))
    }
}
