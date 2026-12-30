package com.cairnlabs.core.ui

import com.cairnlabs.core.unlock.PatternRules
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.StrengthWarning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P21.33: what the entry page says under the dots, in place of a warnings page. */
class EntryHintTest {

    private fun pin(digits: String) = PinRules.assess(digits.encodeToByteArray())

    private fun hint(digits: String?) = entryHint(
        mismatch = false,
        tooShort = false,
        confirming = false,
        pattern = false,
        drawn = null,
        typed = digits?.let(::pin),
    )!!

    @Test
    fun countsUpToTheMinimum() {
        // P32.13: said before the first key too, so the line is there from the start.
        assertEquals("At least ${PinRules.MIN_DIGITS} digits.", entryHint(false, false, false, false, null, null)!!.line)
        assertEquals("At least ${PinRules.MIN_DIGITS} digits.", hint("12").line)
        assertEquals(Tone.NEUTRAL, hint("12").tone)
    }

    @Test
    fun aGuessablePinSaysSoAndWhy() {
        val h = hint("123456")
        assertEquals(EASY_TO_GUESS, h.line)
        assertEquals(Tone.WARN, h.tone)
        assertTrue(h.why != null && "Counting" in h.why!!, "the sequence, not just short")
    }

    @Test
    fun lengthAloneIsNotCalledEasyToGuess() {
        // P36.1: 6 and 7 digits with no other weakness are told what is safer, not warned.
        for (digits in listOf("839205", "8392057")) {
            val h = hint(digits)
            assertEquals("${PinRules.ENCOURAGED_DIGITS} or more digits is safer.", h.line)
            assertEquals(Tone.NEUTRAL, h.tone)
            assertNull(h.why)
        }
        assertEquals(setOf(StrengthWarning.SHORT), pin("839205").warnings, "the rules themselves are unchanged")
    }

    @Test
    fun goodAndStrong() {
        assertEquals("Good.", hint("83920571").line)
        assertEquals(Tone.OK, hint("83920571").tone)
        assertEquals("Strong.", hint("8392057164").line)
    }

    @Test
    fun mismatchAndTooShortComeFirstAndTheRepeatSaysNothingElse() {
        assertEquals(Tone.ERROR, entryHint(true, false, true, false, null, null)!!.tone)
        assertEquals("Connect at least ${PatternRules.MIN_DOTS} dots.", entryHint(false, true, false, true, null, null)!!.line)
        assertNull(entryHint(false, false, true, false, null, pin("123456")))
    }

    @Test
    fun aWarnedPatternSaysWhy() {
        val drawn = PatternRules.assess(com.cairnlabs.core.unlock.SecretEntry.pattern().apply { for (d in byteArrayOf(0, 1, 2, 5)) appendDot(d.toInt()) })
        val h = entryHint(false, false, false, true, drawn, null)!!
        assertEquals(EASY_TO_GUESS, h.line)
        assertEquals(Tone.WARN, h.tone)
    }

    @Test
    fun theReasonShownIsTheMostTelling() {
        assertEquals(StrengthWarning.COMMON, mainWarning(setOf(StrengthWarning.SHORT, StrengthWarning.COMMON)))
        assertEquals(StrengthWarning.SHORT, mainWarning(setOf(StrengthWarning.SHORT)))
    }
}
