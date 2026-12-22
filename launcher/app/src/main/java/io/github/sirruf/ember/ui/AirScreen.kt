package io.github.sirruf.ember.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.accessory.Air
import io.github.sirruf.ember.accessory.AirError
import io.github.sirruf.ember.accessory.AirPhase
import io.github.sirruf.ember.accessory.AirState

/**
 * Netrunner → «Эфир»: Sub-GHz through the paired Flipper (its EMBER Air app), receive only. On top the frequency,
 * the modulation and the level now; below what was decoded, newest first, repeats counted. Opening the view starts
 * the app on the Flipper (installing it first if needed); leaving stops it.
 */
@Composable
fun AirScreen(acc: Accessories, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit) = OsScale {
    val a by acc.flipper.air.collectAsState()
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("r1-air", android.content.Context.MODE_PRIVATE) }
    var freq by remember { mutableStateOf(prefs.getLong("freq", 433_920_000L)) }
    var am by remember { mutableStateOf(prefs.getBoolean("am", true)) }
    // Starts once the Flipper answers (also when the link comes back), stops on leaving.
    val ready = acc.flipper.state.collectAsState().value.ready
    DisposableEffect(ready) {
        val fap = runCatching { ctx.assets.open("flipper/ember_air.fap").use { it.readBytes() } }.getOrNull()
        if (fap != null) acc.flipper.airStart(fap, freq, am)
        onDispose { }
    }
    DisposableEffect(Unit) { onDispose { acc.flipper.airStop() } }
    fun tune(f: Long, m: Boolean) {
        freq = f; am = m
        prefs.edit().putLong("freq", f).putBoolean("am", m).apply()
        acc.flipper.airTune(f, m)
    }
    var open by remember { mutableStateOf<String?>(null) }
    val items = buildList {
        add(MenuItem.Custom("level") { Level(a) })
        add(MenuItem.Action(t("air.frequency"), Air.mhz(freq) + t("air.mhz"), t("air.press_next")) { tune(Air.step(freq, 1), am) })
        add(MenuItem.Action(t("air.modulation"), if (am) "AM 650" else "FM 476", t("air.remotes_am_sensors_often")) { tune(freq, !am) })
        add(MenuItem.Section(t("air.heard") + " · ${a.signals.size}"))
        if (a.signals.isEmpty()) add(MenuItem.Note(when (a.phase) {
            AirPhase.On -> t("air.listening_press_a_remote")
            else -> t("air.receive_only_the_flipper")
        }))
        a.signals.forEach { s ->
            val ago = ((System.currentTimeMillis() - s.seen) / 1000).let { if (it < 60) t("air.sec", "n" to it) else t("air.min", "n" to it / 60) }
            add(MenuItem.Action(s.title, if (s.count > 1) "×${s.count}" else "",
                "${Air.mhz(s.freq)} · ${s.rssi} dBm · $ago".uppercase()) { open = if (open == s.key) null else s.key })
            if (open == s.key && s.detail.isNotBlank()) add(MenuItem.Note(s.detail))
        }
        if (a.signals.isNotEmpty()) add(MenuItem.Action(t("air.clear_the_list"), "✕") { acc.flipper.airClear(); open = null })
    }
    OsScreen(t("air.air"), "// SUB-GHZ · FLIPPER", t("air.wheel_pick_press_open"), flash) {
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}

@Composable
private fun Level(a: AirState) {
    Column(Modifier.fillMaxWidth().border(1.dp, Os.Signal).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OsText(when (a.phase) {
                AirPhase.On -> t("air.listening")
                AirPhase.Installing -> t("air.installing_ember_air")
                AirPhase.Starting -> t("common.starting_on_the_flipper")
                AirPhase.Off -> when (a.error) {
                    AirError.NoLink -> t("common.flipper_not_linked")
                    AirError.Busy -> t("common.another_app_is_open")
                    AirError.Install -> t("common.could_not_install_the")
                    AirError.Start -> t("common.the_flipper_did_not")
                    else -> t("air.off")
                }
            }, OsType.Small, color = if (a.phase == AirPhase.On) Os.Signal else if (a.error != null) Os.Signal else Os.Ash)
            OsText(a.rssi?.let { "${it.toInt()} dBm" } ?: "—", OsType.Data, color = Os.Bone)
        }
        // −100 dBm (quiet) … −40 dBm (a remote at arm's length).
        OsMeter(a.rssi?.let { ((it + 100f) / 6f).toInt().coerceIn(0, 10) } ?: 0, cells = 10, cellHeight = 8.dp)
        if (a.error == AirError.Frequency) OsText(t("air.the_flipper_cannot_tune"), OsType.Small, color = Os.Signal)
    }
}
