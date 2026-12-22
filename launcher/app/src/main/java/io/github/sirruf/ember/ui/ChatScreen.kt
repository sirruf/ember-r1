package io.github.sirruf.ember.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.ChatMsg
import io.github.sirruf.ember.app.ListenPhase

/**
 * Assistant (canvas views «chat» and «listen»). The conversation: `ТЫ > question`, the answer under a SIGNAL bar,
 * newest at the bottom; the wheel scrolls back, hold asks the next question, two presses start a new chat.
 * While the button is held the whole screen is the recording view.
 */
@Composable
fun ChatScreen(
    all: List<ChatMsg>, busy: Boolean, scroll: Int, listen: ListenPhase? = null, photo: String? = null,
    online: Boolean = true, speaking: Boolean = false, flash: String? = null,
    onSend: (String) -> Unit = {}, onCamera: () -> Unit = {}, onDropPhoto: () -> Unit = {}, ask: String? = null,
    menu: Boolean = false, pick: Boolean = false, menuIndex: Int = 0, undo: Boolean = false, offer: Boolean = false, typeSignal: Int = 0,
    onEvent: (io.github.sirruf.ember.app.UiEvent) -> Unit = {},
) = OsScale {
    val messages = all.filterNot { it.hidden }
    val recording = listen is ListenPhase.Recording
    // «Чат очищен · нажми — вернуть»: a few seconds, then it is gone for good.
    if (undo) LaunchedEffect(Unit) { kotlinx.coroutines.delay(6_000); onEvent(io.github.sirruf.ember.app.UiEvent.ChatUndoExpire) }
    val hint = when {
        recording -> t("common.release_ask_wheel_cancel")
        listen != null -> t("common.refining_wheel_cancel")
        pick -> t("chat.drop.hint")
        menu -> t("menu.hint")
        ask != null -> t("tool.hint")
        undo -> t("chat.undo.hint")
        speaking -> t("chat.press_or_tap_stop")
        busy -> t("chat.thinking_press_menu")
        photo != null -> t("chat.press_whats_in_it")
        messages.isEmpty() -> t("chat.hold_ask")
        else -> t("chat.hint")
    }
    OsScreen(t("chat.assistant"), if (online) "// ONLINE" else "// OFFLINE", hint, flash) {
        val list = rememberLazyListState()
        val count = messages.size + (if (busy) 1 else 0) + (if (listen != null) 1 else 0)
        // New message → to the very end; a wheel step (scroll changes by 1) → a third of the screen.
        // Keyed on the last entry too: the answer takes the thinking cursor's place, so the count alone stays the same.
        val live = (listen as? ListenPhase.Recording)?.partial ?: (listen as? ListenPhase.Confirm)?.text
        var placed by remember { mutableStateOf(false) }
        LaunchedEffect(count, busy, messages.lastOrNull()?.text, live) {
            // Opened, it stands at the end at once (the voice panel turns into it without a jump); later the news scroll in.
            if (count > 0) { if (!placed) list.scrollToItem(count - 1, 100_000) else { list.scrollToItem(count - 1); list.animateScrollBy(100_000f) } }
            placed = true
        }
        var wheel by remember { mutableIntStateOf(scroll) }
        LaunchedEffect(scroll) {
            val step = scroll - wheel; wheel = scroll
            if (step != 0) list.animateScrollBy(-Wheel.toOlder(step) * list.layoutInfo.viewportSize.height / 3f)
        }
        if (pick) {
            ChatPick(all, menuIndex, onEvent, Modifier.weight(1f))
            return@OsScreen
        }
        if (messages.isEmpty() && !busy && listen == null) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                OsText(t("chat.ask_anything_hold_the"),
                    OsType.Body, Modifier.padding(top = 14.dp), color = Os.Ash, lines = 4)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(messages, key = { i, _ -> i }) { i, m -> Entry(m, last = i == messages.lastIndex && !busy && listen == null) }
                if (busy) item(key = "busy") { Answer("", failed = false, cursor = true) }
                // The question being said grows right here, in its final place and type.
                if (listen != null) item(key = "live") { LiveQuestion(listen) }
            }
        }
        if (offer && !menu) OsRow(t("chat.openMap"), selected = false, value = "›") { onEvent(io.github.sirruf.ember.app.UiEvent.ChatOpenOffer) }
        photo?.let { PendingPhoto(it, onDropPhoto) }
        if (ask != null) OsRow(ask, selected = true, caption = t("confirm.again"), value = "✕", wrap = true)
        when {
            listen != null -> Listening(recording)
            menu -> ChatMenu(all, busy, offer, menuIndex, onEvent)
            else -> InputRow(busy, photo != null, onSend, onCamera, typeSignal)
        }
    }
}

