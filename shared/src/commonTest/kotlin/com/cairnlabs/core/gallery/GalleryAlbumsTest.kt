package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.1: albums in the gallery model, the name rules and the cover, with a real vault in memory. */
class GalleryAlbumsTest {

    private lateinit var vault: UnlockedVaultV2
    private val queued = ArrayDeque<() -> Unit>()
    private var inline = true
    private var clock = 5_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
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
        vault, NoThumbnails, { if (inline) it() else queued += it }, { it() }, { _, _ -> false }, HashSet(), now = { clock },
    )

    // ---- Names ---------------------------------------------------------------------

    private fun album(name: String) = Album(ObjectId.random(), name, 0, null)

    @Test
    fun namesAreTrimmedAndEmptyLongAndTakenNamesAreRefused() {
        val existing = listOf(album("Trip"))
        assertEquals(AlbumNames.Problem.EMPTY, AlbumNames.check("   ", existing))
        assertEquals(AlbumNames.Problem.TAKEN, AlbumNames.check(" trip ", existing), "ignoring case and spaces")
        assertEquals(AlbumNames.Problem.TOO_LONG, AlbumNames.check("x".repeat(41), existing))
        assertNull(AlbumNames.check("x".repeat(40), existing))
        assertNull(AlbumNames.check("Trip 2", existing))
        assertNull(AlbumNames.check("TRIP", existing, renaming = existing[0].id), "an album may keep its own name in new case")
    }

    @Test
    fun anEmojiCountsAsOneCharacterAndClipNeverSplitsOne() {
        val forty = "🌅".repeat(40)
        assertEquals(40, AlbumNames.length(forty))
        assertNull(AlbumNames.check(forty, emptyList()))
        assertEquals(forty, AlbumNames.clip(forty + "🌅"))
        assertEquals("a".repeat(39) + "🌅", AlbumNames.clip("a".repeat(39) + "🌅🌅"))
        assertEquals("short", AlbumNames.clip("short"))
    }

    // ---- Covers and tiles ------------------------------------------------------------

    @Test
    fun theCoverIsTheChosenItemElseTheNewestInTheAlbum() {
        val old = add(100)
        val new = add(200)
        val outside = add(300)
        val a = vault.createAlbum("A", 1)
        vault.addToAlbum(a.id, listOf(old.id, new.id))
        val items = vault.manifest.items
        assertEquals(new.id, AlbumCovers.coverOf(vault.manifest.albums.single(), items)?.id, "newest by default")
        vault.setAlbumCover(a.id, old.id)
        assertEquals(old.id, AlbumCovers.coverOf(vault.manifest.albums.single(), vault.manifest.items)?.id)
        // A cover not in the album (from an older file) falls back to the newest.
        val stale = vault.manifest.albums.single().copy(coverItemId = outside.id)
        assertEquals(new.id, AlbumCovers.coverOf(stale, vault.manifest.items)?.id)
        assertNull(AlbumCovers.coverOf(album("empty"), vault.manifest.items))
    }

    @Test
    fun tilesAreNewestAlbumFirstWithCounts() {
        val item = add(1)
        val older = vault.createAlbum("Older", 10)
        val newer = vault.createAlbum("Newer", 20)
        vault.addToAlbum(older.id, listOf(item.id))
        val tiles = AlbumCovers.tiles(vault.manifest.albums, vault.manifest.items)
        assertEquals(listOf("Newer", "Older"), tiles.map { it.album.name })
        assertEquals(listOf(0, 1), tiles.map { it.count })
        assertEquals(item.id, tiles[1].cover?.id)
        assertNull(tiles[0].cover)
        assertEquals(newer.id, tiles[0].album.id)
    }

    // ---- The model -------------------------------------------------------------------

    @Test
    fun createAnAlbumWithTheSelectionInIt() {
        val one = add(1)
        val two = add(2)
        val m = model()
        m.toggle(one.id)
        var made: Album? = null
        assertNull(m.createAlbum("  Trip  ", m.selection) { made = it })
        assertNotNull(made)
        assertEquals("Trip", made!!.name, "trimmed")
        assertEquals(clock, made!!.createdAt)
        assertEquals(listOf("Trip"), m.albums.map { it.album.name })
        assertEquals(1, m.albums.single().count)
        assertTrue(m.selection.isEmpty(), "the selection is done with")
        assertTrue(two.id !in vault.manifest.items.filter { made!!.id in it.albumIds }.map { it.id })
    }

    @Test
    fun aRefusedNameDoesNothing() {
        val m = model()
        m.createAlbum("Trip")
        val generation = vault.manifest.generation
        assertEquals(AlbumNames.Problem.TAKEN, m.createAlbum("TRIP"))
        assertEquals(AlbumNames.Problem.EMPTY, m.renameAlbum(m.albums.single().album.id, " "))
        assertEquals(generation, vault.manifest.generation)
    }

    @Test
    fun anOpenAlbumShowsOnlyItsItemsAndTheViewerFollows() {
        val one = add(1)
        val two = add(2)
        val three = add(3)
        val m = model()
        m.createAlbum("A", listOf(one.id, three.id))
        val id = m.albums.single().album.id
        m.toggle(two.id)
        m.openAlbum(id)
        assertTrue(m.selection.isEmpty(), "opening an album clears the selection")
        assertEquals(listOf(three.id, one.id), m.items.map { it.id }, "the album's items, newest first")
        assertEquals("A", m.openAlbum?.name)
        m.closeAlbum()
        assertEquals(listOf(two.id), m.items.map { it.id }, "the main grid shows items in no album")
        assertNull(m.openAlbum)
    }

    @Test
    fun removingFromTheOpenAlbumDropsItFromTheGridButNotTheVault() {
        val one = add(1)
        val two = add(2)
        val m = model()
        m.createAlbum("A", listOf(one.id, two.id))
        val id = m.albums.single().album.id
        m.openAlbum(id)
        m.toggle(one.id)
        m.removeFromAlbum(id, m.selection)
        assertEquals(listOf(two.id), m.items.map { it.id })
        assertEquals(2, vault.manifest.items.size)
        assertTrue(m.selection.isEmpty())
    }

    @Test
    fun deletingTheOpenAlbumGoesBackToTheWholeVaultAndKeepsTheItems() {
        val one = add(1)
        val m = model()
        m.createAlbum("A", listOf(one.id))
        val id = m.albums.single().album.id
        m.openAlbum(id)
        var ok = false
        m.deleteAlbum(id) { ok = it }
        assertTrue(ok)
        assertNull(m.openAlbumId)
        assertTrue(m.albums.isEmpty())
        assertEquals(listOf(one.id), m.items.map { it.id })
    }

    @Test
    fun deletingAnItemInsideAnAlbumErasesItFromTheVault() {
        val one = add(1)
        val two = add(2)
        val m = model()
        m.createAlbum("A", listOf(one.id))
        m.openAlbum(m.albums.single().album.id)
        m.delete(listOf(one.id))
        assertTrue(m.items.isEmpty())
        assertEquals(listOf(two.id), vault.items.map { it.id })
        assertEquals(listOf(one.id), vault.recentlyDeleted.map { it.id })
        assertEquals(0, m.albums.single().count)
    }

    @Test
    fun renameAndCoverShowInTheRow() {
        val one = add(1)
        val two = add(2)
        val m = model()
        m.createAlbum("A", listOf(one.id, two.id))
        val id = m.albums.single().album.id
        assertEquals(two.id, m.albums.single().cover?.id)
        m.setAlbumCover(id, one.id)
        assertEquals(one.id, m.albums.single().cover?.id)
        assertNull(m.renameAlbum(id, "B"))
        assertEquals("B", m.albums.single().album.name)
    }

    @Test
    fun aFailedChangeSaysSoAndALockedVaultSaysNothing() {
        val one = add(1)
        val m = model()
        m.createAlbum("A")
        val id = m.albums.single().album.id
        m.addToAlbum(id, listOf(ObjectId.random(), one.id))
        assertNotNull(m.albumError, "an unknown item fails the whole change")
        assertTrue(vault.manifest.items.single().albumIds.isEmpty())
        m.dismissAlbumError()

        inline = false
        m.addToAlbum(id, listOf(one.id))
        assertTrue(m.albumBusy)
        m.removeFromAlbum(id, listOf(one.id)) // ignored while one runs
        assertEquals(1, queued.size)
        vault.lock()
        queued.removeFirst()()
        assertFalse(m.albumBusy)
        assertNull(m.albumError, "the lock ends the screen; nothing to say")
    }

    @Test
    fun anAlbumDeletedElsewhereClosesOnRefresh() {
        val m = model()
        m.createAlbum("A")
        val id = m.albums.single().album.id
        m.openAlbum(id)
        vault.deleteAlbum(id)
        m.refresh()
        assertNull(m.openAlbumId)
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}
