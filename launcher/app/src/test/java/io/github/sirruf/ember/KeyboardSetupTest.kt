package io.github.sirruf.ember

import io.github.sirruf.ember.admin.SystemSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyboardSetupTest {
    private val other = "com.example.ime/.Ime"

    @Test fun anySoftKeyboardFirstThenAnyOther() {
        assertEquals(SystemSetup.ASK, SystemSetup.pickKeyboard(listOf(other, SystemSetup.ASK)))
        assertEquals(other, SystemSetup.pickKeyboard(listOf(other)))
        assertNull(SystemSetup.pickKeyboard(emptyList()))
    }

    @Test fun enabledListKeepsOthersAndSubtypes() {
        assertEquals(SystemSetup.ASK, SystemSetup.withKeyboard("", SystemSetup.ASK))
        assertEquals("$other;123:${SystemSetup.ASK}", SystemSetup.withKeyboard("$other;123", SystemSetup.ASK))
        assertEquals("${SystemSetup.ASK};5", SystemSetup.withKeyboard("${SystemSetup.ASK};5", SystemSetup.ASK))
    }
}
