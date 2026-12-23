package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** P5.1: the grid's geometry and Android's pick-up rule. */
class PatternGridTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun drawn(vararg dots: Int): ByteArray {
        val entry = SecretEntry.pattern()
        for (d in dots) PatternGrid.touch(entry, d)
        return entry.peek { bytes, length -> bytes.copyOf(length) }.also { entry.close() }
    }

    @Test
    fun theDotHalfwayAlongAStraightMoveIsFound() {
        assertEquals(1, PatternGrid.between(0, 2))
        assertEquals(4, PatternGrid.between(0, 8))
        assertEquals(4, PatternGrid.between(2, 6))
        assertEquals(4, PatternGrid.between(1, 7))
        assertEquals(5, PatternGrid.between(8, 2))
        assertEquals(-1, PatternGrid.between(0, 5), "a knight's move crosses no dot")
        assertEquals(-1, PatternGrid.between(0, 1), "neighbours have nothing between them")
        assertEquals(-1, PatternGrid.between(4, 4))
    }

    @Test
    fun aDotPassedOverIsPickedUpFirst() {
        assertContentEquals(byteArrayOf(0, 1, 2), drawn(0, 2))
        assertContentEquals(byteArrayOf(0, 4, 8), drawn(0, 8))
        assertContentEquals(byteArrayOf(6, 3, 0, 1, 2), drawn(6, 0, 2))
    }

    @Test
    fun aDotAlreadyInIsNotPickedUpAgain() {
        assertContentEquals(byteArrayOf(1, 0, 2), drawn(1, 0, 2))
        assertContentEquals(byteArrayOf(0, 5, 1), drawn(0, 5, 1))
    }

    @Test
    fun touchingAUsedDotDoesNothing() {
        val entry = SecretEntry.pattern()
        PatternGrid.touch(entry, 3)
        assertFalse(PatternGrid.touch(entry, 3))
        assertEquals(1, entry.length)
    }

    @Test
    fun aTouchHitsADotOnlyNearItsCentre() {
        val side = 300f // cells of 100, centres at 50, 150, 250
        assertEquals(0, PatternGrid.hit(50f, 50f, side))
        assertEquals(4, PatternGrid.hit(150f, 150f, side))
        assertEquals(8, PatternGrid.hit(270f, 260f, side))
        assertEquals(5, PatternGrid.hit(250f, 175f, side), "25 from the centre is inside a radius of 30")
        assertEquals(-1, PatternGrid.hit(100f, 100f, side), "the corner between four cells hits nothing")
        assertEquals(-1, PatternGrid.hit(-1f, 50f, side))
        assertEquals(-1, PatternGrid.hit(50f, 300f, side))
        assertEquals(-1, PatternGrid.hit(50f, 50f, 0f))
    }

    @Test
    fun thePatternCountsMatchThePublishedOnes() {
        // The standard counts for Android's grid, which spec §3.2 quotes.
        val expected = mapOf(4 to 1_624L, 5 to 7_152L, 6 to 26_016L, 7 to 72_912L, 8 to 140_704L, 9 to 140_704L)
        for ((dots, count) in expected) assertEquals(count, PatternGrid.countPatterns(dots), "$dots dots")
        assertEquals(389_112L, (4..9).sumOf { PatternGrid.countPatterns(it) })
    }
}
