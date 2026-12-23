package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.session.Housekeeping
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Writes of content anywhere but the vault's `tmp/` fail: the locked scanner writes no plaintext file (P23.3). */
private class TmpOnly(private val inner: VaultFileSystem) : VaultFileSystem by inner {
    private fun guard(path: String) {
        if (!path.startsWith("vault/tmp/")) throw AssertionError("a write outside tmp/: $path")
    }

    override fun openWrite(path: String): FileSink = guard(path).let { inner.openWrite(path) }
    override fun writeDurably(path: String, bytes: ByteArray) = guard(path).let { inner.writeDurably(path, bytes) }
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = guard(path).let { inner.overwriteDurably(path, position, bytes) }
    override fun rename(from: String, to: String) = guard(from).let { inner.rename(from, to) }
}

/**
 * P23.3: the locked scanner. Its scan is sealed into the locked inbox (VAULT_FORMAT §14.2) with no key, as a PDF or as
 * photos, and folds in whole at the next unlock; leaving mid-scan wipes the pages and writes nothing; Share sends only
 * the scan just made, from memory, and its copy in `share/` is deleted and swept.
 */
class LockedScanTest {

    private lateinit var disk: MemoryFileSystem
    private val platform = FakeScanPlatform()
    private val ioQueue = ArrayDeque<() -> Unit>()
    private val scanQueue = ArrayDeque<() -> Unit>()
    private val now = 1_795_267_500_000L // 21 Nov 2026, 13:25 UTC
    private val vaultSaves = mutableListOf<ItemV2>()

