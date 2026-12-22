package io.github.sirruf.ember.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Full screen while an alarm, a timer or a reminder rings: a pulsing SIGNAL frame, the time in Handjet, what rings
 * and its label. The button turns it off, the wheel snoozes it (the activity routes the keys); a touch does nothing,
 * so a pocket or a pillow cannot turn it off.
 */
@Composable
fun AlarmScreen(time: String, label: String, kind: String = "alarm", onStop: () -> Unit) = OsScale {
    val motion = LocalMotion.current
    val t = rememberInfiniteTransition(label = "alarm")
    val pulse by t.animateFloat(.35f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "pulse")
    val glow = if (motion) pulse else 1f
    val what = when (kind) { "timer" -> t("common.timer_2"); "reminder" -> t("alarm.reminder_3"); else -> t("common.alarm") }
    Box(Modifier.fillMaxSize().background(Os.Void).clickable(remember { MutableInteractionSource() }, null, onClick = {})) {
        Box(Modifier.fillMaxSize().padding(10.dp).border(2.dp, Os.Signal.copy(alpha = glow)))
        Box(Modifier.fillMaxSize().padding(16.dp).background(Os.Signal.copy(alpha = .06f * glow)))
        Column(Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OsText("● " + what.uppercase(), OsType.Caption.copy(fontSize = 16.sp), color = Os.Signal.copy(alpha = if (motion) blink(700) else 1f))
            OsText(time, OsType.Clock.copy(fontSize = 120.sp, lineHeight = 120.sp), color = Os.Bone)
            OsText(label.ifBlank { what }, OsType.Title.copy(fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = .04.sp), lines = 3, align = TextAlign.Center, color = Os.Bone2)
        }
        OsText(if (kind == "timer") t("alarm.ring.hintTimer") else t("alarm.ring.hint"), OsType.Button, Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp)
            .background(Os.Signal, ChamferShape()).padding(horizontal = 16.dp, vertical = 9.dp), color = Os.Void)
    }
}
