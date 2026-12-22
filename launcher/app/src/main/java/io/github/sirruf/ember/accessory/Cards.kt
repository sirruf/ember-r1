package io.github.sirruf.ember.accessory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A card read by the Flipper: [band] «nfc» or «rfid», [type] («Mifare Classic 1K», «EM4100»), [id] its number
 * in hex (empty when the kind has none to give), [detail] what else the reader said. Only the number and kind:
 * nothing to copy a card with.
 */
data class CardRead(val band: String, val type: String, val id: String, val detail: String, val at: Long, val name: String = "") {
    /** One card is one number in its band; with no number, its kind. */
    val key: String get() = if (id.isNotBlank()) "$band:$id" else "$band:$type"
    fun json(): JSONObject = JSONObject().put("band", band).put("type", type).put("id", id).put("detail", detail).put("at", at).put("name", name)
    companion object {
        fun of(o: JSONObject) = CardRead(o.getString("band"), o.getString("type"), o.optString("id"), o.optString("detail"), o.optLong("at"), o.optString("name"))
    }
}

/** [flipper]: the cards saved on the Flipper itself (NFC / 125 kHz «Saved»), their kind and number only. */
data class CardState(val phase: AirPhase = AirPhase.Off, val rfid: Boolean = false, val reads: List<CardRead> = emptyList(),
                     val error: AirError? = null, val flipper: List<CardRead> = emptyList())

/** Reads this session, and the cards kept on the R1 (until «Хранилище» with its PIN takes them over). */
object Cards {
    private val _saved = MutableStateFlow<List<CardRead>>(emptyList())
    val saved: StateFlow<List<CardRead>> = _saved.asStateFlow()
    private var prefs: android.content.SharedPreferences? = null

    fun init(c: Context) {
        if (prefs != null) return
        prefs = c.applicationContext.getSharedPreferences("r1-cards", Context.MODE_PRIVATE)
        _saved.value = runCatching { JSONArray(prefs!!.getString("cards", "[]")).let { a -> (0 until a.length()).map { CardRead.of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
    }

    /** A «c» line from EMBER Card: c, band, type, id, detail. */
    fun read(p: List<String>, now: Long): CardRead? {
        if (p.size < 3 || p[0] != "c") return null
        return CardRead(p[1], p[2].trim().ifBlank { "?" }, p.getOrNull(3).orEmpty().trim(), p.drop(4).joinToString(" ").trim().trim('·', ' '), now)
    }

    /** Newest on top; the same card again moves up. */
    fun add(list: List<CardRead>, r: CardRead): List<CardRead> = (listOf(r) + list.filter { it.key != r.key }).take(20)

    fun keep(r: CardRead, name: String) {
        val next = listOf(r.copy(name = name.trim().ifBlank { r.type })) + _saved.value.filter { it.key != r.key }
        _saved.value = next; save()
    }

    fun forget(r: CardRead) { _saved.value = _saved.value.filter { it.key != r.key }; save() }

    /** The band last chosen: 125 kHz or NFC. */
    var rfid: Boolean
        get() = prefs?.getBoolean("rfid", false) ?: false
        set(v) { prefs?.edit()?.putBoolean("rfid", v)?.apply() }

    fun isSaved(r: CardRead) = _saved.value.any { it.key == r.key }

    private fun save() = prefs?.edit()?.putString("cards", JSONArray().also { a -> _saved.value.forEach { a.put(it.json()) } }.toString())?.apply()

    /**
     * A card file saved on the Flipper (.nfc in /ext/nfc, .rfid in /ext/lfrfid) → its kind and number under the file's
     * name. Only those lines are read; whatever else the file holds stays where it is.
     */
    fun fromFile(file: String, text: String): CardRead? {
        val v = text.lines().associate { l -> l.substringBefore(':').trim() to l.substringAfter(':', "").trim() }
        val name = file.substringAfterLast('/').substringBeforeLast('.')
        val hex = { s: String? -> s.orEmpty().replace(" ", "").uppercase().takeIf { h -> h.isNotEmpty() && h.all { it in "0123456789ABCDEF" } } }
        return when {
            file.endsWith(".nfc") -> CardRead("nfc", v["Device type"].orEmpty().ifBlank { "NFC" }, hex(v["UID"]) ?: return null, "", 0, name)
            file.endsWith(".rfid") -> CardRead("rfid", v["Key type"] ?: return null, hex(v["Data"]) ?: return null, "", 0, name)
            else -> null
        }
    }

    /** The name this card is known by: kept on the R1 first, then saved on the Flipper; null — a new one. */
    fun known(r: CardRead, flipper: List<CardRead>): CardRead? =
        _saved.value.firstOrNull { it.key == r.key } ?: flipper.firstOrNull { it.key == r.key }

    /** «04A1B2C3» → «04:A1:B2:C3». */
    fun pretty(id: String): String = id.chunked(2).joinToString(":")
}
