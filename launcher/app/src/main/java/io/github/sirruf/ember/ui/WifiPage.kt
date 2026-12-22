package io.github.sirruf.ember.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.sirruf.ember.qr.QrScanner
import io.github.sirruf.ember.wifi.WifiController
import io.github.sirruf.ember.wifi.WifiCredentials
import io.github.sirruf.ember.wifi.WifiNet
import io.github.sirruf.ember.wifi.WifiQr
import io.github.sirruf.ember.wifi.WifiSecurity

/**
 * Settings → Wi-Fi (canvas view «wifi»): the network the R1 is on, the ones nearby with their signal, the saved
 * ones. Press on an open network joins it; on a closed one opens the keyboard for the password. The current and
 * the saved networks are forgotten by a second press. A Wi-Fi QR code joins without typing.
 */
@Composable
fun WifiPage(wifi: WifiController, wheelIndex: Int, press: Int, onRows: (Int) -> Unit, modifier: Modifier = Modifier, onSpeed: () -> Unit = {}) {
    val state by wifi.state.collectAsState()
    val portal by wifi.portal.state.collectAsState()
    val openPortal = LocalOpenPortal.current
    var scanning by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scanning = true else note = t("common.no_camera_access")
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { wifi.refresh(); wifi.scan() }
    DisposableEffect(Unit) {
        wifi.start()
        if (!state.deviceOwner && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES))
        }
        onDispose { wifi.stop(); wifi.clearMessage() }
    }

    fun join(n: WifiNet) {
        if (n.security == WifiSecurity.Open) { wifi.connect(WifiCredentials(n.ssid, null, WifiSecurity.Open)); return }
        val sec = when (n.security) { WifiSecurity.Wep -> "WEP"; WifiSecurity.Sae -> "WPA3"; else -> "WPA2" }
        Keys.open(KeySession(KeyField.Wifi, t("wifi.password"), "// ${n.ssid}", t("wifi.network_password"), t("wifi.join"),
            info = "$sec · ${bars(n.level)}", maxLength = 63, minLength = if (n.security == WifiSecurity.Wep) 5 else 8,
            onDone = { pw -> wifi.connect(WifiCredentials(n.ssid, pw, n.security)); true }))
    }

    val items = buildList {
        if (scanning) {
            add(MenuItem.Custom("qr") {
                Box(Modifier.fillMaxWidth().height(250.dp).border(1.dp, Os.Signal)) {
                    QrScanner(
                        onResult = { raw ->
                            scanning = false
                            val c = WifiQr.parse(raw)
                            if (c == null) note = t("wifi.not_a_wi_fi") else { note = null; wifi.connect(c) }
                        },
                        onError = { scanning = false; note = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(Modifier.align(Alignment.Center).size(160.dp).border(2.dp, Os.Signal))
                }
            })
            add(MenuItem.Action(t("common.cancel")) { scanning = false })
            return@buildList
        }
        if (!state.enabled) {
            if (state.deviceOwner) add(MenuItem.Action(t("wifi.turn_wi_fi_on"), t("common.off")) { wifi.enable() })
            else add(MenuItem.Info("Wi-Fi", t("common.off_3")))
        }
        portal?.let { p ->
            add(MenuItem.Action(t("wifi.sign_in"), "›", caption = if (p.confirmed) t("wifi.sign_in_page") else t("wifi.no_internet")) { openPortal() })
        }
        state.current?.let { ssid ->
            val saved = state.saved.firstOrNull { it.ssid == ssid }
            // A fact, not a button: the wheel never lands on «forget» on entering the page («Забыть» is with the saved ones).
            add(MenuItem.Info("✓ $ssid", bars(state.currentLevel)))
            add(MenuItem.Action(t("set.speed"), "›", id = "speed") { onSpeed() })
        }
        (note ?: state.message)?.let { add(MenuItem.Note(it, accent = note != null)) }
        if (state.enabled) {
            add(MenuItem.Section(t("wifi.nearby")))
            val others = state.found.filter { it.ssid != state.current }.take(10)
            others.forEach { n ->
                add(MenuItem.Action(n.ssid, bars(n.level), if (n.security == WifiSecurity.Open) t("wifi.open") else t("wifi.secured")) { join(n) })
            }
            if (others.isEmpty()) add(MenuItem.Note(t("wifi.no_other_networks_found")))
            add(MenuItem.Action(t("wifi.scan_again"), "↻") { wifi.scan() })
            add(MenuItem.Action(t("wifi.wi_fi_qr_code"), "CAM") {
                note = null
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                else askCamera.launch(Manifest.permission.CAMERA)
            })
            // Low in the list: a press on entering the page must not drop the link.
            if (state.deviceOwner) add(MenuItem.Action(t("wifi.turn_wi_fi_off"), t("common.on")) { wifi.setEnabled(false) })
        }
        val saved = state.saved.sortedBy { it.ssid != state.current }
        if (saved.isNotEmpty() && state.deviceOwner) {
            add(MenuItem.Section(t("wifi.saved")))
            saved.forEach { s -> add(MenuItem.Action(s.ssid, t("wifi.forget"), id = "forget:" + s.ssid, confirm = t("forget.named", "name" to s.ssid)) { wifi.forget(s) }) }
        }
        if (!state.deviceOwner) add(MenuItem.Note(t("wifi.without_system_rights_a")))
    }
    OsMenu(items, wheelIndex, press, onRows, modifier)
}

/** Signal as four bars: `▂▄▆█` with the missing ones as dots. */
internal fun bars(level: Int) = "▂▄▆█".take(level.coerceIn(0, 4)).padEnd(4, '·')
