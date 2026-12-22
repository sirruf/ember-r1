package io.github.sirruf.ember.recorder

import io.github.sirruf.ember.ui.t
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.sirruf.ember.radio.RadioPlayer
import io.github.sirruf.ember.radio.Station
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A broadcast to record: [station] from [at] (epoch ms) for [minutes]. */
data class RecPlan(val id: Int, val at: Long, val minutes: Int, val station: Station) {
    fun json(): JSONObject = JSONObject().put("id", id).put("at", at).put("min", minutes).put("st", station.json())
    companion object { fun of(o: JSONObject) = RecPlan(o.getInt("id"), o.getLong("at"), o.getInt("min"), Station.of(o.getJSONObject("st"))) }
}

/**
 * Recordings by the clock. A minute early ([LEAD_MS]) the R1 starts the station so it has time to connect, records
 * [RecPlan.minutes] plus that minute, stops the radio it started and hands the recording to transcription.
 * Kept in prefs; set again after a reboot (BootReceiver).
 */
object RecPlans {
    const val LEAD_MS = 60_000L
    private const val ACTION = "io.github.sirruf.ember.REC_PLAN"
    private const val EXTRA = "plan"
    private val _list = MutableStateFlow<List<RecPlan>>(emptyList())
    val list: StateFlow<List<RecPlan>> = _list.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences("r1-recplans", Context.MODE_PRIVATE)

    fun load(c: Context): List<RecPlan> = runCatching {
        JSONArray(prefs(c).getString("list", "[]")).let { a -> (0 until a.length()).map { RecPlan.of(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList()).sortedBy { it.at }.also { _list.value = it }

    private fun save(c: Context, l: List<RecPlan>) {
        prefs(c).edit().putString("list", JSONArray().also { a -> l.forEach { a.put(it.json()) } }.toString()).apply()
        _list.value = l.sortedBy { it.at }
    }

    /** Null when it overlaps another plan (one recording at a time). */
    fun add(c: Context, at: Long, minutes: Int, station: Station): RecPlan? {
        val l = load(c)
        if (l.any { overlaps(it, at, minutes) }) return null
        val p = RecPlan((l.maxOfOrNull { it.id } ?: 0) + 1, at, minutes.coerceIn(1, StreamRec.MAX_MIN), station)
        save(c, l + p)
        schedule(c, p)
        return p
    }

    fun overlaps(p: RecPlan, at: Long, minutes: Int): Boolean = at < p.at + p.minutes * 60_000L && p.at < at + minutes * 60_000L

    fun cancel(c: Context, which: (RecPlan) -> Boolean): List<RecPlan> {
        val l = load(c)
        val gone = l.filter(which)
        gone.forEach { c.getSystemService(AlarmManager::class.java).cancel(pending(c, it)) }
        save(c, l - gone.toSet())
        return gone
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        val keep = load(c).filter { it.at + it.minutes * 60_000L > now }
        save(c, keep)
        keep.forEach { schedule(c, it) }
    }

    private fun pending(c: Context, p: RecPlan) = PendingIntent.getBroadcast(c, 7000 + p.id,
        Intent(c, RecPlanReceiver::class.java).setAction(ACTION).putExtra(EXTRA, p.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(c: Context, p: RecPlan) {
        val am = c.getSystemService(AlarmManager::class.java)
        val at = maxOf(System.currentTimeMillis() + 1000, p.at - LEAD_MS)
        // Exact even in doze; without the permission (it is the home app's, granted on EMBER) the inexact one.
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, p))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, p))
    }

    /** The alarm went off: play the station, record to the plan's end. */
    fun fire(c: Context, id: Int) {
        val p = load(c).firstOrNull { it.id == id } ?: return
        save(c, load(c).filterNot { it.id == id })
        val left = ((p.at + p.minutes * 60_000L - System.currentTimeMillis()) / 60_000L).toInt() + 1
        if (left <= 0 || StreamRec.live.value != null) return
        RadioPlayer.init(c)
        val wasOn = RadioPlayer.state.value.let { it.playing && it.station?.id == p.station.id }
        if (!wasOn) RadioPlayer.play(p.station)
        StreamRec.start(c, RadioPlayer.key(p.station), t("common.radio") + p.station.name, left, stopRadio = !wasOn)
    }

    class RecPlanReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION) fire(context.applicationContext, intent.getIntExtra(EXTRA, -1))
        }
    }
}
