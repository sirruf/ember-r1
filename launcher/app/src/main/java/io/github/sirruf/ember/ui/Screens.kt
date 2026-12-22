package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.admin.Power
import io.github.sirruf.ember.admin.SystemSetup
import io.github.sirruf.ember.app.PairingState
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.data.LinkState
import io.github.sirruf.ember.net.DataVia
import io.github.sirruf.ember.net.Radio
import io.github.sirruf.ember.speech.SpeechLang
import io.github.sirruf.ember.update.OsState
import io.github.sirruf.ember.update.UpdateState
import io.github.sirruf.ember.wifi.WifiController

/** Settings: the pages, most used first; the wheel moves, the button opens a page, each row shows its live value. */
@Composable
fun SettingsScreen(index: Int, flash: String?, d: SettingsDeps, onTap: (Int) -> Unit) = OsScale {
    OsScreen(
        title = t("set.title"),
        sub = "// " + systemName().uppercase(),
        hint = t("set.hint"),
        flash = flash,
    ) {
        // More pages than fit the screen: the list follows the wheel.
        val list = rememberLazyListState()
        LaunchedEffect(index) { list.animateScrollToItem((index - 3).coerceAtLeast(0)) }
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(SettingsPage.listed.size) { i ->
                val p = SettingsPage.listed[i]
                OsRow(p.title, selected = i == index, value = settingsValue(p, d), padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { onTap(i) }
            }
        }
    }
}

/** What the row says on the right: the state now, not a description. */
@Composable
internal fun settingsValue(p: SettingsPage, d: SettingsDeps): String {
    val c = LocalContext.current
    return when (p) {
        SettingsPage.Wifi -> {
            // The controller is fresh only on its own page: ask it once here too; the radio monitor knows the link meanwhile.
            LaunchedEffect(Unit) { d.wifi.refresh() }
            val w = d.wifi.state.collectAsState().value
            when {
                w.current != null -> w.current
                w.enabled || d.radio.wifi != null -> if (d.radio.via == DataVia.Wifi) "✓" else t("set.v.none")
                else -> t("set.v.off")
            }
        }
        SettingsPage.Bluetooth -> {
            val bt = d.bt?.state?.collectAsState()?.value
            val acc = d.acc?.state?.collectAsState()?.value
            when {
                bt != null && bt.supported && !bt.enabled -> t("set.v.off")
                else -> bt?.paired?.firstOrNull { it.connected }?.name
                    ?: ((bt?.paired?.size ?: 0) + (acc?.paired?.size ?: 0)).let { n -> if (n == 0) "—" else t("set.v.devices", "n" to n) }
            }
        }
        SettingsPage.Sound -> io.github.sirruf.ember.audio.Sound.steps(c, android.media.AudioManager.STREAM_MUSIC).let { (v, max) -> "${v * 100 / max.coerceAtLeast(1)}%" }
        SettingsPage.Display -> SystemSetup.sleepLabel(SystemSetup.screenTimeout(c))
        SettingsPage.Voice -> I18n.lang.title
        SettingsPage.Data -> t("set.v.server")
        SettingsPage.Backup -> backupLine(io.github.sirruf.ember.backup.Backup.state.collectAsState().value)
        SettingsPage.Cellular -> if (!d.radio.sim) t("set.v.nosim")
            else listOfNotNull(d.radio.operator?.takeIf { it.isNotBlank() }, d.radio.gen).joinToString(" · ").ifEmpty { "—" }
        SettingsPage.Server -> when {
            d.pairing !is PairingState.Paired -> t("set.v.unpaired")
            d.link.coreConnected -> t("set.v.online")
            else -> t("set.v.offline")
        }
        SettingsPage.Gestures, SettingsPage.Apn, SettingsPage.Speed -> "›"
        SettingsPage.About -> d.appVersion
    }
}

