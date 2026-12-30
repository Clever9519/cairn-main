package com.cairnlabs.core.ui

import com.cairnlabs.core.HomeNav
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GallerySort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P22 B2: lists keep their place until a lock, and tiles glide only when their own list changes. */
class ListPlacesTest {

    private fun id(n: Int) = ObjectId.of(ByteArray(ObjectId.BYTES) { n.toByte() })

    @Test
    fun theTabsKeepTheirPlacesUntilALockDropsThem() {
        val nav = HomeNav()
        val before = nav.lists
        nav.openTab(VaultTab.FILES)
        nav.page = com.cairnlabs.core.Page.STORAGE
        nav.leavePage()
        nav.openTab(VaultTab.PHOTOS)
        assertSame(before, nav.lists)
        before.photos.requestScrollToItem(40)
        before.photosAlbum.startsAtTop(id(1))

        nav.locked()

        assertNotSame(before, nav.lists)
        assertNotSame(before.photos, nav.lists.photos)
        assertEquals(0, nav.lists.photos.firstVisibleItemIndex)
        assertEquals(0, nav.lists.audio.firstVisibleItemIndex)
        assertFalse(nav.lists.photosAlbum.startsAtTop(null), "no album is remembered")
    }

    /** P21.18 F11, now kept above the screen. */
    @Test
    fun anotherAlbumOrOneThatIsGoneStartsAtTheTop() {
        assertFalse(scopeStartsAtTop(null, null))
        assertFalse(scopeStartsAtTop(id(1), id(1)))
        assertTrue(scopeStartsAtTop(null, id(1)), "opened")
        assertTrue(scopeStartsAtTop(id(1), null), "left, or gone")
        assertTrue(scopeStartsAtTop(id(1), id(2)))
    }

    @Test
    fun aChangeMadeWhileTheScreenWasAwayIsSeenOnce() {
        val scope = ShownScope()
        assertFalse(scope.startsAtTop(null))
        assertTrue(scope.startsAtTop(id(1)))
        assertFalse(scope.startsAtTop(id(1)), "the same again keeps the place")
        // The screen left; the gallery was rebuilt with no album open.
        assertTrue(scope.startsAtTop(null))
    }

    private val plain = GridChoice(null, GalleryFilter(), emptyList(), GallerySort.TAKEN_NEWEST)

    @Test
    fun tilesGlideForTheSameChoiceOnly() {
        assertTrue(tilesGlide(null, plain))
        assertTrue(tilesGlide(plain, plain.copy()))
        assertFalse(tilesGlide(plain, plain.copy(album = "category:0")))
        assertFalse(tilesGlide(plain, plain.copy(filter = GalleryFilter(favouritesOnly = true))))
        assertFalse(tilesGlide(plain, plain.copy(search = listOf("beach"))))
        assertFalse(tilesGlide(plain, plain.copy(sort = GallerySort.entries.first { it != plain.sort })))
    }

    @Test
    fun theDecisionIsHeldUntilTheItemsChangeAgain() {
        val placement = TilePlacement()
        val first = Any()
        assertTrue(placement.glides(first, plain))
        val filtered = plain.copy(search = listOf("beach"))
        val second = Any()
        assertFalse(placement.glides(second, filtered))
        assertFalse(placement.glides(second, filtered), "a redraw with the same items")
        assertTrue(placement.glides(Any(), filtered), "a delete under that search")
    }

    @Test
    fun aNewChoiceOverTheSameListIsRememberedForTheNextChange() {
        val placement = TilePlacement()
        val list = Any()
        assertTrue(placement.glides(list, plain))
        val filtered = plain.copy(search = listOf("beach"))
        assertTrue(placement.glides(list, filtered), "nothing moved, so the decision stands")
        assertTrue(placement.glides(Any(), filtered), "a delete under that search")
    }

    @Test
    fun aPhotoComesBackOnlyOverAnOpenPhotosList() {
        fun back(onPhotos: Boolean = true, menu: Boolean = false, viewing: Boolean = false, listed: Boolean = true, locked: Boolean = false) =
            photoComesBack(onPhotos, menu, viewing, listed, locked)
        assertTrue(back())
        assertFalse(back(onPhotos = false))
        assertFalse(back(menu = true))
        assertFalse(back(viewing = true))
        assertFalse(back(listed = false))
        assertFalse(back(locked = true))
    }
}
