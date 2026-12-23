package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** P33.12: a note whose editor has closed is never saved again, now empty, when the app leaves (the host still knows it). */
class ClosedNoteTest {
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun editor(item: ItemV2?) =
        NoteEditorModel(vault, item, NoteKind.TEXT, worker = { it() }, main = { it() }, clock = { 1_000L })

    private fun note(): ItemV2 = vault.items.single { it.mediaType == ItemV2.MEDIA_NOTE }

    @Test
    fun aClosedNoteWithAnAttachmentKeepsItsText() {
        var given = false
        val file = vault.addItem(
            NewItemV2(mediaType = ItemV2.MEDIA_FILE, mimeType = "text/plain", createdAt = 1, addedAt = 1, originalName = "a.txt"),
            ByteSource { into -> if (given) -1 else { given = true; into[0] = 65; 1 } },
            null,
        )
        editor(null).apply {
            title = "Passport"
            body = "In the blue folder"
            attach(listOf(file.id))
            close {}
        }
        val saved = note()

        // Opened, read, closed; then the app goes to the background and the host asks for a last save.
        val again = editor(saved)
        again.close {}
        again.clear()
        assertFalse(again.saveNow {})

        val after = note()
        assertEquals("Passport", after.title)
        assertEquals("In the blue folder", NoteReader.read(vault, after).body)
        assertEquals(listOf(file.id), after.linkedIds)
    }
}
