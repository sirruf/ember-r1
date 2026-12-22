package io.github.sirruf.ember

import io.github.sirruf.ember.update.osNewer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OsNewerTest {
    @Test fun `only a newer system is taken`() {
        assertTrue(osNewer("0.1.12", "0.1.9"))
        assertTrue(osNewer("0.2", "0.1.11"))
        assertFalse(osNewer("0.1.11", "0.1.11"))
        assertFalse(osNewer("0.1.10", "0.1.11"))  // no downgrade
        assertFalse(osNewer("0.1.x", "0.1.1"))
        assertTrue(osNewer("0.1.11", "?"))
    }
}