/** The question as it is said: «ТЫ > …» with the cursor; while the server cleans it, «уточняю». */
@Composable
internal fun LiveQuestion(listen: ListenPhase) {
    val text = (listen as? ListenPhase.Recording)?.partial ?: (listen as? ListenPhase.Confirm)?.text.orEmpty()
    OsText(buildAnnotatedString {
        withStyle(SpanStyle(color = Os.Signal)) { append(t("common.you")) }
        append(" > ")
        append(text)
        if (listen is ListenPhase.Recording) withStyle(SpanStyle(color = Os.Signal.copy(alpha = blink()))) { append("█") }
        else withStyle(SpanStyle(color = Os.Ash2)) { append(t("chat.refining")) }
    }, TextSize.of(OsType.Body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = Os.Bone)), lines = TextSize.lines(20))
}

/** In place of the input row while the microphone is on: «● СЛУШАЮ» and the bars. */
@Composable
internal fun Listening(recording: Boolean) {
    Row(Modifier.fillMaxWidth().height(34.dp).border(1.dp, Os.Signal).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OsText(buildAnnotatedString {
            withStyle(SpanStyle(color = Os.Signal.copy(alpha = if (recording) blink() else 1f))) { append("● ") }
            append(if (recording) t("chat.listening") else t("chat.refining_2"))
        }, OsType.Button, color = Os.Signal)
        MiniBars(recording, Modifier.weight(1f).height(18.dp))
    }
}

@Composable
private fun MiniBars(active: Boolean, modifier: Modifier) {
    val motion = LocalMotion.current && active
    val t = rememberInfiniteTransition(label = "mini")
    val bars = listOf(.2f, .5f, .1f, .7f, .3f, .6f, .15f, .45f, .35f, .55f, .25f, .65f).map { d ->
        if (!motion) .2f else t.animateFloat(.15f, 1f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse,
            androidx.compose.animation.core.StartOffset((d * 900).toInt())), label = "m$d").value
    }
    Canvas(modifier) {
        val w = size.width / (bars.size * 2f)
        bars.forEachIndexed { i, v -> val h = size.height * v; drawRect(Os.Signal, Offset(i * 2 * w, size.height - h), androidx.compose.ui.geometry.Size(w, h)) }
    }
}

/** «Убрать вопрос»: the person's questions, newest first; a second press removes one with its answer. */
@Composable
private fun ChatPick(all: List<ChatMsg>, index: Int, on: (io.github.sirruf.ember.app.UiEvent) -> Unit, modifier: Modifier) {
    val items = all.indices.filter { io.github.sirruf.ember.app.isQuestion(all[it]) }.reversed().map { i ->
        val q = all[i].text.trim()
        MenuItem.Action(q, id = "q$i", content = true, confirm = t("chat.drop.ask", "q" to (if (q.length > 28) q.take(27) + "…" else q))) {
            on(io.github.sirruf.ember.app.UiEvent.ChatDrop(i))
        }
    }
    if (items.isNotEmpty()) OsMenu(items, index, 0, {}, modifier, focus = items.first().key)
}

