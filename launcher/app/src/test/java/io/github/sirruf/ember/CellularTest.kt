package io.github.sirruf.ember

import io.github.sirruf.ember.admin.Apn
import io.github.sirruf.ember.admin.ApnRow
import io.github.sirruf.ember.admin.SimKey
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.ui.statusOperator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Settings → Связь: which APNs a SIM gets, the APN page under it, the operator in the status line. */
class CellularTest {
    private fun row(id: Long, apn: String, type: String = "default,supl,mms", mvno: String = "", data: String = "", visible: Boolean = true) =
        ApnRow(id, apn, apn, type, mvno, data, visible)

    // 310-240 as in the image (2026-12-21): T-Mobile's own rows match GID 364D, Ting 6430; Boost on T-Mobile (6432) had none.
    private val tmobile = listOf(
        row(1, "fast.t-mobile.com", mvno = "gid", data = "364D"),
        row(2, "ims", type = "ims", mvno = "gid", data = "364D", visible = false),
        row(3, "wireless.dish.com", mvno = "gid", data = "6430"),
        row(4, "pwg", mvno = "gid", data = "6901"),
    )

    @Test fun `a SIM takes the MVNO rows that match it, else the plain ones`() {
        assertEquals(listOf(1L), Apn.pick(tmobile, SimKey(gid1 = "364DFFFF")).map { it.id })
        assertEquals(listOf(3L), Apn.pick(tmobile, SimKey(gid1 = "6430")).map { it.id })
        // Boost on T-Mobile: nothing for internet — what Settings → Точка доступа is for.
        assertEquals(emptyList<Long>(), Apn.pick(tmobile, SimKey(gid1 = "6432")).map { it.id })
        assertEquals(listOf(9L), Apn.pick(tmobile + row(9, "EMBER wireless.dish.com", mvno = "gid", data = "6432"), SimKey(gid1 = "6432")).map { it.id })
        assertEquals(listOf(5L), Apn.pick(tmobile + row(5, "plain"), SimKey(gid1 = null)).map { it.id })
    }

    @Test fun `only rows for internet and visible ones are offered`() {
        val rows = listOf(row(1, "ims", type = "ims"), row(2, "mms", type = "mms"), row(3, "all", type = ""), row(4, "star", type = "*"), row(5, "hidden", visible = false))
        assertEquals(listOf(3L, 4L), Apn.pick(rows, SimKey()).map { it.id })
    }

    @Test fun `MVNO kinds match like Android`() {
        assertEquals(true, Apn.matches("spn", "Mint", SimKey(spn = "mint")))
        assertEquals(true, Apn.matches("imsi", "310240xx9", SimKey(imsi = "310240129000")))
        assertEquals(false, Apn.matches("imsi", "310240xx9", SimKey(imsi = "310240128000")))
        assertEquals(true, Apn.matches("iccid", "8901240", SimKey(iccid = "8901240000000000017")))
        assertFalse(Apn.matches("gid", "6432", SimKey()))
    }

    @Test fun `the APN page opens from Связь and goes back there`() {
        val cell = UiState(screen = Screen.Settings2(SettingsPage.Cellular), pageIndex = 3)
        val apn = reduce(cell, UiEvent.SubPage(SettingsPage.Apn)).first
        assertEquals(Screen.Settings2(SettingsPage.Apn, from = Screen.Settings2(SettingsPage.Cellular)), apn.screen)
        assertEquals(0, apn.pageIndex)
        assertEquals(Screen.Settings2(SettingsPage.Cellular), reduce(apn, UiEvent.SwipeBack).first.screen)
        // Not a row of the Settings list.
        assertFalse(SettingsPage.Apn in SettingsPage.listed)
        assertFalse(SettingsPage.Speed in SettingsPage.listed)
        assertEquals(SettingsPage.entries.size - 2, SettingsPage.listed.size)
        // The speed test opens from Связь (and Wi-Fi) the same way and goes back there.
        val speed = reduce(cell, UiEvent.SubPage(SettingsPage.Speed)).first
        assertEquals(Screen.Settings2(SettingsPage.Speed, from = Screen.Settings2(SettingsPage.Cellular)), speed.screen)
        assertEquals(Screen.Settings2(SettingsPage.Cellular), reduce(speed, UiEvent.SwipeBack).first.screen)
    }

    @Test fun `speeds read as people say them`() {
        assertEquals("4.3", io.github.sirruf.ember.ui.speedText(4.31))
        assertEquals("48", io.github.sirruf.ember.ui.speedText(48.2))
        assertEquals(80.0, io.github.sirruf.ember.net.SpeedTest.mbps(10_000_000, 1_000), 0.001)
        assertEquals(10, io.github.sirruf.ember.net.SpeedTest.jitter(listOf(20, 30, 20, 30)))
    }

    @Test fun `the operator in the status line is short and upper case`() {
        assertEquals("BOOST", statusOperator("Boost"))
        assertEquals("T-MOBILE", statusOperator(" T-Mobile "))
        assertEquals("VERIZON W…", statusOperator("Verizon Wireless"))
        assertEquals("SIM", statusOperator(null))
        assertEquals("SIM", statusOperator(""))
    }
}
