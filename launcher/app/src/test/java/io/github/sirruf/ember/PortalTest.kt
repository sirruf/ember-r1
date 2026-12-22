package io.github.sirruf.ember

import io.github.sirruf.ember.wifi.PortalDoubt
import io.github.sirruf.ember.wifi.Probe
import org.junit.Assert.assertEquals
import org.junit.Test

class PortalTest {
    private fun after(vararg p: Probe) = p.fold(PortalDoubt()) { d, x -> d.plus(x) }

    @Test fun `what the network answers`() {
        assertEquals(Probe.Open, Probe.of(204, -1)); assertEquals(Probe.Open, Probe.of(200, 0))
        assertEquals(listOf(Probe.Login, Probe.Login, Probe.Login), listOf(Probe.of(302, 0), Probe.of(200, 5120), Probe.of(511, 40)))
        assertEquals(Probe.None, Probe.of(503, 10))
    }

    @Test fun `the sign-in is offered only when the network really asks`() {
        assertEquals(true, after(Probe.Login, Probe.Login, Probe.Login).needed(false))
        // it remembers the R1 and lets in after a moment
        assertEquals(false, after(Probe.Login, Probe.Login, Probe.Open).needed(true))
        // simply no internet: nothing to sign in to
        assertEquals(false, after(Probe.None, Probe.None, Probe.None, Probe.None).needed(false))
        // Android found the page itself and we get no answer
        assertEquals(true, after(Probe.None, Probe.None, Probe.None).needed(true))
        assertEquals(listOf(3_000L, 10_000L, 60_000L), listOf(0, 3, 10).map { PortalDoubt(asked = it).wait() })
    }
}
