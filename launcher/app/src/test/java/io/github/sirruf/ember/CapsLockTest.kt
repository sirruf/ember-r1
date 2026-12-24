package io.github.sirruf.ember

import io.github.sirruf.ember.ui.KeyField
import io.github.sirruf.ember.ui.KeySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsLockTest {
    private fun wifi() = KeySession(KeyField.Wifi, "", "", "", "", onDone = { true })

    @Test fun oneTapIsOneCapital() {
        val k = wifi()
        k.key("shift", 1000); k.key("a", 2000); k.key("b", 2100)
        assertEquals("Ab", k.text); assertFalse(k.caps)
    }

    @Test fun twoQuickTapsLockUntilTheNextTap() {
        val k = wifi()
        k.key("shift", 1000); k.key("shift", 1200)
        assertTrue(k.caps)
        k.key("a", 1500); k.key("b", 1600); k.key("1", 1700); k.key("c", 1800)
        assertEquals("AB1C", k.text)
        k.key("shift", 3000); k.key("d", 3100)
        assertFalse(k.caps); assertEquals("AB1Cd", k.text)
    }

    @Test fun slowTapsOnlyToggle() {
        val k = wifi()
        k.key("shift", 1000); k.key("shift", 2000)
        assertFalse(k.caps); assertFalse(k.shift)
    }
}
