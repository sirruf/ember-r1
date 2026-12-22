package io.github.sirruf.ember.ui

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// EMBER//OS components (docs/ui-spec.md, section 2). Sizes are design pixels of Screen.dc.html: use inside OsScale.

/** Text in an [OsType] style; one line with an ellipsis unless [lines] says more. */
@Composable
fun OsText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    lines: Int = 1,
    align: TextAlign = TextAlign.Unspecified,
) = BasicText(
    text, modifier, style.merge(TextStyle(color = color, textAlign = align)),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

@Composable
fun OsText(
    text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier, lines: Int = 1,
    align: TextAlign = TextAlign.Unspecified, color: Color = Color.Unspecified,
) = BasicText(text, modifier, style.merge(TextStyle(color = color, textAlign = align)), maxLines = lines, overflow = TextOverflow.Ellipsis)

/** Right top corner cut by [cut] (keys, pop-ups, the flash). */
class ChamferShape(private val cut: Dp = 6.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = with(density) { cut.toPx() }
        return Outline.Generic(Path().apply {
            moveTo(0f, 0f); lineTo(size.width - c, 0f); lineTo(size.width, c)
            lineTo(size.width, size.height); lineTo(0f, size.height); close()
        })
    }
}

private val RowShape = RoundedCornerShape(3.dp)

/** Selected: SIGNAL fill, VOID text. Not selected: BONE2 text, EMBER 1 px frame. */
fun Modifier.osSelect(selected: Boolean, shape: Shape = RowShape): Modifier =
    if (selected) background(Os.Signal, shape) else border(1.dp, Os.Ember, shape)

fun osInk(selected: Boolean): Color = if (selected) Os.Void else Os.Bone2

/** Taps without the ripple (the design has none: selection itself is the feedback). */
fun Modifier.osTap(onClick: (() -> Unit)?): Modifier =
    if (onClick == null) this else composed { clickable(remember { MutableInteractionSource() }, null, onClick = onClick) }

/** `NAME // subtitle`: the screen title. */
@Composable
fun OsTitle(name: String, sub: String? = null, modifier: Modifier = Modifier, style: TextStyle = OsType.Title) {
    val text = buildAnnotatedString {
        append(name.uppercase())
        if (!sub.isNullOrEmpty()) {
            append(' ')
            withStyle(SpanStyle(color = Os.Ash, fontFamily = OsType.Subtitle.fontFamily, fontWeight = OsType.Subtitle.fontWeight,
                fontSize = OsType.Subtitle.fontSize, letterSpacing = 0.sp)) { append(sub) }
        }
    }
    OsText(text, style, modifier)
}

/**
 * A list row: optional [caption] above the [label], a [value] on the right ([valueOff] after it at 30 %,
 * the empty part of a signal bar). [wrap]: the label may take several lines (the selected note).
 */
@Composable
fun OsRow(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    caption: String? = null,
    value: String? = null,
    valueOff: String? = null,
    wrap: Boolean = false,
    padding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    /** Content rows (a note): the label follows «Размер текста». */
    content: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    // The header «‹ Title» has the wheel: no row is selected below it.
    val selected = selected && !LocalHeaderFocus.current
    val ink = osInk(selected)
    Row(
        modifier.fillMaxWidth().osSelect(selected).osTap(onClick).padding(padding),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (!caption.isNullOrEmpty()) OsText(caption, OsType.Small.copy(letterSpacing = .06.em), color = ink.copy(alpha = .8f))
            // The person's own words (a note, a code) in Mono: in Tektur the Cyrillic «д» reads as «g». Two lines at most:
            // the whole text is in its own view.
            val style = if (content) OsType.Body.copy(fontSize = 15.sp, lineHeight = 21.sp) else OsType.Label.copy(lineHeight = 21.sp, letterSpacing = 0.sp)
            OsText(label, if (content) TextSize.of(style) else style, color = ink, lines = if (content) 2 else if (!wrap) 1 else 6)
        }
        if (value != null || valueOff != null) {
            OsText(buildAnnotatedString {
                withStyle(SpanStyle(color = ink)) { append(value.orEmpty()) }
                if (!valueOff.isNullOrEmpty()) withStyle(SpanStyle(color = ink.copy(alpha = .3f))) { append(valueOff) }
            }, OsType.Data)
        }
    }
}

