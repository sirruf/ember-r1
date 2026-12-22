package io.github.sirruf.ember.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkRetryTest {
    @Test fun offlineRetriesSoonThenSettlesOnThePeriod() {
        val p = 60_000L
        assertEquals(p, nextWait(0, p))
        assertEquals(listOf(3_000L, 5_000L, 10_000L, 20_000L, 30_000L, p, p), (1..7).map { nextWait(it, p) })
        assertEquals(1_000L, nextWait(1, 1_000L))   // never longer than the period
    }

    @Test fun screenOffChecksRarely() {
        assertEquals(SLEEP_MS, nextWait(0, 60_000L, asleep = true))
        assertEquals(SLEEP_MS, nextWait(2, 60_000L, asleep = true))
    }
}
