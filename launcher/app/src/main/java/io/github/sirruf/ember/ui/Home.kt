package io.github.sirruf.ember.ui

import androidx.compose.runtime.collectAsState

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.data.LinkState
import io.github.sirruf.ember.net.DataVia
import io.github.sirruf.ember.net.Radio
import io.github.sirruf.ember.power.BatteryInfo
import io.github.sirruf.ember.power.LowBattery
import io.github.sirruf.ember.tools.Alarm
import io.github.sirruf.ember.tools.Alarms
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Home (canvas view «home»): status line, the clock, date and the next alarm or timer, then the deck — the rows the
 * wheel walks and the button opens — with the rail on the right. Everything in design pixels (OsScale).
 */
@Composable
fun HomeScreen(
    now: LocalDateTime,
    deck: List<DeckId>,
    index: Int,
    group: String? = null,
    onGroupBack: () -> Unit = {},
    link: LinkState,
    battery: BatteryInfo?,
    radio: Radio,
    radioOn: Boolean,
    notes: Int,
    version: String,
    flash: String?,
    acc: io.github.sirruf.ember.accessory.AccState = io.github.sirruf.ember.accessory.AccState(),
    meshUnread: Int = 0,
    smsUnread: Int = 0,
    missedAlarms: Int = 0,
    assistant: String = "",
    places: Int = 0,
    onTap: (DeckId) -> Unit,
) = OsScale {
    val c = LocalContext.current
    // Alarms change from the chat tools and from ringing; prefs are cheap to read, so look every few seconds.
    val alarms by produceState(Alarms.list(c)) { while (true) { value = Alarms.list(c); delay(3000) } }
    val next = alarms.firstOrNull { it.enabled && it.at > System.currentTimeMillis() - 1000 }
    val timer = alarms.firstOrNull { it.timer && it.at > System.currentTimeMillis() - 1000 }
    val photos by produceState(Photos.list(c).size) { while (true) { value = Photos.list(c).size; delay(5000) } }
    // Seconds tick only while something counts (a timer, a focus round, a recording).
    val focus by io.github.sirruf.ember.focus.Focus.state.collectAsState()
    val ticking = timer != null || focus.running || io.github.sirruf.ember.recorder.Recorder.live.collectAsState().value != null
    val nowMs by produceState(System.currentTimeMillis(), ticking) {
        while (true) { value = System.currentTimeMillis(); delay(if (ticking) 1000 else 30_000) }
    }

    val playing = nowPlaying()
    // At rest the big clock; the first wheel click folds it into the status line (9 rows show), 5 s of rest bring it back.
    var compact by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var seen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(index) }
    // Left (it waits under another page): it is met with the clock whole, unfolded out of sight.
    val live = LocalLive.current
    // The clock folds only when the rows do not all fit under it (a group's few rows always do).
    LaunchedEffect(index) { if (index != seen) { seen = index; if (live && deck.size > DECK_ROWS) compact = true } }
    LaunchedEffect(deck.size) { if (deck.size <= DECK_ROWS) compact = false }
    LaunchedEffect(compact, index, live) { if (compact) { delay(if (live) 5000 else 700); compact = false } }
    val rows = if (compact) DECK_ROWS_COMPACT else DECK_ROWS
    Box(Modifier.fillMaxSize().background(Os.Void)) {
        Column(Modifier.fillMaxSize().padding(start = 18.dp, end = 26.dp, top = 14.dp, bottom = 10.dp)) {
            StatusLine(link, battery, radio, acc, time = if (compact) "%02d:%02d".format(now.hour, now.minute) else null)
            if (!compact) {
                Clock(now, Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp))
                OsText(dateLine(now, next, nowMs), OsType.Caption.copy(letterSpacing = .1.em), Modifier.fillMaxWidth().offset(y = (-16).dp), align = TextAlign.Center)
            } else OsText(dateLine(now, next, nowMs), OsType.Caption.copy(letterSpacing = .1.em), Modifier.fillMaxWidth().padding(top = 6.dp), align = TextAlign.Center)
            Spacer(Modifier.weight(1f))
            val rh = if (compact) 38.dp else 40.dp
            // Inside a group: its name above its rows, and the way back.
            if (group != null) OsText("‹ " + group.uppercase() + "  ·  " + t("home.group_back"), OsType.Caption.copy(letterSpacing = .1.em),
                Modifier.fillMaxWidth().clickable(onClick = onGroupBack).padding(bottom = 6.dp), color = Os.Signal)
            // At most [DECK_ROWS] rows show; the window follows the selection (the rail on the right says where).
            val shown = deck.size.coerceAtMost(rows)
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            LaunchedEffect(index, deck.size, shown) {
                val first = list.firstVisibleItemIndex
                when {
                    index < first -> list.animateScrollToItem(index)
                    index >= first + shown -> list.animateScrollToItem(index - shown + 1)
                }
            }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(rh * shown + 4.dp * (shown - 1)), state = list,
                verticalArrangement = Arrangement.spacedBy(4.dp), userScrollEnabled = true) {
                items(deck.size) { i ->
                    val d = deck[i]
                    OsDeckRow(d.title, deckValue(d, timer, next, nowMs, notes, photos, playing, acc, meshUnread, missedAlarms, assistant, places, smsUnread), i == index, rh,
                        mark = when (d) { DeckId.Missed -> "!"; DeckId.Playing -> if (playing?.playing == true) "▶" else "‖"; DeckId.Portal -> "≡"; else -> null }) { onTap(d) }
                }
            }
            // The three gestures that work everywhere, always in view.
            OsText(t("home.hint"), OsType.Small.copy(letterSpacing = .04.em), Modifier.fillMaxWidth().padding(top = 8.dp), color = Os.Ash, align = TextAlign.Center)
        }
        OsRail(deck.size, index, rowHeight = if (compact) 38.dp else 40.dp, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 34.dp),
            visible = deck.size.coerceAtMost(rows))
        if (flash != null) OsFlash(flash, Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 52.dp))
    }
}

