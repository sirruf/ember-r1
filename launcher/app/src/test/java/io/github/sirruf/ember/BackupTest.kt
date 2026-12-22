package io.github.sirruf.ember

import io.github.sirruf.ember.backup.BackupKeys
import io.github.sirruf.ember.backup.Phrase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupTest {
    private val phrase = Phrase(File("src/main/assets/words/bip39.txt").readLines())
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** Test vectors of the BIP39 standard. */
    @Test fun `the words are those of the standard`() {
        assertEquals("abandon ".repeat(11) + "about", phrase.words(ByteArray(16)).joinToString(" "))
        assertEquals("legal winner thank year wave sausage worth useful legal winner thank yellow", phrase.words(hex("7f".repeat(16))).joinToString(" "))
        assertEquals("zoo ".repeat(11) + "wrong", phrase.words(hex("ff".repeat(16))).joinToString(" "))
    }

    @Test fun `typed words give the key back, a typo does not`() {
        repeat(50) {
            val e = Phrase.fresh()
            val w = phrase.words(e)
            assertArrayEquals(e, phrase.entropy(w.joinToString(" ")))
            assertArrayEquals(e, phrase.entropy("  " + w.joinToString(",\n") { it.take(4).uppercase() } + " "))
        }
        assertNull(phrase.entropy("legal winner thank year wave sausage worth useful legal winner thank"))
        assertNull(phrase.entropy("winner legal thank year wave sausage worth useful legal winner thank yellow"))
        assertNull(phrase.entropy("legal winner thank year wave sausage worth useful legal winner thank yellwo"))
        assertNull(phrase.entropy(""))
    }

    @Test fun `the quiz has the right word among three`() {
        val o = phrase.options("zoo")
        assertEquals(3, o.toSet().size)
        assertTrue("zoo" in o)
        assertEquals(listOf("yellow"), phrase.complete("yel"))
        assertEquals(emptyList<String>(), phrase.complete("y"))
    }

    @Test fun `a piece opens only with its key, its name and untouched`() {
        val k = BackupKeys.of(hex("7f".repeat(16)))
        val plain = "secret".toByteArray()
        val s = k.seal(plain, "a")
        assertArrayEquals(plain, k.open(s, "a"))
        assertArrayEquals(plain, k.open(k.seal(plain + ByteArray(9), "a", plain.size), "a"))
        assertTrue(runCatching { k.open(s, "b") }.isFailure)
        assertTrue(runCatching { k.open(s.also { it[14] = (it[14] + 1).toByte() }, "a") }.isFailure)
        val other = BackupKeys.of(ByteArray(16))
        assertFalse(k.vault == other.vault || k.name(plain) == other.name(plain))
        assertEquals(k.name(plain), k.name(plain + 1, plain.size))
        assertTrue(Regex("[0-9a-f]{32}").matches(k.vault) && Regex("[0-9a-f]{64}").matches(k.name(plain)))
    }

    /** The phrases on paper must open the copies of later versions: these never change. */
    @Test fun `the keys of a phrase stay the same`() {
        val k = BackupKeys.of(ByteArray(16))
        assertEquals("0c92747cb68a8524d772c22b170551ac", k.vault)
        assertEquals("8f46c7ab2634e998e81819c49b66ab435e3b586273e4d59e3e9faccd064eac8f", k.name(ByteArray(0)))
    }
}
