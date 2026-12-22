package io.github.sirruf.ember.tools

import io.github.sirruf.ember.ui.t
import android.content.Context
import io.github.sirruf.ember.focus.Focus
import io.github.sirruf.ember.focus.FocusPhase
import io.github.sirruf.ember.focus.FocusState
import io.github.sirruf.ember.netrunner.Signal
import io.github.sirruf.ember.netrunner.SignalKind
import io.github.sirruf.ember.recorder.RecStatus
import io.github.sirruf.ember.recorder.Recorder
import io.github.sirruf.ember.recorder.Recording
import io.github.sirruf.ember.recorder.Recordings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the app tools need from the view model: the controllers it owns and the screen. */
interface AppHub {
    /** Opens an app on the screen; an error text when it cannot. */
    fun open(app: String): String?
    fun setBrightness(percent: Int): Int
    fun wifiStatus(): String
    fun setWifi(on: Boolean): String
    fun btStatus(): String
    fun setBt(on: Boolean): String
    /** Asks the server, installs nothing. */
    suspend fun updateCheck(): String
    /** Netrunner: listens [seconds] (unless its screen already does) and gives what it heard. */
    suspend fun listen(seconds: Int): List<Signal>
    fun flipperStatus(): String
    fun flipperAir(): String
    fun flipperCards(): String
    fun recStart(): Boolean
    fun recStop()
    /** stream_record: start / stop / status of recording what plays. */
    fun streamRec(action: String, minutes: Int): String
    /** device_location: a fix (fresh or up to 10 min old) as a line for the model; null — none. */
    suspend fun locate(): android.location.Location?
    /** map_show: opens the map on these points. */
    fun showMap(pins: List<io.github.sirruf.ember.ui.MapPin>)
    /** map_route: from here (or [from]) to [to]; shows it and gives the summary for the model. */
    suspend fun route(to: io.github.sirruf.ember.ui.MapPin, mode: String, from: Pair<Double, Double>?): String
    /** The last fix without waiting for satellites; null — none lately. */
    suspend fun lastFix(): android.location.Location?
}

/** rec_*, focus_*, system, air_scan, photo_look, qr_read, open_app, flipper_* (server/r1server/chat.py APP_TOOLS, FLIPPER_TOOLS). */
object AppTools {
    /** photo_look puts this before the file path; the view model sends that photo to the model as the next message. */
    const val PHOTO = "photo:"

    internal fun pin(lat: Double, lon: Double, label: String): io.github.sirruf.ember.ui.MapPin? =
        if (lat.isNaN() || lon.isNaN() || lat !in -85.0..85.0 || lon !in -180.0..180.0) null
        else io.github.sirruf.ember.ui.MapPin(lat, lon, label.trim().take(30))

