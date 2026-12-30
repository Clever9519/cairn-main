package com.cairnlabs.core.ui

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Private gallery 2b: the steps a pinch moves through, their ends, and what is shown after a turn. */
class GridZoomTest {
    @AfterTest
    fun reset() {
        GridZoomMemory.chosen = null
        GridZoomMemory.counts = emptyList()
        GridZoomMemory.current = 3
    }

    @Test
    fun aPhoneOffersTwoToSixAndANarrowOneNoSix() {
        assertEquals(listOf(2, 3, 4, 6), GridZoom.phoneCounts(narrow = false))
        assertEquals(listOf(2, 3, 4), GridZoom.phoneCounts(narrow = true))
    }

    @Test
    fun aWideWindowOffersEvenCountsWithTilesOfAtLeastTheMinimum() {
        // 800 px, 2 px gaps, 64 px tiles: 12 fit, so 2 to 12 in even steps.
        assertEquals(listOf(2, 4, 6, 8, 10, 12), GridZoom.wideCounts(800, 2, 64, 8))
        // The default is always there, even if it is not even.
        assertTrue(5 in GridZoom.wideCounts(800, 2, 64, 5))
        // A window too small for two tiles still offers 2.
        assertEquals(listOf(2), GridZoom.wideCounts(50, 2, 64, 2))
    }

    @Test
    fun theChoiceIsShownOrTheNearestCount() {
        val phone = listOf(2, 3, 4, 6)
        assertEquals(3, GridZoom.shown(phone, 3, null), "nothing chosen: the default")
        assertEquals(6, GridZoom.shown(phone, 3, 6))
        // After turning a wide window's 10 into a phone: the nearest a phone has.
        assertEquals(6, GridZoom.shown(phone, 3, 10))
        // Equally near: the fewer columns, the bigger tiles.
        assertEquals(4, GridZoom.shown(listOf(4, 6), 4, 5))
    }

    @Test
    fun aStepMovesOneCountAndStopsAtEitherEnd() {
        val phone = listOf(2, 3, 4, 6)
        assertEquals(2, GridZoom.step(phone, 3, bigger = true))
        assertEquals(4, GridZoom.step(phone, 3, bigger = false))
        assertEquals(6, GridZoom.step(phone, 4, bigger = false))
        assertEquals(6, GridZoom.step(phone, 6, bigger = false), "the smallest tiles stay")
        assertEquals(2, GridZoom.step(phone, 2, bigger = true), "the biggest tiles stay")
        // From a count the list lacks: from the nearest one.
        assertEquals(4, GridZoom.step(phone, 5, bigger = true))
    }

    @Test
    fun onlyAPinchBigEnoughCounts() {
        assertEquals(true, GridZoom.pinch(1.3f))
        assertEquals(false, GridZoom.pinch(0.7f))
        assertNull(GridZoom.pinch(1.1f))
        assertNull(GridZoom.pinch(0.9f))
        assertNull(GridZoom.pinch(1f))
    }

    @Test
    fun theMemoryStepsFromWhatIsOnScreen() {
        GridZoomMemory.counts = listOf(2, 3, 4, 6)
        GridZoomMemory.current = 3
        GridZoomMemory.step(bigger = false)
        assertEquals(4, GridZoomMemory.chosen)
        // At an end nothing changes, so nothing is chosen anew.
        GridZoomMemory.chosen = null
        GridZoomMemory.current = 6
        GridZoomMemory.step(bigger = false)
        assertNull(GridZoomMemory.chosen)
    }
}
