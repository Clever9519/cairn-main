package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A phone with no room left while [full]: every write fails. */
private class FullPhone(private val inner: VaultFileSystem) : VaultFileSystem by inner {
    var full = false

    private fun room() {
        if (full) error("no space left on device")
    }

    override fun openWrite(path: String): FileSink = room().let { inner.openWrite(path) }
    override fun writeDurably(path: String, bytes: ByteArray) = room().let { inner.writeDurably(path, bytes) }
}

/**
 * Final review, finding 3: a note's save that failed as its tab was left lost the text without a word, and the next note
 * opened took its place in the save at the lock. On a real vault whose writes can fail, with its worker run by hand.
 */
class OpenNotesTest {
    private val fs = FullPhone(MemoryFileSystem())
    private lateinit var vault: UnlockedVaultV2
    private val work = ArrayDeque<() -> Unit>()
    private val said = mutableListOf<String>()
    private val areas = mutableSetOf<Int>()
    private val notes = OpenNotes({ work += it }) { area, text ->
        said += text
        areas += area
    }
    private val lostText = noteProblemText(NoteProblem.LOCKED)

    /** What waits for the main thread while it is [busy]: a lock holds it. */
    private val late = ArrayDeque<() -> Unit>()
    private var busy = false
    private var lost = 0
    private var letGo = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun run() {
        while (work.isNotEmpty()) work.removeFirst()()
    }

    private fun open(item: ItemV2? = null): OpenNotes.Note = notes.add(
        vault,
        NoteEditorModel(vault, item, NoteKind.TEXT, worker = { work += it }, main = { if (busy) late += it else it() }, clock = { 1_000L }, onLost = { lost++ }),
    ).also { run() }

    private fun close(note: OpenNotes.Note) = notes.closed(note) { letGo++ }

    private fun bodies() = vault.items.filter { it.mediaType == ItemV2.MEDIA_NOTE }.map { NoteReader.read(vault, it).body }.toSet()

    private fun atTheLock() {
        notes.saveNow {}
        run()
        vault.lock()
        notes.locked()
    }

    /** As the phone does it: the main thread waits for the saves, the vault locks, and only then hears how they went. */
    private fun lockHoldingTheMainThread(): Int {
        var settled = 0
        busy = true
        if (notes.saveAtLock { settled++ }) run()
        vault.lock()
        notes.locked()
        mainGoesOn()
        return settled
    }

    private fun mainGoesOn() {
        busy = false
        while (late.isNotEmpty()) late.removeFirst()()
    }

    private fun kept(): List<Pair<String, String>> =
        AppVaults.open(fs).use { v -> v.items.filter { it.mediaType == ItemV2.MEDIA_NOTE }.map { it.title to NoteReader.read(v, it).body } }

    private fun saved(text: String): ItemV2 {
        close(open().apply { model.body = text })
        run()
        letGo = 0
        return vault.items.single()
    }

    @Test
    fun aSaveThatFailedAsThePageClosedIsSaidAndTheNoteOpensAgainWithItsText() {
        val note = open()
        note.model.body = "Kept in no other place"
        fs.full = true
        close(note)
        run()
        assertEquals(listOf(noteProblemText(NoteProblem.NOT_SAVED)), said)
        assertEquals("Kept in no other place", note.model.body)
        assertEquals(0, letGo, "its timer still waits for it")
        assertTrue(notes.anyWaiting)
        val again = notes.take(vault)
        assertSame(note, again)
        assertFalse(notes.anyWaiting, "once")
        fs.full = false
        close(note)
        run()
        assertEquals(setOf("Kept in no other place"), bodies())
        assertEquals(1, said.size)
        assertEquals("" to 2, note.model.body to letGo)
    }

    @Test
    fun anEditOfASavedNoteThatFailsOpensAgainByItsCard() {
        val first = open().apply { model.body = "One" }
        close(first)
        run()
        val item = vault.items.single()
        val note = open(item)
        assertEquals("One", note.model.body)
        note.model.body = "One two"
        fs.full = true
        close(note)
        run()
        assertNull(notes.take(vault, "00"), "another note's card opens that one")
        assertSame(note, notes.take(vault, item.id.toHex()))
        assertEquals("One two", note.model.body)
    }

    @Test
    fun theNextNoteDoesNotTakeThePlaceOfOneThatIsNotSaved() {
        val first = open()
        first.model.body = "First"
        fs.full = true
        close(first)
        run()
        val second = open()
        second.model.body = "Second"
        fs.full = false
        atTheLock()
        AppVaults.open(fs).use { v ->
            assertEquals(setOf("First", "Second"), v.items.map { NoteReader.read(v, it).body }.toSet())
        }
        assertEquals("" to "", first.model.body to second.model.body, "no text is left after the lock")
        assertFalse(notes.anyWaiting)
    }

