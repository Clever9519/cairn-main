package com.cairnlabs.core.ui

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.storage.StorageModel
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A question to delete, move or share is about what was there when it was asked, whatever a sync changes while it is up. */
class QuestionsKeepTheirItemTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String> = error("not asked for")
        override fun clear() = Unit
        override fun close() = Unit
    }

    private fun screen(name: String) = File("src/commonMain/kotlin/com/cairnlabs/core/ui/$name.kt").readText()

    private fun UnlockedVaultV2.photo(at: Long): ItemV2 =
        addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at), AppVaults.source(AppVaults.content(3_000, at.toInt())), null)

    @Test
    fun theItemAskedAboutIsFoundWhereverItIsAndNoOtherTakesItsPlace() = AppVaults.create(MemoryFileSystem()).use { vault ->
        val a = vault.photo(1)
        val b = vault.photo(2)
        assertEquals(a.id, stillThere(a, listOf(b, a))?.id)
        assertNull(stillThere(a, listOf(b)), "it is gone, so nothing is asked and nothing deleted")
        assertNull(stillThere(null, listOf(a, b)))
        // As it is now: a star set meanwhile is on it.
        vault.setFavourite(listOf(a.id), true)
        assertTrue(stillThere(a, vault.items)!!.favourite)
    }

    /** The viewer looks nothing up by its place in a question or in the More sheet (move to an album, save to the device, rename, timers). */
    @Test
    fun theViewerHoldsTheItemFromTheTap() {
        val viewer = screen("ViewerScreen")
        val lookups = Regex("val (\\w+) = items\\.getOrNull\\(pager\\.currentPage\\)").findAll(viewer).map { it.groupValues[1] }.toList()
        assertEquals(listOf("onScreen", "current"), lookups, "by its place only for what is on screen: the flight and the bars")
        assertTrue("{ moreOn = current }" in viewer && "val target = stillThere(moreOn, items)" in viewer)
        assertTrue("gallery.delete(listOf(asked.id))" in viewer && "gallery.removeFromAlbum(a.id, listOf(asked.id))" in viewer)
    }

    @Test
    fun emptyDeletesOnlyWhatItsQuestionCounted() = AppVaults.create(MemoryFileSystem()).use { vault ->
        val asked = vault.photo(1)
        val later = vault.photo(2)
        vault.moveToRecentlyDeleted(listOf(asked.id), 1_000)
        val page = RecentlyDeletedModel(vault, NoThumbnails, { it() }, { it() }) { 3_000 }
        page.refresh()
        val question = page.items.mapTo(HashSet()) { it.id }
        // A sync: the other phone deleted one more, and the page hears of it.
        vault.moveToRecentlyDeleted(listOf(later.id), 2_000)
        page.refresh()
        page.empty(question)
        assertEquals(listOf(later.id), vault.recentlyDeleted.map { it.id }, "one nobody was asked about is gone for good")
        val s = screen("RecentlyDeletedScreen")
        assertTrue("confirmEmpty = items.mapTo(HashSet()) { it.id }" in s && "model.empty(asked)" in s && "model.empty()" !in s)
    }

    @Test
    fun emptyOnTheStoragePageDeletesOnlyWhatItsQuestionCounted() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            val asked = vault.photo(1)
            val back = vault.photo(2)
            val later = vault.photo(3)
            vault.moveToRecentlyDeleted(listOf(asked.id, back.id), 1_000)
            val m = StorageModel(vault, fs, { it() }, { it() }, now = { 5_000L })
            m.load()
            val question = m.inRecentlyDeleted()
            assertEquals(2, question.size)
            vault.moveToRecentlyDeleted(listOf(later.id), 2_000)
            vault.restore(listOf(back.id))
            m.emptyRecentlyDeleted(question)
            assertEquals(setOf(back.id, later.id), vault.manifest.items.mapTo(HashSet()) { it.id })
            assertNull(m.message, "the one taken back is no failure")
        }
        val s = screen("StorageScreen")
        assertTrue("model.emptyRecentlyDeleted(asked)" in s && "model.emptyRecentlyDeleted()" !in s)
    }

    /** The album in the question went away with a sync: the question goes too, and does not come up again over the next album opened. */
    @Test
    fun aQuestionAboutAnAlbumGoesWithIt() {
        val g = screen("GalleryScreen")
        val gone = g.substringAfter("LaunchedEffect(album?.id) {").substringBefore("}")
        assertTrue("renameAlbum = false" in gone && "confirmDeleteAlbum = false" in gone)
        assertFalse("onHeldDeletes(false)" in screen("SyncDevicesUi"))
        // Owner's yes, 2026-12-28: the card of step 4 took the place of the one that this line looked at.
        val held = screen("HeldDeletesUi")
        assertTrue("fun open() = actions().count {" in held && "actions().delete(seen) { now -> asking = now" in held, "held deletes are counted anew, and only what the question showed goes")
    }
}
