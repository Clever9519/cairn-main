package com.cairnlabs.core.session

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.files.FilesTabModel
import com.cairnlabs.core.files.PdfOpen
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.notes.NoteProblem
import com.cairnlabs.core.notes.NoteReader
import com.cairnlabs.core.ui.noteProblemText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every write fails while [full], and each is counted. */
private class CountingPhone(private val inner: VaultFileSystem) : VaultFileSystem by inner {
    var full = false
    var writes = 0

    private fun room() {
        writes++
        if (full) error("no space left on device")
    }

    override fun openWrite(path: String): FileSink = room().let { inner.openWrite(path) }
    override fun writeDurably(path: String, bytes: ByteArray) = room().let { inner.writeDurably(path, bytes) }
}

/**
 * Owner's choice 11 (2026-12-30): a note typed in Details was lost if the vault locked before the sheet was closed, or
 * while its save waited behind an import. On a real vault, with the tabs' own models and the worker run by hand.
 */
class OpenDetailsTest {
    private val fs = CountingPhone(MemoryFileSystem())
    private lateinit var vault: UnlockedVaultV2
    private val work = ArrayDeque<() -> Unit>()

    /** What waits for the main thread while it is [busy]: a lock holds it. */
    private val late = ArrayDeque<() -> Unit>()
    private var busy = false
    private val said = mutableListOf<Pair<Int, String>>()
    private val worker: (() -> Unit) -> Unit = { work += it }
    private val main: (() -> Unit) -> Unit = { if (busy) late += it else it() }
    private val say: (Int, String) -> Unit = { area, text -> said += area to text }
    private val details = OpenDetails(worker, main, say)
    private val notes = OpenNotes(worker, say)
    private var refreshed = 0
    private var forgotten = 0
    private var photoFailed = 0
    private val lostText = noteProblemText(NoteProblem.LOCKED)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    // ---- The tabs, as the bridges use them ----

    private fun add(type: Long, mime: String, name: String, to: UnlockedVaultV2 = vault): ItemV2 = to.addItem(
        NewItemV2(type, mime, createdAt = 10, addedAt = 10, originalName = name), AppVaults.source(AppVaults.content(100)), null,
    )

    private val file by lazy { add(ItemV2.MEDIA_FILE, "application/pdf", "Lease.pdf") }
    private val recording by lazy { add(ItemV2.MEDIA_AUDIO, "audio/mp4", "") }
    private val photo by lazy { add(ItemV2.MEDIA_PHOTO, "image/jpeg", "IMG_1.jpg") }

    private val audio by lazy { AudioLibrary(vault, { 1_000L }, worker = worker, main = main) }
    private val files by lazy {
        val library = FilesLibrary(vault, { 1_000L })
        val import = ImportModel(vault, { _, _ -> ImportItemResult.ADDED }, worker, main, holdIdle = { ({}) }, onAdded = library::refresh)
        FilesTabModel(vault, library, import, { PdfOpen.CannotRead }, { _, _ -> }, worker, main, now = { 1_000L })
    }
    private val source = object : ThumbnailSource<Any> {
        override fun lease(id: ObjectId): ThumbnailLease<Any>? = null
        override fun clear() {}
        override fun close() {}
    }
    private val grid by lazy { GalleryModel(vault, source, worker, main, { _, _ -> false }, now = { 1_000L }) }

    private fun current(id: ObjectId) = vault.items.firstOrNull { it.id == id }

    private fun openFile(): TypedDetails = assertNotNull(
        details.openNote(vault, file.id, { refreshed++ }) { text -> current(file.id)?.let { files.setNote(it, text) } },
    ).also { it.onForgotten = { forgotten++ } }

    private fun openRecording(): TypedDetails = assertNotNull(
        details.openNote(vault, recording.id, { refreshed++ }) { text -> current(recording.id)?.let { audio.setNote(it, text) } },
    ).also { it.onForgotten = { forgotten++ } }

    /** What the grid's model waits for, a tenth of a second at a time on the phone. */
    private val later = ArrayDeque<() -> Unit>()
    private val lockListeners = mutableListOf<() -> Unit>()

    private fun openPhoto(): TypedDetails = assertNotNull(
        details.open(vault, photo.id, named = true, { refreshed++ }) { note, name, ended ->
            saveInfo(
                grid, vault, photo.id, note, name, later = { later += it },
                addLockListener = { listener -> lockListeners += listener; { lockListeners -= listener } },
                failed = { photoFailed++ }, ended = ended,
            )
        },
    ).also { it.onForgotten = { forgotten++ } }

    private fun run() {
        while (work.isNotEmpty() || (!busy && later.isNotEmpty())) (work.removeFirstOrNull() ?: later.removeFirst())()
    }

