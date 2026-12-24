package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P36.13: in a wide window another note or tab can be tapped beside an open note; nothing typed is lost by it. */
class NoteBesideTheListTest {
    private lateinit var vault: UnlockedVaultV2
    private val work = ArrayDeque<() -> Unit>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    private fun editor(kind: Long) = NoteEditorModel(vault, null, kind, worker = { work += it }, main = { it() }, clock = { 1_000L })

    private fun notes() = vault.items.filter { it.mediaType == ItemV2.MEDIA_NOTE }

    @Test
    fun everyKindIsSavedBeforeTheNextOneOpens() {
        for ((n, kind) in listOf(NoteKind.TEXT, NoteKind.CHECKLIST, NoteKind.JOURNAL).withIndex()) {
            var next = false
            val open = editor(kind).apply {
                title = "Kept $n"
                if (kind == NoteKind.CHECKLIST) rows[0].text = "Row" else body = "Typed"
            }
            open.closeFully({ vault.isLocked }) { next = true }
            assertTrue(!next && notes().size == n, "not before it is saved")
            work.removeFirst()()
            assertTrue(next)
            assertEquals(n + 1, notes().size)
            assertTrue(notes().any { it.title == "Kept $n" })
        }
    }

    @Test
    fun whatIsTypedDuringTheSaveIsSavedToo() {
        var closed = 0
        val open = editor(NoteKind.TEXT).apply { body = "One" }
        open.closeFully({ vault.isLocked }) { closed++ }
        open.body = "One two"
        work.removeFirst()()
        assertEquals(0, closed)
        work.removeFirst()()
        assertEquals(1, closed)
        assertEquals("One two", NoteReader.read(vault, notes().single()).body)
    }

    @Test
    fun aNoteThatCouldNotBeSavedStaysOpen() {
        var closed = false
        val open = editor(NoteKind.TEXT).apply { body = "Text" }
        open.closeFully({ vault.isLocked }) { closed = true }
        vault.close()
        work.removeFirst()()
        assertTrue(!closed && work.isEmpty())
        assertEquals(NoteProblem.LOCKED, open.problem)
    }

    @Test
    fun anUnchangedNoteClosesAtOnce() {
        var closed = false
        editor(NoteKind.TEXT).closeFully({ vault.isLocked }) { closed = true }
        assertTrue(closed && work.isEmpty() && notes().isEmpty())
    }
}
