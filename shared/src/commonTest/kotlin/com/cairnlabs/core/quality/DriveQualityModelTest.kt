package com.cairnlabs.core.quality

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.viewer.PageState
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.18: the state of "Photo quality on Drive": what is asked for, what is dropped, and what is wiped. */
class DriveQualityModelTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun photo(n: Int, mime: String = "image/jpeg", media: Long = ItemV2.MEDIA_PHOTO) = ItemV2(
        ObjectId.of(ByteArray(16) { n.toByte() }), ObjectId.of(ByteArray(16) { (n + 100).toByte() }), media, mime,
        plaintextSize = 1000L * n, createdAt = n.toLong(), addedAt = n.toLong(), width = 4000, height = 3000,
    )

    @Test
    fun theGridHasEveryPhotoInAlbumsOrNot() {
        val trip = Album(ObjectId.of(ByteArray(16) { 50 }), "Trip", 1, null)
        val home = Album(ObjectId.of(ByteArray(16) { 51 }), "Home", 2, null)
        val empty = Album(ObjectId.of(ByteArray(16) { 52 }), "Empty", 3, null)
        val folder = Album(ObjectId.of(ByteArray(16) { 53 }), "Papers", 4, null, forFiles = true)
        val a = photo(1).copy(albumIds = listOf(trip.id))
        val b = photo(2).copy(albumIds = listOf(home.id, folder.id))
        val c = photo(3)
        val video = photo(4, "video/mp4", ItemV2.MEDIA_VIDEO)
        val photos = qualityPhotos(listOf(a, c, video, b))
        assertEquals(listOf(c, b, a).map { it.id }, photos.map { it.id })
        assertEquals(listOf("Home", "Trip"), qualityAlbums(listOf(trip, home, empty, folder), photos).map { it.name })
        assertEquals(listOf(a.id), qualityGrid(photos, trip.id, largest = false).map { it.id })
        assertEquals(listOf(c, b, a).map { it.id }, qualityGrid(listOf(a, c, b), null, largest = true).map { it.id })
    }

    private class Original(override var state: PageState<String>) : OriginalPicture<String> {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    private class Picture(override val value: String) : ThumbnailLease<String> {
        var erased = false
        override fun close() {
            erased = true
        }
    }

    private class Ask(val item: ItemV2, val level: PhotoQuality, val answer: (EditedPhoto?) -> Unit)

    private inner class World(photos: List<ItemV2>, start: PhotoQuality = PhotoQuality.ORIGINAL) {
        val asks = ArrayDeque<Ask>()
        val opened = mutableListOf<Pair<ItemV2, Original>>()
        val jpegs = mutableListOf<ByteArray>()
        val decodes = ArrayDeque<Pair<ByteArray, (ThumbnailLease<String>?) -> Unit>>()
        val pictures = mutableListOf<Picture>()
        var locked = false
        val model = DriveQualityModel(
            photos = photos,
            start = start,
            openOriginal = { item -> Original(PageState.Shown("original ${item.plaintextSize}")).also { opened += item to it } },
            atQuality = { item, level, done -> asks += Ask(item, level, done) },
            decode = { jpeg, done -> decodes += jpeg to done },
            locked = { locked },
        )

        fun made(size: Int = 10): EditedPhoto = EditedPhoto(ByteArray(size) { 7 }.also { jpegs += it }, ByteArray(2) { 7 }.also { jpegs += it }, 2000, 1500)

        /** Answers the one request that is out. */
        fun answer(photo: EditedPhoto?): Ask = asks.removeFirst().also { it.answer(photo) }

        fun read(picture: String? = "copy") = decodes.removeFirst().second(picture?.let { Picture(it).also(pictures::add) })

        fun assertWiped() = assertTrue(jpegs.all { bytes -> bytes.all { it == 0.toByte() } }, "every JPEG is wiped")
    }

    @Test
    fun oneRequestAtATimeAndBothSizesAreWorkedOut() {
        val w = World(listOf(photo(1)))
        assertTrue(w.model.searching)
        assertEquals(1, w.asks.size)
        assertEquals("original 1000", w.model.picture(), "shown while the copies are made")
        assertEquals(PhotoQuality.SAVER, w.answer(w.made(5)).level)
        assertEquals(1, w.asks.size)
        assertEquals(PhotoQuality.HIGH, w.answer(w.made(10)).level)
        assertEquals(0, w.asks.size)
        assertEquals(10L, w.model.sizes[PhotoQuality.HIGH]?.bytes)
        assertEquals(5L, w.model.sizes[PhotoQuality.SAVER]?.bytes)
        assertEquals(0, w.decodes.size, "nothing is decoded while Original is chosen")
        w.assertWiped()
    }

    /** A copy's picture is erased as soon as another takes its place, the photo changes, the page closes or it comes too late. */
    @Test
    fun aPictureIsErasedOnceItIsNoLongerShown() {
        val w = World(listOf(photo(2), photo(1)), start = PhotoQuality.HIGH)
        w.answer(w.made())
        w.answer(w.made())
        w.read("high")
        assertEquals("high", w.model.picture())
        w.model.select(PhotoQuality.SAVER)
        while (w.decodes.isEmpty()) w.answer(w.made())
        assertEquals(listOf(false), w.pictures.map { it.erased }, "it stays until the next one is there")
        w.read("saver")
        assertEquals(listOf(true, false), w.pictures.map { it.erased })
        w.model.choose(photo(1))
        assertEquals(listOf(true, true), w.pictures.map { it.erased })
        while (w.decodes.isEmpty()) w.answer(w.made())
        w.model.close()
        w.read("late")
        assertTrue(w.pictures.all { it.erased })
        assertNull(w.model.copy)

        val open = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        open.answer(open.made())
        open.answer(open.made())
        open.read("high")
        open.model.close()
        assertTrue(open.pictures.single().erased)
    }

    @Test
    fun theLargestPhotosOfTheLossyTypesAreTriedFirst() {
        val photos = listOf(photo(1), photo(9, "image/gif"), photo(8, "image/png"), photo(5, "image/heic"), photo(7, "image/webp"), photo(3))
        assertEquals(listOf(5, 3, 1, 8, 7).map { photo(it).id }, firstPhotoCandidates(photos).map { it.id })
        assertEquals(DriveQualityModel.TRIES, firstPhotoCandidates((1..20).map { photo(it) }).size)
    }

    @Test
    fun aHugePhotoIsTriedOnlyWithNoOther() {
        val huge = photo(9).copy(width = 10_000L, height = 8_000L)
        assertEquals(listOf(photo(1).id), firstPhotoCandidates(listOf(huge, photo(1))).map { it.id })
        assertEquals(listOf(huge.id), firstPhotoCandidates(listOf(huge)).map { it.id })
    }

    @Test
    fun theFirstCandidateAFifthSmallerIsTaken() {
        val w = World(listOf(photo(1), photo(2), photo(3)))
        assertEquals(photo(3).id, w.model.item?.id)
        assertTrue(w.model.searching)
        assertEquals(photo(3).id, w.answer(w.made(2500)).item.id, "a sixth smaller is not enough")
        assertTrue(w.model.searching)
        assertEquals(photo(2).id, w.answer(w.made(1600)).item.id)
        assertEquals(photo(2).id, w.model.item?.id)
        assertTrue(!w.model.searching)
        assertTrue(w.opened.first().second.closed)
        assertEquals(1600L, w.model.sizes[PhotoQuality.SAVER]?.bytes)
        w.answer(w.made())
        assertEquals(0, w.asks.size, "no third photo is tried")
        w.assertWiped()
    }

    @Test
    fun withNoneAFifthSmallerTheBestOfThoseTriedIsTaken() {
        val w = World(listOf(photo(1), photo(2), photo(3)))
        w.answer(w.made(2900))
        w.answer(w.made(1700))
        w.answer(null)
        assertEquals(photo(2).id, w.model.item?.id)
        assertEquals(photo(2).id, w.asks.single().item.id)
        w.assertWiped()
    }

    @Test
    fun withNoneToCompressTheNewestIsTaken() {
        val w = World(listOf(photo(2), photo(1)))
        w.answer(null)
        w.answer(null)
        assertEquals(photo(2).id, w.model.item?.id)
        assertEquals(1, w.opened.size, "the picture already there stays")
        val gifs = World(listOf(photo(3, "image/gif")))
        assertEquals(photo(3).id, gifs.model.item?.id)
        assertNull(World(emptyList()).model.item)
    }

    @Test
    fun aNewerLevelDropsTheOlderResultAndTheShownPictureStaysUntilTheNewOne() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.answer(w.made())
        w.answer(w.made())
        w.read("high")
        assertEquals("high", w.model.picture())
        w.model.select(PhotoQuality.SAVER)
        assertEquals("high", w.model.picture(), "no flash")
        assertTrue(w.model.working)
        w.answer(w.made())
        w.model.select(PhotoQuality.ORIGINAL)
        w.read("saver")
        assertEquals("original 1000", w.model.picture())
        w.assertWiped()
    }

    @Test
    fun aResultForTheLevelLeftIsWipedUnread() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.model.select(PhotoQuality.SAVER)
        w.model.select(PhotoQuality.HIGH)
        w.answer(null)
        w.model.select(PhotoQuality.SAVER)
        w.answer(w.made())
        assertEquals(0, w.decodes.size)
        assertEquals(PhotoQuality.SAVER, w.asks.single().level)
        w.assertWiped()
    }

    @Test
    fun aNewerPhotoDropsTheOlderResultAndClosesTheOlderPicture() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.answer(w.made())
        w.answer(w.made())
        w.model.choose(photo(2))
        assertTrue(w.opened.first().second.closed)
        w.read("old copy")
        assertEquals("original 2000", w.model.picture())
        assertEquals(photo(2).id, w.asks.single().item.id)
        w.model.choose(photo(1))
        w.answer(w.made())
        assertEquals(0, w.decodes.size)
        assertEquals(photo(1).id, w.asks.single().item.id)
        w.assertWiped()
    }

    @Test
    fun aPhotoThatGoesAsItIsShowsTheOriginal() {
        val w = World(listOf(photo(1)), start = PhotoQuality.SAVER)
        w.answer(null)
        w.answer(null)
        w.answer(null)
        assertEquals(photo(1).id, w.model.item?.id)
        assertTrue(w.model.sizes.getValue(PhotoQuality.SAVER).asItIs)
        assertEquals("original 1000", w.model.picture())
        assertTrue(!w.model.working)
    }

    @Test
    fun aCopyThatCannotBeReadIsSaidAndNotAskedForAgain() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.answer(w.made())
        w.answer(w.made())
        w.read(null)
        assertTrue(w.model.cannotShow(PhotoQuality.HIGH))
        assertEquals(0, w.asks.size)
    }

    @Test
    fun closingLetsGoOfEverythingAndWhatComesLateIsWiped() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.answer(w.made())
        w.answer(w.made())
        w.read("high")
        w.model.select(PhotoQuality.SAVER)
        w.model.close()
        assertNull(w.model.picture())
        assertTrue(w.opened.single().second.closed)
        w.answer(w.made())
        assertEquals(0, w.asks.size)
        assertTrue(w.model.sizes.isEmpty())
        w.assertWiped()

        val late = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        late.answer(late.made())
        late.answer(late.made())
        late.model.close()
        late.read("high")
        assertNull(late.model.picture())
        late.assertWiped()
    }

    @Test
    fun aLockStopsItAndWipesWhatArrives() {
        val w = World(listOf(photo(1)), start = PhotoQuality.HIGH)
        w.locked = true
        w.answer(w.made())
        assertEquals(0, w.asks.size)
        assertEquals(0, w.decodes.size)
        assertTrue(w.model.sizes.isEmpty())
        w.assertWiped()
    }
}
