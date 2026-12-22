package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.backup.Backup
import io.github.sirruf.ember.backup.BackupState
import io.github.sirruf.ember.backup.Phrase
import io.github.sirruf.ember.backup.Setup
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private fun at(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale(I18n.lang.code)).format(Date(ms))
private fun size(b: Long): String = if (b < 1024 * 1024) t("bk.kb", "n" to (b + 1023) / 1024) else t("bk.mb", "n" to b / (1024 * 1024))

fun backupLine(s: BackupState): String = when {
    s.percent != null -> "${s.percent}%"
    !s.on -> t("set.v.off")
    s.lastAt == 0L -> "…"
    else -> DateFormat.getDateInstance(DateFormat.SHORT, Locale(I18n.lang.code)).format(Date(s.lastAt))
}

/** Settings → Backup: the 12 words once, a check that they are written down, then the copy by itself; or a copy brought back. */
@Composable
fun backupItems(): List<MenuItem> {
    val s = Backup.state.collectAsState().value
    DisposableEffect(Unit) { onDispose { Backup.leave() } }
    val error = s.error?.let { MenuItem.Note(it, accent = true) }
    if (s.percent != null) return listOfNotNull(MenuItem.Info(t(if (s.restoring) "bk.restoring" else "bk.copying"), "${s.percent}%"), MenuItem.Note(t("bk.busy_note")))
    return when (val step = s.setup) {
        is Setup.Words -> listOfNotNull(
            error, MenuItem.Custom("words") { WordGrid(step.words) },
            MenuItem.Action(t("bk.written"), "›", id = "bk:written") { Backup.written() },
            MenuItem.Note(t("bk.words_note")),
        )
        is Setup.Quiz -> listOf(MenuItem.Section(t("bk.which", "n" to step.at + 1))) +
            step.options.map { w -> MenuItem.Action(w, id = "bk:$w", content = true) { Backup.answer(w) } }
        is Setup.Found -> listOfNotNull(
            MenuItem.Info(t("bk.copy_of"), at(step.at)),
            MenuItem.Info(t("bk.inside"), t("bk.counts", "notes" to step.notes, "recs" to step.recordings, "photos" to step.photos)),
            error, MenuItem.Action(t("bk.restore"), "›", id = "bk:do", confirm = t("bk.restore_ask")) { Backup.restore() },
            MenuItem.Note(t("bk.found_note"), accent = true),
        )
        null -> if (s.on) listOfNotNull(
            MenuItem.Info(t("bk.last"), if (s.lastAt == 0L) "—" else at(s.lastAt)),
            MenuItem.Info(t("bk.size"), if (s.bytes == 0L) "—" else size(s.bytes)),
            error ?: MenuItem.Note(t("bk.late"), accent = true).takeIf { s.lastAt > 0 && System.currentTimeMillis() - s.lastAt > Backup.LATE_MS },
            MenuItem.Action(t("bk.now"), "›", id = "bk:now") { Backup.now() },
            MenuItem.Action(t("bk.off"), "›", id = "bk:off", confirm = t("bk.off_ask")) { Backup.off(erase = false) },
            MenuItem.Action(t("bk.erase"), "›", id = "bk:erase", confirm = t("bk.erase_ask")) { Backup.off(erase = true) },
            MenuItem.Note(t("bk.on_note")),
        ) else listOfNotNull(
            MenuItem.Action(t("bk.turn_on"), "›", id = "bk:on") { Backup.begin() },
            MenuItem.Action(t("bk.from_copy"), "⌨", id = "bk:from") { askPhrase() },
            error, MenuItem.Note(t("bk.off_note")),
        )
    }
}

private fun askPhrase() = Keys.open(KeySession(KeyField.Phrase, t("bk.phrase"), t("bk.phrase_sub"), "word word word …", t("bk.find"),
    maxLength = 160, onDone = { Backup.find(it) }))

@Composable
private fun WordGrid(words: List<String>) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    val half = Phrase.WORDS / 2
    for (c in 0..1) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (i in c * half until (c + 1) * half) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsText("${i + 1}", OsType.Data, Modifier.width(22.dp), color = Os.Ash)
            OsText(words[i], OsType.Data, color = Os.Bone)
        }
    }
}
