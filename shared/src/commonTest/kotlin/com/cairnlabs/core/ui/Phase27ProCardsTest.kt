package com.cairnlabs.core.ui

import com.cairnlabs.core.pro.ProDowngrade
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.unlockNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P27.7: the Pro cards on Photos, in place of lines in the unlock notice. */
class Phase27ProCardsTest {

    @Test
    fun theCardsComeAtTheUnlockAndAXHidesThemUntilTheLock() {
        val cards = ProCards()
        assertFalse(cards.showLastDay || cards.showOff)
        cards.set(lastDay = true, off = listOf(ProDowngrade.PHOTO_OFF, ProDowngrade.DECOY_KEPT))
        assertTrue(cards.showLastDay && cards.showOff)
        cards.hideLastDay()
        assertFalse(cards.showLastDay)
        assertTrue(cards.showOff, "each card hides on its own")
        cards.hideOff()
        assertFalse(cards.showOff)
        cards.set(lastDay = true, off = emptyList())
        assertTrue(cards.showLastDay, "a new unlock shows a card again")
        cards.clear()
        assertFalse(cards.showLastDay || cards.showOff)
    }

    @Test
    fun theLastDayCardCarriesNoPrice() {
        assertEquals("Your trial ends tomorrow. Keep Pro: one payment, no subscription.", LAST_DAY_CARD_TEXT)
        assertFalse(LAST_DAY_CARD_TEXT.any { it == '$' })
        assertEquals("See Pro", SEE_PRO)
    }

    @Test
    fun theOffCardCountsFeaturesNotTheClosingLine() {
        val lines = listOf(ProDowngrade.PHOTO_OFF, ProDowngrade.HISTORY_OFF, ProDowngrade.DECOY_KEPT)
        assertEquals(2, proOffFeatureCount(lines))
        assertEquals("2 Pro features are now off", proOffCardText(2))
        assertEquals("1 Pro feature is now off", proOffCardText(1))
        assertEquals("See what changed", SEE_WHAT_CHANGED)
    }

    @Test
    fun theUnlockNoticeNeverCarriesAProDowngradeLine() {
        val settings = AppSettings(unlockHistory = true, intruderPhotoAfter = 3)
        var seen = false
        val lines = ProDowngrade.lines(true, settings, {}, { seen }, { seen = true })!!
        assertEquals(lines.joinToString("\n"), ProDowngrade.apply(true, settings, {}, { false }, {}), "apply is lines joined")
        // What the unlock now joins: the notice carried over, the phone camera note, and nothing from Pro.
        val notice = unlockNotice("Your vault was restored.", listOfNotNull("earlier", null).joinToString("\n"), null)!!
        for (line in lines) assertFalse(line in notice)
    }
}