/** A row of the home deck: `01  MESH  … value`. [height]: 40, or 36 when there are more than six rows. */
@Composable
fun OsDeckRow(label: String, value: String, selected: Boolean, height: Dp = 40.dp, mark: String? = null, onClick: (() -> Unit)? = null) {
    val ink = if (selected) Os.Void else Os.Bone2
    Row(
        Modifier.fillMaxWidth().height(height).let { if (selected) it.background(Os.Signal, RowShape) else it.border(1.dp, Os.Ember, RowShape) }
            .osTap(onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Pinned rows (a missed alarm, what plays, the Wi-Fi sign-in) carry a mark; the others start with the name.
        if (mark != null) OsText(mark, OsType.Data, Modifier.width(14.dp), color = if (selected) Os.Void else Os.Signal)
        // A long name («Будильники и напоминания») shrinks to fit instead of ending in «…».
        androidx.compose.foundation.text.BasicText(label.uppercase(), Modifier.weight(1f), OsType.DeckLabel.copy(color = ink), maxLines = 1,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = OsType.DeckLabel.fontSize, stepSize = 0.5.sp))
        OsText(value, OsType.Data, color = ink)
    }
}

/**
 * The rail to the right of the home deck: a dim vertical line and a SIGNAL slider beside row [index]
 * of [count] rows [rowHeight] high, [gap] apart. Sits 8 px from the right edge (place it with [modifier]).
 */
@Composable
fun OsRail(count: Int, index: Int, rowHeight: Dp, gap: Dp = 4.dp, modifier: Modifier = Modifier, visible: Int = count) {
    val h = rowHeight * visible + gap * (visible - 1).coerceAtLeast(0)
    Box(modifier.width(6.dp).height(h).drawWithContent {
        drawLine(Os.Rust, Offset(.5f.dp.toPx(), 0f), Offset(.5f.dp.toPx(), size.height), 1.dp.toPx())
        drawContent()
    }) {
        // All rows on screen: the mark beside the selected one; a scrolled list: where in the whole list we are.
        val top = if (visible >= count) (rowHeight + gap) * index + (rowHeight - 24.dp) / 2
            else (h - 24.dp) * (index.toFloat() / (count - 1).coerceAtLeast(1))
        Box(Modifier.offset(x = (-4).dp, y = top).width(9.dp).height(24.dp).background(Os.Signal))
    }
}

/** A scale of [cells] rectangles, the first [filled] in SIGNAL, the rest EMBER. */
@Composable
fun OsMeter(filled: Int, cells: Int = 10, modifier: Modifier = Modifier, cellHeight: Dp = 14.dp, gap: Dp = 4.dp, dim: Boolean = false) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
        repeat(cells) { k ->
            Box(Modifier.weight(1f).height(cellHeight).background(if (k < filled) (if (dim) Os.Rust else Os.Signal) else Os.Ember))
        }
    }
}

/** A slider block of the quick panel and settings: `▸ LABEL  value` over a ten-cell scale. */
@Composable
fun OsSlider(label: String, value: String, filled: Int, selected: Boolean, cells: Int = 10, editing: Boolean = false, onClick: (() -> Unit)? = null) {
    val ink = if (selected) Os.Signal else Os.Bone2
    Column(
        Modifier.fillMaxWidth().border(1.dp, if (selected) Os.Signal else Os.Ember, RowShape)
            .let { if (editing) it.background(Os.Signal.copy(alpha = .08f), RowShape) else it }
            .osTap(onClick).padding(12.dp),
    ) {
        // Three looks of a selection on the whole device: focus — the frame and ▸; editing — ◂ value ▸ blinking, the wheel
        // is on the value; playing / on — a mark in the row (▶, ●), never the colour alone.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OsText((if (selected && !editing) "▸ " else "") + label.uppercase(), OsType.Button.copy(fontSize = 15.sp, letterSpacing = .12.em), color = ink)
            val a = if (editing) blink() else 1f
            OsText(if (editing) "◂ ${value.uppercase()} ▸" else value.uppercase(), OsType.Button.copy(fontSize = 15.sp, letterSpacing = .12.em),
                color = if (editing) ink.copy(alpha = .35f + .65f * a) else ink)
        }
        OsMeter(filled, cells, Modifier.padding(top = 10.dp))
    }
}

/** The control hint, one line bottom right: `WHEEL — … · PRESS — …`. */
@Composable
fun OsHint(text: String, modifier: Modifier = Modifier) =
    OsText(text.uppercase(), OsType.Hint, modifier.fillMaxWidth(), lines = 2, align = TextAlign.End)

/** The flash: a SIGNAL plate over the hint (~1.7 s; the state clears it). */
@Composable
fun OsFlash(text: String, modifier: Modifier = Modifier) =
    OsText(text.uppercase(), OsType.Button, modifier.fillMaxWidth().background(Os.Signal, ChamferShape()).padding(horizontal = 12.dp, vertical = 10.dp), color = Os.Void, lines = 2)

