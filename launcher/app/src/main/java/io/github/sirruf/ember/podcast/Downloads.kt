package io.github.sirruf.ember.podcast

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A download: [done] — the file is complete; otherwise [part] of 0..1 (−1 — size not known yet), [failed], [waiting] for Wi-Fi. */
data class Dl(val done: Boolean, val bytes: Long, val part: Float = 0f, val failed: Boolean = false, val waiting: Boolean = false)

/**
 * Episodes kept on the R1 for listening offline. The R1 has no system DownloadManager (Rabbit's image left it out),
 * so the launcher fetches them itself: one at a time, over Wi-Fi (unmetered) only, resuming with HTTP Range after
 * a break or a restart, the CPU kept awake while it runs. Files live in the app's own folder: gone with it.
 * Cleaning: an episode heard to the end is deleted; over [CAP] the oldest downloads go first; «delete all» by hand.
 */
object Downloads {
    const val CAP = 3L shl 30
    private val _state = MutableStateFlow<Map<String, Dl>>(emptyMap())
    val state: StateFlow<Map<String, Dl>> = _state.asStateFlow()
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        scan(); kick()
    }

    private fun dir() = File(app.getExternalFilesDir(null) ?: app.filesDir, "podcasts").apply { mkdirs() }
    private fun name(ep: Episode) = MessageDigest.getInstance("SHA-1").digest(ep.id.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    private fun final(ep: Episode) = File(dir(), name(ep) + ".audio")
    private fun part(ep: Episode) = File(dir(), name(ep) + ".part")
    /** Episode ids waiting or running, in order. */
    private fun prefs() = app.getSharedPreferences("r1-podcast-dl", Context.MODE_PRIVATE)
    private fun queue(): List<String> = prefs().getString("queue", "")!!.split('\n').filter { it.isNotEmpty() }
    private fun setQueue(q: List<String>) = prefs().edit().putString("queue", q.joinToString("\n")).apply()

    /** The complete file of an episode, if downloaded. */
    fun file(ep: Episode): File? = final(ep).takeIf { ::app.isInitialized && it.isFile && it.length() > 0 }

    /** Downloaded episodes (newest download first) whose episode is still known. */
    fun episodes(): List<Episode> {
        val known = Podcasts.state.value.known
        return _state.value.filterValues { it.done }.keys.mapNotNull { known[it] }.sortedByDescending { final(it).lastModified() }
    }

    @Synchronized fun start(ep: Episode) {
        if (file(ep) != null || ep.id in queue()) return
        Podcasts.remember(ep)
        setQueue(queue() + ep.id)
        _state.update { it + (ep.id to Dl(false, part(ep).length(), -1f)) }
        kick()
    }

    @Synchronized fun delete(ep: Episode) {
        if (!::app.isInitialized) return
        setQueue(queue() - ep.id)
        if (current == ep.id) { job?.cancel(); job = null; current = null }
        final(ep).delete(); part(ep).delete()
        _state.update { it - ep.id }
        kick()
    }

    @Synchronized fun deleteAll() {
        setQueue(emptyList())
        job?.cancel(); job = null; current = null
        dir().listFiles()?.forEach { it.delete() }
        _state.value = emptyMap()
    }

    /** Files on disk and the queue → state (after a restart). */
    private fun scan() {
        val byName = Podcasts.state.value.known.values.associateBy { name(it) }
        val q = queue()
        val m = mutableMapOf<String, Dl>()
        dir().listFiles()?.forEach { f ->
            val ep = byName[f.nameWithoutExtension]
            when {
                ep == null -> f.delete() // nothing knows this file any more
                f.extension == "audio" -> m[ep.id] = Dl(true, f.length())
                f.extension == "part" && ep.id !in q -> f.delete()
            }
        }
        q.forEach { id -> if (id !in m) m[id] = Dl(false, byName.values.firstOrNull { it.id == id }?.let { part(it).length() } ?: 0, -1f) }
        _state.value = m
    }

    private fun wifi(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    @Volatile private var current: String? = null

    /** Starts the worker if there is work and none runs. */
    @Synchronized private fun kick() {
        if (job?.isActive == true || queue().isEmpty()) return
        job = scope.launch { work() }
    }

    private suspend fun work() {
        val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val lock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ember:podcast-dl").apply { setReferenceCounted(false) }
        try {
            while (scope.isActive) {
                val id = queue().firstOrNull() ?: break
                val ep = Podcasts.state.value.known[id]
                if (ep == null) { setQueue(queue() - id); _state.update { it - id }; continue }
                if (!wifi()) {
                    _state.update { it + (id to (it[id] ?: Dl(false, 0)).copy(waiting = true)) }
                    lock.release(); delay(30_000); continue
                }
                lock.acquire(60 * 60_000L)
                current = id
                val ok = runCatching { fetch(ep) }.getOrElse { false }
                current = null
                if (id !in queue()) continue // deleted while it ran
                if (ok) {
                    setQueue(queue() - id)
                    val f = final(ep)
                    if (part(ep).renameTo(f)) { f.setLastModified(System.currentTimeMillis()); _state.update { it + (id to Dl(true, f.length())) } }
                    trim()
                } else {
                    val fails = prefs().getInt("fail:$id", 0) + 1
                    if (fails >= 5) {
                        setQueue(queue() - id); part(ep).delete(); prefs().edit().remove("fail:$id").apply()
                        _state.update { it + (id to Dl(false, 0, failed = true)) }
                    } else { prefs().edit().putInt("fail:$id", fails).apply(); lock.release(); delay(15_000L * fails) }
                }
            }
        } finally { lock.release() }
    }

    /** Downloads into the .part file, continuing it. True — complete. */
    private fun fetch(ep: Episode): Boolean {
        var url = ep.url
        val part = part(ep)
        repeat(6) {
            val have = part.length()
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "EMBER-R1/1.0 (podcasts)")
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) { url = URL(URL(url), c.getHeaderField("Location") ?: return false).toString(); return@repeat }
                if (code == 416) return have > 0 // already whole
                if (code != 200 && code != 206) return false
                val append = code == 206
                val total = c.getHeaderFieldLong("Content-Length", -1).let { if (it > 0) it + (if (append) have else 0) else -1 }
                var got = if (append) have else 0L
                var shown = 0L
                c.inputStream.use { inp ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (current != ep.id) return false // cancelled
                            if (!wifi()) return false
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); got += n
                            if (got - shown > 512 * 1024) {
                                shown = got
                                _state.update { it + (ep.id to Dl(false, got, if (total > 0) got.toFloat() / total else -1f)) }
                            }
                        }
                    }
                }
                return total <= 0 || got >= total
            } finally { c.disconnect() }
        }
        return false
    }

    /** Over [CAP]: the oldest downloads go (never the one playing). */
    private fun trim() {
        val playing = PodcastPlayer.state.value.episode?.id
        val eps = episodes().reversed().toMutableList()
        fun total() = _state.value.values.filter { it.done }.sumOf { it.bytes }
        while (total() > CAP && eps.isNotEmpty()) {
            val e = eps.removeAt(0)
            if (e.id != playing) delete(e)
        }
    }

    fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f ".format(b / (1L shl 30).toDouble()) + io.github.sirruf.ember.ui.t("common.gb")
        else -> "${maxOf(1, b shr 20)} " + io.github.sirruf.ember.ui.t("common.mb")
    }
}
