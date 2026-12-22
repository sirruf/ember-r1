package io.github.sirruf.ember.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp

/** Five SIGNAL bars, 5 px wide, 34 high, dancing while it plays; flat when it does not. */
@Composable
internal fun Equalizer(on: Boolean) {
    val motion = LocalMotion.current && on
    val t = rememberInfiniteTransition(label = "eq")
    val bars = listOf(.1f, .4f, .2f, .6f, .3f).map { d ->
        if (!motion) .15f else t.animateFloat(.15f, 1f, infiniteRepeatable(tween(450, easing = FastOutSlowInEasing), RepeatMode.Reverse,
            StartOffset((d * 900).toInt())), label = "eq$d").value
    }
    Canvas(Modifier.width(40.dp).height(34.dp)) {
        val w = 5.dp.toPx(); val gap = (size.width - 5 * w) / 4
        bars.forEachIndexed { i, v -> drawRect(Os.Signal, Offset(i * (w + gap), size.height * (1 - v)), Size(w, size.height * v)) }
    }
}