private const val DECK_ROWS = 6
private const val DECK_ROWS_COMPACT = 9

/** `● ОНЛАЙН` (the server answers: assistant, updates) or `○ ОФЛАЙН` on the left; Wi-Fi, the SIM and battery on the right (`WI-FI ▂▄▆█  BOOST 4G ▂▄▆█ · 87%`). */
@Composable
private fun StatusLine(link: LinkState, battery: BatteryInfo?, radio: Radio, acc: io.github.sirruf.ember.accessory.AccState, time: String? = null) {
    val low = LowBattery.isLow(battery)
    val blinkA = if (low) blink() else 1f
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        OsText(buildAnnotatedString {
            // Marks only (details are in the shade): ● the server, then ◆ MESH, ⌁ Flipper on the link.
            withStyle(SpanStyle(color = if (link.coreConnected) Os.Signal else Os.Ash)) { append(if (link.coreConnected) "●" else "○") }
            if (!link.coreConnected) append(" " + t("home.offline"))
            acc.paired.filter { acc.linkOf(it) == io.github.sirruf.ember.accessory.AccLink.On }.forEach { a ->
                append("  ")
                withStyle(SpanStyle(color = Os.Signal)) { append(a.kind.mark) }
            }
        }, OsType.Status)
        // The clock folded into the line while the wheel walks the deck.
        if (time != null) OsText(time, OsType.Status, color = Os.Bone)
        Row(verticalAlignment = Alignment.CenterVertically) {
        OsText(buildAnnotatedString {
            fun bars(level: Int) {
                val bars = "▂▄▆█"
                val n = level.coerceIn(0, 4)
                append(bars.take(n))
                withStyle(SpanStyle(color = Os.Ember)) { append(bars.drop(n)) }
            }
            // Wi-Fi when it is up; the SIM's network always (its operator, the generation while data goes through it).
            // With the clock in the middle (the wheel walks the deck) only the bars: the names would push the battery out.
            val short = time != null
            val wifi = radio.wifi
            if (wifi != null) { if (!short) append("WI-FI "); bars(wifi) }
            if (radio.sim) {
                if (wifi != null) append("  ")
                if (!short) append(statusOperator(radio.operator) + " ")
                if (radio.via == DataVia.Cell && radio.gen != null) append(radio.gen + " ")
                bars(radio.cell ?: 0)
            }
            if (wifi == null && !radio.sim) append(t("home.no_network"))
        }, OsType.Status)
        if (battery != null) {
            Spacer(Modifier.width(8.dp))
            BatteryMark(battery, low, blinkA)
        }
        }
    }
}

