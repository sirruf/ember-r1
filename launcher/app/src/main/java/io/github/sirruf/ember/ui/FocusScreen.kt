package io.github.sirruf.ember.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.audio.Sfx
import io.github.sirruf.ember.focus.Focus
import io.github.sirruf.ember.focus.FocusPhase
import io.github.sirruf.ember.focus.FocusState
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * «Фокус»: work and rest in turns, as a kitchen timer. A tick of the ring is a minute: set, they show the length; running,
 * they go out one by one. Under it a line in plain words — what is on now and what comes next — and the whole plan as a
 * strip (long — work, short — rest). Idle: the wheel or a finger round the ring sets the minutes; the button or a tap in
 * the middle starts, pauses, goes on. On pause the wheel picks between «Дальше» and «Сбросить».
 */
@Composable
fun FocusScreen(s: FocusState, press: Int, nudge: Int, flash: String?,
                onStart: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onReset: () -> Unit, onMinutes: (Int) -> Unit, onSet: (Int) -> Unit) = OsScale {
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(250) } }
    // On pause the wheel picks between «Дальше» and «Сбросить»; only the press acts (the wheel never resets by itself).
    var resetPicked by remember { mutableStateOf(false) }
    LaunchedEffect(s.paused) { resetPicked = false }
    var handled by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) {
        if (press == handled) return@LaunchedEffect
        handled = press
        when { s.phase == FocusPhase.Idle -> onStart(); s.paused && resetPicked -> { resetPicked = false; onReset() }; s.paused -> onResume(); else -> onPause() }
    }
    var seen by remember { mutableIntStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - seen
        seen = nudge
        if (d == 0) return@LaunchedEffect
        when { s.phase == FocusPhase.Idle -> onMinutes(d); s.paused -> resetPicked = d < 0 }
    }
    val left = s.remaining(now)
    val idle = s.phase == FocusPhase.Idle
    val brk = s.phase == FocusPhase.Break
    val last = s.round >= s.rounds
    val hint = when {
        idle -> t("focus.wheel_minutes_press_start")
        s.paused && resetPicked -> t("focus.hint.reset")
        s.paused -> t("focus.hint.goOn")
        else -> t("focus.press_pause")
    }
    val say = when {
        s.paused -> null
        idle && s.round > 1 -> t("focus.say.next", "n" to s.round, "of" to s.rounds, "min" to s.workMin)
        idle -> t("focus.say.idle", "min" to s.workMin, "rest" to s.rest, "of" to s.rounds)
        brk && last -> t("focus.say.done", "at" to clock(s.endsAt))
        brk -> t("focus.say.break", "at" to clock(s.endsAt), "n" to s.round + 1)
        else -> t("focus.say.work", "at" to clock(s.endsAt), "rest" to s.rest)
    }
    OsScreen(t("focus.focus"), if (idle && s.round == 1) null else t("focus.round", "n" to s.round, "of" to s.rounds), hint, flash) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Ring(s, left, minOf(maxWidth, maxHeight, 270.dp), onSet) { when { idle -> onStart(); s.paused -> { resetPicked = false; onResume() }; else -> onPause() } }
        }
        if (s.paused) {
            OsRow(t("focus.goOn"), selected = !resetPicked) { resetPicked = false; onResume() }
            OsRow(t("focus.reset"), selected = resetPicked) { if (resetPicked) { resetPicked = false; onReset() } else resetPicked = true }
        }
        if (say != null) OsText(say, OsType.Data.copy(lineHeight = 20.sp), Modifier.fillMaxWidth(), color = Os.Bone2, lines = 2, align = TextAlign.Center)
        Plan(s, left)
    }
}

private val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
private fun clock(at: Long): String = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).format(hm)

