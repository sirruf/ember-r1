package io.github.sirruf.ember.recorder

import android.content.Context
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

enum class RecStatus { Recorded, Transcribing, Summarizing, Done, Failed }

data class Recording(
    val id: Long, val ms: Long, val status: RecStatus = RecStatus.Recorded,
    val done: Int = 0, val total: Int = 0,
    val title: String = "", val summary: String = "", val todo: List<String> = emptyList(),
    /** Recognized pieces so far, in order (a stopped transcription goes on from here). */
    val parts: List<String> = emptyList(), val error: String? = null,
    /** Recorded from the radio or a podcast: «Радио · KEXP»; empty — the mic. */
    val source: String = "",
) {
    val text: String get() = parts.filter { it.isNotBlank() }.joinToString(" ")
}

/** What the server is asked: the clean text of one piece, a summary of the whole. */
interface RecServer {
    suspend fun speech(pcm: ByteArray): String
    /** Null: the server has no summaries (older, or no model) — the recording is kept without one. */
    suspend fun summary(text: String): Triple<String, String, List<String>>?
}

/**
 * Recordings and their transcription: the audio cut into pieces of at most [PIECE_S] seconds (the server's
 * limit is 30), each cut at the quietest moment of the last seconds so no word is split; silent pieces are
 * skipped. Then a title, a summary and the to-dos; a note with them goes to «Заметки».
 */
object Recordings {
    const val PIECE_S = 28
    const val LOOK_S = 6

    private val _list = MutableStateFlow<List<Recording>>(emptyList())
    val list: StateFlow<List<Recording>> = _list.asStateFlow()
    private val lock = Mutex()
    private var loaded = false

