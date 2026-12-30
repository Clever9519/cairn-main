package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What [ClosedNoteTest] checks for a text note, for the other kinds and ways an editor ends. */
class ClosedNoteKindsTest {
    private lateinit var vault: UnlockedVaultV2
    private lateinit var file: ObjectId

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        var given = false
        file = vault.addItem(
            NewItemV2(mediaType = ItemV2.MEDIA_FILE, mimeType = "text/plain", createdAt = 1, addedAt = 1, originalName = "a.txt"),
            ByteSource { into -> if (given) -1 else { given = true; into[0] = 65; 1 } },
            null,
        ).id
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun editor(item: ItemV2?, kind: Long) =
        NoteEditorModel(vault, item, kind, worker = { it() }, main = { it() }, clock = { 1_000L })

    private fun note(): ItemV2 = vault.items.single { it.mediaType == ItemV2.MEDIA_NOTE }

    /** Opened, read, closed; then the app goes to the background and the host asks for a last save. */
    private fun openCloseAndLeave() {
        val again = editor(note(), NoteKind.TEXT)
        again.close {}
        again.clear()
        assertFalse(again.changed)
        assertFalse(again.saveNow {})
    }

    @Test
    fun aClosedChecklistWithAnAttachmentKeepsItsRows() {
        editor(null, NoteKind.CHECKLIST).apply {
            title = "Trip"
            rows[0].text = "Tickets"
            rows[0].done = true
            addRow().text = "Charger"
            attach(listOf(file))
            close {}
        }
        openCloseAndLeave()
        val after = note()
        assertEquals("Trip", after.title)
        assertEquals(listOf("Tickets" to true, "Charger" to false), NoteReader.read(vault, after).checklist.map { it.text to it.done })
        assertEquals(listOf(file), after.linkedIds)
    }

    @Test
    fun aClosedJournalEntryWithAnAttachmentKeepsItsTextAndDay() {
        editor(null, NoteKind.JOURNAL).apply {
            title = "Beach"
            body = "Warm water"
            moveToDay(20_000)
            attach(listOf(file))
            close {}
        }
        openCloseAndLeave()
        val after = note()
        assertEquals("Beach", after.title)
        assertEquals("Warm water", NoteReader.read(vault, after).body)
        assertEquals(20_000, after.journalDay)
        assertEquals(listOf(file), after.linkedIds)
    }

    @Test
    fun aDeletedNoteIsNotWrittenAgain() {
        editor(null, NoteKind.TEXT).apply {
            title = "Old"
            attach(listOf(file))
            close {}
        }
        val open = editor(note(), NoteKind.TEXT)
        open.delete {}
        assertFalse(open.saveNow {})
    }

    @Test
    fun anOpenNoteIsStillSavedWhenTheAppLeaves() {
        editor(null, NoteKind.TEXT).apply {
            title = "Passport"
            attach(listOf(file))
            close {}
        }
        val open = editor(note(), NoteKind.TEXT)
        open.body = "In the blue folder"
        assertTrue(open.saveNow {})
        assertEquals("In the blue folder", NoteReader.read(vault, note()).body)
    }
}
