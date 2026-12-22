package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.tools.Alarm
import io.github.sirruf.ember.tools.Alarms
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm")

/** «сегодня», «завтра» or the date. */
internal fun dayLabel(at: Long, today: LocalDate = LocalDate.now()): String {
    val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (d) {
        today -> t("common.today")
        today.plusDays(1) -> t("common.tomorrow")
        else -> d.format(DateTimeFormatter.ofPattern(t("date.day"), I18n.lang.locale))
    }
}

/**
 * Alarms, timers and reminders (canvas view «alarms»), soonest first: the next one big on top, then «+ Будильник» and
 * the rows. On an alarm the press switches it on or off; under the selected one «Изменить · удалить ›» opens its menu
 * (time by the wheel, repeat, delete with a second press). A timer or a reminder opens its menu by the press.
 * [item]: the open one («a:<id>», always as its menu), [editing]/[nudge]: its time under the wheel.
 */
@Composable
fun AlarmListScreen(wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, item: String? = null, editing: Boolean = false,
                    nudge: Int = 0, onOpen: (String, Boolean) -> Unit = { _, _ -> }, onEdit: (Boolean) -> Unit = {}, onClose: () -> Unit = {}) = OsScale {
    val ctx = LocalContext.current
    val changed by Alarms.changed.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
    val list = remember(changed, now) { Alarms.list(ctx).filter { it.at > now - 60_000 || !it.enabled || it.repeat != io.github.sirruf.ember.tools.Repeat.Once } }
    val open = item?.removePrefix("a:")?.toIntOrNull()?.let { id -> list.firstOrNull { it.id == id } }
    if (item != null) {
        if (open == null) { LaunchedEffect(item) { onClose() }; return@OsScale }
        AlarmMenu(open, wheelIndex, editing, nudge, flash, onEdit, onClose)
        return@OsScale
    }
    val host = LocalPage.current
    val selId = host?.selected
    val ids = buildList {
        add("new")
        list.forEach { a -> add("a:${a.id}"); if (a.alarm && (selId == "a:${a.id}" || selId == "e:${a.id}")) add("e:${a.id}") }
    }
    val actions = buildMap<String, () -> Unit> {
        put("new") {
            // A new alarm at the next whole hour, on; its time goes under the wheel at once.
            val at = java.time.ZonedDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
            val a = Alarms.add(ctx, at, "", timer = false)
            onOpen("a:${a.id}", true)
        }
        list.forEach { a ->
            put("a:${a.id}") { if (a.alarm) Alarms.update(ctx, a.id) { it.copy(enabled = !it.enabled) } else onOpen("a:${a.id}", false) }
            put("e:${a.id}") { onOpen("a:${a.id}", false) }
        }
    }
    PageRows(ids, actions, focus = list.firstOrNull()?.let { "a:${it.id}" } ?: "new")
    if (host == null) LaunchedEffect(ids.size) { onRows(ids.size) }
    val sel = if (LocalHeaderFocus.current) -1 else wheelIndex.coerceIn(0, ids.size - 1)
    val state = rememberLazyListState()
    LaunchedEffect(sel) { if (sel >= 0) state.animateScrollToItem((sel - 1).coerceAtLeast(0)) }
    val selKey = ids.getOrNull(sel)
    val hint = when {
        selKey == "new" -> t("alarms.hint.new")
        selKey?.startsWith("e:") == true -> t("alarms.hint.edit")
        list.firstOrNull { "a:${it.id}" == selKey }?.alarm == true -> t("alarms.hint.toggle")
        else -> t("alarms.hint.open")
    }
    OsScreen(t("alarms.title"), "// ${list.count { it.enabled }}", hint, flash) {
        val next = list.firstOrNull { it.enabled && it.at > now }
        if (next != null) {
            // The next one: big Handjet time, how soon in SIGNAL; a dim line under it.
            Row(
                Modifier.fillMaxWidth().drawBehind {
                    drawLine(Os.Ember, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                }.padding(bottom = 8.dp),
                verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OsText(time(next), OsType.Digits)
                OsText(buildAnnotatedString {
                    append(t("alarm.next")); append('\n')
                    withStyle(SpanStyle(color = Os.Signal)) { append(inLabel(next.at - now).uppercase()) }
                }, OsType.Small.copy(lineHeight = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = Os.Ash, lines = 2, align = TextAlign.End)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(ids, key = { _, k -> k }) { i, k ->
                when {
                    k == "new" -> OsRow(t("alarms.new"), selected = i == sel, caption = t("alarms.new.caption"), value = "+") { actions[k]?.invoke() }
                    k.startsWith("e:") -> OsRow(t("alarms.edit"), selected = i == sel, value = "›",
                        padding = androidx.compose.foundation.layout.PaddingValues(start = 28.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)) { actions[k]?.invoke() }
                    else -> list.firstOrNull { "a:${it.id}" == k }?.let { a ->
                        OsRow(label(a), selected = i == sel, caption = kind(a) + " · " + (if (a.alarm) repeatLabel(a) else dayLabel(a.at).uppercase()),
                            value = time(a) + if (a.alarm) (if (a.enabled) "  ●" else "  ○") else "") { actions[k]?.invoke() }
                    }
                }
            }
        }
        if (list.isEmpty()) OsText(t("alarms.empty"), OsType.Body, Modifier.padding(top = 6.dp), color = Os.Ash, lines = 4)
    }
}

/** One alarm's menu: on/off, the time under the wheel, the repeat, delete (a second press). */
@Composable
private fun AlarmMenu(a: Alarm, wheelIndex: Int, editing: Boolean, nudge: Int, flash: String?, onEdit: (Boolean) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    // The time moves 5 minutes a click while it is under the wheel.
    var seen by remember(a.id) { mutableStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - seen; seen = nudge
        if (d != 0 && editing) Alarms.update(ctx, a.id) { it.copy(at = io.github.sirruf.ember.tools.nextRing(it.at + d * 300_000L, it.repeat, System.currentTimeMillis())) }
    }
    val items = buildList {
        // The header is «‹ back», as on every page.
        if (a.alarm) {
            add(MenuItem.Action(t("alarms.time"), if (editing && LocalPage.current?.selected == "time") "◂ ${time(a)} ▸" else time(a), id = "time") { onEdit(true) })
            add(MenuItem.Action(t("alarms.on"), if (a.enabled) t("on") else t("off"), id = "on") { Alarms.update(ctx, a.id) { it.copy(enabled = !it.enabled) } })
            add(MenuItem.Action(t("alarms.repeat"), repeatLabel(a).lowercase(), id = "repeat") {
                Alarms.update(ctx, a.id) { it.copy(repeat = io.github.sirruf.ember.tools.Repeat.entries[(it.repeat.ordinal + 1) % 3]) }
            })
        }
        add(MenuItem.Action(if (a.alarm) t("alarms.delete") else if (a.timer) t("alarms.cancelTimer") else t("alarms.cancelReminder"), "✕", id = "delete",
            confirm = t("delete.ask")) { Alarms.cancel(ctx) { it.id == a.id }; onClose() })
    }
    val hint = if (editing) t("alarms.hint.time") else t("menu.hint")
    OsScreen(label(a), "// " + kind(a).lowercase() + " · " + time(a), hint, flash) {
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
            OsText(time(a), OsType.Digits, color = if (a.enabled) Os.Bone else Os.Ash2)
            OsText(if (!a.enabled) t("off").uppercase() else inLabel(a.at - System.currentTimeMillis()).uppercase(), OsType.Small, color = if (a.enabled) Os.Signal else Os.Ash)
        }
        ActionMenu(items, wheelIndex)
    }
}

private fun label(a: Alarm) = a.label.ifBlank { if (a.timer) t("alarm.timer") else if (a.reminder) t("alarm.reminder") else t("alarm.wake_up") }
private fun kind(a: Alarm) = when { a.timer -> t("common.timer"); a.reminder -> t("alarm.reminder_2"); else -> t("alarm.alarm") }
private fun repeatLabel(a: Alarm) = when (a.repeat) {
    io.github.sirruf.ember.tools.Repeat.Once -> t("repeat.once"); io.github.sirruf.ember.tools.Repeat.Daily -> t("repeat.daily"); io.github.sirruf.ember.tools.Repeat.Weekdays -> t("repeat.weekdays")
}

private fun time(a: Alarm): String = Instant.ofEpochMilli(a.at).atZone(ZoneId.systemDefault()).format(hm)
