package io.github.sirruf.ember.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the wheel scrolls text in chats (assistant, MESH). Off: wheel up — older messages. On: wheel up — newer. */
object Wheel {
    var invert by mutableStateOf(false)
        private set

    fun load(c: Context) { invert = prefs(c).getBoolean("invert", false) }

    fun toggle(c: Context) { invert = !invert; prefs(c).edit().putBoolean("invert", invert).apply() }

    /** A wheel step from the reducer (+1 up, −1 down) → how far the text moves toward older messages. */
    fun toOlder(step: Int): Int = -step // wheel up: the text goes up, on to newer lines (decided 2026-12-20; the setting is gone)

    private fun prefs(c: Context) = c.getSharedPreferences("wheel", Context.MODE_PRIVATE)
}
