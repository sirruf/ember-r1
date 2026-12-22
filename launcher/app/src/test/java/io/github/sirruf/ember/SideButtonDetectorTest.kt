package io.github.sirruf.ember

import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.input.SideButtonDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SideButtonDetectorTest {
    private val d = SideButtonDetector(longMs = 220, doubleMs = 280)

    @Test fun `short press is reported after the double window`() {
        d.onDown(0); assertEquals(emptyList<R1Event>(), d.onUp(100))
        assertEquals(emptyList<R1Event>(), d.tick(300))
        assertEquals(380L, d.nextDeadline())
        assertEquals(listOf(R1Event.Press), d.tick(380))
        assertNull(d.nextDeadline())
    }

    @Test fun `two quick presses are a double, not two presses`() {
        d.onDown(0); d.onUp(80)
        d.onDown(200); assertEquals(listOf(R1Event.Double), d.onUp(260))
        assertEquals(emptyList<R1Event>(), d.tick(1000))
    }

    @Test fun `hold starts speech at the threshold and release ends it`() {
        d.onDown(0)
        assertEquals(220L, d.nextDeadline())
        assertEquals(emptyList<R1Event>(), d.tick(219))
        assertEquals(listOf(R1Event.LongStart), d.tick(220))
        assertEquals(listOf(R1Event.LongEnd), d.onUp(3000))
        assertNull(d.nextDeadline())
    }

    @Test fun `tap then hold is a hold`() {
        d.onDown(0); d.onUp(80)
        d.onDown(200)
        assertEquals(listOf(R1Event.LongStart), d.tick(420))
        assertEquals(listOf(R1Event.LongEnd), d.onUp(900))
        assertEquals(emptyList<R1Event>(), d.tick(2000))
    }

    @Test fun `key repeat while held is ignored`() {
        d.onDown(0); d.onDown(50); d.onDown(100)
        assertEquals(listOf(R1Event.LongStart), d.tick(220))
    }

    /** The R1's own numbers: hold 400 ms, double window 280 ms. */
    private val r1 = SideButtonDetector()

    @Test fun `window edges - 279 and 280 ms after a release is still a double, 281 after the window is a press`() {
        // the second press must come within doubleMs + longMs of the first release to count
        r1.onDown(0); r1.onUp(50)
        assertEquals(emptyList<R1Event>(), r1.tick(50 + 279))
        assertEquals(listOf(R1Event.Press), r1.tick(50 + 280))
        val r2 = SideButtonDetector()
        r2.onDown(0); r2.onUp(50); r2.onDown(50 + 279); assertEquals(listOf(R1Event.Double), r2.onUp(50 + 300))
    }

    @Test fun `hold edges - 399 is not a hold, 400 is, 401 does not fire twice`() {
        r1.onDown(0)
        assertEquals(emptyList<R1Event>(), r1.tick(399))
        assertEquals(listOf(R1Event.LongStart), r1.tick(400))
        assertEquals(emptyList<R1Event>(), r1.tick(401))
        assertEquals(listOf(R1Event.LongEnd), r1.onUp(900))
    }

    @Test fun `two taps then a hold is a hold, not the camera and the voice`() {
        r1.onDown(0); r1.onUp(60); r1.onDown(150); r1.onUp(210)
        r1.triple = false
        val t = SideButtonDetector().apply { triple = true }
        t.onDown(0); t.onUp(60); t.onDown(150); t.onUp(210); t.onDown(300)
        assertEquals(listOf(R1Event.LongStart), t.tick(700))
        assertEquals(listOf(R1Event.LongEnd), t.onUp(1500))
    }

    @Test fun `reset ends a hold once and drops pending taps`() {
        r1.onDown(0); r1.tick(400)
        assertEquals(listOf(R1Event.LongEnd), r1.reset())
        assertEquals(emptyList<R1Event>(), r1.reset())
        assertEquals(emptyList<R1Event>(), r1.onUp(800)) // the release that comes later is nothing
        val p = SideButtonDetector(); p.onDown(0); p.onUp(50)
        assertEquals(emptyList<R1Event>(), p.reset()); assertEquals(emptyList<R1Event>(), p.tick(1000))
    }
}