    private fun mainGoesOn() {
        busy = false
        while (late.isNotEmpty()) late.removeFirst()()
    }

    /**
     * As the phone does it, `IosAppHost.saveOpenNote` and the lock's listener: the main thread is held until the worker is
     * through, or not at all if [inTime] is false; the vault locks, every text is dropped, and the main thread goes on.
     */
    private fun lock(inTime: Boolean = true): Int {
        var settled = 0
        busy = true
        if (details.saveAtLock({ done -> notes.saveAtLock(done) }) { settled++ } && inTime) run()
        vault.lock()
        notes.locked()
        details.locked()
        lockListeners.toList().forEach { it() }
        mainGoesOn()
        run()
        return settled
    }

    private fun <T> after(look: (UnlockedVaultV2) -> T): T = AppVaults.open(fs).use(look)

    private fun keptNote(id: ObjectId) = after { v -> v.manifest.items.firstOrNull { it.id == id }?.caption }

    // ---- Typed, then locked ----

    @Test
    fun aFilesNoteTypedInDetailsIsSavedAtTheLock() {
        val sheet = openFile()
        sheet.typed("  Ends in May \r\nask Ann ")
        assertEquals(1, lock())
        assertEquals("Ends in May \nask Ann", keptNote(file.id), "cleaned as the sheet's own save does")
        assertTrue(said.isEmpty())
        assertEquals("" to 1, sheet.note to forgotten, "no text is left, here or in the sheet")
    }

    @Test
    fun aRecordingsNoteTypedInDetailsIsSavedAtTheLock() {
        val sheet = openRecording()
        sheet.typed("The second verse")
        assertEquals(1, lock())
        assertEquals("The second verse", keptNote(recording.id))
        assertTrue(said.isEmpty())
        assertEquals("" to 1, sheet.note to forgotten)
    }

    @Test
    fun aPhotosNoteAndNameTypedInInfoAreSavedAtTheLock() {
        val sheet = openPhoto()
        sheet.typed("A day out")
        sheet.typedName("Beach.jpg")
        assertEquals(1, lock())
        assertEquals("A day out" to "Beach.jpg", after { v -> v.items.single().let { it.caption to it.originalName } })
        assertEquals("" to "", sheet.note to sheet.name)
    }

    @Test
    fun aNoteClearedIsAChange() {
        vault.setCaption(file.id, "Old")
        openFile().typed("")
        lock()
        assertEquals("", keptNote(file.id))
    }

    @Test
    fun aLongNoteIsCutAsTheSheetsOwnSaveCutsIt() {
        openRecording().typed("a".repeat(ItemNotes.MAX_CHARS + 5))
        lock()
        assertEquals(ItemNotes.MAX_CHARS, keptNote(recording.id)?.length)
    }

    // ---- Closed, and its save still waits ----

    @Test
    fun aSaveThatWaitsBehindAnImportIsWaitedForAtTheLock() {
        for (open in listOf(::openFile, ::openRecording)) {
            work += {}
            open().apply { typed("Behind an import") }.close()
        }
        openPhoto().apply { typed("Behind it too") }.close()
        assertEquals(1, lock())
        assertEquals(listOf("Behind an import", "Behind an import", "Behind it too"), listOf(file, recording, photo).map { keptNote(it.id) })
        assertTrue(said.isEmpty())
    }

    /** The grid's model takes one change at a time: the note waits outside the worker, and the name behind it. */
    @Test
    fun aPhotosNoteThatWaitsForTheGridIsSavedAtTheLock() {
        photo
        grid.setNote(photo.id, "first")
        openPhoto().apply {
            typed("second")
            typedName("Beach.jpg")
        }.close()
        lock()
        assertEquals("second" to "Beach.jpg", after { v -> v.items.single().let { it.caption to it.originalName } })
        assertEquals(0, photoFailed)
    }

    @Test
    fun whatIsTypedWhileASaveRunsIsSavedAtTheLockToo() {
        val sheet = openFile()
        sheet.typed("One")
        assertTrue(details.saveNow())
        sheet.typed("One two")
        assertEquals(1, lock())
        assertEquals("One two", keptNote(file.id))
        assertTrue(said.isEmpty())
    }

    // ---- Leaving the app, then the lock or not ----

    @Test
    fun leavingTheAppSavesItAndTheLockBehindItWritesNothingMore() {
        file
        openFile().typed("Once")
        busy = true
        assertTrue(details.saveNow())
        run()
        val before = fs.writes
        lock()
        assertEquals(before, fs.writes, "one save, not two")
        assertEquals("Once", keptNote(file.id))
    }

