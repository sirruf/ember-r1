package io.github.sirruf.ember

import io.github.sirruf.ember.speech.Pcm
import io.github.sirruf.ember.speech.SpeechLang
import io.github.sirruf.ember.speech.SpeechText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SpeechTextTest {
    @Test fun `russian keeps case, capital first letter`() =
        assertEquals("Да переносим на пятницу", SpeechText.pretty("  да  переносим на пятницу ", SpeechLang.Ru))

    @Test fun `english from upper case`() =
        assertEquals("Yes I think I'm done", SpeechText.pretty("YES I THINK I'M DONE", SpeechLang.En))

    @Test fun `english already cased is kept`() =
        assertEquals("Yes, let's move it to Friday. I think so", SpeechText.pretty("yes, let's move it to Friday. I think so", SpeechLang.En))

    @Test fun `the voice follows the language of the text`() {
        val tts = io.github.sirruf.ember.speech.TtsEngine
        assertEquals("ru", tts.voiceOf("Привет, Madrid", "es"))
        assertEquals("es", tts.voiceOf("Hola", "es"))
        assertEquals(true, tts.isSpanish("Mañana hará sol", false))
        assertEquals(true, tts.isSpanish("Queda el 80% de la batería", false))
        assertEquals(false, tts.isSpanish("The battery is at 80%", true))
        assertEquals(true, tts.isSpanish("Ok", true))
        assertEquals(false, tts.isSpanish("Ok", false))
    }

    @Test fun `empty stays empty`() = assertEquals("", SpeechText.pretty("   ", SpeechLang.En))

    @Test fun `language cycles and defaults to russian`() {
        assertEquals(SpeechLang.En, SpeechLang.Ru.next())
        assertEquals(SpeechLang.Es, SpeechLang.En.next())
        assertEquals(SpeechLang.Ru, SpeechLang.Es.next())
        assertEquals(SpeechLang.Es, SpeechLang.of("es"))
        assertEquals(SpeechLang.Ru, SpeechLang.of(null))
        assertEquals(SpeechLang.En, SpeechLang.of("en"))
    }

    private fun wav(samples: ShortArray, rate: Int = 16000, channels: Int = 1, extraChunk: Boolean = true): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it) } }.array()
        val out = ByteArrayOutputStream()
        fun le(n: Int, bytes: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array().copyOf(bytes)
        val list = if (extraChunk) "LIST".toByteArray() + le(3, 4) + byteArrayOf(1, 2, 3, 0) else ByteArray(0)
        val fmt = "fmt ".toByteArray() + le(16, 4) + le(1, 2) + le(channels, 2) + le(rate, 4) + le(rate * 2 * channels, 4) + le(2 * channels, 2) + le(16, 2)
        val body = "WAVE".toByteArray() + fmt + list + "data".toByteArray() + le(data.size, 4) + data
        out.write("RIFF".toByteArray()); out.write(le(body.size, 4)); out.write(body)
        return out.toByteArray()
    }

    @Test fun `reads mono wav, skipping odd-sized chunks`() {
        val (s, rate) = Pcm.readWav(wav(shortArrayOf(0, 16384, -32768)))!!
        assertEquals(16000, rate)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f), s, 0f)
    }

    @Test fun `rejects stereo and non-wav`() {
        assertNull(Pcm.readWav(wav(shortArrayOf(1, 2), channels = 2)))
        assertNull(Pcm.readWav(ByteArray(100)))
    }
}
