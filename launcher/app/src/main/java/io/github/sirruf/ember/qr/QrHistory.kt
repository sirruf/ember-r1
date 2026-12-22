package io.github.sirruf.ember.qr

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The last 20 codes the camera read (on the R1 only), newest first: the «QR-коды» list in Photos. */
object QrHistory {
    data class Scan(val raw: String, val at: Long)

    const val MAX = 20
    private val _list = MutableStateFlow<List<Scan>?>(null)

    private fun prefs(c: Context) = c.getSharedPreferences("r1-qr", Context.MODE_PRIVATE)

    fun flow(c: Context): StateFlow<List<Scan>?> { if (_list.value == null) _list.value = read(c); return _list }

    fun all(c: Context): List<Scan> = _list.value ?: read(c).also { _list.value = it }

    /** A code seen again moves to the top (no copies). */
    fun add(c: Context, raw: String, at: Long = System.currentTimeMillis()) {
        val next = (listOf(Scan(raw, at)) + all(c).filterNot { it.raw == raw }).take(MAX)
        _list.value = next
        val arr = JSONArray()
        next.forEach { arr.put(JSONObject().put("raw", it.raw).put("at", it.at)) }
        prefs(c).edit().putString("list", arr.toString()).apply()
    }

    fun delete(c: Context, raw: String) {
        val next = all(c).filterNot { it.raw == raw }
        _list.value = next
        val arr = JSONArray()
        next.forEach { arr.put(JSONObject().put("raw", it.raw).put("at", it.at)) }
        prefs(c).edit().putString("list", arr.toString()).apply()
    }

    private fun read(c: Context): List<Scan> = runCatching {
        val arr = JSONArray(prefs(c).getString("list", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Scan(o.getString("raw"), o.getLong("at")) } }
    }.getOrDefault(emptyList())
}
