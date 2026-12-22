package io.github.sirruf.ember.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.ShadeRow

/** One line of the shade's state block: what, its value, and whether it needs attention (SIGNAL). */
data class ShadeLine(val label: String, val value: String, val alert: Boolean = false)

/** The state block: server, network, battery, accessories, the next alarm. */
fun shadeLines(
    link: io.github.sirruf.ember.data.LinkState, radio: io.github.sirruf.ember.net.Radio, battery: io.github.sirruf.ember.power.BatteryInfo?,
    wifi: io.github.sirruf.ember.wifi.WifiState, acc: io.github.sirruf.ember.accessory.AccState, mesh: io.github.sirruf.ember.mesh.MeshState,
    next: io.github.sirruf.ember.tools.Alarm?,
): List<ShadeLine> = buildList {
    add(ShadeLine(t("common.server"), if (link.coreConnected) link.network + " · " + t("quick.online") else t("common.offline"), !link.coreConnected))
    add(ShadeLine(t("common.network"), when (radio.via) {
        io.github.sirruf.ember.net.DataVia.Wifi -> "Wi-Fi " + (wifi.current ?: "") + " · " + "▂▄▆█".take((radio.wifi ?: 0).coerceIn(0, 4))
        io.github.sirruf.ember.net.DataVia.Cell -> listOfNotNull(radio.gen ?: t("quick.cellular"), radio.operator).joinToString(" · ")
        io.github.sirruf.ember.net.DataVia.None -> t("common.no_network")
    }.trim(), radio.via == io.github.sirruf.ember.net.DataVia.None))
    battery?.let { b ->
        add(ShadeLine(t("quick.battery"), "${b.percent}%" + if (b.plugged) t("quick.charging") else "",
            io.github.sirruf.ember.power.LowBattery.isLow(b)))
    }
    acc.paired.filter { acc.enabled(it) }.forEach { a ->
        val l = acc.linkOf(a)
        val state = when (l) {
            io.github.sirruf.ember.accessory.AccLink.On -> t("quick.linked")
            io.github.sirruf.ember.accessory.AccLink.Connecting -> t("quick.searching")
            io.github.sirruf.ember.accessory.AccLink.Off -> t("quick.not_linked")
        }
        val value = if (a.kind == io.github.sirruf.ember.accessory.AccKind.Mesh)
            listOfNotNull(mesh.me?.label, state, t("quick.nodes", "recent" to mesh.recent.size).takeIf { mesh.recent.isNotEmpty() },
                t("quick.new", "unreadtotal" to mesh.unreadTotal).takeIf { mesh.unreadTotal > 0 }).joinToString(" · ")
        else listOfNotNull(state, acc.battery[a.address]?.let { "$it%" }).joinToString(" · ")
        add(ShadeLine(a.kind.mark + " " + a.kind.deck, value, l != io.github.sirruf.ember.accessory.AccLink.On))
    }
    next?.let { a ->
        val kind = when { a.timer -> t("common.timer_2"); a.reminder -> t("quick.reminder"); else -> t("common.alarm") }
        add(ShadeLine(kind, dayLabel(a.at) + " · " + java.time.Instant.ofEpochMilli(a.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5) +
            (a.label.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")))
    }
}

/**
 * Quick panel (canvas view «panel», swipe down from anywhere): brightness, volume, Wi-Fi as ten-cell scales, no network at all, screen off, then the state
 * of the device and the last notifications. The wheel changes the selected scale, the button moves to the next; on the
 * notifications the wheel walks them and the button opens a MESH one. By touch a tap selects (Wi-Fi: toggles, a MESH
 * notification: opens) and a finger along a scale sets it. Swipe up, back or a double press closes it.
 */
@Composable
fun QuickPanel(
    index: Int,
    brightness: Int,
    volume: Int,
    wifiOn: Boolean,
    offline: Boolean,
    onTap: (ShadeRow) -> Unit,
    onSet: (ShadeRow, Int) -> Unit,
    flash: String? = null,
    lines: List<ShadeLine> = emptyList(),
    log: List<io.github.sirruf.ember.app.LogEntry> = emptyList(),
    logIndex: Int = 0,
    onLog: (Int) -> Unit = {},
    editing: Boolean = false,
    onEditDone: () -> Unit = {},
) = OsScale {
    // A scale under the wheel lets go after 4 s alone: the wheel walks the rows again.
    if (editing) androidx.compose.runtime.LaunchedEffect(index, brightness, volume) { kotlinx.coroutines.delay(4000); onEditDone() }
    Box(Modifier.fillMaxSize().background(Os.Void).clickable(remember { MutableInteractionSource() }, null) {}) {
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        val onLogRow = index == ShadeRow.Log.ordinal && log.isNotEmpty()
        // The selected notification stays in view; back on the scales, the panel returns to its top.
        androidx.compose.runtime.LaunchedEffect(onLogRow, logIndex) {
            if (onLogRow) list.animateScrollToItem(7 + lines.size + logIndex, -120) else list.animateScrollToItem(0)
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().padding(start = 18.dp, end = 26.dp, top = 16.dp, bottom = 40.dp),
            state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { OsTitle(t("quick.panel"), t("quick.swipe_up_close"), style = OsType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp))) }
            item { OsLevel(t("common.brightness"), brightness, index == ShadeRow.Brightness.ordinal, editing = editing && index == ShadeRow.Brightness.ordinal, onSelect = { onTap(ShadeRow.Brightness) }) { onSet(ShadeRow.Brightness, it) } }
            item { OsLevel(t("quick.volume"), volume, index == ShadeRow.Volume.ordinal, editing = editing && index == ShadeRow.Volume.ordinal, onSelect = { onTap(ShadeRow.Volume) }) { onSet(ShadeRow.Volume, it) } }
            item { OsSlider("Wi-Fi", if (wifiOn) t("common.on_2") else t("common.off_3"), if (wifiOn) 10 else 0, index == ShadeRow.Wifi.ordinal) { onTap(ShadeRow.Wifi) } }
            item { OsRow(t("shade.offline"), selected = index == ShadeRow.Offline.ordinal, value = if (offline) t("common.on_2") else t("common.off_3")) { onTap(ShadeRow.Offline) } }
            item { OsRow(t("shade.sleep"), selected = index == ShadeRow.Sleep.ordinal, value = "☾") { onTap(ShadeRow.Sleep) } }
            item { Section(t("quick.state")) }
            items(lines.size) { i ->
                val l = lines[i]
                androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OsText(l.label.uppercase(), OsType.Small, Modifier.width(96.dp), color = Os.Ash)
                    OsText(l.value, OsType.Data, Modifier.weight(1f), color = if (l.alert) Os.Signal else Os.Bone, lines = 2)
                }
            }
            item { Section(t("quick.notifications")) }
            if (log.isEmpty()) item { OsText(t("quick.nothing_yet"), OsType.Small, color = Os.Ash) }
            items(log.size) { i ->
                val e = log[i]
                OsRow(e.text, selected = onLogRow && i == logIndex, caption = hm(e.at) + (if (e.mesh != null) t("quick.open_chat") else ""),
                    wrap = true, onClick = { onLog(i) })
            }
        }
        val bottom = Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 14.dp)
        if (flash != null) OsFlash(flash, bottom)
        else OsHint(when {
            editing && index == ShadeRow.Volume.ordinal -> t("shade.hint.volume")
            editing && index == ShadeRow.Brightness.ordinal -> t("shade.hint.brightness")
            onLogRow -> t("shade.hint.log")
            index == ShadeRow.Wifi.ordinal -> t("shade.hint.wifi")
            index == ShadeRow.Offline.ordinal -> t(if (offline) "shade.hint.online" else "shade.hint.offline")
            index == ShadeRow.Sleep.ordinal -> t("shade.hint.sleep")
            else -> t("shade.hint.rows")
        }, bottom)
    }
}

@Composable
private fun Section(text: String) =
    OsText(text, OsType.Small.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(.18f, androidx.compose.ui.unit.TextUnitType.Em)), Modifier.padding(top = 6.dp), color = Os.Signal)

private fun hm(at: Long): String {
    val t = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
    val today = t.toLocalDate() == java.time.LocalDate.now()
    return t.format(java.time.format.DateTimeFormatter.ofPattern(if (today) "HH:mm" else "dd.MM HH:mm"))
}
