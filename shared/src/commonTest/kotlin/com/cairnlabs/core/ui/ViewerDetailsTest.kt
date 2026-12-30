package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import com.cairnlabs.core.backup.auto.BackedUpTo
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewerDetailsTest {
    @Test
    fun keptSaysWhereAPhotoIs() {
        assertNull(keptLine(null, waiting = false, away = false))
        assertNull(keptLine(null, waiting = true, away = true), "no backup on: no line")
        assertEquals("On this phone and in the encrypted cloud", keptLine(BackedUpTo.DRIVE, waiting = false, away = false))
        assertEquals("On this phone", keptLine(BackedUpTo.DRIVE, waiting = true, away = false))
        assertEquals("Only in the encrypted cloud", keptLine(BackedUpTo.DRIVE, waiting = false, away = true))
        assertEquals("Only in the encrypted cloud", keptLine(BackedUpTo.DRIVE, waiting = true, away = true))
        for (other in BackedUpTo.entries.filter { it != BackedUpTo.DRIVE }) {
            assertEquals("On this phone and in the encrypted folder", keptLine(other, waiting = false, away = false))
            assertEquals("Only in the encrypted folder", keptLine(other, waiting = false, away = true))
        }
    }

    @Test
    fun theTopShowsTheNameWithoutItsEnding() {
        assertEquals("IMG_1", nameWithoutEnding("IMG_1.jpg"))
        assertEquals("trip.2026", nameWithoutEnding("trip.2026.png"), "only the last part")
        assertEquals(".hidden", nameWithoutEnding(".hidden"), "nothing would be left")
        assertEquals("Beach", nameWithoutEnding("Beach"))
    }

    @Test
    fun aSwipeStartsUpOnlyWhenMainlyUpward() {
        assertTrue(startsSwipeUp(Offset(3f, -10f)))
        assertTrue(startsSwipeUp(Offset(-3f, -10f)))
        assertFalse(startsSwipeUp(Offset(10f, -9f)), "mainly sideways: the pager's")
        assertFalse(startsSwipeUp(Offset(10f, -10f)), "a tie is not mainly up")
        assertFalse(startsSwipeUp(Offset(0f, 10f)), "downward")
    }

    @Test
    fun aSwipeUpOpensFarEnoughOrFastEnough() {
        assertTrue(opensOnSwipeUp(48f, 0f, 0f))
        assertFalse(opensOnSwipeUp(47f, 0f, 399f))
        assertTrue(opensOnSwipeUp(20f, 0f, 400f))
        assertFalse(opensOnSwipeUp(100f, 40f, 0f), "brought back down")
        assertFalse(opensOnSwipeUp(0f, 0f, 900f), "not above where it began")

        val gone = SwipeUpTravel().apply { by(-200f); by(120f) }
        assertFalse(gone.opens(0f, 2f), "100 dp up, then 60 back")
        val kept = SwipeUpTravel().apply { by(-60f); by(-40f) }
        assertTrue(kept.opens(0f, 2f), "50 dp up at density 2")
        assertTrue(SwipeUpTravel().apply { by(-40f) }.opens(-800f, 2f), "a flick: upward is negative px/s")
        assertFalse(SwipeUpTravel().apply { by(-40f) }.opens(800f, 2f))
    }

    @Test
    fun aPhotoAndAVideoHaveAPeoplePart() {
        assertTrue(showsPeople(true, ItemV2.MEDIA_PHOTO))
        assertTrue(showsPeople(true, ItemV2.MEDIA_VIDEO))
        assertFalse(showsPeople(true, ItemV2.MEDIA_FILE))
        assertFalse(showsPeople(false, ItemV2.MEDIA_VIDEO), "Smart search off")
    }

    @Test
    fun keptStandsRightAfterTaken() {
        val item = ItemV2(
            ObjectId.of(ByteArray(16) { 1 }), ObjectId.of(ByteArray(16) { 2 }), ItemV2.MEDIA_PHOTO, "image/jpeg",
            plaintextSize = 5, createdAt = 1, addedAt = 2, width = 4, height = 3,
        )
        val labels = detailFacts(item, "a.jpg", kept = "On this phone").map { it.label }
        assertEquals(listOf("Name", "Taken", "Kept", "Added to the vault", "Dimensions", "Size", "Type"), labels)
        assertEquals(labels - "Kept", detailFacts(item, "a.jpg").map { it.label }, "nothing else changes")
    }
}
