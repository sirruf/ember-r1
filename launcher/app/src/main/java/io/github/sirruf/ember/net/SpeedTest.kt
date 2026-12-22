package io.github.sirruf.ember.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

enum class SpeedPhase { Idle, Ping, Down, Up, Done, Failed }

/** One run: [via] — wifi/cell; latency in ms; speeds in Mbit/s; [mb] — how much data it took. */
data class SpeedState(val phase: SpeedPhase = SpeedPhase.Idle, val via: String = "", val pingMs: Int? = null, val jitterMs: Int? = null,
                      val down: Double? = null, val up: Double? = null, val mb: Double = 0.0, val at: Long = 0)

/**
 * A plain speed test against Cloudflare's speed endpoints (speed.cloudflare.com, the nearest Cloudflare site; the R1's
 * server is behind Cloudflare too). Each part stops after [PART_MS] or its bytes, so a slow line costs little time and
 * a fast one little data. Nothing about the R1 goes there but the requests themselves.
 */
object SpeedTest {
    private const val BASE = "https://speed.cloudflare.com"
    private const val PART_MS = 7_000L
    private const val DOWN_BYTES = 25_000_000
    private const val UP_BYTES = 10_000_000

    private val _state = MutableStateFlow(SpeedState())
    val state: StateFlow<SpeedState> = _state

    fun via(c: Context): String {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return ""
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            else -> "other"
        }
    }

    private fun open(path: String) = (URL(BASE + path).openConnection() as HttpURLConnection).apply {
        connectTimeout = 6_000; readTimeout = 8_000; useCaches = false
        setRequestProperty("User-Agent", "R1")
    }

    /** Jitter as speed tests give it: the mean step between one latency and the next. */
    fun jitter(ms: List<Int>): Int = if (ms.size < 2) 0 else ms.zipWithNext { a, b -> kotlin.math.abs(a - b) }.average().toInt()

    /** Mbit/s from bytes over ms. */
    fun mbps(bytes: Long, ms: Long): Double = if (ms <= 0) 0.0 else bytes * 8.0 / ms / 1000.0

    suspend fun run(c: Context) = withContext(Dispatchers.IO) {
        if (_state.value.phase in setOf(SpeedPhase.Ping, SpeedPhase.Down, SpeedPhase.Up)) return@withContext
        var s = SpeedState(SpeedPhase.Ping, via(c), at = System.currentTimeMillis())
        _state.value = s
        var used = 0L
        try {
            // Latency: the time to the first byte of an empty answer, a few times; the middle one and the spread.
            val pings = (1..6).map {
                coroutineContext.ensureActive()
                val t0 = System.nanoTime()
                open("/__down?bytes=0").run { inputStream.use { it.read() }; disconnect() }
                ((System.nanoTime() - t0) / 1_000_000).toInt()
            }.drop(1) // the first pays for DNS and TLS
            s = s.copy(pingMs = pings.sorted()[pings.size / 2], jitterMs = jitter(pings), phase = SpeedPhase.Down); _state.value = s

            // Download: as much as comes in PART_MS.
            run {
                val conn = open("/__down?bytes=$DOWN_BYTES")
                val buf = ByteArray(64 * 1024); var got = 0L
                val t0 = System.currentTimeMillis(); var last = t0
                conn.inputStream.use { inp ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = inp.read(buf); if (n < 0) break
                        got += n
                        val now = System.currentTimeMillis()
                        if (now - last > 300) { last = now; _state.value = s.copy(down = mbps(got, now - t0), mb = (used + got) / 1e6) }
                        if (now - t0 > PART_MS) break
                    }
                }
                conn.disconnect()
                used += got
                s = s.copy(down = mbps(got, System.currentTimeMillis() - t0), mb = used / 1e6, phase = SpeedPhase.Up); _state.value = s
            }

            // Upload: chunks of zeros until PART_MS or UP_BYTES.
            run {
                val conn = open("/__up").apply { doOutput = true; requestMethod = "POST"; setFixedLengthStreamingMode(UP_BYTES); setRequestProperty("Content-Type", "application/octet-stream") }
                val buf = ByteArray(64 * 1024); var sent = 0L
                val t0 = System.currentTimeMillis(); var last = t0
                try {
                    conn.outputStream.use { out ->
                        while (sent < UP_BYTES) {
                            coroutineContext.ensureActive()
                            val n = minOf(buf.size.toLong(), UP_BYTES - sent).toInt()
                            out.write(buf, 0, n); sent += n
                            val now = System.currentTimeMillis()
                            if (now - last > 300) { last = now; _state.value = s.copy(up = mbps(sent, now - t0), mb = (used + sent) / 1e6) }
                            if (now - t0 > PART_MS) break
                        }
                    }
                } catch (_: java.io.IOException) { /* stopped early on purpose: the length was promised in full */ }
                val ms = System.currentTimeMillis() - t0
                runCatching { conn.disconnect() }
                used += sent
                s = s.copy(up = mbps(sent, ms), mb = used / 1e6, phase = SpeedPhase.Done); _state.value = s
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) { _state.value = s.copy(phase = SpeedPhase.Idle); throw e }
            _state.value = s.copy(phase = SpeedPhase.Failed, mb = used / 1e6)
        }
    }
}
