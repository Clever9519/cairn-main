package com.cairnlabs.core.ui

import com.cairnlabs.core.Page
import kotlin.test.Test
import kotlin.test.assertEquals

/** P22 B5: which way a Vault page comes in from, as a plain function of the two pages. */
class PageMotionTest {

    @Test
    fun aPageOpenedFromTheTabsComesInFromTheRight() {
        for (page in listOf(Page.STORAGE, Page.AUTO_BACKUP, Page.HISTORY, Page.DISGUISE, Page.DECOY, Page.DURESS, Page.RECENTLY_DELETED)) {
            assertEquals(SlideFrom.RIGHT, pageSlide(Page.HOME, page), "$page")
        }
    }

    @Test
    fun goingDeeperComesFromTheRightAndBackUpFromTheLeft() {
        assertEquals(SlideFrom.RIGHT, pageSlide(Page.AUTO_BACKUP, Page.DRIVE_BACKUPS))
        assertEquals(SlideFrom.LEFT, pageSlide(Page.DRIVE_BACKUPS, Page.AUTO_BACKUP))
        assertEquals(SlideFrom.RIGHT, pageSlide(Page.STORAGE, Page.RECENTLY_DELETED))
        assertEquals(SlideFrom.LEFT, pageSlide(Page.RECENTLY_DELETED, Page.STORAGE))
        assertEquals(SlideFrom.LEFT, pageSlide(Page.RECOVERY_WORDS, Page.AUTO_BACKUP))
        assertEquals(SlideFrom.LEFT, pageSlide(Page.DURESS_SETUP, Page.DURESS))
    }

    @Test
    fun theHomeTabsAndTheSecretPagesNeverSlide() {
        for (from in listOf(null) + Page.entries) {
            for (to in listOf(Page.HOME, Page.CHANGE_SECRET, Page.DECOY_SETUP, Page.DURESS_SETUP, Page.DECOY_FIND, Page.RECOVERY_WORDS)) {
                assertEquals(SlideFrom.NONE, pageSlide(from, to), "$from to $to")
            }
        }
    }

    @Test
    fun theFirstPageAfterAnUnlockAndAPageStayingPutDoNotSlide() {
        for (page in Page.entries) {
            assertEquals(SlideFrom.NONE, pageSlide(null, page), "$page")
            assertEquals(SlideFrom.NONE, pageSlide(page, page), "$page")
        }
    }

    @Test
    fun theDirectionsAreOpposite() {
        assertEquals(-SlideFrom.RIGHT.sign, SlideFrom.LEFT.sign)
        assertEquals(0, SlideFrom.NONE.sign)
    }
}
