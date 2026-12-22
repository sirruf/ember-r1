package io.github.sirruf.ember.map

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Place(val id: Int, val label: String, val lat: Double, val lon: Double, val at: Long)

/**
 * Saved places («парковка», «дом Пети»): put by the assistant (place_save) and always drawn on the map.
 * They live only on the R1.
 */
object Places {
    const val MAX = 100
    private fun prefs(c: Context) = c.getSharedPreferences("r1-places", Context.MODE_PRIVATE)
    private val _list = MutableStateFlow<List<Place>?>(null)

    fun flow(c: Context): StateFlow<List<Place>?> { if (_list.value == null) _list.value = read(c); return _list }
    fun all(c: Context): List<Place> = _list.value ?: read(c).also { _list.value = it }

    private fun read(c: Context): List<Place> = runCatching {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Place(o.getInt("id"), o.getString("l"), o.getDouble("la"), o.getDouble("lo"), o.getLong("at")) } }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<Place>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("l", it.label).put("la", it.lat).put("lo", it.lon).put("at", it.at)) }
        prefs(c).edit().putString("list", a.toString()).apply()
        _list.value = list
    }

    /** Saves a place; one with the same name moves to the new point (the parking spot of today replaces yesterday's). */
    fun add(c: Context, label: String, lat: Double, lon: Double, at: Long = System.currentTimeMillis()): Place {
        val name = label.trim().take(30).ifEmpty { "★" }
        val cur = all(c)
        val same = cur.firstOrNull { it.label.equals(name, ignoreCase = true) }
        val id = same?.id ?: prefs(c).getInt("next", 1).also { prefs(c).edit().putInt("next", it + 1).apply() }
        val p = Place(id, name, lat, lon, at)
        save(c, (cur.filter { it.id != id } + p).takeLast(MAX))
        return p
    }

    /** By id («3») or name; «all» clears every one. */
    fun delete(c: Context, which: String): List<Place> {
        val cur = all(c)
        val gone = if (which.trim().lowercase() in setOf("all", "все", "всё")) cur else listOfNotNull(pick(cur, which))
        if (gone.isNotEmpty()) save(c, cur - gone.toSet())
        return gone
    }

    fun pick(list: List<Place>, which: String): Place? {
        val q = which.trim().lowercase()
        if (q.isEmpty()) return null
        q.toIntOrNull()?.let { id -> list.firstOrNull { it.id == id }?.let { return it } }
        return list.firstOrNull { it.label.lowercase() == q } ?: list.firstOrNull { it.label.lowercase().contains(q) || q.contains(it.label.lowercase()) }
    }
}
