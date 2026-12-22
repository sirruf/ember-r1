package io.github.sirruf.ember.net

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Body encryption of protocol r1-v2, the device side. Must match server/r1server/crypto.py:
 * one-time P-256 key per request, ECDH with the server key, HKDF-SHA256(salt = nonce,
 * info = "r1-v2 <device id>") → 32-byte request key + 32-byte response key, AES-256-GCM,
 * envelope {"iv": b64u, "c": b64u}.
 */
object R1Crypto {
    private val random = SecureRandom()

    fun ephemeral(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()

    fun publicKey(spki: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))

    /** Pin of a public key, as in the QR: base64url of the first 16 bytes of SHA-256. */
    fun fingerprint(spki: ByteArray): String =
        R1Protocol.b64u(MessageDigest.getInstance("SHA-256").digest(spki).copyOf(16))

    class Keys(val request: ByteArray, val response: ByteArray)

    fun derive(eph: PrivateKey, server: PublicKey, nonce: String, deviceId: String): Keys {
        val shared = KeyAgreement.getInstance("ECDH").run { init(eph); doPhase(server, true); generateSecret() }
        val okm = hkdf(shared, nonce.toByteArray(Charsets.UTF_8), "r1-v2 $deviceId".toByteArray(Charsets.UTF_8), 64)
        return Keys(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64))
    }

    fun requestAad(method: String, path: String) = "r1-v2 req\n${method.uppercase()}\n$path".toByteArray(Charsets.UTF_8)
    fun responseAad(path: String) = "r1-v2 resp\n$path".toByteArray(Charsets.UTF_8)

    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray, iv: ByteArray = ByteArray(12).also(random::nextBytes)): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad)
            doFinal(plaintext)
        }
        return """{"iv":"${R1Protocol.b64u(iv)}","c":"${R1Protocol.b64u(c)}"}"""
    }

    private val ivRe = Regex("\"iv\"\\s*:\\s*\"([A-Za-z0-9_-]+)\"")
    private val cRe = Regex("\"c\"\\s*:\\s*\"([A-Za-z0-9_-]+)\"")

    fun open(key: ByteArray, envelope: String, aad: ByteArray): ByteArray {
        val dec = Base64.getUrlDecoder()
        val iv = dec.decode(ivRe.find(envelope)?.groupValues?.get(1) ?: error("no iv"))
        val c = dec.decode(cRe.find(envelope)?.groupValues?.get(1) ?: error("no ciphertext"))
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad)
            doFinal(c)
        }
    }

    /** RFC 5869 with HMAC-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }
}
