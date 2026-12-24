package com.cairnlabs.core.guide

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GalleryView
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.22, P33.24: what Get Started does on iPhone ([GuideCard]), with Android's times for its end. */
class GuideCardTest {

    private object NoPictures : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun leaseIfCached(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() = Unit
        override fun close() = Unit
    }

    /** One waiting step of [clock]. */
    private class Step(val at: Long, val run: () -> Unit)

    private val steps = mutableListOf<Step>()
    private var clock = 0L

    private fun schedule(ms: Long, block: () -> Unit): () -> Unit {
        val step = Step(clock + ms, block)
        steps += step
        return { steps -= step }
    }

    private fun pass(ms: Long) {
        val until = clock + ms
        while (true) {
            val next = steps.filter { it.at <= until }.minByOrNull { it.at } ?: break
            clock = next.at
            steps -= next
            next.run()
        }
        clock = until
    }

    private val files = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2
    private lateinit var guide: GuideModel
    private var backupOn = false

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, wordsNotSaved = true))
        guide = newGuide()
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun newGuide() = GuideModel(GuideStore(files), io = { it() }, tasks = IphoneGuideWords.TASKS)

    private fun gallery(view: GalleryView = GalleryView()) = GalleryModel(
        vault, NoPictures, { it() }, { it() }, { _, _ -> false }, now = { 1_000L }, view = view, autoBackupOn = { backupOn },
    )

    private fun card(gallery: GalleryModel<String>) = GuideCard(guide, gallery, ::schedule)

    @Test
    fun itNeverOpensByItselfAndShowsTheNextStepOnly() {
        val card = card(gallery())
        assertTrue(card.visible)
        card.appeared()
        assertFalse(card.open)
        assertTrue(steps.isEmpty(), "no timer runs")
        assertEquals("0 of 4", card.countText)
        assertEquals(GuideTask.WORDS, card.next)
        guide.tick(GuideTask.PHOTO)
        assertEquals(GuideTask.WORDS, card.next, "the first one not done")
        guide.tick(GuideTask.WORDS)
        assertEquals(GuideTask.SCAN, card.next)
        assertEquals("2 of 4", card.countText)
    }

    @Test
    fun theSheetOpensOnATapAndGoesWhenThePageDoes() {
        val card = card(gallery())
        card.appeared()
        card.openSheet()
        assertTrue(card.open)
        card.closeSheet()
        assertFalse(card.open)
        card.openSheet()
        card.left()
        assertFalse(card.open)
        card.appeared()
        assertFalse(card.open)
    }

    @Test
    fun theLastBarThenTheCatThenGoneForGood() {
        val gallery = gallery()
        val card = card(gallery)
        card.appeared()
        card.openSheet()
        for (task in listOf(GuideTask.WORDS, GuideTask.PHOTO, GuideTask.SCAN)) guide.tick(task)
        assertFalse(card.allDone)
        // The backup was turned on: the area holds it, the file does not.
        backupOn = true
        gallery.refresh()
        assertTrue(card.allDone, "all done is four")
        assertNull(card.next)
        card.check()
        assertTrue(card.open && !card.allSet, "the last tick is seen first")
        pass(699)
        assertFalse(card.allSet)
        pass(1)
        assertTrue(card.allSet && card.visible && !card.open)
        assertTrue(newGuide().state.finished, "noted as it is shown, so a lock does not bring it back")
        card.openSheet()
        assertFalse(card.open)
        pass(4_199)
        assertTrue(card.visible)
        pass(1)
        assertFalse(card.visible)
        backupOn = false
        gallery.refresh()
        assertFalse(card.visible, "whatever changes later")
        assertFalse(card(gallery(GalleryView())).visible, "nor after the next unlock")
    }

    @Test
    fun leavingTheCatEarlyEndsIt() {
        val card = card(gallery())
        IphoneGuideWords.TASKS.forEach(guide::tick)
        assertFalse(card.allSet || guide.state.finished, "not seen yet")
        card.appeared()
        assertFalse(card.allSet, "the full bars are seen first")
        pass(700)
        assertTrue(card.allSet && guide.state.finished)
        pass(1_000)
        card.left()
        assertFalse(card.visible)
        assertTrue(steps.isEmpty())
        card.appeared()
        assertFalse(card.visible)
    }

    @Test
    fun leftBeforeTheCatWasSeenItComesNextTime() {
        val card = card(gallery())
        card.appeared()
        IphoneGuideWords.TASKS.dropLast(1).forEach(guide::tick)
        var went: GuideTask? = null
        card.go(GuideTask.BACKUP) { went = it }
        assertEquals(GuideTask.BACKUP, went)
        card.check()
        card.left()
        pass(10_000)
        assertFalse(guide.state.finished)
        card.appeared()
        pass(700)
        assertTrue(card.allSet && guide.state.finished)
    }

    @Test
    fun aTaskThePhoneDoesNotHaveDoesNothing() {
        val card = card(gallery())
        card.go(GuideTask.SHORTCUTS) { error("no such place") }
        assertEquals(GuideState(), guide.state)
    }

    /** Owner's rule: which vault is open cannot be told from the card's words, tasks or file. */
    @Test
    fun theFileNeverSaysWhatAVaultHolds() {
        val gallery = gallery()
        vault.markWordsSaved()
        backupOn = true
        gallery.refresh()
        assertEquals("2 of 4", card(gallery).countText)
        assertFalse(files.exists(GuideStore.PATH), "ticks from what an area holds are never written")
    }
}