    /** What the fake share sheet was handed, and its answer. */
    private val shared = mutableListOf<List<ScanOutput>>()
    private val sharedBytes = mutableListOf<List<ByteArray>>()
    private var shareDone: ((String?) -> Unit)? = null

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        // A vault that exists and is locked, as the Scan shortcut finds it.
        disk = MemoryFileSystem().also { AppVaults.create(it).close() }
    }

    private fun model(share: Boolean = true) = ScanModel(
        store = InboxScanStore(InboxWriterV2(TmpOnly(disk))),
        platform = platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { now },
        onSaved = { vaultSaves += it },
        scanWorker = { scanQueue.addLast(it) },
        sharer = if (!share) null else ScanSharer { files, done ->
            shared += files
            sharedBytes += files.map { readAll(it) }
            shareDone = done
        },
    )

    private fun readAll(out: ScanOutput): ByteArray {
        val src = out.source()
        val buf = ByteArray(1 shl 16)
        val all = ArrayList<Byte>()
        while (true) {
            val n = src.read(buf)
            if (n < 0) break
            for (i in 0 until n) all += buf[i]
        }
        return all.toByteArray()
    }

    private fun runWork() {
        while (scanQueue.isNotEmpty() || ioQueue.isNotEmpty()) {
            while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
            while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
        }
    }

    private fun ScanModel.shoot() {
        addJpeg(ByteArray(16) { 7 }) {}
        runWork()
    }

    private fun ScanModel.pagesThenSave(pages: Int, format: ScanFormat = ScanFormat.PDF) {
        repeat(pages) { shoot() }
        review()
        toSave()
        chooseFormat(format)
    }

    private fun inbox() = disk.list("vault/inbox")

    // ---- Sealed, and folded in whole ----

    @Test
    fun aLockedPdfIsSealedIntoTheInboxAndFoldsInWhole() {
        val m = model()
        assertTrue(m.locked)
        m.pagesThenSave(2)
        assertTrue(m.folders.isEmpty(), "nothing of the vault is read: no folders")
        m.rename("Tax bills")
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        val saved = assertNotNull(m.saved)
        assertNull(saved.item, "no item until the next unlock")
        assertEquals("Tax bills.pdf", saved.name)
        assertEquals(2, saved.pages)
        assertNull(m.destination)
        assertTrue(vaultSaves.isEmpty(), "onSaved is for the open vault's items")
        assertTrue(platform.decoded.all { it.wiped }, "the pages are wiped once sealed")
        assertTrue(disk.list("vault/files").isEmpty(), "nothing readable is written while locked")
        assertEquals(2, inbox().size, "its thumbnail placeholder and the item")

        AppVaults.open(disk).use { v ->
            val item = v.manifest.items.single()
            assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
            assertEquals("application/pdf", item.mimeType)
            assertEquals(ItemV2.SOURCE_SCANNER, item.source)
            assertEquals("Tax bills.pdf", item.originalName)
            assertEquals(now, item.createdAt)
            assertContentEquals(FakeScanPlatform.expectedPdf(2), AppVaults.readAll(v, item))
        }
        assertTrue(inbox().isEmpty(), "folded in at the unlock")
    }

    @Test
    fun lockedPhotosFoldInWholeOnePerPageInPageOrder() {
        val m = model()
        m.pagesThenSave(3, ScanFormat.PHOTOS)
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        assertTrue(m.saved!!.photos)
        assertEquals(3, m.saved!!.pages)
        assertTrue(platform.photos.all { p -> p.jpeg.all { it == 0.toByte() } }, "each page's JPEG is wiped once sealed")
        assertEquals(6, inbox().size)

        AppVaults.open(disk).use { v ->
            val items = v.manifest.items.sortedByDescending { it.createdAt }
            assertEquals(3, items.size)
            assertEquals(
                listOf("Scan 21 Nov 2026 13.25 (1 of 3).jpg", "Scan 21 Nov 2026 13.25 (2 of 3).jpg", "Scan 21 Nov 2026 13.25 (3 of 3).jpg"),
                items.map { it.originalName },
                "page 1 is dated first, as in the open vault",
            )
            for ((i, item) in items.withIndex()) {
                assertEquals(ItemV2.MEDIA_PHOTO, item.mediaType)
                assertEquals(ItemV2.SOURCE_SCANNER, item.source)
                assertEquals(1240L, item.width)
                assertEquals(1754L, item.height)
                assertContentEquals("${FakeScanPlatform.PDF_MARKER} page ${i + 1}".encodeToByteArray(), AppVaults.readAll(v, item))
            }
        }
    }

    @Test
    fun aLockedBlackAndWhitePageSavedAsPhotosFoldsInAsAPngNamedSo() {
        val m = model()
        m.shoot()
        m.shoot()
        m.edit(m.session.pages[1].id)
        m.setCleanUp(CleanUp.BLACK_WHITE)
        m.review()
        m.toSave()
        m.chooseFormat(ScanFormat.PHOTOS)
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        assertNull(m.saved!!.item, "no item until the next unlock")
        assertTrue(disk.list("vault/files").isEmpty())

        AppVaults.open(disk).use { v ->
            val items = v.manifest.items.sortedByDescending { it.createdAt }
            assertEquals(
                listOf(
                    Triple("Scan 21 Nov 2026 13.25 (1 of 2).jpg", ScanModel.JPEG_MIME, ItemV2.MEDIA_PHOTO),
                    Triple("Scan 21 Nov 2026 13.25 (2 of 2).png", ScanModel.PNG_MIME, ItemV2.MEDIA_PHOTO),
                ),
                items.map { Triple(it.originalName, it.mimeType, it.mediaType) },
            )
            assertEquals("image/png", items[1].mimeType)
            assertTrue(items.all { it.source == ItemV2.SOURCE_SCANNER })
            assertContentEquals("${FakeScanPlatform.PDF_MARKER} page 2".encodeToByteArray(), AppVaults.readAll(v, items[1]))
        }
        assertTrue(inbox().isEmpty(), "folded in at the unlock")
    }

    @Test
    fun blackOutBoxesAndTheWatermarkWorkInTheLockedScannerAndCombineAndSplitAreNotThere() {
        val m = model()
        m.shoot()
        m.edit(m.session.pages.single().id)
        m.markup()
        assertEquals(ScanStep.MARKUP, m.step)
        val box = MarkBox(0.1f, 0.2f, 0.3f, 0.25f)
        m.setMarks(listOf(PageMark.Hide(box)))
        assertTrue(m.back())
        m.chooseWatermark("Copy for KYC only")
        m.review()
        m.toSave()
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        assertEquals(listOf<PageMark>(PageMark.Hide(box)), platform.lastSpecs.single().marks, "the black-out box reaches the PDF")
        assertEquals("Copy for KYC only", platform.lastWatermark)
        // Combine and split work on a scan in the open vault (ScanToolsModel needs an UnlockedVaultV2, and only the
        // Files tab makes one): the locked scanner has no vault item to offer them on.
        assertTrue(m.locked)
        assertNull(m.saved!!.item)
        assertTrue(m.folders.isEmpty())
        AppVaults.open(disk).use { v ->
            val item = v.manifest.items.single()
            assertEquals("application/pdf", item.mimeType)
            assertContentEquals(FakeScanPlatform.expectedPdf(1), AppVaults.readAll(v, item))
        }
    }

    // ---- Leaving wipes, and writes nothing ----

    @Test
    fun leavingMidScanWipesEveryPageAndWritesNothing() {
        val m = model()
        m.shoot()
        m.shoot()
        m.end()
        assertTrue(platform.decoded.isNotEmpty() && platform.decoded.all { it.wiped })
        assertTrue(platform.thumbnails.all { it.wiped })
        assertEquals(0, m.session.pages.size)
        assertTrue(inbox().isEmpty())
    }

    @Test
    fun leavingWhileItIsBeingSealedWritesNothing() {
        val m = model()
        m.pagesThenSave(2)
        m.save()
        // The PDF is made on the scanner's thread; the session ends before the vault thread seals it.
        while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
        m.end()
        runWork()
        assertTrue(inbox().isEmpty(), "checked once more immediately before the seal")
        assertTrue(platform.decoded.all { it.wiped })
        assertNull(m.saved)
        assertTrue(shared.isEmpty())
    }

    @Test
    fun withNoInboxKeyNothingIsWrittenAndThePagesStay() {
        disk.delete("vault/inbox.pub")
        val m = model()
        m.pagesThenSave(2)
        m.save()
        runWork()
        assertEquals(ScanStep.SAVE, m.step)
        assertNotNull(m.error)
        assertEquals(2, m.session.pages.size, "nothing is lost: the owner can still share them")
        assertTrue(disk.list("vault/inbox").isEmpty())
    }

    // ---- Share ----

    @Test
    fun theSavedPageSharesExactlyWhatWasSealedAndItIsWipedWhenTheScanEnds() {
        val m = model()
        m.pagesThenSave(2)
        m.save()
        runWork()
        assertTrue(m.canShare)
        assertEquals(1, m.keptCount)
        m.share()
        assertTrue(m.sharing)
        assertEquals(listOf("Scan 21 Nov 2026.pdf"), shared.single().map { it.name })
        assertEquals(listOf("application/pdf"), shared.single().map { it.mimeType })
        assertContentEquals(FakeScanPlatform.expectedPdf(2), sharedBytes.single().single())
        shareDone!!(null)
        assertFalse(m.sharing)
        assertNull(m.shareError)
        val kept = shared.single().single()
        assertEquals(FakeScanPlatform.expectedPdf(2).size.toLong(), kept.size, "kept for a second share")
        m.end()
        assertEquals(0L, kept.size, "wiped when the session ends")
    }

    @Test
    fun theSavePageSharesThePagesAsTheyWouldBeSavedWithoutSavingThem() {
        val m = model()
        m.pagesThenSave(2, ScanFormat.PHOTOS)
        assertTrue(m.canShare)
        m.share()
        runWork()
        val files = shared.single()
        assertEquals(listOf("Scan 21 Nov 2026 13.25 (1 of 2).jpg", "Scan 21 Nov 2026 13.25 (2 of 2).jpg"), files.map { it.name })
        assertTrue(inbox().isEmpty(), "sharing saves nothing")
        assertEquals(2, m.session.pages.size, "the pages stay for Save")
        shareDone!!(null)
        assertTrue(files.all { it.size == 0L }, "made for this share, wiped once it has read them")
        assertTrue(platform.photos.all { p -> p.jpeg.all { it == 0.toByte() } })
    }

    @Test
    fun whatAShareIsReadingIsWipedOnlyWhenItIsDoneEvenIfTheScanEndsMeanwhile() {
        val m = model()
        m.pagesThenSave(1)
        m.save()
        runWork()
        m.share()
        val reading = shared.single().single()
        m.end()
        assertTrue(reading.size > 0, "not pulled from under the copy being written")
        shareDone!!(null)
        assertEquals(0L, reading.size)
    }

    @Test
    fun aRefusedShareSaysWhyAndKeepsTheScan() {
        val m = model()
        m.pagesThenSave(1)
        m.save()
        runWork()
        m.share()
        shareDone!!("Unlock your phone to share the scan.")
        assertEquals("Unlock your phone to share the scan.", m.shareError)
        assertEquals(1, m.keptCount, "still there to share again")
    }

    @Test
    fun scanAnotherLetsGoOfWhatWasKept() {
        val m = model()
        m.pagesThenSave(1)
        m.save()
        runWork()
        m.share()
        shareDone!!(null)
        val kept = shared.single().single()
        m.scanAnother()
        assertEquals(0L, kept.size)
        assertFalse(m.canShare)
    }

    @Test
    fun theOpenVaultsScannerHasNoShareAndKeepsNothing() {
        val m = model(share = false)
        m.pagesThenSave(1)
        assertFalse(m.canShare)
        m.save()
        runWork()
        assertFalse(m.canShare)
        assertEquals(0, m.keptCount)
    }

    // ---- The share copy (rule 6) ----

    private fun output(name: String, bytes: ByteArray, mime: String = "application/pdf") =
        ScanOutput(name, mime, WipingByteSink().also { it.write(bytes, 0, bytes.size) })

    @Test
    fun theShareCopyIsWrittenIntoAFolderOfItsOwnInShareAndDeletedAfter() {
        val files = MemoryFileSystem()
        val copies = ScanShareFiles(files) { "0123abcd" }
        val pdf = "%PDF scan".encodeToByteArray()
        val copy = assertNotNull(copies.write(listOf(output("Tax.pdf", pdf), output("Tax.pdf", pdf))))
        assertEquals("share/0123abcd", copy.folder)
        assertEquals(listOf("share/0123abcd/Tax.pdf", "share/0123abcd/Tax (2).pdf"), copy.files.map { it.path })
        assertContentEquals(pdf, files.readBytes("share/0123abcd/Tax.pdf"))
        copies.delete(copy)
        assertFalse(files.exists("share/0123abcd"))
    }

    @Test
    fun aCopyLeftBehindIsSweptAtLaunchAndOnLock() {
        for (sweep in listOf<(Housekeeping) -> Unit>({ it.atLaunch() }, { it.onLock() })) {
            val files = MemoryFileSystem()
            val copy = assertNotNull(ScanShareFiles(files).write(listOf(output("Scan.pdf", ByteArray(10) { 1 }))))
            assertTrue(files.exists(copy.files.single().path))
            sweep(Housekeeping(files, MemoryFileSystem()))
            assertFalse(files.exists(copy.files.single().path), "rule 6: swept with the rest of share/")
        }
    }

    @Test
    fun aCopyThatCannotBeWrittenWholeLeavesNothing() {
        val files = MemoryFileSystem()
        val victim = output("b.pdf", ByteArray(10) { 1 })
        // The scanner ends while the copy is being written: its bytes are wiped under the reader.
        val ending = object : VaultFileSystem by files {
            override fun openWrite(path: String): FileSink {
                val inner = files.openWrite(path)
                return object : FileSink by inner {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (path.endsWith("b.pdf")) victim.wipe()
                        inner.write(bytes, offset, length)
                    }
                }
            }
        }
        assertNull(ScanShareFiles(ending) { "dead" }.write(listOf(output("a.pdf", ByteArray(5) { 2 }), victim)))
        assertFalse(files.exists("share/dead"), "nothing half-written is left")
        assertNull(ScanShareFiles(files).write(emptyList()))
        val full = object : VaultFileSystem by files {
            override fun usableSpace(): Long = 1
        }
        assertNull(ScanShareFiles(full) { "full" }.write(listOf(output("a.pdf", ByteArray(5)))), "no room: nothing")
        assertFalse(files.exists("share/full"))
    }
}
