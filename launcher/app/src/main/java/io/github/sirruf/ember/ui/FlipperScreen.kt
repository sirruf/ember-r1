package io.github.sirruf.ember.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.accessory.AccLink
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.accessory.FlipperCodec
import io.github.sirruf.ember.accessory.FlipperCodec.Key
import kotlinx.coroutines.delay

/**
 * Flipper Zero (its home row). The card: link, firmware, battery, SD card; «Экран Flipper» opens the remote — its
 * 128×64 screen mirrored in its own colours, the R1 wheel and button acting as its buttons ([remote] = pageEdit).
 */
@Composable
fun FlipperScreen(acc: Accessories, remote: Boolean, axis: Boolean, wheelIndex: Int, press: Int, flash: String?,
                  onRows: (Int) -> Unit, onRemote: (Boolean) -> Unit, onCards: () -> Unit = {}, onGone: () -> Unit) = OsScale {
    val s by acc.state.collectAsState()
    val f by acc.flipper.state.collectAsState()
    val a = s.of(AccKind.Flipper)
    LaunchedEffect(a == null) { if (a == null) onGone() }
    DisposableEffect(remote, f.ready) { acc.flipper.screenWanted(remote && f.ready); onDispose { if (remote) acc.flipper.screenWanted(false) } }
    if (a == null) return@OsScale
    val link = s.linkOf(a)
    val sub = "// " + when { f.ready -> t("common.linked"); link == AccLink.Off -> t("common.no_link_2"); else -> t("flipper.connecting") }
    if (remote) {
        OsScreen(t("flipper.flipper"), sub, if (axis) t("flipper.wheel_press_ok_2")
            else t("flipper.wheel_press_ok_2_2"), flash) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Mirror(f.frame) { k -> acc.flipper.key(k) }
                OsText(when {
                    !f.ready -> t("flipper.waiting_for_the_flipper")
                    f.frame == null -> t("flipper.starting_the_screen")
                    else -> t("flipper.touch_edges_arrows_centre")
                }, OsType.Small, color = Os.Ash, lines = 2)
            }
        }
        return@OsScale
    }
    val armed = asking("forget")
    OsScreen("FLIPPER", sub, t("menu.hint"), flash) {
        val items = buildList {
            add(MenuItem.Action(t("flipper.flipper_screen"), "›", t("flipper.control_from_the_r1")) { onRemote(true) })
            add(MenuItem.Action(t("flipper.nfc_and_rfid_cards"), "›", t("flipper.read_your_card")) { onCards() })
            add(MenuItem.Info(t("common.name"), f.name.ifBlank { a.name }))
            add(MenuItem.Info(t("flipper.firmware"), f.firmware))
            val charging = f.power["charge_state"]?.let { it == "charging" } == true
            add(MenuItem.Info(t("common.battery"), (f.power["charge_level"] ?: s.battery[a.address]?.toString())?.let { "$it%" + if (charging) " ↑" else "" } ?: "—"))
            if (f.sdTotal > 0) add(MenuItem.Info(t("flipper.sd_card"), t("flipper.free") + gb(f.sdFree) + " / " + gb(f.sdTotal)))
            if (link != AccLink.On) add(MenuItem.Action(t("common.reconnect"), "↻") { acc.reconnect(a) })
            add(MenuItem.Action(t("common.forget"), "✕", id = "forget", confirm = t("forget.accessory")) { acc.forget(a) })
            add(MenuItem.Note(when {
                armed -> t("common.press_again_to_forget")
                link != AccLink.On -> t("common.flipper_settings_bluetooth_on")
                !f.ready -> t("flipper.linked_the_flipper_does")
                else -> t("flipper.flipper_screen_all_its")
            }, accent = armed))
        }
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}

private fun gb(b: Long): String = if (b >= 1L shl 30) "%.1f ".format(b / (1L shl 30).toDouble()) + t("common.gb") else "${b shr 20} " + t("common.mb")

/** The Flipper's LCD: dark pixels on its orange backlight, 2:1. Taps: the edges are arrows, the middle is OK. */
@Composable
private fun Mirror(frame: ByteArray?, onKey: (Key) -> Unit) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(2f).border(2.dp, Os.Signal).padding(4.dp).pointerInput(Unit) {
        detectTapGestures { p ->
            val x = p.x / size.width; val y = p.y / size.height
            onKey(when {
                x < .25f -> Key.LEFT; x > .75f -> Key.RIGHT
                y < .3f -> Key.UP; y > .7f -> Key.DOWN
                else -> Key.OK
            })
        }
    }) {
        drawRect(if (frame == null) Os.Ember else Os.Signal)
        if (frame == null) return@Canvas
        val px = size.width / 128f; val py = size.height / 64f
        for (y in 0 until 64) for (x in 0 until 128) if (FlipperCodec.pixel(frame, x, y))
            drawRect(Os.Void, Offset(x * px, y * py), Size(px + .5f, py + .5f))
    }
}
