package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.sirruf.ember.admin.Apn
import io.github.sirruf.ember.net.Radio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Settings → Связь → Точка доступа: the SIM's APNs for internet (the image's and ours), the one in use now. Press on
 * one chooses it (mobile data reconnects through it); «Добавить свою» types a new one for this SIM only; ours are
 * deleted by a second press. For a SIM the image does not know (2026-12-21: Boost on T-Mobile had no internet APN).
 */
@Composable
fun ApnPage(radio: Radio, wheelIndex: Int, press: Int, onRows: (Int) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<List<io.github.sirruf.ember.admin.ApnEntry>?>(emptyList()) }
    var chosen by remember { mutableStateOf<Long?>(null) }
    var inUse by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    // The table and the link change behind our back (a reconnect takes seconds): read again now and then.
    LaunchedEffect(tick, radio.sim) {
        while (true) {
            val r = withContext(Dispatchers.IO) { Triple(Apn.list(context), Apn.preferred(context), Apn.inUse(context)) }
            list = r.first; chosen = r.second; inUse = r.third
            delay(3_000)
        }
    }
    fun addOwn() = Keys.open(KeySession(KeyField.Line, t("apn.title"), "// " + (radio.operator ?: "SIM").uppercase(), t("apn.placeholder"), t("apn.add_go"),
        info = t("apn.add_info"), maxLength = 64, minLength = 1,
        onDone = { text ->
            val a = text.trim()
            if (a.isEmpty() || a.any { it.isWhitespace() }) false
            else { note = if (Apn.add(context, a) != null) t("apn.reconnecting") else t("apn.failed"); tick++; true }
        }))

    val items = buildList {
        add(MenuItem.Info(t("apn.now"), inUse ?: t("apn.not_connected")))
        note?.let { add(MenuItem.Note(it, accent = true)) }
        val l = list
        if (l == null) { add(MenuItem.Note(t("screens.needs_ember_0_1"))); return@buildList }
        add(MenuItem.Section(t("apn.for_sim")))
        l.forEach { e ->
            val on = e.id == chosen || (chosen == null && e.apn.equals(inUse, ignoreCase = true))
            add(MenuItem.Action(e.apn, if (on) "✓" else "", caption = if (e.own) t("apn.own") else e.name.takeIf { it.isNotBlank() && !it.equals(e.apn, true) }, id = "apn:${e.id}") {
                if (Apn.choose(context, e.id)) { note = t("apn.reconnecting"); chosen = e.id } else note = t("apn.failed")
                tick++
            })
        }
        if (l.isEmpty()) add(MenuItem.Note(t("apn.none")))
        add(MenuItem.Action(t("apn.add"), "+", id = "apn:add") { addOwn() })
        val own = l.filter { it.own }
        if (own.isNotEmpty()) {
            add(MenuItem.Section(t("apn.own_section")))
            own.forEach { e ->
                add(MenuItem.Action(e.apn, t("apn.delete"), id = "apn:del:${e.id}", confirm = t("apn.delete_q", "name" to e.apn)) {
                    note = if (Apn.delete(context, e.id)) null else t("apn.failed"); tick++
                })
            }
        }
        add(MenuItem.Note(t("apn.about")))
    }
    OsMenu(items, wheelIndex, press, onRows, modifier)
}
