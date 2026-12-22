package io.github.sirruf.ember.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import io.github.sirruf.ember.R
import io.github.sirruf.ember.app.Cue

/**
 * Interface sounds («terminal» set, tools/sfx.py). Short cues go through a SoundPool loaded once; the alarm and
 * the timer loop through a Ringtone on the alarm stream ([ringUri]), so they ring even with interface sounds off.
 * Settings: interface sounds on (default), wheel ticks off (default), own level on top of the system one.
 */
object Sfx {
    private const val PREFS = "r1-settings"
    private const val ON = "sfx_on"
    private const val WHEEL = "sfx_wheel"
    private const val LEVEL = "sfx_level"
    val LEVEL_STEPS = listOf(20, 40, 60, 80, 100)

    private val raw = mapOf(
        Cue.Tick to R.raw.sfx_tick, Cue.TickEdge to R.raw.sfx_tick_edge, Cue.Select to R.raw.sfx_select,
        Cue.Back to R.raw.sfx_back, Cue.ListenStart to R.raw.sfx_listen_start, Cue.ListenEnd to R.raw.sfx_listen_end,
        Cue.Cancel to R.raw.sfx_cancel, Cue.Answer to R.raw.sfx_answer, Cue.Error to R.raw.sfx_error,
        Cue.Notify to R.raw.sfx_notify, Cue.Flash to R.raw.sfx_flash, Cue.Shutter to R.raw.sfx_shutter,
        Cue.Charge to R.raw.sfx_charge, Cue.BatteryLow to R.raw.sfx_battery_low, Cue.Mesh to R.raw.sfx_mesh,
        Cue.Timer to R.raw.sfx_timer, Cue.Alarm to R.raw.sfx_alarm, Cue.Sos to R.raw.sfx_sos, Cue.Boot to R.raw.sfx_boot,
    )

    private var pool: SoundPool? = null
    private val ids = HashMap<Cue, Int>()
    private lateinit var app: Context

    fun init(context: Context) {
        if (pool != null) return
        app = context.applicationContext
        val p = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            ).build()
        // Loop sounds ring through the alarm stream, not the pool.
        raw.filterKeys { it != Cue.Alarm && it != Cue.Timer }.forEach { (cue, res) -> ids[cue] = p.load(app, res, 1) }
        pool = p
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean(ON, true)
    fun wheel(c: Context) = prefs(c).getBoolean(WHEEL, false)
    fun level(c: Context) = prefs(c).getInt(LEVEL, 60)
    fun toggle(c: Context): Boolean = (!enabled(c)).also { prefs(c).edit().putBoolean(ON, it).apply() }
    /** MESH signal (sound + waking the screen): 0 — personal and group chats, 1 — all incl. the public channel, 2 — off. */
    fun mesh(c: Context) = prefs(c).getInt("mesh", 0)
    fun nextMesh(c: Context): Int = ((mesh(c) + 1) % 3).also { prefs(c).edit().putInt("mesh", it).apply() }
    fun toggleWheel(c: Context): Boolean = (!wheel(c)).also { prefs(c).edit().putBoolean(WHEEL, it).apply() }
    fun setLevel(c: Context, p: Int) = prefs(c).edit().putInt(LEVEL, p.coerceIn(0, 100)).apply()

    /** Play [cue] if the settings allow it. [force]: SOS and the like, which must sound even with interface sounds off. */
    fun play(cue: Cue?, force: Boolean = false) {
        cue ?: return
        val p = pool ?: return
        if (!force && (!enabled(app) || (cue.wheel && !wheel(app)))) return
        val id = ids[cue] ?: return
        val v = if (force) 1f else level(app) / 100f
        p.play(id, v, v, if (force) 2 else 1, 0, 1f)
    }

    /** The looping sound for a ringing alarm (alarm) or timer and reminder (others). */
    fun ringUri(c: Context, kind: String): Uri =
        Uri.parse("android.resource://${c.packageName}/${if (kind == "alarm") R.raw.sfx_alarm else R.raw.sfx_timer}")
}
