package io.github.sirruf.ember.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.game.Dir
import io.github.sirruf.ember.game.Games
import io.github.sirruf.ember.game.Slide
import io.github.sirruf.ember.game.Snake
import io.github.sirruf.ember.game.SnakePhase
import io.github.sirruf.ember.game.Tiles
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Runs [act] on each new press and [wheel] with the steps of the wheel (+ up, − down) since the last look. */
@Composable
private fun GameKeys(press: Int, nudge: Int, act: () -> Unit, wheel: (Int) -> Unit) {
    var pressed by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) { if (press != pressed) { pressed = press; act() } }
    var seen by remember { mutableIntStateOf(nudge) }
    LaunchedEffect(nudge) { val d = nudge - seen; seen = nudge; if (d != 0) wheel(d) }
}

/**
 * A finger on the game: a swipe acts as soon as it is one (the finger may go on into the next with [chain]), a touch
 * without one is [onTap]. It is the whole width of the screen, not only the field: a swipe begun beside it belongs to the
 * game too (back is only «‹»). The title above (the shade) and the hint below (the player) keep their own swipes.
 */
private fun Modifier.field(chain: Boolean, onSwipe: (Dir) -> Unit, onTap: () -> Unit) = pointerInput(chain) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (down.position.y < 52.dp.toPx() || down.position.y > size.height - 40.dp.toPx()) return@awaitEachGesture
        SliderDrag.active = true
        down.consume()
        var from = down.position
        var swiped = false
        while (true) {
            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            val d = c.position - from
            c.consume()
            if ((chain || !swiped) && maxOf(abs(d.x), abs(d.y)) > 26.dp.toPx()) {
                onSwipe(if (abs(d.x) > abs(d.y)) (if (d.x > 0) Dir.Right else Dir.Left) else if (d.y > 0) Dir.Down else Dir.Up)
                swiped = true
                from = c.position
            }
            if (!c.pressed) { if (!swiped) onTap(); break }
        }
    }
}

private fun score(now: Int, best: Int) = t("game.score", "n" to now, "best" to best)

/** A plate over the field: what is going on and what the press does. */
@Composable
private fun Plate(title: String, line: String) = Column(
    Modifier.background(Os.Void.copy(alpha = .9f), ChamferShape()).padding(horizontal = 18.dp, vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    OsText(title.uppercase(), OsType.Title)
    OsText(line, OsType.Data, color = Os.Bone2)
}

/**
 * «Змейка»: a click of the wheel is a turn (down — clockwise), a swipe says the side, the press or a tap pauses.
 * [hold]: something is over the game (the voice, the shade, a note, an alarm) — it pauses and waits for the press.
 */
@Composable
fun SnakeScreen(press: Int, nudge: Int, hold: Boolean, flash: String?) = OsScale {
    val c = LocalContext.current
    val s by Games.snake.collectAsState()
    val best by Games.snakeBest.collectAsState()
    val still = hold || !LocalLive.current
    val act = { Games.snake { Snake.press(it) } }
    GameKeys(press, nudge, act) { d -> repeat(abs(d)) { Games.snake { Snake.turn(it, clockwise = d < 0) } } }
    LaunchedEffect(still, s.phase) {
        if (s.phase != SnakePhase.Running) return@LaunchedEffect
        if (still) { Games.pause(); return@LaunchedEffect }
        while (true) { delay(Snake.stepMs(Games.snake.value.score)); Games.step(c) }
    }
    DisposableEffect(Unit) { onDispose { Games.pause() } }
    // The record the game began with: at the end it says whether this one beat it.
    var before by remember { mutableIntStateOf(best) }
    LaunchedEffect(s.phase) { if (s.phase == SnakePhase.Running) before = Games.snakeBest.value }
    OsScreen(t("deck.snake"), score(s.score, best), t(if (s.phase == SnakePhase.Running) "snake.hint" else "snake.hint.start"), flash,
        Modifier.field(chain = true, onSwipe = { d -> Games.snake { Snake.face(it, d) } }, onTap = act)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val cell = minOf(maxWidth / Snake.W, maxHeight / Snake.H)
            Box(Modifier.size(cell * Snake.W, cell * Snake.H), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val u = size.width / Snake.W
                    val gap = 1.dp.toPx()
                    drawRect(Os.KeyService)
                    for (x in 0 until Snake.W) for (y in 0 until Snake.H) drawCircle(Os.Rust, 1.dp.toPx(), Offset((x + .5f) * u, (y + .5f) * u))
                    s.food?.let { f -> drawCircle(Os.Bone, u * .32f, Offset((f.x + .5f) * u, (f.y + .5f) * u)) }
                    val body = if (s.phase == SnakePhase.Over) Os.Rust else Os.Signal
                    for (i in s.body.indices.reversed()) {
                        val b = s.body[i]
                        drawRect(if (i == 0) Os.Bone else body, Offset(b.x * u + gap, b.y * u + gap), Size(u - 2 * gap, u - 2 * gap))
                    }
                }
                when (s.phase) {
                    SnakePhase.Ready -> Plate(t("deck.snake"), t("game.press_start"))
                    SnakePhase.Paused -> Plate(t("game.paused"), t("game.press_on"))
                    SnakePhase.Over -> Plate(t(if (s.score > before) "game.record" else "game.over"), "${s.score} · " + t("game.press_new"))
                    SnakePhase.Running -> Unit
                }
            }
        }
    }
}

