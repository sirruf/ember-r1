package io.github.sirruf.ember

import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.app.routeKey
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.tools.Repeat
import io.github.sirruf.ember.tools.nextRing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Stage 2: items open in their own view, the press opens their menu, deleting is a menu row with «press again». */
class ItemTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private fun rows(s: UiState, vararg ids: String, focus: String? = null, danger: Set<String> = emptySet()) =
        UiEvent.PageRows(ids.size, ids.toList(), routeKey(s), danger, focus)

    @Test fun `a note opens whole, the press opens its menu, back walks menu - note - list`() {
        val list = UiState(screen = Screen.Notes)
        val (l, _) = list.go(rows(list, "note:1", "note:2", focus = "note:2"))
        val (n, _) = l.go(UiEvent.OpenItem("note:2"))
        assertEquals("notes/note:2", routeKey(n))
        // the wheel reads the note, never deletes
        val (r, _) = n.go(hw(R1Event.WheelUp))
        assertEquals(1, r.pageNudge)
        val (m, _) = r.go(hw(R1Event.Press))
        assertEquals("notes/note:2/menu", routeKey(m))
        val (back1, _) = m.go(hw(R1Event.Back))
        assertEquals("notes/note:2", routeKey(back1))
        val (back2, _) = back1.go(hw(R1Event.Back))
        assertEquals("notes", routeKey(back2))
        // and the list comes back on the note it was on
        val (again, _) = back2.go(rows(back2, "note:1", "note:2"))
        assertEquals(1, again.pageIndex)
    }

    @Test fun `delete in a menu asks first, then runs by id`() {
        val m = UiState(screen = Screen.Notes, item = "note:2", itemMenu = true)
        val (s, _) = m.go(rows(m, "delete", danger = setOf("delete"), focus = "delete"))
        val (asked, fx1) = s.go(hw(R1Event.Press))
        assertEquals("delete", asked.confirm)
        assertTrue(fx1.isEmpty())
        val (_, fx2) = asked.go(hw(R1Event.Press))
        assertEquals(listOf<Effect>(Effect.RunRow("notes/note:2/menu", "delete")), fx2)
        // the wheel says no
        val (no, fxNo) = asked.go(hw(R1Event.WheelDown))
        assertNull(no.confirm)
        assertTrue(fxNo.none { it is Effect.RunRow })
    }

    @Test fun `the header above a menu closes it`() {
        val p = UiState(screen = Screen.Photos, pageEdit = true, pageIndex = 3)
        val (m, _) = p.go(hw(R1Event.Press))
        assertTrue(m.itemMenu)
        assertEquals("3", m.item) // the photo it was on waits
        val (s, _) = m.go(rows(m, "ask", "delete", focus = "ask"))
        assertEquals(0, s.pageIndex) // the first action, as in every menu of the press
        val (b, fx) = s.go(hw(R1Event.WheelUp), hw(R1Event.Press))
        assertFalse(b.itemMenu)
        assertTrue(b.pageEdit)
        assertEquals(3, b.pageIndex)
        assertTrue(fx.none { it is Effect.RunRow })
    }

    @Test fun `an alarm's time under the wheel - the wheel nudges, the press is done`() {
        val a = UiState(screen = Screen.Alarms).go(UiEvent.OpenItem("a:4", menu = true, edit = true)).first
        assertEquals("alarms/a:4/menu", routeKey(a))
        val (w, _) = a.go(hw(R1Event.WheelUp), hw(R1Event.WheelUp))
        assertEquals(2, w.pageNudge)
        val (d, _) = w.go(hw(R1Event.Press))
        assertFalse(d.pageEdit)
        assertEquals("a:4", d.item)
        val (b, _) = d.go(hw(R1Event.Back))
        assertNull(b.item)
        assertEquals(Screen.Alarms, b.screen)
    }

    @Test fun `in the dictaphone the hold is the voice, unless it records`() {
        val r = UiState(screen = Screen.Recorder)
        val (v, fx) = r.go(hw(R1Event.LongStart))
        assertEquals(Screen.Recorder, v.screen); assertTrue(v.voice)
        assertTrue(fx.contains(Effect.StartListening))
        val (busy, fx2) = r.copy(recBusy = true).go(hw(R1Event.LongStart))
        assertEquals(Screen.Recorder, busy.screen)
        assertTrue(fx2.isEmpty())
        assertTrue(busy.flash != null)
    }

    @Test fun `a transcript - the press opens its menu, not the list`() {
        val r = UiState(screen = Screen.Recorder, recOpen = 7L)
        val (m, _) = r.go(hw(R1Event.Press))
        assertEquals("recorder/7/menu", routeKey(m))
        val (b, _) = m.go(hw(R1Event.Back))
        assertEquals("recorder/7", routeKey(b))
    }

    @Test fun `in an open note the hold asks about it, in the list it dictates`() {
        for (menu in listOf(false, true)) {
            val v = UiState(screen = Screen.Notes, item = "note:1", itemMenu = menu).go(hw(R1Event.LongStart)).first
            assertTrue(v.voice); assertEquals("note:1", v.item) // the note stays open under the panel
            val (asked, fx) = v.go(UiEvent.SpeechFinal("переведи"))
            assertEquals("переведи", asked.chat.single().text); assertTrue(fx.single() is Effect.Chat); assertEquals("note:1", asked.item)
            assertTrue(v.go(UiEvent.SpeechFinal("переведи", refining = true), UiEvent.SpeechRefined("Переведи")).second.single() is Effect.Chat)
        }
        assertFalse(UiState(screen = Screen.Notes).go(hw(R1Event.LongStart)).first.voice)
    }

    @Test fun `leaving the screen closes the item`() {
        val n = UiState(screen = Screen.Notes, item = "note:1", itemMenu = true)
        val (c, _) = n.go(hw(R1Event.Double))
        assertNull(c.item)
        assertFalse(c.itemMenu)
    }

    @Test fun `the assistant's delete waits for the press, the wheel says no`() {
        val c = UiState(screen = Screen.Chat).go(UiEvent.ToolAsk("Забыть «кофе»?")).first
        val (yes, fx) = c.go(hw(R1Event.Press))
        assertNull(yes.toolAsk)
        assertEquals(listOf<Effect>(Effect.ToolAnswer(true)), fx)
        val (no, fxNo) = c.go(hw(R1Event.WheelUp))
        assertNull(no.toolAsk)
        assertTrue(fxNo.contains(Effect.ToolAnswer(false)))
        // and the press does not also open the chat's menu
        assertFalse(yes.chatMenu)
    }

    @Test fun `the assistant's delete - a hold to ask again says no`() {
        val c = UiState(screen = Screen.Chat).go(UiEvent.ToolAsk("?")).first
        val (s, fx) = c.go(hw(R1Event.LongStart))
        assertNull(s.toolAsk)
        assertTrue(fx.contains(Effect.ToolAnswer(false)))
        assertTrue(s.listen is ListenPhase.Recording)
    }

    @Test fun `repeating alarms ring on their next day`() {
        val z = ZoneOffset.UTC
        fun ms(t: LocalDateTime) = t.toInstant(z).toEpochMilli()
        val friday7 = LocalDateTime.of(2026, 12, 18, 7, 0) // a Friday
        val fridayNoon = ms(LocalDateTime.of(2026, 12, 18, 12, 0))
        assertEquals(ms(friday7.plusDays(1)), nextRing(ms(friday7), Repeat.Daily, fridayNoon, z))
        assertEquals(ms(friday7.plusDays(3)), nextRing(ms(friday7), Repeat.Weekdays, fridayNoon, z)) // Monday
        assertEquals(ms(friday7.plusDays(1)), nextRing(ms(friday7), Repeat.Once, fridayNoon, z))
        // before the time today: today
        assertEquals(ms(friday7), nextRing(ms(friday7.minusDays(2)), Repeat.Daily, ms(LocalDateTime.of(2026, 12, 18, 6, 0)), z))
    }
}