/**
 * The charge, readable at arm's length: a drawn cell filled to the level (BONE; SIGNAL and blinking when low,
 * SIGNAL with a bolt on the cable) and the percent in BONE, a little larger than the rest of the status line.
 */
@Composable
private fun BatteryMark(b: BatteryInfo, low: Boolean, blinkA: Float) {
    val tint = when {
        b.plugged -> Os.Signal
        low -> Os.Signal.copy(alpha = blinkA)
        else -> Os.Bone
    }
    androidx.compose.foundation.Canvas(Modifier.size(26.dp, 13.dp)) {
        val stroke = 1.5.dp.toPx()
        val tip = 2.5.dp.toPx()
        val body = androidx.compose.ui.geometry.Size(size.width - tip, size.height)
        val r = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
        drawRoundRect(Os.Bone2, size = body, cornerRadius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        drawRect(Os.Bone2, topLeft = androidx.compose.ui.geometry.Offset(body.width, size.height * .3f),
            size = androidx.compose.ui.geometry.Size(tip, size.height * .4f))
        val pad = stroke + 1.dp.toPx()
        val inner = androidx.compose.ui.geometry.Size(body.width - 2 * pad, body.height - 2 * pad)
        val level = b.percent.coerceIn(0, 100) / 100f
        drawRect(tint, topLeft = androidx.compose.ui.geometry.Offset(pad, pad),
            size = androidx.compose.ui.geometry.Size(maxOf(inner.width * level, 1.5.dp.toPx()), inner.height))
        if (b.plugged) {
            // A bolt across the middle, cut out in VOID so it shows over the fill.
            val w = body.width; val h = body.height
            val bolt = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * .56f, h * .08f); lineTo(w * .34f, h * .56f); lineTo(w * .5f, h * .56f)
                lineTo(w * .44f, h * .92f); lineTo(w * .66f, h * .44f); lineTo(w * .5f, h * .44f); close()
            }
            drawPath(bolt, Os.Void, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke * 1.6f))
            drawPath(bolt, Os.Bone)
        }
    }
    Spacer(Modifier.width(5.dp))
    OsText("${b.percent}%", OsType.Status.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        letterSpacing = 0.sp), color = tint)
}

/** The operator in the status line: upper case, short (`BOOST`, `T-MOBILE`); `SIM` while there is no network. */
internal fun statusOperator(name: String?): String =
    name?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()?.let { if (it.length > 10) it.take(9) + "…" else it } ?: "SIM"

/** `07:30` in Handjet with a blinking SIGNAL colon. */
@Composable
private fun Clock(now: LocalDateTime, modifier: Modifier = Modifier) {
    val a = blink()
    OsText(buildAnnotatedString {
        append("%02d".format(now.hour))
        withStyle(SpanStyle(color = Os.Signal.copy(alpha = a))) { append(":") }
        append("%02d".format(now.minute))
    }, OsType.Clock, modifier)
}

private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** `ПТ 19.12 · ⏵ 07:30 ПОДЪЁМ` — the next alarm (or timer, reminder) after the date, when there is one. */
private fun dateLine(now: LocalDateTime, next: Alarm?, nowMs: Long): String {
    val days = t("date.days").split(" ")
    val date = "${days[now.dayOfWeek.value - 1]} %02d.%02d".format(now.dayOfMonth, now.monthValue)
    next ?: return date
    val label = next.label.takeIf { it.isNotBlank() }?.uppercase()
    val what = when {
        next.timer -> "⏱ ${countdown(next.at - nowMs)} " + (label ?: t("common.timer"))
        else -> "› " + Instant.ofEpochMilli(next.at).atZone(ZoneId.systemDefault()).format(HM) + " " +
            (label ?: if (next.reminder) t("home.reminder") else t("home.wake_up"))
    }
    return "$date · $what"
}

