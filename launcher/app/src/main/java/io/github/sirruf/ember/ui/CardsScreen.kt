package io.github.sirruf.ember.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.accessory.AirError
import io.github.sirruf.ember.accessory.AirPhase
import io.github.sirruf.ember.accessory.CardRead
import io.github.sirruf.ember.accessory.CardState
import io.github.sirruf.ember.accessory.Cards
import kotlinx.coroutines.delay

/**
 * Flipper → «Карты»: the Flipper reads a card held to its back — NFC or 125 kHz — and the R1 shows its kind and
 * number. A read can be kept under a name («Пропуск офис»); kept cards stay on the R1. Read only: nothing here can
 * copy, emulate or write a card.
 */
@Composable
fun CardsScreen(acc: Accessories, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit) = OsScale {
    val c by acc.flipper.card.collectAsState()
    val saved by Cards.saved.collectAsState()
    val ctx = LocalContext.current
    val ready = acc.flipper.state.collectAsState().value.ready
    var rfid by remember { mutableStateOf(Cards.rfid) }
    DisposableEffect(ready) {
        val fap = runCatching { ctx.assets.open("flipper/ember_card.fap").use { it.readBytes() } }.getOrNull()
        if (fap != null) acc.flipper.cardStart(fap, rfid)
        onDispose { }
    }
    DisposableEffect(Unit) { onDispose { acc.flipper.cardStop() } }
    var open by remember { mutableStateOf<String?>(null) }
    val keep = { r: CardRead ->
        Keys.open(KeySession(KeyField.Chat, t("cards.card_name"), "// ${r.type}", t("cards.e_g_office_pass"),
            t("cards.save"), maxLength = 40, onDone = { Cards.keep(r, it); true }))
    }
    val items = buildList {
        add(MenuItem.Custom("status") { Status(c) })
        add(MenuItem.Action(t("cards.band"), if (rfid) "125 kHz" else "NFC 13.56", t("cards.press_switch")) {
            rfid = !rfid; Cards.rfid = rfid; acc.flipper.cardMode(rfid)
        })
        if (c.reads.isNotEmpty()) add(MenuItem.Section(t("cards.read")))
        c.reads.forEach { r ->
            val kept = saved.any { it.key == r.key }
            val known = Cards.known(r, c.flipper)
            add(MenuItem.Action(known?.name ?: r.type, if (kept) "★" else t("cards.keep"),
                ((if (known != null) r.type + " · " else "") + Cards.pretty(r.id).ifBlank { r.band.uppercase() }).uppercase()) { if (!kept) keep(r) })
        }
        add(MenuItem.Section(t("cards.my_cards") + " · ${saved.size}"))
        if (c.flipper.isNotEmpty()) add(MenuItem.Note(t("cards.cards_saved_on_the", "flipper" to c.flipper.size)))
        if (saved.isEmpty()) add(MenuItem.Note(t("cards.read_your_card_and")))
        saved.forEach { r ->
            add(MenuItem.Action(r.name, "›", "${r.type} · ${Cards.pretty(r.id)}".uppercase()) { open = if (open == r.key) null else r.key })
            if (open == r.key) {
                if (r.detail.isNotBlank()) add(MenuItem.Note(r.detail))
                add(MenuItem.Action(t("cards.delete"), "✕", id = "del:" + r.key, confirm = t("delete.ask")) { Cards.forget(r); open = null })
            }
        }
    }
    OsScreen(t("cards.cards"), "// NFC · RFID · FLIPPER", t("cards.hold_a_card_to"), flash) {
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}

@Composable
private fun Status(c: CardState) {
    Column(Modifier.fillMaxWidth().border(1.dp, Os.Signal).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OsText(when (c.phase) {
            AirPhase.On -> if (c.rfid) t("cards.waiting_for_a_125") else t("cards.waiting_for_an_nfc")
            AirPhase.Installing -> t("cards.installing_ember_card")
            AirPhase.Starting -> t("common.starting_on_the_flipper")
            AirPhase.Off -> when (c.error) {
                AirError.NoLink -> t("common.flipper_not_linked")
                AirError.Busy -> t("common.another_app_is_open")
                AirError.Install -> t("common.could_not_install_the")
                AirError.Start -> t("common.the_flipper_did_not")
                else -> t("cards.off")
            }
        }, OsType.Small, color = Os.Signal)
        c.reads.firstOrNull()?.let { r ->
            val known = Cards.known(r, c.flipper)
            if (known != null) OsText((if (Cards.isSaved(r)) "★ " else "") + known.name +
                (if (!Cards.isSaved(r)) t("cards.from_the_flipper") else ""), OsType.Label, color = Os.Signal)
            OsText(r.type, if (known != null) OsType.Small else OsType.Label)
            if (r.id.isNotBlank()) OsText(Cards.pretty(r.id), OsType.Data, color = Os.Bone)
            if (r.detail.isNotBlank()) OsText(r.detail, OsType.Small, color = Os.Ash, lines = 2)
        } ?: OsText(t("cards.read_only_kind_and"), OsType.Small, color = Os.Ash, lines = 2)
    }
}
