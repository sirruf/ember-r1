package io.github.sirruf.ember.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.accessory.AccLink
import io.github.sirruf.ember.accessory.AccState
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.accessory.Accessory
import kotlinx.coroutines.delay

/** «● НА СВЯЗИ · 92%», «○ ИЩУ», «○ НЕТ СВЯЗИ». */
internal fun linkLine(s: AccState, a: Accessory): String = when (s.linkOf(a)) {
    AccLink.On -> t("devices.linked") + (s.battery[a.address]?.let { " · $it%" } ?: "")
    AccLink.Connecting -> t("common.searching")
    AccLink.Off -> t("common.no_link")
}

/**
 * An accessory from its home row: what it is, the link, the battery; reconnect, forget. Its own functions (MESH
 * channels and radar, Flipper's menu) come here in the next builds.
 */
@Composable
fun DeviceScreen(kind: AccKind, acc: Accessories, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, onGone: () -> Unit) = OsScale {
    val s by acc.state.collectAsState()
    val a = s.of(kind)
    LaunchedEffect(a == null) { if (a == null) onGone() }
    val armed = asking("forget")
    val sub = "// " + listOfNotNull(kind.title, a?.let { linkLine(s, it) }).joinToString(" · ").uppercase()
    OsScreen(kind.deck, sub, t("menu.hint"), flash) {
        if (a == null) return@OsScreen
        val link = s.linkOf(a)
        val items = buildList {
            add(MenuItem.Info(t("common.name"), a.name))
            add(MenuItem.Info(t("common.link"), when (link) {
                AccLink.On -> t("devices.bluetooth_le"); AccLink.Connecting -> t("devices.searching"); AccLink.Off -> t("common.none") }))
            add(MenuItem.Info(t("common.battery"), s.battery[a.address]?.let { "$it%" } ?: "—"))
            add(MenuItem.Info(t("devices.address"), a.address))
            if (link != AccLink.On) add(MenuItem.Action(t("common.reconnect"), "↻") { acc.reconnect(a) })
            add(MenuItem.Action(t("common.forget"), "✕", id = "forget", confirm = t("forget.accessory")) { acc.forget(a) })
            add(MenuItem.Note(when {
                armed -> t("common.press_again_to_forget")
                link != AccLink.On && kind == AccKind.Mesh -> t("devices.the_node_holds_one")
                link != AccLink.On -> t("common.flipper_settings_bluetooth_on")
                kind == AccKind.Mesh -> t("devices.channels_messages_and_the")
                else -> t("devices.the_flipper_menu_sub")
            }, accent = armed))
        }
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}