/** A primary action, bottom right: `● PRESS — JOIN` on SIGNAL. */
@Composable
fun OsAction(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) =
    OsText(text.uppercase(), OsType.Button, modifier.background(Os.Signal, ChamferShape()).osTap(onClick).padding(horizontal = 12.dp, vertical = 9.dp), color = Os.Void)

/** Opacity of things that blink: 1 s, stepped (on, then 15 %). Steady without motion. */
@Composable
fun blink(periodMs: Int = 1000): Float {
    if (!LocalMotion.current) return 1f
    // Two steps a period from a timer, not an endless animation: that one redraws the whole screen every frame
    // (~60 fps, a CPU core) for a value that changes twice a second.
    var on by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(periodMs) { while (true) { kotlinx.coroutines.delay(periodMs / 2L); on = !on } }
    return if (on) 1f else .15f
}

/** The block cursor █ in SIGNAL. */
@Composable
fun OsCursor(style: TextStyle = OsType.Body, modifier: Modifier = Modifier) =
    OsText("█", style.copy(fontFamily = Os.Mono), modifier, color = Os.Signal.copy(alpha = blink()))

/**
 * Glitch: still most of the time; at 93 % and 95 % of a 4 s cycle it jumps sideways with a colour fringe
 * (SIGNAL, then BONE), as `.glitch` on the canvas.
 */
@Composable
fun OsGlitchText(text: String, style: TextStyle, modifier: Modifier = Modifier, periodMs: Int = 4000) {
    if (!LocalMotion.current) { OsText(text, style, modifier); return }
    val t = rememberInfiniteTransition(label = "glitch")
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(periodMs, easing = LinearEasing)), label = "glitch")
    val (dx, fringe) = when {
        phase >= .95f && phase < .96f -> -2f to Shadow(Os.Bone, Offset(2f, 0f), 0f)
        phase >= .93f && phase < .95f -> 3f to Shadow(Os.Signal, Offset(-3f, 0f), 0f)
        else -> 0f to null
    }
    OsText(text, style.copy(shadow = fringe), modifier.offset(x = dx.dp))
}

/**
 * Over everything: scanlines (a 1 px dark line every 3 px, 22 %) and a faint SIGNAL band passing down in 6 s —
 * once per [pass] (a new screen), not in a loop: a looping band redraws the whole screen every frame
 * (~60 fps, a CPU core and the GPU) on screens where nothing else moves.
 * Put once, last, in the root box: it does not take touches.
 */
@Composable
fun BoxScope.OsScanlines(pass: Any? = Unit) {
    val motion = LocalMotion.current
    val anim = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(pass, motion) {
        if (motion) { anim.snapTo(0f); anim.animateTo(1f, tween(6000, easing = LinearEasing)) } else anim.snapTo(1f)
    }
    val sweep = if (anim.value < 1f) anim.value else -1f
    Canvas(Modifier.matchParentSize()) {
        val step = 3.dp.toPx()
        val line = 1.dp.toPx()
        val dark = Color.Black.copy(alpha = .22f)
        var y = 0f
        while (y < size.height) { drawRect(dark, Offset(0f, y), Size(size.width, line)); y += step }
        if (sweep >= 0f) {
            val band = 80.dp.toPx()
            val top = -band + sweep * (size.height + band)
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Os.Signal.copy(alpha = .06f), Color.Transparent), top, top + band),
                Offset(0f, top), Size(size.width, band),
            )
        }
    }
}

/**
 * The text field at the bottom of a screen: shows the draft (or > [placeholder]); a tap opens the EMBER keyboard
 * over the screen ([field], [title], [sub] and the enter key [go] set it up). [action] on the right sends the
 * draft as well (with [readyWhenBlank] — also an empty one, e.g. a photo alone).
 */
@Composable
fun OsField(
    placeholder: String,
    action: String,
    onDone: (String) -> Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readyWhenBlank: Boolean = false,
    maxLength: Int = 2000,
    field: KeyField = KeyField.Chat,
    title: String = "",
    sub: String = "",
    go: String = "⏎",
    /** A change opens the keyboard (a menu's «Напечатать»). */
    openSignal: Int = 0,
    leading: (@Composable () -> Unit)? = null,
) {
    var text by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val ready = enabled && (text.isNotBlank() || readyWhenBlank)
    val done = { if (ready && onDone(text)) text = "" }
    val open = {
        if (enabled) Keys.open(KeySession(field, title, sub, placeholder, go, initial = text, maxLength = maxLength,
            onDone = { t -> onDone(t).also { ok -> if (ok) text = "" } }, onClose = { text = it }))
    }
    var seenSignal by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(openSignal) }
    androidx.compose.runtime.LaunchedEffect(openSignal) { if (openSignal != seenSignal) { seenSignal = openSignal; open() } }
    Row(modifier.fillMaxWidth().height(34.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        leading?.invoke()
        Box(Modifier.weight(1f).height(34.dp).border(1.dp, Os.Ember).osTap(open).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) OsText("> $placeholder", OsType.Data, color = Os.Ash2)
            else OsText(text.replace('\n', ' '), OsType.Data, color = Os.Bone)
        }
        OsText(action, OsType.Label, Modifier.width(34.dp).height(34.dp)
            .let { if (ready) it.background(Os.Signal, ChamferShape()) else it.border(1.dp, Os.Ember) }
            .osTap(if (ready) ({ done() }) else null).padding(top = 6.dp),
            color = if (ready) Os.Void else Os.Ash2, align = TextAlign.Center)
    }
}