    @Test
    fun aShareSheetLeavesTheSheetUpAndItsCloseSavesOnlyWhatIsNew() {
        val sheet = openFile()
        sheet.typed("Once")
        details.saveNow()
        run()
        assertEquals("Once" to 1, current(file.id)?.caption to refreshed)
        val before = fs.writes
        sheet.close()
        run()
        assertEquals(before, fs.writes)
        assertFalse(details.saveNow(), "nothing is held any more")
        assertTrue(said.isEmpty())
    }

    @Test
    fun aSaveThatFailedAsTheAppLeftIsMadeAgainAsTheSheetCloses() {
        val sheet = openRecording()
        sheet.typed("Still here")
        fs.full = true
        details.saveNow()
        run()
        assertTrue(said.isEmpty(), "the text is still in the sheet")
        fs.full = false
        sheet.close()
        run()
        assertEquals("Still here", current(recording.id)?.caption)
    }

    /** It closed while that save still waited, so the sheet's own close had nothing new: the tab tries again, and says it. */
    @Test
    fun aSaveThatFailsBehindAClosedSheetIsSaidByTheTab() {
        val sheet = openRecording()
        sheet.typed("No room")
        details.saveNow()
        sheet.close()
        fs.full = true
        run()
        assertTrue(audio.changeFailed)
        assertFalse(details.saveNow(), "and it is let go of, as a close that failed is")
    }

    // ---- Nothing to save ----

    @Test
    fun unchangedTextSavesNothing() {
        vault.setCaption(file.id, "Old")
        recording
        val before = fs.writes
        val sheet = openFile()
        sheet.typed("Old")
        sheet.typed("Older")
        sheet.typed("Old")
        openRecording()
        assertEquals(0, lock(), "no wait either")
        assertEquals(before, fs.writes)
        assertEquals("Old", keptNote(file.id))
    }

    @Test
    fun closingAndLockingTogetherSaveOnce() {
        file
        val start = fs.writes
        vault.setCaption(file.id, "x")
        val one = fs.writes - start
        val sheet = openFile()
        sheet.typed("Once")
        sheet.close()
        sheet.close()
        lock()
        sheet.typed("After the lock")
        sheet.close()
        run()
        assertEquals(start + one * 2, fs.writes, "one commit")
        assertEquals("Once", keptNote(file.id))
    }

    /** Deleted meanwhile, for good or into Recently Deleted: nothing comes back, and nothing is said. */
    @Test
    fun aNoteForAnItemThatIsGoneBringsNothingBack() {
        openFile().typed("For nothing")
        openRecording().typed("For nothing")
        vault.deleteForGood(file.id)
        vault.moveToRecentlyDeleted(listOf(recording.id), 1_000L)
        lock()
        after { v ->
            assertTrue(v.items.isEmpty())
            assertEquals(listOf(recording.id to ""), v.recentlyDeleted.map { it.id to it.caption })
        }
        assertTrue(said.isEmpty())
    }

    // ---- Lost ----

    @Test
    fun aSaveWithNoRoomLeftAtTheLockIsSaidInItsOwnVaultOnly() {
        val area = vault.area
        openFile().typed("No room for it")
        fs.full = true
        lock()
        assertEquals(listOf(area to lostText), said)
    }

    @Test
    fun aSaveThatWaitedAndHasNoRoomIsSaid() {
        openRecording().apply { typed("No room for it") }.close()
        fs.full = true
        lock()
        assertEquals(listOf(vault.area to lostText), said)
    }

    @Test
    fun aNameAloneThatIsLostIsSaidWithTheGridsWords() {
        openPhoto().typedName("Beach.jpg")
        fs.full = true
        lock()
        assertEquals(listOf(OpenDetails.NAME_LOST), said.map { it.second })
    }

    /** The first finds no room, the lock's own does: all of it is there, and nothing is said. */
    @Test
    fun theLocksSaveMakesUpForOneThatFailedAsTheAppLeft() {
        openFile().typed("Twice tried")
        busy = true
        fs.full = true
        details.saveNow()
        run()
        fs.full = false
        lock()
        assertEquals("Twice tried", keptNote(file.id))
        assertTrue(said.isEmpty())
    }

    /** The wait ran out: the vault locks all the same, and nothing is written behind it. */
    @Test
    fun aLockNeverWaitsLongerAndNothingIsSavedAfterIt() {
        val sheet = openFile()
        sheet.typed("Too late")
        val before = fs.writes
        lock(inTime = false)
        assertEquals(before, fs.writes)
        assertEquals(listOf(lostText), said.map { it.second })
        assertEquals("", keptNote(file.id))
        assertEquals("" to 1, sheet.note to forgotten)
    }

    // ---- Another vault ----

