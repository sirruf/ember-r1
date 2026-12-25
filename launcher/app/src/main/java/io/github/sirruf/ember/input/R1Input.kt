package io.github.sirruf.ember.input

import android.view.KeyEvent

/** Hardware events of the R1: one side button (also PTT) and a scroll wheel without a click. */
enum class R1Event { WheelUp, WheelDown, Press, Double, Triple, LongStart, LongEnd, Back }

/**
 * Which key codes mean what. The side button is KEY_POWER (scancode 116) on the R1 and has to be
 * remapped in a keylayout (F1 in r1-pilot, F12 or BUTTON_1 in other projects); the real codes of our
 * unit are taken with `getevent -l` (stage 0). SPACE stands in for the side button in the emulator,
 * arrows for the wheel, Esc for back.
 */
object KeyMap {
    val side = setOf(KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F12, KeyEvent.KEYCODE_BUTTON_1, KeyEvent.KEYCODE_SPACE)
    val wheelUp = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_VOLUME_UP)
    val wheelDown = setOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)
    val back = setOf(KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK)
}

/**
 * Turns raw down/up of the side button into Press, Double, LongStart and LongEnd.
 * Pure: time comes in as arguments, so it is unit-tested without Android. The caller asks
 * [nextDeadline] and calls [tick] at that time (a delayed post), so nothing polls.
 *
 * A single press is reported only after [doubleMs] without a second one; holding past [longMs]
 * starts speech at once. 400 ms (r1-pilot used 220, too close to a plain press: a short press read as a hold).
 */
class SideButtonDetector(
    private val longMs: Long = 400,
    private val doubleMs: Long = 280,
) {
    private var down = false
    private var downAt = 0L
    private var longFired = false
    private var pendingSingleAt: Long? = null
    private var pendingDoubleAt: Long? = null
    /** Three presses (MESH SOS): on only while a node is paired — else a double would wait for a third. */
    var triple = false
    /** In a game: a press is reported on its release, there is no double. The third quick one is still a triple. */
    var quick = false
        set(v) { if (field != v) quickCount = 0; field = v }
    private var quickCount = 0
    private var quickAt = 0L

    fun onDown(now: Long): List<R1Event> {
        if (down) return emptyList() // key repeat
        down = true
        downAt = now
        longFired = false
        return emptyList()
    }

    fun onUp(now: Long): List<R1Event> {
        if (!down) return emptyList()
        down = false
        if (longFired) return listOf(R1Event.LongEnd)
        if (quick) {
            quickCount = if (quickCount > 0 && downAt - quickAt <= doubleMs) quickCount + 1 else 1
            quickAt = now
            if (triple && quickCount == 3) { quickCount = 0; return listOf(R1Event.Triple) }
            return listOf(R1Event.Press)
        }
        val pd = pendingDoubleAt
        if (pd != null && now - pd <= doubleMs + longMs) { pendingDoubleAt = null; return listOf(R1Event.Triple) }
        val pending = pendingSingleAt
        return if (pending != null && now - pending <= doubleMs + longMs) {
            pendingSingleAt = null
            if (triple) { pendingDoubleAt = now; emptyList() } else listOf(R1Event.Double)
        } else {
            pendingSingleAt = now
            emptyList()
        }
    }

    fun tick(now: Long): List<R1Event> {
        val out = mutableListOf<R1Event>()
        if (down && !longFired && now - downAt >= longMs) {
            longFired = true
            pendingSingleAt = null // a tap followed by a hold is a hold
            pendingDoubleAt = null // and so are two taps and a hold: not the camera and then the voice
            out += R1Event.LongStart
        }
        val pending = pendingSingleAt
        if (!down && pending != null && now - pending >= doubleMs) {
            pendingSingleAt = null
            out += R1Event.Press
        }
        val pd = pendingDoubleAt
        if (!down && pd != null && now - pd >= doubleMs) {
            pendingDoubleAt = null
            out += R1Event.Double
        }
        return out
    }

    /**
     * The gesture was cut off (the window lost the keys, the screen went off): forget it. A hold in progress ends
     * ([R1Event.LongEnd]), so whatever listens closes the microphone exactly once; pending taps are dropped.
     */
    fun reset(): List<R1Event> {
        val out = if (down && longFired) listOf(R1Event.LongEnd) else emptyList()
        down = false; longFired = false; pendingSingleAt = null; pendingDoubleAt = null
        return out
    }

    /** The next time [tick] has something to decide, or null when idle. */
    fun nextDeadline(): Long? = when {
        down && !longFired -> downAt + longMs
        !down && pendingSingleAt != null -> pendingSingleAt!! + doubleMs
        !down && pendingDoubleAt != null -> pendingDoubleAt!! + doubleMs
        else -> null
    }
}
