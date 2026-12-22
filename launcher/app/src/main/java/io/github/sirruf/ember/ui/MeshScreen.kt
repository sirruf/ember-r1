package io.github.sirruf.ember.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.accessory.AccLink
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.MeshView
import io.github.sirruf.ember.app.Refine
import io.github.sirruf.ember.mesh.MeshClient
import io.github.sirruf.ember.mesh.MeshNode
import io.github.sirruf.ember.mesh.MeshState
import io.github.sirruf.ember.mesh.MsgStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val HM = DateTimeFormatter.ofPattern("HH:mm")
private fun hm(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(HM)

internal fun hopsText(n: Int?): String = when (n) {
    null -> "?"
    0 -> t("mesh.direct")
    1 -> t("mesh.1_hop")
    else -> t("mesh.hops", "n" to n)
}

/** Metres between two points (haversine) and the bearing from the first, degrees from north. */
internal fun distBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Int> {
    val r = 6_371_000.0
    val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
    val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
    val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
    val d = 2 * r * atan2(sqrt(a), sqrt(1 - a))
    val b = Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)))
    return d to ((b + 360).roundToInt() % 360)
}

internal fun distText(m: Double): String = if (m < 1000) t("mesh.m", "m" to m.roundToInt()) else t("common.1f_km").format(m / 1000)

private fun agoText(sec: Long): String {
    if (sec <= 0) return "—"
    val min = ((System.currentTimeMillis() / 1000 - sec) / 60).coerceAtLeast(0)
    return when {
        min < 1 -> t("mesh.now")
        min < 60 -> t("mesh.min_ago", "min" to min)
        min < 48 * 60 -> t("mesh.h_ago", "h" to min / 60)
        else -> t("mesh.d_ago", "d" to min / 1440)
    }
}

/** Where I am for the radar: my node's position, else the R1's last fix. */
@Composable
private fun myPoint(s: MeshState): Pair<Double, Double>? {
    s.me?.let { m -> if (m.lat != null && m.lon != null) return m.lat to m.lon }
    val c = LocalContext.current
    return remember(s.me) {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) null
        else runCatching {
            val lm = c.getSystemService(android.location.LocationManager::class.java)
            listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }?.let { it.latitude to it.longitude }
        }.getOrNull()
    }
}

/**
 * MESH (canvas views «mesh», «meshChat», «meshSend», «radar»): channels and direct conversations, one
 * conversation with hops and ✓/✓✓, the dictated text before it goes, and the radar of nodes.
 */
@Composable
fun MeshScreen(
    view: MeshView, acc: Accessories, wheelIndex: Int, press: Int, nudge: Int, listen: ListenPhase?, flash: String?,
    onRows: (Int) -> Unit, onOpen: (MeshView) -> Unit, onSend: (String, String) -> Unit, onPosition: () -> Unit, onGone: () -> Unit,
    sosSent: Int? = null, onSosStop: () -> Unit = {}, onOk: () -> Unit = {},
) = OsScale {
    val a by acc.state.collectAsState()
    val s by acc.mesh.state.collectAsState()
    val node = a.of(AccKind.Mesh)
    LaunchedEffect(node == null) { if (node == null) onGone() }
    if (node == null) return@OsScale
    val linked = a.linkOf(node) == AccLink.On
    when (view) {
        MeshView.Home -> MeshHome(s, linked, wheelIndex, press, flash, onRows, onOpen, onPosition, sosSent, onSosStop, onOk)
        is MeshView.Chat -> MeshChat(view.key, s, acc, press, nudge, listen, flash, onSend)
        MeshView.Radar -> MeshRadar(s, wheelIndex, press, flash, onRows, onOpen)
    }
}

