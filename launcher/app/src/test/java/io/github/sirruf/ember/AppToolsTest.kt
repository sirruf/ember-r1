package io.github.sirruf.ember

import io.github.sirruf.ember.focus.FocusPhase
import io.github.sirruf.ember.focus.FocusState
import io.github.sirruf.ember.netrunner.Signal
import io.github.sirruf.ember.netrunner.SignalKind
import io.github.sirruf.ember.recorder.RecStatus
import io.github.sirruf.ember.recorder.Recording
import io.github.sirruf.ember.tools.AppTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppToolsTest {
    private val recs = listOf(
        Recording(3_000, 60_000, RecStatus.Done, title = "Планёрка по релизу", summary = "Релиз в пятницу", todo = listOf("Собрать сборку"), parts = listOf("мы выпускаем в пятницу")),
        Recording(2_000, 120_000, RecStatus.Done, title = "Звонок с подрядчиком", summary = "Смета на ремонт"),
        Recording(1_000, 30_000, RecStatus.Transcribing),
    )

    @Test fun pickRecording() {
        assertEquals(3_000L, AppTools.pickRecording(recs, "")?.id)
        assertEquals(2_000L, AppTools.pickRecording(recs, "2")?.id)
        assertEquals(2_000L, AppTools.pickRecording(recs, "что со сметой подрядчика")?.id)
        assertEquals(3_000L, AppTools.pickRecording(recs, "релиз")?.id)
        assertNull(AppTools.pickRecording(recs, "9"))
        assertNull(AppTools.pickRecording(emptyList(), ""))
    }

    @Test fun recordingText() {
        val t = AppTools.recText(recs[0], java.time.ZoneId.of("UTC"))
        assertTrue(t.startsWith("Планёрка по релизу"))
        assertTrue("Задачи: Собрать сборку" in t && "Расшифровка: мы выпускаем" in t)
        assertTrue("ещё расшифровывается" in AppTools.recText(recs[2], java.time.ZoneId.of("UTC")))
    }

    @Test fun focusText() {
        assertEquals("фокус не идёт; раунд 25 мин", AppTools.focusText(FocusState(), 0))
        assertEquals("работа, раунд 2 из 4, осталось 10 мин", AppTools.focusText(FocusState(FocusPhase.Work, round = 2, endsAt = 600_000), 0))
        assertTrue(AppTools.focusText(FocusState(FocusPhase.Break, left = 60_000), 0).endsWith("(пауза)"))
    }

    @Test fun airReportKeepsAddressesOut() {
        val s = listOf(
            Signal("AA:BB:CC:DD:EE:01", SignalKind.Tag, "AirTag", -60, 0, "AWAY FROM OWNER · EE:01"),
            Signal("bssid", SignalKind.Wifi, "Home", -50, 0, "ch 6"),
            Signal("bssid2", SignalKind.Wifi, "", -80, 0, "ch 1"),
            Signal("x", SignalKind.Ble, "Watch", -70, 0),
        )
        val r = AppTools.airReport(s)
        assertTrue("AirTag (away from owner, -60 dBm)" in r && "слежка" in r)
        assertTrue("Home (-50 dBm), скрытая (-80 dBm)" in r && "Bluetooth: 1" in r)
        assertFalse("EE:01" in r)
        assertTrue(AppTools.airReport(emptyList()).startsWith("меток-трекеров рядом не слышно"))
    }
}

class DownsamplerTest {
    private fun pcm(vararg v: Int) = java.nio.ByteBuffer.allocate(v.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putShort(it.toShort()) }; b.flip() }
    private fun shorts(b: ByteArray) = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { s -> IntArray(s.remaining()) { s.get(it).toInt() } }

    @Test fun stereo48kToMono16k() {
        val d = io.github.sirruf.ember.recorder.StreamRec.Downsampler(48_000, 2)
        // 6 stereo frames: L/R average then three frames per output sample.
        val out = shorts(d.feed(pcm(100, 300, 200, 200, 300, 100, 1000, 1000, 1000, 1000, 1000, 1000))!!)
        org.junit.Assert.assertArrayEquals(intArrayOf(200, 1000), out)
    }

    @Test fun oddRatesKeepTheirLength() {
        val d = io.github.sirruf.ember.recorder.StreamRec.Downsampler(44_100, 1)
        val total = (0 until 10).sumOf { d.feed(pcm(*IntArray(4410) { 500 }))!!.size / 2 }
        org.junit.Assert.assertTrue(total in 15_999..16_001)
    }

    @Test fun notPcm16GivesNothing() = org.junit.Assert.assertNull(io.github.sirruf.ember.recorder.StreamRec.Downsampler(0, 0).feed(pcm(1, 2)))
}

class RecPlanTest {
    private val st = io.github.sirruf.ember.radio.Station("1", "KEXP", "u")
    @Test fun overlapAndJson() {
        val p = io.github.sirruf.ember.recorder.RecPlan(1, 1_000_000, 60, st)
        val R = io.github.sirruf.ember.recorder.RecPlans
        org.junit.Assert.assertTrue(R.overlaps(p, 1_000_000 + 30 * 60_000, 60))
        org.junit.Assert.assertTrue(R.overlaps(p, 1_000_000 - 30 * 60_000, 60))
        org.junit.Assert.assertFalse(R.overlaps(p, 1_000_000 + 60 * 60_000, 30))
        org.junit.Assert.assertFalse(R.overlaps(p, 1_000_000 - 30 * 60_000, 30))
    }

    @Test fun planText() {
        val now = java.time.LocalDateTime.of(2026, 12, 19, 8, 0)
        val zone = java.time.ZoneId.of("UTC")
        val at = java.time.LocalDateTime.of(2026, 12, 20, 9, 0).atZone(zone).toInstant().toEpochMilli()
        org.junit.Assert.assertEquals("запись KEXP · завтра в 09:00, 60 мин",
            io.github.sirruf.ember.tools.DeviceTools.planText(io.github.sirruf.ember.recorder.RecPlan(1, at, 60, st), now, zone))
    }
}

class ToolLanguageTest {
    @Test fun linesFollowTheInterfaceLanguage() {
        val st = io.github.sirruf.ember.radio.Station("1", "KEXP", "u")
        val now = java.time.LocalDateTime.of(2026, 12, 19, 8, 0)
        val zone = java.time.ZoneId.of("UTC")
        val at = java.time.LocalDateTime.of(2026, 12, 20, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val p = io.github.sirruf.ember.recorder.RecPlan(1, at, 60, st)
        try {
            io.github.sirruf.ember.ui.I18n.lang = io.github.sirruf.ember.ui.UiLang.En
            org.junit.Assert.assertEquals("recording KEXP · tomorrow at 09:00, 60 min", io.github.sirruf.ember.tools.DeviceTools.planText(p, now, zone))
        } finally { io.github.sirruf.ember.ui.I18n.lang = io.github.sirruf.ember.ui.UiLang.Ru }
        org.junit.Assert.assertEquals("запись KEXP · завтра в 09:00, 60 мин", io.github.sirruf.ember.tools.DeviceTools.planText(p, now, zone))
    }

    @Test fun locationLine() {
        assertEquals("широта 55.75781, долгота 37.61123, точность ±12 м, 3 мин назад (gps)", AppTools.locationLine(55.757812, 37.611234, 12.4f, 3, "gps"))
        assertEquals("широта -33.86880, долгота 151.20930, сейчас", AppTools.locationLine(-33.8688, 151.2093, null, 0, ""))
    }
}
