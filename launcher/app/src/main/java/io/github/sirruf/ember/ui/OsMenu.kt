package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** One line of a settings page. Only [Action]s take the wheel; the rest are read. */
sealed interface MenuItem {
    /** A fact: `LABEL ........ value`. */
    data class Info(val label: String, val value: String) : MenuItem
    /**
     * Something the button does. [value] on the right; [caption] above the label. [id] keeps the selection on it when
     * the list changes (the label by default). [confirm]: a dangerous action — the first press asks this question on
     * the row («Забыть сервер?»), the second within 4 s runs it; the wheel, back or anything else drops it.
     */
    data class Action(val label: String, val value: String? = null, val caption: String? = null, val id: String? = null,
                      val confirm: String? = null, val content: Boolean = false, val onPress: () -> Unit) : MenuItem {
        val key: String get() = id ?: label
    }
    /** `// SECTION`. */
    data class Section(val title: String) : MenuItem
    /** A paragraph of explanation; [accent] in SIGNAL (a warning, a question to confirm). */
    data class Note(val text: String, val accent: Boolean = false) : MenuItem
    /** Anything else (a camera box, a text field): drawn as is, not selectable. */
    data class Custom(val key: String, val content: @Composable () -> Unit) : MenuItem
}

/**
 * A settings page body: the wheel walks over the [MenuItem.Action]s, the button runs the selected one ([press]
 * counts presses from the reducer), a tap runs it too. The list follows the wheel. Reports the number of actions
 * through [onRows] so the reducer clamps the wheel.
 */
@Composable
fun OsMenu(items: List<MenuItem>, wheelIndex: Int, press: Int, onRows: (Int) -> Unit, modifier: Modifier = Modifier, focus: String? = null) {
    val actions = items.indices.filter { items[it] is MenuItem.Action }
    val host = LocalPage.current
    val acts = actions.map { items[it] as MenuItem.Action }
    LaunchedEffect(actions.size) { onRows(actions.size) }
    if (host != null) {
        // The reducer knows the rows by id: it keeps the selection on its row and runs the one the press was on.
        val ids = acts.map { it.key }
        PageRows(ids, acts.associate { it.key to it.onPress }, acts.filter { it.confirm != null }.map { it.key }.toSet(), focus)
    }
    val header = LocalHeaderFocus.current
    val selected = if (header) null else actions.getOrNull(wheelIndex.coerceIn(0, (actions.size - 1).coerceAtLeast(0)))
    val current by rememberUpdatedState(selected?.let { items[it] as MenuItem.Action })
    var handled by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) { if (press != handled) { handled = press; if (host == null) current?.onPress?.invoke() } }
    val list = rememberLazyListState()
    LaunchedEffect(selected) { selected?.let { list.animateScrollToItem((it - 2).coerceAtLeast(0)) } }
    LazyColumn(modifier.fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(items, key = { i, it -> (it as? MenuItem.Custom)?.key ?: i }) { i, it ->
            when (it) {
                is MenuItem.Action -> {
                    val asking = it.confirm != null && host?.confirm == it.key
                    // A touch asks the same second press as the button (a tap on the asking row runs it).
                    OsRow(if (asking) it.confirm!! else it.label, selected = i == selected, caption = if (asking) t("confirm.again") else it.caption,
                        value = if (asking) "?" else it.value, content = it.content && !asking, onClick = if (it.confirm == null) it.onPress else ({ host?.tap?.invoke(it.key) ?: it.onPress() }))
                }
                is MenuItem.Info -> InfoLine(it.label, it.value)
                is MenuItem.Section -> OsText("// " + it.title.uppercase(), OsType.Small.copy(letterSpacing = .08.em), Modifier.padding(top = 8.dp), color = Os.Ash)
                is MenuItem.Note -> OsText(it.text, OsType.Small.copy(lineHeight = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    Modifier.padding(vertical = 2.dp), color = if (it.accent) Os.Signal else Os.Ash, lines = 8)
                is MenuItem.Custom -> it.content()
            }
        }
    }
}

/** `Label            value` on a dim line: a fact, not a control. */
@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().drawBehind {
            drawLine(Os.Ember, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        }.padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        OsText(label, OsType.Data, Modifier.weight(1f), color = Os.Ash)
        OsText(value, OsType.Data, color = Os.Bone)
    }
}
