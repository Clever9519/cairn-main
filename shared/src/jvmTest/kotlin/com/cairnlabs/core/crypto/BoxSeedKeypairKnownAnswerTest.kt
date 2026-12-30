package com.cairnlabs.core.crypto

import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.NamedParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import javax.crypto.KeyAgreement
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * `crypto_box_seed_keypair` checked against an implementation that is not
 * libsodium (v2 spec §16.1): the secret key is the first 32 bytes of
 * SHA-512(seed), and the public key is X25519(secret, 9), computed here with
 * the JDK's own X25519. An iOS implementation must get the same pair from the
 * same `inbox_seed`, or a capture sealed on one could never be folded on the
 * other after a restore.
 */
class BoxSeedKeypairKnownAnswerTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun matchesTheJdkX25519ForSeveralSeeds() {
        for (fill in listOf(0, 1, 77, 255)) {
            val seed = ByteArray(32) { (it * 3 + fill).toByte() }
            val secret = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
            val expectedPublic = x25519BasePoint(secret)
            SecretBytes.of(seed).let { s -> VaultCrypto.boxSeedKeypair(s).also { s.close() } }.use { pair ->
                pair.secretKey.use { assertContentEquals(secret, it, "secret key, seed fill $fill") }
                assertContentEquals(expectedPublic, pair.publicKey, "public key, seed fill $fill")
            }
        }
    }

    /** X25519(scalar, u = 9) through a JDK key agreement with the base point. */
    private fun x25519BasePoint(scalar: ByteArray): ByteArray {
        val factory = KeyFactory.getInstance("XDH")
        val private = factory.generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, scalar))
        val basePoint = factory.generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, BigInteger.valueOf(9)))
        return KeyAgreement.getInstance("XDH").run {
            init(private)
            doPhase(basePoint, true)
            generateSecret()
        }
    }
}
