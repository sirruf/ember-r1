package io.github.sirruf.ember.tools

import io.github.sirruf.ember.ui.t
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Tools the chat model can call; they run here on the R1 (the server only passes calls through).
 * Names and arguments match TOOLS in server/r1server/chat.py. Each returns a short text for the model.
 */
/** What the radio tools need from the app (catalogue lives on our server, volume in the view model). */
interface RadioTools {
    suspend fun search(name: String, country: String, tag: String): List<io.github.sirruf.ember.radio.Station>
    fun click(id: String)
    fun setVolume(percent: Int)
    fun volume(): Int
}

private val AppToolNames = setOf("stream_record", "rec_start", "rec_stop", "rec_list", "rec_read", "focus_start", "focus_control", "focus_status",
    "set_brightness", "ui_sounds", "wifi", "bluetooth", "update_check", "air_scan", "photo_look", "qr_read", "open_app",
    "flipper_status", "flipper_air", "flipper_card", "device_location", "map_show", "map_route", "place_save", "place_list", "place_delete")

object DeviceTools {
    private val ru = Locale.forLanguageTag("ru")
    private val hm = DateTimeFormatter.ofPattern("HH:mm")

    suspend fun run(c: Context, name: String, args: JSONObject, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault(), radio: RadioTools? = null,
                    mesh: MeshLink? = null, podcasts: PodcastSource? = null, apps: AppHub? = null): String = runCatching {
        if (name in PhoneTools.NAMES) return PhoneTools.run(c, name, args, zone)
        if (name in AppToolNames) return AppTools.run(c, name, args, apps ?: return t("devicetools.error_not_available"), zone)
        if (name.startsWith("podcast_")) return PodcastTools.run(name, args, podcasts ?: return t("devicetools.error_podcasts_not_available"), zone)
        if (name.startsWith("mesh_")) return MeshTools.run(name, args, mesh ?: return t("devicetools.no_mesh_node_paired"), zone)
        if (name.startsWith("radio_record")) return recPlanTool(c, name, args, radio ?: return t("devicetools.error_radio_not_available"), now, zone)
        if (name.startsWith("radio_") || name == "set_volume") return radioTool(name, args, radio ?: return t("devicetools.error_radio_not_available"))
        when (name) {
            "memory_save" -> {
                val f = args.optString("fact").trim()
                if (f.isEmpty()) t("devicetools.error_empty_fact")
                else if (Memory.add(c, listOf(f)).isEmpty()) t("devicetools.already_remember", "f" to f) else t("devicetools.remembered", "f" to f)
            }
            "memory_forget" -> Memory.forget(c, args.optString("about")).let { gone ->
                if (gone.isEmpty()) t("devicetools.nothing_like_that_in") else t("devicetools.forgot") + gone.joinToString("; ")
            }
            "memory_list" -> Memory.all(c).let { if (it.isEmpty()) t("devicetools.memory_is_empty") else it.joinToString("; ") }
            "note_save" -> Notes.add(c, args.optString("text"))?.let { t("devicetools.note_saved_id", "id" to it.id) } ?: t("devicetools.error_empty_note")
            "note_list" -> Notes.find(c, args.optString("query")).take(15).let { found ->
                if (found.isEmpty()) t("devicetools.no_notes_found")
                else found.joinToString("\n") { n ->
                    val at = Instant.ofEpochMilli(n.at).atZone(zone).toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    "id ${n.id} ($at): ${n.text.take(300)}"
                }
            }
            "note_delete" -> Notes.delete(c, args.optInt("id", -1))?.let { t("devicetools.note_deleted", "text" to it.text.take(80)) } ?: t("devicetools.no_such_note")
            "device_time" -> {
                val off = zone.rules.getOffset(Instant.now())
                now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm, EEEE", ru)) + ", часовой пояс $zone (UTC$off)"
            }
            "set_alarm" -> {
                if (args.has("date") || args.has("in_days")) return t("devicetools.error_an_alarm_is")
                val t = parseTime(args.optString("time")) ?: return t("devicetools.error_time_must_be")
                val at = nextAt(now, t)
                val a = Alarms.add(c, at.atZone(zone).toInstant().toEpochMilli(), args.optString("label").take(60), timer = false)
                t("devicetools.alarm_set_for_id", "hm" to t.format(hm), "day" to dayWord(now.toLocalDate(), at.toLocalDate()), "date" to at.toLocalDate(), "id" to a.id)
            }
            "set_reminder" -> {
                val text = args.optString("text").trim().take(120)
                if (text.isEmpty()) return t("devicetools.error_remind_about_what")
                val at = reminderAt(now, args.optInt("in_minutes", 0), args.optInt("in_days", 0), args.optString("date"), args.optString("time"))
                    .getOrElse { return t("devicetools.error") + it.message }
                Alarms.add(c, at.atZone(zone).toInstant().toEpochMilli(), text, timer = false, reminder = true)
                t("devicetools.will_remind_at", "text" to text, "day" to dayWord(now.toLocalDate(), at.toLocalDate()), "date" to at.toLocalDate(), "hm" to at.format(hm))
            }
            "list_alarms" -> (Alarms.list(c).map { describe(it, now, zone) } + io.github.sirruf.ember.recorder.RecPlans.load(c).map { planText(it, now, zone) })
                .joinToString("; ").ifEmpty { t("devicetools.no_alarms_timers_or") }
            "cancel_alarm" -> {
                val w = args.optString("time").trim()
                val gone = if (w.equals("all", true) || w == "все") Alarms.cancel(c) { true }
                else {
                    val t = parseTime(w) ?: return t("devicetools.error_time_must_be_2")
                    Alarms.cancel(c) { !it.timer && LocalDateTime.ofInstant(Instant.ofEpochMilli(it.at), zone).toLocalTime().withSecond(0).withNano(0) == t }
                }
                if (gone.isEmpty()) t("devicetools.no_such_alarm") else t("devicetools.cancelled") + gone.joinToString { describe(it, now, zone) }
            }
            "set_timer" -> {
                val sec = args.optInt("minutes") * 60L + args.optInt("seconds")
                if (sec <= 0 || sec > 24 * 3600) return t("devicetools.error_from_1_second")
                val at = System.currentTimeMillis() + sec * 1000
                Alarms.add(c, at, args.optString("label").take(60), timer = true)
                t("devicetools.timer_for_min_s", "m" to sec / 60, "s" to sec % 60, "hm" to LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone).format(hm))
            }
            "battery_status" -> {
                val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val pct = i?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) }
                val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                "заряд ${pct ?: "?"}%, " + if (plugged) t("devicetools.charging") else t("devicetools.not_charging")
            }
            else -> t("common.error_no_such_tool")
        }
    }.getOrElse { t("devicetools.error_2", "message" to (it.message ?: it.javaClass.simpleName)) }

    private suspend fun radioTool(name: String, args: JSONObject, r: RadioTools): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        val p = io.github.sirruf.ember.radio.RadioPlayer
        when (name) {
            "radio_play" -> {
                val q = listOf("name", "country", "tag").associateWith { args.optString(it).trim() }
                if (q.values.all { it.isEmpty() }) {
                    if (p.resume()) t("devicetools.playing", "name" to p.state.value.station?.name) else t("devicetools.error_no_last_station")
                } else {
                    var found = r.search(q.getValue("name"), q.getValue("country").uppercase(), q.getValue("tag").lowercase())
                    // A genre said as a name («включи джаз») or a too narrow mix: try the name as a tag, then without the country.
                    if (found.isEmpty() && q.getValue("name").isNotEmpty() && q.getValue("tag").isEmpty()) found = r.search("", q.getValue("country").uppercase(), q.getValue("name").lowercase())
                    if (found.isEmpty() && q.getValue("country").isNotEmpty()) found = r.search(q.getValue("name"), "", q.getValue("tag").lowercase())
                    found = io.github.sirruf.ember.radio.Genres.rank(found, q.getValue("tag"))
                    val st = found.firstOrNull() ?: return@withContext t("common.nothing_found")
                    p.play(st); r.click(st.id)
                    t("devicetools.playing", "name" to st.name) + listOf(st.country, st.tags.substringBefore(',')).filter { it.isNotBlank() }.joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" } +
                        if (found.size > 1) t("devicetools.also_found") + found.drop(1).take(4).joinToString { it.name } else ""
                }
            }
            "radio_stop" -> { p.stop(); t("devicetools.radio_off") }
            "radio_sleep" -> {
                val m = args.optInt("minutes", -1)
                when {
                    m == 0 -> { p.sleepIn(0); t("common.sleep_timer_off") }
                    m !in 1..240 -> t("common.error_minutes_1_240")
                    !p.state.value.playing -> t("devicetools.error_the_radio_is")
                    else -> { p.sleepIn(m); t("devicetools.the_radio_fades_out", "m" to m) }
                }
            }
            "radio_status" -> p.state.value.let { s ->
                when {
                    s.station == null -> t("devicetools.the_radio_has_not")
                    !s.playing -> t("devicetools.radio_off_last_station", "name" to s.station.name)
                    else -> t("devicetools.playing", "name" to s.station.name) + (s.track?.let { t("devicetools.now", "x" to it) } ?: "") + t("devicetools.volume", "volume" to r.volume()) +
                        (p.sleepLeftMin()?.let { t("devicetools.sleep_timer_min", "x" to it) } ?: "")
                }
            }
            "radio_favorite" -> p.state.value.station?.let { st ->
                if (p.isFavorite(st)) t("devicetools.is_already_a_favourite", "name" to st.name) else { p.toggleFavorite(st); t("devicetools.added_to_favourites", "name" to st.name) }
            } ?: t("devicetools.error_nothing_is_playing")
            "set_volume" -> {
                val v = args.optInt("percent", -1)
                if (v !in 0..100) t("devicetools.error_volume_0_100") else { r.setVolume(v); t("devicetools.volume_2", "volume" to r.volume()) }
            }
            else -> t("common.error_no_such_tool")
        }
    }

    /** radio_record_at / radio_record_list / radio_record_cancel: recordings of a station by the clock (RecPlans). */
    private suspend fun recPlanTool(c: Context, name: String, args: JSONObject, r: RadioTools, now: LocalDateTime, zone: ZoneId): String {
        val plans = io.github.sirruf.ember.recorder.RecPlans
        return when (name) {
            "radio_record_at" -> {
                val minutes = args.optInt("minutes", 60)
                if (minutes !in 1..io.github.sirruf.ember.recorder.StreamRec.MAX_MIN) return t("devicetools.error_1_minutes", "max" to io.github.sirruf.ember.recorder.StreamRec.MAX_MIN)
                val at = reminderAt(now, args.optInt("in_minutes", 0), args.optInt("in_days", 0), args.optString("date"), args.optString("time"))
                    .getOrElse { return t("devicetools.error") + it.message }
                val q = args.optString("station").trim()
                val playing = io.github.sirruf.ember.radio.RadioPlayer.state.value.station
                val st = if (q.isEmpty()) playing ?: return t("devicetools.error_which_station_to")
                    else r.search(q, "", "").let { found -> found.firstOrNull { it.name.equals(q, true) } ?: found.firstOrNull() }
                        ?: r.search("", "", q.lowercase()).firstOrNull() ?: return t("devicetools.station_not_found", "q" to q)
                val p = plans.add(c, at.atZone(zone).toInstant().toEpochMilli(), minutes, st)
                    ?: return t("devicetools.error_another_recording_is")
                t("devicetools.will_record", "name" to st.name) + planText(p, now, zone).substringAfter(" · ") + t("devicetools.then_a_transcript_and")
            }
            "radio_record_list" -> plans.load(c).joinToString("\n") { "id ${it.id}: " + planText(it, now, zone) }.ifEmpty { t("devicetools.no_scheduled_recordings") }
            "radio_record_cancel" -> {
                val w = args.optString("id").trim()
                val gone = if (w.equals("all", true) || w == "все") plans.cancel(c) { true } else plans.cancel(c) { it.id.toString() == w }
                if (gone.isEmpty()) t("devicetools.no_such_recording") else t("devicetools.cancelled") + gone.joinToString { planText(it, now, zone) }
            }
            else -> t("common.error_no_such_tool")
        }
    }

    fun planText(p: io.github.sirruf.ember.recorder.RecPlan, now: LocalDateTime, zone: ZoneId): String {
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(p.at), zone)
        return t("devicetools.recording_at_min", "name" to p.station.name, "day" to dayWord(now.toLocalDate(), at.toLocalDate()), "hm" to at.format(hm), "minutes" to p.minutes)
    }

    /** "7:30", "07:30", "7.30", "730" → 07:30. */
    fun parseTime(s: String): LocalTime? {
        val m = Regex("""^\s*(\d{1,2})[:.\s]?(\d{2})\s*$""").find(s) ?: Regex("""^\s*(\d{1,2})\s*$""").find(s)
        val h = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return null
        val min = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        return if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
    }

    /** The next moment with this clock time: today if still ahead, else tomorrow. */
    /** When a reminder rings: in N minutes, or on a day (in N days or a date) at a time (09:00 if none), or the next such time. */
    fun reminderAt(now: LocalDateTime, minutes: Int, days: Int, date: String?, time: String?): Result<LocalDateTime> = runCatching {
        val at = if (minutes > 0) now.plusMinutes(minutes.toLong()) else {
            val day = if (days in 1..366) now.toLocalDate().plusDays(days.toLong())
                else date?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: error(t("devicetools.date_must_be_yyyy")) }
            val t = time?.trim()?.takeIf { it.isNotEmpty() }?.let { parseTime(it) ?: error(t("devicetools.time_must_be_hh")) }
            when {
                day != null -> day.atTime(t ?: LocalTime.of(9, 0))
                t != null -> nextAt(now, t)
                else -> error(t("devicetools.a_time_a_date"))
            }
        }
        if (!at.isAfter(now)) error(t("devicetools.that_time_has_passed"))
        at
    }

    fun nextAt(now: LocalDateTime, t: LocalTime): LocalDateTime {
        val today = now.toLocalDate().atTime(t)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    private fun dayWord(today: LocalDate, d: LocalDate) = when (d) {
        today -> t("common.today")
        today.plusDays(1) -> t("common.tomorrow")
        today.plusDays(2) -> t("devicetools.the_day_after_tomorrow")
        else -> d.format(DateTimeFormatter.ofPattern("d MMMM, EEEE", io.github.sirruf.ember.ui.I18n.lang.locale))
    }

    fun describe(a: Alarm, now: LocalDateTime, zone: ZoneId): String {
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(a.at), zone)
        val what = when { a.reminder -> t("devicetools.reminder"); a.timer -> t("devicetools.timer_until"); else -> t("devicetools.alarm") }
        return "$what ${at.format(hm)} ${dayWord(now.toLocalDate(), at.toLocalDate())}" + (a.label.takeIf { it.isNotBlank() }?.let { " «$it»" } ?: "")
    }
}
