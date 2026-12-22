package io.github.sirruf.ember.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.SheetAt
import io.github.sirruf.ember.app.sheetTarget
import io.github.sirruf.ember.podcast.Downloads
import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.PodcastPlayer
import io.github.sirruf.ember.radio.RadioPlayer
import io.github.sirruf.ember.radio.Station
import io.github.sirruf.ember.recorder.StreamRec
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The motion of a bottom sheet. [y] px of it are out; the finger sets it directly, and a let-go sheet runs to its stop
 * on a spring that starts at the finger's speed and can be caught on its way. [y] is read only while drawing, so moving
 * the sheet redraws a layer and recomposes nothing.
 */
class SheetMotion(private val scope: CoroutineScope) {
    var y by mutableFloatStateOf(0f)
        private set
    var full by mutableFloatStateOf(0f)
    /** Height of the short form, measured from its content. */
    var mini by mutableFloatStateOf(0f)
    /** The current touch belongs to the sheet: the screen's own swipes leave it alone. */
    var took = false
    /** The finger is on the sheet now: nothing else moves it. */
    var held = false
        private set
    /** At rest on its short stop: it stays there when its content (and so [mini]) grows. */
    var pinned by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var goal = 0f

    /** Still on its way: a touch catches it. */
    val moving get() = job?.isActive == true && abs(goal - y) > 8f

    fun stop(at: SheetAt) = when (at) { SheetAt.Closed -> 0f; SheetAt.Mini -> mini; SheetAt.Full -> full }

    /** Straight to [to], with no motion. */
    fun snap(to: Float) { if (held) return; job?.cancel(); y = to; goal = to; pinned = to > 0f && to == mini }

    fun drag(to: Float) { held = true; pinned = false; job?.cancel(); y = to.coerceIn(0f, full); goal = y }

    fun letGo(to: Float, speed: Float) { held = false; go(to, speed) }

    fun go(to: Float, speed: Float = 0f) {
        if (held) return
        if (job?.isActive == true && goal == to || job?.isActive != true && y == to) return
        job?.cancel(); goal = to; pinned = false
        job = scope.launch {
            animate(y, to, speed, spring(Spring.DampingRatioNoBouncy, 420f, 0.5f)) { v, _ -> y = v.coerceIn(0f, full) }
            y = to; pinned = to > 0f && to == mini
        }
    }
}

@Composable
fun rememberSheetMotion(): SheetMotion { val scope = rememberCoroutineScope(); return remember { SheetMotion(scope) } }

/**
 * The finger on the player sheet, over the whole screen: closed, a pull up from the bottom edge takes it out ([allowed]);
 * open, any vertical drag moves it. Seen before the rows and lists under the finger (Initial pass), which lose the touch
 * once it is a drag. [grab]: whether a touch at this height may start one (the voice panel: only by its top when its text
 * scrolls). [settle] puts the sheet to its new stop and answers where it is allowed to be.
 */
fun Modifier.sheetPull(m: SheetMotion, at: () -> SheetAt, allowed: () -> Boolean, grab: (y: Float) -> Boolean = { true }, settle: (SheetAt) -> SheetAt): Modifier = pointerInput(m) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        m.took = false
        if (!allowed() || m.full <= 0f) return@awaitEachGesture
        val caught = m.moving
        if (!caught && !grab(down.position.y)) return@awaitEachGesture
        if (at() == SheetAt.Closed && !caught && down.position.y < size.height - EDGE.toPx()) return@awaitEachGesture
        val speed = VelocityTracker().apply { addPointerInputChange(down) }
        var from = m.y; var base = down.position.y
        if (caught) { m.took = true; m.drag(m.y); down.consume() }
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
            speed.addPointerInputChange(c)
            val dx = c.position.x - down.position.x; val dy = c.position.y - down.position.y
            if (!m.took) {
                if (!c.pressed || SliderDrag.active) return@awaitEachGesture
                if (abs(dx) > viewConfiguration.touchSlop && abs(dx) > abs(dy)) return@awaitEachGesture
                if (abs(dy) > viewConfiguration.touchSlop && (dy < 0 || at() != SheetAt.Closed)) { m.took = true; from = m.y; base = c.position.y }
            }
            if (m.took) { m.drag(from + base - c.position.y); c.consume() }
            if (!c.pressed) break
        }
        if (m.took) {
            val v = -speed.calculateVelocity().y
            m.letGo(m.stop(settle(sheetTarget(m.y, v, m.mini, m.full, FLICK.toPx()))), v)
        }
    }
}

