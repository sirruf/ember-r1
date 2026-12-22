package io.github.sirruf.ember.qr

import io.github.sirruf.ember.mesh.MeshCodec
import io.github.sirruf.ember.net.R1Protocol
import io.github.sirruf.ember.wifi.WifiCredentials
import io.github.sirruf.ember.wifi.WifiQr

/** What a QR seen by the camera is, and so what pressing the button does with it. */
sealed interface QrAction {
    val raw: String
    data class Wifi(override val raw: String, val c: WifiCredentials) : QrAction
    /** A Meshtastic channel link (meshtastic.org/e/#…): the named channels in it, as raw ChannelSettings. */
    data class MeshChannels(override val raw: String, val channels: List<MeshCodec.SharedChannel>) : QrAction
    /** Pairing with a EMBER server (the QR of its owner page, or «R1P-XXXXX-XXXXX»): it changes the server, so it asks first. */
    data class Pair(override val raw: String, val host: String) : QrAction
    /** Sign-in to a server's owner page ([base] — its address): the R1 shows the page's number and asks. */
    data class WebLogin(override val raw: String, val base: String, val id: String) : QrAction
    /** A place: geo:, or a Google / Apple Maps link with coordinates. */
    data class Place(override val raw: String, val lat: Double, val lon: Double, val label: String) : QrAction
    /** A contact card (vCard, MECARD): it goes to the notes. */
    data class Contact(override val raw: String, val name: String, val phone: String) : QrAction
    /** A calendar event (iCal VEVENT): a reminder at its time, after a second press. */
    data class Event(override val raw: String, val title: String, val at: Long) : QrAction
    data class Link(override val raw: String) : QrAction
    data class Text(override val raw: String) : QrAction

    /** For the «Что в QR» screen and the history: ССЫЛКА / ТЕКСТ / КОД and the rest. */
    val kind: String get() = when (this) {
        is Wifi -> "wifi"; is MeshChannels -> "mesh"; is Pair -> "pair"; is WebLogin -> "login"; is Place -> "place"; is Contact -> "contact"; is Event -> "event"
        is Link -> "link"; is Text -> if (raw.trim().matches(Regex("[0-9A-Za-z\\-]{4,40}")) && raw.any { it.isDigit() }) "code" else "text"
    }

    companion object {
        fun of(raw: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): QrAction {
            WifiQr.parse(raw)?.let { return Wifi(raw, it) }
            MeshCodec.channelLink(raw)?.let { return MeshChannels(raw, it) }
            pair(raw)?.let { return it }
            webLogin(raw)?.let { return it }
            place(raw)?.let { return it }
            contact(raw)?.let { return it }
            event(raw, zone)?.let { return it }
            if (Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(raw.trim())) return Link(raw.trim())
            return Text(raw)
        }

        private fun webLogin(raw: String): WebLogin? = Regex("^(https?://[^/?#\\s]+)/login#([A-Za-z0-9_-]{16,64})$").find(raw.trim())
            ?.let { WebLogin(raw, it.groupValues[1], it.groupValues[2]) }

        private fun pair(raw: String): Pair? {
            val t = raw.trim()
            val looks = (t.startsWith("{") && t.contains("\"code\"")) || Regex("^R1P[- ]?[A-Z0-9]{5}[- ]?[A-Z0-9]{5}(@\\S+)?$", RegexOption.IGNORE_CASE).matches(t)
            if (!looks) return null
            val p = R1Protocol.parsePairInput(t) ?: return null
            return Pair(raw, p.url.removePrefix("https://"))
        }

        private val num = "(-?\\d{1,3}(?:\\.\\d+)?)"

        private fun place(raw: String): Place? {
            val t = raw.trim()
            fun ok(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0
            fun query(name: String) = Regex("[?&]$name=([^&]+)").find(t)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            Regex("^geo:$num,$num", RegexOption.IGNORE_CASE).find(t)?.let { m ->
                val lat = m.groupValues[1].toDouble(); val lon = m.groupValues[2].toDouble()
                val label = Regex("\\(([^)]+)\\)").find(t)?.groupValues?.get(1)
                    ?: query("q")?.takeIf { !Regex("^$num,$num$").matches(it) } ?: ""
                return if (ok(lat, lon)) Place(raw, lat, lon, label) else null
            }
            if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
            val host = t.substringAfter("://").substringBefore('/').lowercase()
            val maps = host.contains("maps.apple.") || host.contains("maps.google.") || (host.contains("google.") && t.contains("/maps")) || host == "goo.gl"
            if (!maps) return null
            val pair = Regex("@$num,$num").find(t)?.groupValues
                ?: listOf("ll", "sll", "q", "query", "daddr").firstNotNullOfOrNull { k -> query(k)?.let { Regex("^$num,$num$").find(it.trim())?.groupValues } }
                ?: return null
            val lat = pair[1].toDouble(); val lon = pair[2].toDouble()
            val label = query("q")?.takeIf { !Regex("^$num,$num$").matches(it.trim()) } ?: query("name") ?: ""
            return if (ok(lat, lon)) Place(raw, lat, lon, label) else null
        }

        private fun contact(raw: String): Contact? {
            val t = raw.trim()
            if (t.startsWith("MECARD:", true)) {
                fun f(k: String) = Regex("(?:^MECARD:|;)$k:([^;]*)", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.trim().orEmpty()
                val name = f("N").split(',').reversed().joinToString(" ").trim()
                return Contact(raw, name, f("TEL")).takeIf { it.name.isNotBlank() || it.phone.isNotBlank() }
            }
            if (!t.startsWith("BEGIN:VCARD", true)) return null
            val lines = t.lines().map { it.trim() }
            fun v(k: String) = lines.firstOrNull { it.uppercase().startsWith("$k:") || it.uppercase().startsWith("$k;") }?.substringAfter(':')?.trim().orEmpty()
            val name = v("FN").ifBlank { v("N").split(';').filter { it.isNotBlank() }.reversed().joinToString(" ") }
            return Contact(raw, name, v("TEL")).takeIf { it.name.isNotBlank() || it.phone.isNotBlank() }
        }

        private fun event(raw: String, zone: java.time.ZoneId): Event? {
            val t = raw.trim()
            if (!t.contains("BEGIN:VEVENT", true)) return null
            val lines = t.lines().map { it.trim() }
            fun v(k: String) = lines.firstOrNull { it.uppercase().startsWith("$k:") || it.uppercase().startsWith("$k;") }?.substringAfter(':')?.trim().orEmpty()
            val start = v("DTSTART").ifBlank { return null }
            val at = runCatching {
                when {
                    start.endsWith("Z") -> java.time.LocalDateTime.parse(start.dropLast(1), java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
                        .atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                    start.contains("T") -> java.time.LocalDateTime.parse(start, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
                        .atZone(zone).toInstant().toEpochMilli()
                    else -> java.time.LocalDate.parse(start, java.time.format.DateTimeFormatter.BASIC_ISO_DATE).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
                }
            }.getOrNull() ?: return null
            return Event(raw, v("SUMMARY").ifBlank { "QR" }, at)
        }
    }
}
