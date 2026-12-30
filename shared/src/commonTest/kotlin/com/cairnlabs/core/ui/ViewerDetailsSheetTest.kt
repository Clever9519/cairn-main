package com.cairnlabs.core.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Details of an open photo that come up with the finger: where the sheet stands (its movement jumps here). */
class ViewerDetailsSheetTest {
    private var closed = 0
    private fun sheet() = RisingSheet(CoroutineScope(Dispatchers.Unconfined)).apply {
        animate = false
        onClosed = { closed++ }
    }

    @Test
    fun itFollowsTheFingerAndIsNeverHigherThanItIs() {
        val s = sheet()
        s.hold()
        s.by(30f)
        assertEquals(0f, s.shown, "not measured yet: nothing to see")
        s.sized(400f)
        assertEquals(30f, s.shown)
        s.by(-10f)
        assertEquals(20f to 380f, s.shown to s.hiddenPx)
        assertEquals(380f, s.by(1_000f), "what it took of it")
        assertEquals(1f, s.part)
        assertFalse(s.isOpen, "still held")
        s.open()
        assertTrue(s.isOpen)
        assertEquals(0, closed)
    }

    @Test
    fun letGoTooSoonItGoesBackAndSaysSoOnce() {
        val s = sheet()
        s.hold()
        s.sized(400f)
        s.by(20f)
        s.close()
        assertEquals(0f, s.shown)
        assertEquals(1, closed)
    }

    @Test
    fun theButtonOpensItOnceItIsMeasuredAndItKeepsToItsHeight() {
        val s = sheet()
        s.open()
        assertEquals(0f, s.part)
        s.sized(400f)
        assertEquals(400f, s.shown)
        s.sized(520f)
        assertEquals(520f, s.shown, "the people came")
        s.sized(300f)
        assertEquals(300f to 0f, s.shown to s.hiddenPx)
    }

    @Test
    fun aPullDownClosesFarOrFastEnough() {
        assertTrue(sheetCloses(72f, 0f))
        assertFalse(sheetCloses(71f, 0f))
        assertTrue(sheetCloses(5f, 400f))
        assertFalse(sheetCloses(0f, 900f), "a fling of the list inside")
        assertFalse(sheetCloses(200f, -400f), "thrown back up")
        val s = sheet()
        s.open()
        s.sized(400f)
        s.by(-60f)
        s.letGo(0f, density = 1f)
        assertEquals(400f, s.shown)
        s.by(-60f)
        s.letGo(0f, density = 0.5f)
        assertEquals(0f to 1, s.shown to closed)
    }

    /** Back while a finger still holds it: letting go does not open it again. */
    @Test
    fun aLateReleaseAfterAClose() {
        val s = sheet()
        s.open()
        s.sized(400f)
        s.by(-20f)
        assertTrue(s.held)
        s.close()
        s.letGo(900f, density = 1f)
        assertEquals(0f to false, s.shown to s.isOpen)
        assertEquals(1, closed)
    }

    @Test
    fun droppedItIsGoneWithoutAWord() {
        val s = sheet()
        s.open()
        s.sized(400f)
        s.drop()
        assertEquals(0f, s.shown)
        assertFalse(s.isOpen)
        assertEquals(0, closed)
        // The next photo's opens as the first did.
        s.open()
        s.sized(400f)
        assertEquals(400f, s.shown)
    }
}
