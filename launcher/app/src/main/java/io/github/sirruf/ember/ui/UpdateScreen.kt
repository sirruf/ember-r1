package io.github.sirruf.ember.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.update.UpdateState

/**
 * Full screen while EMBER updates the launcher: the spinning rings, a log as on boot and a 20-cell scale.
 * Downloading — the scale fills; installing — the rings spin alone; after the restart — «✓ ember 0.9.x» a while.
 */
@Composable
fun UpdateScreen(state: UpdateState, updatedTo: String?) = OsScale {
    val percent = when { updatedTo != null -> 100; state is UpdateState.Downloading -> state.percent; state is UpdateState.Installing -> 100; else -> 0 }
    val version = updatedTo ?: (state as? UpdateState.Downloading)?.version ?: (state as? UpdateState.Installing)?.version ?: ""
    Box(
        // swallow touches: nothing under it should react while the app is being replaced
        Modifier.fillMaxSize().background(Os.Void).clickable(remember { MutableInteractionSource() }, null) {},
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(), Alignment.Center) { RingLogo(Modifier.size(150.dp)) }
            OsTitle(if (updatedTo != null) t("update.updated") else t("common.update"), "// $version", Modifier.padding(top = 18.dp),
                style = OsType.Title.copy(fontSize = 22.sp))
            val ok = "OK"
            OsText("> " + t("update.download") + " …… " + if (percent >= 100 || state is UpdateState.Installing || updatedTo != null) ok else "$percent%", OsType.Data, color = Os.Bone2)
            if (state is UpdateState.Installing || updatedTo != null)
                OsText("> " + t("update.install") + " …… " + if (updatedTo != null) ok else "", OsType.Data, color = Os.Bone2)
            if (updatedTo != null) OsText("> ✓ EMBER $updatedTo", OsType.Data, color = Os.Signal)
            OsMeter((percent + 4) / 5, cells = 20, Modifier.padding(top = 8.dp), cellHeight = 10.dp, gap = 3.dp)
        }
        if (updatedTo == null) OsHint(t("update.dont_turn_off_the"), Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 18.dp, start = 24.dp))
    }
}
