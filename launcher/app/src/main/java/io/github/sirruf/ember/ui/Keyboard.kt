package io.github.sirruf.ember.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the keyboard types into: it sets the title, the enter key, the hint and the rules (password, capitals). */
enum class KeyField { Chat, Note, Wifi, Code, Pin, Mesh, Phrase,
    /** One line typed as is (an APN): no words, no capitals, no dictation. */
    Line,
    /** A phone number: as [Line]. */
    Phone }

/**
 * One open keyboard (canvas views «keys», «keysPass»): the text, the cursor, the layout. The keyboard covers the
 * screen; [onDone] gets the text on enter (true — taken, the keyboard closes), [onClose] gets what is left when it
 * closes, so the field keeps a draft. The wheel and the button reach it through [MainViewModel].
 */
class KeySession(
    val kind: KeyField,
    val title: String,
    val sub: String,
    val placeholder: String,
    val go: String,
    initial: String = "",
    /** The line under a password (security, signal). */
    val info: String? = null,
    val maxLength: Int = 2000,
    val minLength: Int = 1,
    val onDone: (String) -> Boolean,
    val onClose: (String) -> Unit = {},
) {
    val password get() = kind == KeyField.Wifi
    /** A code typed exactly (pairing code, PIN): one line, no words, no dictation. */
    val code get() = kind == KeyField.Code || kind == KeyField.Pin || kind == KeyField.Phrase || kind == KeyField.Line || kind == KeyField.Phone
    private val words get() = kind == KeyField.Chat || kind == KeyField.Note || kind == KeyField.Mesh

    var text by mutableStateOf(initial.take(maxLength)); private set
    var cursor by mutableIntStateOf(text.length); private set
    var base by mutableStateOf(if (!words || I18n.lang != UiLang.Ru) "en" else "ru"); private set
    var layout by mutableStateOf(if (kind == KeyField.Pin) "sym" else base); private set
    var shift by mutableStateOf(false)
    /** Caps lock: two taps on ⇧ in quick succession; one more tap turns it off. Every letter is a capital meanwhile. */
    var caps by mutableStateOf(false); private set
    private var shiftAt = Long.MIN_VALUE / 2
    /** Hold on a password shows it whole. */
    var show by mutableStateOf(false)
    var dictating by mutableStateOf(false); private set
    var sug by mutableIntStateOf(0); private set
    /** The key under the finger (its id) and, after a long press, the other letter it gives (ё, ъ). */
    var pressed by mutableStateOf<String?>(null)
    var alt by mutableStateOf<String?>(null)

    init { autoShift() }

    val ready get() = text.isNotBlank() && text.length >= minLength

    /** The word being typed: letters right before the cursor. */
    val prefix: String get() { var i = cursor; while (i > 0 && text[i - 1].isLetter()) i--; return text.substring(i, cursor) }

    /** The recovery phrase gets the words of its own list; nothing typed there is learned. */
    fun suggestions(): List<String> = if (kind == KeyField.Phrase) io.github.sirruf.ember.backup.Phrase.std.complete(prefix) else if (!words || layout == "sym" || dictating) emptyList() else Words.complete(prefix)

    fun type(s: String) {
        val t = (if (kind == KeyField.Code || shift) s.uppercase() else s).take(maxLength - text.length)
        if (t.isEmpty()) return
        text = text.substring(0, cursor) + t + text.substring(cursor); cursor += t.length
        edited()
    }

    fun backspace() {
        if (cursor == 0) return
        text = text.removeRange(cursor - 1, cursor); cursor--
        edited()
    }

    fun moveCursor(d: Int) { cursor = (cursor + d).coerceIn(0, text.length) }

    /** Replaces the word being typed with [word] and a space. */
    fun accept(word: String) {
        val p = prefix
        val w = word.take(maxLength - text.length + p.length - 1).ifEmpty { return }
        text = text.substring(0, cursor - p.length) + w + " " + text.substring(cursor); cursor += w.length - p.length + 1
        edited()
    }

    /** A key of the screen keyboard. */
    fun key(id: String, now: Long = System.nanoTime() / 1_000_000) {
        when (id) {
            "shift" -> {
                when {
                    caps -> { caps = false; shift = false }
                    shift && now - shiftAt <= CAPS_TAP_MS -> caps = true
                    else -> shift = !shift
                }
                shiftAt = now
            }
            "bksp" -> backspace()
            "sym" -> { layout = if (layout == "sym") base else "sym"; autoShift() }
            "lang" -> { base = if (base == "ru") "en" else "ru"; layout = base; autoShift() }
            "space" -> type(" ")
            "enter" -> submit()
            else -> type(id)
        }
    }

    /** The wheel: picks a suggested word, or moves the cursor when there are none (always on a password). */
    fun wheel(d: Int) {
        val s = suggestions()
        if (s.isEmpty()) moveCursor(d) else sug = (sug + d).coerceIn(0, s.size - 1)
    }

    /** The button: inserts the picked word; with no words it is the enter key. */
    fun press(): Boolean {
        val s = suggestions()
        if (s.isNotEmpty()) { accept(s[sug.coerceIn(0, s.size - 1)]); return true }
        return submit()
    }

    fun submit(): Boolean {
        if (!ready) return false
        if (!onDone(text)) { refused = true; return false }
        if (words) Words.learn(text)
        Keys.close(submitted = true)
        return true
    }

    // Dictation: what is heard goes in at the cursor, replacing the previous partial result.
    private var head = ""; private var tail = ""
    fun dictStart() { dictating = true; head = text.substring(0, cursor); tail = text.substring(cursor) }
    fun dictText(heard: String, final: Boolean) {
        var piece = heard.trim()
        if (piece.isNotEmpty() && head.isNotEmpty() && !head.last().isWhitespace()) piece = " $piece"
        if (head.isBlank() || Regex("[.!?]\\s*$").containsMatchIn(head)) piece = piece.replaceFirstChar { it.uppercase() }
        val full = (head + piece).take(maxLength - tail.length)
        text = full + tail; cursor = full.length
        if (final) { dictating = false; edited() }
    }
    fun dictStop() { if (dictating) { dictating = false; edited() } }

    /** Enter was refused; the next edit clears it. */
    var refused by mutableStateOf(false); private set

    private fun edited() { sug = 0; refused = false; autoShift() }

    /** A capital at the start of the field and after . ! ? — not in passwords and codes. */
    private fun autoShift() {
        if (caps) { shift = true; return }
        val b = text.substring(0, cursor)
        shift = words && layout != "sym" && (b.isBlank() || Regex("[.!?]\\s+$").containsMatchIn(b))
    }
}

