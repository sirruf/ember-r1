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
import androidx.compose.ui.platform.LocalView
import io.github.sirruf.ember.accessory.AccLink
import io.github.sirruf.ember.accessory.AccState
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.bluetooth.BluetoothController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Settings → Bluetooth and devices, one list for everything: «Мои устройства» — headphones, the car, MESH, Flipper
 * (a press connects or switches); «Новое» — one search for all of them, during which the R1 is visible too, so a car
 * can find it: its question comes on the same row, where the selection is. «Забыть» (twice) at the end.
 */
@Composable
fun bluetoothItems(bt: BluetoothController, acc: Accessories?): List<MenuItem> {
    val s by bt.state.collectAsState()
    val a by (acc?.state ?: remember { MutableStateFlow(AccState(supported = false)) }).collectAsState()
    val perms = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { bt.permissionsChanged() }
    DisposableEffect(Unit) {
        bt.refresh()
        if (!bt.permitted()) ask.launch(perms)
        onDispose { bt.stopScan(); bt.hide(); bt.clearMessage(); acc?.stopScan(); acc?.clearMessage() }
    }
    // Connection state and battery come in on their own pace.
    LaunchedEffect(Unit) { while (true) { delay(3000); bt.refresh() } }
    // The code is compared while the person looks at the car: the R1 must not fall asleep over the question.
    val view = LocalView.current
    DisposableEffect(s.visible) { if (s.visible) view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val request = s.request
    LaunchedEffect(request != null) { if (request != null) acc?.stopScan() }

    return buildList {
        if (!s.supported) { add(MenuItem.Note(t("bluetooth.this_device_has_no"))); return@buildList }
        if (!s.permitted) {
            add(MenuItem.Action(t("bluetooth.allow_bluetooth"), "›") { ask.launch(perms) })
            return@buildList
        }
        val onOff = if (s.enabled) t("bluetooth.on") else t("common.off")
        if (s.privileged) add(MenuItem.Action("Bluetooth", onOff) { bt.setEnabled(!s.enabled) }) else add(MenuItem.Info("Bluetooth", onOff))
        if (!s.privileged) add(MenuItem.Note(t("bluetooth.pairing_needs_ember_0"), accent = true))
        if (!s.enabled) { s.message?.let { add(MenuItem.Note(it)) }; return@buildList }

        if (s.paired.isNotEmpty() || a.paired.isNotEmpty()) add(MenuItem.Section(t("bt.mine")))
        s.paired.forEach { d ->
            val caption = when {
                s.busy == d.address -> t("bluetooth.connecting")
                d.connected -> t("bluetooth.connected") + (d.battery?.let { " · $it%" } ?: "")
                else -> t("bluetooth.not_connected")
            }
            add(MenuItem.Action(d.name, if (d.connected) t("bluetooth.off") else t("bluetooth.on_2"), caption, id = "bt:" + d.address) {
                if (d.connected) bt.disconnect(d.address) else bt.connect(d.address)
            })
        }
        a.paired.forEach { x ->
            val on = a.enabled(x)
            val caption = "${x.kind.title.uppercase()} · ${if (on) linkLine(a, x) else t("bluetooth.switched_off")}"
            add(MenuItem.Action(x.name, if (on) t("common.on") else t("common.off_2"), caption, id = "acc:" + x.address) { acc?.setEnabled(x, !on) })
            if (on && a.linkOf(x) != AccLink.On) add(MenuItem.Action(t("common.reconnect"), "↻", x.kind.deck, id = "again:" + x.address) { acc?.reconnect(x) })
        }

        add(MenuItem.Section(t("bt.new")))
        val scanning = s.scanning || a.scanning
        if (request != null) {
            add(MenuItem.Action(t("bt.ask", "name" to request.name), t("bt.ask.yes"),
                request.code?.let { t("bt.ask.code", "code" to it) } ?: t("bt.ask.nocode"), id = "bt:find") { bt.answer(true) })
            add(MenuItem.Action(t("bt.ask.no"), "✕", id = "bt:no") { bt.answer(false) })
        } else add(MenuItem.Action(t("bt.find"), if (scanning) t("bluetooth.x") else "↻", if (s.visible) t("bt.visible", "name" to s.myName) else null, id = "bt:find") {
            if (!scanning) { bt.find(); acc?.scan() }
        })
        s.message?.let { add(MenuItem.Note(it, accent = true)) }
        a.message?.let { add(MenuItem.Note(it, accent = true)) }
        if (request == null) {
            a.found.forEach { x ->
                add(MenuItem.Action(x.name, if (a.busy == x.address) "…" else t("bluetooth.pair"), x.kind.title.uppercase(), id = "new:" + x.address) {
                    if (a.busy == null) { bt.stopScan(); bt.hide(); acc?.pair(x) }
                })
            }
            // The classic search hears the accessories too: each is shown once, as what it is.
            val known = a.found.map { it.address }.toSet()
            s.found.filter { it.address !in known }.forEach { d ->
                add(MenuItem.Action(d.name, if (s.busy == d.address) "…" else t("bluetooth.pair"), if (d.audio) t("bt.kind.audio") else null, id = "new:" + d.address) {
                    acc?.stopScan(); bt.pair(d.address)
                })
            }
            add(MenuItem.Note(t("bt.how")))
        }
        s.paired.forEach { d ->
            add(MenuItem.Action(t("bt.forget", "name" to d.name), "✕", id = "forget:" + d.address, confirm = t("forget.named", "name" to d.name)) { bt.forget(d.address) })
        }
        a.paired.forEach { x ->
            add(MenuItem.Action(t("bt.forget", "name" to x.name), "✕", x.kind.deck, id = "forget:" + x.address, confirm = t("forget.named", "name" to x.name)) { acc?.forget(x) })
        }
    }
}