/** «‹ TITLE // sub»: in SIGNAL while the wheel is on it (the press goes back). */
@Composable
fun OsHeader(title: String, sub: String? = null, modifier: Modifier = Modifier, style: TextStyle = OsType.Title) {
    if (LocalHeaderFocus.current) Box(modifier) {
        OsTitle("‹ $title", null, Modifier.background(Os.Signal).padding(horizontal = 6.dp, vertical = 1.dp), style = style.copy(color = Os.Void))
    }
    else if (LocalPage.current?.back != null) Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        OsText("‹ ", style, color = Os.Ash)
        OsTitle(title, sub, style = style)
    }
    else OsTitle(title, sub, modifier, style)
}

/**
 * The menu of the press, the same everywhere (the chat, a note, a recording, a QR, an alarm, a photo): what is open
 * stays above, the actions stand at the bottom, the first one is selected; the header closes it.
 */
@Composable
fun ActionMenu(items: List<MenuItem>, index: Int, modifier: Modifier = Modifier) =
    OsMenu(items, index, 0, {}, modifier.fillMaxWidth(), focus = items.firstNotNullOfOrNull { (it as? MenuItem.Action)?.key } ?: io.github.sirruf.ember.app.HEADER)

/** The same menu over a picture: a dark ground under the rows and the hint. */
@Composable
fun ActionMenuOver(items: List<MenuItem>, index: Int, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().background(Os.Void.copy(alpha = .85f)).padding(start = 18.dp, end = 26.dp, top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionMenu(items, index)
        OsHint(t(if (LocalHeaderFocus.current) "page.back" else "menu.hint"), Modifier.align(Alignment.End))
    }

/**
 * A standard screen: title on top, [content] below, the flash and the hint bottom right, all in the canvas
 * paddings (16 top, 18 left, 26 right — room for the rail and the wheel side —, 16 bottom).
 */
@Composable
fun OsScreen(
    title: String,
    sub: String? = null,
    hint: String? = null,
    flash: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.fillMaxSize().background(Os.Void)) {
        Column(Modifier.fillMaxSize().padding(start = 18.dp, end = 26.dp, top = 16.dp, bottom = if (hint != null) 40.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Above the first row the wheel selects the header: «‹ TITLE», and the press goes back. For a finger the «‹»
            // is always there, dim, before the title.
            OsHeader(title, sub)
            content()
        }
        // The back target for a finger: 48 × 48 at least (the title is ~24 high), over the top left corner.
        LocalPage.current?.back?.let { b -> Box(Modifier.align(Alignment.TopStart).size(width = 132.dp, height = 52.dp).osTap(b)) }
        val shownHint = if (LocalHeaderFocus.current) t("page.back") else hint
        if (shownHint != null) OsHint(shownHint, Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 14.dp))
        if (flash != null) OsFlash(flash, Modifier.align(Alignment.BottomEnd).padding(start = 18.dp, end = 26.dp, bottom = 52.dp))
    }
}

/**
 * A level 0–100 % as an [OsSlider]; a finger along it sets the level (the root does not take it for a swipe).
 * [onSelect] fires on touch, so the wheel follows the finger.
 */
@Composable
fun OsLevel(label: String, value: Int, selected: Boolean, editing: Boolean = false, shown: String = "$value%", onSelect: () -> Unit = {}, onSet: (Int) -> Unit) {
    Box(Modifier.fillMaxWidth().pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            SliderDrag.active = true
            onSelect()
            fun at(x: Float) = ((x - 12.dp.toPx()) / (size.width - 24.dp.toPx()) * 100).toInt().coerceIn(0, 100)
            onSet(at(down.position.x)); down.consume()
            while (true) {
                val ev = awaitPointerEvent()
                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed) break
                ch.consume()
                onSet(at(ch.position.x))
            }
        }
    }) {
        OsSlider(label, shown, (value + 5) / 10, selected, editing = editing)
    }
}

/** Opens the Wi-Fi sign-in page; MainActivity provides it. */
val LocalOpenPortal = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }
