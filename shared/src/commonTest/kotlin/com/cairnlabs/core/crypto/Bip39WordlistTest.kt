package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The embedded wordlist is exactly the published BIP-39 English list.
 *
 * The list is part of the format: one word moved or changed would make every
 * recovery phrase already written down decode to a different key.
 */
class Bip39WordlistTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val words = Bip39EnglishWordlist.words

    /**
     * Rebuilds english.txt (each word followed by `\n`) and hashes it. The
     * expected value is written out here rather than read from the constant,
     * so changing the list and the constant together still fails.
     */
    @Test
    fun matchesThePublishedFileByteForByte() {
        val file = words.joinToString(separator = "") { "$it\n" }.encodeToByteArray()
        val expected = "2f5eed53a4727b4bf8880d8f3f199efc90e58503646d9ff8eff3a2ed3b24dbda"
        assertEquals(13_116, file.size, "size of bip-0039/english.txt")
        assertEquals(expected, VaultCrypto.sha256(file).toHex())
        assertEquals(expected, Bip39EnglishWordlist.PUBLISHED_SHA256)
    }

    @Test
    fun has2048Words() = assertEquals(2048, words.size)

    /** Binary search in RecoveryPhrase depends on this. */
    @Test
    fun isStrictlySorted() {
        for (i in 1 until words.size) {
            assertTrue(words[i - 1] < words[i], "not sorted at index $i")
        }
    }

    @Test
    fun containsOnlyLowerCaseAsciiLetters() {
        for (word in words) {
            assertTrue(word.isNotEmpty() && word.all { it in 'a'..'z' }, "bad word at ${words.indexOf(word)}")
        }
    }

    /** A BIP-39 property: the first four letters identify a word. P5's autocomplete may rely on it. */
    @Test
    fun firstFourLettersAreUnique() {
        assertEquals(words.size, words.map { it.take(4) }.toSet().size)
    }

    @Test
    fun knownPositions() {
        assertEquals("abandon", words[0])
        assertEquals("about", words[3])
        assertEquals("zoo", words[2047])
    }
}
