package com.cairnlabs.core.ui.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeroTimelineTest {
    @Test
    fun theLoopIsTheWebsites() {
        assertEquals(15.9f, HeroTimeline.LOOP)
        assertEquals(6, HeroTimeline.taps.size)
        assertTrue(HeroTimeline.pinSlide.end < HeroTimeline.LOOP)
    }

    /** `repeat: -1` must come round to where it began: the camera, five photos, Files as it was, the counts at the start. */
    @Test
    fun theLoopEndsAsItBegins() {
        for (t in listOf(0f, HeroTimeline.LOOP)) {
            assertEquals(1f, HeroTimeline.camAlpha.at(t))
            assertEquals(0f, HeroTimeline.albumAlpha.at(t))
            assertEquals(0f, HeroTimeline.filesAlpha.at(t))
            assertEquals(0f, HeroTimeline.pinShown.at(t))
            assertEquals(0f, HeroTimeline.thumb.at(t))
            assertEquals(0f, HeroTimeline.scanShown.at(t))
            assertEquals(0f, HeroTimeline.polishAlpha.at(t))
            assertEquals(0f, HeroTimeline.photoTile.at(t))
            assertEquals(0f, HeroTimeline.rowShown.at(t))
            assertEquals(0f, HeroTimeline.listShift.at(t))
            assertEquals(0f, HeroTimeline.sixItems.at(t))
            assertEquals(0f, HeroTimeline.tenFiles.at(t))
            assertEquals(0f, HeroTimeline.vaultCount.at(t))
            assertEquals(0f, HeroTimeline.vaultLit.at(t))
            HeroTimeline.tileMove.forEach { assertEquals(0f, it.at(t)) }
        }
    }

    /** The still is the website's: the Photos screen with the photo first, 6 items, the vault at 1, nothing moving. */
    @Test
    fun theStillIsThePhotoLanded() {
        val t = HeroTimeline.STILL_AT
        assertEquals(1f, HeroTimeline.albumAlpha.at(t))
        assertEquals(1f, HeroTimeline.albumScale.at(t))
        assertEquals(0f, HeroTimeline.camAlpha.at(t))
        assertEquals(1f, HeroTimeline.photoTile.at(t))
        assertEquals(1f, HeroTimeline.photoBadge.at(t))
        assertEquals(0f, HeroTimeline.photoShown.at(t))
        assertEquals(1f, HeroTimeline.sixItems.at(t))
        assertEquals(0f, HeroTimeline.itemsDrop.at(t))
        assertEquals(1f, HeroTimeline.vaultCount.at(t))
        assertEquals(1f, HeroTimeline.vaultPop.at(t))
        HeroTimeline.tileMove.forEach { assertEquals(1f, it.at(t)) }
        assertFalse(HeroTimeline.pinged(t, 0) || HeroTimeline.pinged(t, 1))
        assertEquals(0f, HeroTimeline.shake(t, 0))
        assertEquals(0f, HeroTimeline.shake(t, 1))
        assertTrue(HeroTimeline.taps.all { it.alpha.at(t) == 0f })
    }

    /** Each landing is counted once the print is in place: the photo makes 1, the page 2; the other cards stay at 0. */
    @Test
    fun theVaultCountsEachLanding() {
        assertTrue(HeroTimeline.photoShown.at(3.3f) > 0f && HeroTimeline.photoMove.at(3.3f) == 1f)
        assertEquals(1f, HeroTimeline.vaultCount.at(3.6f))
        assertEquals(2f, HeroTimeline.vaultCount.at(12.1f))
        assertEquals(1f, HeroTimeline.tenFiles.at(12.1f))
        assertEquals(1f, HeroTimeline.pageMove.at(11.76f))
        assertTrue(HeroTimeline.pinged(3.7f, 0) && HeroTimeline.pinged(12.3f, 1))
        // Files is up before Doc scan is tapped, and under the scanner while it rises.
        assertEquals(1f, HeroTimeline.filesAlpha.at(5.9f))
        assertEquals(1f, HeroTimeline.filesAlpha.at(6.3f))
        assertTrue(HeroTimeline.scanRise.at(6.3f) in 0f..1f)
    }

    @Test
    fun aDisguisedPictureNamesNoAppAndNoCat() {
        val said = heroDescription("Notes", cat = false)
        assertFalse("Cairn" in said || "cat" in said.lowercase(), said)
        assertTrue(heroDescription("Cairn", cat = true).startsWith("Cairn in use."))
    }
}
