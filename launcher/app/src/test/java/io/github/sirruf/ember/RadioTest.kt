package io.github.sirruf.ember

import io.github.sirruf.ember.net.RadioMonitor
import org.junit.Assert.assertEquals
import org.junit.Test

class RadioTest {
    @Test fun `rssi to bars`() {
        assertEquals(4, RadioMonitor.rssiToLevel(-40))
        assertEquals(3, RadioMonitor.rssiToLevel(-60))
        assertEquals(2, RadioMonitor.rssiToLevel(-70))
        assertEquals(1, RadioMonitor.rssiToLevel(-85))
        assertEquals(0, RadioMonitor.rssiToLevel(-95))
        assertEquals(0, RadioMonitor.rssiToLevel(Int.MIN_VALUE)) // unknown
    }
}

class GenerationTest {
    private val none = android.telephony.TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE

    @org.junit.Test fun `network type to label`() {
        val tm = android.telephony.TelephonyManager::class.java
        fun type(n: String) = tm.getField(n).getInt(null)
        fun ovr(n: String) = android.telephony.TelephonyDisplayInfo::class.java.getField(n).getInt(null)
        org.junit.Assert.assertEquals("5G", RadioMonitor.generation(type("NETWORK_TYPE_NR"), none))
        org.junit.Assert.assertEquals("5G", RadioMonitor.generation(type("NETWORK_TYPE_LTE"), ovr("OVERRIDE_NETWORK_TYPE_NR_NSA")))
        org.junit.Assert.assertEquals("4G+", RadioMonitor.generation(type("NETWORK_TYPE_LTE"), ovr("OVERRIDE_NETWORK_TYPE_LTE_CA")))
        org.junit.Assert.assertEquals("4G", RadioMonitor.generation(type("NETWORK_TYPE_LTE"), none))
        org.junit.Assert.assertEquals("3G", RadioMonitor.generation(type("NETWORK_TYPE_HSPAP"), none))
        org.junit.Assert.assertEquals("2G", RadioMonitor.generation(type("NETWORK_TYPE_EDGE"), none))
        org.junit.Assert.assertNull(RadioMonitor.generation(type("NETWORK_TYPE_UNKNOWN"), none))
    }
}
