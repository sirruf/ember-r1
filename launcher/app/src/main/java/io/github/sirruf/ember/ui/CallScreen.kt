package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.phone.CallNow
import io.github.sirruf.ember.phone.CallPhase
import io.github.sirruf.ember.phone.Calls
import io.github.sirruf.ember.sms.Sms
import kotlinx.coroutines.delay

/** «04:12» / «1:02:03» of a call. */
internal fun callTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** What the call screen offers, top first: the first row is under the wheel, so one press answers or hangs up. */
internal fun callRows(c: CallNow): List<String> = when (c.phase) {
    CallPhase.Ringing -> listOf("answer", "reject")
    CallPhase.Ended -> emptyList()
    else -> listOfNotNull("hangup", "mute", "volume", "speaker".takeIf { c.earpiece })
}

/**
 * A phone call (canvas «call»): the number large, what is happening (входящий, вызов, 04:12, завершён) and the
 * actions under the wheel. It comes over any screen and stays until the call ends.
 */
@Composable
fun CallScreen(wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit) = OsScale {
    val ctx = LocalContext.current
    val c by Calls.now.collectAsState()
    val call = c ?: CallNow("", CallPhase.Ended, false)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(call.phase) { while (call.phase == CallPhase.Active || call.phase == CallPhase.Held) { now = System.currentTimeMillis(); delay(500) } }
    var vol by remember { mutableIntStateOf(0) }
    val (v, max) = remember(vol) { Calls.volume(ctx) }
    val state = when (call.phase) {
        CallPhase.Ringing -> t("call.incoming")
        CallPhase.Dialing -> t("call.dialing")
        CallPhase.Active -> callTime(now - (call.since ?: now))
        CallPhase.Held -> t("call.held")
        CallPhase.Ended -> t("call.ended")
    }
    val items = callRows(call).map { id ->
        when (id) {
            "answer" -> MenuItem.Action(t("call.answer"), "✓", id = id) { Calls.answer() }
            "reject" -> MenuItem.Action(t("call.reject"), "✕", id = id) { Calls.reject() }
            "hangup" -> MenuItem.Action(t("call.hangup"), "✕", id = id) { Calls.hangup() }
            "mute" -> MenuItem.Action(t("call.mic"), if (call.muted) t("call.off") else t("call.on"), id = id) { Calls.mute(!call.muted) }
            "volume" -> MenuItem.Action(t("call.volume"), "$v / $max", id = id) { Calls.louder(ctx); vol++ }
            else -> MenuItem.Action(t("call.speaker"), if (call.speaker) t("call.on") else t("call.off"), id = id) { Calls.speaker(!call.speaker) }
        }
    }
    val who = if (call.number.isBlank()) t("call.hidden") else io.github.sirruf.ember.contacts.Contacts.nameFor(ctx, call.number)
    OsScreen(t("call.title"), null, if (call.phase == CallPhase.Ended) null else t("common.wheel_select_press_open"), flash) {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
            OsText(who, OsType.Body.copy(fontSize = 34.sp, lineHeight = 40.sp), color = Os.Bone, lines = 2)
            OsText(state.uppercase(), OsType.Button.copy(fontSize = 18.sp), Modifier.padding(top = 8.dp),
                color = if (call.phase == CallPhase.Ringing) Os.Signal else Os.Ash)
        }
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}
