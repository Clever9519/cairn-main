package com.cairnlabs.core.storage

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setSmartPeople
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ThumbnailSource
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPhone's page of similar photos over the shared model: nothing moves without its question. */
class IphoneSimilarTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() = Unit
        override fun close() = Unit
    }

    /** Two photos that look the same. */
    private fun page(c: CloudVault, add: Boolean = true): IphoneSimilar<String> {
        if (add) repeat(2) { c.add() }
        val model = SimilarPhotosModel(
            c.vault,
            luma = { LumaPicture(18, 16, Random(1).nextBytes(18 * 16)) },
            thumbnails = NoThumbnails,
            worker = { it() },
            main = { it() },
            now = c.now,
        )
        return IphoneSimilar(model, alive = { c.vault.items.mapTo(HashSet()) { it.id } }).also { it.model.find() }
    }

    @Test
    fun nothingMovesWithoutTheQuestion() {
        val c = CloudVault()
        val page = page(c)
        val group = page.groups.single()
        assertEquals(2, group.tiles.size)
        assertTrue(group.tiles.none { it.chosen }, "nothing is chosen in advance")
        assertNull(page.moveButton)
        page.ask()
        assertNull(page.question)

        group.tiles.forEach { page.toggle(it.key) }
        assertEquals("Move 2 to Recently Deleted", page.moveButton)
        assertEquals(2, c.vault.items.size)
        page.ask()
        val question = assertNotNull(page.question)
        assertEquals("Move 2 photos to Recently Deleted?", question.title)
        assertEquals("This is every photo in 1 group. They are kept in Recently Deleted for 30 days, then deleted for good.", question.body)
        // The check marks stand still while it waits.
        page.toggle(group.tiles[0].key)
        assertEquals(2, page.chosenCount)

        page.answer(false)
        assertEquals(2, c.vault.items.size)
        page.answer(true)
        assertEquals(2, c.vault.items.size, "no question, no move")

        page.ask()
        page.answer(true)
        assertEquals(0, c.vault.items.size)
        assertEquals(2, c.vault.recentlyDeleted.size)
        assertEquals("2 photos moved to Recently Deleted", page.movedText)
        page.model.undo()
        assertEquals(2, c.vault.items.size)
        c.vault.lock()
    }

    /** As Android: what is in Recently Deleted is not looked at, and hiding a person hides no photo from this page. */
    @Test
    fun recentlyDeletedIsLeftOutAndAHiddenPersonsPhotosAreNot() {
        val c = CloudVault()
        val first = c.add()
        val second = c.add()
        val gone = c.add()
        c.vault.moveToRecentlyDeleted(listOf(gone.id), c.ms)
        c.vault.setFacesOn(true)
        c.vault.setSmartPeople(listOf(SmartPerson("Nina", listOf(FaceAnchor(first.id, 0)), hidden = true)))
        val page = page(c, add = false)
        assertEquals(listOf(first.id.toHex(), second.id.toHex()), page.groups.single().tiles.map { it.key })
        c.vault.lock()
    }

    /** Move Extra Copies, a sync or a timer takes one of two away: the other is never moved as if it had a twin. */
    @Test
    fun aPhotoTakenAwayElsewhereLeavesItsGroupAndItsCheckMark() {
        val c = CloudVault()
        val page = page(c)
        val (kept, extra) = page.groups.single().tiles
        page.toggle(kept.key)
        c.vault.moveToRecentlyDeleted(listOf(c.vault.items.first { it.id.toHex() == extra.key }.id), c.ms)
        assertTrue(page.groups.isEmpty(), "a group of one is no group")
        assertEquals(0, page.chosenCount)
        assertNull(page.moveButton)
        page.ask()
        assertNull(page.question)
        page.answer(true)
        assertEquals(1, c.vault.items.size, "the last one stays")
        c.vault.lock()
    }

    @Test
    fun theLastOneIsNamedAsSuchAlsoWhenTheOtherGoesWhileTheQuestionWaits() {
        val c = CloudVault()
        repeat(3) { c.add() }
        val page = page(c, add = false)
        val tiles = page.groups.single().tiles
        page.toggle(tiles[0].key)
        page.toggle(tiles[1].key)
        page.ask()
        assertEquals("They are kept in Recently Deleted for 30 days, then deleted for good.", page.question?.body)
        c.vault.moveToRecentlyDeleted(listOf(c.vault.items.first { it.id.toHex() == tiles[2].key }.id), c.ms)
        page.answer(true)
        assertEquals(2, c.vault.items.size, "asked again, nothing moved yet")
        assertEquals("This is every photo in 1 group. They are kept in Recently Deleted for 30 days, then deleted for good.", page.question?.body)
        page.answer(true)
        assertEquals(0, c.vault.items.size)
        c.vault.lock()
    }

    @Test
    fun closingDropsWhatWasFound() {
        val c = CloudVault()
        val page = page(c)
        page.toggle(page.groups.single().tiles[0].key)
        page.ask()
        page.close()
        assertNull(page.question)
        assertTrue(page.groups.isEmpty())
        assertEquals(0, page.chosenCount)
        page.answer(true)
        assertEquals(2, c.vault.items.size)
        c.vault.lock()
    }
}
