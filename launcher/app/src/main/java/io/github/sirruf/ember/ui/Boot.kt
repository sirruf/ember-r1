package io.github.sirruf.ember.ui

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.audio.Sfx
import kotlinx.coroutines.delay

/**
 * The logo: three dashed rings turning at their own speeds (9 s, 5 s backwards, 2.4 s), «R1» in the middle.
 * Still when the system has animations off.
 */
@Composable
fun RingLogo(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val t = rememberInfiniteTransition(label = "rings")
    @Composable fun turn(ms: Int): Float =
        if (!motion) 0f else t.animateFloat(0f, 360f, infiniteRepeatable(tween(ms, easing = LinearEasing)), label = "ring$ms").value
    val r1 = turn(9000); val r2 = -turn(5000); val r3 = turn(2400)
    Box(modifier.size(180.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(180.dp)) {
            val u = 1.dp.toPx()
            fun ring(r: Float, w: Float, dash: FloatArray, alpha: Float, deg: Float) =
                rotate(deg) {
                    drawCircle(Os.Signal.copy(alpha = alpha), r * u, style = Stroke(w * u,
                        pathEffect = PathEffect.dashPathEffect(FloatArray(dash.size) { dash[it] * u })))
                }
            ring(80f, 2f, floatArrayOf(120f, 18f, 6f, 18f), 1f, r1)
            ring(64f, 8f, floatArrayOf(4f, 6f), .45f, r2)
            ring(48f, 3f, floatArrayOf(70f, 232f), 1f, r3)
        }
        OsText("R1", TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp, color = Os.Bone))
    }
}

/** One line of the boot log: what is checked and how it went, read when the line appears. */
class BootCheck(val name: String, val result: () -> String)

/**
 * Boot (canvas view «boot»): the logo, EMBER//OS with its glitch, and the log — a line every 550 ms — then [onDone].
 * Plays the boot sound. A tap skips it (the root watches for one while it shows).
 */
@Composable
fun BootScreen(checks: List<BootCheck>, onDone: () -> Unit) = OsScale {
    val lines = remember { mutableStateListOf<String>() }
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(Unit) {
        Sfx.play(Cue.Boot)
        delay(300)
        for (c in checks) {
            lines += "> " + pad(c.name) + " " + c.result()
            delay(550)
        }
        delay(1000)
        done()
    }
    Box(Modifier.fillMaxSize().background(Os.Void), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
            RingLogo()
            OsGlitchText("EMBER//OS", TextStyle(fontFamily = Os.Tektur, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp,
                letterSpacing = .18.em, color = Os.Signal))
            Column(Modifier.width(260.dp).height(80.dp)) {
                lines.forEachIndexed { i, l ->
                    androidx.compose.foundation.layout.Row {
                        OsText(l, OsType.Body.copy(fontSize = 13.sp, lineHeight = 20.sp), color = Os.Ash)
                        if (i == lines.lastIndex) OsCursor(OsType.Body.copy(fontSize = 13.sp, lineHeight = 20.sp))
                    }
                }
                if (lines.isEmpty()) OsCursor(OsType.Body.copy(fontSize = 13.sp, lineHeight = 20.sp))
            }
        }
    }
}

/** `CORE LINK ........` — the name and dots to a fixed width, as on the canvas. */
private fun pad(name: String): String = (name.uppercase() + " ").padEnd(19, '.')

/**
 * Show the boot screen once per device boot (not on every launcher restart or update), and never with animations
 * off. `adb shell am start -n io.github.sirruf.ember/.MainActivity --ez ember_boot true` shows it anyway (to check it).
 */
object BootGate {
    private const val PREFS = "r1-settings"
    private const val SEEN = "boot_seen"

    fun shouldShow(c: Context, forced: Boolean): Boolean {
        if (forced) return true
        if (Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) return false
        val boot = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt(SEEN, -2) == boot) return false
        p.edit().putInt(SEEN, boot).apply()
        // Only right after the boot: a launcher crash an hour later should not replay it.
        return SystemClock.elapsedRealtime() < 10 * 60_000
    }
}
