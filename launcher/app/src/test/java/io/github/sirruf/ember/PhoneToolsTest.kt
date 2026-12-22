package io.github.sirruf.ember

import io.github.sirruf.ember.contacts.Contact
import io.github.sirruf.ember.contacts.Phone
import io.github.sirruf.ember.tools.PhoneTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who the assistant means: a name from the contacts or a number; several people or numbers ask back, not guess. */
class PhoneToolsTest {
    private val same = { a: String, b: String -> a.filter(Char::isDigit).takeLast(10) == b.filter(Char::isDigit).takeLast(10) }
    private val book = listOf(
        Contact(1, "Маша Иванова", listOf(Phone("+15551234567"), Phone("+15550001111", "work"))),
        Contact(2, "Маша Петрова", listOf(Phone("+15559998888"))),
        Contact(3, "Петя", listOf(Phone("611"))),
        Contact(4, "Вера", emptyList()),
    )
    private fun go(to: String, label: String = "") = PhoneTools.resolve(book, to, label, same) { "p:$it" }

    @Test fun `a name takes the mobile, a label the other number`() {
        assertEquals(PhoneTools.Target("+15551234567", "Маша Иванова (мобильный)"), go("маша иванова").getOrThrow())
        assertEquals("+15550001111", go("Маша Иванова", "work").getOrThrow().number)
        assertEquals(PhoneTools.Target("611", "Петя"), go("петя").getOrThrow())
    }

    @Test fun `several people, nobody, no number, a wrong label - a reason, nothing sent`() {
        assertTrue(go("Маша").exceptionOrNull()!!.message!!.contains("несколько"))
        assertTrue(go("Олег").exceptionOrNull()!!.message!!.contains("нет «Олег»"))
        assertTrue(go("Вера").exceptionOrNull()!!.message!!.contains("нет номера"))
        assertTrue(go("Маша Иванова", "home").isFailure)
    }

    @Test fun `a number is a number, named when it is in the contacts`() {
        assertEquals(PhoneTools.Target("+15559998888", "Маша Петрова"), go("+1 555 999 8888").getOrThrow())
        assertEquals(PhoneTools.Target("5557770000", "p:5557770000"), go("555-777-0000").getOrThrow())
    }

    @Test fun `find by part of a name or digits`() {
        assertEquals(listOf("Маша Иванова", "Маша Петрова"), PhoneTools.find(book, "маша").map { it.name })
        assertEquals(listOf("Маша Иванова"), PhoneTools.find(book, "0001111").map { it.name })
    }
}