@Composable
private fun MeshHome(s: MeshState, linked: Boolean, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, onOpen: (MeshView) -> Unit, onPosition: () -> Unit,
                     sosSent: Int?, onSosStop: () -> Unit, onOk: () -> Unit) {
    // «Я в порядке» goes to everyone, so it asks once more before it leaves.
    var okArmed by remember { mutableStateOf(false) }
    LaunchedEffect(okArmed) { if (okArmed) { kotlinx.coroutines.delay(5000); okArmed = false } }
    val ctx = LocalContext.current
    val askGps = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) onPosition() }
    val last = { key: String -> s.messages.lastOrNull { it.key == key }?.let { hm(it.at) } ?: "—" }
    val unread = { key: String -> s.unread(key).let { if (it > 0) t("mesh.new", "x" to it) else "" } }
    val items = buildList {
        if (sosSent != null) add(MenuItem.Action(t("mesh.stop_sos"), "■",
            t("mesh.sos_on_sent_again", "sossent" to sosSent), id = "sos-stop",
            confirm = t("sos.stop.confirm"), onPress = onSosStop))
        if (!linked) add(MenuItem.Note(t("mesh.the_node_is_not"), accent = true))
        else if (!s.ready && s.channels.isEmpty()) add(MenuItem.Note(t("mesh.getting_the_nodes_settings")))
        val chans = s.channels.ifEmpty { listOf(io.github.sirruf.ember.mesh.MeshChannel(0, "", true)) }
        chans.forEach { c ->
            val key = "c:${c.index}"
            add(MenuItem.Action(s.channelName(c.index), last(key), (if (c.primary) t("mesh.public") else t("mesh.group_encrypted")) + unread(key)) { onOpen(MeshView.Chat(key)) })
        }
        s.directs.forEach { num ->
            val n = s.nodes[num]; val key = "d:$num"
            add(MenuItem.Action(n?.let { "${it.name} · ${it.label}" } ?: "!%08x".format(num), last(key), t("mesh.direct_2") + hopsText(n?.hops) + unread(key)) { onOpen(MeshView.Chat(key)) })
        }
        val me = s.me
        val near = s.recent.mapNotNull { n -> if (me?.lat != null && me.lon != null && n.lat != null && n.lon != null) distBearing(me.lat, me.lon, n.lat, n.lon).first else null }.minOrNull()
        add(MenuItem.Action(t("mesh.radar"), "◎", t("mesh.nodes_today", "recent" to s.recent.size) + (near?.let { t("mesh.nearest") + distText(it).uppercase() } ?: "")) { onOpen(MeshView.Radar) })
        add(MenuItem.Action(t("mesh.im_ok"), if (okArmed) t("mesh.again") else "✓",
            if (okArmed) t("mesh.press_again_goes_to")
            else t("mesh.all_channels_with_position") + if (sosSent != null) t("mesh.ends_the_sos") else "") {
            if (okArmed) { okArmed = false; onOk() } else okArmed = true
        })
        add(MenuItem.Action(t("mesh.send_my_position"), "⌖", t("mesh.r1_gps_to") + s.channelName(0).uppercase()) {
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) onPosition()
            else askGps.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        })
    }
    val me = s.me
    val sub = "// " + listOfNotNull(me?.let { "${it.label}" }, s.preset.uppercase(), if (linked) t("common.linked") else t("common.no_link_2")).joinToString(" · ")
    OsScreen("MESH", sub, t("common.wheel_select_press_open"), flash) {
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}

@Composable
private fun MeshChat(key: String, s: MeshState, acc: Accessories, press: Int, nudge: Int, listen: ListenPhase?, flash: String?, onSend: (String, String) -> Unit) {
    val title = s.title(key)
    val msgs = s.messages.filter { it.key == key }
    LaunchedEffect(msgs.size) { acc.mesh.markRead(key) }
    // The button opens the keyboard («В ЭФИР ⏎»).
    val pressed0 = remember(key) { press }
    LaunchedEffect(press) {
        if (press != pressed0 && listen == null) Keys.open(KeySession(KeyField.Mesh, "MESH", "// $title", t("mesh.message_to_the_air"), t("mesh.send"),
            maxLength = 200, onDone = { t -> val ok = t.isNotBlank() && t.trim().toByteArray().size <= MeshClient.MAX_BYTES; if (ok) onSend(key, t.trim()); ok }))
    }
    if (listen is ListenPhase.Confirm) return MeshSend(title, listen, flash)
    val sub = if (key.startsWith("d:")) {
        val n = s.nodes[key.drop(2).toLong()]
        val me = s.me
        val d = if (me?.lat != null && me.lon != null && n?.lat != null && n.lon != null) " · " + distText(distBearing(me.lat, me.lon, n.lat, n.lon).first) else ""
        "// ${n?.label ?: ""} · " + t("mesh.direct_3") + d.uppercase()
    } else "// " + (if (s.channels.firstOrNull { "c:${it.index}" == key }?.primary != false) t("mesh.public") else t("mesh.group_encrypted")) +
        t("mesh.nodes", "recent" to s.recent.size)
    val hint = when (listen) {
        is ListenPhase.Recording -> t("mesh.release_done_wheel_cancel")
        else -> t("mesh.hold_dictate_press_type")
    }
    OsScreen(title.uppercase(), sub, hint, flash) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (msgs.isEmpty()) OsText(t("mesh.nothing_yet_hold_the"),
                OsType.Body, Modifier.padding(top = 24.dp), color = Os.Ash, lines = 3)
            val list = rememberLazyListState()
            // New message → to the newest (bottom); a wheel step → a third of the screen (reverse layout: + is toward older).
            LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(0) }
            var wheel by remember { mutableIntStateOf(nudge) }
            LaunchedEffect(nudge) {
                val step = nudge - wheel; wheel = nudge
                if (step != 0) list.animateScrollBy(Wheel.toOlder(step) * list.layoutInfo.viewportSize.height / 3f)
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
                items(msgs.asReversed(), key = { "${it.from}:${it.id}" }) { m ->
                    val meta = if (m.mine) t("common.you") + " · " + hm(m.at) + " · " + when (m.status) {
                        MsgStatus.Sending -> t("mesh.sending")
                        MsgStatus.Sent -> t("mesh.sent")
                        MsgStatus.Delivered -> if (m.key.startsWith("c:")) t("mesh.heard") else t("mesh.delivered")
                        MsgStatus.Failed -> t("mesh.failed")
                        MsgStatus.In -> ""
                    } else {
                        val n = s.nodes[m.from]
                        listOfNotNull(n?.label ?: "!%08x".format(m.from), n?.longName?.takeIf { it.isNotBlank() && it != n.label }, hm(m.at), hopsText(m.hops)).joinToString(" · ")
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Row(Modifier.widthIn(max = 290.dp)) {
                            if (!m.mine) Box(Modifier.size(2.dp, 40.dp).background(Os.Rust))
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
                                OsText(meta.uppercase(), OsType.Small.copy(fontSize = 11.sp), color = if (m.status == MsgStatus.Failed) Os.Signal else Os.Ash)
                                OsText(m.text, TextSize.of(OsType.Body.copy(fontSize = 15.sp, lineHeight = 21.sp)), color = if (m.mine) Os.Bone else Os.Bone2, lines = TextSize.lines(6), align = if (m.mine) TextAlign.End else TextAlign.Start)
                            }
                            if (m.mine) Box(Modifier.size(2.dp, 40.dp).background(Os.Signal))
                        }
                    }
                }
            }
        }
        if (listen is ListenPhase.Recording) Box(Modifier.fillMaxWidth().border(1.dp, Os.Signal).padding(12.dp)) {
            OsText("◉ " + listen.partial.ifBlank { t("mesh.listening") }, OsType.Body, color = Os.Bone, lines = 3)
        }
    }
}

