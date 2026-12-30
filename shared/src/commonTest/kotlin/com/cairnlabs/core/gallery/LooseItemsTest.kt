package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.cairnlabs.core.ui.gallerySubtitle
import com.cairnlabs.core.ui.moveLabel

/**
 * Albums rework (feedback from v7): the main grid shows items in no album;
 * an album shows its own; search and Favourites look everywhere.
 * Photos a, b, c; a and b are in album X; b is also in album Y.
 */
class LooseItemsTest {

    private lateinit var vault: UnlockedVaultV2
    private lateinit var a: ItemV2
    private lateinit var b: ItemV2
    private lateinit var c: ItemV2
    private lateinit var x: Album
    private lateinit var y: Album
    private var clock = 5_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        a = add(1)
        b = add(2)
        c = add(3)
        x = vault.createAlbum("X", 10)
        y = vault.createAlbum("Y", 20)
        vault.addToAlbum(x.id, listOf(a.id, b.id))
        vault.addToAlbum(y.id, listOf(b.id))
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(createdAt: Long): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = createdAt, addedAt = createdAt),
            AppVaults.source(AppVaults.content(300, seed = createdAt.toInt())),
            null,
        )

    private fun model() = GalleryModel(
        vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { clock },
    )

    @Test
    fun mainGridShowsLooseOnly() {
        val m = model()
        assertEquals(listOf(c.id), m.items.map { it.id })
        assertEquals(1, m.inScope)
        assertEquals(2, m.inAlbumsCount)
    }

    @Test
    fun albumShowsItsItems() {
        val m = model()
        m.openAlbum(x.id)
        assertEquals(setOf(a.id, b.id), m.items.map { it.id }.toSet())
    }

    @Test
    fun photoInTwoAlbumsShowsInBoth() {
        val m = model()
        m.openAlbum(y.id)
        assertEquals(listOf(b.id), m.items.map { it.id })
    }

    @Test
    fun searchLooksEverywhere() { // Review Focus 4
        vault.setCaption(a.id, "pier")
        val m = model()
        m.setSearch(ItemSearch.terms("pier"))
        assertEquals(listOf(a.id), m.items.map { it.id })
        assertFalse(m.looseOnly)
    }

    @Test
    fun favouritesLookEverywhere() {
        vault.setFavourite(listOf(a.id, c.id), true)
        val m = model()
        m.setFavouritesOnly(true)
        assertEquals(setOf(a.id, c.id), m.items.map { it.id }.toSet())
    }

    @Test
    fun kindChipStaysLoose() {
        val m = model()
        m.setKind(GalleryKind.PHOTOS)
        assertEquals(listOf(c.id), m.items.map { it.id })
    }

    @Test
    fun everythingInAlbums() { // Review Focus 1
        vault.addToAlbum(x.id, listOf(c.id))
        val m = model()
        assertTrue(m.everythingInAlbums)
        assertTrue(m.items.isEmpty())
        assertEquals(0, m.inScope)
    }

    @Test
    fun removeFromAlbumReturnsToGrid() {
        val m = model()
        m.openAlbum(x.id)
        m.removeFromAlbum(x.id, listOf(a.id))
        m.closeAlbum()
        assertTrue(a.id in m.items.map { it.id })
    }

    @Test
    fun deleteAlbumKeepsSecondAlbumsItemsHidden() { // Review Focus 5
        val m = model()
        m.deleteAlbum(x.id)
        assertEquals(setOf(a.id, c.id), m.items.map { it.id }.toSet()) // b is still in Y
    }

    // ---- Move to album, with Undo (Albums b) ----------------------------------------------

    @Test
    fun moveFromMainGridOffersUndo() {
        val m = model()
        m.addToAlbum(y.id, listOf(c.id))
        assertEquals(MovedToAlbum(y.id, "Y", listOf(c.id)), m.lastMoved)
        assertFalse(c.id in m.items.map { it.id })
        m.undoLastMove()
        assertTrue(c.id in m.items.map { it.id })
        assertNull(m.lastMoved)
    }

    @Test
    fun addInsideAlbumOffersNoUndo() {
        val m = model()
        m.openAlbum(x.id)
        m.addToAlbum(y.id, listOf(a.id))
        assertNull(m.lastMoved)
    }

    @Test
    fun undoMoveIntoNewAlbumKeepsTheAlbum() { // Review Focus 3
        val m = model()
        m.createAlbum("Trip", listOf(c.id))
        val trip = vault.manifest.albums.single { it.name == "Trip" }
        assertEquals(MovedToAlbum(trip.id, "Trip", listOf(c.id)), m.lastMoved)
        m.undoLastMove()
        assertTrue(vault.manifest.albums.any { it.id == trip.id })
        assertTrue(c.id in m.items.map { it.id })
    }

    @Test
    fun createAlbumWithoutItemsOffersNoUndo() {
        val m = model()
        m.createAlbum("Empty")
        assertNull(m.lastMoved)
    }

    @Test
    fun aMoveClearsTheDeleteUndoAndTheOtherWayRound() {
        val d = add(4)
        val m = model()
        m.delete(listOf(d.id))
        assertEquals(listOf(d.id), m.lastDeleted)
        m.addToAlbum(y.id, listOf(c.id))
        assertTrue(m.lastDeleted.isEmpty(), "the newer action wins")
        assertEquals(listOf(c.id), m.lastMoved?.ids)
        m.delete(listOf(c.id))
        assertNull(m.lastMoved, "a delete clears the move Undo")
        assertEquals(listOf(c.id), m.lastDeleted)
    }

    @Test
    fun clearMoveUndoForgetsTheMove() {
        val m = model()
        m.addToAlbum(y.id, listOf(c.id))
        m.clearMoveUndo()
        assertNull(m.lastMoved)
        m.undoLastMove() // nothing to undo; must not touch the album
        assertEquals(setOf(b.id, c.id), vault.manifest.items.filter { y.id in it.albumIds }.map { it.id }.toSet())
    }

    @Test
    fun labels() {
        assertEquals("Move to album", moveLabel(inAlbum = false, count = 1))
        assertEquals("Add to album", moveLabel(inAlbum = true, count = 1))
        assertEquals("Move 3 to album", moveLabel(inAlbum = false, count = 3))
        assertEquals("Add 3 to album", moveLabel(inAlbum = true, count = 3))
    }

    // ---- The header, the row, the empty states (Albums c) --------------------------------

    @Test
    fun subtitle() {
        assertEquals("12 items · 40 in albums", gallerySubtitle(12, 12, 40, filterActive = false, looseOnly = true, selecting = false))
        assertEquals("12 items", gallerySubtitle(12, 12, 0, false, true, false))
        assertEquals("3 of 12 items", gallerySubtitle(3, 12, 40, true, true, false)) // as today when filtered
        assertEquals("Tap to add or remove", gallerySubtitle(3, 12, 40, false, true, true))
        assertEquals("5 items", gallerySubtitle(5, 5, 40, false, looseOnly = false, selecting = false)) // inside an album: no album note
        assertEquals("1 item · 1 in albums", gallerySubtitle(1, 1, 1, false, true, false))
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}
