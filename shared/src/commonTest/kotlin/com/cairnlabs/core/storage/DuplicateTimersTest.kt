package com.cairnlabs.core.storage

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * docs/SAFETY_REVIEW_CLOUD_3.md, fault 5: "Move extra copies" kept the copy with the auto-delete timer, the timer then deleted it for good, and
 * 30 days later the last copy was gone too. What the owner set on a removed copy now goes to the kept one, and Undo takes it off again.
 */
class DuplicateTimersTest {

    private lateinit var vault: UnlockedVaultV2
    private lateinit var fs: MemoryFileSystem
    private val same = AppVaults.content(5_000, seed = 1)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(addedAt: Long, bytes: ByteArray = same): ItemV2 =
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = addedAt, addedAt = addedAt), AppVaults.source(bytes), null)

    private fun model(now: () -> Long = { NOW }) = StorageModel(vault, fs, { it() }, { it() }, now = now, bufferSize = 1000)

    private fun now(item: ItemV2): ItemV2 = vault.manifest.items.single { it.id == item.id }

    /** What the owner sees of it, to compare: an item has no equality of its own. */
    private fun shown(item: ItemV2) = with(now(item)) { listOf(id, deletedAt, deleteAfter, favourite, caption, linkedIds, albumIds) }

    private fun moveExtras(m: StorageModel = model()): StorageModel {
        m.findDuplicates()
        m.deleteExtraCopies()
        assertNull(m.message)
        return m
    }

    @Test
    fun aPhotoIsNotLostWhenTheOldestCopyHasATimer() {
        val kept = add(1)
        val extra = add(2)
        vault.setDeleteAfter(listOf(kept.id), NOW + DAY)
        moveExtras()
        assertEquals(listOf(extra.id), vault.recentlyDeleted.map { it.id })

        // The timer's day comes, and then the 30 days of Recently deleted.
        vault.deleteDue(NOW + DAY + 1)
        vault.purgeExpired(NOW + 31 * DAY)

        assertEquals(listOf(kept.id), vault.items.map { it.id }, "one copy of the photo is still in the vault")
        assertEquals(0L, now(kept).deleteAfter)
    }

    @Test
    fun whenEveryCopyHasATimerTheLatestIsKept() {
        val kept = add(1)
        val extra = add(2)
        vault.setDeleteAfter(listOf(kept.id), NOW + DAY)
        vault.setDeleteAfter(listOf(extra.id), NOW + 7 * DAY)
        moveExtras()
        assertEquals(NOW + 7 * DAY, now(kept).deleteAfter)
    }

    @Test
    fun aRemovedCopysTimerIsNeverGivenToAKeptCopyWithoutOne() {
        val kept = add(1)
        val extra = add(2)
        vault.setDeleteAfter(listOf(extra.id), NOW + DAY)
        moveExtras()
        assertEquals(0L, now(kept).deleteAfter)
    }

    @Test
    fun theStarTheNoteTextAndTheAttachmentsGoToTheKeptCopy() {
        val attachment = add(9, AppVaults.content(700, seed = 7))
        val note = add(10, AppVaults.content(800, seed = 8))
        val kept = add(1)
        val extra = add(2)
        vault.setCaption(kept.id, "Beach")
        vault.setCaption(extra.id, "Goa, 2019")
        vault.setFavourite(extra.id, true)
        vault.setLinks(extra.id, listOf(attachment.id))
        vault.setLinks(note.id, listOf(extra.id))
        moveExtras()
        with(now(kept)) {
            assertTrue(favourite)
            assertEquals("Beach\n\nGoa, 2019", caption)
            assertEquals(listOf(attachment.id), linkedIds)
        }
        assertEquals(listOf(kept.id), now(note).linkedIds, "what attached the removed copy attaches the kept one")
    }

    @Test
    fun undoPutsEverythingBackAsItWas() {
        val note = add(10, AppVaults.content(800, seed = 8))
        val kept = add(1)
        val extra = add(2)
        vault.setDeleteAfter(listOf(kept.id), NOW + DAY)
        vault.setDeleteAfter(listOf(extra.id), NOW + 2 * DAY)
        vault.setCaption(extra.id, "Goa, 2019")
        vault.setFavourite(extra.id, true)
        vault.setLinks(note.id, listOf(extra.id))
        val before = listOf(note, kept, extra).map { shown(it) }
        val m = moveExtras()
        m.undoDelete()
        assertNull(m.message)
        assertEquals(before, listOf(note, kept, extra).map { shown(it) })
    }

    @Test
    fun undoLeavesWhatTheOwnerChangedSince() {
        val kept = add(1)
        val extra = add(2)
        vault.setDeleteAfter(listOf(kept.id), NOW + DAY)
        vault.setCaption(extra.id, "Goa, 2019")
        var time = NOW
        val m = moveExtras(model { time })
        vault.setCaption(kept.id, "My own words")
        time = NOW + DAY // the kept copy's old timer has run out meanwhile: it is not put back to delete the photo at once
        m.undoDelete()
        assertEquals("My own words", now(kept).caption)
        assertEquals(0L, now(kept).deleteAfter)
        assertEquals("Goa, 2019", now(extra).caption)
        assertEquals(2, vault.items.size)
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val NOW = 100 * DAY
    }
}
