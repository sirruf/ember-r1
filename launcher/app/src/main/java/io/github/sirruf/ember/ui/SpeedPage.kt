package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.sirruf.ember.net.Radio
import io.github.sirruf.ember.net.SpeedPhase
import io.github.sirruf.ember.net.SpeedTest
import kotlinx.coroutines.launch

/** «%.1f» under 10, whole numbers above: 4.3, 48, 312. */
internal fun speedText(mbps: Double): String = if (mbps < 10) "%.1f".format(java.util.Locale.US, mbps) else "%.0f".format(mbps)

/**
 * Settings → Wi-Fi / Связь → Скорость сети: latency, download, upload of the network in use now. The press starts it;
 * leaving the page stops it (on mobile data it costs megabytes).
 */
@Composable
fun SpeedPage(radio: Radio, wheelIndex: Int, press: Int, onRows: (Int) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by SpeedTest.state.collectAsState()
    val running = s.phase in setOf(SpeedPhase.Ping, SpeedPhase.Down, SpeedPhase.Up)
    val now = SpeedTest.via(ctx)
    fun net(v: String) = when (v) { "wifi" -> "Wi-Fi"; "cell" -> listOfNotNull(radio.operator, radio.gen).joinToString(" · ").ifEmpty { t("speed.cell") }; "" -> t("speed.no_net"); else -> v }
    val mbit = t("speed.mbit")
    fun or(v: String?, on: Boolean) = v ?: if (on) "…" else "—"
    val items = buildList {
        if (running) add(MenuItem.Action(t("speed.running"), "…", id = "run") {})
        else add(MenuItem.Action(if (s.phase == SpeedPhase.Idle) t("speed.start") else t("speed.again"), "›", id = "run") { scope.launch { SpeedTest.run(ctx) } })
        add(MenuItem.Info(t("speed.net"), net(if (s.phase == SpeedPhase.Idle) now else s.via)))
        add(MenuItem.Info(t("speed.ping"), or(s.pingMs?.let { t("speed.ms", "ms" to it) + (s.jitterMs?.let { j -> " ±$j" } ?: "") }, s.phase == SpeedPhase.Ping)))
        add(MenuItem.Info(t("speed.down"), or(s.down?.let { speedText(it) + " " + mbit }, s.phase == SpeedPhase.Down)))
        add(MenuItem.Info(t("speed.up"), or(s.up?.let { speedText(it) + " " + mbit }, s.phase == SpeedPhase.Up)))
        when {
            s.phase == SpeedPhase.Failed -> add(MenuItem.Note(t("speed.failed"), accent = true))
            s.phase == SpeedPhase.Idle -> add(MenuItem.Note(t("speed.about")))
            else -> add(MenuItem.Note(t("speed.used", "mb" to "%.0f".format(s.mb))))
        }
    }
    OsMenu(items, wheelIndex, press, onRows, modifier)
}
