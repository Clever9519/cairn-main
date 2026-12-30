package com.cairnlabs.core.find

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.smart.photo.MeaningHits
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Smart search across sections (Owner 2026-12-24): a note's whole text is searched, not only its title and preview. */
class NoteTextSearchTest {
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun note(title: String, body: String): ItemV2 {
        val e = NoteEditorModel(vault, null, NoteKind.TEXT, worker = { it() }, main = { it() }, clock = { 1_763_100_000_000L }, onSaved = {}, onLost = {})
        e.title = title
        e.body = body
        e.close {}
        return vault.items.last { it.mediaType == ItemV2.MEDIA_NOTE }
    }

    @Test
    fun wordsDeepInABodyAreFoundAndEveryWordMustMatch() {
        val long = "x".repeat(400) + " the passport renewal form is in the drawer"
        val a = note("Errands", long)
        val b = note("Shopping", "milk and passport photos")
        assertEquals(setOf(a.id), NoteTextSearch.find(vault, vault.items, listOf("passport", "drawer")))
        assertEquals(setOf(a.id, b.id), NoteTextSearch.find(vault, vault.items, listOf("passport")))
        assertTrue(NoteTextSearch.find(vault, vault.items, emptyList()).isEmpty())
    }

    @Test
    fun aHitJoinsTheSearchOnlyForItsOwnWords() {
        val a = note("Errands", "x".repeat(400) + " drawer")
        val terms = ItemSearch.terms("drawer")
        try {
            ItemSearch.noteText = MeaningHits(terms, setOf(a.id))
            assertTrue(ItemSearch.matches(a, terms))
            assertFalse(ItemSearch.matches(a, ItemSearch.terms("garage")))
        } finally {
            ItemSearch.noteText = null
        }
    }
}