/** What a settings page needs from the app (one bag instead of twenty parameters). */
class SettingsDeps(
    val link: LinkState, val pairing: PairingState, val onPair: (String) -> Unit, val onUnpair: () -> Unit,
    val wifi: WifiController, val radio: Radio, val voiceLang: SpeechLang, val onNextLang: () -> Unit,
    val refineOnServer: Boolean, val onToggleRefine: () -> Unit, val onNextUiLang: () -> Unit,
    val update: UpdateState, val appVersion: String, val onCheckUpdate: () -> Unit,
    val os: OsState, val onOs: () -> Unit, val bt: io.github.sirruf.ember.bluetooth.BluetoothController?,
    val acc: io.github.sirruf.ember.accessory.Accessories? = null,
    val onBack: () -> Unit = {},
    val onTutorial: () -> Unit = {},
    /** Opens a page under this one (Связь → Точка доступа); back returns here. */
    val onSubPage: (SettingsPage) -> Unit = {},
)

/**
 * A settings page. Most are a [OsMenu] built here; Sound, Wi-Fi, Bluetooth and Pairing have their own files.
 * The wheel walks the actions, the button runs one; [editing]/[nudge] belong to the Sound sliders.
 */
@Composable
fun SettingsPageScreen(
    page: SettingsPage, d: SettingsDeps, wheelIndex: Int, press: Int, flash: String?,
    editing: Boolean, nudge: Int, onEdit: (Boolean) -> Unit, onRows: (Int) -> Unit,
) = OsScale {
    var rows by remember(page) { mutableStateOf(0) }
    val report: (Int) -> Unit = { rows = it; onRows(it) }
    val hint = when {
        page == SettingsPage.Sound && editing -> t("screens.wheel_louder_quieter_press")
        rows == 0 -> t("common.swipe_back")
        rows == 1 -> t("screens.press_run_swipe_back")
        else -> t("menu.hint")
    }
    OsScreen(page.title, settingsValue(page, d).takeIf { it != "›" && it.isNotEmpty() }?.let { "// " + it.uppercase() }, hint, flash) {
        val m = Modifier.weight(1f)
        when (page) {
            SettingsPage.Sound -> SoundPage(wheelIndex, press, editing, nudge, onEdit, report, m)
            SettingsPage.Wifi -> WifiPage(d.wifi, wheelIndex, press, report, m, onSpeed = { d.onSubPage(SettingsPage.Speed) })
            SettingsPage.Bluetooth -> d.bt?.let { bluetoothItems(it, d.acc) }.orEmpty().let { items ->
                // Not on the switch: the first press there turned Bluetooth off instead of looking for a device.
                OsMenu(items, wheelIndex, press, report, m, focus = "bt:find".takeIf { id -> items.any { it is MenuItem.Action && it.key == id } }) }
            SettingsPage.Apn -> ApnPage(d.radio, wheelIndex, press, report, m)
            SettingsPage.Speed -> SpeedPage(d.radio, wheelIndex, press, report, m)
            SettingsPage.Server -> PairingPage(d.pairing, d.link, d.onPair, d.onUnpair, wheelIndex, press, report, m, onBack = d.onBack)
            else -> OsMenu(menuFor(page, d), wheelIndex, press, report, m)
        }
    }
}

