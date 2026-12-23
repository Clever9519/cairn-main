package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ChecklistEntry
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.MalformedNoteException
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.NotePayload
import com.cairnlabs.core.format.NotePayloadCodec
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.3: the note payload, the editor's saving, and the Notes list. */
class NoteModelsTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private var now = 1_763_100_000_000L
    private var saves = 0
    private var lost = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** Worker and main both run at once, in order, on the test thread. */
    private fun editor(item: ItemV2? = null, kind: Long = NoteKind.TEXT, worker: (() -> Unit) -> Unit = { it() }) =
        NoteEditorModel(vault, item, kind, worker = worker, main = { it() }, clock = { now }, onSaved = { saves++ }, onLost = { lost++ })

    private fun notes() = NotesLibrary.notesOf(vault.items)

    @Test
    fun aPayloadRoundTripsAndItsPreviewIsCutAt200CharactersWithoutBreakingAnEmoji() {
        val note = NotePayload(NoteKind.TEXT, "T", body = "a".repeat(199) + "🙂" + "b", editedAt = -5)
        assertEquals(note, NotePayloadCodec.decode(NotePayloadCodec.encode(note)))
        assertEquals("a".repeat(199), note.preview(), "the emoji's first half would be character 200, so it is left out")
        val list = NotePayload(NoteKind.CHECKLIST, "L", checklist = listOf(ChecklistEntry("one", true), ChecklistEntry("two", false)), editedAt = 1)
        assertEquals("☑ one\n☐ two", list.preview())
        assertFailsWith<MalformedNoteException> { NotePayloadCodec.decode(byteArrayOf(0x0A, 0x7F)) }
    }

    @Test
    fun aNewNoteIsSavedOnCloseWithItsTitleAndPreviewInTheIndex() {
        val e = editor()
        e.title = "  Bank  "
        e.body = "Branch: Main St\nAccount ends 1234"
        var closed = false
        e.close { closed = true }
        assertTrue(closed)
        val item = notes().single()
        assertEquals(ItemV2.MEDIA_NOTE, item.mediaType)
        assertEquals("Bank", item.title, "trimmed")
        assertEquals("Branch: Main St\nAccount ends 1234", item.preview)
        assertEquals(NoteKind.TEXT, item.noteKind)
        assertEquals(now, item.addedAt)
        assertEquals(0, vault.readThumbnail(item.id).size, "a note has a placeholder thumbnail")
        assertEquals(1, saves)
        // What is inside is the whole payload.
        val reopened = editor(item)
        assertEquals("Bank", reopened.title)
        assertEquals("Branch: Main St\nAccount ends 1234", reopened.body)
        assertFalse(reopened.changed)
    }

    @Test
    fun anEmptyNewNoteIsNotKeptAndAnUnchangedNoteIsNotWrittenAgain() {
        var closed = false
        editor().close { closed = true }
        assertTrue(closed)
        assertTrue(notes().isEmpty())

        val e = editor()
        e.body = "x"
        e.close {}
        val first = notes().single()
        val again = editor(first)
        again.close {}
        assertEquals(first, notes().single(), "nothing changed, nothing written")
        assertEquals(1, saves)
    }

    @Test
    fun anEditIsANewItemInTheOldOnesPlace() {
        val e = editor()
        e.body = "first"
        e.close {}
        val first = notes().single()
        now += 60_000
        val again = editor(first)
        again.body = "second"
        again.close {}
        val second = notes().single()
        assertNotEquals(first.id, second.id, "a new id: the old key never seals the new text")
        assertEquals("second", second.preview)
        assertEquals(first.createdAt, second.createdAt, "made when it was first made")
        assertEquals(now, second.addedAt, "edited now")
        assertEquals(1, fs.list("vault/files").size, "the old version is gone")
    }

    @Test
    fun aChecklistKeepsItsRowsAndLeavesBlankOnesOut() {
        val e = editor(kind = NoteKind.CHECKLIST)
        assertEquals(1, e.rows.size, "a new checklist starts with one row")
        e.title = "Trip"
        e.rows[0].text = "Passport"
        e.rows[0].done = true
        e.addRow().text = "  "
        e.addRow().text = "Tickets"
        e.close {}
        val item = notes().single()
        assertEquals(NoteKind.CHECKLIST, item.noteKind)
        assertEquals("☑ Passport\n☐ Tickets", item.preview)
        val reopened = editor(item)
        assertEquals(listOf("Passport" to true, "Tickets" to false), reopened.rows.map { it.text to it.done })
        reopened.removeRow(reopened.rows[0])
        reopened.removeRow(reopened.rows[0])
        assertEquals(1, reopened.rows.size, "never no row at all")
    }

    @Test
    fun aNoteTurnsIntoAChecklistOneItemALineAndBackAgain() {
        val e = editor()
        e.body = "Sunscreen\n\n  Blue hat  \n"
        e.changeKind(NoteKind.CHECKLIST)
        assertEquals(NoteKind.CHECKLIST, e.kind)
        assertEquals(listOf("Sunscreen", "Blue hat"), e.rows.map { it.text })
        assertTrue(e.rows.none { it.done })
        // Straight back, nothing edited: exactly what was typed, blank lines and spaces included.
        e.changeKind(NoteKind.TEXT)
        assertEquals("Sunscreen\n\n  Blue hat  \n", e.body)
        assertTrue(e.rows.isEmpty())
    }

    @Test
    fun switchingBackAtOnceKeepsTheTicksButAnEditDropsThem() {
        val e = editor(kind = NoteKind.CHECKLIST)
        e.rows[0].text = "Passport"
        e.rows[0].done = true
        e.addRow().text = "Charger"
        assertTrue(e.hasTicks)
        e.changeKind(NoteKind.TEXT)
        assertEquals("Passport\nCharger", e.body)
        assertFalse(e.hasTicks)
        e.changeKind(NoteKind.CHECKLIST)
        assertEquals(listOf("Passport" to true, "Charger" to false), e.rows.map { it.text to it.done })

        e.changeKind(NoteKind.TEXT)
        e.body = "Passport\nCharger\nHat"
        e.changeKind(NoteKind.CHECKLIST)
        assertEquals(listOf("Passport", "Charger", "Hat"), e.rows.map { it.text })
        assertTrue(e.rows.none { it.done }, "edited as a note, so the ticks are gone")
    }

    @Test
    fun aSavedNoteTurnedIntoAChecklistIsSavedAsOne() {
        val first = editor()
        first.title = "Goa"
        first.body = "Sunscreen\nHat"
        first.close {}
        val e = editor(notes().single())
        assertFalse(e.changed)
        e.changeKind(NoteKind.CHECKLIST)
        assertTrue(e.changed)
        now += 1
        e.close {}
        val saved = notes().single()
        assertEquals(NoteKind.CHECKLIST, saved.noteKind)
        assertEquals("☐ Sunscreen\n☐ Hat", saved.preview)
        val reopened = editor(saved)
        assertEquals(NoteKind.CHECKLIST, reopened.kind)
        assertEquals(listOf("Sunscreen", "Hat"), reopened.rows.map { it.text })
    }

    @Test
    fun anEmptyNoteMaySwitchFreelyAndIsStillNotKept() {
        val e = editor()
        e.changeKind(NoteKind.CHECKLIST)
        assertEquals(1, e.rows.size, "a checklist always has a row to type in")
        e.changeKind(NoteKind.TEXT)
        assertEquals("", e.body)
        e.changeKind(NoteKind.CHECKLIST)
        e.close {}
        assertTrue(notes().isEmpty())
    }

    @Test
    fun aJournalEntryNeverBecomesAnythingElseAndALoadingNoteWaits() {
        val journal = editor(kind = NoteKind.JOURNAL)
        assertFalse(journal.canChangeKind)
        journal.changeKind(NoteKind.CHECKLIST)
        assertEquals(NoteKind.JOURNAL, journal.kind)

        val e = editor()
        e.changeKind(NoteKind.JOURNAL)
        assertEquals(NoteKind.TEXT, e.kind, "only note and checklist")
        e.body = "x"
        e.close {}
        val held = mutableListOf<() -> Unit>()
        val loading = editor(notes().single(), worker = { held += it })
        assertFalse(loading.canChangeKind)
        loading.changeKind(NoteKind.CHECKLIST)
        assertEquals(NoteKind.TEXT, loading.kind)
        held.forEach { it() }
        assertTrue(loading.canChangeKind)
    }

    @Test
    fun leavingTheAppSavesAndSaysWhenItIsDone() {
        val queued = ArrayList<() -> Unit>()
        val e = editor(worker = { queued += it })
        e.body = "typed just before leaving"
        var settled = false
        assertTrue(e.saveNow { settled = true })
        assertFalse(settled, "not until the worker has run")
        queued.removeAt(0)()
        assertTrue(settled)
        assertEquals("typed just before leaving", notes().single().preview)
        assertFalse(e.saveNow { error("nothing more to save") })
    }

    @Test
    fun aLockBeforeTheSaveLosesItAndSaysSo() {
        val queued = ArrayList<() -> Unit>()
        val e = editor(worker = { queued += it })
        e.body = "lost"
        assertTrue(e.saveNow {})
        vault.lock()
        queued.removeAt(0)()
        assertEquals(NoteProblem.LOCKED, e.problem)
        assertEquals(1, lost)
        AppVaults.open(fs).use { assertTrue(NotesLibrary.notesOf(it.manifest.items).isEmpty()) }
    }

    @Test
    fun deleteRemovesTheNoteAndClearDropsTheText() {
        val e = editor()
        e.title = "gone"
        e.close {}
        val item = notes().single()
        val open = editor(item)
        var ok = false
        open.delete { ok = it }
        assertTrue(ok)
        assertTrue(notes().isEmpty())
        assertEquals("", open.title)
        assertEquals(1, vault.recentlyDeleted.size, "the note waits in Recently deleted")
        assertEquals(item.id, vault.recentlyDeleted.single().id)
    }

    @Test
    fun deleteTellsWhichNoteWentToRecentlyDeletedSoTheUndoBarCanOfferIt() {
        val e = editor()
        e.title = "gone"
        e.close {}
        val item = notes().single()
        var moved: com.cairnlabs.core.format.ObjectId? = null
        editor(item).delete(onMoved = { moved = it }) {}
        assertEquals(item.id, moved)
        assertEquals(item.id, vault.recentlyDeleted.single().id)
    }

    @Test
    fun aDamagedNoteSaysSoAndIsNeverOverwritten() {
        val bad = vault.addItem(
            com.cairnlabs.core.engine.v2.NewItemV2(ItemV2.MEDIA_NOTE, NotePayloadCodec.MIME_TYPE, 1, 1, title = "x", noteKind = NoteKind.TEXT),
            AppVaults.source(byteArrayOf(0x0A, 0x7F)),
            null,
        )
        val e = editor(bad)
        assertEquals(NoteProblem.DAMAGED, e.problem)
        e.body = "typed over it"
        assertFalse(e.changed)
        e.close {}
        assertEquals(bad, notes().single())
    }

    @Test
    fun theListIsNotesOnlyNewestEditFirst() {
        vault.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(10)), null)
        for ((i, text) in listOf("a", "b", "c").withIndex()) {
            now = 1_000L + i
            editor().apply { body = text }.close {}
        }
        val library = NotesLibrary(vault)
        assertEquals(listOf("c", "b", "a"), library.notes.map { it.preview })
        assertEquals(1, com.cairnlabs.core.gallery.GalleryArrange.scope(vault.manifest.items, null).size, "notes are not on the Photos tab")
    }

    @Test
    fun searchNotesByTitleAndPreview() {
        now = 1_000L
        editor().apply { title = "Shopping"; body = "milk, eggs" }.close {}
        now = 2_000L
        editor().apply { title = "Bank"; body = "Branch: Main St" }.close {}
        val library = NotesLibrary(vault)
        val shopping = library.notes.single { it.title == "Shopping" }
        library.setSearch(ItemSearch.terms("eggs"))
        assertEquals(listOf(shopping.id), library.notes.map { it.id })
        assertEquals(2, library.total)
        library.setSearch(ItemSearch.terms("shop"))
        assertEquals(listOf(shopping.id), library.notes.map { it.id })
        library.setSearch(emptyList())
        assertEquals(2, library.notes.size)
    }

    // ---- P18.10: attachments on any note ----

    private fun photo(seed: Int): ItemV2 =
        vault.addItem(AppVaults.photo(addedAt = seed.toLong()), AppVaults.source(AppVaults.content(60, seed)), null)

    @Test
    fun aTextNoteAChecklistAndAJournalEntryKeepTheirAttachments() {
        for (kind in listOf(NoteKind.TEXT, NoteKind.CHECKLIST, NoteKind.JOURNAL)) {
            val a = photo(kind.toInt() * 10 + 1)
            val b = photo(kind.toInt() * 10 + 2)
            val e = editor(kind = kind)
            e.title = "with photos $kind"
            e.attach(listOf(a.id, b.id))
            e.attach(listOf(a.id))
            assertEquals(listOf(a.id, b.id), e.links, "in the order added, once each")
            e.close {}
            val saved = vault.items.single { it.mediaType == ItemV2.MEDIA_NOTE && it.title == "with photos $kind" }
            assertEquals(listOf(a.id, b.id), saved.linkedIds, "kind $kind")
            val reopened = editor(saved)
            assertEquals(listOf(a.id, b.id), reopened.attached().map { it.id })
        }
    }

    @Test
    fun anAttachmentAloneIsAChangeAndTakingOneOffKeepsTheItem() {
        val a = photo(1)
        val e = editor()
        e.attach(listOf(a.id))
        assertTrue(e.changed, "a new note with only an attachment is kept")
        e.close {}
        val saved = notes().single()
        val again = editor(saved)
        again.detach(a.id)
        assertTrue(again.changed)
        again.close {}
        assertTrue(notes().single().linkedIds.isEmpty())
        assertTrue(vault.items.any { it.id == a.id }, "taking it off the note does not delete it")
    }

    @Test
    fun aDeletedAttachmentIsNotShownAndItsLinkGoes() {
        val a = photo(1)
        val b = photo(2)
        val e = editor()
        e.body = "x"
        e.attach(listOf(a.id, b.id))
        e.close {}
        vault.deleteForGood(b.id)
        val saved = notes().single()
        assertEquals(listOf(a.id), saved.linkedIds)
        assertEquals(listOf(a.id), editor(saved).attached().map { it.id })
    }
}