/** The chat's menu (the press): what can be done with this conversation; «⊘ Новый чат» asks again and can be undone. */
@Composable
private fun ChatMenu(all: List<ChatMsg>, busy: Boolean, offer: Boolean, index: Int, on: (io.github.sirruf.ember.app.UiEvent) -> Unit) {
    val lastAnswer = all.lastOrNull { !it.mine && !it.note && !it.hidden && !it.failed }
    val failed = !busy && all.lastOrNull()?.failed == true && all.any { it.mine }
    val items = buildList {
        if (offer) add(MenuItem.Action(t("chat.openMap"), "›", id = "map") { on(io.github.sirruf.ember.app.UiEvent.ChatOpenOffer) })
        if (busy) add(MenuItem.Action(t("chat.cancelAsk"), id = "cancel") { on(io.github.sirruf.ember.app.UiEvent.ChatCancel) })
        if (failed) add(MenuItem.Action(t("chat.retry"), id = "retry") { on(io.github.sirruf.ember.app.UiEvent.ChatRetry) })
        if (lastAnswer != null) add(MenuItem.Action(t("chat.repeat"), id = "repeat") { on(io.github.sirruf.ember.app.UiEvent.ChatRepeat) })
        add(MenuItem.Action(t("chat.type"), "⌨", id = "type") { on(io.github.sirruf.ember.app.UiEvent.ChatTypeOpen) })
        if (!busy && io.github.sirruf.ember.app.lastQuestion(all) >= 0) add(MenuItem.Action(t("chat.drop"), "›", id = "drop") { on(io.github.sirruf.ember.app.UiEvent.ChatPick) })
        if (all.isNotEmpty()) add(MenuItem.Action(t("chat.newChat"), caption = t("chat.newChat.caption"), id = "new", confirm = t("chat.clear.ask")) { on(io.github.sirruf.ember.app.UiEvent.ChatClear) })
    }
    ActionMenu(items, index)
}

@Composable
internal fun Entry(m: ChatMsg, last: Boolean) {
    when {
        // What a device tool did («будильник поставлен на 07:30»).
        m.note -> ToolLine(cleanToolLine(m.text))
        m.mine -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            m.photo?.let { Thumb(it, 120) }
            OsText(buildAnnotatedString {
                withStyle(SpanStyle(color = Os.Signal)) { append(t("common.you")) }
                append(" > ")
                append(m.text)
            }, TextSize.of(OsType.Body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = Os.Ash)), lines = TextSize.lines(20))
            if (m.queuedAt != null) OsText(t("chat.queue.line"), OsType.Small, color = Os.Signal)
        }
        else -> Answer(m.text, m.failed, cursor = last)
    }
}

/** Service details are not for the person: ids and coordinates go («Place «дом» saved on the map (id 1, 36.7, -119.7)» → «… on the map»). */
internal fun cleanToolLine(text: String): String = text
    .substringBefore(", id ")
    .replace(Regex("""(?i)latitude?\s*-?\d+\.\d+\s*,\s*longitude?\s*-?\d+\.\d+\s*,?\s*"""), "location: ")
    .replace(Regex("""\s*\((?:id\s*[\w:-]+[^)]*|\s*-?\d{1,3}\.\d+\s*,\s*-?\d{1,3}\.\d+\s*)\)"""), "")
    .replace(Regex("""\s*-?\d{1,3}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}"""), "")
    .trim()

/** A tool's line for the chat: «[radio] играет KEXP». The device and the server (r1server/main.py) mark lines the same way. */
fun noteLine(kind: String, text: String) = "[$kind] $text"

private val NOTE_TAGS = setOf("alarm", "reminder", "radio", "podcast", "memory", "search", "page", "mesh", "rec", "focus", "system", "qr", "geo", "sms", "phone", "contact")
/** Chats saved before 0.9.4 and servers before it start their lines with a pictogram instead of «[kind]». */
private val OLD_MARKS = mapOf("\u23F0" to "alarm", "\uD83D\uDD14" to "reminder", "\uD83D\uDCFB" to "radio", "\uD83E\uDDE0" to "memory",
    "\uD83D\uDD0E" to "search", "\uD83D\uDCC4" to "page", "\u25C6" to "mesh")

