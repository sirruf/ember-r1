package io.github.sirruf.ember.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.recorder.RecLive
import io.github.sirruf.ember.recorder.RecStatus
import io.github.sirruf.ember.recorder.Recording
import io.github.sirruf.ember.recorder.Recordings
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Dictaphone (canvas view «recorder»). The list: «● Новая запись» on top, then the recordings with where their
 * transcription is. Recording: the time big, the level, the button stops. A finished one opens: title, summary,
 * to-dos and the whole text, read with the wheel; the press opens its menu at the bottom («Удалить» with a second press).
 * Hold is the voice, as everywhere.
 */
@Composable
fun RecorderScreen(
    live: RecLive?, list: List<Recording>, open: Long?, wheelIndex: Int, press: Int, nudge: Int, deleting: Boolean, flash: String?,
    onRows: (Int) -> Unit, onStart: () -> Unit, onStop: () -> Unit, onOpen: (Long?) -> Unit, onRetry: (Long) -> Unit, onDelete: (Long) -> Unit,
    onDeleting: (Boolean) -> Unit, menu: Boolean = false,
) = OsScale {
    if (live != null) { Live(live, press, flash, onStop); return@OsScale }
    list.firstOrNull { it.id == open }?.let { r ->
        Transcript(r, nudge, flash, menu, wheelIndex) { onDelete(r.id); onOpen(null) }
        return@OsScale
    }

    val plans by io.github.sirruf.ember.recorder.RecPlans.list.collectAsState()
    val sel = if (LocalHeaderFocus.current) -1 else wheelIndex.coerceIn(0, list.size)
    fun act(i: Int) {
        if (i == 0) { onStart(); return }
        val r = list.getOrNull(i - 1) ?: return
        when (r.status) {
            RecStatus.Done -> onOpen(r.id)
            RecStatus.Failed, RecStatus.Recorded -> onRetry(r.id)
            else -> Unit
        }
    }
    PageRows(listOf("new") + list.map { "rec:${it.id}" }, buildMap { put("new") { act(0) }; list.forEachIndexed { i, r -> put("rec:${r.id}") { act(i + 1) } } })
    if (LocalPage.current == null) LaunchedEffect(list.size) { onRows(list.size + 1) }
    val state = rememberLazyListState()
    LaunchedEffect(sel) { state.animateScrollToItem((sel - 1).coerceAtLeast(0)) }

    val hint = if (sel == 0) t("recorder.press_record_hold_ask") else t("notes.hint.open")
    OsScreen(t("recorder.recorder"), "// ${list.size}", hint, flash) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                OsRow(t("recorder.new_recording"), selected = sel == 0,
                    caption = t("recorder.the_server_transcribes_summary")) { onStart() }
            }
            // Broadcasts to record by the clock (set by the assistant): read here, cancelled by voice.
            items(plans, key = { "plan" + it.id }) { p ->
                val t = Instant.ofEpochMilli(p.at).atZone(ZoneId.systemDefault())
                OsText(t("recorder.will_record") + dayLabel(p.at).uppercase() + " " + t.format(hm) + " · " + p.station.name.uppercase() +
                    " · " + t("recorder.min", "minutes" to p.minutes), OsType.Small, Modifier.padding(horizontal = 4.dp, vertical = 2.dp), color = Os.Signal, lines = 2)
            }
            itemsIndexed(list, key = { _, r -> r.id }) { i, r ->
                val at = dayLabel(r.id).uppercase() + " " + Instant.ofEpochMilli(r.id).atZone(ZoneId.systemDefault()).format(hm)
                val status = when (r.status) {
                    RecStatus.Recorded -> t("recorder.waiting")
                    RecStatus.Transcribing -> t("recorder.transcribing", "done" to r.done, "total" to r.total)
                    RecStatus.Summarizing -> t("recorder.summary")
                    RecStatus.Done -> t("recorder.done")
                    RecStatus.Failed -> t("recorder.failed_press_to_retry")
                }
                val caption = "$status · $at · ${mmss(r.ms)}" + (if (r.source.isNotBlank()) " · " + r.source.uppercase() else "")
                OsRow(r.title.ifBlank { r.source.ifBlank { t("recorder.recording") } + " " + mmss(r.ms) }, selected = sel == i + 1, caption = caption,
                    value = if (r.status == RecStatus.Done) "›" else null) { act(i + 1) }
            }
        }
    }
}

@Composable
private fun Live(l: RecLive, press: Int, flash: String?, onStop: () -> Unit) {
    // The only row while it records: the press stops it.
    PageRows(listOf("stop"), mapOf("stop" to onStop))
    val hosted = LocalPage.current != null
    var handled by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) { if (press != handled) { handled = press; if (!hosted) onStop() } }
    var blink by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { while (true) { delay(600); blink = !blink } }
    OsScreen(t("recorder.recorder"), t("recorder.recording_2"),
        t("recorder.press_stop_you_may"), flash) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                OsText(if (blink) "● REC" else "  REC", OsType.Title.copy(fontSize = 22.sp), color = Os.Signal)
                OsText(mmss(l.ms), OsType.Clock.copy(fontSize = 84.sp, lineHeight = 80.sp), color = Os.Bone, align = TextAlign.Center)
                OsMeter((l.level * 10).toInt().coerceIn(0, 10), cells = 10, cellHeight = 16.dp)
            }
        }
    }
}

/** The whole recording: title, summary, to-dos, then the text; the wheel scrolls by a third of the screen. */
@Composable
private fun Transcript(r: Recording, nudge: Int, flash: String?, menu: Boolean, wheelIndex: Int, onDelete: () -> Unit) {
    val state = rememberLazyListState()
    TextScroll(state, nudge)
    val paras = remember(r.id, r.parts.size) { r.parts.filter { it.isNotBlank() } }
    OsScreen(r.title.ifBlank { t("recorder.recording") }, "// " + mmss(r.ms), t(if (menu) "menu.hint" else "view.hint"), flash) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (r.summary.isNotBlank()) item {
                Column {
                    OsText(t("recorder.summary_2"), OsType.Small, color = Os.Signal)
                    OsText(r.summary, TextSize.of(OsType.Body), color = Os.Bone, lines = 60)
                }
            }
            if (r.todo.isNotEmpty()) item {
                Column {
                    OsText(t("recorder.to_do"), OsType.Small, color = Os.Signal)
                    r.todo.forEach { OsText("• $it", TextSize.of(OsType.Body), color = Os.Bone, lines = 10) }
                }
            }
            item { OsText(t("recorder.text"), OsType.Small, color = Os.Signal, modifier = Modifier.padding(top = 4.dp)) }
            itemsIndexed(paras) { _, p -> OsText(p, TextSize.of(OsType.Body), color = Os.Bone2, lines = 100) }
        }
        // Delete takes a second press; the text and the audio both go.
        if (menu) ActionMenu(listOf(MenuItem.Action(t("rec.delete"), "✕", caption = t("rec.delete.caption"), id = "delete", confirm = t("delete.ask"), onPress = onDelete)), wheelIndex)
    }
}
