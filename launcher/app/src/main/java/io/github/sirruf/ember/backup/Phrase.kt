package io.github.sirruf.ember.backup

import io.github.sirruf.ember.net.R1Crypto
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The recovery phrase: 12 words of the BIP39 list = 128 random bits and a 4-bit checksum. */
class Phrase(private val list: List<String>) {
    init { require(list.size == 2048) }
    private val byStart = list.associateBy { it.take(4) }

    fun words(entropy: ByteArray): List<String> {
        require(entropy.size == 16)
        val bits = (entropy + sha(entropy)[0]).joinToString("") { (it.toInt() and 0xff).toString(2).padStart(8, '0') }
        return (0 until WORDS).map { list[bits.substring(it * 11, it * 11 + 11).toInt(2)] }
    }

    /** What was typed → the 128 bits; null: not 12 words of the list, or the checksum says one is wrong. Four letters are enough. */
    fun entropy(typed: String): ByteArray? {
        val w = split(typed)
        if (w.size != WORDS) return null
        val bits = w.map { find(it) ?: return null }.joinToString("") { list.indexOf(it).toString(2).padStart(11, '0') }
        val e = ByteArray(16) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
        return e.takeIf { words(e).last() == find(w.last()) }
    }

    private fun find(w: String) = w.takeIf { it in list } ?: byStart[w.take(4)]?.takeIf { it.startsWith(w) }

    fun complete(prefix: String): List<String> = if (prefix.length < 2) emptyList() else list.filter { it.startsWith(prefix.lowercase()) }.take(3)

    /** Three words to choose from: the right one and two others, in a random order. */
    fun options(right: String, random: java.util.Random = SecureRandom()): List<String> {
        val out = mutableSetOf(right)
        while (out.size < 3) out += list[random.nextInt(list.size)]
        return out.shuffled(random)
    }

    companion object {
        const val WORDS = 12
        fun split(typed: String) = typed.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
        fun fresh() = ByteArray(16).also { SecureRandom().nextBytes(it) }
        private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        /** Set once at the start, from the assets. */
        lateinit var std: Phrase
    }
}

/** Everything the copy needs, from the phrase: the cipher key, the key of the blob names and where the copy lies on the server. */
class BackupKeys(val raw: ByteArray) {
    init { require(raw.size == 80) }
    private val enc = SecretKeySpec(raw, 0, 32, "AES")
    private val id = SecretKeySpec(raw, 32, 32, "HmacSHA256")
    val vault: String = hex(raw.copyOfRange(64, 80))

    /** A keyed hash of the content: the same piece is sent once, and the server cannot guess what it is. */
    fun name(plain: ByteArray, n: Int = plain.size): String = hex(Mac.getInstance("HmacSHA256").run { init(id); update(plain, 0, n); doFinal() })

    fun seal(plain: ByteArray, aad: String, n: Int = plain.size): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return iv + cipher(Cipher.ENCRYPT_MODE, iv, aad).doFinal(plain, 0, n)
    }

    fun open(sealed: ByteArray, aad: String): ByteArray = cipher(Cipher.DECRYPT_MODE, sealed.copyOf(12), aad).doFinal(sealed, 12, sealed.size - 12)

    private fun cipher(mode: Int, iv: ByteArray, aad: String) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, enc, GCMParameterSpec(128, iv)); updateAAD("r1-backup 1\n$aad".toByteArray())
    }

    companion object {
        fun of(entropy: ByteArray) = BackupKeys(R1Crypto.hkdf(entropy, "ember-r1".toByteArray(), "r1-backup 1".toByteArray(), 80))
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
