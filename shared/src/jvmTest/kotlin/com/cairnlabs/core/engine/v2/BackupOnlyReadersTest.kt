package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.edit.PhotoEditModel
import com.cairnlabs.core.edit.PhotoRenderer
import com.cairnlabs.core.files.ExportOutcome
import com.cairnlabs.core.files.FileExportModel
import com.cairnlabs.core.files.TextFileReader
import com.cairnlabs.core.fingerprint.CheckOutcome
import com.cairnlabs.core.fingerprint.FingerprintCheck
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.firstPhotoCandidates
import com.cairnlabs.core.quality.qualityPhotos
import com.cairnlabs.core.scan.ScanPdfImage
import com.cairnlabs.core.scan.ScanPdfTools
import com.cairnlabs.core.scan.ScanPdfWriter
import com.cairnlabs.core.scan.ScanSaver
import com.cairnlabs.core.scan.WipingByteSink
import com.cairnlabs.core.share.OpenInAppModel
import com.cairnlabs.core.share.ShareLauncher
import com.cairnlabs.core.share.ShareModel
import com.cairnlabs.core.share.SharedFile
import com.cairnlabs.core.share.ViewStart
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.viewer.PageState
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.ViewerModel
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HOME = "a@example.com"

/** docs/DESIGN_CLOUD_1.md, part F: what reads an item's file treats one that is only in a backup as that, never as damaged. */
class BackupOnlyReadersTest {

