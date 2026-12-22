package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.animateScrollBy
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.tools.Note
import io.github.sirruf.ember.tools.Notes
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Notes (canvas view «notes»), newest first: `СЕГОДНЯ 14:20` over the text. Hold the button to dictate one (the
 * recording view, «// ЗАМЕТКА»), or type below. The wheel picks a note, the press opens it whole: there the wheel
 * reads (up — the text goes up) and the press opens its menu at the bottom («Удалить» with a second press).
 */
@Composable
fun NotesScreen(listen: ListenPhase?, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit,
                item: String? = null, menu: Boolean = false, nudge: Int = 0, onOpen: (String) -> Unit = {}, onClose: () -> Unit = {}) = OsScale {
    val ctx = LocalContext.current
    val notes by Notes.flow(ctx).collectAsState()
    val rows = notes.orEmpty()
    if (listen != null) {
        ListenView(listen, t("notes.note"), flash, release = t("notes.save"))
        return@OsScale
    }
    val open = item?.removePrefix("note:")?.toIntOrNull()?.let { id -> rows.firstOrNull { it.id == id } }
    if (item != null && notes != null && open == null) { LaunchedEffect(item) { onClose() }; return@OsScale }
    if (open != null) { NoteView(open, wheelIndex, menu, nudge, flash, onClose); return@OsScale }

    val ids = rows.map { "note:${it.id}" }
    PageRows(ids, rows.associate { n -> "note:${n.id}" to { onOpen("note:${n.id}") } })
    if (LocalPage.current == null) LaunchedEffect(rows.size) { onRows(rows.size) }
    val sel = if (LocalHeaderFocus.current) -1 else wheelIndex.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    val state = rememberLazyListState()
    LaunchedEffect(sel) { if (rows.isNotEmpty() && sel >= 0) state.animateScrollToItem((sel - 1).coerceAtLeast(0)) }

    val hint = if (rows.isEmpty()) t("notes.hold_dictate") else t("notes.hint")
    OsScreen(t("notes.notes"), "// ${rows.size}", hint, flash) {
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                OsText(t("notes.no_notes_hold_the"),
                    OsType.Body, Modifier.padding(top = 14.dp), color = Os.Ash, lines = 4)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(rows, key = { _, n -> n.id }) { i, n ->
                    OsRow(n.text, selected = i == sel, caption = stamp(n), value = "›", content = true) { onOpen("note:${n.id}") }
                }
            }
        }
        OsField(t("notes.new_note"), "+", { t -> Notes.add(ctx, t) != null }, maxLength = Notes.MAX_LEN, field = KeyField.Note,
            title = t("notes.note_2"), sub = t("notes.new"), go = t("notes.save_2"))
    }
}

private fun stamp(n: Note) = dayLabel(n.at).uppercase() + " " + Instant.ofEpochMilli(n.at).atZone(ZoneId.systemDefault()).format(hm)

/** One note, whole: the wheel reads it; the press opens its menu. */
@Composable
private fun NoteView(n: Note, wheelIndex: Int, menu: Boolean, nudge: Int, flash: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val state = rememberLazyListState()
    TextScroll(state, nudge)
    OsScreen(t("notes.note_2"), "// " + stamp(n).lowercase(), t(if (menu) "menu.hint" else "view.hint"), flash) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state) {
            item { OsText(n.text, TextSize.of(OsType.Body).copy(fontFamily = OsType.Data.fontFamily), color = Os.Bone, lines = 400) }
        }
        if (menu) ActionMenu(listOf(MenuItem.Action(t("notes.delete"), "✕", id = "delete", confirm = t("delete.ask")) { Notes.delete(ctx, n.id); onClose() }), wheelIndex)
    }
}

/** A text read with the wheel: up moves the text up (on to what follows), a third of the screen a click. */
@Composable
internal fun TextScroll(state: androidx.compose.foundation.lazy.LazyListState, nudge: Int) {
    var seen by remember { mutableStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - seen
        seen = nudge
        if (d != 0) state.animateScrollBy(d * 140f)
    }
}
