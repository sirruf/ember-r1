package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.audio.Sfx
import io.github.sirruf.ember.netrunner.Netrunner
import io.github.sirruf.ember.netrunner.Signal
import io.github.sirruf.ember.netrunner.SignalKind
import kotlinx.coroutines.delay

/**
 * «Нетраннер» (canvas view «netrunner»): everything on the air around, strongest first — Wi-Fi ≋, Bluetooth ᛒ,
 * MESH ◆ — with its strength in ten cells. The wheel picks, the button starts the hunt: one signal big, its strength,
 * «теплее / холоднее» and a tick that speeds up as you get closer. The button or back returns to the list.
 */
@Composable
fun NetrunnerScreen(
    fresh: List<Signal>, hunt: String?, nudge: Int, press: Int, flash: String?,
    onRows: (Int) -> Unit, onHunt: (String?) -> Unit, air: Boolean = false, airHeard: Int = 0, onAir: () -> Unit = {},
) = OsScale {
    // Stable rows: re-sorted every 20 s, and only when the wheel has rested for 5 s.
    var order by remember { mutableStateOf(emptyList<String>()) }
    var sortedAt by remember { mutableStateOf(0L) }
    var wheelAt by remember { mutableStateOf(0L) }
    LaunchedEffect(nudge) { wheelAt = System.currentTimeMillis() }
    val now = System.currentTimeMillis()
    val resort = now - sortedAt > 20_000 && now - wheelAt > 5_000
    val sorted = remember(fresh) { Netrunner.arrange(order, fresh, resort) }
    // With a Flipper: the first row opens «Эфир» (Sub-GHz through it).
    // The Sub-GHz air (through the Flipper) is the last row: the signals around come first.
    val signals = if (air) sorted + Signal(AIR_ROW, SignalKind.Air, t("netrunner.sub_ghz_air"), 0, Long.MAX_VALUE, t("netrunner.through_the_flipper_receive")) else sorted
    LaunchedEffect(sorted) { order = sorted.map { it.id }; if (resort) sortedAt = System.currentTimeMillis() }
    val target = hunt?.let { id -> signals.firstOrNull { it.id == id } }
    if (hunt != null) { Hunt(hunt, target, flash); return@OsScale }

    LaunchedEffect(signals.size) { onRows(signals.size) }
    // The list re-sorts as strengths change: the selection follows the signal (its id), the wheel moves from it.
    var picked by remember { mutableStateOf<String?>(null) }
    var seenNudge by remember { mutableIntStateOf(nudge) }
    val at = signals.indexOfFirst { it.id == picked }
    if (nudge != seenNudge) {
        val next = ((if (at < 0) 0 else at) - (nudge - seenNudge)).coerceIn(0, (signals.size - 1).coerceAtLeast(0))
        seenNudge = nudge
        picked = signals.getOrNull(next)?.id
    }
    val sel = signals.indexOfFirst { it.id == picked }.let { if (it < 0) 0 else it }
    var handled by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) { if (press != handled) { handled = press; signals.getOrNull(sel)?.let { if (it.id == AIR_ROW) onAir() else onHunt(it.id) } } }
    val list = rememberLazyListState()
    // A lazy list keeps its place when rows are inserted above (a new tag sorts first): bring the selection back.
    // Only the wheel (or a re-sort that moved the picked row) scrolls; the rows themselves stay where they are.
    LaunchedEffect(sel) { if (signals.isNotEmpty() && sel !in list.firstVisibleItemIndex + 1..list.firstVisibleItemIndex + 4) list.animateScrollToItem((sel - 1).coerceAtLeast(0)) }

    val count = { k: SignalKind -> if (k == SignalKind.Air) airHeard else signals.count { it.kind == k } }
    val sub = "// " + SignalKind.entries.filter { (it != SignalKind.Tag && it != SignalKind.Air) || count(it) > 0 }.joinToString("  ") { "${it.mark}${count(it)}" }
    OsScreen(t("deck.signals"), sub,
        if (signals.isEmpty()) t("netrunner.listening") else t("netrunner.wheel_pick_press_hunt"), flash) {
        if (signals.isEmpty()) {
            OsText(t("netrunner.looking_for_wi_fi"), OsType.Body, Modifier.padding(top = 14.dp), color = Os.Ash, lines = 3)
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(signals) { i, s -> SignalRow(s, i == sel) { if (s.id == AIR_ROW) onAir() else onHunt(s.id) } }
        }
    }
}

