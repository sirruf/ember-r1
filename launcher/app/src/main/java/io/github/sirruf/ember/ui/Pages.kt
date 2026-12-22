package io.github.sirruf.ember.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.goesBack
import io.github.sirruf.ember.app.pageKey
import io.github.sirruf.ember.app.pageLeaves
import io.github.sirruf.ember.app.peekBack
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.app.routeKey
import io.github.sirruf.ember.app.rowsOf
import kotlin.math.abs
import kotlin.math.sign

/** How far the page underneath stands aside, of the width. */
private const val ASIDE = .28f
private const val DIM = .55f

/** One page on the stack. [state] is what it is drawn from: the app's own while it is the live one, else its last or a guess. */
class Page(val id: Int, state: UiState) {
    val key = pageKey(state)
    var state by mutableStateOf(state)
}

/**
 * The pages and their motion. At rest the pages one came by lie ready under the live one, undrawn ([parks]): building a
 * page takes the R1 some 150 ms, and a swipe must start at once. Moving, two are drawn: [front] goes the whole width, [rear] is under
 * it, a little aside and dim. [x] is where the front one is, in px; it is read only while drawing.
 */
class PagesMotion(first: UiState) {
    private var ids = 0
    var front by mutableStateOf(Page(ids++, first))
        private set
    var rear by mutableStateOf<Page?>(null)
        private set
    /** One more page back, kept ready the same way as a resting [rear]. */
    var below by mutableStateOf<Page?>(null)
        private set
    /** The page of the app's state; the other one takes no part: a guess under the finger, or one that has left. */
    var live = front
        private set
    var x by mutableFloatStateOf(0f)
        private set
    var width = 0f
    /** The current touch pulls the page: the screen's other swipes leave it alone. */
    var took = false
    private var held = false
    /** The rows of the pages left, by route: the page under the finger stands on its row from the first frame. */
    private val rows = HashMap<String, UiEvent.PageRows>()
    /** What a guess has reported, for the app once the page is its own. */
    var told: UiEvent.PageRows? = null
    /** Each new run of the animation, for the effect that plays it. */
    var run by mutableIntStateOf(0)
        private set
    private var goal = 0f
    private var speed = 0f
    /** Pages reached by going on, not back: they start from the top, not from where they were left. */
    var fresh: String? = null

    fun guess(p: Page) = p !== live && p === rear && live === front

    /** The app's state, on every composition, before the pages are read. [still]: the change happens under something that covers it. */
    fun sync(s: UiState, still: Boolean) {
        if (pageKey(s) == live.key) { live.state = s; return }
        val old = live
        held = false
        rowsOf(old.state)?.let { rows[it.route!!] = it }
        val under = rear?.takeIf { guess(it) && it.key == pageKey(s) }
        when {
            // The page under the finger is the app's now; the front one goes on from where it was let go.
            under != null -> { told = rowsOf(under.state); under.state = s; live = under; goal = width * (if (x < 0) -1 else 1) }
            still || width <= 0f -> { front = Page(ids++, s); live = front; rear = null; below = null; x = 0f; return }
            goesBack(old.state, s) -> { live = Page(ids++, known(s)); told = rowsOf(live.state); rear = live; front = old; x = 0f; goal = width; speed = 0f }
            else -> {
                val last = rear?.takeIf { guess(it) && parks(it.state) }
                live = Page(ids++, s); fresh = live.key; below = last; rear = old; front = live; x = width; goal = 0f; speed = 0f
                // It waits as «back» will show it: on the row that was opened.
                if (parks(old.state)) peekBack(s)?.takeIf { pageKey(it) == old.key }?.let { old.state = known(it, rowsOf(old.state)) }
            }
        }
        if (below?.key == live.key || below?.key == old.key) below = null // one page of a kind at a time
        run++
    }

    private fun known(s: UiState, own: UiEvent.PageRows? = null) = (own?.takeIf { it.route == routeKey(s) } ?: rows[routeKey(s)])?.let { reduce(s, it).first } ?: s

    /** The finger starts to pull: the page «back» would show comes under. False — there is none. */
    fun take(s: UiState): Boolean {
        if (pageKey(s) != live.key) return false // the state is ahead of the screen by a frame
        val under = peekBack(s) ?: return false
        run++ // whatever was moving is over
        val ready = listOfNotNull(rear, below).firstOrNull { it !== live && it.key == pageKey(under) && parks(it.state) }
        ready?.state = known(under, rowsOf(ready.state))
        front = live; rear = ready ?: Page(ids++, known(under)); if (below === rear || below?.key == rear?.key) below = null
        x = 0f; goal = 0f; speed = 0f; held = true
        return true
    }

    fun drag(to: Float) { x = to }

    /** Let go: it leaves when the app's state says so ([sync]); not left — it comes home. */
    fun letGo(v: Float, home: Boolean) { held = false; speed = v; if (home) { goal = 0f; run++ } }

    suspend fun play() {
        if (held || rear == null) return
        val lo = if (x > 0 || goal > 0) 0f else -width
        if (x != goal) animate(x, goal, speed, spring(Spring.DampingRatioNoBouncy, 420f, .5f)) { v, _ -> x = v.coerceIn(lo, lo + width) }
        val left = goal != 0f
        front = live; x = 0f; speed = 0f; goal = 0f
        if (left) { rear = below?.takeIf { b -> peekBack(live.state)?.let(::pageKey) == b.key }; below = null }
        else rear = rear?.takeIf { parks(it.state) }
    }
}