/** The dictated text before it goes (canvas «meshSend»): the packet size of 200 bytes as a meter. */
@Composable
private fun MeshSend(title: String, l: ListenPhase.Confirm, flash: String?) {
    val bytes = l.text.toByteArray().size
    val hint = if (l.refine == Refine.Working) t("mesh.refining_on_the_server") else t("mesh.press_send_wheel_cancel")
    OsScreen("MESH", "// " + title.uppercase(), hint, flash) {
        OsText(t("mesh.heard_on_the_r1"), OsType.Small, color = Os.Ash)
        Box(Modifier.fillMaxWidth().border(1.dp, Os.Signal).padding(14.dp)) { OsText(l.text, OsType.Body.copy(fontSize = 18.sp, lineHeight = 26.sp), lines = 5) }
        OsMeter(((bytes + 9) / 10).coerceAtMost(20), cells = 20, cellHeight = 10.dp, gap = 3.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OsText(t("mesh.packet_size"), OsType.Small, color = Os.Ash)
            OsText("$bytes / 200 B", OsType.Small, color = if (bytes > 200) Os.Signal else Os.Bone)
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            OsText(if (bytes > 200) t("mesh.over_200_bytes") else t("mesh.press_send"), OsType.Button.copy(fontSize = 15.sp),
                Modifier.background(Os.Signal, ChamferShape()).padding(horizontal = 16.dp, vertical = 12.dp), color = Os.Void)
        }
    }
}

