package com.cairnlabs.core.gallery

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.ui.deleteFailedText
import com.cairnlabs.core.ui.movedToDeletedText
import com.cairnlabs.core.ui.recordingsNotDeletedText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.7: choosing several recordings or notes, and what is done to all of them, with a real vault in memory. */
class ChoosingTest {

    private val now = 1_800_000_000_000L
    private val fs = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2
    private val queued = ArrayList<() -> Unit>()

    /** The vault's worker holds its tasks until [run]. */
    private var hold = false
    private val worker: (() -> Unit) -> Unit = { if (hold) queued += it else it() }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun run() {
        while (queued.isNotEmpty()) queued.removeAt(0)()
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    /** One open vault's lists as the app holds them. */
    private inner class Screen(val v: UnlockedVaultV2 = vault) {
        var busy = false
        val gallery = GalleryModel(v, NoThumbnails, worker, { it() }, { _, _ -> false }, now = { now })
        val audio = AudioLibrary(v, now = { now }, worker = worker)
        val notes = NotesLibrary(v)
        val delete = ChosenDelete(gallery, busy = { busy }) {
            audio.refresh()
            notes.refresh()
        }

        fun undo() = gallery.undoLastDelete { audio.refresh(); notes.refresh() }

        fun audioIds() = audio.groups.flatMap { it.items }.map { it.id }.toSet()
        fun noteIds() = notes.notes.map { it.id }.toSet()
    }

    private fun recording(n: Int, v: UnlockedVaultV2 = vault): ItemV2 = v.addItem(
        NewItemV2(ItemV2.MEDIA_AUDIO, "audio/mp4", createdAt = now - n * 1_000L, addedAt = now, durationMs = 5_000, originalName = "r$n"),
        AppVaults.source(AppVaults.content(60, seed = n)), null,
    )

    private fun note(n: Int, kind: Long = NoteKind.TEXT, v: UnlockedVaultV2 = vault): ItemV2 {
        val e = NoteEditorModel(v, null, kind, worker = { it() }, main = { it() }, clock = { now - n })
        e.title = "n$n"
        e.close {}
        return e.current!!
    }

    private fun item(id: ObjectId) = vault.manifest.items.single { it.id == id }

    @Test
    fun choosingWorksAsOnPhotos() {
        val c = ItemChoice()
        val (a, b) = listOf(ObjectId.random(), ObjectId.random())
        c.start()
        assertTrue(c.choosing && !c.selecting, "Select: choosing, with nothing chosen yet")
        c.toggle(a)
        c.toggle(b)
        assertEquals(setOf(a, b), c.ids)
        c.toggle(a)
        c.toggle(b)
        assertFalse(c.choosing, "taking the last one out ends it")
        c.all(listOf(a, b))
        assertEquals(2, c.ids.size)
        c.keepOnly(setOf(b))
        assertEquals(setOf(b), c.ids)
        c.clear()
        assertFalse(c.choosing)
    }

    @Test
    fun severalRecordingsGoInOneChangeAndOneUndoBringsAllBackWithTheirTimers() {
        val r = List(4) { recording(it) }
        vault.setDeleteAfter(listOf(r[1].id), now + 86_400_000L)
        val s = Screen()
        for (i in 0..2) s.audio.choice.toggle(r[i].id)
        val before = vault.manifest.generation
        s.delete.request(s.audio.choice)
        assertEquals(before + 1, vault.manifest.generation, "one change for all")
        assertEquals(setOf(r[3].id), s.audioIds())
        assertEquals(3, s.gallery.lastDeleted.size)
        assertFalse(s.audio.choice.choosing)
        assertTrue(vault.recentlyDeleted.all { it.deletedAt == now })
        s.undo()
        assertEquals(before + 2, vault.manifest.generation, "one change to bring all back")
        assertEquals(r.map { it.id }.toSet(), s.audioIds())
        assertEquals(now + 86_400_000L, item(r[1].id).deleteAfter)
        assertTrue(s.gallery.lastDeleted.isEmpty())
    }

    @Test
    fun notesAndChecklistsGoAndComeBackTogetherButNeverAJournalEntry() {
        val text = note(1)
        val list = note(2, NoteKind.CHECKLIST)
        val entry = note(3, NoteKind.JOURNAL)
        val s = Screen()
        s.notes.selectAll()
        assertEquals(setOf(text.id, list.id), s.notes.choice.ids)
        s.delete.request(s.notes.choice)
        assertEquals(listOf(entry.id), vault.items.map { it.id })
        s.undo()
        assertEquals(setOf(text.id, list.id), s.noteIds())
    }

    @Test
    fun fiveOrMoreAskFirstAndCancelKeepsTheChoice() {
        List(6) { recording(it) }
        val s = Screen()
        s.audio.selectAll()
        s.delete.request(s.audio.choice)
        assertEquals(6, s.delete.asking)
        assertEquals(6, vault.items.size, "nothing goes before the answer")
        s.delete.cancel()
        assertEquals(6, s.audio.choice.ids.size)
        s.audio.choice.toggle(s.audio.choice.ids.first())
        s.delete.request(s.audio.choice)
        assertEquals(5, s.delete.asking)
        s.delete.confirm()
        assertEquals(0, s.delete.asking)
        assertEquals(1, vault.items.size)
        assertEquals(5, s.gallery.lastDeleted.size)
    }

    @Test
    fun whatIsGoneMeanwhileIsCountedAndUndoRestoresExactlyWhatMoved() {
        val r = List(4) { recording(it) }
        val s = Screen()
        s.audio.selectAll()
        hold = true
        s.delete.request(s.audio.choice)
        // Before the worker gets to it: one is gone for good, one was moved to Recently deleted by something else.
        vault.deleteForGood(r[0].id)
        vault.moveToRecentlyDeleted(listOf(r[1].id), 5L)
        run()
        assertEquals(setOf(r[2].id, r[3].id), s.gallery.lastDeleted.toSet())
        assertEquals(2, s.gallery.deleteFailures)
        assertEquals("2 moved to Recently deleted", movedToDeletedText(s.gallery.lastDeleted.size))
        assertEquals("2 could not be deleted. Try again.", deleteFailedText(s.gallery.deleteFailures))
        s.undo()
        run()
        assertEquals(setOf(r[2].id, r[3].id), s.audioIds(), "the one something else deleted stays deleted")
        assertEquals(5L, item(r[1].id).deletedAt)
    }

    @Test
    fun aDeleteThatMovesNothingSaysSoAndOffersNoUndo() {
        val r = List(2) { recording(it) }
        val s = Screen()
        s.audio.selectAll()
        hold = true
        s.delete.request(s.audio.choice)
        r.forEach { vault.deleteForGood(it.id) }
        run()
        assertEquals(2, s.gallery.deleteFailures)
        assertTrue(s.gallery.lastDeleted.isEmpty())
    }

    @Test
    fun theWordsCountOnlyWhenThereAreSeveral() {
        assertEquals("Moved to Recently deleted", movedToDeletedText(1))
        assertEquals("The recording could not be deleted. Try again.", recordingsNotDeletedText(1))
        assertEquals("3 could not be deleted. Try again.", recordingsNotDeletedText(3))
    }

    @Test
    fun aSecondDeleteWhileOneRunsKeepsItsChoice() {
        val r = List(3) { recording(it) }
        val s = Screen()
        s.audio.choice.toggle(r[0].id)
        hold = true
        s.delete.request(s.audio.choice)
        s.audio.choice.toggle(r[1].id)
        s.delete.request(s.audio.choice)
        assertEquals(setOf(r[1].id), s.audio.choice.ids, "still chosen, to be tried again")
        run()
        assertEquals(listOf(r[0].id), vault.recentlyDeleted.map { it.id })
    }

    @Test
    fun choosingClosesTheRecordingThatPlays() {
        val r = List(2) { recording(it) }
        val s = Screen()
        s.audio.tap(r[0])
        assertEquals(r[0].id, s.audio.open?.id)
        s.audio.choice.start()
        assertNull(s.audio.open, "Select")
        s.audio.tap(r[0])
        assertNull(s.audio.open, "a tap chooses now")
        assertEquals(setOf(r[0].id), s.audio.choice.ids)
        s.audio.choice.clear()
        s.audio.tap(r[1])
        s.audio.choice.toggle(r[1].id)
        assertNull(s.audio.open, "a long press on the one that plays")
        s.audio.choice.clear()
        s.audio.tap(r[1])
        s.audio.selectAll()
        assertNull(s.audio.open)
        s.audio.choice.clear()
        s.audio.tap(r[1])
        s.audio.tap(r[1])
        assertNull(s.audio.open, "a second tap closes it")
        s.audio.tap(r[1])
        vault.moveToRecentlyDeleted(listOf(r[1].id), now)
        s.audio.refresh()
        assertNull(s.audio.open, "gone from the vault: it does not play on without its row")
    }

    @Test
    fun nothingIsDeletedWhileTheRecorderOrTheEditorIsOpen() {
        List(6) { recording(it) }
        val s = Screen()
        s.audio.selectAll()
        s.busy = true
        s.delete.request(s.audio.choice)
        assertEquals(0, s.delete.asking)
        s.busy = false
        s.delete.request(s.audio.choice)
        s.busy = true
        s.delete.confirm()
        assertEquals(6, vault.items.size)
        assertEquals(6, s.audio.choice.ids.size)
    }

    @Test
    fun aRecordingBeingMadeIsNotInTheListAndOneJustSavedIsNotChosen() {
        val r = recording(1)
        val s = Screen()
        val draft = vault.beginItem()
        s.audio.refresh()
        s.audio.selectAll()
        assertEquals(setOf(r.id), s.audio.choice.ids)
        draft.discard()
        recording(2)
        s.audio.refresh()
        assertEquals(setOf(r.id), s.audio.choice.ids)
    }

    /** An edit writes a new item in the note's place: a delete already on its way must not take the new text. */
    @Test
    fun aNoteSavedMeanwhileLeavesTheChoiceAndIsNeverDeletedInItsNewForm() {
        val a = note(1)
        val b = note(2)
        val s = Screen()
        s.notes.selectAll()
        fun edit(item: ItemV2, text: String) =
            NoteEditorModel(vault, item, worker = { it() }, main = { it() }, clock = { now }).apply { title = text }.also { it.close {} }.current!!
        val edited = edit(a, "new words")
        s.notes.refresh()
        assertEquals(setOf(b.id), s.notes.choice.ids)
        s.notes.selectAll()
        hold = true
        s.delete.request(s.notes.choice)
        val again = edit(edited, "newer words")
        run()
        assertEquals(listOf(again.id), vault.items.map { it.id })
        assertEquals(listOf(b.id), s.gallery.lastDeleted)
        assertEquals(1, s.gallery.deleteFailures)
    }

    @Test
    fun severalRecordingsAreStarredInOneChange() {
        val r = List(3) { recording(it) }
        val s = Screen()
        s.audio.choice.toggle(r[0].id)
        s.audio.choice.toggle(r[1].id)
        val before = vault.manifest.generation
        assertFalse(s.audio.allChosenFavourite)
        s.audio.setFavourite(s.audio.choice.ids, true)
        assertEquals(before + 1, vault.manifest.generation)
        assertEquals(setOf(r[0].id, r[1].id), vault.items.filter { it.favourite }.map { it.id }.toSet())
        assertFalse(s.audio.choice.choosing, "done: the choosing ends")
        s.audio.choice.toggle(r[0].id)
        assertTrue(s.audio.allChosenFavourite)
        s.audio.setFavourite(s.audio.choice.ids, false)
        assertFalse(item(r[0].id).favourite)

        s.audio.choice.toggle(r[2].id)
        vault.deleteForGood(r[1].id)
        s.audio.setFavourite(listOf(r[1].id, r[2].id), true)
        assertTrue(s.audio.changeFailed)
        assertFalse(item(r[2].id).favourite, "all or none")
        assertEquals(setOf(r[2].id), s.audio.choice.ids, "still chosen, to be tried again")
    }

    @Test
    fun deleteAfterTakesAllThatIsChosen() {
        val made = listOf(recording(1), recording(2), note(3), note(4, NoteKind.CHECKLIST))
        val s = Screen()
        val timers = TimerActions(vault, now = { now })
        for (chosen in listOf({ s.audio.selectAll(); s.audio.chosenItems }, { s.notes.selectAll(); s.notes.chosenItems })) {
            timers.entries(chosen()).single { it.first == TimerActions.DELETE_AFTER }.second!!()
            timers.set(Timers.Preset.WEEK)
        }
        assertTrue(made.all { item(it.id).deleteAfter == now + 7 * Timers.DAY_MS })
    }

    @Test
    fun onlyWhatIsShownIsChosen() {
        val r = List(3) { recording(it) }
        note(4)
        val list = note(5, NoteKind.CHECKLIST)
        val s = Screen()
        s.audio.setSearch(ItemSearch.terms("r1"))
        s.audio.selectAll()
        assertEquals(setOf(r[1].id), s.audio.choice.ids)
        s.audio.setSearch(ItemSearch.terms("r2"))
        assertFalse(s.audio.choice.choosing, "hidden by the search: no longer chosen")
        s.notes.selectAll()
        s.notes.setShow(com.cairnlabs.core.notes.NotesShow.CHECKLISTS)
        assertEquals(setOf(list.id), s.notes.choice.ids)
    }

    @Test
    fun aLockBeforeTheDeleteRunsDeletesNothingAndForgetsAll() {
        List(6) { recording(it) }
        note(9)
        val s = Screen()
        s.audio.selectAll()
        s.notes.selectAll()
        s.audio.tap(s.audio.groups.first().items.first())
        s.delete.request(s.audio.choice)
        hold = true
        s.delete.confirm()
        lock(s)
        run()
        assertForgotten(s)
        vault = AppVaults.open(fs)
        assertEquals(7, vault.items.size)
        assertTrue(vault.recentlyDeleted.isEmpty())
    }

    @Test
    fun aLockTakesAWaitingUndoAndAnOpenQuestion() {
        List(8) { recording(it) }
        val s = Screen()
        s.audio.choice.toggle(s.audio.groups.first().items.first().id)
        s.delete.request(s.audio.choice)
        assertEquals(1, s.gallery.lastDeleted.size)
        s.audio.selectAll()
        s.delete.request(s.audio.choice)
        assertEquals(7, s.delete.asking)
        lock(s)
        assertForgotten(s)
        s.undo()
        vault = AppVaults.open(fs)
        assertEquals(1, vault.recentlyDeleted.size, "what was deleted before the lock stays deleted")
    }

    /** As `GalleryParts.locked`, inside the lock. */
    private fun lock(s: Screen) {
        vault.lock()
        s.gallery.locked()
        s.audio.locked()
        s.notes.locked()
        s.delete.cancel()
    }

    private fun assertForgotten(s: Screen) {
        assertFalse(s.audio.choice.choosing || s.notes.choice.choosing || s.gallery.choosing)
        assertNull(s.audio.open)
        assertEquals(0, s.delete.asking)
        assertTrue(s.gallery.lastDeleted.isEmpty())
        assertNull(s.gallery.lastMoved)
    }

    @Test
    fun aDecoyDoesTheSame() {
        val pin = "4821".encodeToByteArray()
        AppVaults.phrase().use { vault.setUpDecoy(pin, it, AppVaults.hardware) }
        VaultStoreV2(fs).unlock(pin, AppVaults.hardware).use { decoy ->
            fun story(v: UnlockedVaultV2): List<Any> {
                val n = List(5) { note(it, v = v) }
                recording(1, v)
                val s = Screen(v)
                val seen = ArrayList<Any>()
                s.notes.selectAll()
                s.delete.request(s.notes.choice)
                seen += s.delete.asking
                s.delete.confirm()
                seen.addAll(listOf(s.gallery.lastDeleted.size, s.gallery.deleteFailures, v.items.size, movedToDeletedText(s.gallery.lastDeleted.size)))
                s.undo()
                seen.addAll(listOf(s.noteIds() == n.map { it.id }.toSet(), v.recentlyDeleted.size))
                return seen
            }
            val real = story(vault)
            assertEquals(listOf<Any>(5, 5, 0, 1, "5 moved to Recently deleted", true, 0), real)
            assertEquals(real, story(decoy))
        }
    }
}
