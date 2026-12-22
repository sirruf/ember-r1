package io.github.sirruf.ember.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified

/**
 * Settings → Display → «Размер текста»: the size of what people read — chat messages, MESH, notes, transcripts.
 * Menus, titles and hints stay as they are (the layout is drawn for them).
 */
object TextSize {
    private val factors = floatArrayOf(.9f, 1f, 1.15f, 1.3f, 1.5f)
    const val NORMAL = 1

    var step by mutableIntStateOf(NORMAL)
        private set

    fun load(c: Context) { step = prefs(c).getInt("step", NORMAL).coerceIn(0, factors.size - 1) }

    fun next(c: Context) { step = (step + 1) % factors.size; prefs(c).edit().putInt("step", step).apply() }

    fun label(): String = t("textsize.$step")

    val factor: Float get() = factors[step]

    /** [s] at the chosen size (font and line height together). */
    fun of(s: TextStyle): TextStyle {
        val f = factor
        if (f == 1f) return s
        fun TextUnit.x() = if (isSpecified) this * f else this
        return s.copy(fontSize = s.fontSize.x(), lineHeight = s.lineHeight.x())
    }

    /** How many lines a message may take: more when the letters are bigger. */
    fun lines(n: Int): Int = (n * factor * factor).toInt().coerceAtLeast(n)

    private fun prefs(c: Context) = c.getSharedPreferences("text-size", Context.MODE_PRIVATE)
}
