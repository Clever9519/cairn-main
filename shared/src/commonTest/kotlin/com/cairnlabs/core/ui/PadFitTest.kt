package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P32.12: a tester's Galaxy S24 had to scroll setup's PIN page to reach 0; it had only been measured as fitting on the
 * S25 Ultra. The pads now fit their page ([fittedSize]). A pad cannot be laid out on a JVM, so the page is modelled:
 * setup's compact PIN pad is its dots (36 dp, 10 dp gap) and four rows of keys 3 dp apart, under and over whatever
 * else the page holds.
 */
class PadFitTest {

    private val most = KEY_MOST.value
    private val least = KEY_LEAST.value

    /** Setup's compact PIN pad at key size [key], dp. */
    private fun pinPad(key: Float) = 36f + 10f + 4 * (key + 6f)

    /** The page's height with [others] dp of header, hint and buttons around the pad. */
    private fun page(others: Float, key: Float) = others + pinPad(key)

    /** One fit, the way the pad does it: from the page as it was laid out at [key]. */
    private fun fit(viewport: Float, others: Float, key: Float = most) =
        fittedSize(viewport.toInt(), page(others, key).toInt(), key, rows = 4, least = least, most = most)

    @Test
    fun aTallPhoneKeepsTheFullSizeKeys() {
        // An S25 Ultra-like screen: the page fits with room to spare.
        assertEquals(most, fit(viewport = 820f, others = 380f))
    }

    @Test
    fun aShortPhoneShrinksTheKeysSoTheWholePageFitsWithoutAScroll() {
        // A page 60 dp too tall for its screen (an S24 with display size raised, say): each of the four rows gives up 15 dp.
        val viewport = 700f
        val others = viewport - pinPad(most) + 60f
        val key = fit(viewport, others)
        assertEquals(most - 15f, key)
        assertTrue(page(others, key) <= viewport, "the 0, ⌫ and ✓ row is on screen")
    }

    @Test
    fun theKeysNeverGetSmallerThanTheLeastAndThePageScrollsInstead() {
        // A 360×640 phone at large text: even 56 dp keys leave the page too tall, so it scrolls, as before.
        val viewport = 540f
        val others = 420f
        val key = fit(viewport, others)
        assertEquals(least, key)
        assertTrue(page(others, key) > viewport)
        assertTrue(least >= 48f, "still at least a 48 dp touch target")
    }

    @Test
    fun keysThatWereShrunkGrowBackWhenTheScreenGetsTaller() {
        val others = 400f
        val small = fit(viewport = 700f, others = others)
        assertTrue(small < most)
        // The window grew (a fold opened, the nav bar hid): the fit from the smaller keys gives the room back.
        assertEquals(most, fit(viewport = 900f, others = others, key = small))
    }

    @Test
    fun aFitIsExactSoASecondFitChangesNothing() {
        val viewport = 700f
        val others = viewport - pinPad(most) + 40f
        val key = fit(viewport, others)
        assertEquals(key, fit(viewport, others, key = key))
    }

    @Test
    fun thePatternSquareGivesUpTheWholeOverflowItself() {
        // One square: its side shrinks by all of the overflow, between its least and most.
        val most = PATTERN_MOST.value
        val least = PATTERN_LEAST.value
        assertEquals(most - 50f, fittedSize(700, 750, most, rows = 1, least = least, most = most))
        assertEquals(least, fittedSize(500, 750, most, rows = 1, least = least, most = most))
        assertEquals(most, fittedSize(900, 750, most, rows = 1, least = least, most = most))
    }
}