/** Two taps on ⇧ this close together turn caps lock on. */
const val CAPS_TAP_MS = 450L

/** The open keyboard, if any (one at a time). */
object Keys {
    private val current = MutableStateFlow<KeySession?>(null)
    val session: StateFlow<KeySession?> = current.asStateFlow()
    fun open(s: KeySession) { current.value = s }
    fun close(submitted: Boolean = false) {
        val s = current.value ?: return
        current.value = null
        s.onClose(if (submitted) "" else s.text)
    }
}

/** The Latin layout serves English and Spanish: the words and the names follow the interface. */
private val latin get() = if (I18n.lang == UiLang.Es) "es" else "en"

/**
 * Words for the suggestions: what the user typed before (most used first), then a list of common words. Kept on
 * the device only.
 */
object Words {
    private var app: Context? = null
    private val dict = mutableMapOf<String, List<String>>()
    private val learned = mutableMapOf<String, Int>()

    fun init(c: Context) {
        app = c.applicationContext
        runCatching {
            val o = org.json.JSONObject(prefs(c).getString("learned", "{}")!!)
            o.keys().forEach { learned[it] = o.getInt(it) }
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("keyboard", Context.MODE_PRIVATE)

    private fun list(lang: String): List<String> = dict.getOrPut(lang) {
        runCatching { app!!.assets.open("words/$lang.txt").bufferedReader().readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
    }

    /** Up to three words that start with [prefix], in its case; none for an empty prefix. */
    fun complete(prefix: String): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val p = prefix.lowercase()
        val lang = if (p.any { it in 'а'..'я' || it == 'ё' }) "ru" else latin
        val mine = learned.entries.filter { it.key.startsWith(p) && it.key != p }.sortedByDescending { it.value }.map { it.key }
        val out = (mine + list(lang).filter { it.startsWith(p) && it != p }).distinct().take(3)
        return when {
            prefix.length > 1 && prefix.all { it.isUpperCase() } -> out.map { it.uppercase() }
            prefix.first().isUpperCase() -> out.map { w -> w.replaceFirstChar { it.uppercase() } }
            else -> out
        }
    }

    /** Remembers the words of a sent text (two letters and longer). */
    fun learn(text: String) {
        val c = app ?: return
        Regex("\\p{L}{2,}").findAll(text.lowercase()).forEach { learned[it.value] = (learned[it.value] ?: 0) + 1 }
        if (learned.size > 3000) learned.entries.sortedBy { it.value }.take(learned.size - 3000).forEach { learned.remove(it.key) }
        prefs(c).edit().putString("learned", org.json.JSONObject(learned as Map<*, *>).toString()).apply()
    }
}

private val Rows = mapOf(
    "ru" to listOf("йцукенгшщзх".map { "$it" }, "фывапролджэ".map { "$it" }, listOf("shift") + "ячсмитьбю".map { "$it" } + "bksp"),
    "en" to listOf("qwertyuiop".map { "$it" }, listOf("") + "asdfghjkl".map { "$it" } + "", listOf("shift") + "zxcvbnm".map { "$it" } + "bksp"),
    "sym" to listOf("1234567890".map { "$it" }, "-/:;()₽&@\"".map { "$it" }, listOf("*") + ".,?!'+=%".map { "$it" } + "bksp"),
)
private val Alt = mapOf("е" to "ё", "ь" to "ъ")
/** The Latin letters in Spanish: a long press gives the accent. */
private val AltEs = mapOf("a" to "á", "e" to "é", "i" to "í", "o" to "ó", "u" to "ú", "n" to "ñ")

private class KeyBox(val id: String, val x: Float, val y: Float, val w: Float)

/** The keys of [layout] laid out on the 360 px canvas: four rows 50 px high, 55 px apart, from y = 259. */
private fun keyBoxes(layout: String): List<KeyBox> {
    val n = if (layout == "ru") 11 else 10
    val gap = 4f; val unit = (352f - gap * (n - 1)) / n
    fun width(id: String) = when (id) { "" -> .5f; "shift", "bksp" -> if (n == 11 || layout == "sym") 1f else 1.5f; else -> 1f }
    val rows = Rows.getValue(layout).map { r -> r.map { it to width(it) } } +
        listOf(listOf("sym" to 1.5f, "lang" to 1.5f, "space" to (n - 6f), "enter" to 3f))
    val out = mutableListOf<KeyBox>()
    rows.forEachIndexed { ri, r ->
        var x = 4f
        r.forEach { (id, u) ->
            if (id.isNotEmpty()) out += KeyBox(id, x, 259f + ri * 55, u * (unit + gap) - gap)
            x += u * (unit + gap)
        }
    }
    return out
}

/** The keyboard screen over everything (canvas «keys»): title, the field, the hint, three words, the keys. */
@Composable
fun KeyboardScreen(k: KeySession) = OsScale {
    val sugs = k.suggestions()
    Box(Modifier.fillMaxSize().background(Os.Void).clickable(remember { MutableInteractionSource() }, null) {}) {
        // Title and the tag on the right: layout, ◉ VOICE while dictating, ◉ SHOWN on a shown password.
        Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsTitle(k.title, k.sub, Modifier.weight(1f), style = OsType.Title.copy(fontSize = 20.sp))
            val on = k.dictating || k.show
            val tag = when { k.dictating -> t("keyboard.voice"); k.show -> t("keyboard.shown"); k.layout == "sym" -> "123"; else -> if (k.layout == "en") latin.uppercase() else k.layout.uppercase() }
            OsText(tag, OsType.Button.copy(fontSize = 12.sp), Modifier.let { if (on) it.background(Os.Signal) else it.border(1.dp, Os.Ember) }
                .padding(horizontal = 6.dp, vertical = 2.dp), color = if (on) Os.Void else Os.Ash)
        }
        Field(k)
        if (k.password || k.code) {
            val n = k.text.length
            val line = when {
                k.kind == KeyField.Code -> t("keyboard.format_r1p_xxxxx_xxxxx")
                k.kind == KeyField.Phrase -> t("bk.words_typed", "n" to io.github.sirruf.ember.backup.Phrase.split(k.text).size) + (if (k.refused) " · " + t("bk.typo") else "")
                k.kind == KeyField.Pin -> listOfNotNull(k.info, t("keyboard.digits", "n" to n, "maxlength" to k.maxLength)).joinToString("  ")
                else -> listOfNotNull(k.info, t("keyboard.characters", "n" to n) + if (n >= k.minLength) " · ✓" else t("keyboard.or_more", "minlength" to k.minLength)).joinToString("  ")
            }
            OsText(line, OsType.Small, Modifier.offset(18.dp, 112.dp).width(324.dp), color = Os.Ash)
        }
        val goWord = k.go.substringBefore(" ⏎")
        val hint = when {
            k.password -> t("keyboard.wheel_cursor_hold_show", "goword" to goWord)
            k.kind == KeyField.Phrase && sugs.isNotEmpty() -> t("keyboard.wheel_word_press_insert_2")
            k.code -> t("keyboard.wheel_cursor_press", "goword" to goWord)
            k.kind == KeyField.Mesh -> k.text.toByteArray().size.let { b -> (if (b > 200) t("keyboard.200_b_shorten", "b" to b) else "$b / 200 B · ") } +
                if (sugs.isNotEmpty()) t("keyboard.wheel_word_press_insert") else t("keyboard.press_hold_dictate", "goword" to goWord)
            sugs.isNotEmpty() -> t("keyboard.wheel_word_press_insert_2")
            else -> t("keyboard.wheel_cursor_press_hold", "goword" to goWord)
        }
        OsText((hint + t("keyboard.2_00a0_00a0close")).uppercase(), OsType.Hint.copy(fontSize = 11.sp, letterSpacing = .04.em), Modifier.offset(18.dp, 182.dp).width(324.dp), lines = 2, align = TextAlign.End, color = Os.Ash)
        // Three suggested words; the wheel's pick in SIGNAL. Without words: the cursor position on a password, else a dash.
        Row(Modifier.offset(4.dp, 216.dp).width(352.dp).height(34.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val chip = OsType.Button.copy(fontSize = 14.sp, letterSpacing = 0.sp)
            if (sugs.isEmpty()) {
                val label = if (k.password || k.code) "◂ ${k.cursor} / ${k.text.length} ▸" else "—"
                Box(Modifier.weight(1f).height(34.dp).border(1.dp, Os.Ember), Alignment.Center) { OsText(label, chip.copy(fontWeight = FontWeight.Normal), color = Os.Ash2) }
            } else sugs.forEachIndexed { i, w ->
                val sel = i == k.sug.coerceIn(0, sugs.size - 1)
                Box(Modifier.weight(1f).height(34.dp).let { if (sel) it.background(Os.Signal) else it.border(1.dp, Os.Ember) }.osTap { k.accept(w) }
                    .padding(horizontal = 6.dp), Alignment.Center) { OsText(w, chip, color = if (sel) Os.Void else Os.Bone2) }
            }
        }
        val boxes = remember(k.layout) { keyBoxes(k.layout) }
        boxes.forEach { b -> Key(k, b) }
        // The pressed letter, large, above its key.
        boxes.firstOrNull { it.id == k.pressed && it.id.length == 1 }?.let { b ->
            val w = b.w + 18; val left = (b.x - 9).coerceIn(2f, 358f - w)
            val label = k.alt ?: if (k.shift || k.kind == KeyField.Code) b.id.uppercase() else b.id
            Box(Modifier.offset(left.dp, (b.y - 60).dp).size(w.dp, 56.dp).background(Os.Void, ChamferShape(8.dp)).border(1.dp, Os.Signal, ChamferShape(8.dp)), Alignment.Center) {
                OsText(label, TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp), color = Os.Signal)
            }
        }
    }
}

@Composable
private fun Field(k: KeySession) {
    val single = k.password || k.code
    val shown = if (k.password && !k.show && k.text.isNotEmpty()) "•".repeat(k.text.length - 1) + k.text.last() else k.text
    val style = if (single) OsType.Data.copy(fontSize = 20.sp, lineHeight = 28.sp, letterSpacing = .12.em) else OsType.Data.copy(fontSize = 17.sp, lineHeight = 24.sp)
    val cursorAlpha = blink()
    val text = buildAnnotatedString {
        if (shown.isEmpty()) {
            withStyle(SpanStyle(color = Os.Signal.copy(alpha = cursorAlpha))) { append("█") }
            withStyle(SpanStyle(color = Os.Ash2)) { append(k.placeholder) }
        } else {
            withStyle(SpanStyle(color = Os.Bone)) { append(shown.substring(0, k.cursor)) }
            withStyle(SpanStyle(color = Os.Signal.copy(alpha = cursorAlpha))) { append("█") }
            withStyle(SpanStyle(color = Os.Bone)) { append(shown.substring(k.cursor)) }
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(k.text, k.cursor, scroll.maxValue) {
        // Keep the cursor in view: a long text shows its end, a short one its start.
        scroll.scrollTo(if (k.cursor >= k.text.length - 2) scroll.maxValue else (scroll.maxValue * k.cursor / k.text.length.coerceAtLeast(1)))
    }
    Box(Modifier.offset(18.dp, 52.dp).width(324.dp).height(if (single) 50.dp else 104.dp).border(1.dp, Os.Signal).padding(horizontal = 12.dp, vertical = 10.dp)) {
        if (single) OsText(text, style, Modifier.horizontalScroll(scroll))
        else OsText(text, style, Modifier.verticalScroll(scroll), lines = 40)
    }
}

/** One key: a tap types; a long press gives the other letter (е → ё, ь → ъ); ⌫ held keeps erasing. */
@Composable
private fun Key(k: KeySession, b: KeyBox) {
    val letter = b.id.length == 1
    val down = k.pressed == b.id
    val shiftOn = b.id == "shift" && k.shift
    val (bg, fg, border) = when {
        b.id == "enter" -> Triple(Os.Signal, Os.Void, Os.Signal)
        down -> Triple(Os.Signal, Os.Void, Os.Signal)
        letter -> Triple(Color(0xFF140E0B), Os.Bone, Os.Ember)
        b.id == "shift" && k.caps -> Triple(Os.Signal, Os.Void, Os.Signal)
        shiftOn -> Triple(Color(0xFF0C0907), Os.Signal, Os.Signal)
        b.id == "space" -> Triple(Color(0xFF0C0907), Os.Ash2, Os.Ember)
        else -> Triple(Color(0xFF0C0907), Os.Ash, Os.Ember)
    }
    val label = when (b.id) {
        "shift" -> "⇧"; "bksp" -> "⌫"
        "sym" -> if (k.layout == "sym") t("keyboard.abc") else "?123"
        "lang" -> "⇄ " + if (k.base == "ru") latin.uppercase() else "RU"
        "space" -> when (k.layout) { "ru" -> "русский"; "en" -> if (latin == "es") "español" else "english"; else -> "" }
        "enter" -> k.go
        else -> if (k.shift || k.kind == KeyField.Code) b.id.uppercase() else b.id
    }
    val style = when {
        b.id == "enter" -> TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, letterSpacing = .08.em)
        letter -> TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
        b.id == "shift" || b.id == "bksp" -> TextStyle(fontFamily = Os.Mono, fontSize = 20.sp)
        b.id == "space" -> TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.Normal, fontSize = 13.sp, letterSpacing = .06.em)
        else -> TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = .06.em)
    }
    val shape = ChamferShape(6.dp)
    Box(
        Modifier.offset(b.x.dp, b.y.dp).size(b.w.dp, 50.dp).background(bg, shape).border(1.dp, border, shape)
            .pointerInput(b.id, k) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    k.pressed = b.id
                    val up = withTimeoutOrNull(if (b.id == "bksp") 400 else 450) { waitForUpOrCancellation() }
                    if (up != null) { k.pressed = null; k.key(b.id); return@awaitEachGesture }
                    val alt = Alt[b.id] ?: if (I18n.lang == UiLang.Es && !k.password && !k.code) AltEs[b.id] else null
                    when {
                        b.id == "bksp" -> do k.backspace() while (withTimeoutOrNull(70) { waitForUpOrCancellation() } == null && k.text.isNotEmpty())
                        alt != null -> { k.alt = if (k.shift) alt.uppercase() else alt; waitForUpOrCancellation(); k.type(alt) }
                        else -> { waitForUpOrCancellation(); k.key(b.id) }
                    }
                    k.pressed = null; k.alt = null
                }
            }.alpha(if (b.id == "enter" && !k.ready) .45f else 1f),
        Alignment.Center,
    ) { OsText(label, style, color = fg) }
}
