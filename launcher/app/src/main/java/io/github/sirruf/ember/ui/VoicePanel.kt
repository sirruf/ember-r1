package io.github.sirruf.ember.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import io.github.sirruf.ember.app.ChatMsg
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.SheetAt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The voice panel as a sheet: its motion and whether its text scrolls (then only its top is pulled). */
class VoiceMotion(val m: SheetMotion) {
    var scrolls = false
    /** It covers the whole screen: the chat under it takes over with no motion of its own. */
    val covers get() = m.full > 0f && m.y >= m.full - 1f
    fun grabs(y: Float, top: Float): Boolean = (m.full - m.y).let { edge -> y >= edge && (!scrolls || y < edge + top) }
}

@Composable
fun rememberVoiceMotion(): VoiceMotion { val m = rememberSheetMotion(); return remember { VoiceMotion(m) } }

/** The top of the panel (the handle and the name) that moves it when the text scrolls. */
val VOICE_TOP = 56.dp

/**
 * The voice panel's way: short over the screen the person stays on, and pulled further it turns into the chat itself —
 * [chat] is the real chat screen, coming in over the panel as it rises. When it covers the screen, [onLanded] puts the
 * chat under it and the sheet is gone. [dim] is off over the camera (the photo asked about stays bright).
 */
@Composable
fun VoiceSheet(v: VoiceMotion, open: Boolean, toChat: Boolean, dim: Boolean, canClose: Boolean, onAt: (SheetAt) -> Unit, onLanded: () -> Unit,
               panel: @Composable () -> Unit, chat: @Composable () -> Unit) {
    val m = v.m
    val landed by rememberUpdatedState(onLanded)
    val scope = rememberCoroutineScope()
    // A longer answer: the panel's top runs up from where it was, the text and the hint stay in place.
    val grow = remember { Animatable(0f) }
    var hidden by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxSize().onSizeChanged { m.full = it.height.toFloat() }) {
        val out by remember { derivedStateOf { m.y > 0f } }
        LaunchedEffect(open, toChat, m.mini, m.full) {
            if (m.full <= 0f) return@LaunchedEffect
            when {
                open && toChat -> { m.go(m.full); snapshotFlow { v.covers }.first { it }; landed() }
                open -> if (m.mini > 0f) m.go(m.mini)
                // The chat stands under the sheet by now: a few frames for it to be drawn, then the sheet is gone.
                v.covers -> { repeat(3) { withFrameNanos { } }; m.snap(0f) }
                else -> m.go(0f)
            }
        }
        if (!open && !out) return@Box
        val part = { ((m.y - m.mini) / (m.full - m.mini).coerceAtLeast(1f)).coerceIn(0f, 1f) }
        Box(Modifier.fillMaxSize().drawBehind { if (dim) drawRect(Os.Void, alpha = .65f * (m.y / m.mini.coerceAtLeast(1f)).coerceAtMost(1f)) }
            .let { if (open) it.osTap { if (canClose) onAt(SheetAt.Closed) } else it })
        val rising by remember { derivedStateOf { m.mini > 0f && m.y > m.mini + 1f } }
        if (rising) Box(Modifier.fillMaxSize().graphicsLayer { translationY = size.height - m.y }.background(Ground)
            .drawBehind { drawLine(Os.Signal, Offset.Zero, Offset(size.width, 0f), 2.dp.toPx() * 2) })
        val max = with(LocalDensity.current) { (m.full * .86f).toDp() }
        if (m.full > 0f) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = max)
            .onSizeChanged {
                val h = it.height.toFloat(); val more = h - m.mini
                val stays = m.pinned
                m.mini = h
                if (stays) {
                    m.snap(h)
                    if (more > 0f) { hidden = more; scope.launch { grow.snapTo(more); grow.animateTo(0f, spring(Spring.DampingRatioNoBouncy, 420f)) { hidden = value } } }
                }
            }
            .graphicsLayer { translationY = if (m.pinned) 0f else m.mini - m.y; alpha = if (m.mini <= 0f || m.y <= 0f) 0f else 1f - part() }
            .drawWithContent {
                val top = hidden.coerceIn(0f, size.height)
                clipRect(top = top) { drawRect(Ground); this@drawWithContent.drawContent() }
                drawLine(Os.Signal, Offset(0f, top), Offset(size.width, top), 2.dp.toPx() * 2)
            }
            .let { if (open) it.osTap { } else it }) { panel() }
        // Reads the page's «‹» and nothing else: its rows belong to nobody until it is the screen.
        if (rising || toChat) Box(Modifier.fillMaxSize().graphicsLayer { translationY = size.height - m.y; alpha = (part() * 1.5f).coerceAtMost(1f) }) {
            CompositionLocalProvider(LocalPage provides remember { PageHost("voice", null, false, report = { _, _, _, _ -> }, back = {}) }) { chat() }
        }
    }
}