/** The mark a note starts with → its tag and the line without it. */
internal fun noteTag(text: String): Pair<String, String> {
    val t = text.trim()
    val (kind, line) = Regex("""^\[(\w+)]\s*""").find(t)?.let { m -> m.groupValues[1] to t.substring(m.range.last + 1) }
        ?: OLD_MARKS.entries.firstOrNull { t.startsWith(it.key) }?.let { it.value to t.removePrefix(it.key).trim() }
        ?: (null to t)
    return if (kind in NOTE_TAGS) t("chat.tag.$kind") to line else t("chat.system") to text.trim()
}

/** What a tool did, in the EMBER way: a SIGNAL tag in an EMBER frame, then the line itself. */
@Composable
private fun ToolLine(text: String) {
    val (tag, line) = noteTag(text)
    val failed = line.startsWith("ошибка") || line.startsWith("error")
    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.Top) {
        OsText(tag, OsType.Button.copy(fontSize = 10.sp, lineHeight = 14.sp), Modifier.border(1.dp, if (failed) Os.Signal else Os.Ember).padding(horizontal = 5.dp, vertical = 1.dp),
            color = Os.Signal)
        OsText(line.replaceFirstChar { it.uppercase() }, OsType.Small.copy(lineHeight = 17.sp), color = if (failed) Os.Signal else Os.Bone2, lines = 3)
    }
}

/** The answer under a 2 px SIGNAL bar; the newest one ends with the blinking cursor. */
@Composable
internal fun Answer(text: String, failed: Boolean, cursor: Boolean) {
    val a = if (cursor) blink() else 0f
    OsText(buildAnnotatedString {
        if (failed) withStyle(SpanStyle(color = Os.Signal)) { append("✕ ") }
        append(text)
        if (cursor) withStyle(SpanStyle(color = Os.Signal.copy(alpha = a))) { append("█") }
    }, TextSize.of(OsType.Body.copy(fontSize = 17.sp, lineHeight = 25.sp, color = if (failed) Os.Bone2 else Os.Bone)),
        Modifier.fillMaxWidth().drawBehind { drawRect(Os.Signal, size = androidx.compose.ui.geometry.Size(2.dp.toPx(), size.height)) }
            .padding(start = 12.dp), lines = 200)
}

/**
 * Recording (canvas view «listen»): `● REC // context`, two dashed rings turning around dancing bars, the words as
 * they come with the cursor. While the server cleans the draft ([ListenPhase.Confirm]) the bars rest.
 */
@Composable
fun ListenView(listen: ListenPhase, context: String, flash: String? = null, release: String = t("chat.send")) {
    val recording = listen is ListenPhase.Recording
    val text = (listen as? ListenPhase.Recording)?.partial ?: (listen as? ListenPhase.Confirm)?.text.orEmpty()
    Box(Modifier.fillMaxSize().background(Os.Void)) {
        Column(Modifier.fillMaxSize().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val dot = if (recording) blink() else 1f
            OsText(buildAnnotatedString {
                withStyle(SpanStyle(color = Os.Signal.copy(alpha = dot))) { append("●") }
                append(if (recording) " REC " else t("chat.refining_3"))
                append(context)
            }, OsType.Button.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(.24f, androidx.compose.ui.unit.TextUnitType.Em)), color = Os.Signal)
            VoiceRings(recording, Modifier.padding(top = 8.dp))
            OsText(buildAnnotatedString {
                append("> ")
                append(text.ifBlank { if (recording) "" else "…" })
                withStyle(SpanStyle(color = Os.Signal.copy(alpha = blink()))) { append("█") }
            }, OsType.Body.copy(fontSize = 17.sp, lineHeight = 25.sp), Modifier.fillMaxWidth(), lines = 6)
        }
        OsHint(if (recording) t("chat.release_wheel_cancel", "release" to release)
            else t("chat.wheel_cancel"),
            Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 14.dp))
        if (flash != null) OsFlash(flash, Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 52.dp))
    }
}

