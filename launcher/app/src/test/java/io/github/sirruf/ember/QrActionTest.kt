package io.github.sirruf.ember

import io.github.sirruf.ember.qr.QrAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class QrTypesTest {
    @Test fun `places - geo, google and apple links`() {
        val g = QrAction.of("geo:52.5163,13.3777?q=Brandenburger Tor") as QrAction.Place
        assertEquals(52.5163, g.lat, 1e-6); assertEquals(13.3777, g.lon, 1e-6); assertEquals("Brandenburger Tor", g.label)
        val gm = QrAction.of("https://www.google.com/maps/place/X/@40.7580,-73.9855,17z") as QrAction.Place
        assertEquals(-73.9855, gm.lon, 1e-6)
        val am = QrAction.of("https://maps.apple.com/?ll=48.8584,2.2945&q=Eiffel%20Tower") as QrAction.Place
        assertEquals("Eiffel Tower", am.label)
        assertTrue(QrAction.of("https://example.com/@1,2") is QrAction.Link)
    }

    @Test fun `contacts - vCard and MECARD`() {
        val v = QrAction.of("BEGIN:VCARD\nVERSION:3.0\nFN:Ann Lee\nTEL;TYPE=CELL:+15551234\nEND:VCARD") as QrAction.Contact
        assertEquals("Ann Lee", v.name); assertEquals("+15551234", v.phone)
        val m = QrAction.of("MECARD:N:Lee,Ann;TEL:+15551234;;") as QrAction.Contact
        assertEquals("Ann Lee", m.name)
    }

    @Test fun `an event becomes a reminder time`() {
        val e = QrAction.of("BEGIN:VEVENT\nSUMMARY:Встреча\nDTSTART:20261221T100000Z\nEND:VEVENT", ZoneOffset.UTC) as QrAction.Event
        assertEquals("Встреча", e.title)
        assertEquals(java.time.LocalDateTime.of(2026, 12, 21, 10, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), e.at)
    }

    @Test fun `pairing codes, links, text and codes`() {
        // a bare code pairs only when the build names a server of its own (r1Server)
        assertEquals(io.github.sirruf.ember.net.R1Protocol.DEFAULT_URL.isNotEmpty(), QrAction.of("R1P-ABCDE-12345") is QrAction.Pair)
        assertTrue(QrAction.of("{\"code\":\"R1P-ABCDE-12345\",\"url\":\"https://r1.example.org\"}") is QrAction.Pair)
        assertEquals(QrAction.Pair("R1P-ABCDE-12345@r1.example.org", "r1.example.org"), QrAction.of("R1P-ABCDE-12345@r1.example.org"))
        assertEquals("https://r1.example.org", io.github.sirruf.ember.net.R1Protocol.parsePairInput("abcde 12345", "https://r1.example.org")?.url)
        assertEquals(null, io.github.sirruf.ember.net.R1Protocol.parsePairInput("ABCDE12345@no where"))
        val login = "https://r1.example.org/login#AbCdEf0123456789_-abcd"
        assertEquals(QrAction.WebLogin(login, "https://r1.example.org", "AbCdEf0123456789_-abcd"), QrAction.of(login))
        assertTrue(QrAction.of("https://r1.example.org/login#short") is QrAction.Link)
        assertTrue(QrAction.of("https://example.com/a") is QrAction.Link)
        assertEquals("text", QrAction.of("Привет, мир").kind)
        assertEquals("code", QrAction.of("A12-BC34").kind)
    }
}
