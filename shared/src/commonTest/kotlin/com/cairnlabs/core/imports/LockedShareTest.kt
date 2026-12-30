package com.cairnlabs.core.imports

import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.PhoneCameraFixtures.find
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.NoVaultReads
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P17.3: saving another app's share into the vault while it is locked, through the same pipeline as an open
 * vault's import ([ItemPipeline]) into the locked inbox (spec §14.2), folded in at the next unlock (§14.4).
 */
class LockedShareTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val now = { 1_763_700_000_000 }

    private fun lockedVault(): MemoryFileSystem = MemoryFileSystem().also { AppVaults.create(it).close() }

    /** The locked path as the host wires it: the file import's pipeline into the inbox, `source` 4. */
    private fun saveLocked(writer: InboxWriterV2, src: ImportSource, free: () -> Long? = { null }, stop: () -> Boolean = { false }): ImportItemResult =
        LockedSave.saveOne(src, writer, now, free, stop)

    private class Run {
        val incoming = IncomingShare()
        var left = 0
        val tasks = ArrayDeque<() -> Unit>()

        /** Runs what the worker was given (the test is the worker and the main thread). */
        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeFirst()()
        }
    }

    private fun model(run: Run, saveOne: (Any) -> ImportItemResult) =
        LockedShareModel(run.incoming, saveOne, worker = { run.tasks += it }, main = { it() }, leave = { run.left++ })

    @Test
    fun theSamePhotoSavedOpenOrLockedFoldsInWithTheSameFactsAndTheSameStrippedBytes() {
        val fs = MemoryFileSystem()
        val jpeg = PhoneCameraFixtures.jpegWithGps()
        AppVaults.create(fs).use { v ->
            assertEquals(ImportItemResult.ADDED, ItemPipeline.addAny(FakeImportSource(jpeg, name = "a.jpg"), v.itemSink(), now, ItemV2.SOURCE_SHARE_IN, mediaSource = ItemV2.SOURCE_SHARE_IN))
        }
        val lockedSrc = FakeImportSource(jpeg, name = "a.jpg")
        assertEquals(ImportItemResult.ADDED, saveLocked(InboxWriterV2(fs), lockedSrc))
        assertTrue(lockedSrc.made.single().all { it == 0.toByte() }, "the thumbnail is wiped after sealing")
        assertTrue(fs.list("vault/files").size == 1, "the locked save wrote nothing readable beside the open one")

        AppVaults.open(fs).use { v ->
            val (open, locked) = v.manifest.items.also { assertEquals(2, it.size) }
            for (field in listOf<(ItemV2) -> Any>({ it.mediaType }, { it.mimeType }, { it.width }, { it.height }, { it.durationMs }, { it.createdAt }, { it.source }, { it.originalName }, { it.plaintextSize })) {
                assertEquals(field(open), field(locked))
            }
            assertEquals(ItemV2.SOURCE_SHARE_IN, locked.source)
            assertEquals(1_600_000_000_000, locked.createdAt, "the photo's own date")
            val a = AppVaults.readAll(v, open)
            val b = AppVaults.readAll(v, locked)
            assertContentEquals(a, b, "the same bytes: the same stripping, one code path")
            assertTrue(b.find(PhoneCameraFixtures.latitude) >= 0, "P21.21: as received")
            assertContentEquals(open.captureSha256, locked.captureSha256)
            assertContentEquals(v.readThumbnail(open.id), v.readThumbnail(locked.id))
            // What kind 2 cannot carry (no format change): its added_at is its created_at, and modified_on_import is not kept.
            assertEquals(locked.createdAt, locked.addedAt)
            assertFalse(open.modifiedOnImport)
            assertFalse(locked.modifiedOnImport)
        }
    }

    @Test
    fun aDocumentSavedLockedIsDatedWhenSavedAndKeepsItsName() {
        val fs = lockedVault()
        val pdf = "%PDF-1.7 a lease".encodeToByteArray()
        val long = "é".repeat(200) + ".pdf"
        val leaseSrc = FakeImportSource(pdf, name = "Lease.pdf", modified = 1_500_000_000_000, pages = 4)
        assertEquals(ImportItemResult.ADDED, saveLocked(InboxWriterV2(fs), leaseSrc))
        assertEquals(0, leaseSrc.pdfReads, "review M6: no PdfRenderer on an untrusted file while locked")
        assertEquals(ImportItemResult.ADDED, saveLocked(InboxWriterV2(fs), FakeImportSource(pdf, name = long)))
        assertTrue(fs.list("vault/inbox").none { it.endsWith(".tmp") })
        AppVaults.open(fs).use { v ->
            val lease = v.manifest.items.single { it.originalName == "Lease.pdf" }
            val cut = v.manifest.items.single { it !== lease }
            assertEquals(ItemV2.MEDIA_FILE, lease.mediaType)
            assertEquals("application/pdf", lease.mimeType)
            assertEquals("Lease.pdf", lease.originalName)
            assertEquals(ItemV2.SOURCE_SHARE_IN, lease.source)
            assertEquals(1_763_700_000_000, lease.addedAt, "Files lists by added_at: when it was saved")
            assertContentEquals(pdf, AppVaults.readAll(v, lease))
            assertEquals(0L, lease.pageCount, "kind 2 has no page count (the pass after the unlock reads it)")
            assertTrue(cut.originalName.encodeToByteArray().size <= 255, "cut to what kind 2 holds")
            assertEquals("é".repeat(125) + ".pdf", cut.originalName, "review M5: the extension is kept")
        }
    }

    @Test
    fun nothingLockedSideReadsTheIndexTheStateFilesOrThumbs() {
        val fs = lockedVault()
        val guarded = NoVaultReads(fs)
        val writer = InboxWriterV2(guarded)
        assertTrue(writer.available())
        val run = Run()
        val model = model(run) { saveLocked(writer, it as ImportSource) }
        run.incoming.arrived(listOf(FakeImportSource(PhoneCameraFixtures.jpegWithGps()), FakeImportSource(PhoneCameraFixtures.heicWithGps()), FakeImportSource("%PDF-1.4".encodeToByteArray(), name = "x.pdf")))
        model.arrived(writer.available())
        model.save()
        run.drain()
        assertEquals(3, model.saved)
        assertTrue(guarded.touched.isEmpty(), "${guarded.touched}")
        assertFails { AppVaults.open(guarded).close() }
        assertTrue(guarded.touched.isNotEmpty(), "the guard itself works")
        AppVaults.open(fs).use { v -> assertEquals(3, v.manifest.items.size) }
    }

    @Test
    fun aShareNeverSavesWithoutTheOwnersTapAndCancelWritesNothing() {
        val fs = lockedVault()
        val run = Run()
        var calls = 0
        val model = model(run) { calls++; saveLocked(InboxWriterV2(fs), it as ImportSource) }
        run.incoming.arrived(listOf(FakeImportSource(PhoneCameraFixtures.jpegWithGps())))
        model.arrived(inboxReady = true)
        run.drain()
        assertTrue(model.asking && model.shown)
        assertEquals(0, calls, "W-19: a share alone saves nothing")
        model.cancel()
        run.drain()
        assertEquals(0, calls)
        assertFalse(model.shown)
        assertFalse(run.incoming.waiting, "the items are forgotten")
        assertEquals(1, run.left, "back to the app that shared")
        assertTrue(fs.list("vault/inbox").isEmpty() && fs.list("vault/tmp").isEmpty())
        model.save()
        run.drain()
        assertEquals(0, calls, "Save after Cancel does nothing")
    }

    @Test
    fun unlockFirstLeavesTheItemsWaitingForTheUnlockAsP92Did() {
        val run = Run()
        var calls = 0
        val model = model(run) { calls++; ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a", "b"))
        model.arrived(inboxReady = true)
        model.unlockFirst()
        assertFalse(model.shown, "the unlock screen shows")
        assertTrue(run.incoming.waiting)
        assertEquals("Unlock to save 2 items into the vault.", IncomingShare.unlockNote(run.incoming.items.size))
        assertEquals(0, calls)
        assertEquals(0, run.left)
        // A new share asks again.
        run.incoming.arrived(listOf("c"))
        model.arrived(inboxReady = true)
        assertTrue(model.asking)
    }

    @Test
    fun withNoInboxTheShareWaitsForTheUnlock() {
        val fs = lockedVault()
        fs.delete("vault/inbox.pub")
        val run = Run()
        val model = model(run) { ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a"))
        model.arrived(InboxWriterV2(fs).available())
        assertFalse(model.shown)
        assertTrue(run.incoming.waiting)
    }

    @Test
    fun theSummarySaysWhatWasSavedAndWhatWasNotThenDoneGoesBack() {
        val run = Run()
        val results = ArrayDeque(listOf(ImportItemResult.ADDED, ImportItemResult.FAILED, ImportItemResult.LOCATION_NOT_REMOVED, ImportItemResult.ADDED))
        val model = model(run) { if (it == "boom") throw IllegalStateException("unreadable") else results.removeFirst() }
        run.incoming.arrived(listOf("a", "b", "c", "d", "boom"))
        model.arrived(true)
        model.save()
        assertTrue(model.running)
        assertEquals("Saving 1 of 5", LockedShareModel.progress(model.processed, model.total))
        run.drain()
        assertTrue(model.finished)
        assertEquals("Saved 2 items. Unlock to see them. 2 could not be saved. 1 was not saved: its location could not be removed.", model.summary())
        model.done()
        assertFalse(model.shown)
        assertEquals(1, run.left)
        assertEquals("Saved 1 item. Unlock to see it.", LockedShareModel.summaryOf(1, 0, 0, 0, false))
        assertEquals("Nothing was saved. 1 could not be saved.", LockedShareModel.summaryOf(0, 1, 0, 0, false))
    }

    @Test
    fun stopKeepsWhatWasSavedAndALostInboxStopsTheRest() {
        val run = Run()
        lateinit var model: LockedShareModel
        model = model(run) { if (it == "a") model.stop(); ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a", "b", "c"))
        model.arrived(true)
        model.save()
        run.drain()
        assertEquals(1, model.saved)
        assertTrue(model.stopped)
        assertEquals("Saved 1 item. Unlock to see it. Stopped.", model.summary())
        model.done()

        val fs = lockedVault()
        val gone = model(run) { handle ->
            if (handle == "b") fs.delete("vault/inbox.pub")
            saveLocked(InboxWriterV2(fs), FakeImportSource("%PDF-1.4".encodeToByteArray(), name = "$handle.pdf"))
        }
        run.incoming.arrived(listOf("a", "b", "c"))
        gone.arrived(true)
        gone.save()
        run.drain()
        assertEquals(1, gone.saved)
        assertEquals(2, gone.notTried)
        assertEquals("Saved 1 item. Unlock to see it. 2 were not saved: unlock the vault once, then share them again.", gone.summary())
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun aShareDuringASaveIsAskedAboutAfterDoneAndLeavingTheAppEndsOnlyTheQuestion() {
        val run = Run()
        val model = model(run) { ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a"))
        model.arrived(true)
        model.save()
        run.incoming.arrived(listOf("b", "c"))
        model.arrived(true)
        run.drain()
        model.done()
        assertTrue(model.asking, "the second share's question")
        assertEquals(0, run.left)
        assertEquals(2, run.incoming.items.size)

        model.onBackground()
        run.incoming.drop() // as the host's background listener does
        assertFalse(model.shown)
        run.incoming.arrived(listOf("d"))
        model.arrived(true)
        model.save()
        model.onBackground()
        run.drain()
        assertTrue(model.saved == 1, "a save goes on after the app leaves the screen")
        assertTrue(model.finished, "its summary waits for the owner's return")
        val before = run.left
        model.done()
        assertEquals(before, run.left, "Done then stays in the app, opened again from elsewhere")
        assertFalse(model.shown)
    }

    /** A kill part-way through the second item's blob: the process stops, nothing more happens to the disk. */
    private class KilledMidBlob(private val inner: VaultFileSystem) : VaultFileSystem by inner {
        var blobs = 0
        var dead = false

        private fun alive() {
            if (dead) throw IllegalStateException("killed")
        }

        override fun openWrite(path: String): FileSink {
            alive()
            val sink = inner.openWrite(path)
            if (!path.endsWith(".blob") || ++blobs != 2) return sink
            return object : FileSink by sink {
                var written = 0L

                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    alive()
                    if (written > 0) {
                        dead = true
                        throw IllegalStateException("killed")
                    }
                    written += length
                    sink.write(bytes, offset, length)
                }
            }
        }

        override fun delete(path: String) = alive().let { inner.delete(path) }
        override fun rename(from: String, to: String) = alive().let { inner.rename(from, to) }
        override fun writeDurably(path: String, bytes: ByteArray) = alive().let { inner.writeDurably(path, bytes) }
    }

    @Test
    fun aKillMidSaveLeavesOnlyWholeCaptures() {
        val fs = lockedVault()
        val killed = KilledMidBlob(fs)
        val big = PhoneCameraFixtures.jpegWithGps()
        val run = Run()
        val model = model(run) { saveLocked(InboxWriterV2(killed), it as ImportSource) }
        run.incoming.arrived(listOf(FakeImportSource(big), FakeImportSource(big), FakeImportSource(big)))
        model.arrived(true)
        model.save()
        run.drain()
        assertTrue(killed.dead)
        assertEquals(1, model.saved)
        assertTrue(fs.list("vault/tmp").isNotEmpty(), "the cut-off blob is left in tmp/, as a kill leaves it")
        AppVaults.open(fs).use { v ->
            val item = v.manifest.items.single()
            val stored = AppVaults.readAll(v, item)
            assertEquals(item.plaintextSize, stored.size.toLong(), "whole: every chunk opens")
            assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0)
            assertTrue(stored.find(PhoneCameraFixtures.pixels) > 0)
        }
        assertTrue(fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun aNameIsCutAtACharactersEdge() {
        assertEquals("abc", utf8Prefix("abc", 255))
        assertEquals("ab", utf8Prefix("abé", 3))
        assertEquals("a", utf8Prefix("a😀", 4))
        assertEquals("a😀", utf8Prefix("a😀b", 5))
    }

    // ---- Fix round ---------------------------------------------------------------------------------

    @Test
    fun backIsCancelOnTheQuestionLeavesDuringTheSaveAndIsDoneOnTheSummary() {
        val run = Run()
        var calls = 0
        val model = model(run) { calls++; ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a"))
        model.arrived(true)
        model.back()
        assertEquals(0, calls)
        assertFalse(model.shown)
        assertFalse(run.incoming.waiting, "Back on the question is Cancel")
        assertEquals(1, run.left)

        run.incoming.arrived(listOf("a", "b"))
        model.arrived(true)
        model.save()
        model.back()
        assertEquals(2, run.left, "Back during the save goes behind the sharing app, as Done does")
        assertTrue(model.running, "and the save carries on")
        model.onBackground() // the app left the screen
        run.drain()
        assertEquals(2, model.saved)
        model.back()
        assertFalse(model.shown, "Back on the summary is Done")
        assertEquals(2, run.left, "Done after leaving stays in the app")
    }

    @Test
    fun anObscuredTapOnSaveIsDroppedAndOnlyThere() {
        val run = Run()
        val model = model(run) { ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a"))
        model.arrived(true)
        model.saveButtonBounds = floatArrayOf(100f, 500f, 900f, 600f)
        assertTrue(model.dropsObscuredTap(400f, 550f, obscured = true))
        assertTrue(model.obscuredTap, "the screen says why")
        assertEquals(LockedShareModel.OBSCURED, "Another app is drawing over this screen, so Save to vault did not work. Close that app's bubble or overlay, then tap again.")
        assertFalse(model.dropsObscuredTap(400f, 700f, obscured = true), "elsewhere on the screen, a tap goes through")
        assertFalse(model.dropsObscuredTap(400f, 550f, obscured = false), "an uncovered tap goes through")
        model.save()
        assertFalse(model.obscuredTap)
        run.drain()
        assertFalse(model.dropsObscuredTap(400f, 550f, obscured = true), "not while no question is up")
    }

    @Test
    fun aSaveThatWouldLeaveUnder50MbIsRefusedAndOneThatRunsLowStops() {
        val fs = lockedVault()
        val mb = 1024L * 1024
        val pdf = "%PDF-1.4".encodeToByteArray() + ByteArray(9 * 1024 * 1024)
        // Known size: refused before anything is written.
        assertFailsWithType<NotEnoughSpaceException> { saveLocked(InboxWriterV2(fs), FakeImportSource(pdf, name = "a.pdf"), free = { 55 * mb }) }
        assertTrue(fs.list("vault/inbox").isEmpty() && fs.list("vault/tmp").isEmpty(), "nothing written")
        assertEquals(ImportItemResult.ADDED, saveLocked(InboxWriterV2(fs), FakeImportSource(pdf, name = "b.pdf"), free = { 70 * mb }))
        // Unknown size (a pipe): the space falls under the margin part-way, so it stops and its tmp/ file goes.
        var free = 70 * mb
        val pipe = FakeImportSource(pdf, name = "c.pdf", sized = false, onRead = { at -> if (at > 5 * mb) free = 40 * mb })
        assertFailsWithType<NotEnoughSpaceException> { saveLocked(InboxWriterV2(fs), pipe, free = { free }) }
        assertTrue(fs.list("vault/tmp").isEmpty())

        val run = Run()
        val model = model(run) { saveLocked(InboxWriterV2(fs), it as ImportSource, free = { 51 * mb }) }
        run.incoming.arrived(listOf(FakeImportSource("%PDF-1.4".encodeToByteArray(), name = "x.pdf"), FakeImportSource(pdf, name = "y.pdf"), FakeImportSource(pdf, name = "z.pdf")))
        model.arrived(true)
        model.save()
        run.drain()
        assertEquals(1, model.saved)
        assertEquals(2, model.noSpace)
        assertEquals("Saved 1 item. Unlock to see it. 2 were not saved: the phone is nearly full. Free some space, then share them again.", model.summary())
        AppVaults.open(fs).use { v -> assertEquals(setOf("b.pdf", "x.pdf"), v.manifest.items.map { it.originalName }.toSet()) }
    }

    @Test
    fun stopEndsALargeItemPartWay() {
        val fs = lockedVault()
        val big = "%PDF-1.4".encodeToByteArray() + ByteArray(12 * 1024 * 1024)
        val run = Run()
        lateinit var model: LockedShareModel
        val src = FakeImportSource(big, name = "big.pdf", onRead = { at -> if (at > 2 * 1024 * 1024) model.stop() })
        model = model(run) { saveLocked(InboxWriterV2(fs), it as ImportSource, stop = { model.stopping }) }
        run.incoming.arrived(listOf(src, FakeImportSource(big, name = "next.pdf")))
        model.arrived(true)
        model.save()
        run.drain()
        assertEquals(0, model.saved)
        assertTrue(model.stopped)
        assertEquals("Nothing was saved. Stopped.", model.summary())
        assertTrue(fs.list("vault/tmp").isEmpty(), "the cut blob's tmp/ file is deleted")
        AppVaults.open(fs).use { v -> assertTrue(v.manifest.items.isEmpty()) }
    }

    @Test
    fun anErrorFromAParserStillEndsTheScreen() {
        val run = Run()
        val model = model(run) { if (it == "deep") throw Error("too deep") else ImportItemResult.ADDED }
        run.incoming.arrived(listOf("deep", "ok"))
        model.arrived(true)
        model.save()
        run.drain()
        assertFalse(model.running)
        assertTrue(model.finished)
        assertEquals("Saved 1 item. Unlock to see it. 1 could not be saved.", model.summary())
    }

    @Test
    fun aLongNameKeepsItsExtension() {
        assertEquals("short.pdf", fitName("short.pdf", 255))
        assertEquals("ab.pdf", fitName("abcdef.pdf", 6))
        assertEquals("abcdef", fitName("abcdefgh", 6), "no extension: cut as it is")
        assertEquals("a.verylongextension".take(6), fitName("a.verylongextension", 6), "an 'extension' over 10 characters is not one")
    }

    private inline fun <reified T : Throwable> assertFailsWithType(block: () -> Unit) {
        val e = assertFails(block)
        assertTrue(e is T, "expected ${T::class.simpleName}, got $e")
    }

    /** Phase 11 §6.1: once Pro has ended, a share while locked offers Unlock first and Cancel only. */
    @Test
    fun withoutProThereIsNoSaveOnlyUnlockFirstAndCancel() {
        val run = Run()
        var saves = 0
        val model = model(run) { saves++; ImportItemResult.ADDED }
        run.incoming.arrived(listOf("a"))
        model.arrived(inboxReady = true, canSave = false)
        assertTrue(model.asking)
        assertFalse(model.canSave)
        model.save()
        run.drain()
        assertEquals(0, saves)
        assertTrue(model.asking, "the question stays")
        assertFalse(model.dropsObscuredTap(1f, 1f, obscured = true), "there is no Save button to guard")
        model.unlockFirst()
        assertFalse(model.shown)
        assertTrue(run.incoming.waiting, "the share waits for the unlock")

        model.arrived(inboxReady = true, canSave = false)
        model.cancel()
        assertFalse(run.incoming.waiting)
        assertEquals(1, run.left)

        // With Pro again (or a trial not started) the next share offers Save.
        run.incoming.arrived(listOf("b"))
        model.arrived(inboxReady = true)
        assertTrue(model.canSave)
        model.save()
        run.drain()
        assertEquals(1, saves)
    }
}
