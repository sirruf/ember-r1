package io.github.sirruf.ember

import io.github.sirruf.ember.net.R1Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class R1ProtocolTest {
    @Test fun `signing string matches the server format`() {
        // Same as python: signing_string("get", "/v1/inbox", "1800000000", "abc", "EPH", b"")
        val s = R1Protocol.signingString("get", "/v1/inbox", 1_800_000_000, "abc", "EPH", ByteArray(0)).toString(Charsets.UTF_8)
        assertEquals(
            "r1-v2\nGET\n/v1/inbox\n1800000000\nabc\nEPH\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            s,
        )
    }

    @Test fun `base64url without padding`() {
        assertEquals("-_8", R1Protocol.b64u(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
    }

    @Test fun `pair input accepts code in any spelling`() {
        val home = "https://r1.example.org"
        val want = R1Protocol.PairInput(home, "R1P-PNHD8-CKNTR")
        assertEquals(want, R1Protocol.parsePairInput("R1P-PNHD8-CKNTR", home))
        assertEquals(want, R1Protocol.parsePairInput(" r1p pnhd8 ckntr ", home))
        assertEquals(want, R1Protocol.parsePairInput("PNHD8CKNTR", home))
        assertNull(R1Protocol.parsePairInput("R1P-PNHD8", home))
        // no server of our own: a bare code has nowhere to go
        assertNull(R1Protocol.parsePairInput("PNHD8CKNTR", ""))
        assertEquals("https://r1.example.org", R1Protocol.parsePairInput("PNHD8CKNTR@r1.example.org", "")!!.url)
    }

    @Test fun `pair input reads the QR payload`() {
        val qr = """{"v":2,"url":"https://test.example/","code":"R1P-AAAAA-BBBBB","k":"doBaY6aYDBgHVCShPzJ3LQ"}"""
        assertEquals(R1Protocol.PairInput("https://test.example", "R1P-AAAAA-BBBBB", "doBaY6aYDBgHVCShPzJ3LQ"), R1Protocol.parsePairInput(qr))
        // a QR must not send the key to a plain-http server
        assertEquals("https://r1.example.org", R1Protocol.parsePairInput("""{"url":"http://evil","code":"X"}""", "https://r1.example.org")!!.url)
        assertNull(R1Protocol.parsePairInput("""{"url":"http://evil","code":"X"}""", ""))
    }
}
