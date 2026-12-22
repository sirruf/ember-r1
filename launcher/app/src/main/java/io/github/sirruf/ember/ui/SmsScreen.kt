package io.github.sirruf.ember.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.Refine
import io.github.sirruf.ember.app.SmsView
import io.github.sirruf.ember.contacts.Contacts
import io.github.sirruf.ember.phone.Calls
import io.github.sirruf.ember.sms.Sms
import io.github.sirruf.ember.sms.SmsMsg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val DM = DateTimeFormatter.ofPattern("dd.MM")

/** A number's label in words. */
internal fun labelOf(l: String) = when (l) {
    "work" -> t("contacts.l.work"); "home" -> t("contacts.l.home"); "other" -> t("contacts.l.other"); else -> t("contacts.l.mobile")
}

/** «14:20» today, «19.12» before. */
internal fun smsWhen(ms: Long, today: LocalDate = LocalDate.now()): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    return if (t.toLocalDate() == today) t.format(HM) else t.format(DM)
}

/**
 * Messages (canvas views «sms», «smsChat»): the conversations newest first with «Набрать номер» and «Новое
 * сообщение» on top; one conversation as in MESH (the wheel reads back, hold dictates), its press opens a menu
 * at the bottom: написать, позвонить, удалить переписку.
 */
