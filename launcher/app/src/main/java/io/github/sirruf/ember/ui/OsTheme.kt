package io.github.sirruf.ember.ui

import android.provider.Settings
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.R

/**
 * EMBER//OS design system (docs/ui-spec.md, section 2). Every number here and in screens that use it is
 * a pixel of the design canvas (docs/design/canvas/Screen.dc.html, 360×480): see [OsScale].
 */
object Os {
    /** Background; text on SIGNAL. */
    val Void = Color(0xFF050403)
    /** Selection, accent, action button, cursor. */
    val Signal = Color(0xFFFF5A1F)
    /** Main text. */
    val Bone = Color(0xFFF3E9DF)
    /** Secondary text, rows that are not selected. */
    val Bone2 = Color(0xFFCDBFB3)
    /** Captions, hints, units. */
    val Ash = Color(0xFFA07A66)
    /** Placeholder text in a field. */
    val Ash2 = Color(0xFF86695A) // ≥3.5:1 on VOID (was 5A4034, ~2:1, unreadable as a placeholder)
    /** Dim lines: radar grids, inactive bars, the rail. */
    val Rust = Color(0xFF5A2A16)
    /** Frames, empty scale cells. */
    val Ember = Color(0xFF2A1810)
    /** Keyboard: letter keys / service keys. */
    val KeyFace = Color(0xFF140E0B)
    val KeyService = Color(0xFF0C0907)

    val Tektur = FontFamily(
        Font(R.font.tektur_400, FontWeight.Normal),
        Font(R.font.tektur_600, FontWeight.SemiBold),
        Font(R.font.tektur_800, FontWeight.ExtraBold),
    )
    val Mono = FontFamily(
        Font(R.font.jetbrains_mono_400, FontWeight.Normal),
        Font(R.font.jetbrains_mono_700, FontWeight.Bold),
    )
    val Handjet = FontFamily(
        Font(R.font.handjet_300, FontWeight.Light),
        Font(R.font.handjet_500, FontWeight.Medium),
    )

    /** Canvas width in design pixels; the R1 screen is 480 px, so 1 design px = 4/3 R1 px. */
    const val W = 360f
    const val H = 480f
}

/** Text styles as the canvas writes them (`font: 800 20px Tektur; letter-spacing: .14em`). */
object OsType {
    private fun s(family: FontFamily, weight: FontWeight, size: Int, spacing: Float = 0f, line: Int? = null, color: Color = Os.Bone) =
        TextStyle(
            color = color, fontFamily = family, fontWeight = weight, fontSize = size.sp,
            letterSpacing = spacing.em, lineHeight = line?.sp ?: TextUnit.Unspecified,
        )

    /** Screen title: `NAME` in SIGNAL, upper case. */
    val Title = s(Os.Tektur, FontWeight.ExtraBold, 20, .14f, color = Os.Signal)
    /** `// subtitle` after the title. */
    val Subtitle = s(Os.Mono, FontWeight.Normal, 13, color = Os.Ash)
    /** Home deck row label. */
    val DeckLabel = s(Os.Tektur, FontWeight.SemiBold, 18, .08f)
    /** Row label in lists, buttons. */
    val Label = s(Os.Tektur, FontWeight.SemiBold, 16, .06f)
    /** Flash and action buttons. */
    val Button = s(Os.Tektur, FontWeight.SemiBold, 14, .1f)
    /** Date line under the clock. */
    val Caption = s(Os.Tektur, FontWeight.SemiBold, 15, .2f, color = Os.Ash)
    /** Data and plain text. */
    val Body = s(Os.Mono, FontWeight.Normal, 14, line = 21)
    val Data = s(Os.Mono, FontWeight.Normal, 14)
    val Small = s(Os.Mono, FontWeight.Normal, 12)
    /** Control hint, bottom right. */
    val Hint = s(Os.Mono, FontWeight.Normal, 13, line = 18, color = Os.Ash) // the smallest text must still read at arm's length
    /** Status bar on top of home. */
    val Status = s(Os.Mono, FontWeight.Normal, 13, .08f, color = Os.Ash)
    /** Big digits: clock, frequency, timers. */
    val Clock = s(Os.Handjet, FontWeight.Light, 112, .02f, line = 96)
    val Digits = s(Os.Handjet, FontWeight.Light, 64, line = 56)
}

/** False when the system turned animations off (Developer options or accessibility): then nothing moves. */
val LocalMotion = staticCompositionLocalOf { true }

/**
 * Lays out [content] in design pixels: 1 dp = 1 px of the 360×480 canvas on any screen
 * (R1 480×640, the emulator, a phone), whatever `wm density` says. Also provides [LocalMotion].
 */
@Composable
fun OsScale(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val motion = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    BoxWithConstraints {
        val scaled = Density(density = constraints.maxWidth / Os.W, fontScale = 1f)
        CompositionLocalProvider(LocalDensity provides scaled, LocalMotion provides motion) { content() }
    }
}
