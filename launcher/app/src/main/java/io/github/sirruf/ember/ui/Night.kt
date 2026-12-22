package io.github.sirruf.ember.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sirruf.ember.tools.Alarm
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Night clock (canvas view «night»): on the charger, at night, on the home screen after half a minute without a
 * touch — an almost black screen with dim orange digits and the next alarm. Any key or touch brings the home back.
 * Settings → Display → «Ночные часы» turns it off.
 */
object Night {
    const val FROM = 22
    const val TO = 7
    const val IDLE_MS = 30_000L
    /** Darker than any interface colour: readable in the dark, not lighting the room. */
    val Ink = Color(0xFF6B2A10)

    var enabled by mutableStateOf(true)
        private set

    fun load(c: Context) { enabled = prefs(c).getBoolean("on", true) }
    fun toggle(c: Context) { enabled = !enabled; prefs(c).edit().putBoolean("on", enabled).apply() }
    fun label(): String = if (enabled) t("night.charging", "from" to FROM, "to" to TO) else t("common.off_3")

    fun isNight(hour: Int): Boolean = if (FROM > TO) hour >= FROM || hour < TO else hour in FROM until TO

    /** Everything that must hold for the night clock to show. */
    fun due(on: Boolean, charging: Boolean, hour: Int, home: Boolean, idleMs: Long): Boolean =
        on && charging && isNight(hour) && home && idleMs >= IDLE_MS

    private fun prefs(c: Context) = c.getSharedPreferences("night", Context.MODE_PRIVATE)
}

private val HM = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun NightClock(now: LocalDateTime, next: Alarm?) = OsScale {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OsText("%02d:%02d".format(now.hour, now.minute), OsType.Clock.copy(fontSize = 104.sp, lineHeight = 100.sp), color = Night.Ink, align = TextAlign.Center)
            next?.takeIf { it.at - System.currentTimeMillis() < 24 * 3600_000L }?.let {
                OsText("› " + Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).format(HM), OsType.Data.copy(fontSize = 18.sp), color = Night.Ink)
            }
        }
    }
}
