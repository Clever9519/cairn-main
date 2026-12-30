package com.cairnlabs.core.setup

import com.cairnlabs.core.crypto.Bip39EnglishWordlist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P5.2: typing recovery words on the app's own keypad. */
class PhraseEntryTest {

    private fun typed(letters: String) = PhraseEntry().apply { for (c in letters) append(c) }

    @Test
    fun nothingIsSuggestedBeforeALetter() {
        assertEquals(emptyList(), PhraseEntry().suggestions())
    }

    @Test
    fun suggestionsAreTheWordsThatStartWithWhatWasTyped() {
        assertEquals(listOf("abandon", "ability", "able", "about"), typed("ab").suggestions())
        assertEquals(listOf("zebra", "zero", "zone", "zoo"), typed("z").suggestions())
        assertEquals(listOf("zoo"), typed("zoo").suggestions())
    }

    @Test
    fun suggestionsAreTheWordlistsOwnStrings() {
        val word = typed("zoo").suggestions().single()
        assertSame(Bip39EnglishWordlist.words.last(), word, "no new String holding the word")
    }

    @Test
    fun fourLettersPickOneWordAndAThreeLetterWordIsOfferedFirst() {
        for (word in Bip39EnglishWordlist.words) {
            val suggestions = typed(word.take(4)).suggestions(limit = 10)
            if (word.length >= 4) {
                assertEquals(listOf(word), suggestions, word)
            } else {
                assertSame(word, suggestions.first(), word)
            }
        }
    }

    @Test
    fun aLetterThatStartsNoWordIsRefused() {
        val entry = typed("zo")
        assertFalse(entry.append('x'))
        assertEquals(2, entry.length)
        assertFalse('x' in entry.possibleNextLetters())
        assertTrue('o' in entry.possibleNextLetters())
        assertTrue('n' in entry.possibleNextLetters())
    }

    @Test
    fun aShortWordThatIsAPrefixOfLongerOnesIsStillOffered() {
        // "act" is a word and also starts "action", "actor", "actress", "actual".
        assertEquals("act", typed("act").suggestions().first())
    }

    @Test
    fun clearAndRemoveLastWork() {
        val entry = typed("abs")
        entry.removeLast()
        assertEquals(2, entry.length)
        assertEquals('b', entry.letterAt(1))
        entry.clear()
        assertEquals(0, entry.length)
        assertTrue('a' in entry.possibleNextLetters(), "after clear, every first letter is possible again")
    }

    @Test
    fun toStringNeverContainsTheLetters() {
        assertEquals("PhraseEntry(length=3)", typed("zoo").toString())
    }

    // ---- P27.3: exact match first, and a whole unique word is taken ----

    @Test
    fun aTypedWholeWordIsTheFirstChipThenTheLongerOnes() {
        assertEquals(listOf("law", "lawn", "lawsuit"), typed("law").suggestions())
        assertEquals("law", typed("law").exactMatch())
        assertEquals(null, typed("la").exactMatch())
        assertEquals(null, PhraseEntry().exactMatch())
    }

    @Test
    fun onlyAWholeWordNothingElseStartsWithIsAccepted() {
        assertEquals(null, typed("law").autoAcceptable(), "lawn and lawsuit also start with it")
        assertEquals("zoo", typed("zoo").autoAcceptable())
        assertEquals("abandon", typed("abandon").autoAcceptable())
        for (word in Bip39EnglishWordlist.words) {
            val others = Bip39EnglishWordlist.words.count { it != word && it.startsWith(word) }
            for (n in 1..word.length) {
                val got = typed(word.take(n)).autoAcceptable()
                if (n == word.length && others == 0) assertEquals(word, got, word)
                else if (n < word.length && Bip39EnglishWordlist.words.contains(word.take(n))) Unit // a shorter list word, judged on its own
                else assertEquals(null, got, "${word.take(n)} of $word: a prefix is never filled in")
            }
        }
    }

    @Test
    fun theTypedLettersShowAndGoWithClear() {
        val entry = typed("zo")
        assertEquals("zo", entry.typed)
        entry.removeLast()
        assertEquals("z", entry.typed)
        entry.clear()
        assertEquals("", entry.typed)
    }
}
