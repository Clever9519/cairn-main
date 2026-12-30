package com.cairnlabs.core

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.pro.ProPrice
import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.ui.FirstShot
import com.cairnlabs.core.ui.ShortcutState
import com.cairnlabs.core.ui.StartPages
import com.cairnlabs.core.ui.StartStep
import com.cairnlabs.core.ui.StartText
import com.cairnlabs.core.ui.shortcutState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.10: the pages between the first camera and Photos. */
class StartPagesTest {

    private fun item(type: Long) = ItemV2(
        id = ObjectId.of(ByteArray(16) { 1 }), thumbId = ObjectId.of(ByteArray(16) { 2 }), mediaType = type, mimeType = "",
        plaintextSize = 1, createdAt = 1, addedAt = 1,
    )

    private val photo = FirstShot(item(ItemV2.MEDIA_PHOTO), byPhoneCamera = false)

    private fun walk(pages: StartPages): List<StartStep> = buildList {
        while (true) {
            add(pages.step ?: break)
            pages.next()
        }
    }

    @Test
    fun aPhotoIsProvedThenTheShortcutThenThePrice() {
        assertEquals(listOf(StartStep.PROOF, StartStep.SHORTCUT, StartStep.PRICE), walk(StartPages(photo, shortcut = true, price = true)))
    }

    @Test
    fun skipLeavesOutTheProof() {
        assertEquals(listOf(StartStep.SHORTCUT, StartStep.PRICE), walk(StartPages(null, shortcut = true, price = true)))
    }

    @Test
    fun aPageWithNothingToOfferIsLeftOut() {
        assertEquals(listOf(StartStep.PROOF, StartStep.PRICE), walk(StartPages(photo, shortcut = false, price = true)))
        assertEquals(listOf(StartStep.SHORTCUT), walk(StartPages(null, shortcut = true, price = false)))
        assertTrue(StartPages(null, shortcut = false, price = false).steps.isEmpty())
    }

    @Test
    fun backGoesAPageBackAndLeavesFromTheFirst() {
        val pages = StartPages(photo, shortcut = true, price = true)
        assertFalse(pages.back(), "Back on the first page leaves for Photos")
        pages.next()
        pages.next()
        assertTrue(pages.back())
        assertEquals(StartStep.SHORTCUT, pages.step)
        repeat(9) { pages.next() }
        assertNull(pages.step, "past the last one they are over")
    }

    /** Interrupted on any page: a lock ends them for good, so they are never forced again. */
    @Test
    fun aLockOnAnyPageEndsThemAndNothingBringsThemBack() {
        for (at in 0..2) {
            val nav = HomeNav()
            nav.start = StartPages(photo, shortcut = true, price = true).also { p -> repeat(at) { p.next() } }
            nav.firstAction = com.cairnlabs.core.ui.FirstAction.OPEN_SCAN
            nav.locked()
            assertNull(nav.start, "page $at")
            assertFalse(nav.ready, "no first camera either")
            assertNull(nav.firstAction)
            assertEquals(com.cairnlabs.core.ui.VaultTab.PHOTOS, nav.tab)
        }
    }

    @Test
    fun theProofSaysWhatItIsAndHowMany() {
        assertEquals("photo encrypted in your vault", StartText.saved(photo.kind))
        assertEquals("video", FirstShot(item(ItemV2.MEDIA_VIDEO), false).kind)
        assertEquals("scan", FirstShot(item(ItemV2.MEDIA_FILE), false).kind)
        assertEquals("photos encrypted in your vault", StartText.saved("photo", 3), "a scan saved as photos is one a page")
        // The phone's own camera app may keep a copy (THREAT_MODEL T1): no nought is claimed then.
        assertTrue("check your gallery" in StartText.BY_PHONE_CAMERA)
        assertTrue("Not in your gallery" !in FirstCameraEnd.SAVED_BY_PHONE_CAMERA.note)
        assertEquals(listOf(FirstCameraEnd.NOTHING), FirstCameraEnd.entries.filter { !it.saved })
    }

    @Test
    fun theShortcutPageSaysOnlyWhatThePhoneSays() {
        assertEquals(ShortcutState.OFFER, shortcutState(supported = true, pinned = false, asking = false, ended = false))
        assertEquals(ShortcutState.ASKING, shortcutState(supported = true, pinned = false, asking = true, ended = false))
        assertEquals(ShortcutState.NOT_ADDED, shortcutState(supported = true, pinned = false, asking = false, ended = true), "declined, or a launcher that did nothing")
        assertEquals(ShortcutState.ADDED, shortcutState(supported = true, pinned = true, asking = false, ended = true))
        assertEquals(ShortcutState.ADDED, shortcutState(supported = false, pinned = true, asking = false, ended = false), "it is there already")
        assertEquals(ShortcutState.CANT, shortcutState(supported = false, pinned = false, asking = false, ended = false), "a launcher that cannot")
    }

    @Test
    fun thePriceIsGooglePlaysOrNone() {
        assertEquals("Pro is optional: ₹499.00 once, no subscription.", StartText.price(ProPrice.Known("₹499.00")))
        for (none in listOf(ProPrice.Loading, ProPrice.Unavailable, null)) assertEquals("Pro is optional: one payment, no subscription.", StartText.price(none))
    }

    /** Owner, 2026-12-23: under a large price the button read as buying. It says free, whatever the trial. */
    @Test
    fun theButtonUnderThePriceSaysItIsFree() = assertEquals("Continue for free", StartText.CONTINUE_FREE)

    @Test
    fun freeDaysAreSaidOnlyWhileThereAreSome() {
        val fresh = ProStatus.Trial(7 * ProRules.DAY_MS - 5_000)
        assertEquals("Everything is free for 7 days", StartText.priceTitle(fresh))
        assertEquals("Everything is free for 1 day", StartText.priceTitle(ProStatus.Trial(5_000)))
        assertEquals("Free for 7 days, then part of Pro", StartText.shortcutNote(fresh))
        assertEquals("No card. Nothing is charged when it ends.", StartText.noCard(fresh))
        for (status in listOf(ProStatus.Free, ProStatus.Pending, null)) {
            assertFalse("Everything is free" in StartText.priceTitle(status))
            assertNull(StartText.shortcutNote(status))
            assertNull(StartText.noCard(status))
        }
    }
}
