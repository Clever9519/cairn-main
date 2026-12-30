package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.edit.PhotoEditSaver
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.ViewerModel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What the Photos tab's actions do with what Search found, on a real vault and the real grid. The grid shows only photos
 * in no album; Search finds them everywhere.
 */
class IphoneListedTest {
    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    private lateinit var c: CloudVault
    private lateinit var model: GalleryModel<String>
    private lateinit var listed: IphoneListed
    private val said = ArrayList<String?>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        c = CloudVault()
    }

    @AfterTest
    fun tearDown() {
        if (!c.vault.isLocked) c.vault.lock()
    }

    private fun open() {
        model = GalleryModel(c.vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = c.now)
        listed = IphoneListed(c.vault, model) { said += it }
    }

    private val ItemV2.key: String get() = id.toHex()

    private fun album(name: String, vararg items: ItemV2): ObjectId {
        val id = c.vault.createAlbum(name, c.ms).id
        if (items.isNotEmpty()) c.vault.addToAlbum(id, items.map { it.id })
        return id
    }

    private fun inside(album: ObjectId): Set<String> = c.vault.items.filter { album in it.albumIds }.map { it.key }.toSet()

    @Test
    fun undoTakesOutOnlyWhatTheAddPutIn() {
        val a = c.add()
        val b = c.add()
        val holiday = album("Holiday", a)
        c.vault.setAlbumCover(holiday, a.id)
        open()
        listed.choose(listOf(a.key, b.key))
        listed.addToAlbum(holiday, "")
        assertEquals(setOf(a.key, b.key), inside(holiday))
        assertNotNull(model.lastMoved, "Undo is offered")
        model.undoLastMove()
        assertEquals(setOf(a.key), inside(holiday), "it was there before")
        assertEquals(a.id, c.vault.manifest.albums.single { it.id == holiday }.coverItemId)
        assertTrue(said.isEmpty())
    }

    @Test
    fun oneThatIsInTheAlbumAlreadyLeavesNoUndoThatWouldTakeItOut() {
        val a = c.add()
        val holiday = album("Holiday", a)
        open()
        listed.show(listOf(a.key))
        listed.addToAlbum(holiday, a.key)
        assertNull(model.lastMoved)
        assertEquals(setOf(a.key), inside(holiday))
    }

    /** People, categories, a backup or a thumbnail found meanwhile read every grid again. */
    @Test
    fun aRefreshInBetweenLeavesNoneOfTheChosenOut() {
        val a = c.add()
        val b = c.add()
        album("Trip", a)
        val other = album("Other")
        open()
        listed.choose(listOf(a.key, b.key))
        model.refresh()
        assertEquals(listOf(a.key, b.key), listed.chosenKeys)
        listed.addToAlbum(other, "")
        assertEquals(setOf(a.key, b.key), inside(other))

        listed.choose(listOf(a.key))
        model.refresh()
        assertNull(listed.createAlbum("New", withSelection = true, itemKey = ""))
        assertEquals(setOf(a.key), inside(c.vault.manifest.albums.single { it.name == "New" }.id))
        assertTrue(said.isEmpty())
    }

    @Test
    fun aNameThatIsTakenIsSaidAndTheChoiceStaysForTheNextTry() {
        val a = c.add()
        album("Trip", a)
        open()
        listed.choose(listOf(a.key))
        model.refresh()
        assertNotNull(listed.createAlbum("Trip", withSelection = true, itemKey = ""))
        model.refresh()
        assertNull(listed.createAlbum("Trip 2", withSelection = true, itemKey = ""))
        assertEquals(setOf(a.key), inside(c.vault.manifest.albums.single { it.name == "Trip 2" }.id))
    }

    @Test
    fun nothingLeftToAddIsSaidAndMakesNoEmptyAlbum() {
        val a = c.add()
        val other = album("Other")
        open()
        listed.choose(listOf(a.key))
        c.vault.moveToRecentlyDeleted(listOf(a.id), c.ms)
        model.refresh()
        assertNull(listed.createAlbum("New", withSelection = true, itemKey = ""))
        assertTrue(c.vault.manifest.albums.none { it.name == "New" })
        assertEquals(1, said.size)
        listed.addToAlbum(other, "")
        assertEquals(2, said.size)
        assertTrue(said.all { !it.isNullOrEmpty() })
    }

    /** The viewer's place in the list, as `ViewerScreen` keeps it: the photo that takes the place of one that has gone. */
    private fun viewerAt(index: Int) = ViewerModel<String>({ listed.items }, index, { PhotoResult.Failed }, { it() }, { it() })

    private fun edit(of: ItemV2, replace: Boolean): ItemV2 {
        c.ms += 1_000
        return PhotoEditSaver.save(c.vault, of, EditedPhoto(ByteArray(40) { 7 }, null, 20, 10), c.ms, replace).also {
            // As the tab does once an edit is saved.
            listed.edited(of.key, it.key)
            model.refresh()
        }
    }

    @Test
    fun afterReplaceTheViewerStandsOnTheNewPhotoAndDeleteHitsThatOne() {
        val a = c.add()
        val b = c.add()
        val last = c.add()
        album("Trip", b)
        open()
        listed.show(listOf(a.key, b.key, last.key))
        val viewer = viewerAt(1)
        val new = edit(b, replace = true)
        assertEquals(listOf(a.key, new.key, last.key), listed.items.map { it.key })
        assertEquals(new.id, viewer.current?.id)
        model.delete(listOf(assertNotNull(listed.item(new.key)).id))
        assertEquals(setOf(a.key, last.key), c.vault.items.map { it.key }.toSet())
        // Edited again and again, each stands in the place of the one before.
        val twice = edit(edit(a, replace = true), replace = true)
        assertEquals(listOf(twice.key, last.key), listed.items.map { it.key })
    }

    @Test
    fun theOnlyPhotoFoundIsStillThereAfterReplace() {
        val a = c.add()
        open()
        listed.show(listOf(a.key))
        val new = edit(a, replace = true)
        assertEquals(listOf(new.key), listed.items.map { it.key }, "an empty list would close the viewer")
    }

    @Test
    fun afterSaveAsCopyTheCopyStandsBesideAndDeleteHitsThatOne() {
        val a = c.add()
        val b = c.add()
        val last = c.add()
        album("Trip", b)
        open()
        listed.show(listOf(a.key, b.key, last.key))
        val copy = edit(b, replace = false)
        assertEquals(listOf(a.key, b.key, copy.key, last.key), listed.items.map { it.key })
        model.delete(listOf(assertNotNull(listed.item(copy.key)).id))
        assertEquals(listOf(a.key, b.key, last.key), listed.items.map { it.key })
        assertEquals(3, c.vault.items.size)
    }

    /** "Who Is This?" and Info ask for the photo by its key. */
    @Test
    fun aFoundPhotoInAnAlbumIsFoundByItsKey() {
        val a = c.add()
        album("Trip", a)
        val b = c.add()
        open()
        listed.show(listOf(a.key))
        assertTrue(model.items.none { it.id == a.id }, "the grid does not show it")
        assertEquals(a.id, listed.item(a.key)?.id)
        assertNull(listed.item(b.key), "not listed: the grid is asked")
    }

    @Test
    fun takingOneOutOfTheAlbumTheSearchIsHeldToMovesTheViewerOn() {
        val a = c.add()
        val b = c.add()
        val trip = album("Trip", a, b)
        open()
        listed.show(listOf(a.key, b.key))
        assertFalse(listed.inAlbum)
        listed.show(listOf(a.key, b.key), trip.toHex())
        assertTrue(listed.inAlbum)
        listed.removeFromAlbum(a.key)
        assertEquals(setOf(b.key), inside(trip))
        assertEquals(listOf(b.key), listed.items.map { it.key })
        assertEquals(2, c.vault.items.size, "it stays in the vault")
    }

    @Test
    fun theListIsMadeOncePerStateOfTheVaultAndGoesWithTheLock() {
        val a = c.add()
        open()
        listed.show(listOf(a.key))
        val first = listed.items
        assertSame(first, listed.items)
        c.vault.setCaption(a.id, "new")
        assertEquals("new", listed.items.single().caption)
        c.vault.lock()
        assertTrue(listed.items.isEmpty())
        assertNull(listed.item(a.key))
        listed.clear()
        assertFalse(listed.active)
    }
}