/** The ring of 60 minutes with the time in it. Over an hour it is all lit until the last hour. */
@Composable
private fun Ring(s: FocusState, left: Long, size: androidx.compose.ui.unit.Dp, onSet: (Int) -> Unit, onTap: () -> Unit) {
    val idle = s.phase == FocusPhase.Idle
    val brk = s.phase == FocusPhase.Break
    val state by rememberUpdatedState(s)
    val set by rememberUpdatedState(onSet)
    Box(Modifier.size(size).pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val r = this.size.width / 2f
            fun at(p: Offset) = Math.toDegrees(atan2(p.y - r, p.x - r).toDouble()).toFloat()
            // The middle is the button; the ring is wide enough for a finger.
            if (state.phase != FocusPhase.Idle || (down.position - Offset(r, r)).getDistance() < r * .62f) return@awaitEachGesture
            // The screen's own swipes leave a turn of the ring alone.
            SliderDrag.active = true
            val from = state.workMin
            var was = at(down.position); var turned = 0f; var min = from
            down.consume()
            while (true) {
                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) { c.consume(); break }
                val a = at(c.position)
                // Past an end the ring does not wind up: turned back, it moves at once.
                turned = (turned + Focus.turn(was, a)).coerceIn((5f - from) * 6f, (90f - from) * 6f); was = a
                c.consume()
                val m = Focus.dial(from, turned)
                if (m != min) { min = m; Sfx.play(Cue.Tick); set(m) }
            }
        }
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            fun on(a: Double, d: Float) = Offset(center.x + d * cos(a).toFloat(), center.y + d * sin(a).toFloat())
            val lit = if (idle) s.workMin else ((left + 59_999) / 60_000).toInt()
            for (i in 0 until 60) {
                val a = Math.toRadians(i * 6.0 + 3 - 90)
                val five = i % 5 == 4
                drawLine(if (i >= lit) Os.Ember else if (brk) Os.Bone2 else if (s.paused) Os.Ash else Os.Signal,
                    on(a, r - (if (five) 20.dp else 16.dp).toPx()), on(a, r - 4.dp.toPx()), (if (five) 4 else 3).dp.toPx())
            }
            // The grip: here the finger takes the ring.
            if (idle) drawCircle(Os.Bone, 9.dp.toPx(), on(Math.toRadians(s.workMin * 6.0 - 90), r - 10.dp.toPx()))
        }
        Column(Modifier.size(size * .6f).osTap(onTap), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            OsText(t(if (brk) "focus.rest" else "focus.work"), OsType.Small, color = if (brk) Os.Bone2 else Os.Signal)
            OsText(mmss(left + if (idle) 0 else 999), OsType.Clock.copy(fontSize = 58.sp, lineHeight = 58.sp), color = if (s.paused) Os.Ash else Os.Bone, align = TextAlign.Center)
            OsText(t(if (idle) "focus.start" else if (s.paused) "focus.goOn" else "focus.pause"), OsType.Button, color = Os.Bone2)
        }
    }
}

/** The whole plan: four works (long) with rests (short), filled as the time goes. */
@Composable
private fun Plan(s: FocusState, left: Long) = Canvas(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(10.dp)) {
    val gap = 4.dp.toPx()
    val rests = List(s.rounds) { if (it == s.rounds - 1) 1.6f else 1f }
    val unit = (size.width - gap * (s.rounds * 2 - 1)) / (s.rounds * 3f + rests.sum())
    var x = 0f
    fun cell(w: Float, part: Float, rest: Boolean) {
        val h = if (rest) size.height * .5f else size.height; val y = (size.height - h) / 2
        drawRect(if (rest) Os.Ember else Os.Rust, Offset(x, y), Size(w, h))
        if (part > 0f) drawRect(if (rest) Os.Bone2 else Os.Signal, Offset(x, y), Size(w * part, h))
        x += w + gap
    }
    val gone = if (s.phase == FocusPhase.Idle || s.length <= 0) 0f else 1f - (left.toFloat() / s.length).coerceIn(0f, 1f)
    for (i in 1..s.rounds) {
        val cur = i == s.round
        cell(unit * 3, if (i < s.round || cur && s.phase == FocusPhase.Break) 1f else if (cur) gone else 0f, false)
        cell(unit * rests[i - 1], if (i < s.round) 1f else if (cur && s.phase == FocusPhase.Break) gone else 0f, true)
    }
}