/**
 * The voice panel (hold anywhere but in the chat): over the bottom of the screen the person stays on. The question
 * grows in it as it is said, the answer prints under it, and the panel grows with the answer. The wheel reads, the press
 * or a pull further opens the chat (the press — the map the assistant offered), back or a pull down closes. When the
 * whole answer has been on screen a while, it closes by itself; sooner when something waits
 * behind it ([soon]): the player after «включи джаз», the map with the route.
 */
@Composable
fun VoicePanel(
    chat: List<ChatMsg>, from: Int, busy: Boolean, listen: ListenPhase?, scroll: Int, flash: String?,
    ask: String?, offer: Boolean, speaking: Boolean = false, soon: Boolean = false, v: VoiceMotion, onFull: () -> Unit, onClose: () -> Unit,
) = OsScale {
    val msgs = chat.drop(from.coerceAtMost(chat.size)).filterNot { it.hidden }
    val recording = listen is ListenPhase.Recording
    val list = rememberLazyListState()
    val count = msgs.size + (if (busy) 1 else 0) + (if (listen != null) 1 else 0)
    val live = (listen as? ListenPhase.Recording)?.partial ?: (listen as? ListenPhase.Confirm)?.text
    LaunchedEffect(count, busy, msgs.lastOrNull()?.text, live) {
        if (count > 0) { list.scrollToItem(count - 1); list.animateScrollBy(100_000f) }
    }
    var wheel by remember { mutableIntStateOf(scroll) }
    LaunchedEffect(scroll) {
        val step = scroll - wheel; wheel = scroll
        if (step != 0) list.animateScrollBy(-Wheel.toOlder(step) * list.layoutInfo.viewportSize.height / 3f)
    }
    // The whole answer has been seen: the panel goes after a while (any wheel step starts the wait again).
    val done = !busy && listen == null && ask == null && msgs.isNotEmpty()
    val atEnd = !list.canScrollForward
    if (done && atEnd && !speaking) LaunchedEffect(msgs.size, scroll, soon) {
        kotlinx.coroutines.delay(if (soon) (2_500L + 30 * msgs.last().text.length).coerceAtMost(8_000) else 8_000)
        while (v.m.held || v.m.moving) kotlinx.coroutines.delay(300)
        onClose()
    }
    val scrolls = list.canScrollForward || list.canScrollBackward
    androidx.compose.runtime.SideEffect { v.scrolls = scrolls }
    val hint = when {
        recording -> t("common.release_ask_wheel_cancel")
        listen != null -> t("common.refining_wheel_cancel")
        ask != null -> t("tool.hint")
        busy -> t("voice.thinking_back_close")
        offer -> t("voice.hint.map")
        else -> t("voice.hint")
    }
    val least = with(LocalDensity.current) { (v.m.full * .42f).toDp() }
    Column(Modifier.fillMaxWidth().heightIn(min = least).padding(start = 18.dp, end = 18.dp, bottom = 14.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f, fill = false)) {
        // The handle, as on the player: a tap opens the whole chat.
        Box(Modifier.fillMaxWidth().height(24.dp).osTap(onFull.takeIf { listen == null }), contentAlignment = Alignment.Center) {
            Box(Modifier.width(44.dp).height(4.dp).background(Os.Ash))
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OsText(t("voice.assistant"), OsType.Button, color = Os.Signal)
        LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(msgs, key = { i, _ -> i }) { i, m -> Entry(m, last = i == msgs.lastIndex && !busy && listen == null) }
            if (busy) item(key = "busy") { Answer("", failed = false, cursor = true) }
            if (listen != null) item(key = "live") { LiveQuestion(listen) }
        }
        if (ask != null) OsRow(ask, selected = true, caption = t("confirm.again"), value = "✕", wrap = true)
        if (listen != null) Listening(recording)
        }
        }
        Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            if (flash != null) OsFlash(flash) else OsHint(hint)
        }
    }
}