/** The simple pages: facts and a few actions; two-step ones (erase, restart, power off) ask «ещё раз?» first. */
@Composable
private fun menuFor(page: SettingsPage, d: SettingsDeps): List<MenuItem> {
    val pack by io.github.sirruf.ember.speech.SpeechPack.state.collectAsState()
    val voices by io.github.sirruf.ember.speech.VoicePack.state.collectAsState()
    val context = LocalContext.current
    val armed = LocalPage.current?.confirm
    var adbOn by remember { mutableStateOf(SystemSetup.adbEnabled(context)) }
    var autoTz by remember { mutableStateOf(SystemSetup.autoTimeZone(context)) }
    var sleepMs by remember { mutableStateOf(SystemSetup.screenTimeout(context)) }
    var crashOn by remember { mutableStateOf(io.github.sirruf.ember.diag.Diag.crashes(context)) }
    var telemetryOn by remember { mutableStateOf(io.github.sirruf.ember.diag.Diag.telemetry(context)) }
    var geoOn by remember { mutableStateOf(io.github.sirruf.ember.app.geoForAssistant(context)) }
    var modem by remember { mutableStateOf(io.github.sirruf.ember.admin.Cellular.modemOn(context)) }
    var cellData by remember { mutableStateOf(io.github.sirruf.ember.admin.Cellular.dataOn(context)) }
    var roaming by remember { mutableStateOf(io.github.sirruf.ember.admin.Cellular.roamingOn(context)) }
    var trafficFrom by remember { mutableStateOf(if (page == SettingsPage.Cellular) io.github.sirruf.ember.admin.Traffic.since(context) else 0L) }
    // The system's counters move while the page is open: read them now and then (off the main thread).
    val traffic by androidx.compose.runtime.produceState<Long?>(null, page, trafficFrom) {
        if (page != SettingsPage.Cellular) return@produceState
        while (true) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.github.sirruf.ember.admin.Traffic.used(context) }
            kotlinx.coroutines.delay(5_000)
        }
    }
    var speakOn by remember { mutableStateOf(io.github.sirruf.ember.app.speakAnswers(context)) }
    val needsImage = { android.widget.Toast.makeText(context, t("screens.needs_ember_0_1"), android.widget.Toast.LENGTH_SHORT).show() }
    val needsSystem = { android.widget.Toast.makeText(context, t("common.needs_the_system_build"), android.widget.Toast.LENGTH_SHORT).show() }
    fun twice(key: String, label: String, value: String = "›", run: () -> Unit) =
        MenuItem.Action(label, value, id = key, confirm = "$label?", onPress = run)
    val on = t("common.on"); val off = t("common.off_2")
    return when (page) {
        SettingsPage.Cellular -> listOfNotNull(
            MenuItem.Info(t("common.network"), cellLine(d.radio)),
            MenuItem.Action(t("screens.modem"), if (modem) on else off) { io.github.sirruf.ember.admin.Cellular.setModem(context, !modem)?.let { modem = it } ?: needsImage() },
            MenuItem.Action(t("screens.mobile_data"), if (cellData) on else off) { io.github.sirruf.ember.admin.Cellular.setData(context, !cellData)?.let { cellData = it; if (it) io.github.sirruf.ember.admin.Offline.dataOn(context) } ?: needsImage() },
            MenuItem.Action(t("screens.roaming"), if (roaming) on else off) { io.github.sirruf.ember.admin.Cellular.setRoaming(context, !roaming)?.let { roaming = it } ?: needsImage() },
            MenuItem.Action(t("traffic.title"), traffic?.let { bytesLabel(it) } ?: "—",
                caption = t("traffic.since", "date" to java.text.SimpleDateFormat("dd.MM", java.util.Locale.ROOT).format(java.util.Date(trafficFrom))),
                id = "traffic", confirm = t("traffic.reset_q")) { trafficFrom = io.github.sirruf.ember.admin.Traffic.reset(context) },
            if (d.radio.sim) MenuItem.Action(t("apn.title"), io.github.sirruf.ember.admin.Apn.inUse(context) ?: "›", id = "apn") { d.onSubPage(SettingsPage.Apn) } else null,
            if (d.radio.sim) MenuItem.Action(t("set.speed"), "›", id = "speed") { d.onSubPage(SettingsPage.Speed) } else null,
            MenuItem.Info(t("screens.number"), if (!d.radio.sim) t("screens.no_sim") else d.radio.number ?: t("screens.not_on_sim")),
            MenuItem.Info("IMEI", d.radio.imei ?: t("screens.no_access")),
            MenuItem.Info("ICCID", if (!d.radio.sim) t("screens.no_sim") else d.radio.iccid ?: t("screens.no_access")),
            MenuItem.Info(t("screens.data_via"), when (d.radio.via) { DataVia.Wifi -> "Wi-Fi"; DataVia.Cell -> t("screens.cellular"); DataVia.None -> t("common.no_network") }),
            if (armed == "traffic") MenuItem.Note(t("traffic.reset_hint"), accent = true) else null,
        )
        SettingsPage.Data -> listOf(
            twice("memory", t("screens.assistant_memory"),
                io.github.sirruf.ember.tools.Memory.all(context).size.let { n -> if (n == 0) t("screens.empty") else t("screens.facts", "n" to n) }) {
                io.github.sirruf.ember.tools.Memory.clear(context)
            },
            MenuItem.Action(t("screens.crash_reports"), if (crashOn) on else off) { crashOn = io.github.sirruf.ember.diag.Diag.toggleCrashes(context) },
            MenuItem.Action(t("screens.telemetry"), if (telemetryOn) on else off) { telemetryOn = io.github.sirruf.ember.diag.Diag.toggleTelemetry(context) },
            MenuItem.Action(t("screens.location_for_assistant"), if (geoOn) on else off) { geoOn = io.github.sirruf.ember.app.toggleGeoForAssistant(context) },
            MenuItem.Info(t("screens.keep_audio"), t("common.none")),
            MenuItem.Info(t("screens.rabbit_cloud"), t("screens.removed")),
            if (armed == "memory") MenuItem.Note(t("screens.press_again_to_erase"), accent = true)
            else MenuItem.Note(t("screens.everything_goes_to_our")),
        )
        SettingsPage.Backup -> backupItems()
        SettingsPage.Voice -> listOfNotNull(
            MenuItem.Action(t("screens.interface_language"), I18n.lang.title, onPress = d.onNextUiLang),
            MenuItem.Action(t("screens.recognition_language"), d.voiceLang.title, onPress = d.onNextLang),
            if (d.voiceLang != SpeechLang.Es || pack == io.github.sirruf.ember.speech.PackState.Ready) null else MenuItem.Info(t("speechpack.title"), packLine(pack)),
            if (voices == io.github.sirruf.ember.speech.PackState.Ready) null else MenuItem.Info(t("voicepack.title"), voiceLine(voices)),
            MenuItem.Action(t("common.spoken_answers"), if (speakOn) on else t("common.text")) { speakOn = io.github.sirruf.ember.app.toggleSpeakAnswers(context) },
            MenuItem.Info(t("screens.recognition"), t("screens.on_device")),
            if (d.voiceLang == SpeechLang.Es) MenuItem.Info(t("screens.refinement"), t("speechpack.not_needed"))
            else MenuItem.Action(t("screens.refinement"), if (d.refineOnServer) t("screens.on_the_server") else off, onPress = d.onToggleRefine),
            MenuItem.Info(t("screens.audio_leaves"), if (d.refineOnServer && d.voiceLang != SpeechLang.Es) t("screens.only_to_server") else t("screens.never")),
            MenuItem.Note(t(if (d.voiceLang == SpeechLang.Es) "speechpack.note" else "screens.the_draft_is_made")),
        )
        SettingsPage.Display -> listOf(
            MenuItem.Info(t("common.brightness"), t("screens.in_the_panel")),
            MenuItem.Action(t("screens.sleep_after"), SystemSetup.sleepLabel(sleepMs)) { SystemSetup.nextScreenTimeout(context)?.let { sleepMs = it } ?: needsSystem() },
            MenuItem.Info(t("screens.time_zone"), zoneLine(autoTz)),
            MenuItem.Action(t("screens.detect_automatically"), if (autoTz) on else off) { SystemSetup.toggleAutoTimeZone(context)?.let { autoTz = it } ?: needsSystem() },
            MenuItem.Action(t("screens.night_clock"), Night.label()) { Night.toggle(context) },
            MenuItem.Action(t("screens.text_size"), TextSize.label()) { TextSize.next(context) },
        )
        SettingsPage.About -> listOfNotNull(
            MenuItem.Info(t("screens.system"), systemName()),
            MenuItem.Info(t("screens.launcher"), d.appVersion),
            MenuItem.Action(t("common.update"), updateLine(d.update), onPress = d.onCheckUpdate),
            if (d.os !is OsState.Idle || d.os.blocked == null) MenuItem.Action(t("screens.system_update"), osLine(d.os), onPress = d.onOs)
            else MenuItem.Info(t("screens.system_update"), osLine(d.os)),
            MenuItem.Info(t("screens.model"), android.os.Build.MODEL),
            MenuItem.Action(t("screens.usb_debugging"), if (adbOn) on else off) { SystemSetup.toggleAdb(context)?.let { adbOn = it } ?: needsSystem() },
            twice("restart", t("screens.restart")) { Power.run(context, false) },
            twice("off", t("screens.power_off")) { Power.run(context, true) },
            armed?.takeIf { it == "restart" || it == "off" }?.let { MenuItem.Note(t("confirm.hint"), accent = true) },
        )
        // Pages with their own files.
        SettingsPage.Gestures -> listOf(MenuItem.Action(t("gest.learn"), "›", id = "learn", onPress = d.onTutorial)) +
            GESTURES.map { (k, v) -> MenuItem.Info(t(k), t(v)) }
        SettingsPage.Sound, SettingsPage.Wifi, SettingsPage.Bluetooth, SettingsPage.Server, SettingsPage.Apn, SettingsPage.Speed -> emptyList()
    }
}

