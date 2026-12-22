package io.github.sirruf.ember

import io.github.sirruf.ember.net.R1Crypto
import io.github.sirruf.ember.net.R1Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/** Vector made by server/r1server/crypto.py (fixed keys and iv): both sides must agree byte for byte. */
class R1CryptoTest {
    private val dec = Base64.getUrlDecoder()
    private val serverSpki = dec.decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAhfmF_C2RDkoJ4-WmZ5pojpPLBUr321s32bluAKC1O0ZSn3ry5dxLS3aPKhaqHZaVvRfx1hZllLyiXxlMG5XlA")
    private val ephPkcs8 = dec.decode("MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiKhRANCAATWWpOXfKo9GwgYUv9Xp55GXxZgV3MEuurVBd06SFic81AYXolTct9iIeo6E3VX5HP922dV8FvVB8PFM_zpyRKF")
    private val nonce = "bm9uY2Utbm9uY2Utbm9u"
    private val device = "r1_0123456789abcdef"
    private val path = "/v1/tasks/RNG-1/comment"
    private val req = """{"iv":"AAECAwQFBgcICQoL","c":"xSqekviDuK-8HBsls0jLPDMfsGCgc5DzPnUJZn420WRswjKBvFmVxbsKQI5961NsOQXv"}"""
    private val resp = """{"iv":"AAECAwQFBgcICQoL","c":"D7r1xrc2h5COVFs18sH4wqbizotZCPCA55uF"}"""

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun keys(): R1Crypto.Keys {
        val eph = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(ephPkcs8))
        return R1Crypto.derive(eph, R1Crypto.publicKey(serverSpki), nonce, device)
    }

    @Test fun `derives the same keys as the server`() {
        val k = keys()
        assertArrayEquals(hex("7c847351dac4ffd4c423133e8e5f0f9d0e5a74728211e1185841270e76a18b2f"), k.request)
        assertArrayEquals(hex("138a9373a6753e1237e6529f1f284ef1462ed97a858c1038aca938159ae35419"), k.response)
    }

    @Test fun `seals a request exactly like python`() {
        val sealed = R1Crypto.seal(keys().request, "{\"text\":\"да, переносим\"}".toByteArray(), R1Crypto.requestAad("POST", path), ByteArray(12) { it.toByte() })
        assertEquals(req, sealed)
    }

    @Test fun `opens a python response`() {
        assertEquals("{\"ok\":true}", String(R1Crypto.open(keys().response, resp, R1Crypto.responseAad(path))))
    }

    @Test fun `wrong path or key does not open`() {
        assertThrows(Exception::class.java) { R1Crypto.open(keys().response, resp, R1Crypto.responseAad("/v1/inbox")) }
        assertThrows(Exception::class.java) { R1Crypto.open(keys().request, resp, R1Crypto.responseAad(path)) }
    }

    @Test fun `server key fingerprint matches the QR pin`() {
        assertEquals("doBaY6aYDBgHVCShPzJ3LQ", R1Crypto.fingerprint(serverSpki))
    }

    @Test fun `one-time keys differ every time`() {
        assertNotEquals(R1Protocol.b64u(R1Crypto.ephemeral().public.encoded), R1Protocol.b64u(R1Crypto.ephemeral().public.encoded))
    }
}
