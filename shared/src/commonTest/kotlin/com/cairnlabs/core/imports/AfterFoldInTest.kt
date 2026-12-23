package com.cairnlabs.core.imports

import com.cairnlabs.core.camera.InboxSavers
import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.PhotoFacts
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.FoldedFacts
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryArrange
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.media.MediaDetails
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P17.3 fix round (review I2, I3): the app's pass right after an unlock's fold-in gives what was shared while locked
 * its added date, "Location removed" and a PDF's page count, in one index commit, with no spec or vector change.
 */
class AfterFoldInTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val sharedAt = 1_763_700_000_000
    private val unlockedAt = 1_763_800_000_000
    private val photo2019 = MediaDetails(width = 4000, height = 3000, durationMs = 0, createdAt = 1_560_000_000_000)

    private fun lockedVault(): MemoryFileSystem = MemoryFileSystem().also { fs ->
        AppVaults.create(fs).use { v ->
            // Something already in the vault, added before the share.
            v.addItem(AppVaults.photo(addedAt = 1_763_000_000_000), AppVaults.source(AppVaults.content(100)), null)
        }
    }

    private fun share(fs: MemoryFileSystem, src: ImportSource) =
        assertEquals(ImportItemResult.ADDED, LockedSave.saveOne(src, InboxWriterV2(fs), { sharedAt }, { null }, { false }))

    @Test
    fun a2019PhotoSharedWhileLockedLandsInRecentlyAddedAndSaysLocationRemoved() {
        val fs = lockedVault()
        share(fs, FakeImportSource(PhoneCameraFixtures.jpegWithGps(), details = photo2019))
        AppVaults.open(fs).use { v ->
            val folded = v.manifest.items.single { it.source == ItemV2.SOURCE_SHARE_IN }
            assertEquals(1_560_000_000_000, folded.addedAt, "the fold-in alone: added_at = created_at")
            assertFalse(folded.modifiedOnImport)
            val generation = v.manifest.generation

            assertTrue(AfterFoldIn.run(v, unlockedAt) { _, _ -> 0 })
            assertEquals(generation + 1, v.manifest.generation, "one index commit")
            val item = v.manifest.items.single { it.id == folded.id }
            assertEquals(unlockedAt, item.addedAt, "added when it came into the vault")
            assertEquals(1_560_000_000_000, item.createdAt, "taken in 2019, as before")
            assertFalse(item.modifiedOnImport, "P21.21: nothing removed")
            assertTrue(com.cairnlabs.core.ui.detailsText(item).contains("Stored exactly as imported"))
            val recent = GalleryArrange.arrange(v.manifest.items, null, GallerySort.ADDED_NEWEST, GalleryFilter(), offsetMs = { 0 })
            assertEquals(item.id, recent.first().id, "first in Recently added")
            assertFalse(AfterFoldIn.run(v, unlockedAt + 1) { _, _ -> 0 }, "once per unlock: the ids are handed over once")
        }
        AppVaults.open(fs).use { v ->
            assertEquals(unlockedAt, v.manifest.items.single { it.source == ItemV2.SOURCE_SHARE_IN }.addedAt, "kept after a lock")
        }
    }

    @Test
    fun aPdfGetsItsPageCountAndAGifIsNotSaidToBeCleaned() {
        val fs = lockedVault()
        share(fs, FakeImportSource("%PDF-1.7 lease".encodeToByteArray(), name = "Lease.pdf", pages = 4))
        share(fs, FakeImportSource("%PDF-1.7 broken".encodeToByteArray(), name = "Broken.pdf"))
        share(fs, FakeImportSource("GIF89a....".encodeToByteArray(), details = photo2019))
        AppVaults.open(fs).use { v ->
            val asked = mutableListOf<String>()
            AfterFoldIn.run(v, unlockedAt) { _, item -> asked += item.originalName; if (item.originalName == "Lease.pdf") 4 else error("cannot read") }
            val byName = v.manifest.items.filter { it.source == ItemV2.SOURCE_SHARE_IN }.associateBy { it.originalName.ifEmpty { it.mimeType } }
            assertEquals(4L, byName.getValue("Lease.pdf").pageCount)
            assertEquals(0L, byName.getValue("Broken.pdf").pageCount, "one that cannot be read stays 0")
            assertEquals(setOf("Lease.pdf", "Broken.pdf"), asked.toSet())
            assertFalse(byName.getValue("Lease.pdf").modifiedOnImport, "a file is never cleaned")
            assertFalse(byName.getValue("image/gif").modifiedOnImport, "a GIF has no location to remove (P6.2b)")
            assertTrue(byName.values.all { it.addedAt == unlockedAt })
        }
    }

    @Test
    fun theLockedCamerasCapturesAndEverythingElseAreLeftAsTheyAre() {
        val fs = lockedVault()
        InboxSavers({ PhotoFacts(null, 10, 10) }, MemoryFileSystem(), { null }, now = { sharedAt })
            .savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps())
        AppVaults.open(fs).use { v ->
            val before = v.manifest.items.map { Triple(it.id, it.addedAt, it.modifiedOnImport) }
            val generation = v.manifest.generation
            assertFalse(AfterFoldIn.run(v, unlockedAt) { _, _ -> 0 }, "nothing shared: nothing to set")
            assertEquals(generation, v.manifest.generation, "no commit")
            assertEquals(before, v.manifest.items.map { Triple(it.id, it.addedAt, it.modifiedOnImport) })
        }
    }

    @Test
    fun setFoldedFactsSkipsAnItemDeletedSinceAndCommitsNothingWhenNothingChanges() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { v ->
            val item = v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(10)), null)
            val generation = v.manifest.generation
            v.setFoldedFacts(mapOf(item.id to FoldedFacts(addedAt = item.addedAt), com.cairnlabs.core.format.ObjectId.random(VaultCrypto::randomBytes) to FoldedFacts(addedAt = 5)))
            assertEquals(generation, v.manifest.generation)
            v.setFoldedFacts(mapOf(item.id to FoldedFacts(modifiedOnImport = true, pageCount = 2)))
            val after = v.manifest.items.single()
            assertTrue(after.modifiedOnImport)
            assertEquals(2L, after.pageCount)
            assertEquals(item.addedAt, after.addedAt, "a null keeps the field")
        }
    }

    @Test
    fun eachImportPathRecordsItsSource() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val now = { 1L }
            ItemPipeline.pickedMedia(FakeImportSource(PhoneCameraFixtures.jpegWithGps()), v.itemSink(), now)
            ItemPipeline.picked(FakeImportSource(PhoneCameraFixtures.jpegWithGps()), v.itemSink(), now, ItemV2.SOURCE_IMPORT)
            ItemPipeline.picked(FakeImportSource(PhoneCameraFixtures.jpegWithGps()), v.itemSink(), now, ItemV2.SOURCE_SHARE_IN)
            ItemPipeline.picked(FakeImportSource("%PDF-1.4".encodeToByteArray(), name = "a.pdf"), v.itemSink(), now, ItemV2.SOURCE_SHARE_IN)
            assertEquals(listOf(3L, 3L, 4L, 4L), v.manifest.items.map { it.source })
        }
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val writer = InboxWriterV2(fs)
        ItemPipeline.sharedLocked(FakeImportSource(PhoneCameraFixtures.jpegWithGps()), writer.itemSink(), { 1L })
        ItemPipeline.sharedLocked(FakeImportSource("%PDF-1.4".encodeToByteArray(), name = "a.pdf"), writer.itemSink(), { 1L })
        AppVaults.open(fs).use { v -> assertEquals(listOf(4L, 4L), v.manifest.items.map { it.source }) }
    }

    /** P23.3: a PDF the locked scanner sealed gets its page count at the unlock; its dates are left, as the camera's. */
    @Test
    fun aLockedScansPdfGetsItsPageCountAndKeepsItsDates() {
        val fs = lockedVault()
        val pdf = "%PDF-1.4 scan".encodeToByteArray()
        com.cairnlabs.core.scan.InboxScanStore(InboxWriterV2(fs)).savePdf(
            com.cairnlabs.core.scan.WipingByteSink().also { it.write(pdf, 0, pdf.size) }, 3, "Bills.pdf", sharedAt,
        )
        AppVaults.open(fs).use { v ->
            assertTrue(AfterFoldIn.run(v, unlockedAt) { _, item -> if (item.originalName == "Bills.pdf") 3 else 0 })
            val item = v.manifest.items.single { it.originalName == "Bills.pdf" }
            assertEquals(ItemV2.SOURCE_SCANNER, item.source)
            assertEquals(3L, item.pageCount)
            assertEquals(sharedAt, item.createdAt)
            assertEquals(sharedAt, item.addedAt, "not moved to the unlock")
        }
    }
}
