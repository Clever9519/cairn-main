package com.cairnlabs.core.setup

import com.cairnlabs.core.crypto.Bip39EnglishWordlist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The delete key of the recovery word pad: letters first, then the words already accepted. */
class PhraseSlotsTest {

    private fun word(text: String) = Bip39EnglishWordlist.words.first { it == text }

    private fun slots(vararg accepted: String) = PhraseSlots().apply { for (w in accepted) accept(word(w)) }

    private fun full() = PhraseSlots().apply { for (w in Bip39EnglishWordlist.words.take(12)) accept(w) }

    /** What the pad does for a letter key: the letter, then a word that nothing else starts with is taken. */
    private fun PhraseSlots.key(c: Char) {
        if (entry.append(c)) entry.autoAcceptable()?.let(::accept)
    }

    @Test
    fun aLetterBeingTypedGoesFirst() {
        val s = slots("abandon")
        s.key('z'); s.key('o')
        s.delete()
        assertEquals("z", s.entry.typed)
        assertEquals(1, s.current)
        s.delete()
        assertEquals("", s.entry.typed)
        assertEquals(1, s.current, "the last letter's delete does not also go back")
        assertEquals("abandon", s.words[0])
    }

    @Test
    fun theFirstSlotEmptyHasNothingToDelete() {
        val s = PhraseSlots()
        assertFalse(s.canDelete)
        s.delete() // a tap that was already on its way
        assertEquals(0, s.current)
        assertEquals("", s.entry.typed)
        s.key('a')
        assertTrue(s.canDelete)
        s.delete()
        assertFalse(s.canDelete)

        val others = full()
        others.select(0)
        repeat(word("abandon").length) { others.delete() }
        assertNull(others.words[0])
        assertFalse(others.canDelete, "off there even when later slots are filled")
    }

    @Test
    fun theWordJustAcceptedIsReopenedWithoutItsLastLetter() {
        val s = slots("zebra", "abandon")
        assertEquals(2, s.current)
        assertTrue(s.canDelete)
        s.delete()
        assertEquals(1, s.current)
        assertEquals("abando", s.entry.typed)
        assertNull(s.words[1], "it no longer counts as filled")
        for (left in listOf("aband", "aban", "aba", "ab", "a", "")) {
            s.delete()
            assertEquals(left, s.entry.typed)
            assertEquals(1, s.current)
        }
        assertEquals("zebra", s.words[0])
        s.delete()
        assertEquals(0, s.current)
        assertEquals("zebr", s.entry.typed)
    }

    @Test
    fun anEmptySlotBeforeIsOnlySelected() {
        val s = slots("zebra")
        s.select(5)
        s.delete()
        assertEquals(4, s.current)
        assertEquals("", s.entry.typed)
        assertEquals("zebra", s.words[0])
    }

    @Test
    fun aFilledSlotInTheMiddleIsReopenedWhereItIs() {
        val s = full()
        val before = s.words.toList()
        s.select(4)
        assertTrue(s.canDelete)
        s.delete()
        assertEquals(4, s.current)
        assertEquals(before[4]!!.dropLast(1), s.entry.typed)
        assertEquals(before.filterIndexed { i, _ -> i != 4 }, s.words.filterIndexed { i, _ -> i != 4 })
    }

    @Test
    fun withAllTwelveFilledDeleteReopensTheLastAndSubmitGoesOff() {
        val s = full()
        val last = s.words[11]!!
        assertTrue(s.allFilled)
        assertEquals(11, s.current)
        s.delete()
        assertFalse(s.allFilled)
        assertEquals(11, s.current)
        assertEquals(last.dropLast(1), s.entry.typed)
        s.accept(last)
        assertTrue(s.allFilled)
        assertEquals(11, s.current)
    }

    @Test
    fun reopeningNeverAcceptsAWordByItself() {
        for (w in Bip39EnglishWordlist.words) {
            val s = PhraseSlots().apply { accept(w) }
            repeat(w.length) { n ->
                s.delete()
                assertEquals(w.dropLast(n + 1), s.entry.typed)
                assertEquals(0, s.current)
                assertTrue(s.words.all { it == null }, w)
                assertNull(s.entry.autoAcceptable(), "$w itself still starts with what is left")
            }
            assertFalse(s.canDelete)
        }
    }

    @Test
    fun aWordThatStartsOthersReopensToo() {
        for (w in listOf("act", "law")) {
            val s = slots(w)
            s.delete()
            assertEquals(w.dropLast(1), s.entry.typed)
            s.key(w.last())
            assertEquals(w, s.entry.typed, "$w waits for its chip, as longer words start with it")
            assertNull(s.words[0])
            s.accept(s.entry.suggestions().first())
            assertEquals(w, s.words[0])
        }
        // "lawn" leaves "law", a whole word: still not taken.
        val s = slots("lawn")
        s.delete()
        assertEquals("law", s.entry.exactMatch())
        assertNull(s.words[0])
    }

    @Test
    fun aThreeLetterWordIsReopenedAndTakenAgainAtItsLastLetter() {
        val s = slots("zoo")
        s.delete()
        assertEquals("zo", s.entry.typed)
        s.key('o')
        assertSame(Bip39EnglishWordlist.words.last(), s.words[0], "the wordlist's own String")
        assertEquals(1, s.current)
        assertEquals("", s.entry.typed)
    }

    @Test
    fun aReopenedWordAcceptedAgainMovesToTheNextEmptySlot() {
        val s = slots("zebra", "abandon", "zoo")
        s.select(1)
        s.delete()
        s.key('n')
        assertEquals("abandon", s.words[1])
        assertEquals(3, s.current, "past the third, which is filled")
    }

    @Test
    fun aHalfDeletedWordDoesNotComeBackWhenAnotherSlotIsTapped() {
        val s = full()
        s.select(4)
        s.delete()
        s.select(7)
        assertEquals("", s.entry.typed)
        assertNull(s.words[4])
        assertFalse(s.allFilled)
        s.select(4)
        assertEquals("", s.entry.typed)
        assertNull(s.words[4])
    }

    @Test
    fun clearForgetsWordsAndLetters() {
        val s = slots("zebra", "abandon")
        s.delete()
        s.clear()
        assertTrue(s.words.all { it == null })
        assertEquals("", s.entry.typed)
        assertFalse(s.canDelete)
    }

    @Test
    fun toStringNeverContainsTheWords() {
        assertEquals("PhraseSlots(current=1)", slots("zebra").toString())
    }
}