/** The radar (canvas «radar»): log rings 250 m / 1 km / 5 km around me, north up; the wheel picks a node, press writes to it. */
@Composable
private fun MeshRadar(s: MeshState, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, onOpen: (MeshView) -> Unit) {
    val me = myPoint(s)
    // Heard today, nearest first; those without a position at the end.
    val nodes = remember(s.nodes, me) {
        s.recent.sortedBy { n -> if (me != null && n.lat != null && n.lon != null) distBearing(me.first, me.second, n.lat, n.lon).first else Double.MAX_VALUE }
    }
    LaunchedEffect(nodes.size) { onRows(nodes.size) }
    val sel = nodes.getOrNull(wheelIndex.coerceIn(0, (nodes.size - 1).coerceAtLeast(0)))
    val pressed0 = remember { press }
    LaunchedEffect(press) { if (press != pressed0 && sel != null) onOpen(MeshView.Chat("d:${sel.num}")) }
    val hint = if (nodes.isEmpty()) t("common.swipe_back") else t("mesh.wheel_node_press_write")
    OsScreen(t("mesh.radar_2"), "// " + t("mesh.nodes_today_2", "nodes" to nodes.size), hint, flash) {
        if (nodes.isEmpty()) { OsText(t("mesh.nobody_heard_yet"), OsType.Body, color = Os.Ash); return@OsScreen }
        Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(260.dp)) {
                val rust = Os.Rust; val ember = Os.Ember; val signal = Os.Signal; val bone = Os.Bone; val bone2 = Os.Bone2
                // 100 m at the centre, 5 km at the edge: log scale.
                fun r(d: Double) = 120f * (ln((d / 100).coerceAtLeast(1.0)) / ln(50.0)).toFloat().coerceIn(0f, 1f)
                val placed = if (me == null) emptyList() else nodes.mapNotNull { n ->
                    if (n.lat == null || n.lon == null) null else { val (d, b) = distBearing(me.first, me.second, n.lat, n.lon); Triple(n, r(d), b) }
                }
                // Beyond 5 km they sit on the rim: small, unlabelled (the selected one keeps its tag).
                val labelled = placed.filter { (n, rr, _) -> rr < 119.5f || n == sel }
                Canvas(Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2, size.height / 2); val k = size.width / 260f
                    val dash = PathEffect.dashPathEffect(floatArrayOf(3 * k, 4 * k))
                    drawCircle(rust, 120 * k, c, style = Stroke(k))
                    drawCircle(rust, r(1000.0) * k, c, style = Stroke(k, pathEffect = dash))
                    drawCircle(rust, r(250.0) * k, c, style = Stroke(k, pathEffect = dash))
                    drawLine(ember, Offset(c.x, 6 * k), Offset(c.x, 254 * k)); drawLine(ember, Offset(6 * k, c.y), Offset(254 * k, c.y))
                    drawCircle(bone, 4 * k, c)
                    placed.forEach { (n, rr, b) ->
                        val a = Math.toRadians(b.toDouble())
                        val p = Offset(c.x + (rr * sin(a)).toFloat() * k, c.y - (rr * cos(a)).toFloat() * k)
                        val on = n == sel; val sz = (if (on) 12f else if (rr >= 119.5f) 4f else 8f) * k
                        if (on) drawRect(signal.copy(alpha = .25f), Offset(p.x - sz / 2 - 4 * k, p.y - sz / 2 - 4 * k), androidx.compose.ui.geometry.Size(sz + 8 * k, sz + 8 * k))
                        drawRect(if (on) signal else if (rr >= 119.5f) bone2.copy(alpha = .45f) else bone2, Offset(p.x - sz / 2, p.y - sz / 2), androidx.compose.ui.geometry.Size(sz, sz))
                    }
                }
                OsText(t("mesh.n"), OsType.Button.copy(fontSize = 11.sp), Modifier.offset(124.dp, (-4).dp), color = Os.Signal)
                OsText("250", OsType.Small.copy(fontSize = 10.sp), Modifier.offset(134.dp, 98.dp), color = Os.Ash)
                OsText("1K", OsType.Small.copy(fontSize = 10.sp), Modifier.offset(134.dp, 56.dp), color = Os.Ash)
                OsText("5K", OsType.Small.copy(fontSize = 10.sp), Modifier.offset(134.dp, 12.dp), color = Os.Ash)
                labelled.forEach { (n, rr, b) ->
                    val a = Math.toRadians(b.toDouble())
                    OsText(n.label, OsType.Small.copy(fontSize = 10.sp), Modifier.offset((130 + rr * sin(a) + 8).dp, (130 - rr * cos(a) - 7).dp), color = if (n == sel) Os.Signal else Os.Ash)
                }
            }
        }
        sel?.let { n -> NodeCard(n, me) }
        if (me == null) OsText(t("mesh.no_own_position_send"), OsType.Small, color = Os.Ash, lines = 2)
    }
}

@Composable
private fun ColumnScope.NodeCard(n: MeshNode, me: Pair<Double, Double>?) {
    val dirs = t("mesh.dirs").split(" ")
    val db = if (me != null && n.lat != null && n.lon != null) distBearing(me.first, me.second, n.lat, n.lon) else null
    Column(Modifier.fillMaxWidth().border(1.dp, Os.Ember).padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OsText("${n.label} · ${n.name}", OsType.Label, Modifier.weight(1f))
            OsText(db?.let { distText(it.first) } ?: "—", OsType.Label, color = Os.Signal)
        }
        val line1 = listOfNotNull(db?.let { "${dirs[((it.second + 22) / 45) % 8]} ${it.second}°" } ?: t("mesh.no_position"), hopsText(n.hops), n.snr?.let { "SNR %.1f dB".format(it) })
        OsText(line1.joinToString(" · "), OsType.Small, color = Os.Bone2)
        OsText(t("mesh.heard_2") + agoText(n.lastHeard) + (n.battery?.let { t("mesh.bat", "x" to it) } ?: ""), OsType.Small, color = Os.Ash)
    }
}