/** The whole device in one table: what each gesture does everywhere (the exceptions are said on their screens). */
internal val GESTURES = listOf(
    "gest.press" to "gest.press.v", "gest.double" to "gest.double.v", "gest.triple" to "gest.triple.v", "gest.hold" to "gest.hold.v",
    "gest.wheel" to "gest.wheel.v", "gest.top" to "gest.top.v", "gest.down" to "gest.down.v", "gest.up" to "gest.up.v", "gest.back" to "gest.back.v", "gest.sleep" to "gest.sleep.v",
)

/** `0 МБ`, `12,3 МБ`, `1,24 ГБ`. */
internal fun bytesLabel(b: Long): String {
    val mb = b / 1_000_000.0
    fun f(x: Double, d: Int) = String.format(java.util.Locale.ROOT, "%.${d}f", x).let { if (I18n.lang == UiLang.En) it else it.replace('.', ',') }
    return when {
        mb < 10 -> t("traffic.mb", "n" to f(mb, 1))
        mb < 1000 -> t("traffic.mb", "n" to f(mb, 0))
        else -> t("traffic.gb", "n" to f(mb / 1000, 2))
    }
}

private fun cellLine(r: Radio): String = when {
    !r.sim || (r.cell == null && r.operator == null) -> t("screens.no_sim_or_network")
    else -> listOfNotNull(r.operator, r.gen).joinToString(" · ").ifEmpty { t("screens.signal") }
}

