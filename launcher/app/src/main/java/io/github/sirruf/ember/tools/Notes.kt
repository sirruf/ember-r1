package io.github.sirruf.ember.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Note(val id: Int, val at: Long, val text: String)

/**
 * The person's notes: dictated on the Notes screen (hold the button), typed there, or asked of the assistant
 * («запиши: …»). Live only on the R1, newest first.
 */
object Notes {
    const val MAX = 300
    const val MAX_LEN = 2000
    private fun prefs(c: Context) = c.getSharedPreferences("r1-notes", Context.MODE_PRIVATE)

    private val _list = MutableStateFlow<List<Note>?>(null)

    /** Every change lands here, so the Notes screen and the assistant's tools stay in step. */
    fun flow(c: Context): StateFlow<List<Note>?> { if (_list.value == null) _list.value = read(c); return _list }

    fun all(c: Context): List<Note> = _list.value ?: read(c).also { _list.value = it }

    private fun read(c: Context): List<Note> = runCatching {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Note(o.getInt("id"), o.getLong("at"), o.getString("t")) } }
    }.getOrDefault(emptyList()).sortedByDescending { it.at }

    private fun save(c: Context, list: List<Note>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("at", it.at).put("t", it.text)) }
        prefs(c).edit().putString("list", a.toString()).apply()
        _list.value = list
    }

    /** Adds a note (blank ones are not kept); the oldest go when over [MAX]. */
    fun add(c: Context, text: String, at: Long = System.currentTimeMillis()): Note? {
        val t = text.trim().take(MAX_LEN)
        if (t.isEmpty()) return null
        val id = prefs(c).getInt("next", 1).also { prefs(c).edit().putInt("next", it + 1).apply() }
        val n = Note(id, at, t)
        save(c, (listOf(n) + all(c)).take(MAX))
        return n
    }

    fun delete(c: Context, id: Int): Note? {
        val cur = all(c)
        val gone = cur.firstOrNull { it.id == id } ?: return null
        save(c, cur - gone)
        return gone
    }

    /** Notes that mention [query] (any of its words, crude stem), newest first; blank — all. */
    fun find(c: Context, query: String): List<Note> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all(c)
        val words = q.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.map { it.take(maxOf(3, it.length - 2)) }
        return all(c).filter { n -> val l = n.text.lowercase(); l.contains(q) || words.any { l.contains(it) } }
    }
}
