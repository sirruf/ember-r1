package io.github.sirruf.ember

import io.github.sirruf.ember.bluetooth.PairAnswer
import io.github.sirruf.ember.bluetooth.pairAnswer
import org.junit.Assert.assertEquals
import org.junit.Test

class BluetoothPairTest {
    private val pin = 0; private val code = 2; private val consent = 3; private val showPin = 5

    @Test fun `a stranger is never confirmed on its own, and asked about only while the R1 is visible`() {
        for (v in listOf(pin, 1, code, consent, 4, showPin)) assertEquals(PairAnswer.Refuse, pairAnswer(ours = false, visible = false, variant = v))
        assertEquals(PairAnswer.Ask, pairAnswer(false, true, code))
        assertEquals(PairAnswer.Ask, pairAnswer(false, true, consent))
        assertEquals(PairAnswer.Refuse, pairAnswer(false, true, pin))
        assertEquals(PairAnswer.Refuse, pairAnswer(false, true, showPin))
    }
    @Test fun `what the person picked in the list is confirmed as before`() {
        assertEquals(PairAnswer.Confirm, pairAnswer(true, false, consent))
        assertEquals(PairAnswer.Confirm, pairAnswer(true, true, code))
    }
}
