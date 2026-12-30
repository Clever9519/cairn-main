package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Known-answer tests against vectors published by someone other than us.
 *
 * Both sets of bytes below were taken from the primary source as raw text and
 * transcribed mechanically, not from memory and not through a summariser. The
 * provenance of each is recorded above it, because a test vector whose origin
 * nobody can name proves nothing.
 *
 * ### Why there is no RFC 9106 Argon2id vector here
 *
 * P3.1 asks for "Argon2id from RFC 9106". **RFC 9106's test vectors cannot be
 * reproduced through libsodium's API**, and this is a property of libsodium
 * rather than something we could work around:
 *
 * - RFC 9106 §5 uses **p = 4 lanes**. libsodium's `crypto_pwhash` is fixed at
 *   one lane and exposes no parallelism parameter.
 * - RFC 9106's vectors also feed a **secret key** and **associated data** into
 *   Argon2id. libsodium exposes neither.
 *
 * The widely-quoted Argon2 reference-CLI vectors are also unreachable, for a
 * different reason: they use the 8-byte salt `"somesalt"`, while
 * `crypto_pwhash` requires exactly `crypto_pwhash_SALTBYTES` = 16.
 *
 * So the Argon2id known-answer test below uses the **libsodium project's own
 * test vector** instead, which is the reference implementation's self-test and
 * is reachable through the API we actually call. That is the strongest available
 * check, and the gap is recorded in docs/PROGRESS.md rather than papered over by
 * quoting a vector we cannot run.
 */
class OfficialVectorTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /**
     * AEAD_XCHACHA20_POLY1305, from **draft-irtf-cfrg-xchacha-03, Appendix
     * A.3.1**, fetched from
     * `https://www.ietf.org/archive/id/draft-irtf-cfrg-xchacha-03.txt`.
     *
     * Provenance caveat, stated because it matters: that Internet-Draft expired
     * in July 2020 and was never finalised as an RFC. It is nonetheless the
     * canonical specification of XChaCha20-Poly1305 and the construction
     * libsodium implements, so it is the authoritative vector that exists. If it
     * is ever superseded, this test should move to the successor.
     */
    @Test
    fun xChaCha20Poly1305MatchesTheIetfDraftVector() {
        val key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = hex("404142434445464748494a4b4c4d4e4f5051525354555657")
        val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val plaintext = hex(
            "4c616469657320616e642047656e746c656d656e206f662074686520636c6173" +
                "73206f66202739393a204966204920636f756c64206f6666657220796f75206f" +
                "6e6c79206f6e652074697020666f7220746865206675747572652c2073756e73" +
                "637265656e20776f756c642062652069742e",
        )
        val expectedCiphertext = hex(
            "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb" +
                "731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452" +
                "2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9" +
                "21f9664c97637da9768812f615c68b13b52e",
        )
        val expectedTag = hex("c0875924c1c7987947deafd8780acf49")

        // Sanity on the vector itself, so a transcription slip shows up here and
        // not as a confusing mismatch below.
        assertEquals(32, key.size, "vector key size")
        assertEquals(24, nonce.size, "vector nonce size")
        assertEquals(114, plaintext.size, "vector plaintext size")
        assertEquals(114, expectedCiphertext.size, "vector ciphertext size")
        assertEquals(16, expectedTag.size, "vector tag size")

        val secretKey = SecretBytes.of(key)
        val sealed = VaultCrypto.seal(secretKey, nonce, plaintext, aad)

        assertEquals(
            (expectedCiphertext + expectedTag).toHex(),
            sealed.toHex(),
            "ciphertext || tag must match the draft vector exactly",
        )

        val opened = VaultCrypto.open(secretKey, nonce, sealed, aad)
        assertEquals(plaintext.toHex(), opened.toHex(), "round trip")
        secretKey.close()
    }

    /**
     * Argon2id, from the **libsodium project's own test suite**: the first entry
     * of `tests[]` in `test/default/pwhash_argon2id.c`, with the expected output
     * being the first line of `test/default/pwhash_argon2id.exp`. Both fetched
     * from `raw.githubusercontent.com/jedisct1/libsodium/master`.
     *
     * One detail worth spelling out, because it is an inference about libsodium's
     * behaviour rather than something the test file states. The `.c` declares the
     * salt as 64 hex characters but decodes it with `sodium_hex2bin` into a
     * buffer of `crypto_pwhash_SALTBYTES` = 16 bytes, ignoring the return value.
     * `sodium_hex2bin` fills the buffer and stops, so the salt actually used is
     * the **first 16 bytes**. If that inference were wrong this test would fail,
     * which is why it is an assumption worth making rather than guessing at.
     */
    @Test
    fun argon2idMatchesTheLibsodiumReferenceVector() {
        val password = hex(
            "a347ae92bce9f80f6f595a4480fc9c2fe7e7d7148d371e9487d75f5c23008ffae0" +
                "65577a928febd9b1973a5a95073acdbeb6a030cfc0d79caa2dc5cd011cef02c08d" +
                "a232d76d52dfbca38ca8dcbd665b17d1665f7cf5fe59772ec909733b24de97d6f5" +
                "8d220b20c60d7c07ec1fd93c52c31020300c6c1facd77937a597c7a6",
        )
        val salt = hex("5541fbc995d5c197ba290346d2c559de")
        val expected = hex(
            "18acec5d6507739f203d1f5d9f1d862f7c2cdac4f19d2bdff64487e60d969e3c" +
                "ed615337b9eec6ac4461c6ca07f0939741e57c24d0005c7ea171a0ee1e734824" +
                "9d135b38f222e4dad7b9a033ed83f5ca27277393e316582033c74affe2566a2b" +
                "ea47f91f0fd9fe49ece7e1f79f3ad6e9b23e0277c8ecc4b313225748dd2a80f5" +
                "679534a0700e246a79a49b3f74eb89ec6205fe1eeb941c73b1fcf1",
        )

        assertEquals(127, password.size, "vector password length")
        assertEquals(VaultCrypto.SALT_BYTES, salt.size, "vector salt length")
        assertEquals(155, expected.size, "vector output length")

        // argon2idUnbounded, not deriveKeyFromPassword: this vector's memlimit of
        // 7256678 bytes is far below the 19 MiB floor the format requires of a
        // real vault (spec §2.1), and outlen is 155 rather than 32. Exercising
        // the primitive is the point; the bounds are a format rule, and spec §12
        // says the vectors deliberately bypass them.
        val derived = VaultCrypto.argon2idUnbounded(
            password = password,
            salt = salt,
            opsLimit = 5L,
            memLimit = 7_256_678L,
            outLen = 155,
        )

        derived.use {
            assertEquals(expected.toHex(), it.toHex(), "Argon2id output")
        }
        derived.close()
    }

    /** The algorithm identifier libsodium reports must be the one we name. */
    @Test
    fun argon2idAlgorithmIdIsArgon2id13() {
        assertEquals(2, VaultCrypto.ARGON2ID_ALGORITHM, "crypto_pwhash_ALG_ARGON2ID13")
        assertEquals(1, VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID, "spec §2.1 kdf_algorithm_id")
        assertTrue(VaultCrypto.isReady, "libsodium must be initialised")
    }
}
