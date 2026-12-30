package com.cairnlabs.core.imports

import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.PhoneCameraFixtures.find
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.media.MediaDetails
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P17.3a: the import pipeline, split out of the Android importers as common code, writing into the open vault.
 * The Android importers' device tests cover the content-URI reads.
 */
class ItemPipelineTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val now = { 1_763_600_000_000 }

    private fun <T> vault(block: (UnlockedVaultV2) -> T): T = AppVaults.create(MemoryFileSystem()).use(block)

    @Test
    fun aJpegIsAddedWithItsLocationRemovedAndItsFactsFromTheDecoder() = vault { v ->
        val jpeg = PhoneCameraFixtures.jpegWithGps()
        val src = FakeImportSource(jpeg)
        assertEquals(ImportItemResult.ADDED, ItemPipeline.addMedia(src, v.itemSink(), now))
        val item = v.manifest.items.single()
        assertEquals(ItemV2.MEDIA_PHOTO, item.mediaType)
        assertEquals("image/jpeg", item.mimeType)
        assertEquals(4000L, item.width)
        assertEquals(1_600_000_000_000, item.createdAt)
        assertEquals(1_763_600_000_000, item.addedAt)
        assertFalse(item.modifiedOnImport, "P21.21: as received")
        assertEquals(0L, item.source, "the photo picker's import records no source, as before")
        val stored = AppVaults.readAll(v, item)
        assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0)
        assertTrue(stored.find(PhoneCameraFixtures.pixels) > 0)
        assertContentEquals(ByteArray(500) { 3 }, v.readThumbnail(item.id))
        assertTrue(src.made.single().all { it == 0.toByte() }, "the thumbnail is wiped once written")
    }

    @Test
    fun aHeicHasItsLocationOverwrittenInPlace() = vault { v ->
        val heic = PhoneCameraFixtures.heicWithGps()
        assertEquals(ImportItemResult.ADDED, ItemPipeline.addMedia(FakeImportSource(heic), v.itemSink(), now))
        val item = v.manifest.items.single()
        assertEquals("image/heic", item.mimeType)
        val stored = AppVaults.readAll(v, item)
        assertEquals(heic.size, stored.size, "overwritten in place, not cut")
        assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0)
        assertFalse(item.modifiedOnImport)
    }

    @Test
    fun whatIsNotAPhotoOrVideoOrCannotBeReadOrCheckedIsNotAdded() = vault { v ->
        val pdf = "%PDF-1.7 hello".encodeToByteArray()
        assertEquals(ImportItemResult.NOT_MEDIA, ItemPipeline.addMedia(FakeImportSource(pdf), v.itemSink(), now))
        assertEquals(ImportItemResult.FAILED, ItemPipeline.addMedia(FakeImportSource(null), v.itemSink(), now))
        assertEquals(ImportItemResult.FAILED, ItemPipeline.addMedia(FakeImportSource(PhoneCameraFixtures.jpegWithGps(), opens = false), v.itemSink(), now))
        assertTrue(v.manifest.items.isEmpty())
    }

    @Test
    fun aPictureThatWillNotDecodeIsStillAddedWithNoThumbnailOrSize() = vault { v ->
        assertEquals(ImportItemResult.ADDED, ItemPipeline.addMedia(FakeImportSource(PhoneCameraFixtures.jpegWithGps(), thumbnail = null), v.itemSink(), now))
        val item = v.manifest.items.single()
        assertEquals(0L, item.width)
        assertEquals(0L, item.createdAt)
        assertTrue(v.readThumbnail(item.id).isEmpty())
    }

    @Test
    fun addAnyKeepsADocumentAsAFileAndSendsAPhotoToTheLibrary() = vault { v ->
        val pdf = "%PDF-1.7 a document".encodeToByteArray()
        val doc = FakeImportSource(pdf, name = "Lease‮fdp.exe", type = "application/octet-stream", modified = 1_500_000_000_000, pages = 3)
        assertEquals(ImportItemResult.ADDED, ItemPipeline.addAny(doc, v.itemSink(), now, ItemV2.SOURCE_SHARE_IN))
        val file = v.manifest.items.single()
        assertEquals(ItemV2.MEDIA_FILE, file.mediaType)
        assertEquals("application/pdf", file.mimeType)
        assertEquals("Leasefdp.exe", file.originalName, "the name is cleaned")
        assertEquals(ItemV2.SOURCE_SHARE_IN, file.source)
        assertEquals(3L, file.pageCount)
        assertEquals(1_500_000_000_000, file.createdAt)
        assertContentEquals(pdf, AppVaults.readAll(v, file))

        val text = FakeImportSource("hello".encodeToByteArray(), name = "notes.txt", type = null, modified = 0)
        assertEquals(ImportItemResult.ADDED, ItemPipeline.addAny(text, v.itemSink(), now, ItemV2.SOURCE_IMPORT))
        assertEquals("text/plain", v.manifest.items.last().mimeType)
        assertEquals(0L, v.manifest.items.last().createdAt, "no date given: 0")

        assertEquals(ImportItemResult.ADDED, ItemPipeline.addAny(FakeImportSource(PhoneCameraFixtures.jpegWithGps(), name = "a.jpg"), v.itemSink(), now, ItemV2.SOURCE_SHARE_IN))
        val photo = v.manifest.items.last()
        assertEquals(ItemV2.MEDIA_PHOTO, photo.mediaType)
        assertEquals("a.jpg", photo.originalName, "P21.23: a photo keeps its own name")
        assertTrue(AppVaults.readAll(v, photo).find(PhoneCameraFixtures.latitude) >= 0)

        assertEquals(ImportItemResult.FAILED, ItemPipeline.addAny(FakeImportSource(null), v.itemSink(), now, ItemV2.SOURCE_IMPORT))
        assertFalse(v.manifest.items.size > 3)
    }

    /** P35.30: the photo picker opened a photo deleted before, for another one that got its id. */
    @Test
    fun aPhotoThatIsNotTheOnePickedIsRefusedAndItsThumbnailWiped() = vault { v ->
        val old = PhoneCameraFixtures.jpegWithGps()
        val src = FakeImportSource(old, pickedSize = old.size - 1L)
        assertEquals(ImportItemResult.ANOTHER_FILE, ItemPipeline.pickedMedia(src, v.itemSink(), now))
        assertTrue(v.manifest.items.isEmpty())
        assertEquals(0, src.streamed)
        assertTrue(src.made.single().all { it == 0.toByte() })

        val right = FakeImportSource(old, pickedSize = old.size.toLong())
        assertEquals(ImportItemResult.ADDED, ItemPipeline.pickedMedia(right, v.itemSink(), now))
    }

    /** The phone's picker named no length for a video, so a video is held to its size as a photo is (OnePlus 7T, 2026-12-20). */
    @Test
    fun aVideoThatIsNotTheOnePickedIsRefusedToo() = vault { v ->
        val mp4 = byteArrayOf(0, 0, 0, 24) + "ftypmp42".encodeToByteArray() + ByteArray(600)
        assertEquals(ImportItemResult.ANOTHER_FILE, ItemPipeline.pickedMedia(FakeImportSource(mp4, pickedSize = 2_881_476), v.itemSink(), now))
        assertTrue(v.manifest.items.isEmpty())
        assertEquals(ImportItemResult.ADDED, ItemPipeline.pickedMedia(FakeImportSource(mp4, pickedSize = mp4.size.toLong()), v.itemSink(), now))
        assertEquals(ItemV2.MEDIA_VIDEO, v.manifest.items.single().mediaType)
    }

    @Test
    fun withoutBothSizesNothingIsRefused() {
        assertTrue(isNotThePicked(100, 101))
        assertFalse(isNotThePicked(100, 100))
        assertFalse(isNotThePicked(null, 101), "another provider, or a cloud photo")
        assertFalse(isNotThePicked(0, 101), "the picker names no size")
        assertFalse(isNotThePicked(100, null), "a pipe")
    }

    @Test
    fun onlyThePhonesOwnFilesInAndroidsPickerAreHeldToTheirSize() {
        fun own(authority: String?, path: String) = isPhonesOwnPick(authority, path.split('/'))
        assertTrue(own("media", "picker/0/com.android.providers.media.photopicker/media/168"))
        assertTrue(own("media", "picker_get_content/0/com.android.providers.media.photopicker/media/168"))
        assertTrue(own("10@media", "picker/10/com.android.providers.media.photopicker/media/168"))
        assertFalse(own("media", "picker/0/com.google.android.apps.photos.cloudpicker/media/168"), "a cloud photo")
        assertFalse(own("com.google.android.gms.photopicker", "picker/0/com.android.providers.media.photopicker/media/168"))
        assertFalse(own("media", "external/images/media/168"), "a plain MediaStore photo, as a share hands over")
        assertFalse(own(null, ""))
    }

    // ---- An MP4 that holds only sound (S25, 2026-12-26: an .m4a from Files became a video with no picture) ----

    private fun mp4(brand: String) = byteArrayOf(0, 0, 0, 0x18) + "ftyp$brand".encodeToByteArray() + ByteArray(600) { it.toByte() }

    /** What the phone says of a file with no picture track. */
    private val noPicture = MediaDetails(width = 0, height = 0, durationMs = 61_000, createdAt = 0)

    private fun sound(brand: String, type: String?, name: String, details: MediaDetails = noPicture, thumbnail: (() -> ByteArray)? = { ByteArray(20) { 3 } }) =
        FakeImportSource(mp4(brand), name = name, type = type, modified = 1_700_000_000_000, thumbnail = thumbnail, details = details)

    @Test
    fun anM4aFromFilesIsARecordingAsTheAudioTabAddsOne() = vault { v ->
        val src = sound("M4A ", "audio/mp4", "Memo.m4a")
        // At the free limit of videos too: a recording counts against none.
        assertEquals(ImportItemResult.ADDED, ItemPipeline.picked(src, v.itemSink(), now, ItemV2.SOURCE_IMPORT, allowed = { false }))
        val item = v.manifest.items.single()
        assertEquals(ItemV2.MEDIA_AUDIO, item.mediaType)
        assertEquals("audio/mp4", item.mimeType)
        assertEquals("Memo.m4a", item.originalName)
        assertEquals(61_000L, item.durationMs)
        assertEquals(1_700_000_000_000, item.createdAt)
        assertEquals(1_763_600_000_000, item.addedAt)
        assertEquals(ItemV2.SOURCE_IMPORT, item.source)
        assertContentEquals(mp4("M4A "), AppVaults.readAll(v, item))
        assertEquals(0, v.readThumbnail(item.id)?.size ?: 0, "no picture, so no thumbnail")
        assertTrue(src.made.all { m -> m.all { it == 0.toByte() } })
    }

    @Test
    fun aGenericMp4IsSoundOnlyWhenItSaysSoAndHasNoPicture() {
        fun kind(src: FakeImportSource) = vault { v ->
            assertEquals(ImportItemResult.ADDED, ItemPipeline.picked(src, v.itemSink(), now, ItemV2.SOURCE_SHARE_IN))
            v.manifest.items.single().let { it.mediaType to it.mimeType }
        }
        val picture = noPicture.copy(width = 1920, height = 1080)
        assertEquals(ItemV2.MEDIA_AUDIO to "audio/mp4", kind(sound("mp42", "audio/mp4", "WhatsApp Audio.m4a")))
        assertEquals(ItemV2.MEDIA_AUDIO to "audio/mp4", kind(sound("M4A ", "video/mp4", "song.mp4")), "its brand, and no picture")
        assertEquals(ItemV2.MEDIA_AUDIO to "audio/mp4", kind(sound("M4A ", null, "song.m4a", thumbnail = null)), "its brand, though the phone cannot open it")
        // Real videos stay videos, whatever a name or a brand says.
        assertEquals(ItemV2.MEDIA_VIDEO to "video/mp4", kind(sound("isom", "video/mp4", "clip.mp4", picture)))
        assertEquals(ItemV2.MEDIA_VIDEO to "video/mp4", kind(sound("isom", "audio/mp4", "clip.m4a", picture)))
        assertEquals(ItemV2.MEDIA_VIDEO to "video/mp4", kind(sound("M4A ", "audio/mp4", "clip.m4a", picture)))
        // Nothing says sound, or the phone cannot tell: as before.
        assertEquals(ItemV2.MEDIA_VIDEO to "video/mp4", kind(sound("isom", "video/mp4", "clip.mp4")))
        assertEquals(ItemV2.MEDIA_VIDEO to "video/mp4", kind(sound("isom", "audio/mp4", "clip.m4a", thumbnail = null)))
    }

    @Test
    fun anM4aSharedWhileLockedComesInAsARecording() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        assertEquals(ImportItemResult.ADDED, LockedSave.saveOne(sound("M4A ", "audio/mp4", "Memo.m4a"), com.cairnlabs.core.engine.v2.InboxWriterV2(fs), now, { null }, { false }))
        AppVaults.open(fs).use { v ->
            val item = v.items.single()
            assertEquals(ItemV2.MEDIA_AUDIO to "Memo.m4a", item.mediaType to item.originalName)
            assertEquals(61_000L, item.durationMs)
        }
    }
}
