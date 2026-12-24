package io.github.sirruf.ember.net

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64

data class Pairing(val url: String, val deviceId: String, val expiresAt: Long, val serverKeyId: String)

class HttpError(val status: Int, val code: String) : IOException("HTTP $status $code")

/**
 * Talks to r1-server (protocol r1-v2): every request is signed by the Keystore key, its body and the
 * reply are encrypted for the server key received at pairing. The device key never leaves Keystore.
 */
class R1Client(context: Context) {
    private val prefs = context.getSharedPreferences("r1-pairing", Context.MODE_PRIVATE)
    private val random = SecureRandom()

    /** The device key of the current pairing. Its alias alternates (r1-device ↔ r1-device-b) so a new pairing makes
     *  its key next to the old one: a failed pairing (no network, an expired code) leaves the old pairing working. */
    @Volatile private var keyAlias: String = prefs.getString("key_alias", null) ?: ALIAS_A
    @Volatile private var key = DeviceKey(keyAlias)

    fun pairing(): Pairing? {
        val url = prefs.getString("url", null) ?: return null
        val id = prefs.getString("device_id", null) ?: return null
        val serverKey = prefs.getString("server_key", null) ?: return null // r1-v1 pairings must pair again
        if (!key.exists()) return null
        return Pairing(url, id, prefs.getLong("expires_at", 0), R1Crypto.fingerprint(Base64.getUrlDecoder().decode(serverKey)))
    }

    suspend fun pair(input: R1Protocol.PairInput): Pairing = withContext(Dispatchers.IO) {
        val newAlias = if (keyAlias == ALIAS_A) ALIAS_B else ALIAS_A
        val newKey = DeviceKey(newAlias)
        val spki = newKey.regenerate()
        val body = JSONObject()
            .put("code", input.code)
            .put("public_key", R1Protocol.b64u(spki))
            .put("name", "R1 · ${Build.MODEL}")
            .toString().toByteArray()
        try {
            val res = JSONObject(request(input.url, "POST", "/v1/pair", body, emptyMap()).body)
            val serverKey = res.getString("server_key")
            val serverSpki = Base64.getUrlDecoder().decode(serverKey)
            R1Crypto.publicKey(serverSpki) // must parse
            val keyId = R1Crypto.fingerprint(serverSpki)
            // QR pairing: the server key must be the one the QR names (no one in the middle swapped it).
            if (input.serverKeyPin != null && input.serverKeyPin != keyId) throw HttpError(0, "server_key_mismatch")
            val p = Pairing(input.url, res.getString("device_id"), res.optLong("expires_at"), keyId)
            prefs.edit()
                .putString("url", p.url).putString("device_id", p.deviceId)
                .putLong("expires_at", p.expiresAt).putString("server_key", serverKey)
                .putString("key_alias", newAlias)
                .commit()
            key.delete()
            keyAlias = newAlias; key = newKey
            p
        } catch (e: Exception) {
            newKey.delete(); throw e // the old pairing stays
        }
    }

    fun forget() {
        prefs.edit().clear().apply()
        DeviceKey(ALIAS_A).delete(); DeviceKey(ALIAS_B).delete()
        keyAlias = ALIAS_A; key = DeviceKey(ALIAS_A)
    }

    /** A signed, encrypted request. Returns the decrypted reply. */
    suspend fun signed(method: String, path: String, json: JSONObject? = null, readTimeoutMs: Int = 15_000): JSONObject = withContext(Dispatchers.IO) {
        val p = pairing() ?: throw HttpError(0, "not_paired")
        val serverKey = R1Crypto.publicKey(Base64.getUrlDecoder().decode(prefs.getString("server_key", null)))
        val ts = System.currentTimeMillis() / 1000
        val nonce = R1Protocol.b64u(ByteArray(18).also(random::nextBytes))
        val eph = R1Crypto.ephemeral()
        val ephB64 = R1Protocol.b64u(eph.public.encoded)
        val keys = R1Crypto.derive(eph.private, serverKey, nonce, p.deviceId)
        val body = json?.let {
            R1Crypto.seal(keys.request, it.toString().toByteArray(), R1Crypto.requestAad(method, path)).toByteArray()
        } ?: ByteArray(0)
        val sig = key.sign(R1Protocol.signingString(method, path, ts, nonce, ephB64, body))
        val res = request(p.url, method, path, body, mapOf(
            "X-R1-Device" to p.deviceId,
            "X-R1-Time" to ts.toString(),
            "X-R1-Nonce" to nonce,
            "X-R1-Eph" to ephB64,
            "X-R1-Sig" to R1Protocol.b64u(sig),
        ), readTimeoutMs)
        if (res.encrypted != "r1-v2") throw HttpError(res.status, "not_encrypted") // never accept a plain reply
        val obj = JSONObject(String(R1Crypto.open(keys.response, res.body, R1Crypto.responseAad(path)), Charsets.UTF_8))
        if (res.status >= 300) throw HttpError(res.status, obj.optString("error", "http_${res.status}"))
        obj.optLong("expires_at").takeIf { it > 0 }?.let { prefs.edit().putLong("expires_at", it).apply() }
        obj
    }