/** 170 px: an outer dashed ring (2.4 s), an inner dotted one backwards (5 s), nine bars; the whole thing breathes. */
@Composable
private fun VoiceRings(active: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current && active
    val t = rememberInfiniteTransition(label = "voice")
    @Composable fun turn(ms: Int): Float =
        if (!motion) 0f else t.animateFloat(0f, 360f, infiniteRepeatable(tween(ms, easing = LinearEasing)), label = "v$ms").value
    val outer = turn(2400); val inner = -turn(5000)
    val pulse = if (!motion) 1f else t.animateFloat(1f, 1.06f, infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse").value
    val bars = listOf(.2f, .5f, .1f, .7f, .3f, .6f, .15f, .45f, .35f).map { d ->
        if (!motion) .15f else t.animateFloat(.15f, 1f, infiniteRepeatable(tween(450, easing = FastOutSlowInEasing), RepeatMode.Reverse,
            androidx.compose.animation.core.StartOffset((d * 900).toInt())), label = "bar$d").value
    }
    Canvas(modifier.size(170.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }) {
        val u = 1.dp.toPx()
        rotate(outer) { drawCircle(Os.Signal, 80 * u, style = Stroke(3 * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(40 * u, 10 * u)))) }
        rotate(inner) { drawCircle(Os.Signal.copy(alpha = .4f), 66 * u, style = Stroke(10 * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2 * u, 5 * u)))) }
        // Bars inside the inner 70×70 box, 6 wide, 4 apart, standing on its floor.
        val w = 6 * u; val gap = 4 * u; val h = 64 * u
        val total = bars.size * w + (bars.size - 1) * gap
        val x0 = (size.width - total) / 2; val floor = size.height - 50 * u
        bars.forEachIndexed { i, v ->
            val bh = h * v
            drawRect(Os.Signal, Offset(x0 + i * (w + gap), floor - bh), androidx.compose.ui.geometry.Size(w, bh))
        }
    }
}

/** Photo attached and not sent yet: a thumbnail, what to do, ✕. */
@Composable
private fun PendingPhoto(path: String, onDrop: () -> Unit) {
    Row(Modifier.fillMaxWidth().border(1.dp, Os.Ember).padding(8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Thumb(path, 48)
        OsText(t("chat.photo_attached"), OsType.Button, Modifier.weight(1f), color = Os.Bone2)
        OsText("✕", OsType.Label, Modifier.osTap(onDrop).padding(horizontal = 6.dp), color = Os.Ash)
    }
}

/** Typed input (the on-screen keyboard is the second way to ask): camera, the field, send. */
@Composable
private fun InputRow(busy: Boolean, hasPhoto: Boolean, onSend: (String) -> Unit, onCamera: () -> Unit, typeSignal: Int = 0) =
    OsField(t("chat.type_2"), "↑", { t -> onSend(t.ifBlank { t("common.whats_in_the_photo") }); true },
        enabled = !busy, readyWhenBlank = hasPhoto, field = KeyField.Chat, openSignal = typeSignal,
        title = t("chat.ask"), sub = t("chat.assistant_2"), go = t("chat.ask_2")) {
        OsText("CAM", OsType.Button, Modifier.border(1.dp, Os.Ember).osTap(onCamera).padding(horizontal = 8.dp, vertical = 7.dp), color = Os.Bone2)
    }

/** A photo from the R1's own storage, decoded small off the main thread. */
@Composable
private fun Thumb(path: String, size: Int) {
    Box(Modifier.size(size.dp).clip(ChamferShape()).background(Os.Ember)) {
        PhotoImage(path, size, Modifier.fillMaxSize(), ContentScale.Crop)
    }
}