    private fun meta(c: Context, id: Long) = File(Recorder.dir(c), "$id.json")

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        _list.value = Recorder.dir(c).listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            runCatching { fromJson(JSONObject(f.readText())) }.getOrNull()
        }.sortedByDescending { it.id }
    }

    fun get(id: Long) = _list.value.firstOrNull { it.id == id }

    private fun put(c: Context, r: Recording) {
        meta(c, r.id).writeText(toJson(r).toString())
        _list.value = (_list.value.filter { it.id != r.id } + r).sortedByDescending { it.id }
    }

    fun added(c: Context, id: Long, source: String = "") {
        load(c)
        val f = Recorder.pcm(c, id)
        if (!f.exists() || f.length() < Recorder.RATE) { f.delete(); return } // under half a second: nothing
        put(c, Recording(id, f.length() / 2 * 1000 / Recorder.RATE, source = source))
    }

    fun delete(c: Context, id: Long) {
        Recorder.pcm(c, id).delete(); meta(c, id).delete()
        _list.value = _list.value.filter { it.id != id }
    }

    /** Transcribes (or goes on with) one recording; the note text when done, null otherwise. */
    suspend fun process(c: Context, id: Long, server: RecServer): String? = lock.withLock {
        withContext(Dispatchers.IO) {
            var r = get(id) ?: return@withContext null
            if (r.status == RecStatus.Done) return@withContext null
            val file = Recorder.pcm(c, id)
            if (!file.exists()) { put(c, r.copy(status = RecStatus.Failed, error = t("recordings.no_audio"))); return@withContext null }
            val pieces = pieces(file)
            r = r.copy(status = RecStatus.Transcribing, total = pieces.size, done = r.parts.size.coerceAtMost(pieces.size), error = null)
            put(c, r)
            try {
                RandomAccessFile(file, "r").use { raf ->
                    for (i in r.parts.size until pieces.size) {
                        val (from, to) = pieces[i]
                        val bytes = ByteArray(((to - from) * 2).toInt())
                        raf.seek(from * 2); raf.readFully(bytes)
                        val text = if (rms(bytes) < SILENCE) "" else server.speech(bytes)
                        r = r.copy(parts = r.parts + text, done = i + 1)
                        put(c, r)
                    }
                }
                r = r.copy(status = RecStatus.Summarizing); put(c, r)
                val text = r.text
                val s = if (text.isBlank()) null else runCatching { server.summary(text) }.getOrNull()
                val title = s?.first?.takeIf { it.isNotBlank() } ?: text.split(' ').take(6).joinToString(" ").ifBlank { t("recordings.silence") }
                r = r.copy(status = RecStatus.Done, title = title, summary = s?.second.orEmpty(), todo = s?.third.orEmpty())
                put(c, r)
                note(r)
            } catch (e: Exception) {
                put(c, r.copy(status = RecStatus.Failed, error = e.message?.take(80) ?: e.javaClass.simpleName))
                null
            }
        }
    }

    /** «◉ Планёрка · 12 мин» over the summary and the to-dos: what «Заметки» keep (the full text stays here). */
    fun note(r: Recording): String = buildString {
        append("◉ ").append(r.title).append(" · ").append(duration(r.ms))
        if (r.source.isNotBlank()) append(" · ").append(r.source)
        if (r.summary.isNotBlank()) append('\n').append(r.summary)
        r.todo.forEach { append("\n• ").append(it) }
        if (r.summary.isBlank() && r.todo.isEmpty()) append('\n').append(r.text.take(600))
    }.take(1900)

    fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s < 60) t("recordings.s", "s" to s) else if (s < 3600) t("recordings.min", "m" to s / 60) else t("common.h_min", "h" to s / 3600, "m" to s % 3600 / 60)
    }

    private fun pieces(f: File): List<Pair<Long, Long>> {
        val total = f.length() / 2
        val out = mutableListOf<Pair<Long, Long>>()
        RandomAccessFile(f, "r").use { raf ->
            var pos = 0L
            val max = PIECE_S * Recorder.RATE.toLong()
            while (pos < total) {
                if (total - pos <= max) { out += pos to total; break }
                val look = LOOK_S * Recorder.RATE
                val bytes = ByteArray(look * 2)
                raf.seek((pos + max - look) * 2); raf.readFully(bytes)
                val cut = pos + max - look + quietest(bytes)
                out += pos to cut
                pos = cut
            }
        }
        return out
    }

    /** The middle of the quietest 300 ms of [pcm] (16-bit LE samples), as a sample offset. */
    fun quietest(pcm: ByteArray): Int {
        val n = pcm.size / 2
        val win = Recorder.RATE * 3 / 10
        if (n <= win) return n / 2
        var best = 0; var bestE = Double.MAX_VALUE
        var i = 0
        while (i + win <= n) {
            var e = 0.0
            var j = i
            while (j < i + win) { val v = sample(pcm, j); e += v.toDouble() * v; j += 4 }
            if (e < bestE) { bestE = e; best = i }
            i += win / 3
        }
        return best + win / 2
    }

    private fun sample(b: ByteArray, i: Int): Int = (b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)

    fun rms(pcm: ByteArray): Double {
        val n = pcm.size / 2
        if (n == 0) return 0.0
        var s = 0.0
        var i = 0
        while (i < n) { val v = sample(pcm, i); s += v.toDouble() * v; i += 2 }
        return sqrt(s / ((n + 1) / 2)) / 32768.0
    }

    private const val SILENCE = 0.004

    private fun toJson(r: Recording) = JSONObject().put("id", r.id).put("ms", r.ms).put("status", r.status.name)
        .put("done", r.done).put("total", r.total).put("title", r.title).put("summary", r.summary)
        .put("todo", JSONArray(r.todo)).put("parts", JSONArray(r.parts)).put("error", r.error ?: "").put("source", r.source)

    private fun fromJson(o: JSONObject): Recording {
        val list = { k: String -> o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty() }
        // Interrupted mid-way (the app was restarted): it can go on.
        val st = RecStatus.valueOf(o.getString("status")).let { if (it == RecStatus.Transcribing || it == RecStatus.Summarizing) RecStatus.Failed else it }
        return Recording(o.getLong("id"), o.getLong("ms"), st, o.optInt("done"), o.optInt("total"), o.optString("title"),
            o.optString("summary"), list("todo"), list("parts"), o.optString("error").ifBlank { null }.let { if (st == RecStatus.Failed) it ?: t("recordings.interrupted") else it },
            o.optString("source"))
    }
}