    @Test
    fun theNextVaultGetsNothingOfIt() {
        val other = MemoryFileSystem()
        openFile().typed("Mine")
        lock(inTime = false)
        said.clear()
        AppVaults.create(other).use { decoy ->
            val item = add(ItemV2.MEDIA_FILE, "application/pdf", "Lease.pdf", to = decoy)
            assertFalse(details.saveNow())
            assertFalse(details.saveAtLock {})
            val sheet = assertNotNull(details.openNote(decoy, item.id, {}) {})
            assertEquals("", sheet.note)
            run()
            assertEquals("", decoy.items.single().caption)
        }
        assertTrue(said.isEmpty())
    }

    @Test
    fun aLockedVaultAndAnItemThatIsGoneGetNoSheet() {
        vault.deleteForGood(file.id)
        assertNull(details.openNote(vault, file.id, {}) {})
        val id = recording.id
        vault.lock()
        assertNull(details.openNote(vault, id, {}) {})
    }

    // ---- A sheet made anew (the reader moved at a fold) ----

    @Test
    fun aSheetMadeAnewGoesOnWithTheTextBeforeItIsSaved() {
        val first = openFile()
        first.typed("On the way")
        first.close()
        val second = openFile()
        assertEquals("On the way", second.note)
        second.typed("On the way home")
        lock()
        assertEquals("On the way home", keptNote(file.id))
    }

    /** The old one leaves only after the new one is up, and says once more what it showed. */
    @Test
    fun theOldSheetDoesNotPutItsTextBack() {
        val first = openFile()
        first.typed("One")
        val second = openFile()
        second.typed("One two")
        first.typed("One")
        first.close()
        run()
        second.close()
        run()
        assertEquals("One two", current(file.id)?.caption)
        assertNotEquals("One", second.note)
    }

    /** Saved on the way, then typed back to what it was. */
    @Test
    fun typedBackAfterASaveIsAChangeAgain() {
        vault.setCaption(recording.id, "Old")
        val sheet = openRecording()
        sheet.typed("New")
        details.saveNow()
        sheet.typed("Old")
        lock()
        assertEquals("Old", keptNote(recording.id))
    }

    // ---- With the open notes, in one wait ----

    /** The two closes wait for the grid on their own ticks: the older text must not come last. */
    @Test
    fun ofTwoClosesWhileTheGridIsBusyTheNewerTextStays() {
        grid.setNote(photo.id, "before")
        assertTrue(grid.albumBusy)
        openPhoto().run { typed("first"); close() }
        openPhoto().run { typed("second"); close() }
        while (work.isNotEmpty()) work.removeFirst()()
        assertFalse(grid.albumBusy)
        while (later.isNotEmpty() || work.isNotEmpty()) {
            val turn = later.reversed()
            later.clear()
            turn.forEach { it() }
            work.removeFirstOrNull()?.invoke()
        }
        assertEquals("second", current(photo.id)?.caption)
        lock()
        assertEquals("second", keptNote(photo.id))
    }

    /** The tab that can't save is asked once for each text, not again and again. */
    @Test
    fun aCloseBehindASaveThatFailsIsTriedOnce() {
        grid.setNote(photo.id, "before")
        openPhoto().run { typed("first"); close() }
        openPhoto().run { typed("second"); close() }
        while (work.isNotEmpty()) work.removeFirst()()
        fs.full = true
        run()
        assertEquals(2, photoFailed)
        fs.full = false
    }

    /** The photo went from the list on screen, not from the vault: its note is saved. Gone from the vault, there is nothing to say. */
    @Test
    fun aPhotoGoneFromTheVaultEndsTheSaveInSilence() {
        val sheet = openPhoto()
        sheet.typed("late")
        vault.deleteForGood(photo.id)
        sheet.close()
        run()
        assertEquals(0, photoFailed)
        assertFalse(details.saveNow(), "nothing is held")
    }

    @Test
    fun oneWaitIsForTheNotesAndTheDetailsTogether() {
        val model = NoteEditorModel(vault, null, NoteKind.TEXT, worker = worker, main = main, clock = { 1_000L })
        notes.add(vault, model)
        model.body = "A note"
        openFile().typed("A file's note")
        assertEquals(1, lock(), "told once, behind the last")
        after { v ->
            assertEquals("A file's note", v.items.single { it.id == file.id }.caption)
            assertEquals("A note", NoteReader.read(v, v.items.single { it.mediaType == ItemV2.MEDIA_NOTE }).body)
        }
    }

    @Test
    fun theNotesAloneAreStillWaitedFor() {
        val model = NoteEditorModel(vault, null, NoteKind.TEXT, worker = worker, main = main, clock = { 1_000L })
        notes.add(vault, model)
        assertEquals(0, details.saveAtLock({ done -> notes.saveAtLock(done) }) {}.let { if (it) 1 else 0 }, "nothing typed anywhere")
        model.body = "A note"
        assertEquals(1, lock())
    }
}
