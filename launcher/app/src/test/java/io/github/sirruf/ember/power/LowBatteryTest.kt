package io.github.sirruf.ember.power

import org.junit.Assert.assertEquals
import org.junit.Test

class LowBatteryTest {
    /** Runs a discharge through the warning logic; returns what was announced at each step. */
    private fun run(vararg steps: BatteryInfo): List<Int?> {
        var warned: Int? = null
        return steps.map { b -> LowBattery.step(b, warned).let { (w, due) -> warned = w; due } }
    }

    private fun bat(p: Int, plugged: Boolean = false) = BatteryInfo(p, plugged)

    @Test fun `warns once at 15 and once at 5`() {
        assertEquals(listOf(null, 15, null, null, 5, null), run(bat(30), bat(15), bat(14), bat(9), bat(5), bat(3)))
    }

    @Test fun `a drop straight to 4 warns once, with the lower threshold`() {
        assertEquals(listOf(null, 5, null), run(bat(40), bat(4), bat(3)))
    }

    @Test fun `the cable starts over, a jumpy gauge does not repeat the warning`() {
        assertEquals(listOf(15, null, null, 15), run(bat(15), bat(16), bat(30, plugged = true), bat(14)))
        assertEquals(listOf(15, null, null), run(bat(15), bat(18), bat(15)))
    }

    @Test fun `no warning on the cable`() {
        assertEquals(listOf(null, null), run(bat(10, plugged = true), bat(3, plugged = true)))
        assertEquals(false, LowBattery.isLow(bat(10, plugged = true)))
        assertEquals(true, LowBattery.isLow(bat(15)))
    }
}