/** The live state of each row, never a constant. */
private fun deckValue(d: DeckId, timer: Alarm?, next: Alarm?, nowMs: Long, notes: Int, photos: Int, playing: Playback.Now?,
                      acc: io.github.sirruf.ember.accessory.AccState, meshUnread: Int, missed: Int, assistant: String, places: Int, smsUnread: Int = 0): String = when (d) {
    DeckId.Messages -> if (smsUnread > 0) t("home.new", "meshunread" to smsUnread) else "—"
    DeckId.Mesh, DeckId.Flipper -> if (d == DeckId.Mesh && meshUnread > 0) t("home.new", "meshunread" to meshUnread)
    else acc.of(if (d == DeckId.Mesh) io.github.sirruf.ember.accessory.AccKind.Mesh else io.github.sirruf.ember.accessory.AccKind.Flipper)?.let { a ->
        when (acc.linkOf(a)) {
            io.github.sirruf.ember.accessory.AccLink.On -> "● " + (acc.battery[a.address]?.let { "$it%" } ?: t("home.link"))
            io.github.sirruf.ember.accessory.AccLink.Connecting -> t("common.searching")
            io.github.sirruf.ember.accessory.AccLink.Off -> t("common.no_link")
        }
    } ?: "—"
    DeckId.Portal -> t("home.open")
    DeckId.Missed -> if (missed > 1) "$missed" else ""
    DeckId.Playing -> playing?.title?.take(16) ?: ""
    DeckId.Assistant -> assistant
    DeckId.Notes -> if (notes > 0) "$notes" else "—"
    DeckId.Alarms -> when {
        timer != null -> "⏱ " + countdown(timer.at - nowMs)
        missed > 0 -> t("alarm.missedDeck")
        next != null -> Instant.ofEpochMilli(next.at).atZone(ZoneId.systemDefault()).format(HM)
        else -> "—"
    }
    DeckId.Player -> if (playing?.playing == true) "▶" else ""
    DeckId.Photos -> if (photos > 0) "$photos" else "—"
    DeckId.Netrunner -> ""
    DeckId.Snake -> best(io.github.sirruf.ember.game.Games.snakeBest.value)
    DeckId.Tiles -> best(io.github.sirruf.ember.game.Games.tilesBest.value)
    DeckId.Games -> "›"
    DeckId.Map -> if (places > 0) "◉ $places" else ""
    DeckId.Focus -> io.github.sirruf.ember.focus.Focus.state.value.let { f ->
        when {
            f.phase == io.github.sirruf.ember.focus.FocusPhase.Idle -> if (f.round > 1) "${f.round}/${f.rounds}" else t("home.min", "workmin" to f.workMin)
            f.paused -> "‖ " + mmss(f.remaining(nowMs) + 999)
            else -> (if (f.phase == io.github.sirruf.ember.focus.FocusPhase.Break) "☾ " else "● ") + mmss(f.remaining(nowMs) + 999)
        }
    }
    DeckId.Recorder -> io.github.sirruf.ember.recorder.Recorder.live.value?.let { "● " + mmss(it.ms) }
        ?: io.github.sirruf.ember.recorder.Recordings.list.value.size.takeIf { it > 0 }?.toString() ?: "—"
    DeckId.System -> ""
    // A group: what is going on inside it (recording, focus, new MESH), else the way in.
    DeckId.Media -> listOfNotNull(
        io.github.sirruf.ember.recorder.Recorder.live.value?.let { "● " + mmss(it.ms) },
        io.github.sirruf.ember.focus.Focus.state.value.takeIf { it.phase != io.github.sirruf.ember.focus.FocusPhase.Idle }?.let { deckValue(DeckId.Focus, timer, next, nowMs, notes, photos, playing, acc, meshUnread, missed, assistant, places, smsUnread) },
    ).firstOrNull()?.let { "$it ›" } ?: "›"
    DeckId.Air -> if (meshUnread > 0) t("home.new", "meshunread" to meshUnread) + " ›" else "›"
}

/** A game's record. */
private fun best(n: Int) = if (n > 0) "★ $n" else "—"

private fun countdown(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 999) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** «через 45 мин», «через 2 ч 05 мин», «через 3 дн». */
internal fun inLabel(ms: Long): String {
    val m = (ms.coerceAtLeast(0) + 59_999) / 60_000
    return when {
        m < 1 -> t("common.now")
        m < 60 -> t("home.in_min", "m" to m)
        m < 24 * 60 -> t("home.in_h_min", "h" to m / 60, "m" to "%02d".format(m % 60))
        else -> t("home.in_d", "d" to m / (24 * 60))
    }
}

/** 12:04 or 1:02:04. */
fun mmss(ms: Long): String { val t = ms / 1000; return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }
