package io.github.sirruf.ember.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.PairingState
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.app.TourStep
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.data.LinkState
import io.github.sirruf.ember.wifi.WifiController

/**
 * The first run, on a device that is not paired yet: Wi-Fi, the server, the gestures, «Готово». Each row opens its
 * page; back from it returns here. Nothing else (camera, voice) works until «Готово»: the device is not set up yet.
 */
@Composable
fun WelcomeScreen(wifi: WifiController, pairing: PairingState, link: LinkState, wheelIndex: Int, press: Int, flash: String?,
                  onRows: (Int) -> Unit, onEvent: (UiEvent) -> Unit) = OsScale {
    val w = wifi.state.collectAsState().value
    val items = listOf(
        MenuItem.Action(t("welcome.wifi"), w.current ?: t("welcome.need"), id = "wifi") { onEvent(UiEvent.WelcomePage(SettingsPage.Wifi)) },
        MenuItem.Action(t("welcome.server"), when {
            pairing !is PairingState.Paired -> t("welcome.need")
            link.coreConnected -> "✓"
            else -> t("set.v.offline")
        }, id = "server") { onEvent(UiEvent.WelcomePage(SettingsPage.Server)) },
        MenuItem.Action(t("welcome.gestures"), "›", id = "gestures") { onEvent(UiEvent.OpenTutorial) },
        MenuItem.Action(t("bk.from_copy"), "›", id = "restore") { onEvent(UiEvent.WelcomePage(SettingsPage.Backup)) },
        MenuItem.Action(t("welcome.done"), "✓", id = "done") { onEvent(UiEvent.WelcomeDone) },
        MenuItem.Note(t("welcome.note")),
    )
    OsScreen(t("welcome.title"), t("welcome.sub"), t("set.hint"), flash) {
        OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f))
    }
}

/** One step of the gestures tour: what to do, big; the step's gesture moves on. */
@Composable
fun TourScreen(step: TourStep) = OsScale {
    val n = step.ordinal + 1
    val all = TourStep.entries.size
    OsScreen(t("tour.title"), "// " + t("tour.step", "n" to n, "all" to all)) {
        // The steps already done, as a row of marks: progress without numbers to read.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TourStep.entries.forEach { s ->
                Box(Modifier.weight(1f).height(6.dp).border(1.dp, if (s.ordinal <= step.ordinal) Os.Signal else Os.Ash2)
                    .then(if (s.ordinal < step.ordinal) Modifier.padding(0.dp).border(3.dp, Os.Signal) else Modifier))
            }
        }
        Column(Modifier.weight(1f).padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val lines = t(step.key).split('\n')
            OsText(lines.first(), OsType.Title.copy(fontSize = 26.sp, lineHeight = 32.sp), lines = 3)
            lines.drop(1).forEach { OsText(it, OsType.Body.copy(fontSize = 16.sp, lineHeight = 24.sp), color = Os.Bone, lines = 6) }
        }
    }
}
