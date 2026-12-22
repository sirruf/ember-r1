package io.github.sirruf.ember

import io.github.sirruf.ember.app.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PagesTest {
    private fun on(s: Screen) = UiState(screen = s)

    @Test fun `a menu is the same page, an opened item is another`() {
        val list = on(Screen.Notes); val note = list.copy(item = "note:1")
        assertEquals(pageKey(note), pageKey(note.copy(itemMenu = true)))
        assertTrue(pageKey(list) != pageKey(note))
        assertEquals(pageKey(on(Screen.Alarms)), pageKey(on(Screen.Alarms).copy(item = "a", itemMenu = true)))
        assertEquals(pageKey(on(Screen.Chat)), pageKey(on(Screen.Chat).copy(chatMenu = true)))
    }

    @Test fun `under the finger is what back would show, and nothing where back stays on the page`() {
        assertEquals(Screen.Clock, peekBack(on(Screen.Notes))!!.screen)
        assertNull(peekBack(on(Screen.Notes).copy(item = "note:1"))!!.item)
        assertEquals(Screen.Settings, peekBack(on(Screen.Settings2(SettingsPage.Wifi)))!!.screen)
        assertEquals(Screen.Player, peekBack(on(Screen.Radio))!!.screen)
        for (s in listOf(on(Screen.Clock), on(Screen.Welcome), on(Screen.Notes).copy(item = "note:1", itemMenu = true), on(Screen.Notes).copy(shade = true),
            on(Screen.Notes).copy(player = SheetAt.Mini), on(Screen.Notes).copy(voice = true), on(Screen.Notes).copy(sos = true))) assertNull(s.toString(), peekBack(s))
    }

    @Test fun `the way back and the way on`() {
        val list = on(Screen.Notes); val note = list.copy(item = "note:1")
        assertTrue(goesBack(note, list)); assertFalse(goesBack(list, note))
        assertTrue(goesBack(note.copy(itemMenu = true), list)) // deleted from its menu
        assertTrue(goesBack(list, on(Screen.Clock))); assertFalse(goesBack(on(Screen.Clock), list))
        assertFalse(goesBack(on(Screen.Chat), on(Screen.Map)))
    }

    @Test fun `far or fast enough it leaves, a flick back brings it home`() {
        assertTrue(pageLeaves(200f, 0f, 480f, 600f)); assertFalse(pageLeaves(100f, 0f, 480f, 600f))
        assertTrue(pageLeaves(40f, 900f, 480f, 600f)); assertFalse(pageLeaves(300f, -900f, 480f, 600f))
        assertTrue(pageLeaves(-40f, -900f, 480f, 600f)); assertFalse(pageLeaves(0f, 900f, 480f, 600f))
    }

    @Test fun `the rows reported under the finger are the page's own after it`() {
        fun rows(vararg id: String, focus: String? = null) = UiEvent.PageRows(id.size, id.toList(), "notes", focus = focus)
        var s = reduce(on(Screen.Notes), rows("note:1", "note:2", "note:3", focus = "note:2")).first
        s = reduce(s, UiEvent.OpenItem("note:2")).first
        val under = reduce(peekBack(s)!!, rows("note:1", "note:2", "note:3")).first
        assertEquals(1, under.pageIndex)
        val back = reduce(reduce(s, UiEvent.SwipeBack).first, rowsOf(under)!!).first
        assertEquals(1, back.pageIndex); assertEquals(under.pageIds, back.pageIds); assertEquals("notes", back.pageRoute)
        assertNull(rowsOf(peekBack(s)!!)) // nothing reported yet
    }
}