/** The strip along the bottom edge that takes the player out. */
private val EDGE = 36.dp
/** From this speed (per second) it is a flick. */
private val FLICK = 400.dp

/** What the player sheet can ask of the app. */
class PlayerActions(
    val toggle: () -> Unit, val volume: (Int) -> Unit, val at: (SheetAt) -> Unit, val favorite: (Station) -> Unit, val sleep: (radio: Boolean) -> Unit,
    val record: () -> Unit, val seek: (Long) -> Unit, val download: (Episode) -> Unit, val choose: () -> Unit,
)

internal val Ground = Color(0xFF1A1210)
private val Cell = Color(0xFF3A2216)
private val Dim = Color(0xFFB08B77)

/**
 * The player sheet: one layout for both stops. Its top (what plays, the volume, the hint) is the short form; pulled
 * further, the rest comes out from under the edge: favourite, sleep, record, ±15/30 s, download, «Выбрать другое».
 */
@Composable
fun PlayerSheet(m: SheetMotion, at: SheetAt, volume: Int, flash: String?, a: PlayerActions) {
    Box(Modifier.fillMaxSize().onSizeChanged { m.full = it.height.toFloat() }) {
        val out by remember { derivedStateOf { m.y > 0.5f } }
        LaunchedEffect(at, m.mini, m.full) { if (m.full > 0f) m.go(m.stop(at)) }
        // The screen under it dims as the sheet comes out; a tap there closes it.
        Box(Modifier.fillMaxSize().drawBehind { if (m.y > 0f) drawRect(Os.Void, alpha = .65f * (m.y / m.mini.coerceAtLeast(1f)).coerceAtMost(1f)) }
            .let { if (at != SheetAt.Closed) it.osTap { a.at(SheetAt.Closed) } else it })
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = size.height - m.y; alpha = if (m.y > 0f) 1f else 0f }.background(Ground)
            .drawBehind { drawLine(Os.Signal, Offset.Zero, Offset(size.width, 0f), 2.dp.toPx() * 2) }
            .let { if (at != SheetAt.Closed) it.osTap { } else it }) {
            OsScale { Content(m, at, out, volume, flash, a) }
        }
    }
}

