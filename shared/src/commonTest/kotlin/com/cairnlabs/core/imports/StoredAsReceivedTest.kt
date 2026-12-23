package com.cairnlabs.core.imports

import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * P21.21 (Owner 2026-11-29): "what we store is what we receive from phone". Every import stores the bytes it was
 * given, MKV and WebM included, and the two dropped switches still read from an old settings file.
 */
class StoredAsReceivedTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val now = { 1_763_600_000_000 }

    private fun <T> vault(block: (UnlockedVaultV2) -> T): T = AppVaults.create(MemoryFileSystem()).use(block)

    /** An EBML header as mkvmerge writes it, DocType [docType], then filler. */
    private fun ebml(docType: String): ByteArray {
        val head = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0xA3.toByte(),
            0x42, 0x86.toByte(), 0x81.toByte(), 0x01, 0x42, 0xF7.toByte(), 0x81.toByte(), 0x01,
            0x42, 0xF2.toByte(), 0x81.toByte(), 0x04, 0x42, 0xF3.toByte(), 0x81.toByte(), 0x08,
            0x42, 0x82.toByte(), (0x80 or docType.length).toByte(),
        )
        return head + docType.encodeToByteArray() + ByteArray(4000) { 7 }
    }

    @Test
    fun mkvAndWebmAreVideos() {
        assertEquals(MediaSniffer.Guess(ItemV2.MEDIA_VIDEO, "video/x-matroska"), MediaSniffer.sniff(ebml("matroska").copyOf(32)))
        assertEquals(MediaSniffer.Guess(ItemV2.MEDIA_VIDEO, "video/webm"), MediaSniffer.sniff(ebml("webm").copyOf(32)))
        assertEquals(ItemV2.MEDIA_VIDEO, MediaSniffer.sniff(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())).mediaType)
    }

    @Test
    fun aPhotoWithLocationIsStoredByteForByte() = vault { v ->
        val jpeg = PhoneCameraFixtures.jpegWithGps()
        assertEquals(ImportItemResult.ADDED, ItemPipeline.pickedMedia(FakeImportSource(jpeg.copyOf()), v.itemSink(), now))
        val item = v.manifest.items.single()
        assertFalse(item.modifiedOnImport)
        assertContentEquals(jpeg, AppVaults.readAll(v, item))
    }

    @Test
    fun aHeicFromFilesIsStoredByteForByte() = vault { v ->
        val heic = PhoneCameraFixtures.heicWithGps()
        assertEquals(ImportItemResult.ADDED, ItemPipeline.picked(FakeImportSource(heic.copyOf()), v.itemSink(), now, ItemV2.SOURCE_IMPORT))
        val item = v.manifest.items.single()
        assertFalse(item.modifiedOnImport)
        assertContentEquals(heic, AppVaults.readAll(v, item))
    }

    @Test
    fun anMkvIsAddedAsAVideoAsItIs() = vault { v ->
        val mkv = ebml("matroska")
        assertEquals(ImportItemResult.ADDED, ItemPipeline.pickedMedia(FakeImportSource(mkv.copyOf()), v.itemSink(), now))
        val item = v.manifest.items.single()
        assertEquals("video/x-matroska", item.mimeType)
        assertContentEquals(mkv, AppVaults.readAll(v, item))
    }

    @Test
    fun aWebmPickedInFilesGoesToTheLibrary() = vault { v ->
        assertEquals(ImportItemResult.ADDED, ItemPipeline.picked(FakeImportSource(ebml("webm"), name = "clip.webm"), v.itemSink(), now, ItemV2.SOURCE_IMPORT))
        assertEquals(ItemV2.MEDIA_VIDEO, v.manifest.items.single().mediaType)
    }

    @Test
    fun aLockedShareIsStoredAsItIsAndNeverMarkedCleaned() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val jpeg = PhoneCameraFixtures.jpegWithGps()
        assertEquals(ImportItemResult.ADDED, LockedSave.saveOne(FakeImportSource(jpeg.copyOf()), InboxWriterV2(fs), { 1L }, { null }, { false }))
        AppVaults.open(fs).use { v ->
            AfterFoldIn.run(v, 2L) { _, _ -> 0 }
            val item = v.manifest.items.single { it.source == ItemV2.SOURCE_SHARE_IN }
            assertFalse(item.modifiedOnImport)
            assertContentEquals(jpeg, AppVaults.readAll(v, item))
        }
    }

    /** P21.23: the file's own name is kept, so Save to device and search use it. */
    @Test
    fun aPhotoOrVideoKeepsItsOwnName() = vault { v ->
        ItemPipeline.pickedMedia(FakeImportSource(ebml("matroska"), name = "Holiday 2024.mkv"), v.itemSink(), now)
        ItemPipeline.picked(FakeImportSource(PhoneCameraFixtures.jpegWithGps(), name = "IMG_0042.jpg"), v.itemSink(), now, ItemV2.SOURCE_IMPORT)
        ItemPipeline.pickedMedia(FakeImportSource(PhoneCameraFixtures.jpegWithGps(), name = "  "), v.itemSink(), now)
        assertEquals(setOf("Holiday 2024.mkv", "IMG_0042.jpg", ""), v.manifest.items.map { it.originalName }.toSet())
    }

    @Test
    fun anOldSettingsFileWithEitherDroppedBitStillReadsAndIsWrittenWithout() {
        val clean = AppSettingsStore.encode(AppSettings(autoWipe = true, idleMinutes = 5))
        for ((at, bit) in listOf(5 to 8, 6 to 2)) {
            val old = clean.copyOf().also {
                it[at] = (it[at].toInt() or bit).toByte()
                val crc = com.cairnlabs.core.io.Crc32.of(it, 0, 12)
                for (i in 0 until 4) it[12 + i] = (crc ushr (8 * i)).toByte()
            }
            assertEquals(AppSettings(autoWipe = true, idleMinutes = 5), AppSettingsStore.decode(old), "byte $at bit $bit is not damage")
        }
        assertEquals(0, clean[5].toInt() and 8)
        assertEquals(0, clean[6].toInt() and 2)
    }
}
