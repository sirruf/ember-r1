package io.github.sirruf.ember.tools

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.sirruf.ember.MainActivity
import org.json.JSONArray
import org.json.JSONObject

/** How an alarm repeats: once (it leaves the list after ringing), every day, or on weekdays. */
enum class Repeat { Once, Daily, Weekdays }

/**
 * An alarm or a timer the assistant or the person set on the R1. [enabled]: an alarm can be off and stay in the list;
 * [snoozes]: how many times this ring was put off already (a snoozed one is a one-shot copy).
 */
data class Alarm(val id: Int, val at: Long, val label: String, val timer: Boolean, val reminder: Boolean = false,
                 val enabled: Boolean = true, val repeat: Repeat = Repeat.Once, val snoozes: Int = 0) {
    val alarm: Boolean get() = !timer && !reminder
}

/** The next time an alarm at [at]'s time of day rings after [now], by its [repeat] (pure, for the tests). */
fun nextRing(at: Long, repeat: Repeat, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long {
    val t = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalTime().withSecond(0).withNano(0)
    var d = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    repeat(9) {
        val c = d.atTime(t).atZone(zone)
        val workday = c.dayOfWeek != java.time.DayOfWeek.SATURDAY && c.dayOfWeek != java.time.DayOfWeek.SUNDAY
        if (c.toInstant().toEpochMilli() > now && (repeat != Repeat.Weekdays || workday)) return c.toInstant().toEpochMilli()
        d = d.plusDays(1)
    }
    return at
}

/**
 * Alarms and timers of the launcher itself (the R1 has no clock app). AlarmManager.setAlarmClock wakes the device
 * and opens MainActivity with [EXTRA_ID]; the list lives in prefs and is scheduled again after a reboot.
 */
object Alarms {
    const val EXTRA_ID = "r1_alarm_id"
    const val EXTRA_LABEL = "r1_alarm_label"
    const val EXTRA_KIND = "r1_alarm_kind"

    private fun prefs(c: Context) = c.getSharedPreferences("r1-alarms", Context.MODE_PRIVATE)

    fun list(c: Context): List<Alarm> = runCatching {
        val arr = JSONArray(prefs(c).getString("list", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Alarm(o.getInt("id"), o.getLong("at"), o.optString("label"), o.optBoolean("timer"), o.optBoolean("reminder"),
            o.optBoolean("enabled", true), runCatching { Repeat.valueOf(o.optString("repeat", "Once")) }.getOrDefault(Repeat.Once), o.optInt("snoozes")) } }
    }.getOrDefault(emptyList()).sortedBy { it.at }

    private fun save(c: Context, list: List<Alarm>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("at", it.at).put("label", it.label).put("timer", it.timer).put("reminder", it.reminder)
            .put("enabled", it.enabled).put("repeat", it.repeat.name).put("snoozes", it.snoozes)) }
        prefs(c).edit().putString("list", arr.toString()).apply()
        _changed.value++
    }

    /** Bumped on every change: screens reread the list. */
    private val _changed = kotlinx.coroutines.flow.MutableStateFlow(0)
    val changed: kotlinx.coroutines.flow.StateFlow<Int> = _changed

    /** Change one (on/off, time, repeat): saved and scheduled again (or cancelled when off). */
    fun update(c: Context, id: Int, change: (Alarm) -> Alarm): Alarm? {
        val old = list(c).firstOrNull { it.id == id } ?: return null
        var a = change(old)
        // An alarm switched on (or moved) rings at its next time of day.
        if (a.enabled && a.alarm && a.at <= System.currentTimeMillis()) a = a.copy(at = nextRing(a.at, a.repeat, System.currentTimeMillis()))
        save(c, list(c).map { if (it.id == id) a else it })
        c.getSystemService(AlarmManager::class.java).cancel(fire(c, old))
        if (a.enabled) schedule(c, a)
        return a
    }

    /** Ring again in [minutes] (snooze, or a timer's «+1 min»): a one-shot copy, the count of snoozes kept. */
    fun snooze(c: Context, rang: Alarm, minutes: Int): Alarm {
        val id = prefs(c).getInt("next", 1).also { prefs(c).edit().putInt("next", it + 1).apply() }
        val a = rang.copy(id = id, at = System.currentTimeMillis() + minutes * 60_000L, repeat = Repeat.Once, enabled = true, snoozes = rang.snoozes + 1)
        save(c, list(c) + a)
        schedule(c, a)
        return a
    }

    fun get(c: Context, id: Int): Alarm? = list(c).firstOrNull { it.id == id }

    fun add(c: Context, at: Long, label: String, timer: Boolean, reminder: Boolean = false): Alarm {
        val id = prefs(c).getInt("next", 1).also { prefs(c).edit().putInt("next", it + 1).apply() }
        val a = Alarm(id, at, label, timer, reminder)
        save(c, list(c) + a)
        schedule(c, a)
        return a
    }

    fun cancel(c: Context, which: (Alarm) -> Boolean): List<Alarm> {
        val (gone, keep) = list(c).partition(which)
        gone.forEach { c.getSystemService(AlarmManager::class.java).cancel(fire(c, it)) }
        save(c, keep)
        return gone
    }

    /** Rang: a one-shot leaves the list, a repeating one goes on to its next day. Returns what rang. */
    fun fired(c: Context, id: Int): Alarm? {
        val a = get(c, id) ?: return null
        if (a.repeat == Repeat.Once) save(c, list(c).filterNot { it.id == id })
        else update(c, id) { it.copy(at = nextRing(it.at, it.repeat, System.currentTimeMillis() + 60_000)) }
        return a
    }

    /** After a reboot AlarmManager forgets everything: schedule the future ones again, drop the past. */
    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        // Repeating and switched-off alarms stay; a repeating one moves on to its next day.
        val keep = list(c).filter { it.at > now || it.repeat != Repeat.Once || !it.enabled }
            .map { if (it.repeat != Repeat.Once && it.at <= now) it.copy(at = nextRing(it.at, it.repeat, now)) else it }
        save(c, keep)
        keep.filter { it.enabled }.forEach { schedule(c, it) }
    }

    private fun fire(c: Context, a: Alarm): PendingIntent = PendingIntent.getActivity(
        c, a.id,
        Intent(c, MainActivity::class.java).putExtra(EXTRA_ID, a.id).putExtra(EXTRA_LABEL, a.label)
            .putExtra(EXTRA_KIND, if (a.reminder) "reminder" else if (a.timer) "timer" else "alarm")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun schedule(c: Context, a: Alarm) {
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(AlarmManager::class.java).setAlarmClock(AlarmManager.AlarmClockInfo(a.at, show), fire(c, a))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) { Alarms.rescheduleAll(context); io.github.sirruf.ember.recorder.RecPlans.rescheduleAll(context) }
    }
}