@Composable
private fun Content(m: SheetMotion, at: SheetAt, out: Boolean, volume: Int, flash: String?, a: PlayerActions) {
    val r by RadioPlayer.state.collectAsState()
    val p by PodcastPlayer.state.collectAsState()
    val rec by StreamRec.live.collectAsState()
    val now = Playback.now(r, p)
    val ep = p.episode.takeIf { now?.radio == false }
    val st = r.station.takeIf { now?.radio == true }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().onSizeChanged { m.mini = it.height.toFloat() }.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)) {
            // The handle: a tap opens the whole sheet or folds it back.
            Box(Modifier.fillMaxWidth().height(24.dp).osTap { a.at(if (at == SheetAt.Full) SheetAt.Mini else SheetAt.Full) }, contentAlignment = Alignment.Center) {
                Box(Modifier.width(44.dp).height(4.dp).background(Os.Ash))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    val error = if (st != null) r.error else p.error
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Equalizer(out && now?.playing == true && !(if (st != null) r.buffering else p.buffering))
                        OsText(when {
                            now == null -> t("sheet.nothing")
                            error != null -> t("sheet.failed")
                            st != null && r.reconnecting -> t("sheet.reconnecting")
                            now.playing && (if (st != null) r.buffering else p.buffering) -> t("sheet.connecting")
                            now.playing -> t(if (st != null) "sheet.air" else "sheet.playing")
                            else -> t("sheet.paused")
                        }, OsType.Data, color = if (now?.playing == true || error != null) Os.Signal else Dim)
                    }
                    OsText(now?.title ?: t("sheet.what"), OsType.Title.copy(fontSize = 22.sp, lineHeight = 27.sp, letterSpacing = 0.sp), Modifier.padding(top = 8.dp), color = Os.Bone, lines = 2)
                    val sub = when {
                        error != null -> error
                        ep != null -> (if (p.durMs > 0) mmss(p.posMs) + " / " + mmss(p.durMs) + " · " else "") + ep.show
                        st != null -> r.track ?: listOf(st.country, st.tags.substringBefore(',')).filter { it.isNotBlank() }.joinToString(" · ").uppercase()
                        else -> ""
                    }
                    OsText(sub, OsType.Data, Modifier.padding(top = 4.dp), color = Os.Bone2)
                }
                if (now != null) Box(Modifier.width(56.dp).height(56.dp).background(Os.Signal, ChamferShape()).osTap(a.toggle), contentAlignment = Alignment.Center) {
                    OsText(if (now.playing) "‖" else "▶", OsType.Title.copy(fontSize = 24.sp, letterSpacing = 0.sp), color = Os.Void)
                }
            }
            if (ep != null) Bar(if (p.durMs > 0) (p.posMs.toFloat() / p.durMs) else 0f, 30, Modifier.padding(top = 10.dp).fillMaxWidth().height(5.dp))
            VolumeBar(volume, a.volume)
            Box(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                if (flash != null) OsFlash(flash)
                else OsHint(t(if (now == null) "sheet.hint.none" else if (now.playing) "sheet.hint.pause" else "sheet.hint.play"))
            }
        }
        // The rest of the whole sheet.
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val left = (if (ep != null) p.sleepAt else r.sleepAt)?.let { maxOf(1, (it - System.currentTimeMillis() + 30_000) / 60_000) }
            val sleep = Act(if (left != null) t("sheet.sleepIn", "n" to left) else t("sheet.sleep"), left != null) { a.sleep(ep == null) }
            val live = rec
            val record = Act(if (live != null) t("sheet.recStop", "t" to mmss(live.ms)) else t("sheet.rec"), live != null, live != null || now?.playing == true, a.record)
            if (ep != null) {
                Acts(Act("« 15") { a.seek(-PodcastPlayer.BACK_MS) }, Act("30 »") { a.seek(PodcastPlayer.AHEAD_MS) })
                val dl by Downloads.state.collectAsState()
                val d = dl[ep.id]
                Acts(sleep, when {
                    d == null || d.failed -> Act(t("sheet.dl")) { a.download(ep) }
                    d.done -> Act(t("sheet.dlDone"), on = true, live = false) {}
                    else -> Act(t("sheet.dlBusy") + if (d.part > 0) " ${(d.part * 100).toInt()}%" else "", live = false) {}
                })
                Acts(record)
            } else if (st != null) {
                val fav = r.favorites.any { it.id == st.id }
                Acts(Act(t(if (fav) "sheet.fav" else "sheet.favAdd"), fav) { a.favorite(st) })
                Acts(sleep, record)
            }
            Acts(Act(t(if (now == null) "sheet.choose" else "sheet.other") + " ›", run = a.choose))
        }
    }
}

private class Act(val label: String, val on: Boolean = false, val live: Boolean = true, val run: () -> Unit)

/** A row of touch buttons, 52 high. */
@Composable
private fun Acts(vararg acts: Act) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    acts.forEach { x ->
        Box(Modifier.weight(1f).height(52.dp).border(1.dp, if (x.on) Os.Signal else Os.Rust, ChamferShape()).osTap(x.run.takeIf { x.live }), contentAlignment = Alignment.Center) {
            OsText(x.label, OsType.Label.copy(fontSize = 15.sp, letterSpacing = 0.sp), color = if (x.on) Os.Signal else if (x.live) Os.Bone else Os.Ash2)
        }
    }
}

/** [part] of a bar of [cells], drawn at once. */
@Composable
private fun Bar(part: Float, cells: Int, modifier: Modifier) = Box(modifier.drawBehind {
    val gap = 3.dp.toPx(); val w = (size.width - gap * (cells - 1)) / cells
    val on = (part * cells + .5f).toInt()
    repeat(cells) { drawRect(if (it < on) Os.Signal else Cell, Offset(it * (w + gap), 0f), Size(w, size.height)) }
})

/** The volume: the wheel turns it; a tap or a sideways finger sets it (a vertical one moves the sheet). */
@Composable
private fun VolumeBar(volume: Int, onSet: (Int) -> Unit) {
    val set by rememberUpdatedState(onSet)
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)
        .pointerInput(Unit) { detectTapGestures { set((it.x / size.width * 100).toInt().coerceIn(0, 100)) } }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(onDragStart = { SliderDrag.active = true }) { c, _ -> c.consume(); set((c.position.x / size.width * 100).toInt().coerceIn(0, 100)) }
        }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            OsText(t("sheet.volume"), OsType.Hint, color = Dim)
            OsText("$volume%", OsType.Label, color = Os.Bone)
        }
        Bar(volume / 100f, 20, Modifier.padding(top = 6.dp).fillMaxWidth().height(20.dp))
    }
}