    /**
     * Signed GET whose reply is a plain file (the launcher APK). Streams to [dest] and returns its SHA-256 hex;
     * the caller compares it with the hash from the encrypted /v1/update reply.
     */
    suspend fun download(path: String, dest: java.io.File, onProgress: (Long) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val p = pairing() ?: throw HttpError(0, "not_paired")
        val ts = System.currentTimeMillis() / 1000
        val nonce = R1Protocol.b64u(ByteArray(18).also(random::nextBytes))
        val eph = R1Crypto.ephemeral()
        val ephB64 = R1Protocol.b64u(eph.public.encoded)
        val sig = key.sign(R1Protocol.signingString("GET", path, ts, nonce, ephB64, ByteArray(0)))
        val c = URL(p.url.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("User-Agent", "ember-r1/0.1")
            mapOf("X-R1-Device" to p.deviceId, "X-R1-Time" to ts.toString(), "X-R1-Nonce" to nonce,
                "X-R1-Eph" to ephB64, "X-R1-Sig" to R1Protocol.b64u(sig)).forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (c.responseCode != 200) throw HttpError(c.responseCode, "download")
            val md = java.security.MessageDigest.getInstance("SHA-256")
            var total = 0L
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n); out.write(buf, 0, n)
                        total += n; onProgress(total)
                    }
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            c.disconnect()
        }
    }

    /** Server's clean text for a phrase (16 kHz mono 16-bit LE). Encrypted like every request. */
    suspend fun speech(pcm: ByteArray): String =
        signed("POST", "/v1/speech", JSONObject().put("rate", 16_000).put("pcm", Base64.getEncoder().encodeToString(pcm)))
            .getString("text")

    /** Title, summary and to-dos for a dictaphone transcript, in the interface language; null when the server has none (404/503). */
    suspend fun recordingSummary(text: String): Triple<String, String, List<String>>? {
        val r = try { signed("POST", "/v1/recording/summary", JSONObject().put("text", text)
            .put("lang", io.github.sirruf.ember.ui.I18n.lang.code), readTimeoutMs = 180_000) }
            catch (e: HttpError) { if (e.status == 404 || e.status == 503) return null else throw e }
        val todo = r.optJSONArray("todo")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return Triple(r.optString("title"), r.optString("summary"), todo)
    }

    /** Answer or tool calls for the device (name → arguments). */
    class ChatResult(
        val text: String?,
        val calls: List<Pair<String, JSONObject>>,
        /** What the server did itself (web search) before handing tools to the device: goes into the history. */
        val serverMessages: List<JSONObject> = emptyList(),
        /** Lines for the chat: «[search] запрос». */
        val notes: List<String> = emptyList(),
    )

    /** One chat step: the whole history goes up (the server keeps nothing). */
    suspend fun chat(messages: List<JSONObject>, memory: List<String> = emptyList(), summary: String? = null, alarms: String? = null,
                     features: List<String> = emptyList(), screen: String = ""): ChatResult {
        val msgs = org.json.JSONArray().also { a -> messages.forEach { a.put(it) } }
        val body = JSONObject().put("messages", msgs).put("memory", org.json.JSONArray(memory))
            .put("lang", io.github.sirruf.ember.ui.I18n.lang.code)
        if (!summary.isNullOrBlank()) body.put("summary", summary)
        if (!alarms.isNullOrBlank()) body.put("alarms", alarms.take(1500))
        if (screen.isNotBlank()) body.put("screen", screen)
        if (features.isNotEmpty()) body.put("features", org.json.JSONArray(features))
        val r = signed("POST", "/v1/chat", body, readTimeoutMs = 120_000)
        val calls = r.optJSONArray("tool_calls")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { c -> c.getString("name") to (c.optJSONObject("arguments") ?: JSONObject()) } }
        }.orEmpty()
        val server = r.optJSONArray("server_messages")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        val notes = r.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return ChatResult(r.optString("text").takeIf { it.isNotBlank() }, calls, server, notes)
    }

    /** Map tiles through our server (gzip MVT): which ones stay inside the encrypted body. Null value — that tile failed. */
    suspend fun mapTiles(keys: List<io.github.sirruf.ember.map.TileKey>, lang: String): Map<String, ByteArray?> {
        val arr = org.json.JSONArray().also { a -> keys.forEach { k -> a.put(org.json.JSONArray().put(k.z).put(k.x).put(k.y)) } }
        val r = signed("POST", "/v1/map/tiles", JSONObject().put("tiles", arr).put("lang", lang), readTimeoutMs = 60_000).getJSONObject("tiles")
        return keys.associate { k -> k.toString() to r.optString(k.toString()).takeIf { it.isNotEmpty() && it != "null" }?.let { java.util.Base64.getDecoder().decode(it) } }
    }

    /** A route through our server (OSRM); null — none between these points. */
    suspend fun mapRoute(from: Pair<Double, Double>, to: Pair<Double, Double>, mode: String, lang: String): io.github.sirruf.ember.ui.MapRoute? {
        val body = JSONObject().put("from", org.json.JSONArray().put(from.first).put(from.second))
            .put("to", org.json.JSONArray().put(to.first).put(to.second)).put("mode", mode).put("lang", lang)
        val r = try { signed("POST", "/v1/map/route", body, readTimeoutMs = 30_000) } catch (e: HttpError) { if (e.status == 404) return null else throw e }
        val pts = r.getJSONArray("points")
        val flat = DoubleArray(pts.length() * 2) { i -> pts.getJSONArray(i / 2).getDouble(i % 2) }
        val steps = r.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return io.github.sirruf.ember.ui.MapRoute(flat, r.getInt("distance_m"), r.getInt("duration_s"), mode, steps)
    }

    /** Stations from Radio Browser through our server (by name, ISO country code and/or genre tag). */
    suspend fun radioSearch(name: String = "", country: String = "", tag: String = "", limit: Int = 15): List<io.github.sirruf.ember.radio.Station> {
        val r = signed("POST", "/v1/radio/search", JSONObject().put("name", name).put("country", country).put("tag", tag).put("limit", limit))
        val a = r.getJSONArray("stations")
        return (0 until a.length()).map { io.github.sirruf.ember.radio.Station.of(a.getJSONObject(it)) }
    }

    /** Podcasts in the Apple directory (through our server). */
    suspend fun podcastSearch(q: String): List<io.github.sirruf.ember.podcast.Show> {
        val a = signed("POST", "/v1/podcast/search", JSONObject().put("q", q)).getJSONArray("shows")
        return (0 until a.length()).map { a.getJSONObject(it).let { o -> io.github.sirruf.ember.podcast.Show(o.getString("feed"), o.getString("title"), o.optString("author")) } }
    }

    /** A show's episodes from its feed (the server reads it). */
    suspend fun podcastFeed(show: io.github.sirruf.ember.podcast.Show): List<io.github.sirruf.ember.podcast.Episode> {
        val r = signed("POST", "/v1/podcast/feed", JSONObject().put("url", show.feed), readTimeoutMs = 30_000)
        val title = r.optString("title").ifBlank { show.title }
        val a = r.getJSONArray("episodes")
        return (0 until a.length()).map { a.getJSONObject(it).let { o ->
            io.github.sirruf.ember.podcast.Episode(o.getString("id"), show.feed, title, o.getString("title"), o.optLong("date"), o.optInt("duration"), o.getString("url"), o.optString("summary"))
        } }
    }

    /** Diagnostics (crash reports, start events) for the server's telemetry log; settings decide what goes. */
    /** What a sign-in to the owner page is: the number on the page, the browser and the country asking. */
    suspend fun webLogin(id: String): io.github.sirruf.ember.app.WebAsk.Ready = signed("POST", "/v1/web/login", JSONObject().put("id", id))
        .let { io.github.sirruf.ember.app.WebAsk.Ready(it.getInt("number"), it.optString("browser"), it.optString("country")) }

    suspend fun webAnswer(id: String, ok: Boolean) { signed("POST", "/v1/web/login/answer", JSONObject().put("id", id).put("ok", ok)) }

    suspend fun telemetry(events: org.json.JSONArray) { signed("POST", "/v1/telemetry", JSONObject().put("events", events)) }

    suspend fun radioClick(id: String) { runCatching { signed("POST", "/v1/radio/click", JSONObject().put("id", id)) } }

    /** Old part of a chat → summary + new facts for the memory. */
    suspend fun compact(messages: List<JSONObject>, memory: List<String>, summary: String?): Pair<String, List<String>> {
        val body = JSONObject().put("messages", org.json.JSONArray().also { a -> messages.forEach { a.put(it) } }).put("memory", org.json.JSONArray(memory))
            .put("lang", io.github.sirruf.ember.ui.I18n.lang.code)
        if (!summary.isNullOrBlank()) body.put("summary", summary)
        val r = signed("POST", "/v1/chat/compact", body, readTimeoutMs = 120_000)
        val f = r.optJSONArray("facts")
        return r.optString("summary") to (0 until (f?.length() ?: 0)).map { f!!.getString(it) }
    }


    private class Raw(val status: Int, val body: String, val encrypted: String?)

    private fun request(base: String, method: String, path: String, body: ByteArray, headers: Map<String, String>, readTimeoutMs: Int = 15_000): Raw {
        val c = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = readTimeoutMs
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "ember-r1/0.1")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (method != "GET") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val enc = c.getHeaderField("X-R1-Enc")
            if (status >= 300 && enc == null) {
                val obj = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
                throw HttpError(status, obj.optString("detail", obj.optString("error", "http_$status")))
            }
            return Raw(status, text, enc)
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        const val ALIAS_A = "r1-device" // the only alias up to 0.11.36: existing pairings keep working
        const val ALIAS_B = "r1-device-b"
    }
}