@Composable
fun SmsScreen(view: SmsView, wheelIndex: Int, press: Int, nudge: Int, menu: Boolean, listen: ListenPhase?, flash: String?,
              onRows: (Int) -> Unit, onOpen: (SmsView) -> Unit, onNote: (String) -> Unit, onCloseMenu: () -> Unit,
              item: String? = null, onItem: (String) -> Unit = {}) = OsScale {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Sms.watch(ctx); withContext(Dispatchers.IO) { Contacts.load(ctx) } }
    val people by Contacts.all.collectAsState()
    val version by Sms.version.collectAsState()
    // The roles come with EMBER 0.1.11; the overlay gives them at once, this asks if it did not.
    var roles by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { roles++ }
    val smsOn = remember(roles) { Sms.available(ctx) }
    val smsMine = remember(roles, version) { Sms.isDefault(ctx) }
    val callsMine = remember(roles) { Calls.isDefault(ctx) }
    LaunchedEffect(Unit) { io.github.sirruf.ember.phone.Voice.start(ctx) }
    val canCall by io.github.sirruf.ember.phone.Voice.can.collectAsState()

    fun dial(number: String) { if (!Calls.dial(ctx, number)) onNote(t("sms.call_failed")) }
    fun dialPad() = Keys.open(KeySession(KeyField.Phone, t("sms.dial"), "// " + t("sms.phone"), t("sms.number_placeholder"), t("sms.call_go"),
        maxLength = 20, onDone = { n -> Sms.cleanNumber(n)?.let { dial(it); true } ?: false }))
    fun addNumber(id: Long) = Keys.open(KeySession(KeyField.Phone, t("contacts.add_number"), "// " + (Contacts.byId(ctx, id)?.name ?: ""), t("sms.number_placeholder"), t("contacts.save_go"),
        maxLength = 20, onDone = { n -> Sms.cleanNumber(n)?.let { Contacts.addPhone(ctx, id, it); true } ?: false }))
    fun rename(id: Long, name: String) = Keys.open(KeySession(KeyField.Note, t("contacts.rename"), "// " + name, t("contacts.name_placeholder"), t("contacts.save_go"),
        initial = name, maxLength = 60, onDone = { n -> n.isNotBlank().also { if (it) Contacts.rename(ctx, id, n) } }))
    fun newMessage() = Keys.open(KeySession(KeyField.Phone, t("sms.new"), "// " + t("sms.to"), t("sms.number_placeholder"), t("sms.next"),
        maxLength = 20, onDone = { n -> Sms.cleanNumber(n)?.let { onOpen(SmsView.Chat(it)); true } ?: false }))

    fun saveAs(number: String) = Keys.open(KeySession(KeyField.Note, t("contacts.new"), "// " + Sms.pretty(ctx, number), t("contacts.name_placeholder"), t("contacts.save_go"),
        maxLength = 60, onDone = { n -> n.isNotBlank().also { ok -> if (ok) { Contacts.add(ctx, n, number); onNote(t("contacts.saved")) } } }))
    fun newContact() = Keys.open(KeySession(KeyField.Note, t("contacts.new"), "// " + t("contacts.title"), t("contacts.name_placeholder"), t("sms.next"),
        maxLength = 60, onDone = { n -> n.isNotBlank().also { ok -> if (ok) { val k = Contacts.add(ctx, n); onOpen(SmsView.Contact(k.id)) } } }))

    when (view) {
        SmsView.Contacts -> {
            val items = buildList {
                add(MenuItem.Action(t("contacts.new"), "+", id = "new") { newContact() })
                if (people.isEmpty()) add(MenuItem.Note(t("contacts.none")))
                else add(MenuItem.Section(t("contacts.title")))
                people.forEach { k ->
                    add(MenuItem.Action(k.name, if (k.phones.size > 1) "${k.phones.size}" else "",
                        k.phones.firstOrNull()?.let { Sms.pretty(ctx, it.number) } ?: t("contacts.no_number"), id = "k:${k.id}") { onOpen(SmsView.Contact(k.id)) })
                }
            }
            OsScreen(t("contacts.title"), "// " + people.size, t("common.wheel_select_press_open"), flash) { OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f)) }
        }
        is SmsView.Contact -> {
            val k = people.firstOrNull { it.id == view.id }
            if (k == null) { LaunchedEffect(view.id) { onOpen(SmsView.Contacts) }; return@OsScale }
            val open = k.phones.firstOrNull { it.number == item }
            val items: List<MenuItem> = if (menu && open != null) listOfNotNull(
                if (canCall) MenuItem.Action(t("sms.call"), "☏", id = "call") { onCloseMenu(); dial(open.number) } else null,
                MenuItem.Action(t("sms.write"), "✎", id = "write") { onCloseMenu(); onOpen(SmsView.Chat(open.number)) },
                MenuItem.Action(t("contacts.label"), labelOf(open.label), id = "label") { Contacts.nextLabel(ctx, k.id, open.number) },
                MenuItem.Action(t("contacts.remove_number"), "✕", id = "remove", confirm = t("contacts.remove_number_q")) { onCloseMenu(); Contacts.removePhone(ctx, k.id, open.number) },
            ) else buildList<MenuItem> {
                k.phones.forEach { p ->
                    add(MenuItem.Action(Sms.pretty(ctx, p.number), "›", labelOf(p.label), id = "p:" + p.number) { onItem(p.number) })
                }
                if (k.phones.isEmpty()) add(MenuItem.Note(t("contacts.no_number")))
                add(MenuItem.Action(t("contacts.add_number"), "+", id = "add") { addNumber(k.id) })
                add(MenuItem.Action(t("contacts.rename"), "✎", id = "rename") { rename(k.id, k.name) })
                add(MenuItem.Action(t("contacts.delete"), "✕", id = "delete", confirm = t("contacts.delete_q")) { Contacts.delete(ctx, k.id); onOpen(SmsView.Contacts) })
            }
            val sub = if (menu && open != null) "// " + Sms.pretty(ctx, open.number) else "// " + t("contacts.numbers", "n" to k.phones.size)
            OsScreen(k.name.uppercase(), sub, t("common.wheel_select_press_open"), flash) { OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f)) }
        }
        SmsView.Home -> {
            val threads by produceState<List<io.github.sirruf.ember.sms.SmsThread>?>(null, version, smsMine) {
                value = withContext(Dispatchers.IO) { Sms.threads(ctx) }
            }
            val unread = threads.orEmpty().sumOf { it.unread }
            val items = buildList {
                if (!smsOn) add(MenuItem.Note(t("sms.needs_ember"), accent = true))
                else if (!smsMine || (!callsMine && canCall)) {
                    add(MenuItem.Note(t("sms.not_default"), accent = true))
                    add(MenuItem.Action(t("sms.make_default"), "›", id = "roles") {
                        ask.launch(if (!smsMine) Sms.roleIntent(ctx) else Calls.roleIntent(ctx))
                    })
                }
                if (canCall) add(MenuItem.Action(t("sms.dial"), "☏", id = "dial") { dialPad() })
                add(MenuItem.Action(t("sms.new"), "+", id = "new") { newMessage() })
                add(MenuItem.Action(t("contacts.title"), if (people.isEmpty()) "›" else "${people.size} ›", id = "contacts") { onOpen(SmsView.Contacts) })
                val ts = threads
                if (ts != null && ts.isNotEmpty()) add(MenuItem.Section(t("sms.conversations")))
                ts?.forEach { th ->
                    val mark = if (th.unread > 0) t("sms.unread", "n" to th.unread) + " · " else if (th.mine) t("sms.you") else ""
                    add(MenuItem.Action(Contacts.nameFor(ctx, th.address), smsWhen(th.at), mark + th.last.replace('\n', ' ').take(40), id = "t:" + th.address) {
                        onOpen(SmsView.Chat(th.address))
                    })
                }
                if (ts != null && ts.isEmpty() && smsOn) add(MenuItem.Note(t("sms.none")))
            }
            OsScreen(t("sms.title"), "// " + (if (unread > 0) t("sms.unread", "n" to unread) else if (canCall) t("sms.sub") else "SMS"), t("common.wheel_select_press_open"), flash) {
                OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
            }
        }
        is SmsView.Chat -> {
            val person = remember(people, view.address) { Contacts.of(ctx, view.address) }
            val who = person?.name ?: Sms.pretty(ctx, view.address)
            if (listen is ListenPhase.Recording) { ListenView(listen, "// $who", flash, release = t("sms.release_ready")); return@OsScale }
            if (listen is ListenPhase.Confirm) { SmsConfirm(who, listen, flash); return@OsScale }
            val msgs by produceState(emptyList<SmsMsg>(), version, view.address) {
                value = withContext(Dispatchers.IO) { Sms.messages(ctx, view.address) }
            }
            LaunchedEffect(msgs.size, view.address) { withContext(Dispatchers.IO) { Sms.markRead(ctx, view.address) } }
            fun write() = Keys.open(KeySession(KeyField.Chat, who.uppercase(), "// SMS", t("sms.text_placeholder"), t("sms.send"),
                maxLength = 1600, onDone = { tx -> val ok = tx.isNotBlank(); if (ok) { if (!Sms.send(ctx, view.address, tx.trim())) onNote(t("sms.send_failed")) }; ok }))
            val hint = if (menu) t("common.wheel_select_press_open") else t("sms.chat_hint")
            OsScreen(who.uppercase(), "// SMS · " + msgs.size, hint, flash) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (msgs.isEmpty()) OsText(t("sms.empty_chat"), OsType.Body, Modifier.padding(top = 24.dp), color = Os.Ash, lines = 3)
                    val list = rememberLazyListState()
                    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(0) }
                    var wheel by remember { mutableIntStateOf(nudge) }
                    LaunchedEffect(nudge) {
                        val step = nudge - wheel; wheel = nudge
                        if (step != 0) list.animateScrollBy(Wheel.toOlder(step) * list.layoutInfo.viewportSize.height / 3f)
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
                        items(msgs.asReversed(), key = { it.id }) { m -> SmsBubble(m) }
                    }
                }
                if (menu) {
                    val phones = person?.phones ?: listOf(io.github.sirruf.ember.contacts.Phone(view.address))
                    val items = listOf(MenuItem.Action(t("sms.write"), "✎", id = "write") { onCloseMenu(); write() }) +
                        phones.filter { canCall }.map { p ->
                            MenuItem.Action(t("sms.call"), if (phones.size > 1) labelOf(p.label) else "☏", id = "call:" + p.number) { onCloseMenu(); dial(p.number) }
                        } + listOfNotNull(
                        if (person == null) MenuItem.Action(t("contacts.save"), "+", id = "save") { onCloseMenu(); saveAs(view.address) } else null,
                        MenuItem.Action(t("sms.delete"), "✕", id = "delete", confirm = t("sms.delete_q")) {
                            if (Sms.delete(ctx, view.address)) { onNote(t("sms.deleted")); onOpen(SmsView.Home) } else onNote(t("sms.delete_failed"))
                        },
                    )
                    Box(Modifier.fillMaxWidth().border(1.dp, Os.Rust).padding(8.dp)) { OsMenu(items, wheelIndex, press, onRows) }
                }
            }
        }
    }
}

