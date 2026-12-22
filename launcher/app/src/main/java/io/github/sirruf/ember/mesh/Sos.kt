package io.github.sirruf.ember.mesh

import io.github.sirruf.ember.ui.t
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** MESH SOS: what goes out, where, and what counts as an answer. */
object Sos {
    const val REPEAT_MS = 5 * 60_000L

    /** Every channel the node has (the public one and groups); just the primary when none is known yet. */
    fun targets(s: MeshState): List<String> = s.channels.map { "c:${it.index}" }.ifEmpty { listOf("c:0") }

    /** «SOS! Ворон: нужна помощь · 55.75120,37.61840 ±6 м · бат 64% · 21:42» — under 200 bytes. */
    fun text(name: String, lat: Double?, lon: Double?, accuracy: Int?, battery: Int?, at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val where = if (lat != null && lon != null) String.format(Locale.US, "%.5f,%.5f", lat, lon) + (accuracy?.let { t("sos.m", "x" to it) } ?: "")
            else t("sos.no_position")
        val time = Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
        val t = listOfNotNull(t("sos.sos_needs_help", "name" to name.take(30)), where,
            battery?.let { t("sos.bat", "x" to it) }, time).joinToString(" · ")
        return if (t.toByteArray().size <= MeshClient.MAX_BYTES) t else t.take(90)
    }

    /** «✓ Ворон: я в порядке · 55.75120,37.61840 ±6 м · бат 64% · 21:42» — under 200 bytes. */
    fun okText(name: String, lat: Double?, lon: Double?, accuracy: Int?, battery: Int?, at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val where = if (lat != null && lon != null) String.format(Locale.US, "%.5f,%.5f", lat, lon) + (accuracy?.let { t("sos.m", "x" to it) } ?: "") else null
        val time = Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
        val t = listOfNotNull(t("sos.im_ok", "name" to name.take(30)), where,
            battery?.let { t("sos.bat", "x" to it) }, time).joinToString(" · ")
        return if (t.toByteArray().size <= MeshClient.MAX_BYTES) t else t.take(90)
    }

    /** «Отбой: Ворон — ложная тревога, помощь не нужна · 21:42»: the SOS was cancelled by hand. */
    fun falseText(name: String, at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
        val t = io.github.sirruf.ember.ui.t("sos.false.text", "name" to name.take(30), "time" to time)
        return if (t.toByteArray().size <= MeshClient.MAX_BYTES) t else t.take(90)
    }

    /**
     * An answer stops the repeats: a direct message, anything in a group channel, or in the public one a text that
     * names us or says SOS (the public channel has chatter that is not about us).
     */
    fun isAnswer(s: MeshState, m: MeshMsg): Boolean {
        if (m.mine) return false
        if (m.key.startsWith("d:")) return true
        val primary = s.channels.firstOrNull { it.primary }?.index ?: 0
        if (m.key != "c:$primary") return true
        val me = s.me
        val t = m.text.lowercase()
        return "sos" in t || "сос" in t || listOfNotNull(me?.label, me?.longName).filter { it.length >= 2 }.any { it.lowercase() in t }
    }
}