    @Test
    fun whatIsTypedDuringASaveIsSavedAsThePageCloses() {
        val note = open()
        note.model.body = "One"
        assertTrue(note.model.saveNow {})
        note.model.body = "One two"
        close(note)
        run()
        assertEquals(setOf("One two"), bodies())
        assertEquals("" to 1, note.model.body to letGo)
        assertTrue(said.isEmpty())
    }

    /** Tapped again before its save has ended: the same note goes on, not a second editor over the version it replaces. */
    @Test
    fun aNoteOpenedAgainWhileItIsBeingSavedIsTheSameOne() {
        close(open().apply { model.body = "One" })
        run()
        val note = open(vault.items.single())
        note.model.body = "One two"
        close(note)
        val again = assertNotNull(notes.take(vault, vault.items.single().id.toHex()))
        assertSame(note, again)
        run()
        assertEquals("One two", again.model.body, "its page is up")
        again.model.body = "One two three"
        close(again)
        run()
        assertEquals(setOf("One two three"), bodies())
        assertEquals("" to 3, note.model.body to letGo, "each page's own hold")
    }

    @Test
    fun anUnchangedNoteIsLetGoOfAtOnce() {
        val note = open()
        close(note)
        assertEquals(1, letGo)
        assertTrue(work.isEmpty() && said.isEmpty() && !notes.anyWaiting)
    }

    /** As today: the lock takes the text, and says so after it; nothing waits for the next vault. */
    @Test
    fun aLockStillTakesTheText() {
        val note = open()
        note.model.body = "Too late"
        close(note)
        vault.lock()
        notes.locked()
        assertEquals("" to 1, note.model.body to letGo)
        run()
        assertEquals(1, lost)
        assertTrue(said.isEmpty() && !notes.anyWaiting)
        assertEquals("", note.model.body)
        assertNull(notes.take(vault))
        assertFalse(notes.saveNow {})
    }

    @Test
    fun aSaveWithNoRoomLeftAtTheLockIsSaidInItsOwnVaultOnly() {
        val area = vault.area
        open().model.body = "No room for it"
        fs.full = true
        assertEquals(1, lockHoldingTheMainThread())
        assertEquals(listOf(lostText), said)
        assertEquals(setOf(area), areas)
    }

    /** "Your text is still here" was said, and then the lock took it. */
    @Test
    fun aNoteThatWaitedAndIsLostAtTheLockIsSaidToo() {
        val note = open()
        note.model.body = "Still here"
        fs.full = true
        close(note)
        run()
        lockHoldingTheMainThread()
        assertEquals(listOf(noteProblemText(NoteProblem.NOT_SAVED), lostText), said)
        assertEquals("" to 1, note.model.body to letGo)
    }

    /** The app left with a share sheet up: the vault is still open, and so is the page, which says it itself. */
    @Test
    fun aSaveThatFailsWithoutALockLeavesTheTextAndSaysNothingHere() {
        val note = open()
        note.model.body = "Still here"
        fs.full = true
        assertTrue(notes.saveNow {})
        run()
        assertEquals("Still here" to NoteProblem.NOT_SAVED, note.model.body to note.model.problem)
        assertTrue(said.isEmpty())
    }

    /** Its page's own save, or the one its tab left behind, waits behind an import. */
    @Test
    fun theLockWaitsForASaveThatWasAlreadyWaiting() {
        val note = open()
        note.model.body = "Behind an import"
        close(note)
        assertTrue(note.model.saving)
        assertEquals(1, lockHoldingTheMainThread(), "it was waited for")
        assertEquals(listOf("" to "Behind an import"), kept())
        assertTrue(said.isEmpty() && lost == 0)
    }

    @Test
    fun leavingTheAppWaitsForItToo() {
        val note = open()
        note.model.body = "Behind an import"
        assertTrue(note.model.saveNow {})
        var settled = 0
        assertTrue(notes.saveNow { settled++ })
        assertEquals(0, settled)
        run()
        assertEquals(1, settled)
        assertFalse(notes.saveNow {}, "nothing is left to save")
    }

    @Test
    fun aSaveThatWasAlreadyWaitingAndHasNoRoomIsSaid() {
        val note = open()
        note.model.body = "No room for it"
        close(note)
        fs.full = true
        lockHoldingTheMainThread()
        assertEquals(listOf(lostText), said)
    }

