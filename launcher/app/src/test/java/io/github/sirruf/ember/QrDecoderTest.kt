package io.github.sirruf.ember

import io.github.sirruf.ember.net.R1Protocol
import io.github.sirruf.ember.qr.QrDecoder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
    private val payload = """{"v":1,"url":"https://r1.example.org","code":"R1P-5N8YE-39X93"}"""

    /** A camera-like frame: grey background, QR in the middle, row padding like real Y planes. */
    private fun frame(text: String?, w: Int = 640, h: Int = 480, stride: Int = 704, size: Int = 260): ByteArray {
        val luma = ByteArray(stride * h) { 0x90.toByte() }
        if (text != null) {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
            val x0 = (w - size) / 2; val y0 = (h - size) / 2
            for (y in 0 until size) for (x in 0 until size) {
                luma[(y0 + y) * stride + x0 + x] = if (m[x, y]) 0x20 else 0xE8.toByte()
            }
        }
        return luma
    }

    @Test fun `reads the pairing QR from a padded frame`() {
        val text = QrDecoder().decode(frame(payload), 640, 480, 704)
        assertEquals(payload, text)
        assertEquals("R1P-5N8YE-39X93", R1Protocol.parsePairInput(text!!)!!.code)
    }

    @Test fun `empty frame gives null`() {
        assertNull(QrDecoder().decode(frame(null), 640, 480, 704))
    }
}
