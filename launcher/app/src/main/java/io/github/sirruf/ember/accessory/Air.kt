package io.github.sirruf.ember.accessory

enum class AirPhase { Off, Installing, Starting, On }
enum class AirError { NoLink, Install, Busy, Start, Frequency }

/**
 * A decoded Sub-GHz signal: [title] is the decoder's first line («Princeton 24bit»), [detail] the rest («Key:0x…»).
 * The same signal heard again (same text) counts up instead of adding a row.
 */
data class AirSignal(val key: String, val title: String, val detail: String, val freq: Long, val rssi: Int, val count: Int, val seen: Long)

data class AirState(
    val phase: AirPhase = AirPhase.Off,
    val freq: Long = 433_920_000,
    val am: Boolean = true,
    /** The level at the antenna now, dBm. */
    val rssi: Float? = null,
    val signals: List<AirSignal> = emptyList(),
    val error: AirError? = null,
)

object Air {
    /** Frequencies the wheel steps through (Hz): the common remotes, sensors and the ISM bands. */
    val FREQS = listOf(300_000_000L, 315_000_000L, 318_000_000L, 390_000_000L, 418_000_000L, 433_075_000L,
        433_920_000L, 434_420_000L, 868_350_000L, 915_000_000L)
    const val MAX = 60

    fun signal(text: String, freq: Long, rssi: Int, now: Long): AirSignal {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        return AirSignal(lines.joinToString("|"), lines.firstOrNull() ?: "?", lines.drop(1).joinToString(" · "), freq, rssi, 1, now)
    }

    /** Newest on top; a repeat moves up and counts. */
    fun add(list: List<AirSignal>, s: AirSignal): List<AirSignal> {
        val old = list.firstOrNull { it.key == s.key }
        val next = (if (old != null) s.copy(count = old.count + 1) else s)
        return (listOf(next) + list.filter { it.key != s.key }).take(MAX)
    }

    fun mhz(hz: Long): String = "%d.%02d".format(hz / 1_000_000, (hz % 1_000_000) / 10_000)

    fun step(freq: Long, by: Int): Long {
        val i = FREQS.indexOf(freq).let { if (it < 0) FREQS.indexOf(433_920_000L) else it }
        return FREQS[(i + by).mod(FREQS.size)]
    }
}
