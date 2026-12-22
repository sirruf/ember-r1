package io.github.sirruf.ember.tools

import android.content.Context
import org.json.JSONArray

/**
 * Long-term memory of the assistant: short facts about the person. Lives only on the R1 and goes with every chat
 * request (the server keeps nothing). «Запомни…» / «забудь…» by voice, and facts the chat compaction keeps.
 */
object Memory {
    const val MAX = 60
    private fun prefs(c: Context) = c.getSharedPreferences("r1-memory", Context.MODE_PRIVATE)

    fun all(c: Context): List<String> = runCatching {
        val a = JSONArray(prefs(c).getString("facts", "[]")); (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<String>) =
        prefs(c).edit().putString("facts", JSONArray().also { a -> list.forEach { a.put(it) } }.toString()).apply()

    /** Adds new facts (case-insensitive repeats skipped); the oldest go when over [MAX]. Returns what was added. */
    fun add(c: Context, facts: List<String>): List<String> {
        val cur = all(c)
        val known = cur.map { it.lowercase() }.toMutableSet()
        val added = facts.map { it.trim().take(200) }.filter { it.isNotEmpty() && known.add(it.lowercase()) }
        if (added.isNotEmpty()) save(c, (cur + added).takeLast(MAX))
        return added
    }

    /** Forgets facts that mention any of the words of [about] («all» — everything). Returns what was forgotten. */
    fun forget(c: Context, about: String): List<String> {
        val cur = all(c)
        val q = about.trim().lowercase()
        if (q == "all" || q == "всё" || q == "все") { save(c, emptyList()); return cur }
        val words = q.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.map { it.take(maxOf(3, it.length - 2)) } // crude stem
        val gone = cur.filter { f -> val l = f.lowercase(); l.contains(q) || words.any { l.contains(it) } }
        if (gone.isNotEmpty()) save(c, cur - gone.toSet())
        return gone
    }

    fun clear(c: Context) = save(c, emptyList())
}
