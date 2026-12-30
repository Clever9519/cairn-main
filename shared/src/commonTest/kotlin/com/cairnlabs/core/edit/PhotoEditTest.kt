package com.cairnlabs.core.edit

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.CrashChecks
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.nextPhoto
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.7: crop and rotate geometry, the edit model, saving and replacing, and the slideshow's next photo. */
class PhotoEditTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun near(expected: NormRect, actual: NormRect, where: String = "") {
        val ok = listOf(expected.left - actual.left, expected.top - actual.top, expected.right - actual.right, expected.bottom - actual.bottom)
            .all { abs(it) < 1e-4f }
        assertTrue(ok, "$where expected $expected but was $actual")
    }

    // ---- Geometry --------------------------------------------------------------------

    @Test
    fun aQuarterTurnSwapsTheShape() {
        assertEquals(4000f to 3000f, CropMath.shownSize(4000f, 3000f, 0))
        assertEquals(3000f to 4000f, CropMath.shownSize(4000f, 3000f, 90))
        assertEquals(4000f to 3000f, CropMath.shownSize(4000f, 3000f, 180))
        assertEquals(3000f to 4000f, CropMath.shownSize(4000f, 3000f, 270))
    }

    @Test
    fun eachShapeIsTheLargestCentredRectangleAndFollowsThePicturesOwnShape() {
        near(NormRect.FULL, CropMath.centered(CropAspect.FREE, 4000f, 3000f))
        // A square in a 4:3 landscape: the full height, 3/4 of the width.
        near(NormRect(0.125f, 0f, 0.875f, 1f), CropMath.centered(CropAspect.SQUARE, 4000f, 3000f))
        // 4:3 in a 4:3 picture: all of it; in a tall one it is 3:4, so all of it too.
        near(NormRect.FULL, CropMath.centered(CropAspect.FOUR_THREE, 4000f, 3000f))
        near(NormRect.FULL, CropMath.centered(CropAspect.FOUR_THREE, 3000f, 4000f))
        // 16:9 in a 4:3 landscape: the full width, 3/4 × 16/9... = 0.75 of the height.
        near(NormRect(0f, 0.125f, 1f, 0.875f), CropMath.centered(CropAspect.SIXTEEN_NINE, 4000f, 3000f))
        assertEquals(9f / 16f, CropAspect.SIXTEEN_NINE.ratioFor(1080f, 1920f))
    }

    @Test
    fun aRectangleDrawnOnTheTurnedPictureMapsBackToThePictureBeforeTheTurn() {
        // The top-left quarter of the picture as shown after a quarter turn clockwise
        // is the bottom-left quarter of the picture before it.
        val shownTopLeft = NormRect(0f, 0f, 0.5f, 0.5f)
        near(NormRect(0f, 0.5f, 0.5f, 1f), CropMath.unrotate(shownTopLeft, 90), "90")
        near(NormRect(0.5f, 0.5f, 1f, 1f), CropMath.unrotate(shownTopLeft, 180), "180")
        near(NormRect(0.5f, 0f, 1f, 0.5f), CropMath.unrotate(shownTopLeft, 270), "270")
        near(shownTopLeft, CropMath.unrotate(shownTopLeft, 0), "0")
        near(shownTopLeft, CropMath.unrotate(shownTopLeft, 360), "360")
        // Four quarter turns of mapping back bring any rectangle home.
        var r = NormRect(0.1f, 0.2f, 0.4f, 0.9f)
        repeat(4) { r = CropMath.unrotate(r, 90) }
        near(NormRect(0.1f, 0.2f, 0.4f, 0.9f), r, "four turns")
    }

    @Test
    fun theCropReachesTheStoredPixelsThroughTheExifOrientation() {
        // A phone held upright stores the picture turned (EXIF 90): the top strip as shown
        // is the left strip of the stored pixels.
        near(NormRect(0f, 0f, 0.25f, 1f), CropMath.orientedToRaw(NormRect(0f, 0f, 1f, 0.25f), 90, mirror = false))
        // A mirrored front-camera photo: the left strip as shown is the right strip stored.
        near(NormRect(0.75f, 0f, 1f, 1f), CropMath.orientedToRaw(NormRect(0f, 0f, 0.25f, 1f), 0, mirror = true))
        // Both: flipped back first, then turned back.
        near(
            CropMath.unrotate(NormRect(0.75f, 0f, 1f, 0.25f), 90),
            CropMath.orientedToRaw(NormRect(0f, 0f, 0.25f, 0.25f), 90, mirror = true),
        )
    }

    @Test
    fun pixelsAreRoundedAndKeptInsideThePicture() {
        assertEquals(PixelRect(1000, 0, 2000, 3000), CropMath.toPixels(NormRect(0.25f, 0f, 0.75f, 1f), 4000, 3000))
        assertEquals(PixelRect(3999, 2999, 1, 1), CropMath.toPixels(NormRect(1f, 1f, 1f, 1f), 4000, 3000), "never empty")
        assertEquals(PixelRect(0, 0, 7, 5), CropMath.toPixels(NormRect(-0.1f, -0.1f, 1.2f, 1.2f), 7, 5), "never outside")
    }

    @Test
    fun aFreeCornerDragKeepsTheOppositeCornerAndStopsAtTheEdgesAndTheMinimum() {
        val start = NormRect(0.2f, 0.2f, 0.8f, 0.8f)
        near(NormRect(0.2f, 0.2f, 0.9f, 0.7f), CropMath.drag(start, CropHandle.BOTTOM_RIGHT, 0.1f, -0.1f, CropAspect.FREE, 4f, 3f))
        near(NormRect(0f, 0f, 0.8f, 0.8f), CropMath.drag(start, CropHandle.TOP_LEFT, -0.5f, -0.5f, CropAspect.FREE, 4f, 3f), "the edge")
        val tiny = CropMath.drag(start, CropHandle.TOP_RIGHT, -0.9f, 0.9f, CropAspect.FREE, 4f, 3f)
        assertEquals(0.2f, tiny.left)
        assertEquals(0.8f, tiny.bottom)
        assertTrue(abs(tiny.width - CropMath.MIN_SIDE) < 1e-5f && abs(tiny.height - CropMath.MIN_SIDE) < 1e-5f, "the minimum: $tiny")
    }

    @Test
    fun aLockedShapeStaysThatShapeInPixelsWhereverItIsDragged() {
        val (w, h) = 4000f to 3000f
        var r = CropMath.centered(CropAspect.SQUARE, w, h)
        for ((handle, d) in listOf(CropHandle.BOTTOM_RIGHT to -0.2f, CropHandle.TOP_LEFT to 0.1f, CropHandle.TOP_RIGHT to 0.5f, CropHandle.BOTTOM_LEFT to -0.5f)) {
            r = CropMath.drag(r, handle, d, d, CropAspect.SQUARE, w, h)
            assertTrue(abs(r.width * w - r.height * h) < 1f, "$handle: square in pixels, $r")
            assertTrue(r.left >= 0 && r.top >= 0 && r.right <= 1.0001f && r.bottom <= 1.0001f, "$handle: inside, $r")
        }
        val wide = CropMath.drag(CropMath.centered(CropAspect.SIXTEEN_NINE, w, h), CropHandle.BOTTOM_RIGHT, -0.3f, 0f, CropAspect.SIXTEEN_NINE, w, h)
        assertTrue(abs(wide.width * w / (wide.height * h) - 16f / 9f) < 0.01f, "16:9 kept: $wide")
    }

    @Test
    fun movingStopsAtTheEdges() {
        val r = NormRect(0.2f, 0.2f, 0.6f, 0.5f)
        near(NormRect(0.6f, 0.5f, 1f, 0.8f), CropMath.move(r, 0.9f, 0.3f))
        near(NormRect(0f, 0f, 0.4f, 0.3f), CropMath.move(r, -1f, -1f))
    }

    // ---- The model -------------------------------------------------------------------

    private class FakeRenderer : PhotoRenderer {
        var last: Pair<NormRect, Int>? = null
        var lastCovers: List<Cover> = emptyList()
        var refuse: String? = null
        val handedOut = ArrayList<ByteArray>()

        override fun render(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, rotation: Int, covers: List<Cover>): EditedPhoto {
            refuse?.let { throw EditRefusedException(it) }
            last = crop to rotation
            lastCovers = covers
            val jpeg = AppVaults.content(5_000, seed = 9).also { handedOut += it }
            return EditedPhoto(jpeg, AppVaults.content(400, seed = 2), 300, 200)
        }
    }

    private fun photo(vault: UnlockedVaultV2, createdAt: Long = 1_700_000_000_000): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/heic", createdAt = createdAt, addedAt = 5, width = 4000, height = 3000),
            AppVaults.source(AppVaults.content(3_000)),
            AppVaults.content(300),
        )

    // ---- Covers (private gallery: the hand-drawn cover) ------------------------------------

    @Test
    fun aDragDrawsABoxAndATapDoesNot() {
        assertEquals(NormRect(0.1f, 0.2f, 0.5f, 0.6f), CoverMath.between(0.5f, 0.6f, 0.1f, 0.2f))
        assertEquals(null, CoverMath.between(0.3f, 0.3f, 0.305f, 0.5f), "too narrow")
        assertEquals(NormRect(0f, 0f, 1f, 0.4f), CoverMath.between(-0.2f, -1f, 1.5f, 0.4f), "kept inside the picture")
    }

    @Test
    fun boxesAreMeasuredOnTheSavedCrop() {
        val crop = NormRect(0.5f, 0f, 1f, 0.5f)
        val inside = CoverMath.inCrop(listOf(Cover(NormRect(0.25f, 0.25f, 0.75f, 0.75f), coarse = true)), crop)
        near(NormRect(0f, 0.5f, 0.5f, 1f), inside.single().rect, "cut to the crop")
        assertTrue(inside.single().coarse)
        assertTrue(CoverMath.inCrop(listOf(Cover(NormRect(0f, 0.6f, 0.4f, 1f), false)), crop).isEmpty(), "outside the crop")
    }

    @Test
    fun boxesTurnWithThePicture() {
        // The top left quarter of the picture becomes its top right after a quarter turn clockwise.
        near(NormRect(0.5f, 0f, 1f, 0.5f), CoverMath.turnQuarter(NormRect(0f, 0f, 0.5f, 0.5f)))
        assertEquals(8, CoverMath.blockSide(40, 60))
        assertEquals(30, CoverMath.blockSide(300, 400))
    }

    @Test
    fun coversAreSavedUndoneAndCountAsAChange() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = photo(vault)
        val renderer = FakeRenderer()
        val m = PhotoEditModel(vault, item, 4000f, 3000f, renderer, { it() }, { it() }, now = { 99 }) {}
        m.addCover(0.1f, 0.1f, 0.3f, 0.3f)
        assertTrue(m.changed && m.unsaved)
        m.undoCover()
        assertFalse(m.changed)
        m.selectCoarse(true)
        m.addCover(0.1f, 0.1f, 0.3f, 0.3f)
        m.rotateRight()
        near(NormRect(0.7f, 0.1f, 0.9f, 0.3f), m.covers.single().rect, "turned with the picture")
        m.save(replace = false)
        assertTrue(renderer.lastCovers.single().coarse)
        assertFalse(m.unsaved, "saved")
        vault.close()
    }

    @Test
    fun turningAndCroppingAreHandedToTheRendererInTheOriginalPicture() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = photo(vault)
        val renderer = FakeRenderer()
        var saved: ItemV2? = null
        val m = PhotoEditModel(vault, item, 4000f, 3000f, renderer, { it() }, { it() }, now = { 99 }) { saved = it }
        assertFalse(m.changed)
        m.rotateRight()
        assertEquals(3000f to 4000f, m.shownSize)
        assertTrue(m.changed)
        m.selectAspect(CropAspect.SQUARE)
        near(NormRect(0f, 0.125f, 1f, 0.875f), m.crop, "a square in the tall picture")
        m.save(replace = false)
        val (crop, turn) = assertNotNull(renderer.last)
        assertEquals(90, turn)
        near(CropMath.unrotate(NormRect(0f, 0.125f, 1f, 0.875f), 90), crop)
        val copy = assertNotNull(saved)
        assertEquals("image/jpeg", copy.mimeType)
        assertEquals(item.createdAt, copy.createdAt, "the date taken is kept")
        assertEquals(99, copy.addedAt)
        assertEquals(300L to 200L, copy.width to copy.height)
        assertTrue(copy.modifiedOnImport)
        assertEquals(2, vault.manifest.items.size, "a copy keeps the original")
        assertTrue(renderer.handedOut.single().all { it == 0.toByte() }, "the plaintext JPEG is wiped after the save")
        vault.close()
    }

    @Test
    fun resetAndNothingToSave() {
        val vault = AppVaults.create(MemoryFileSystem())
        val m = PhotoEditModel(vault, photo(vault), 4000f, 3000f, FakeRenderer(), { it() }, { it() }, now = { 1 }) {}
        m.drag(CropHandle.TOP_LEFT, 0.1f, 0.1f)
        assertTrue(m.changed)
        m.drag(CropHandle.TOP_LEFT, -0.1f, -0.1f)
        assertFalse(m.changed, "dragged back to where it was")
        m.rotateRight()
        m.reset()
        assertFalse(m.changed)
        m.save(replace = false)
        assertEquals(1, vault.manifest.items.size, "nothing changed, nothing saved")
        vault.close()
    }

    @Test
    fun aRefusedEditSaysWhyAndSavesNothing() {
        val vault = AppVaults.create(MemoryFileSystem())
        val renderer = FakeRenderer().apply { refuse = "This part of the photo is too large to edit here." }
        val m = PhotoEditModel(vault, photo(vault), 4000f, 3000f, renderer, { it() }, { it() }, now = { 1 }) {}
        m.rotateRight()
        m.save(replace = true)
        assertEquals("This part of the photo is too large to edit here.", m.error)
        assertFalse(m.busy)
        assertEquals(1, vault.manifest.items.size)
        vault.close()
    }

    @Test
    fun closingAsksOnlyWhileTheEditIsNotStored() {
        val vault = AppVaults.create(MemoryFileSystem())
        val renderer = FakeRenderer()
        val m = PhotoEditModel(vault, photo(vault), 4000f, 3000f, renderer, { it() }, { it() }, now = { 1 }) {}
        assertFalse(m.unsaved, "nothing changed yet")
        m.rotateRight()
        assertTrue(m.unsaved)
        renderer.refuse = "too large"
        m.save(replace = false)
        assertTrue(m.unsaved, "a save that failed stored nothing")
        renderer.refuse = null
        m.save(replace = false)
        assertFalse(m.unsaved, "stored: closing now loses nothing")
        assertTrue(m.changed, "the frame stays as it was saved")
        m.rotateRight()
        assertTrue(m.unsaved, "changed again since the save")
        m.reset()
        assertFalse(m.unsaved)
        vault.close()
    }

    @Test
    fun aReplaceTakesTheAlbumsAndTheCoverAndDeletesTheOriginal() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = photo(vault)
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(item.id))
        vault.setAlbumCover(album.id, item.id)
        var saved: ItemV2? = null
        val m = PhotoEditModel(vault, item, 4000f, 3000f, FakeRenderer(), { it() }, { it() }, now = { 7 }) { saved = it }
        m.rotateRight()
        m.save(replace = true)
        val copy = assertNotNull(saved, "error: ${m.error}")
        assertEquals(listOf(copy.id), vault.items.map { it.id })
        assertEquals(listOf(item.id), vault.recentlyDeleted.map { it.id }, "the original waits in Recently deleted")
        assertEquals(true, vault.recentlyDeleted.single().albumIds.contains(album.id))
        assertEquals(listOf(album.id), copy.albumIds)
        assertEquals(copy.id, vault.manifest.albums.single().coverItemId)
        vault.close()
    }

    /** P12.3b K2: a second Save of the same edit makes no second copy; a new change can be saved again. */
    @Test
    fun theSameEditIsSavedAsACopyOnce() {
        val vault = AppVaults.create(MemoryFileSystem())
        var saves = 0
        val m = PhotoEditModel(vault, photo(vault), 4000f, 3000f, FakeRenderer(), { it() }, { it() }, now = { 1 }) { saves++ }
        m.rotateRight()
        m.save(replace = false)
        assertTrue(m.savedAsCopy, "the screen says it was saved")
        assertFalse(m.unsaved)
        m.save(replace = false)
        m.save(replace = true)
        assertEquals(1, saves)
        assertEquals(2, vault.manifest.items.size, "the original and one copy")
        m.rotateRight()
        assertFalse(m.savedAsCopy)
        m.save(replace = false)
        assertEquals(3, vault.manifest.items.size, "a new change is a new copy")
        vault.close()
    }

    /** P12.3b K2: after a Replace the original is in Recently deleted; the editor saves nothing more and closes. */
    @Test
    fun afterAReplaceNothingMoreIsSaved() {
        val vault = AppVaults.create(MemoryFileSystem())
        val item = photo(vault)
        var saves = 0
        val m = PhotoEditModel(vault, item, 4000f, 3000f, FakeRenderer(), { it() }, { it() }, now = { 7 }) { saves++ }
        m.rotateRight()
        m.save(replace = true)
        assertTrue(m.replaced, "the screen closes")
        assertFalse(m.savedAsCopy)
        m.rotateRight()
        m.save(replace = true)
        m.save(replace = false)
        assertEquals(1, saves)
        assertEquals(1, vault.items.size)
        assertEquals(listOf(item.id), vault.recentlyDeleted.map { it.id }, "the original moved once")
        vault.close()
    }

    @Test
    fun aLockedVaultSavesNothingAndSaysNothing() {
        val vault = AppVaults.create(MemoryFileSystem())
        val queued = ArrayList<() -> Unit>()
        val m = PhotoEditModel(vault, photo(vault), 4000f, 3000f, FakeRenderer(), { queued += it }, { it() }, now = { 1 }) {}
        m.rotateRight()
        m.save(replace = false)
        assertTrue(m.busy)
        m.rotateRight() // ignored while saving
        vault.close()
        queued.single()()
        assertFalse(m.busy)
        assertNull(m.error)
    }

    @Test
    fun editKeepsFavouriteAndNote() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            val photo = vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 10, addedAt = 10), AppVaults.source(AppVaults.content(5_000, 3)), null)
            vault.setFavourite(listOf(photo.id), true)
            vault.setCaption(photo.id, "beach")
            for (replace in listOf(false, true)) {
                val given = vault.manifest.items.first { it.id == photo.id }
                val edited = EditedPhoto(AppVaults.content(4_000, 8), AppVaults.content(300, 6), 10, 10)
                val saved = PhotoEditSaver.save(vault, given, edited, now = 20, replace = replace)
                assertTrue(saved.favourite)
                assertEquals("beach", saved.caption)
            }
        }
    }

    // ---- Replace, crashing at every step ----------------------------------------------

    @Test
    fun aCrashDuringAReplaceLeavesTheOriginalOrTheEditOrBothNeverNeither() {
        val before = MemoryFileSystem()
        val original = AppVaults.content(70_000, seed = 3)
        val originalThumb = AppVaults.content(500, seed = 4)
        val item = AppVaults.create(before).use {
            it.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 10, addedAt = 10), AppVaults.source(original), originalThumb)
        }
        val edited = AppVaults.content(40_000, seed = 8)
        val editedThumb = AppVaults.content(300, seed = 6)
        fun run(fs: com.cairnlabs.core.io.VaultFileSystem) = AppVaults.open(fs).use { vault ->
            PhotoEditSaver.save(vault, item, EditedPhoto(edited.copyOf(), editedThumb.copyOf(), 10, 10), now = 20, replace = true)
        }
        val counter = CrashingFileSystem(before.copy())
        run(counter)
        val steps = counter.steps
        val outcomes = mutableSetOf<String>()
        for (step in 1..steps) {
            val disk = before.copy()
            try {
                run(CrashingFileSystem(disk, step))
            } catch (crash: SimulatedCrash) {
                // expected
            } catch (e: ReplaceIncompleteException) {
                if (e.cause !is SimulatedCrash) throw e
            }
            VaultStoreV2(disk).launchSweep()
            val names = disk.list("vault/files").map { it.removeSuffix(".blob") }
            val expected = names.associateWith { if (it == item.id.toHex()) original else edited }
            val thumbs = names.associateWith { if (it == item.id.toHex()) originalThumb else editedThumb }
            val items = recoverV2(disk, expected, thumbs, "crash before step $step of $steps")
            assertTrue(items.isNotEmpty(), "step $step: never neither")
            outcomes += when {
                items.size == 2 -> "both"
                items.single().id == item.id -> "original"
                else -> "edit"
            }
        }
        assertEquals(setOf("original", "both", "edit"), outcomes, "every outcome occurs across $steps steps")
    }

    /** After a crash: the launch sweep, open, every item and thumbnail as expected, own orphans swept (P14.7: a v2 vault). */
    private fun recoverV2(disk: MemoryFileSystem, expected: Map<String, ByteArray>, thumbs: Map<String, ByteArray>, where: String): List<ItemV2> {
        VaultStoreV2(disk).launchSweep()
        return AppVaults.open(disk).use { v ->
            for (i in v.manifest.items) {
                assertContentEquals(expected[i.id.toHex()] ?: error("$where: unexpected item"), AppVaults.readAll(v, i), where)
                thumbs[i.id.toHex()]?.let { assertContentEquals(it, v.readThumbnail(i.id), "$where: thumbnail") }
            }
            v.sweepOrphans()
            assertEquals(v.manifest.items.size, disk.list("vault/files").size, "$where: files/")
            v.items
        }
    }

    // ---- Slideshow -------------------------------------------------------------------

    @Test
    fun theSlideshowSkipsVideosAndEndsAtTheLastPhoto() {
        fun item(video: Boolean) = ItemV2(
            com.cairnlabs.core.format.ObjectId.random(), com.cairnlabs.core.format.ObjectId.random(),
            if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO, "x", 1, 0, 0, 0, 0, 0, emptyList(), false,
        )
        val list = listOf(item(false), item(true), item(true), item(false), item(true))
        assertEquals(0, nextPhoto(list, -1))
        assertEquals(3, nextPhoto(list, 0))
        assertNull(nextPhoto(list, 3), "after the last photo it ends")
        assertNull(nextPhoto(emptyList(), -1))
    }
}