@Composable
private fun SignalRow(s: Signal, selected: Boolean, onClick: () -> Unit) {
    val ink = osInk(selected)
    Row(Modifier.fillMaxWidth().osSelect(selected).osTap(onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OsText(s.kind.mark, OsType.Label, Modifier.width(16.dp), color = if (selected) Os.Void else Os.Signal)
        Column(Modifier.weight(1f)) {
            OsText(s.name, OsType.Label, color = ink)
            // A tag away from its owner, near you, is the one to look at.
            val away = s.kind == SignalKind.Tag && saysKey(s.detail, "trackers.away_from_owner")
            OsText(s.detail.uppercase(), OsType.Small, color = if (selected) Os.Void else if (away) Os.Signal else Os.Ash)
        }
        Column(Modifier.width(64.dp), horizontalAlignment = Alignment.End) {
            OsText(strength(s), OsType.Data, color = ink)
            if (s.kind != SignalKind.Air) OsMeter(Netrunner.cells(s), cells = 10, cellHeight = 4.dp, gap = 1.dp, dim = selected)
        }
    }
}

private const val AIR_ROW = "air:subghz"

private fun strength(s: Signal) = if (s.kind == SignalKind.Air) "›" else if (s.kind == SignalKind.Mesh) "${s.rssi} dB" else "${s.rssi}"

/** The hunt: the strength big, «теплее / холоднее» against a few seconds ago, a tick that quickens near the target. */
@Composable
private fun Hunt(id: String, s: Signal?, flash: String?) {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(500) } }
    var last by remember { mutableStateOf(s) }
    if (s != null) last = s
    val shown = s ?: last
    val lost = shown == null || now - shown.seen > if (shown.kind == SignalKind.Wifi) 30_000 else 8_000
    // Trend: the smoothed strength now against 3 s ago.
    var base by remember { mutableFloatStateOf(shown?.smooth ?: -100f) }
    var trend by remember { mutableIntStateOf(0) }
    LaunchedEffect(id) {
        while (true) {
            delay(3000)
            val v = last?.smooth ?: continue
            trend = when { v - base > 2f -> 1; base - v > 2f -> -1; else -> 0 }
            base = v
        }
    }
    val current by rememberUpdatedState(shown)
    val gone by rememberUpdatedState(lost)
    LaunchedEffect(id) {
        while (true) {
            val c = current
            if (c == null || gone) { delay(500); continue }
            Sfx.play(Cue.Tick, force = true)
            delay(Netrunner.beepMs(c))
        }
    }
    OsScreen(t("netrunner.hunt"), "// " + (shown?.kind?.mark ?: "") + " " + (shown?.name ?: id),
        t("netrunner.walk_with_the_r1"), flash) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OsText(if (shown == null) "—" else strength(shown), OsType.Clock.copy(fontSize = 96.sp, lineHeight = 84.sp),
                    color = if (lost) Os.Ash else Os.Bone, align = TextAlign.Center)
                OsText(if (shown?.kind == SignalKind.Mesh) "SNR" else "dBm", OsType.Small, color = Os.Ash)
                OsMeter(if (lost || shown == null) 0 else Netrunner.cells(shown), cells = 10, cellHeight = 18.dp)
                OsText(when {
                    lost -> t("netrunner.signal_lost")
                    trend > 0 -> t("netrunner.warmer")
                    trend < 0 -> t("netrunner.colder")
                    else -> t("netrunner.same")
                }, OsType.Title.copy(fontSize = 22.sp), color = if (trend > 0 && !lost) Os.Signal else Os.Bone2)
                shown?.detail?.let { OsText(it.uppercase(), OsType.Small, color = Os.Ash) }
            }
        }
    }
}