/** "EMBER 0.1.8" on our image (ro.build.display.id), plain Android elsewhere. */
internal fun systemName(): String =
    Regex("^EMBER (\\S+)").find(android.os.Build.DISPLAY)?.let { "EMBER " + it.groupValues[1] } ?: "Android ${android.os.Build.VERSION.RELEASE}"

private fun osLine(s: OsState): String = when (s) {
    is OsState.Idle -> s.blocked ?: t("screens.check")
    OsState.Checking -> t("screens.checking")
    is OsState.UpToDate -> t("screens.up_to_date")
    is OsState.Downloading -> "↓ ${s.percent}%"
    is OsState.Applying -> "${s.stage} ${s.percent}%"
    is OsState.NeedsReboot -> t("screens.restart_2", "version" to s.version)
    is OsState.Failed -> s.reason
}

internal fun packLine(s: io.github.sirruf.ember.speech.PackState): String = when (s) {
    is io.github.sirruf.ember.speech.PackState.Loading -> t("speechpack.loading", "n" to s.percent)
    io.github.sirruf.ember.speech.PackState.WaitingWifi -> t("speechpack.wifi")
    io.github.sirruf.ember.speech.PackState.Missing -> t("speechpack.missing")
    io.github.sirruf.ember.speech.PackState.Ready -> t("speechpack.ready")
}

internal fun voiceLine(s: io.github.sirruf.ember.speech.PackState): String = when (s) {
    is io.github.sirruf.ember.speech.PackState.Loading -> t("voicepack.loading", "n" to s.percent)
    io.github.sirruf.ember.speech.PackState.WaitingWifi -> t("voicepack.wifi")
    io.github.sirruf.ember.speech.PackState.Missing -> t("voicepack.missing")
    io.github.sirruf.ember.speech.PackState.Ready -> t("voicepack.ready")
}

private fun updateLine(u: UpdateState): String = when (u) {
    UpdateState.Idle -> t("screens.check")
    UpdateState.Checking -> t("screens.checking")
    is UpdateState.UpToDate -> t("screens.up_to_date_2")
    is UpdateState.Downloading -> "${u.version}: ${u.percent}%"
    is UpdateState.Installing -> t("screens.installing", "version" to u.version)
    is UpdateState.Failed -> u.reason.take(18)
}

/** "Лос-Анджелес · UTC−8" — the zone the R1 lives in now. [auto] only makes it recompose after a toggle. */
private fun zoneLine(@Suppress("UNUSED_PARAMETER") auto: Boolean): String {
    val z = java.util.TimeZone.getDefault()
    val city = z.id.substringAfterLast('/').replace('_', ' ')
    val off = java.time.ZoneId.of(z.id).rules.getOffset(java.time.Instant.now()).id.let { if (it == "Z") "" else it }
    return "$city · UTC$off"
}