    @Test
    fun whatIsTypedInANewNoteWhileItIsSavedIsSavedAtTheLockToo() {
        val note = open()
        note.model.body = "One"
        assertTrue(note.model.saveNow {})
        note.model.title = "Title"
        note.model.body = "One two"
        assertEquals(1, lockHoldingTheMainThread())
        assertEquals(listOf("Title" to "One two"), kept(), "one note, not two")
        assertEquals("" to "", note.model.title to note.model.body)
        assertTrue(said.isEmpty() && lost == 0)
    }

    /** The first save ended while the main thread was held, so the note still knows only the version that is gone. */
    @Test
    fun whatIsTypedInAnOldNoteWhileItIsSavedIsSavedAtTheLockToo() {
        val note = open(saved("One"))
        note.model.body = "One two"
        assertTrue(note.model.saveNow {})
        note.model.body = "One two three"
        busy = true
        run()
        assertEquals(1, lockHoldingTheMainThread())
        assertEquals(listOf("" to "One two three"), kept())
        assertTrue(said.isEmpty())
    }

    /** The first save finds no room, the second does: all of it is there, and nothing is said. */
    @Test
    fun aSecondSaveMakesUpForTheFirst() {
        val note = open(saved("One"))
        note.model.body = "One two"
        assertTrue(note.model.saveNow {})
        fs.full = true
        busy = true
        run()
        fs.full = false
        note.model.body = "One two three"
        assertEquals(1, lockHoldingTheMainThread())
        assertEquals(listOf("" to "One two three"), kept())
        assertTrue(said.isEmpty())
    }

    @Test
    fun whatIsTypedWhileItIsSavedAndFindsNoRoomIsSaid() {
        val note = open()
        note.model.body = "One"
        assertTrue(note.model.saveNow {})
        busy = true
        run()
        note.model.body = "One two"
        fs.full = true
        lockHoldingTheMainThread()
        assertEquals(listOf(lostText), said)
        fs.full = false
        assertEquals(listOf("" to "One"), kept())
    }

    /** The wait ran out (2 s): the vault locked first. */
    @Test
    fun aWaitThatRanOutIsSaidAndWritesNothingAfterTheLock() {
        val note = open()
        note.model.body = "One"
        assertTrue(note.model.saveNow {})
        note.model.body = "One two"
        assertTrue(notes.saveAtLock {})
        vault.lock()
        notes.locked()
        run()
        assertEquals(1, lost)
        assertEquals(setOf(lostText), said.toSet())
        assertTrue(kept().isEmpty())
    }

    @Test
    fun aDeleteThatIsRunningIsWaitedForAndNothingIsWrittenBehindIt() {
        val note = open(saved("One"))
        note.model.body = "One two"
        assertTrue(note.model.saveNow {})
        run()
        note.model.delete {}
        assertEquals(1, lockHoldingTheMainThread())
        AppVaults.open(fs).use { v ->
            assertTrue(v.items.none { it.mediaType == ItemV2.MEDIA_NOTE })
            assertEquals(1, v.recentlyDeleted.size)
        }
        assertTrue(said.isEmpty())
    }

    /** A second editor over the same note would save over the first one's version, or fail for good. */
    @Test
    fun aNoteWhosePageIsUpNeverGetsASecondEditor() {
        val item = saved("One")
        val key = item.id.toHex()
        val note = open(item)
        var made = 0
        fun ask(k: String = key) = notes.open(vault, k) {
            made++
            open(item)
        }
        assertNull(ask(), "its page is up")
        note.model.body = "One two"
        close(note)
        assertSame(note, ask(), "its page has gone, and it is not saved yet")
        assertEquals(0, made)
        note.model.body = "One"
        run()
        close(note)
        run()
        assertNotNull(notes.open(vault, vault.items.single().id.toHex()) { made++; open(vault.items.single()) })
        assertEquals(1, made, "nothing of it is held any more")
    }

    /** The shared screens clear their own when they close it, and tell nobody. */
    @Test
    fun aNoteWhoseTextWasDroppedIsNotHeld() {
        val item = saved("One")
        open(item).model.clear()
        assertNotNull(notes.open(vault, item.id.toHex()) { open(item) })
    }

    /** Read before the lock, shown after it: nothing comes back into a note that was dropped. */
    @Test
    fun aNoteReadAsTheVaultLocksShowsNothingAfterwards() {
        close(open().apply { model.body = "One" })
        run()
        val late = ArrayDeque<() -> Unit>()
        val model = NoteEditorModel(vault, vault.items.single(), NoteKind.TEXT, worker = { it() }, main = { late += it }, clock = { 1_000L })
        notes.add(vault, model)
        vault.lock()
        notes.locked()
        while (late.isNotEmpty()) late.removeFirst()()
        assertEquals("" to "", model.title to model.body)
    }
}
