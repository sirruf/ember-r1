package io.github.sirruf.ember.net

import java.security.MessageDigest
import java.util.Base64

/**
 * Protocol r1-v2, the device side. Must match server/r1server/auth.py byte for byte:
 *
 *   r1-v2\n<METHOD>\n<path with query>\n<unix seconds>\n<nonce>\n<one-time key>\n<sha256 hex of the body>
 *
 * signed with ECDSA-SHA256 by the Keystore key; headers X-R1-Device, X-R1-Time, X-R1-Nonce, X-R1-Eph,
 * X-R1-Sig. The body itself is encrypted (R1Crypto).
 */
object R1Protocol {
    /** The server a bare code (no @host, no QR) goes to: Gradle property r1Server, empty = only a QR or CODE@host pairs. */
    val DEFAULT_URL: String = io.github.sirruf.ember.BuildConfig.R1_SERVER.trimEnd('/')

    fun signingString(method: String, path: String, ts: Long, nonce: String, eph: String, body: ByteArray): ByteArray =
        "r1-v2\n${method.uppercase()}\n$path\n$ts\n$nonce\n$eph\n${sha256Hex(body)}".toByteArray(Charsets.UTF_8)

    fun sha256Hex(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    fun b64u(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    /**
     * What the person typed or what a QR held: a bare code, a code with the server's address (CODE@r1.example.org) or {"v":2,"url":"…","code":"…","k":"…"}.
     * [serverKeyPin] (from the QR only) must match the key the server sends at pairing.
     */
    data class PairInput(val url: String, val code: String, val serverKeyPin: String? = null)

    private val codeRe = Regex("\"code\"\\s*:\\s*\"([^\"]+)\"")
    private val urlRe = Regex("\"url\"\\s*:\\s*\"(https://[^\"]+)\"")
    private val pinRe = Regex("\"k\"\\s*:\\s*\"([A-Za-z0-9_-]{16,64})\"")

    fun parsePairInput(raw: String, defaultUrl: String = DEFAULT_URL): PairInput? {
        val text = raw.trim()
        if (text.startsWith("{")) {
            val code = codeRe.find(text)?.groupValues?.get(1) ?: return null
            val url = urlRe.find(text)?.groupValues?.get(1)?.trimEnd('/') ?: defaultUrl.ifEmpty { return null }
            return PairInput(url, code, pinRe.find(text)?.groupValues?.get(1))
        }
        val host = text.substringAfter('@', "").trim().lowercase().removePrefix("https://").trimEnd('/')
        if ('@' in text && !Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+(:\\d{1,5})?").matches(host)) return null
        val compact = text.substringBefore('@').uppercase().filter { it.isLetterOrDigit() }.removePrefix("R1P")
        if (host.isEmpty() && defaultUrl.isEmpty()) return null
        return if (compact.length == 10) PairInput(if (host.isEmpty()) defaultUrl else "https://$host", "R1P-${compact.take(5)}-${compact.drop(5)}") else null
    }
}
