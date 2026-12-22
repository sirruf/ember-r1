package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.qr.QrAction
import io.github.sirruf.ember.qr.QrHistory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** ССЫЛКА / ТЕКСТ / КОД … for a code. */
internal fun qrKind(a: QrAction): String = when (a.kind) {
    "wifi" -> t("qr.kind.wifi"); "mesh" -> t("qr.kind.mesh"); "pair" -> t("qr.kind.pair"); "place" -> t("qr.kind.place")
    "contact" -> t("qr.kind.contact"); "event" -> t("qr.kind.event"); "link" -> t("qr.kind.link"); "code" -> t("qr.kind.code")
    else -> t("qr.kind.text")
}

/**
 * The codes the camera read, newest first (from «Фото» → «QR-коды»): the press opens «Что в QR».
 */
@Composable
fun QrListScreen(wheelIndex: Int, flash: String?, onOpen: (String) -> Unit) = OsScale {
    val ctx = LocalContext.current
    val scans = QrHistory.flow(ctx).collectAsState().value.orEmpty()
    val ids = scans.map { "qr:" + it.raw.hashCode() + ":" + it.at }
    PageRows(ids, scans.indices.associate { i -> ids[i] to { onOpen(scans[i].raw) } }, focus = ids.firstOrNull())
    val sel = if (LocalHeaderFocus.current) -1 else wheelIndex.coerceIn(0, (scans.size - 1).coerceAtLeast(0))
    val state = rememberLazyListState()
    LaunchedEffect(sel) { if (sel >= 0 && scans.isNotEmpty()) state.animateScrollToItem((sel - 1).coerceAtLeast(0)) }
    val day = DateTimeFormatter.ofPattern("d MMM HH:mm", I18n.lang.locale)
    OsScreen(t("qr.list.title"), "// ${scans.size}", t("notes.hint.open"), flash) {
        if (scans.isEmpty()) OsText(t("qr.list.empty"), OsType.Body, Modifier.padding(top = 14.dp), color = Os.Ash, lines = 4)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(scans, key = { i, _ -> ids[i] }) { i, sc ->
                val a = QrAction.of(sc.raw)
                OsRow(sc.raw.replace('\n', ' ').take(80), selected = i == sel, value = "›", content = true,
                    caption = qrKind(a) + " · " + Instant.ofEpochMilli(sc.at).atZone(ZoneId.systemDefault()).format(day).uppercase()) { onOpen(sc.raw) }
            }
        }
    }
}

/**
 * «Что в QR»: what kind it is, the whole text (the wheel reads; a link shows its domain big). Nothing opens or goes
 * out by itself: the press opens the menu «Спросить ассистента · В заметки».
 */
@Composable
fun QrViewScreen(raw: String, menu: Boolean, wheelIndex: Int, nudge: Int, flash: String?, onAsk: (String) -> Unit, onNote: (String) -> Unit) = OsScale {
    val a = androidx.compose.runtime.remember(raw) { QrAction.of(raw) }
    val state = rememberLazyListState()
    TextScroll(state, nudge)
    OsScreen(t("qr.view.title"), "// " + qrKind(a).lowercase(), t(if (menu) "menu.hint" else "view.hint"), flash) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (a is QrAction.Link) item {
                OsText(a.raw.substringAfter("://").substringBefore('/').removePrefix("www."), OsType.Title, color = Os.Signal, lines = 2)
            }
            item { OsText(raw, TextSize.of(OsType.Body).copy(fontFamily = OsType.Data.fontFamily), color = Os.Bone, lines = 400) }
        }
        if (menu) ActionMenu(listOf(
            MenuItem.Action(t("qr.ask"), "›", id = "ask") { onAsk(raw) },
            MenuItem.Action(t("qr.toNotes"), "+", id = "note") { onNote(raw) },
        ), wheelIndex)
    }
}
