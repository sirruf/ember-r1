package io.github.sirruf.ember.focus

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.sirruf.ember.MainActivity
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class FocusPhase { Idle, Work, Break }

/**
 * Pomodoro: [rounds] rounds of [workMin] minutes, a break after each and a long one after the last; the breaks come from the work ([rest]).
 * Running: [endsAt]; paused: [left]. Idle with [round] > 1: a round is done, the next waits for the button.
 */
data class FocusState(
    val phase: FocusPhase = FocusPhase.Idle,
    val workMin: Int = 25,
    val round: Int = 1,
    val rounds: Int = 4,
    val endsAt: Long = 0,
    val left: Long? = null,
    val length: Long = 0,
) {
    val running: Boolean get() = phase != FocusPhase.Idle && left == null
    val paused: Boolean get() = phase != FocusPhase.Idle && left != null
    /** Minutes of the break after this round: a fifth of the work, three times that after the last round, 30 at most. */
    val rest: Int get() = (workMin / 5f).roundToInt().coerceAtLeast(1).let { if (round >= rounds) (it * 3).coerceAtMost(30) else it }
    /** Ms to go now (the whole phase when idle). */
    fun remaining(now: Long): Long = when {
        phase == FocusPhase.Idle -> workMin * 60_000L
        left != null -> left
        else -> (endsAt - now).coerceAtLeast(0)
    }
    /** Work now and not paused: notifications keep quiet. */
    val quiet: Boolean get() = phase == FocusPhase.Work && left == null
}

object Focus {
    const val EXTRA = "r1_focus"
    val MINUTES = listOf(5, 10, 15, 20, 25, 30, 40, 45, 50, 60, 75, 90)

    private val _state = MutableStateFlow(FocusState())
    val state: StateFlow<FocusState> = _state.asStateFlow()

    // ---- Pure steps (FocusTest) ----

    fun start(s: FocusState, now: Long): FocusState {
        val len = s.workMin * 60_000L
        return s.copy(phase = FocusPhase.Work, endsAt = now + len, left = null, length = len)
    }

    fun pause(s: FocusState, now: Long) = if (s.running) s.copy(left = s.remaining(now)) else s
    fun resume(s: FocusState, now: Long) = s.left?.let { s.copy(endsAt = now + it, left = null) } ?: s

    /** The phase ran out: work → break (it starts by itself); break → idle, the next round waits; after the last — round 1. */
    fun next(s: FocusState, now: Long): FocusState = when (s.phase) {
        FocusPhase.Work -> {
            val len = s.rest * 60_000L
            s.copy(phase = FocusPhase.Break, endsAt = now + len, left = null, length = len)
        }
        FocusPhase.Break -> s.copy(phase = FocusPhase.Idle, round = if (s.round >= s.rounds) 1 else s.round + 1, left = null, endsAt = 0)
        FocusPhase.Idle -> s
    }

    fun minutes(s: FocusState, step: Int): FocusState {
        // The ring and the assistant can set a length that is not in the list: go on from where it is.
        val i = if (step > 0) MINUTES.indexOfFirst { it > s.workMin }.let { if (it < 0) MINUTES.size else it } + step - 1
            else if (step < 0) MINUTES.indexOfLast { it < s.workMin } + step + 1 else return s
        return s.copy(workMin = MINUTES[i.coerceIn(0, MINUTES.size - 1)])
    }

    /** The finger turned the ring by [degrees] from [from] minutes: a tick (6°) is a minute, it stops at every five. */
    fun dial(from: Int, degrees: Float): Int = (((from + degrees / 6f) / 5f).roundToInt() * 5).coerceIn(5, 90)

    /** From one angle to the next the short way round, degrees: over the top it goes on, not back. */
    fun turn(from: Float, to: Float): Float = ((to - from) % 360f + 540f) % 360f - 180f

    // ---- On the device ----

    private fun prefs(c: Context) = c.getSharedPreferences("focus", Context.MODE_PRIVATE)

    fun load(c: Context) {
        val o = runCatching { JSONObject(prefs(c).getString("s", "{}")!!) }.getOrNull() ?: return
        var s = FocusState(
            FocusPhase.entries.getOrElse(o.optInt("phase")) { FocusPhase.Idle }, o.optInt("min", 25), o.optInt("round", 1), 4,
            o.optLong("ends"), if (o.has("left")) o.getLong("left") else null, o.optLong("len"),
        )
        // Ran out while the app was not there: step on (no sound now — it is late).
        val now = System.currentTimeMillis()
        while (s.running && s.endsAt <= now) s = next(s, s.endsAt)
        _state.value = s
        schedule(c, s)
    }

    private fun set(c: Context, s: FocusState) {
        _state.value = s
        val o = JSONObject().put("phase", s.phase.ordinal).put("min", s.workMin).put("round", s.round).put("ends", s.endsAt).put("len", s.length)
        s.left?.let { o.put("left", it) }
        prefs(c).edit().putString("s", o.toString()).apply()
        schedule(c, s)
    }

    fun start(c: Context) = set(c, start(_state.value, System.currentTimeMillis()))
    fun pause(c: Context) = set(c, pause(_state.value, System.currentTimeMillis()))
    fun resume(c: Context) = set(c, resume(_state.value, System.currentTimeMillis()))
    fun reset(c: Context) = set(c, FocusState(workMin = _state.value.workMin))
    /** The round's length, while idle (5–90). */
    fun setMinutes(c: Context, m: Int) { if (_state.value.phase == FocusPhase.Idle && _state.value.workMin != m) set(c, _state.value.copy(workMin = m.coerceIn(5, 90))) }
    fun minutes(c: Context, step: Int) { if (_state.value.phase == FocusPhase.Idle) set(c, minutes(_state.value, step)) }

    /** AlarmManager says the phase is over: the new state, or null when it was not due (a stale intent). */
    fun fired(c: Context): FocusState? {
        val s = _state.value
        if (!s.running || s.endsAt - System.currentTimeMillis() > 2_000) return null
        val n = next(s, System.currentTimeMillis())
        set(c, n)
        return n
    }

    private fun intent(c: Context) = PendingIntent.getActivity(c, 9001,
        Intent(c, MainActivity::class.java).putExtra(EXTRA, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** One alarm at the end of the running phase (the R1 may sleep meanwhile); none when idle or paused. */
    private fun schedule(c: Context, s: FocusState) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(intent(c))
        if (!s.running) return
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(s.endsAt, show), intent(c))
    }
}
