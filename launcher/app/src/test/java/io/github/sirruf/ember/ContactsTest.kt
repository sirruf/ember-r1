package io.github.sirruf.ember

import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SmsView
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.contacts.Contact
import io.github.sirruf.ember.contacts.Contacts
import io.github.sirruf.ember.contacts.Phone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The address book: vCards as phones export them, one person with several numbers, where back goes. */
class ContactsTest {
    private val same = { a: String, b: String -> a.filter(Char::isDigit).takeLast(10) == b.filter(Char::isDigit).takeLast(10) }

    @Test fun `an iPhone vCard - folded lines, item TELs, types`() {
        val vcf = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Иванова;Мария;;;\r\nFN:Мария\r\n  Иванова\r\nitem1.TEL;type=CELL;type=VOICE;type=pref:+1 (555) 123-4567\r\n" +
            "TEL;type=WORK;type=VOICE:555-000-1111\r\nTEL;type=HOME:+1 555 222 3333\r\nEND:VCARD\r\n"
        val k = Contacts.parseVcf(vcf).single()
        assertEquals("Мария Иванова", k.name)
        assertEquals(listOf(Phone("+15551234567", "mobile"), Phone("5550001111", "work"), Phone("+15552223333", "home")), k.phones)
    }

    @Test fun `an Android 2_1 vCard - quoted-printable name, no FN uses N, cards without numbers drop`() {
        val vcf = """
            BEGIN:VCARD
            VERSION:2.1
            N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:;=D0=9F=D0=B5=D1=82=D1=8F;;;
            TEL;CELL:611
            END:VCARD
            BEGIN:VCARD
            VERSION:2.1
            FN:Без номера
            EMAIL:x@y.z
            END:VCARD
            BEGIN:VCARD
            VERSION:4.0
            FN:Офис
            TEL;VALUE=uri;TYPE="voice,work":tel:+1-555-444-5555
            END:VCARD
        """.trimIndent()
        val ks = Contacts.parseVcf(vcf)
        assertEquals(listOf("Петя", "Офис"), ks.map { it.name })
        assertEquals(Phone("611", "mobile"), ks[0].phones.single())
        assertEquals(Phone("+15554445555", "work"), ks[1].phones.single())
    }

    @Test fun `an import merges people by name and does not repeat numbers`() {
        val have = listOf(Contact(1, "Маша", listOf(Phone("+15551234567"))), Contact(2, "Петя", listOf(Phone("611"))))
        val add = listOf(Contact(0, "маша", listOf(Phone("5551234567"), Phone("5550001111", "work"))), Contact(0, "Вера", listOf(Phone("777"))))
        val out = Contacts.merge(have, add, same)
        assertEquals(listOf("Маша", "Петя", "Вера"), out.map { it.name })
        assertEquals(listOf("+15551234567", "5550001111"), out[0].phones.map { it.number })
        assertEquals(3L, out[2].id)
        assertEquals("Маша", Contacts.find(out, "+1 555 000 1111", same)?.name)
        assertNull(Contacts.find(out, "999", same))
    }

    @Test fun `a contact QR - MECARD with two numbers, vCard, no number`() {
        val m = Contacts.parseQr("MECARD:N:Lee,Ann;TEL:+1 555 1234;TEL:611;EMAIL:a@b.c;;").single()
        assertEquals("Ann Lee", m.name)
        assertEquals(listOf("+15551234", "611"), m.phones.map { it.number })
        assertEquals("Ann Lee", Contacts.parseQr("BEGIN:VCARD\nVERSION:3.0\nFN:Ann Lee\nTEL;TYPE=CELL:+15551234\nEND:VCARD").single().name)
        assertEquals(emptyList<Contact>(), Contacts.parseQr("MECARD:N:Lee,Ann;EMAIL:a@b.c;;"))
    }

    @Test fun `a contact QR with a number goes to Contacts, without one to the notes`() {
        val cam = UiState(screen = Screen.Camera(Screen.Clock))
        fun press(raw: String) = reduce(reduce(cam, UiEvent.CameraQr(raw)).first, UiEvent.Hw(io.github.sirruf.ember.input.R1Event.Press)).second
        assertEquals(listOf(io.github.sirruf.ember.app.Effect.SaveContact("MECARD:N:Lee,Ann;TEL:611;;")), press("MECARD:N:Lee,Ann;TEL:611;;"))
        assertEquals(listOf(io.github.sirruf.ember.app.Effect.SaveNote("Ann Lee")), press("MECARD:N:Lee,Ann;;"))
    }

    @Test fun `a number's menu closes first, then the person, then the list, then Messages`() {
        val s = UiState(screen = Screen.Sms, sms = SmsView.Contact(4))
        val m = reduce(s, UiEvent.OpenItem("+1555", menu = true)).first
        assertEquals("+1555", m.item); assertEquals(true, m.itemMenu)
        val p = reduce(m, UiEvent.SwipeBack).first
        assertEquals(SmsView.Contact(4), p.sms); assertNull(p.item)
        val l = reduce(p, UiEvent.SwipeBack).first
        assertEquals(SmsView.Contacts, l.sms)
        assertEquals(SmsView.Home, reduce(l, UiEvent.SwipeBack).first.sms)
    }
}
