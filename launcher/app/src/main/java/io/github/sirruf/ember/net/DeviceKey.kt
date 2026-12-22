package io.github.sirruf.ember.net

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** The device key: EC P-256 in Android Keystore, never leaves it. A new one on every pairing. */
class DeviceKey(private val alias: String = "r1-device") {
    private val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun exists(): Boolean = ks.containsAlias(alias)

    /** SubjectPublicKeyInfo DER of a fresh key (the old one is dropped). */
    fun regenerate(): ByteArray {
        if (exists()) ks.deleteEntry(alias)
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return gen.generateKeyPair().public.encoded
    }

    fun delete() { if (exists()) ks.deleteEntry(alias) }

    /** DER ECDSA-SHA256 signature. */
    fun sign(data: ByteArray): ByteArray {
        val key = ks.getKey(alias, null) as? PrivateKey ?: error("no device key")
        return Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data); sign() }
    }
}
