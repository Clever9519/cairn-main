package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [RecoveryPhrase] against the official BIP-39 vectors, plus the properties
 * docs/VAULT_FORMAT.md §3.4 relies on that no external vector covers.
 */
class RecoveryPhraseTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Vector(val entropy: String, val mnemonic: String, val seed: String)

    /**
     * Every 12-word English case in trezor/python-mnemonic `vectors.json`, the
     * reference vectors for BIP-39, downloaded 2026-11-10 and extracted by a
     * script rather than typed. `seed` is BIP-39's PBKDF2-HMAC-SHA512 seed with
     * passphrase "TREZOR"; it is used only to show that this format does **not**
     * produce it.
     */
    private val vectors = listOf(
        Vector(
            entropy = "00000000000000000000000000000000",
            mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
            seed = "c55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1c92f2cf141630c7a3c4ab7c81b2f001698e7463b04",
        ),
        Vector(
            entropy = "7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f",
            mnemonic = "legal winner thank year wave sausage worth useful legal winner thank yellow",
            seed = "2e8905819b8723fe2c1d161860e5ee1830318dbf49a83bd451cfb8440c28bd6fa457fe1296106559a3c80937a1c1069be3a3a5bd381ee6260e8d9739fce1f607",
        ),
        Vector(
            entropy = "80808080808080808080808080808080",
            mnemonic = "letter advice cage absurd amount doctor acoustic avoid letter advice cage above",
            seed = "d71de856f81a8acc65e6fc851a38d4d7ec216fd0796d0a6827a3ad6ed5511a30fa280f12eb2e47ed2ac03b5c462a0358d18d69fe4f985ec81778c1b370b652a8",
        ),
        Vector(
            entropy = "ffffffffffffffffffffffffffffffff",
            mnemonic = "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong",
            seed = "ac27495480225222079d7be181583751e86f571027b0497b5b5d11218e0a8a13332572917f0f8e5a589620c6f15b11c61dee327651a14c34e18231052e48c069",
        ),
        Vector(
            entropy = "9e885d952ad362caeb4efe34a8e91bd2",
            mnemonic = "ozone drill grab fiber curtain grace pudding thank cruise elder eight picnic",
            seed = "274ddc525802f7c828d8ef7ddbcdc5304e87ac3535913611fbbfa986d0c9e5476c91689f9c8a54fd55bd38606aa6a8595ad213d4c9c9f9aca3fb217069a41028",
        ),
        Vector(
            entropy = "c0ba5a8e914111210f2bd131f3d5e08d",
            mnemonic = "scheme spot photo card baby mountain device kick cradle pact join borrow",
            seed = "ea725895aaae8d4c1cf682c1bfd2d358d52ed9f0f0591131b559e2724bb234fca05aa9c02c57407e04ee9dc3b454aa63fbff483a8b11de949624b9f1831a9612",
        ),
        Vector(
            entropy = "23db8160a31d3e0dca3688ed941adbf3",
            mnemonic = "cat swing flag economy stadium alone churn speed unique patch report train",
            seed = "deb5f45449e615feff5640f2e49f933ff51895de3b4381832b3139941c57b59205a42480c52175b6efcffaa58a2503887c1e8b363a707256bdd2b587b46541f5",
        ),
        Vector(
            entropy = "f30f8c1da665478f49b001d94c5fc452",
            mnemonic = "vessel ladder alter error federal sibling chat ability sun glass valve picture",
            seed = "2aaa9242daafcee6aa9d7269f17d4efe271e1b9a529178d7dc139cd18747090bf9d60295d0ce74309a78852a9caadf0af48aae1c6253839624076224374bc63f",
        ),
    )

    private fun RecoveryPhrase.entropyHex(): String = useEntropy { it.toHex() }

    // ---- Official vectors --------------------------------------------------

    @Test
    fun entropyEncodesToTheOfficialMnemonic() {
        for (v in vectors) {
            RecoveryPhrase.fromEntropy(hex(v.entropy)).use { phrase ->
                assertEquals(v.mnemonic, phrase.words().joinToString(" "), "entropy ${v.entropy}")
            }
        }
    }

    @Test
    fun officialMnemonicDecodesToItsEntropy() {
        for (v in vectors) {
            RecoveryPhrase.parse(v.mnemonic).use { assertEquals(v.entropy, it.entropyHex()) }
            RecoveryPhrase.fromWords(v.mnemonic.split(" ")).use {
                assertEquals(v.entropy, it.entropyHex())
            }
        }
    }

    @Test
    fun allEightTwelveWordVectorsArePresent() = assertEquals(8, vectors.size)

    // ---- Round trips ------------------------------------------------------

    @Test
    fun randomPhrasesRoundTrip() {
        repeat(500) {
            RecoveryPhrase.generate().use { original ->
                val words = original.words()
                assertEquals(RecoveryPhrase.WORD_COUNT, words.size)
                RecoveryPhrase.parse(words.joinToString(" ")).use { parsed ->
                    assertEquals(original.entropyHex(), parsed.entropyHex())
                }
            }
        }
    }

    @Test
    fun generatedPhrasesDiffer() {
        val a = RecoveryPhrase.generate()
        val b = RecoveryPhrase.generate()
        assertFalse(a.entropyHex() == b.entropyHex())
        a.close()
        b.close()
    }

    /** No new String holds the phrase: each word is the wordlist's own instance. */
    @Test
    fun wordsAreTheWordlistsOwnStrings() {
        RecoveryPhrase.parse(vectors[4].mnemonic).use { phrase ->
            for (word in phrase.words()) {
                assertSame(Bip39EnglishWordlist.words[Bip39EnglishWordlist.words.indexOf(word)], word)
            }
        }
    }

    // ---- Input handling ----------------------------------------------------

    @Test
    fun caseAndWhitespaceAreIgnored() {
        val messy = "  LEGAL winner\tThank year\n\nwave sausage worth useful legal winner thank YELLOW  "
        RecoveryPhrase.parse(messy).use { assertEquals(vectors[1].entropy, it.entropyHex()) }

        val fields = vectors[1].mnemonic.split(" ").map { " ${it.uppercase()} " }
        RecoveryPhrase.fromWords(fields).use { assertEquals(vectors[1].entropy, it.entropyHex()) }
    }

    @Test
    fun wrongWordCountIsReported() {
        val words = vectors[0].mnemonic.split(" ")
        for (text in listOf("", "   ", words.drop(1).joinToString(" "), (words + "about").joinToString(" "))) {
            val e = assertFailsWith<InvalidRecoveryPhraseException> { RecoveryPhrase.parse(text) }
            assertEquals(InvalidRecoveryPhraseException.Reason.WRONG_WORD_COUNT, e.reason)
            assertNull(e.position)
        }
        val e = assertFailsWith<InvalidRecoveryPhraseException> { RecoveryPhrase.fromWords(words.drop(1)) }
        assertEquals(InvalidRecoveryPhraseException.Reason.WRONG_WORD_COUNT, e.reason)
    }

    /** The position is reported; the word never is, since a typo is close to the real word. */
    @Test
    fun unknownWordIsReportedByPositionOnly() {
        val words = vectors[5].mnemonic.split(" ").toMutableList()
        words[4] = "babyy"
        for (attempt in listOf(
            { RecoveryPhrase.parse(words.joinToString(" ")) },
            { RecoveryPhrase.fromWords(words) },
        )) {
            val e = assertFailsWith<InvalidRecoveryPhraseException> { attempt() }
            assertEquals(InvalidRecoveryPhraseException.Reason.UNKNOWN_WORD, e.reason)
            assertEquals(5, e.position)
            assertFalse(e.message!!.contains("baby"), "message must not contain the word")
        }
    }

    @Test
    fun nonAsciiAndEmptyFieldsAreUnknownWords() {
        val words = vectors[0].mnemonic.split(" ").toMutableList()
        words[0] = "abandön"
        assertEquals(1, assertFailsWith<InvalidRecoveryPhraseException> { RecoveryPhrase.fromWords(words) }.position)
        words[0] = "   "
        assertEquals(1, assertFailsWith<InvalidRecoveryPhraseException> { RecoveryPhrase.fromWords(words) }.position)
    }

    @Test
    fun badChecksumIsReported() {
        // Twelve zero indices: the checksum nibble is 0, but SHA-256 of sixteen
        // zero bytes starts 0x37, so it must be 3 ("...abandon about").
        val allAbandon = List(12) { "abandon" }.joinToString(" ")
        // Two words swapped in an official vector.
        val swapped = vectors[6].mnemonic.split(" ").toMutableList().also {
            val t = it[0]; it[0] = it[1]; it[1] = t
        }.joinToString(" ")
        for (text in listOf(allAbandon, swapped)) {
            val e = assertFailsWith<InvalidRecoveryPhraseException> { RecoveryPhrase.parse(text) }
            assertEquals(InvalidRecoveryPhraseException.Reason.BAD_CHECKSUM, e.reason)
            assertNull(e.position)
        }
    }

    @Test
    fun isWordChecksMembership() {
        assertTrue(RecoveryPhrase.isWord("zoo"))
        assertTrue(RecoveryPhrase.isWord(" Abandon "))
        assertFalse(RecoveryPhrase.isWord("zo"))
        assertFalse(RecoveryPhrase.isWord("zooo"))
        assertFalse(RecoveryPhrase.isWord(""))
    }

    // ---- The recovery key ---------------------------------------------------

    private val salt = ByteArray(VaultCrypto.SALT_BYTES) { (it * 7).toByte() }

    @Test
    fun recoveryKeyIsDeterministicAndDependsOnSalt() {
        RecoveryPhrase.parse(vectors[2].mnemonic).use { phrase ->
            val a = phrase.deriveRecoveryKey(salt, Argon2idParameters.FLOOR)
            val b = phrase.deriveRecoveryKey(salt, Argon2idParameters.FLOOR)
            val c = phrase.deriveRecoveryKey(salt.copyOf().also { it[0] = 1 }, Argon2idParameters.FLOOR)
            assertEquals(VaultCrypto.KEY_BYTES, a.size)
            assertTrue(a.contentEquals(b))
            assertFalse(a.contentEquals(c))
            listOf(a, b, c).forEach { it.close() }
        }
    }

    /** Spec §3.4: Argon2id over the raw entropy, exactly as `crypto_pwhash` computes it. */
    @Test
    fun recoveryKeyIsArgon2idOverTheRawEntropy() {
        RecoveryPhrase.parse(vectors[3].mnemonic).use { phrase ->
            val expected = VaultCrypto.deriveKeyFromPassword(
                password = hex(vectors[3].entropy),
                salt = salt,
                opsLimit = Argon2idParameters.FLOOR.opsLimit,
                memLimit = Argon2idParameters.FLOOR.memLimit,
            )
            val actual = phrase.deriveRecoveryKey(salt, Argon2idParameters.FLOOR)
            assertTrue(expected.contentEquals(actual))
            expected.close()
            actual.close()
        }
    }

    /** Spec §3.4: this is not a BIP-39 wallet seed, and must never become one. */
    @Test
    fun recoveryKeyIsNotTheBip39Seed() {
        for (v in vectors.take(2)) {
            RecoveryPhrase.parse(v.mnemonic).use { phrase ->
                val key = phrase.deriveRecoveryKey(salt, Argon2idParameters.FLOOR)
                val seed = hex(v.seed)
                key.use { k ->
                    assertFalse(k.contentEquals(seed.copyOfRange(0, 32)))
                    assertFalse(k.contentEquals(seed.copyOfRange(32, 64)))
                }
                key.close()
            }
        }
    }

    // ---- Key-material hygiene ----------------------------------------------

    @Test
    fun closeWipesAndLaterUseThrows() {
        val phrase = RecoveryPhrase.parse(vectors[0].mnemonic)
        phrase.close()
        assertTrue(phrase.isClosed)
        assertFailsWith<IllegalStateException> { phrase.words() }
        assertFailsWith<IllegalStateException> { phrase.deriveRecoveryKey(salt, Argon2idParameters.FLOOR) }
        phrase.close() // idempotent
    }

    @Test
    fun toStringNeverShowsWords() {
        RecoveryPhrase.parse(vectors[1].mnemonic).use { phrase ->
            val text = phrase.toString()
            assertFalse(vectors[1].mnemonic.split(" ").any { text.contains(it) }, text)
        }
    }

    @Test
    fun entropyMustBeSixteenBytes() {
        assertFailsWith<IllegalArgumentException> { RecoveryPhrase.fromEntropy(ByteArray(15)) }
        assertFailsWith<IllegalArgumentException> { RecoveryPhrase.fromEntropy(ByteArray(32)) }
    }

    @Test
    fun entropyIsCopiedNotAdopted() {
        val input = hex(vectors[4].entropy)
        RecoveryPhrase.fromEntropy(input).use { phrase ->
            input.fill(0)
            assertContentEquals(hex(vectors[4].entropy), phrase.useEntropy { it.copyOf() })
        }
    }
}
