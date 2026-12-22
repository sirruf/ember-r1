package io.github.sirruf.ember

import io.github.sirruf.ember.tools.DeviceTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class DeviceToolsTest {
    @Test fun `times in the forms the model writes`() {
        assertEquals(LocalTime.of(7, 30), DeviceTools.parseTime("07:30"))
        assertEquals(LocalTime.of(7, 30), DeviceTools.parseTime("7.30"))
        assertEquals(LocalTime.of(7, 0), DeviceTools.parseTime("7"))
        assertNull(DeviceTools.parseTime("25:00"))
        assertNull(DeviceTools.parseTime("завтра"))
    }

    @Test fun `alarm goes to today if still ahead, else tomorrow`() {
        val now = LocalDateTime.of(2026, 12, 18, 22, 0)
        assertEquals(LocalDateTime.of(2026, 12, 18, 23, 15), DeviceTools.nextAt(now, LocalTime.of(23, 15)))
        assertEquals(LocalDateTime.of(2026, 12, 19, 7, 30), DeviceTools.nextAt(now, LocalTime.of(7, 30)))
        assertEquals(LocalDateTime.of(2026, 12, 19, 22, 0), DeviceTools.nextAt(now, LocalTime.of(22, 0)))
    }

    @Test fun `reminder on a day — tomorrow, a date, in minutes`() {
        val now = LocalDateTime.of(2026, 12, 19, 4, 20)
        assertEquals(LocalDateTime.of(2026, 12, 20, 12, 0), DeviceTools.reminderAt(now, 0, 1, "", "12:00").getOrThrow())
        assertEquals(LocalDateTime.of(2026, 12, 26, 18, 0), DeviceTools.reminderAt(now, 0, 0, "2026-12-26", "18:00").getOrThrow())
        assertEquals(LocalDateTime.of(2026, 12, 21, 9, 0), DeviceTools.reminderAt(now, 0, 2, "", "").getOrThrow())
        assertEquals(LocalDateTime.of(2026, 12, 19, 4, 40), DeviceTools.reminderAt(now, 20, 0, "", "").getOrThrow())
        assertEquals("это время уже прошло", DeviceTools.reminderAt(now, 0, 0, "2026-12-18", "10:00").exceptionOrNull()?.message)
    }
}