private const val SLIDE_MS = 90
private const val NEW_ASK_MS = 3_000L

/** From EMBER up to SIGNAL at 128, then paler and paler to BONE at 2048. */
private fun tileColor(v: Int): Color = when (v) {
    2 -> Color(0xFF35201A)
    4 -> Color(0xFF47261A)
    8 -> Os.Rust
    16 -> Color(0xFF7D3518)
    32 -> Color(0xFFA5421B)
    64 -> Color(0xFFCE4D1D)
    128 -> Os.Signal
    256 -> Color(0xFFFF7F50)
    512 -> Color(0xFFFFA380)
    1024 -> Color(0xFFFFC6AF)
    else -> Os.Bone
}

/**
 * 2048: a swipe moves the tiles; with the wheel, up and down, and the press turns it to left and right (and back).
 * The game goes on after 2048, until nothing moves.
 */
@Composable
fun TilesScreen(press: Int, nudge: Int, flash: String?) = OsScale {
    val c = LocalContext.current
    val s by Games.tiles.collectAsState()
    val best by Games.tilesBest.collectAsState()
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val over = remember(s) { s.over }
    var across by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(ask) { if (ask) { delay(NEW_ASK_MS); ask = false } }
    // The move being shown: the old tiles on their way (0…1), then the field as it is.
    var slides by remember { mutableStateOf<List<Slide>?>(null) }
    val way = remember { Animatable(1f) }
    fun move(d: Dir) {
        ask = false
        val sl = Games.move(c, d) ?: return
        if (!motion) return
        slides = sl
        scope.launch { way.snapTo(0f); way.animateTo(1f, tween(SLIDE_MS, easing = LinearEasing)); slides = null }
    }
    fun fresh() { ask = false; slides = null; Games.newTiles(c) }
    val swipe by rememberUpdatedState(::move)
    val tap by rememberUpdatedState { if (over) fresh() }
    GameKeys(press, nudge, act = { if (over) fresh() else across = !across }) { d ->
        repeat(abs(d)) { move(if (across) (if (d > 0) Dir.Left else Dir.Right) else if (d > 0) Dir.Up else Dir.Down) }
    }
    OsScreen(t("deck.tiles"), score(s.score, best), t(if (over) "tiles.hint.over" else if (across) "tiles.hint.across" else "tiles.hint"), flash,
        Modifier.field(chain = false, onSwipe = { swipe(it) }, onTap = { tap() })) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(minOf(maxWidth, maxHeight)), contentAlignment = Alignment.Center) {
                val text = rememberTextMeasurer()
                Canvas(Modifier.fillMaxSize()) {
                    val gap = 6.dp.toPx()
                    val u = (size.width - gap * (Tiles.N + 1)) / Tiles.N
                    val round = CornerRadius(4.dp.toPx())
                    fun at(i: Int) = Offset(gap + (i % Tiles.N) * (u + gap), gap + (i / Tiles.N) * (u + gap))
                    fun tile(v: Int, o: Offset) {
                        drawRoundRect(tileColor(v), o, Size(u, u), round)
                        val digits = v.toString().length
                        val l = text.measure(v.toString(), OsType.Title.copy(color = if (v >= 128) Os.Void else Os.Bone, letterSpacing = 0.sp,
                            fontSize = when { digits < 3 -> 32.sp; digits == 3 -> 26.sp; digits == 4 -> 21.sp; else -> 16.sp }))
                        drawText(l, topLeft = o + Offset((u - l.size.width) / 2, (u - l.size.height) / 2))
                    }
                    drawRoundRect(Os.KeyFace, cornerRadius = round)
                    for (i in s.cells.indices) drawRoundRect(Os.Ember.copy(alpha = .5f), at(i), Size(u, u), round)
                    val going = slides
                    if (going != null) going.forEach { m -> tile(m.value, at(m.from) + (at(m.to) - at(m.from)) * way.value) }
                    else s.cells.forEachIndexed { i, v -> if (v > 0) tile(v, at(i)) }
                }
                if (over && slides == null) Plate(t("game.over"), "${s.score} · " + t("game.press_new"))
            }
        }
        NewGame(ask) { if (ask) fresh() else ask = true }
    }
}

/** Only for a finger: the press belongs to the game. A second tap within three seconds does it. */
@Composable
private fun ColumnScope.NewGame(ask: Boolean, onTap: () -> Unit) =
    OsText(t(if (ask) "tiles.new.sure" else "tiles.new"), OsType.Button, Modifier.align(Alignment.CenterHorizontally).osTap(onTap).padding(horizontal = 16.dp, vertical = 10.dp),
        color = if (ask) Os.Signal else Os.Bone2)