@Composable
private fun SmsBubble(m: SmsMsg) {
    val meta = if (m.mine) t("sms.you_short") + " · " + smsWhen(m.at) + when (m.box) {
        android.provider.Telephony.Sms.MESSAGE_TYPE_OUTBOX, android.provider.Telephony.Sms.MESSAGE_TYPE_QUEUED -> " · " + t("sms.sending")
        android.provider.Telephony.Sms.MESSAGE_TYPE_FAILED -> " · " + t("sms.failed")
        else -> if (m.delivered) " · " + t("sms.delivered") else " · " + t("sms.sent")
    } else smsWhen(m.at)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Row(Modifier.widthIn(max = 300.dp)) {
            if (!m.mine) Box(Modifier.size(2.dp, 40.dp).background(Os.Rust))
            Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
                OsText(meta.uppercase(), OsType.Small.copy(fontSize = 11.sp), color = if (m.box == android.provider.Telephony.Sms.MESSAGE_TYPE_FAILED) Os.Signal else Os.Ash)
                OsText(m.body, TextSize.of(OsType.Body.copy(fontSize = 15.sp, lineHeight = 21.sp)), color = if (m.mine) Os.Bone else Os.Bone2,
                    lines = TextSize.lines(12), align = if (m.mine) TextAlign.End else TextAlign.Start)
            }
            if (m.mine) Box(Modifier.size(2.dp, 40.dp).background(Os.Signal))
        }
    }
}

/** The dictated text before it goes: press sends, the wheel drops it. */
@Composable
private fun SmsConfirm(who: String, l: ListenPhase.Confirm, flash: String?) {
    val hint = if (l.refine == Refine.Working) t("mesh.refining_on_the_server") else t("sms.press_send_wheel_cancel")
    OsScreen(who.uppercase(), "// SMS · " + l.text.length, hint, flash) {
        OsText(t("mesh.heard_on_the_r1"), OsType.Small, color = Os.Ash)
        Box(Modifier.fillMaxWidth().border(1.dp, Os.Signal).padding(14.dp)) { OsText(l.text, OsType.Body.copy(fontSize = 18.sp, lineHeight = 26.sp), lines = 8) }
    }
}
