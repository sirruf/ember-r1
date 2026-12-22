package io.github.sirruf.ember

import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.HEADER
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.app.routeKey
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 1 invariants: rows by id, the press runs the row it was on, «press again», the header row, back restores. */
class PageTest {
    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this; var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)
    private val radio = UiState(screen = Screen.Radio)
    private fun rows(s: UiState, vararg ids: String, focus: String? = null, danger: Set<String> = emptySet()) =
        UiEvent.PageRows(ids.size, ids.toList(), routeKey(s), danger, focus)

    @Test fun `a row coming in above keeps the selection on its row`() {
        val (s, _) = radio.go(rows(radio, "pod", "find", "st:a", "st:b", focus = "st:a"))
        assertEquals(2, s.pageIndex)
        val (t, _) = s.go(rows(s, "pod", "find", "rec", "st:a", "st:b"))
        assertEquals(3, t.pageIndex) // still st:a
        // and the press runs st:a, by id
        assertEquals(listOf<Effect>(Effect.RunRow("Radio", "st:a")), t.go(hw(R1Event.Press)).second)
    }

    @Test fun `stations loading late - the page goes to its focus until the person moves`() {
        val (s, _) = radio.go(rows(radio, "pod", "find"))
        assertEquals(0, s.pageIndex)
        assertEquals(2, s.go(rows(s, "pod", "find", "st:a", focus = "st:a")).first.pageIndex)
        val moved = s.go(hw(R1Event.WheelDown)).first
        assertEquals(1, moved.go(rows(moved, "pod", "find", "st:a", focus = "st:a")).first.pageIndex)
    }

    @Test fun `a report drawn for another route changes nothing`() {
        val (s, _) = radio.go(rows(radio, "a", "b"))
        val stale = UiEvent.PageRows(5, listOf("x", "y", "z", "u", "v"), "settings/Wifi")
        assertEquals(s, s.go(stale).first)
    }

    @Test fun `a dangerous row asks a second press, the wheel or time drops the question`() {
        val wifi = UiState(screen = Screen.Settings2(SettingsPage.Wifi))
        val (s, _) = wifi.go(rows(wifi, "net", "forget:x", danger = setOf("forget:x")), hw(R1Event.WheelDown))
        val (asked, fx) = s.go(hw(R1Event.Press))
        assertEquals("forget:x", asked.confirm); assertTrue(fx.isEmpty())
        assertEquals(listOf<Effect>(Effect.RunRow("settings/Wifi", "forget:x")), asked.go(hw(R1Event.Press)).second)
        assertNull(asked.go(hw(R1Event.WheelUp)).first.confirm)
        assertNull(asked.go(UiEvent.ConfirmExpire).first.confirm)
        assertNull(asked.go(hw(R1Event.LongStart)).first.confirm)
        // the question survives the flash going away and the list being reported again
        assertEquals("forget:x", asked.go(UiEvent.ClearFlash, rows(asked, "net", "forget:x", danger = setOf("forget:x"))).first.confirm)
        // after the wheel dropped it, one press only asks again
        val again = asked.go(hw(R1Event.WheelUp), hw(R1Event.WheelDown), hw(R1Event.Press))
        assertTrue(again.second.isEmpty()); assertEquals("forget:x", again.first.confirm)
        // touch: first tap asks, second runs
        val (tapped, _) = s.go(UiEvent.TapRow("settings/Wifi", "forget:x"))
        assertEquals("forget:x", tapped.confirm)
        assertEquals(listOf<Effect>(Effect.RunRow("settings/Wifi", "forget:x")), tapped.go(UiEvent.TapRow("settings/Wifi", "forget:x")).second)
    }

    @Test fun `above the first row is the header, its press goes back, one more click up is the edge`() {
        val (s, _) = radio.go(rows(radio, "find", "rec"), hw(R1Event.WheelUp))
        assertEquals(-1, s.pageIndex)
        assertEquals(-1, s.go(hw(R1Event.WheelUp)).first.pageIndex)
        assertEquals(0, s.go(hw(R1Event.WheelDown)).first.pageIndex)
        val back = s.go(hw(R1Event.Press)).first
        assertEquals(Screen.Player, back.screen); assertEquals(0, back.pageIndex) // the radio lives in «Плеер»
        // a page with only a dangerous row opens on its header
        val pair = UiState(screen = Screen.Settings2(SettingsPage.Server))
        assertEquals(-1, pair.go(UiEvent.PageRows(1, listOf("unpair"), routeKey(pair), setOf("unpair"), HEADER)).first.pageIndex)
        // the settings list too
        val set = UiState(screen = Screen.Settings).go(hw(R1Event.WheelUp)).first
        assertEquals(-1, set.settingsIndex); assertEquals(Screen.Clock, set.go(hw(R1Event.Press)).first.screen)
    }

    @Test fun `back returns to the row it left`() {
        val home = UiState(screen = Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh))
        val (s, _) = home.go(rows(home, "c:0", "c:1", "d:5"), hw(R1Event.WheelDown), hw(R1Event.WheelDown))
        assertEquals(2, s.pageIndex)
        val chat = s.go(UiEvent.MeshOpen(io.github.sirruf.ember.app.MeshView.Chat("d:5"))).first
        val (backHome, _) = chat.go(UiEvent.SwipeBack)
        val (r, _) = backHome.go(rows(backHome, "c:0", "c:1", "d:5"))
        assertEquals(2, r.pageIndex)
        // arriving another way (not back) starts at the top
        val fresh = UiState(screen = Screen.Clock, selMemory = r.selMemory).copy(screen = home.screen)
        assertEquals(0, fresh.go(rows(fresh, "c:0", "c:1", "d:5")).first.pageIndex)
    }

    @Test fun `leaving a screen drops its rows and the question`() {
        val wifi = UiState(screen = Screen.Settings2(SettingsPage.Wifi))
        val (s, _) = wifi.go(rows(wifi, "forget:x", danger = setOf("forget:x")), hw(R1Event.Press))
        assertEquals("forget:x", s.confirm)
        val (out, _) = s.go(UiEvent.SwipeBack)
        assertNull(out.confirm); assertTrue(out.pageIds.isEmpty()); assertNull(out.pageRoute)
    }

    @Test fun `a page that reports no ids keeps the old press counter`() {
        val alarms = UiState(screen = Screen.Alarms).go(UiEvent.PageRows(3))
        val (s, fx) = alarms.first.go(hw(R1Event.Press))
        assertEquals(1, s.pagePress); assertTrue(fx.isEmpty())
    }
}
