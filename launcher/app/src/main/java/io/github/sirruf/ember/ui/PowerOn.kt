package io.github.sirruf.ember.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext

private val OutQuint = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * The launcher coming up: the picture grows out of the black from a little smaller and settles, nothing slides.
 * Once per start of the launcher; off when Android's animations are off.
 */
@Composable
fun PowerOn(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val off = remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val p = remember { Animatable(if (off) 1f else 0f) }
    LaunchedEffect(Unit) { if (!off) p.animateTo(1f, tween(420, easing = OutQuint)) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val v = p.value
            scaleX = 0.86f + 0.14f * v; scaleY = scaleX
            alpha = (v * 1.6f).coerceAtMost(1f)
        }) { content() }
    }
}
