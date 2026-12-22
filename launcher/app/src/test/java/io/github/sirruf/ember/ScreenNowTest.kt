package io.github.sirruf.ember

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.app.MeshView
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.radio.RadioState
import io.github.sirruf.ember.radio.Station
import io.github.sirruf.ember.recorder.Recording
import io.github.sirruf.ember.tools.Note
import io.github.sirruf.ember.tools.ScreenData
import io.github.sirruf.ember.tools.ScreenNow
import io.github.sirruf.ember.ui.MapPin
import io.github.sirruf.ember.ui.MapRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the assistant is told about the open screen. */
class ScreenNowTest {
    private val d = ScreenData(note = { if (it == 7) Note(7, 0, "молоко") else null },
        recording = { if (it == 3L) Recording(3, 1000, title = "Планёрка", summary = "решили", parts = listOf("слово ".repeat(2000))) else null })
    private fun line(s: UiState, x: ScreenData = d) = ScreenNow.line(s, x)

    @Test fun `the route on the map comes with its end, also from the chat opened over it`() {
        val map = UiState(screen = Screen.Map, mapPins = listOf(MapPin(36.8, -119.79, "Trader Joe's")), mapRoute = MapRoute(doubleArrayOf(), 9100, 540, "car", emptyList()))
        val l = line(map)
        assertTrue(l, "Trader Joe's (lat 36.80000, lon -119.79000)" in l && "9.1" in l)
        assertEquals(l, line(map.copy(screen = Screen.Chat, chatFrom = Screen.Map)))
        assertEquals("", line(map.copy(screen = Screen.Chat, chatFrom = Screen.Clock)))
    }

    @Test fun `a note and a recording - only the open one, and not too much`() {
        val n = line(UiState(screen = Screen.Notes, item = "note:7")); assertTrue(n, "id 7" in n && "молоко" in n)
        assertEquals("Список заметок", line(UiState(screen = Screen.Notes)))
        val r = line(UiState(screen = Screen.Recorder, recOpen = 3)); assertTrue("Планёрка" in r && "решили" in r); assertEquals(ScreenNow.MAX, r.length)
        assertFalse("Планёрка" in line(UiState(screen = Screen.Recorder)))
    }

    @Test fun `private things stay on the R1`() {
        for (raw in listOf("WIFI:T:WPA;S:Home;P:secret123;;")) line(UiState(screen = Screen.Qr(raw, Screen.Clock))).let { assertFalse(it, "secret123" in it || "Home" in it) }
        assertTrue("example.com" in line(UiState(screen = Screen.Qr("https://example.com", Screen.Clock))))
        assertEquals("Переписка в MESH", line(UiState(screen = Screen.Device(AccKind.Mesh), mesh = MeshView.Chat("!node"))))
    }

    @Test fun `what plays is told from any screen, the home says nothing`() {
        assertEquals("", line(UiState()))
        val radio = RadioState(station = Station(id = "1", name = "KEXP", url = "u"), playing = true, track = "Song")
        assertEquals("Играет радио «KEXP», трек «Song»", line(UiState(), ScreenData(radio = radio)))
        assertEquals("", line(UiState(), ScreenData(radio = radio.copy(playing = false))))
    }
}