    /** map_show's points: «points» [{lat, lon, label}] (up to 10), or one «lat»/«lon»/«label». */
    internal fun mapPins(args: JSONObject): List<io.github.sirruf.ember.ui.MapPin> {
        val arr = args.optJSONArray("points")
        if (arr != null) return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o ->
            pin(o.optDouble("lat", Double.NaN), o.optDouble("lon", Double.NaN), o.optString("label")) } }.take(10)
        return listOfNotNull(pin(args.optDouble("lat", Double.NaN), args.optDouble("lon", Double.NaN), args.optString("label")))
    }

    /** «3 Парковка — 55.75580, 37.61730, 1.2 км от тебя, сохранено 20.12 14:05». */
    fun placeList(list: List<io.github.sirruf.ember.map.Place>, me: Pair<Double, Double>?, zone: java.time.ZoneId): String {
        if (list.isEmpty()) return t("apptools.no_saved_places")
        val f = java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm")
        return list.joinToString("\n") { p ->
            val d = me?.let { (la, lo) -> io.github.sirruf.ember.ui.distBearing(la, lo, p.lat, p.lon).first }?.let { m ->
                if (m < 1000) t("apptools.m_away", "m" to m.toInt()) else t("apptools.1f_km_away").format(java.util.Locale.ROOT, m / 1000) } ?: ""
            "id ${p.id} ${p.label} — %.5f, %.5f".format(java.util.Locale.ROOT, p.lat, p.lon) + d +
                t("apptools.saved") + java.time.Instant.ofEpochMilli(p.at).atZone(zone).format(f)
        }
    }

    /** What map_route tells the model: «пешком 1.1 км, 15 мин. Шаги: 1) …». */
    fun routeLine(r: io.github.sirruf.ember.ui.MapRoute): String {
        val how = when (r.mode) { "car" -> t("apptools.by_car"); "bike" -> t("apptools.by_bike"); else -> t("apptools.on_foot") }
        val km = if (r.distanceM < 1000) t("apptools.m", "distancem" to r.distanceM) else t("common.1f_km").format(java.util.Locale.ROOT, r.distanceM / 1000.0)
        val min = (r.durationS + 59) / 60
        val time = if (min < 60) t("apptools.min", "min" to min) else t("common.h_min", "h" to min / 60, "m" to min % 60)
        val steps = r.steps.take(8).mapIndexed { i, s -> "${i + 1}) $s" }.joinToString("; ")
        return t("apptools.route_on_the_map", "how" to how, "km" to km, "time" to time) + if (steps.isNotEmpty()) t("apptools.steps") + steps else ""
    }

    /** «широта 55.75580, долгота 37.61730, точность ±12 м, 3 мин назад (gps)». */
    fun locationLine(l: android.location.Location, now: Long = System.currentTimeMillis()): String =
        locationLine(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null, ((now - l.time) / 60_000).coerceAtLeast(0), l.provider ?: "")

    internal fun locationLine(lat: Double, lon: Double, accuracy: Float?, minutesAgo: Long, provider: String): String {
        val acc = accuracy?.let { t("apptools.accuracy_m", "n" to it.toInt()) } ?: ""
        val ago = if (minutesAgo < 1) t("common.now") else t("apptools.min_ago", "minutesago" to minutesAgo)
        return t("apptools.latlon").format(java.util.Locale.ROOT, lat, lon) +
            "$acc, $ago" + (if (provider.isNotEmpty()) " ($provider)" else "")
    }

    suspend fun run(c: Context, name: String, args: JSONObject, hub: AppHub, zone: ZoneId = ZoneId.systemDefault()): String = withContext(Dispatchers.Main) {
        when (name) {
            "rec_start" -> if (hub.recStart()) t("apptools.recording") else t("apptools.already_recording")
            "rec_stop" -> if (Recorder.live.value == null) t("apptools.nothing_was_recording") else { hub.recStop(); t("apptools.recording_stopped_transcription_starts") }
            "stream_record" -> hub.streamRec(args.optString("action", "start"), args.optInt("minutes", 60).coerceIn(1, io.github.sirruf.ember.recorder.StreamRec.MAX_MIN))
            "rec_list" -> { Recordings.load(c); recList(Recordings.list.value, zone) }
            "rec_read" -> {
                Recordings.load(c)
                val r = pickRecording(Recordings.list.value, args.optString("which")) ?: return@withContext "такой записи нет"
                recText(r, zone)
            }
            "focus_start" -> {
                val s = Focus.state.value
                if (s.phase != FocusPhase.Idle) return@withContext t("apptools.focus_is_already_on") + focusText(s, System.currentTimeMillis())
                args.optInt("minutes", 0).takeIf { it > 0 }?.let { m ->
                    if (m !in 5..90) return@withContext t("apptools.error_a_round_is")
                    Focus.setMinutes(c, m)
                }
                Focus.start(c)
                t("apptools.focus_min_of_work", "workmin" to Focus.state.value.workMin)
            }
            "focus_control" -> {
                val s = Focus.state.value
                if (s.phase == FocusPhase.Idle) return@withContext t("apptools.focus_is_off")
                when (args.optString("action")) {
                    "pause" -> if (s.paused) t("apptools.already_paused") else { Focus.pause(c); t("apptools.focus_paused") }
                    "resume" -> if (!s.paused) t("apptools.focus_is_already_running") else { Focus.resume(c); t("apptools.focus_resumed") }
                    "stop" -> { Focus.reset(c); t("apptools.focus_stopped") }
                    else -> t("apptools.error_pause_resume_or")
                }
            }
            "focus_status" -> focusText(Focus.state.value, System.currentTimeMillis())
            "set_brightness" -> {
                val p = args.optInt("percent", -1)
                if (p !in 5..100) t("apptools.error_brightness_5_100") else t("apptools.brightness", "p" to hub.setBrightness(p))
            }
            "ui_sounds" -> {
                val want = args.optBoolean("on", true)
                if (io.github.sirruf.ember.audio.Sfx.enabled(c) != want) io.github.sirruf.ember.audio.Sfx.toggle(c)
                if (want) t("apptools.interface_sounds_on") else t("apptools.interface_sounds_off")
            }
            "wifi" -> if (args.has("on")) hub.setWifi(args.optBoolean("on")) else hub.wifiStatus()
            "bluetooth" -> if (args.has("on")) hub.setBt(args.optBoolean("on")) else hub.btStatus()
            "update_check" -> hub.updateCheck()
            "air_scan" -> airReport(hub.listen(args.optInt("seconds", 8).coerceIn(3, 20)))
            "photo_look" -> photo(c, args.optInt("which", 1))?.let { PHOTO + it.absolutePath } ?: t("apptools.no_such_photo_in")
            "qr_read" -> {
                val f = photo(c, args.optInt("which", 1)) ?: return@withContext t("apptools.no_such_photo_in")
                withContext(Dispatchers.Default) { qrIn(f) }?.let { t("apptools.the_qr_code_says") + it.take(1500) } ?: t("apptools.no_qr_code_in")
            }
            "open_app" -> hub.open(args.optString("app")) ?: t("apptools.opened")
            "flipper_status" -> hub.flipperStatus()
            "flipper_air" -> hub.flipperAir()
            "flipper_card" -> hub.flipperCards()
            "map_show" -> {
                val pins = mapPins(args)
                if (pins.isEmpty()) t("apptools.error_points_needed_points")
                else { hub.showMap(pins); t("apptools.map_opened_points", "pins" to pins.size) }
            }
            "place_save" -> {
                val label = args.optString("label").trim()
                if (label.isEmpty()) return@withContext t("apptools.error_what_to_call")
                val at = pin(args.optDouble("lat", Double.NaN), args.optDouble("lon", Double.NaN), label)?.let { it.lat to it.lon }
                    ?: hub.locate()?.let { it.latitude to it.longitude }
                    ?: return@withContext t("apptools.no_position_no_gps")
                val p = io.github.sirruf.ember.map.Places.add(c, label, at.first, at.second)
                hub.showMap(listOf(io.github.sirruf.ember.ui.MapPin(p.lat, p.lon, p.label)))
                t("apptools.place_saved_on_the", "label" to p.label, "id" to p.id).format(java.util.Locale.ROOT, p.lat, p.lon)
            }
            "place_list" -> placeList(io.github.sirruf.ember.map.Places.all(c), hub.lastFix()?.let { it.latitude to it.longitude }, zone)
            "place_delete" -> io.github.sirruf.ember.map.Places.delete(c, args.optString("which")).let { gone ->
                if (gone.isEmpty()) t("apptools.no_such_place") else t("apptools.deleted") + gone.joinToString(", ") { it.label }
            }
            "map_route" -> {
                val to = pin(args.optDouble("to_lat", Double.NaN), args.optDouble("to_lon", Double.NaN), args.optString("label"))
                    ?: return@withContext t("apptools.error_to_lat_and")
                val from = pin(args.optDouble("from_lat", Double.NaN), args.optDouble("from_lon", Double.NaN), "")?.let { it.lat to it.lon }
                hub.route(to, args.optString("mode", "foot").takeIf { it in setOf("foot", "bike", "car") } ?: "foot", from)
            }
            "device_location" -> hub.locate()?.let { locationLine(it) }
                ?: t("apptools.no_position_gps_got")
            else -> t("common.error_no_such_tool")
        }
    }

    private val at = DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.forLanguageTag("ru"))
    private fun whenOf(r: Recording, zone: ZoneId) = Instant.ofEpochMilli(r.id).atZone(zone).format(at)

    fun recList(list: List<Recording>, zone: ZoneId): String =
        if (list.isEmpty()) "записей нет" else list.take(8).mapIndexed { i, r ->
            "${i + 1}. ${whenOf(r, zone)}, ${Recordings.duration(r.ms)}: " + r.title.ifBlank { "без заголовка" } + when (r.status) {
                RecStatus.Done -> ""; RecStatus.Failed -> " (расшифровка не удалась)"; else -> " (расшифровывается)"
            }
        }.joinToString("\n")

    /** A number is the place in the list (1 — newest), words match the title or the summary, empty — the newest. */
    fun pickRecording(list: List<Recording>, which: String): Recording? {
        val q = which.trim().lowercase()
        if (q.isEmpty()) return list.firstOrNull()
        q.toIntOrNull()?.let { return list.getOrNull(it - 1) }
        // Stems, so Russian endings do not matter: «сметой» finds «Смета», «подрядчика» — «подрядчиком».
        val words = q.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.map { it.take(maxOf(4, it.length - 2)) }
        return list.map { r -> r to words.count { w -> (r.title + " " + r.summary).lowercase().contains(w) } }
            .filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }

    fun recText(r: Recording, zone: ZoneId): String = buildString {
        append(r.title.ifBlank { "Запись" }).append(" (").append(whenOf(r, zone)).append(", ").append(Recordings.duration(r.ms)).append(")")
        if (r.status != RecStatus.Done) append(if (r.status == RecStatus.Failed) "; расшифровка не удалась" else "; ещё расшифровывается")
        if (r.summary.isNotBlank()) append("\nВыжимка: ").append(r.summary)
        if (r.todo.isNotEmpty()) append("\nЗадачи: ").append(r.todo.joinToString("; "))
        if (r.text.isNotBlank()) append("\nРасшифровка: ").append(r.text.take(2500))
    }

    fun focusText(s: FocusState, now: Long): String {
        if (s.phase == FocusPhase.Idle) return "фокус не идёт; раунд ${s.workMin} мин"
        val left = (s.remaining(now) + 59_999) / 60_000
        val what = if (s.phase == FocusPhase.Work) "работа, раунд ${s.round} из ${s.rounds}" else "перерыв перед раундом ${s.round}"
        return what + ", осталось $left мин" + if (s.paused) " (пауза)" else ""
    }

    /** Trackers first (and which are away from their owners), then Wi-Fi by strength, then how many Bluetooth things. No addresses. */
    fun airReport(signals: List<Signal>): String {
        val tags = signals.filter { it.kind == SignalKind.Tag }
        val wifi = signals.filter { it.kind == SignalKind.Wifi }.sortedByDescending { it.rssi }
        val ble = signals.count { it.kind == SignalKind.Ble }
        return buildString {
            if (tags.isEmpty()) append("меток-трекеров рядом не слышно")
            else {
                append("метки рядом: ").append(tags.joinToString { t -> "${t.name} (${t.detail.substringBefore(" · ").lowercase()}, ${t.rssi} dBm)" })
                if (tags.any { io.github.sirruf.ember.ui.saysKey(it.detail, "trackers.away_from_owner") }) append(". Метка вдали от хозяина: если она давно рядом с тобой, это может быть слежка")
            }
            append(";\nWi-Fi: ")
            append(if (wifi.isEmpty()) "сетей не слышно" else "${wifi.size} сетей, сильнее всех: " + wifi.take(5).joinToString { "${it.name.ifBlank { "скрытая" }} (${it.rssi} dBm)" })
            append(";\nBluetooth: $ble устройств")
        }
    }

    private fun photo(c: Context, which: Int): File? = io.github.sirruf.ember.ui.Photos.list(c).getOrNull((which.coerceAtLeast(1)) - 1)

    /** The QR in a photo, read at two sizes (a big photo hides a small code from the binarizer). */
    private fun qrIn(f: File): String? {
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { b ->
            o.inSampleSize = maxOf(1, maxOf(b.outWidth, b.outHeight) / 1600)
        })
        val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath, o) ?: return null
        val dec = io.github.sirruf.ember.qr.QrDecoder()
        for (scale in listOf(1f, .5f)) {
            val b = if (scale == 1f) bmp else android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val luma = ByteArray(px.size) { i -> val p = px[i]; (((p shr 16 and 0xff) * 77 + (p shr 8 and 0xff) * 150 + (p and 0xff) * 29) shr 8).toByte() }
            dec.decode(luma, b.width, b.height)?.let { return it }
        }
        return null
    }

    /** Netrunner listening for the assistant: its own short scan when the screen is not scanning. */
    suspend fun scanFor(n: io.github.sirruf.ember.netrunner.Netrunner, seconds: Int): List<Signal> = withContext(Dispatchers.Main) {
        val mine = !n.isRunning
        if (mine) n.start()
        try { delay(seconds * 1000L); n.signals.value } finally { if (mine) n.stop() }
    }
}
