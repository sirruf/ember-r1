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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.sirruf.ember.app.PairingState
import io.github.sirruf.ember.data.LinkState
import io.github.sirruf.ember.qr.QrScanner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Settings → Pairing with the r1-server: a QR or a code (typed on the EMBER keyboard). Paired: what the
 * device knows about the server, and «Забыть сервер» (twice).
 */
@Composable
fun PairingPage(state: PairingState, link: LinkState, onPair: (String) -> Unit, onUnpair: () -> Unit, wheelIndex: Int, press: Int, onRows: (Int) -> Unit, modifier: Modifier = Modifier,
                onBack: () -> Unit = {}) {
    val armed = asking("unpair")
    var scanning by remember { mutableStateOf(false) }
    var camError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scanning = true else camError = t("common.no_camera_access")
    }
    val items = buildList {
        when (state) {
            is PairingState.Paired -> {
                val p = state.pairing
                val until = if (p.expiresAt > 0) Instant.ofEpochSecond(p.expiresAt).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("d MMM", I18n.lang.locale)) else "—"
                add(MenuItem.Info(t("common.server"), p.url.removePrefix("https://")))
                add(MenuItem.Info(t("pairing.device"), p.deviceId.removePrefix("r1_").take(8)))
                add(MenuItem.Info(t("pairing.key"), t("pairing.in_keystore")))
                add(MenuItem.Info(t("pairing.encryption"), "r1-v2 · ${p.serverKeyId.take(6)}"))
                add(MenuItem.Info(t("pairing.valid_until"), until))
                add(MenuItem.Info(t("common.link"), if (link.coreConnected) t("pairing.online") else link.network))
                add(MenuItem.Action(t("pairing.forget_server"), "✕", id = "unpair", confirm = t("forget.server"), onPress = onUnpair))
                add(MenuItem.Note(if (armed) t("pairing.press_again_the_key")
                    else t("pairing.the_key_is_deleted"), accent = armed))
            }
            else -> {
                if (scanning && state !is PairingState.Working) {
                    add(MenuItem.Custom("qr") {
                        Box(Modifier.fillMaxWidth().height(250.dp).border(1.dp, Os.Signal)) {
                            QrScanner(onResult = { scanning = false; onPair(it) }, onError = { scanning = false; camError = it }, modifier = Modifier.fillMaxSize())
                            Box(Modifier.align(Alignment.Center).size(160.dp).border(2.dp, Os.Signal))
                        }
                    })
                    add(MenuItem.Action(t("common.cancel")) { scanning = false })
                    return@buildList
                }
                if (state is PairingState.Working) add(MenuItem.Info(t("pairing.pairing"), t("pairing.working")))
                else {
                    add(MenuItem.Action(t("pairing.scan_qr"), "CAM") {
                        camError = null
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                        else askCamera.launch(Manifest.permission.CAMERA)
                    })
                    add(MenuItem.Action(t("pairing.enter_the_code"), "⌨") {
                        Keys.open(KeySession(KeyField.Code, t("common.code"), t("pairing.pairing_2"), "R1P-XXXXX-XXXXX", t("common.pair"),
                            maxLength = 200, minLength = 5, onDone = { onPair(it); true }))
                    })
                }
                camError?.let { add(MenuItem.Note(it, accent = true)) }
                if (state is PairingState.Failed) add(MenuItem.Note(state.message, accent = true))
                add(MenuItem.Note(t("pairing.the_server_gives_the")))
            }
        }
    }
    // Paired, the only row is «Забыть сервер»: the page opens on its header, never on it.
    OsMenu(items, wheelIndex, press, onRows, modifier, focus = if (state is PairingState.Paired) io.github.sirruf.ember.app.HEADER else null)
}
