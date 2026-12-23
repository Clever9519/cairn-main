package com.cairnlabs.core.unlock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.1: the strength checks and what each secret is worth (spec §3.2). */
class SecretStrengthTest {

    private fun pattern(vararg dots: Int) = PatternRules.assess(ByteArray(dots.size) { dots[it].toByte() })
    private fun pin(digits: String) = PinRules.assess(digits.encodeToByteArray())

    @Test
    fun aPatternNeedsFourDotsAndSixAreEncouraged() {
        assertFalse(pattern(0, 1, 4).acceptable)
        val four = pattern(3, 1, 5, 7)
        assertTrue(four.acceptable)
        assertTrue(StrengthWarning.SHORT in four.warnings)
        assertFalse(StrengthWarning.SHORT in pattern(3, 1, 8, 4, 2, 7).warnings)
    }

    @Test
    fun anLIsStraightLines() {
        assertTrue(StrengthWarning.STRAIGHT_LINES in pattern(0, 3, 6, 7, 8).warnings)
        assertTrue(StrengthWarning.STRAIGHT_LINES in pattern(2, 1, 0, 3, 6).warnings)
        assertTrue(StrengthWarning.STRAIGHT_LINES in pattern(0, 4, 8, 7, 6).warnings, "a diagonal and a line")
    }

    @Test
    fun letterShapesAreCaughtInEveryRotationMirrorAndDirection() {
        val zs = listOf(
            intArrayOf(0, 1, 2, 4, 6, 7, 8), // Z
            intArrayOf(8, 7, 6, 4, 2, 1, 0), // Z backwards
            intArrayOf(2, 1, 0, 4, 8, 7, 6), // S-shaped mirror of Z
            intArrayOf(0, 3, 6, 4, 2, 5, 8), // Z turned a quarter
        )
        for (z in zs) assertTrue(StrengthWarning.COMMON_SHAPE in pattern(*z).warnings, z.joinToString())
        assertTrue(StrengthWarning.COMMON_SHAPE in pattern(0, 1, 2, 5, 8, 7, 6, 3).warnings, "the square")
        assertTrue(StrengthWarning.COMMON_SHAPE in pattern(6, 3, 0, 4, 8, 5, 2).warnings, "N")
        assertTrue(StrengthWarning.COMMON_SHAPE in pattern(0, 1, 2, 5, 4, 3, 6, 7, 8).warnings, "the snake")
    }

    @Test
    fun anIrregularPatternHasNoWarnings() {
        val a = pattern(3, 1, 8, 4, 2, 7)
        assertTrue(a.acceptable)
        assertEquals(emptySet(), a.warnings)
    }

    @Test
    fun aPinIsSixToSixteenDigits() {
        assertFalse(pin("83927").acceptable)
        assertTrue(pin("839274").acceptable)
        assertTrue(pin("8392740516283947").acceptable)
        assertFalse(pin("83927405162839471").acceptable)
        assertFalse(pin("83927a").acceptable, "digits only")
    }

    @Test
    fun underEightDigitsIsShort() {
        assertEquals(setOf(StrengthWarning.SHORT), pin("839274").warnings)
        assertEquals(emptySet(), pin("83920571").warnings)
    }

    @Test
    fun theObviousPinsAreFlagged() {
        assertTrue(StrengthWarning.ONE_DIGIT in pin("000000").warnings)
        assertTrue(StrengthWarning.ONE_DIGIT in pin("77777777").warnings)
        assertTrue(StrengthWarning.SEQUENCE in pin("123456").warnings)
        assertTrue(StrengthWarning.SEQUENCE in pin("987654").warnings)
        assertTrue(StrengthWarning.SEQUENCE in pin("567890").warnings, "wrapping past 9")
        assertTrue(StrengthWarning.SEQUENCE in pin("12345678").warnings)
        assertTrue(StrengthWarning.REPEATED_BLOCK in pin("121212").warnings)
        assertTrue(StrengthWarning.REPEATED_BLOCK in pin("12341234").warnings)
        assertTrue(StrengthWarning.REPEATED_BLOCK in pin("839839").warnings)
        assertTrue(StrengthWarning.COMMON in pin("147258").warnings)
        assertTrue(StrengthWarning.COMMON in pin("159753").warnings)
    }

    @Test
    fun datesAreFlaggedInTheCommonOrders() {
        assertTrue(StrengthWarning.DATE in pin("250690").warnings, "DDMMYY")
        assertTrue(StrengthWarning.DATE in pin("062590").warnings, "MMDDYY")
        assertTrue(StrengthWarning.DATE in pin("900625").warnings, "YYMMDD")
        assertTrue(StrengthWarning.DATE in pin("25061990").warnings, "DDMMYYYY")
        assertTrue(StrengthWarning.DATE in pin("06251990").warnings, "MMDDYYYY")
        assertTrue(StrengthWarning.DATE in pin("19900625").warnings, "YYYYMMDD")
        assertFalse(StrengthWarning.DATE in pin("31041990").warnings, "April has 30 days")
        assertFalse(StrengthWarning.DATE in pin("25061850").warnings, "outside 1900–2099")
    }

    @Test
    fun theWorthIsTheTeeFigureForTheExactLength() {
        // Spec §3.2's table, TEE column.
        assertEquals("Malware on your unlocked phone could try every 6-dot pattern in about 8 minutes.", pattern(3, 1, 8, 4, 2, 7).worthText())
        assertEquals("Malware on your unlocked phone could try every 6-digit PIN in about 5 hours.", pin("839274").worthText())
        assertEquals("Malware on your unlocked phone could try every 8-digit PIN in about 23 days.", pin("83920571").worthText())
        assertEquals("Malware on your unlocked phone could try every 10-digit PIN in about 6 years.", pin("8392057164").worthText())
        assertEquals(26_016L, pattern(3, 1, 8, 4, 2, 7).space)
        assertEquals(100_000_000L, pin("83920571").space)
    }

    @Test
    fun durationsReadNaturally() {
        assertEquals("about 30 seconds", describeDuration(1_624 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 2 minutes", describeDuration(7_152 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 46 minutes", describeDuration(140_704 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 7 months", describeDuration(1e9 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 6 thousand years", describeDuration(1e13 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 6 million years", describeDuration(1e16 * Assessment.SECONDS_PER_GUESS))
        assertEquals("about 2 hours", describeDuration(7_200.0))
        assertEquals("about 1 second", describeDuration(1.0))
    }
}
