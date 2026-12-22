package io.github.sirruf.ember.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Charge in percent and whether a cable is in. */
data class BatteryInfo(val percent: Int, val plugged: Boolean)

/** Live battery state: Android sends ACTION_BATTERY_CHANGED on every change, the cable included. */
class Battery(context: Context) {
    private val app = context.applicationContext
    private val _state = MutableStateFlow(read(app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))))
    val state: StateFlow<BatteryInfo?> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { _state.value = read(i) ?: _state.value }
    }

    fun start() { app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
    fun stop() { runCatching { app.unregisterReceiver(receiver) } }

    private fun read(i: Intent?): BatteryInfo? {
        i ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return BatteryInfo(level * 100 / scale, i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }
}

/**
 * When to warn about a low battery: once at 15 %, once more at 5 %, per discharge. The cable, or the charge climbing
 * back above 20 % (a jumpy gauge), starts over.
 */
object LowBattery {
    val THRESHOLDS = listOf(15, 5)
    private const val RESET_ABOVE = 20

    /** @param warned the lowest threshold already announced (null — none). @return new [warned] and what to announce now. */
    fun step(b: BatteryInfo, warned: Int?): Pair<Int?, Int?> {
        if (b.plugged || b.percent > RESET_ABOVE) return null to null
        val due = THRESHOLDS.filter { b.percent <= it }.minOrNull() ?: return warned to null
        return if (warned == null || due < warned) due to due else warned to null
    }

    /** The battery counts as low (the home screen keeps a line about it). */
    fun isLow(b: BatteryInfo?): Boolean = b != null && !b.plugged && b.percent <= THRESHOLDS.first()
}
