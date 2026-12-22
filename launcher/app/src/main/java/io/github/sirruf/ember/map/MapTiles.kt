package io.github.sirruf.ember.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tan

/** Web Mercator in «world pixels»: the whole world is 256·2^zoom wide. */
object Merc {
    const val TILE = 256.0
    const val MAX_LAT = 85.05112878
    fun x(lon: Double, zoom: Double) = (lon + 180.0) / 360.0 * TILE * Math.pow(2.0, zoom)
    fun y(lat: Double, zoom: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return (1.0 - ln(tan(r) + 1.0 / kotlin.math.cos(r)) / PI) / 2.0 * TILE * Math.pow(2.0, zoom)
    }
    fun lon(x: Double, zoom: Double) = x / (TILE * Math.pow(2.0, zoom)) * 360.0 - 180.0
    fun lat(y: Double, zoom: Double): Double {
        val n = PI - 2.0 * PI * y / (TILE * Math.pow(2.0, zoom))
        return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n))))
    }
    /** Metres in one world pixel at [lat]. */
    fun metresPerPx(lat: Double, zoom: Double) = 40075016.686 * kotlin.math.cos(Math.toRadians(lat)) / (TILE * Math.pow(2.0, zoom))
}

data class TileKey(val z: Int, val x: Int, val y: Int) {
    override fun toString() = "$z/$x/$y"
}

/**
 * Tiles for the map: decoded ones in memory, the server's gzip bytes on disk (cache/map/<lang>/z/x/y.gz, kept
 * [FRESH_MS]), the rest asked from our server a few at a time ([fetcher], set by the view model). [version] changes
 * when new tiles arrive, so the screen redraws then and only then.
 */
object MapTiles {
    private const val MEMORY = 40
    private const val BATCH = 8
    private const val FRESH_MS = 14L * 24 * 3600_000
    private const val DISK_MAX = 150L * 1024 * 1024

    @Volatile var fetcher: (suspend (List<TileKey>, String) -> Map<String, ByteArray?>)? = null
    @Volatile var dir: File? = null
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    /** Fetches failed lately (no server or no network): the screen says so. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mem = object : LinkedHashMap<String, MvtTile>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MvtTile>?) = size > MEMORY
    }
    private val pending = HashSet<String>()
    private val failed = HashMap<String, Long>()

    private fun id(k: TileKey, lang: String) = "$lang/$k"

    /** The tile if it is decoded already; otherwise null, and it is loaded (disk, then server) in the background. */
    fun get(k: TileKey, lang: String): MvtTile? = synchronized(mem) { mem[id(k, lang)] }

    /** Loads what is missing of [keys] (the visible tiles, most wanted first). */
    fun want(keys: List<TileKey>, lang: String) {
        val now = System.currentTimeMillis()
        val need = synchronized(mem) {
            keys.filter { k -> val i = id(k, lang); i !in mem && i !in pending && (failed[i]?.let { now - it > 30_000 } ?: true) }
                .onEach { pending += id(it, lang) }
        }
        if (need.isEmpty()) return
        scope.launch {
            val fromNet = ArrayList<TileKey>()
            for (k in need) {
                val f = file(k, lang)
                val t = f?.takeIf { it.exists() && now - it.lastModified() < FRESH_MS }?.let { runCatching { decodeGz(it.readBytes()) }.getOrNull() }
                if (t != null) put(k, lang, t) else fromNet += k
            }
            if (need.size != fromNet.size) _version.value++
            for (batch in fromNet.chunked(BATCH)) fetch(batch, lang)
        }
    }

    private suspend fun fetch(batch: List<TileKey>, lang: String) {
        val got = runCatching { fetcher?.invoke(batch, lang) ?: emptyMap() }
            .onFailure { android.util.Log.w("EmberMap", "tiles failed: $it") }.getOrNull()
        val now = System.currentTimeMillis()
        _offline.value = got == null
        for (k in batch) {
            val gz = got?.get(k.toString())
            val t = gz?.let { b -> runCatching { decodeGz(b) }.getOrNull() }
            if (t != null) {
                file(k, lang)?.let { f -> runCatching { f.parentFile?.mkdirs(); f.writeBytes(gz) } }
                put(k, lang, t)
            } else synchronized(mem) { pending -= id(k, lang); failed[id(k, lang)] = now }
        }
        _version.value++
        prune()
    }

    private fun put(k: TileKey, lang: String, t: MvtTile) = synchronized(mem) {
        mem[id(k, lang)] = t; pending -= id(k, lang); failed -= id(k, lang)
    }

    private fun file(k: TileKey, lang: String) = dir?.let { File(it, "$lang/${k.z}/${k.x}/${k.y}.gz") }

    private fun decodeGz(b: ByteArray): MvtTile =
        Mvt.decode(if (b.size == 0) b else java.util.zip.GZIPInputStream(b.inputStream()).use { it.readBytes() })

    private var lastPrune = 0L
    private fun prune() {
        val d = dir ?: return
        val now = System.currentTimeMillis()
        if (now - lastPrune < 10 * 60_000) return
        lastPrune = now
        val files = d.walkTopDown().filter { it.isFile }.toList()
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= DISK_MAX * 8 / 10) break
            total -= f.length(); f.delete()
        }
    }
}