/** Quiet pages, which others open from: they may stay built. Not those that hold a radio, a camera or a map. */
private fun parks(s: UiState) = when (s.screen) {
    Screen.Clock, Screen.Settings, Screen.Player -> true
    Screen.Recorder -> s.recOpen == null
    Screen.Notes, Screen.Photos -> s.item == null && !s.pageEdit
    else -> false
}

@Composable
fun rememberPages(s: UiState): PagesMotion = remember { PagesMotion(s) }

/** The screens. [content] draws a page from its state; it sends its events by [send], which only the live page has. */
@Composable
fun PageStack(m: PagesMotion, state: UiState, still: Boolean, dispatch: (UiEvent) -> Unit, content: @Composable (page: Page, state: UiState, live: Boolean, send: (UiEvent) -> Unit) -> Unit) {
    m.sync(state, still)
    val saved = rememberSaveableStateHolder()
    m.fresh?.let { saved.removeState(it); m.fresh = null }
    LaunchedEffect(m.run) {
        m.told?.let { m.told = null; dispatch(it) }
        m.play()
    }
    Box(Modifier.fillMaxSize().onSizeChanged { m.width = it.width.toFloat() }) {
        val front = m.front; val rear = m.rear; val below = m.below
        // One loop: a page keeps its composition when it goes from under to the top.
        for (p in listOfNotNull(below, rear, front)) key(p.id) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                clip = true // the map draws past its edges
                // At rest only the live one is drawn.
                alpha = if (p === m.front || p === m.rear && m.x != 0f) 1f else 0f
                translationX = if (p === m.front) m.x else if (m.width <= 0f) 0f else -sign(m.x) * (m.width - abs(m.x)) * ASIDE
            }.background(Os.Void).pointerInput(Unit) { }) { // the touch stops here, not on the page underneath
                val send = remember(p) { { e: UiEvent -> if (p === m.live) dispatch(e) else if (e is UiEvent.PageRows && m.guess(p)) p.state = reduce(p.state, e).first } }
                saved.SaveableStateProvider(p.key) { content(p, p.state, p === m.live, send) }
                // The one underneath is dim until it is uncovered.
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (p === m.front) 0f else DIM * (1f - abs(m.x) / m.width.coerceAtLeast(1f)).coerceIn(0f, 1f) }.background(Os.Void))
            }
        }
        // Black on black: the edge of the moving page is a line, as on the sheets.
        if (rear != null) Box(Modifier.fillMaxHeight().width(1.5.dp).graphicsLayer {
            translationX = if (m.x > 0) m.x - size.width else m.x + m.width
            alpha = if (m.x == 0f) 0f else 1f
        }.background(Os.Signal))
    }
}

/**
 * The finger sideways, from anywhere on the screen: the page goes with it and the one before shows from under. Seen before
 * the rows and lists (Initial pass), which lose the touch once it is a drag. Sliders, the map and the Focus ring keep
 * theirs. [allowed]: whether a touch that began at this x may pull. Let go far or fast enough, it is the «back».
 */
fun Modifier.pagePull(m: PagesMotion, state: () -> UiState, allowed: (x: Float, width: Int) -> Boolean, dispatch: (UiEvent) -> Unit): Modifier = pointerInput(m) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        m.took = false
        if (!allowed(down.position.x, size.width)) return@awaitEachGesture
        val speed = VelocityTracker().apply { addPointerInputChange(down) }
        var base = 0f; var side = 1f
        var up = false
        try {
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                speed.addPointerInputChange(c)
                val d = c.position - down.position
                if (!m.took) {
                    if (!c.pressed || c.isConsumed || SliderDrag.active) return@awaitEachGesture
                    if (abs(d.y) > viewConfiguration.touchSlop && abs(d.y) >= abs(d.x)) return@awaitEachGesture
                    if (abs(d.x) > viewConfiguration.touchSlop && abs(d.x) > abs(d.y) * 1.3f) {
                        if (!allowed(down.position.x, size.width) || !m.take(state())) return@awaitEachGesture
                        m.took = true; side = sign(d.x)
                        // From where it became a drag, not from here: a flick may be over by the time the page underneath is drawn.
                        base = down.position.x + side * viewConfiguration.touchSlop
                    }
                }
                if (m.took) { m.drag(((c.position.x - base) * side).coerceIn(0f, m.width) * side); c.consume() }
                if (!c.pressed) { up = true; break }
            }
        } finally {
            if (m.took) {
                val v = speed.calculateVelocity().x
                // Whatever came over the page meanwhile (an alarm, SOS) keeps it.
                val go = up && allowed(down.position.x, size.width) && pageLeaves(m.x, v, m.width, FLICK_X.toPx())
                if (go) { dispatch(UiEvent.SwipeBack); m.rear?.let { rowsOf(it.state) }?.let(dispatch) }
                m.letGo(v, home = !go || pageKey(state()) == m.live.key)
            }
        }
    }
}

/** From this speed (per second) it is a flick. */
private val FLICK_X = 300.dp
