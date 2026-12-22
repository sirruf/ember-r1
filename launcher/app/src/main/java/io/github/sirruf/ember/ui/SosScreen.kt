package io.github.sirruf.ember.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.ceil

/** How long the SOS countdown runs before it sends. */
const val SOS_COUNT_S = 5

/**
 * MESH SOS countdown (canvas view «sos»): a ring runs out in [SOS_COUNT_S] s with a sound every second, then [onFire].
 * Any button (the reducer), a tap or a swipe cancels. Covers everything.
 */
@Composable
fun SosScreen(targets: String, position: String, meta: String, onCancel: () -> Unit = {}, onFire: () -> Unit) = OsScale {
    val total = SOS_COUNT_S.toFloat()
    var left by remember { mutableFloatStateOf(total) }
    LaunchedEffect(Unit) {
        val start = System.currentTimeMillis()
        var beeped = SOS_COUNT_S + 1
        while (left > 0f) {
            val sec = ceil(left).toInt()
            if (sec < beeped) { beeped = sec; io.github.sirruf.ember.audio.Sfx.play(io.github.sirruf.ember.app.Cue.Sos, force = true) }
            delay(50); left = (total - (System.currentTimeMillis() - start) / 1000f).coerceAtLeast(0f)
        }
        onFire()
    }
    Box(Modifier.fillMaxSize().background(Os.Void).osTap(onCancel)) {
        Box(Modifier.fillMaxSize().padding(4.dp).border(2.dp, Os.Signal.copy(alpha = .5f + .5f * blink())))
        OsTitle("SOS", t("sos.via_mesh"), Modifier.padding(start = 18.dp, top = 16.dp))
        Box(Modifier.offset(85.dp, 58.dp).size(190.dp), contentAlignment = Alignment.Center) {
            val ember = Os.Ember; val signal = Os.Signal
            Canvas(Modifier.fillMaxSize()) {
                val w = 8.dp.toPx(); val r = size.minDimension / 2 - w
                val tl = Offset(size.width / 2 - r, size.height / 2 - r)
                drawCircle(ember, r, style = Stroke(w))
                drawArc(signal, -90f, 360f * left / total, false, tl, Size(2 * r, 2 * r), style = Stroke(w, cap = StrokeCap.Butt))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                OsText("${ceil(left).toInt().coerceAtLeast(1)}", OsType.Clock.copy(fontSize = 110.sp, lineHeight = 100.sp), color = Os.Signal)
                OsText(t("sos.sec"), OsType.Button.copy(fontSize = 13.sp), color = Os.Ash)
            }
        }
        OsText(targets, OsType.Button, Modifier.offset(18.dp, 262.dp).fillMaxWidth().padding(end = 36.dp), color = Os.Bone, lines = 2, align = TextAlign.Center)
        Column(Modifier.offset(18.dp, 312.dp).padding(end = 36.dp).fillMaxWidth().border(1.dp, Os.Signal).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OsText(position, OsType.Body)
            OsText(meta, OsType.Small, color = Os.Ash, lines = 2)
        }
        OsHint(t("sos.countdown.hint"), Modifier.align(Alignment.BottomEnd).padding(end = 26.dp, bottom = 14.dp))
    }
}
