package com.cairnlabs.core.ui.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HowTimelineTest {
    @Test
    fun itEndsWhereTheWebsitesDrawingsStand() {
        val t = HowTimeline.END
        assertEquals(6.3f, t)
        assertEquals(HowTimeline.END, 4.2f + 6 * 0.35f, 0.001f)
        // HowArt.astro as written is the last frame.
        assertEquals(1f, HowTimeline.press1.at(t))
        assertEquals(0f, HowTimeline.flash.at(t))
        assertEquals(1f, HowTimeline.flyPhoto.at(t))
        assertEquals(1f, HowTimeline.flyPage.at(t))
        assertEquals(1f, HowTimeline.cross2.at(t))
        assertEquals(0f, HowTimeline.scanLine.at(t))
        assertEquals(0f, HowTimeline.head.at(t))
        assertEquals(1f, HowTimeline.paws.at(t))
        assertEquals(0f, HowTimeline.wag.at(t), 0.001f)
        assertEquals(1f, HowTimeline.rows.last().at(t))
        assertTrue(HowTimeline.rows.last().end < t && HowTimeline.pin.last().end < t)
    }

    @Test
    fun aDisguisedDrawingNamesNoCat() {
        for (art in HowArt.entries) assertFalse("cat covers" in art.description(cat = false))
        assertTrue("cat covers" in HowArt.YOU.description(cat = true))
    }
}