    private val drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val device = SyncDevice("A", SyncDevice.ANDROID, 0, 0)
    private val fs = MemoryFileSystem()
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun attached(): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(drive, setId, now)
    }

    private fun UnlockedVaultV2.add(
        kind: Long = ItemV2.MEDIA_PHOTO,
        mime: String = "image/jpeg",
        bytes: ByteArray = TestVaultsV2.content(2_000, seeds++),
        name: String = "a",
    ): ItemV2 = addItem(
        NewItemV2(kind, mime, createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(bytes), TestVaultsV2.content(300),
    )

    private fun UnlockedVaultV2.sync() {
        ms += 1000
        syncClock = now
        syncWithSet(drive, device, now, place = HOME)
    }

    private fun UnlockedVaultV2.free(vararg items: ItemV2) {
        val ids = items.map { it.id }
        assertEquals(ids.toSet(), freed(drive, HOME, ids, device, now))
        assertTrue(ids.none { hasContainer(it) })
    }

    private fun UnlockedVaultV2.ids() = manifest.items.map { it.id }.toSet()

    /** Nothing of the vault's content changed: the same items, none newly in Recently deleted, [away] still listed. */
    private fun UnlockedVaultV2.assertUnchanged(before: Set<ObjectId>, vararg away: ItemV2) {
        assertEquals(before, ids())
        assertTrue(recentlyDeleted.isEmpty())
        assertEquals(away.mapTo(HashSet()) { it.id }, awayItems())
    }

    // ---- 1: the check ------------------------------------------------------------------------------

    @Test
    fun aCheckNeverCallsAFreedItemDamaged(): Unit = attached().use { v ->
        val item = v.add()
        v.sync()
        assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(v, item))
        v.free(item)
        assertEquals(CheckOutcome.Unreadable, FingerprintCheck.run(v, item))
    }

    // ---- 2: the storage page -----------------------------------------------------------------------

    private fun storage(v: UnlockedVaultV2, duringCheck: () -> Unit = {}) =
        StorageModel(v, fs, { it() }, { it(); duringCheck() }, now = { ms }, bufferSize = 1000)

    @Test
    fun phoneSpaceCountsOnlyTheFilesThatAreHere(): Unit = attached().use { v ->
        val away = v.add()
        val kept = v.add()
        val binned = v.add()
        v.sync()
        val before = assertNotNull(storage(v).also { it.load() }.report)
        v.free(away, binned)
        v.moveToRecentlyDeleted(listOf(binned.id), ms)
        val after = assertNotNull(storage(v).also { it.load() }.report)
        assertEquals(2, after.photos, "it is still an item, and counts for the limits")
        assertEquals(kept.plaintextSize, after.photoBytes)
        assertTrue(after.onDisk < before.onDisk - 2 * away.plaintextSize)
        assertTrue(after.recentlyDeletedBytes < before.recentlyDeletedBytes / 2 + 70_000, "only its preview is left: ${after.recentlyDeletedBytes}")
        assertEquals(1, after.recentlyDeleted)
    }

    @Test
    fun theDuplicateCheckLeavesOutWhatIsAway(): Unit = attached().use { v ->
        val same = TestVaultsV2.content(2_000, 40)
        val (a, b, c) = List(3) { v.add(bytes = same) }
        v.sync()
        v.free(a)
        val m = storage(v)
        m.findDuplicates()
        assertNull(m.message)
        val found = assertNotNull(m.duplicates).map { g -> g.items.map { it.id }.toSet() }
        assertEquals(listOf(setOf(b.id, c.id)), found)
    }

    @Test
    fun anItemThatLeavesDuringTheCheckIsSkippedAndTheCheckGoesOn() {
        // The first of the three leaves (the one the others are compared with), then the last (still to be read).
        for (leaving in listOf(0, 2)) {
            drive.files.clear()
            val disk = MemoryFileSystem()
            val v = TestVaultsV2.create(disk)
            v.use {
                v.syncClock = now
                v.attachToSet(drive, setId, now)
                val same = TestVaultsV2.content(2_000, 40)
                val items = List(3) { v.add(bytes = same) }
                v.sync()
                var left = false
                val m = storage(v) { if (!left) { left = true; v.free(items[leaving]) } }
                m.findDuplicates()
                assertNull(m.message, "leaving $leaving")
                assertEquals(
                    listOf((items - items[leaving]).map { it.id }.toSet()),
                    assertNotNull(m.duplicates).map { g -> g.items.map { it.id }.toSet() }, "leaving $leaving",
                )
            }
        }
    }

    // ---- 3 and 4: previews and the sample photo ----------------------------------------------------

    @Test
    fun noPreviewIsTriedForAnItemThatIsAway(): Unit = attached().use { v ->
        val away = v.add()
        val here = v.add()
        v.sync()
        v.free(away)
        // Both lost their preview since: an empty one stands in its place.
        v.setThumbnail(away.id, null)
        v.setThumbnail(here.id, null)
        val tried = mutableListOf<ObjectId>()
        val none = HashSet<ObjectId>()
        val source = object : ThumbnailSource<Unit> {
            override fun lease(id: ObjectId) = null
            override fun clear() = Unit
            override fun close() = Unit
        }
        GalleryModel(v, source, { it() }, { it() }, { _, item -> tried += item.id; false }, none, now = now).start()
        assertEquals(listOf(here.id), tried)
        assertEquals(setOf(here.id), none, "the one that is away is tried once it is back")
    }

    @Test
    fun aPhotoThatIsAwayIsNeverTheSample(): Unit = attached().use { v ->
        val big = v.add(bytes = TestVaultsV2.content(9_000, 7))
        val small = v.add()
        v.sync()
        assertEquals(big.id, firstPhotoCandidates(qualityPhotos(v)).first().id)
        v.free(big)
        assertEquals(listOf(small.id), qualityPhotos(v).map { it.id })
    }

    // ---- 5: what copies an item out ----------------------------------------------------------------

    private object NoLauncher : ShareLauncher {
        override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean = error("nothing to share")
        override fun view(file: SharedFile, onReturned: () -> Unit): ViewStart = error("nothing to open")
        override fun revokeAll() = Unit
    }

    private fun sharedFiles(): List<String> = fs.list("share").flatMap { folder -> fs.list("share/$folder") }

    @Test
    fun sharingAndOpeningAFreedItemFailCleanly(): Unit = attached().use { v ->
        val file = v.add(ItemV2.MEDIA_FILE, "application/zip", name = "a.zip")
        val photo = v.add()
        v.sync()
        v.free(file, photo)
        val before = v.ids()
        // As it is stored, and as a smaller copy, which the platform makes by opening the item.
        val share = ShareModel(
            v, fs, { it() }, { it() }, NoLauncher, { _, _, _ -> error("not asked") }, holdIdle = { {} },
            transform = { vault, item, _, _ -> vault.openItem(item.id).use { } },
        )
        for ((item, options) in listOf(file to com.cairnlabs.core.share.ShareOptions(), photo to com.cairnlabs.core.share.ShareOptions(rotation = 90))) {
            assertTrue(share.start(listOf(item), options))
            assertEquals(listOf("it could not be read"), share.summary?.notShared?.map { it.reason })
            assertEquals(emptyList(), sharedFiles())
        }
        val open = OpenInAppModel(v, fs, NoLauncher, { it() }, { it() }, holdIdle = { {} }, newFolderName = { "f1" })
        open.open(file)
        assertEquals("it could not be read", open.failure)
        assertEquals(emptyList(), sharedFiles())
        var written = 0
        var outcome: ExportOutcome? = null
        FileExportModel(v, { ByteSink { _, _, length -> written += length } }, { it() }, { it() }, holdIdle = { {} })
            .export(file) { outcome = it }
        assertEquals(ExportOutcome.FAILED, outcome)
        assertEquals(0, written)
        v.assertUnchanged(before, file, photo)
    }

    // ---- 6: nothing is replaced --------------------------------------------------------------------

    private fun UnlockedVaultV2.scan(tag: Int): ItemV2 {
        val bytes = ArrayList<Byte>()
        ScanPdfWriter({ b, off, len -> for (i in off until off + len) bytes += b[i] }, 2).apply {
            begin()
            repeat(2) { addPage(ScanPdfImage(ScanPdfImage.Kind.JPEG_RGB, 100 + tag, 200, byteArrayOf(-1, -40, tag.toByte(), -1, -39)), 595, 842) }
            finish()
        }
        val sink = WipingByteSink()
        sink.write(bytes.toByteArray(), 0, bytes.size)
        return ScanSaver.save(this, sink, 2, "Scan $tag.pdf", ms).also { sink.wipe() }
    }

    @Test
    fun combineAndSplitChangeNothingWhenASourceIsAway(): Unit = attached().use { v ->
        val away = v.scan(1)
        val here = v.scan(2)
        v.sync()
        v.free(away)
        val before = v.ids()
        for ((first, second) in listOf(away to here, here to away)) {
            assertEquals(ScanPdfTools.Outcome.FAILED, ScanPdfTools.combine(v, first, second, ms).outcome)
            v.assertUnchanged(before, away)
        }
        assertEquals(ScanPdfTools.Outcome.FAILED, ScanPdfTools.split(v, away, setOf(1), ms).outcome)
        assertNull(ScanPdfTools.pageCount(v, away))
        v.assertUnchanged(before, away)
    }

    @Test
    fun replacingAPhotoThatIsAwayChangesNothing(): Unit = attached().use { v ->
        val photo = v.add()
        v.sync()
        v.free(photo)
        val before = v.ids()
        val renderer = object : PhotoRenderer {
            override fun render(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, rotation: Int, covers: List<com.cairnlabs.core.edit.Cover>): EditedPhoto =
                vault.openItem(item.id).use { EditedPhoto(TestVaultsV2.content(100), null, 10, 10) }
        }
        var saved = false
        val edit = PhotoEditModel(v, photo, 4f, 3f, renderer, { it() }, { it() }, now, onSaved = { saved = true })
        edit.rotateRight()
        edit.save(replace = true)
        assertFalse(saved)
        assertFalse(edit.replaced)
        assertNotNull(edit.error)
        v.assertUnchanged(before, photo)
    }

    // ---- 7: the readers ----------------------------------------------------------------------------

    @Test
    fun theViewersGetTheTypedAnswerOrTheirOwnError(): Unit = attached().use { v ->
        val text = v.add(ItemV2.MEDIA_FILE, "text/plain", "hello".encodeToByteArray(), "a.txt")
        val photo = v.add()
        v.sync()
        v.free(text, photo)
        assertFailsWith<ItemOnlyInBackupException> { TextFileReader.read(v, text) }
        var loads = 0
        val viewer = ViewerModel<Unit>(
            { listOf(photo) }, 0,
            { item -> loads++; v.openItem(item.id).use { PhotoResult.TooLarge } },
            { it() }, { it() },
        )
        viewer.show(0)
        assertEquals(PageState.Failed, viewer.state(photo))
        assertEquals(1, loads)
    }

    // ---- 8 and 10: what stays with a freed item ----------------------------------------------------

    @Test
    fun favouriteAlbumAndCoverStayAfterFreeing(): Unit = attached().use { v ->
        val item = v.add()
        v.setFavourite(item.id, true)
        val album = v.createAlbum("Trip", ms).id
        v.addToAlbum(album, listOf(item.id))
        v.setAlbumCover(album, item.id)
        v.sync()
        v.free(item)
        v.sync()
        val kept = v.manifest.items.single()
        assertTrue(kept.favourite)
        assertEquals(listOf(album), kept.albumIds)
        assertEquals(item.id, v.manifest.albums.single().coverItemId)
    }

    @Test
    fun aFavouriteRestoredFromDriveOnANewPhoneIsStillOne() = attached().use { a ->
        val starred = a.add()
        val plain = a.add()
        a.setFavourite(starred.id, true)
        a.sync()
        TestVaultsV2.phrase().use { p ->
            assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                VaultStoreV2(MemoryFileSystem()).joinFromSet(
                    drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS,
                    SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                ).first
            }
        }.use { b ->
            assertEquals(mapOf(starred.id to true, plain.id to false), b.manifest.items.associate { it.id to it.favourite })
            assertContentEquals(TestVaultsV2.readAll(a, starred), TestVaultsV2.readAll(b, starred))
        }
    }
}
