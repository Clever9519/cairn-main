package com.cairnlabs.core.find

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.ui.VaultTab
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P16.3b: the search matcher and the shared search text. */
class ItemSearchTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun make(type: Long, mime: String, caption: String = "", name: String = "", title: String = "", preview: String = "") =
        ItemV2(ObjectId.random(), ObjectId.random(), type, mime, 10, 1, 1, caption = caption, originalName = name, title = title, preview = preview)

    private fun photo(caption: String = "") = make(ItemV2.MEDIA_PHOTO, "image/jpeg", caption = caption)
    private fun video(caption: String = "") = make(ItemV2.MEDIA_VIDEO, "video/mp4", caption = caption)
    private fun file(name: String = "", caption: String = "") = make(ItemV2.MEDIA_FILE, "application/pdf", caption = caption, name = name)
    private fun note(title: String = "", preview: String = "") = make(ItemV2.MEDIA_NOTE, "text/plain", title = title, preview = preview)
    private fun recording(name: String = "") = make(ItemV2.MEDIA_AUDIO, "audio/mp4", name = name)

    @Test fun termsAreLowerCaseWords() = assertEquals(listOf("passport", "2024"), ItemSearch.terms("  Passport   2024 "))

    @Test
    fun blankQueryHasNoTerms() {
        assertEquals(emptyList(), ItemSearch.terms("   "))
        assertEquals(emptyList(), ItemSearch.terms(""))
    }

    @Test fun noTermsMatchesEverything() = assertTrue(ItemSearch.matches(photo(caption = ""), emptyList()))

    @Test fun matchesNoteCaseInsensitive() = assertTrue(ItemSearch.matches(photo(caption = "Passport scan"), ItemSearch.terms("PASSPORT")))

    @Test
    fun everyWordMustAppearAcrossFields() {
        val f = file(name = "tax-2024.pdf", caption = "for the accountant")
        assertTrue(ItemSearch.matches(f, ItemSearch.terms("accountant 2024")))
        assertFalse(ItemSearch.matches(f, ItemSearch.terms("accountant 2023")))
    }

    @Test
    fun matchesNoteTitleAndPreview() {
        val n = note(title = "Shopping", preview = "milk, eggs")
        assertTrue(ItemSearch.matches(n, ItemSearch.terms("eggs")))
        assertTrue(ItemSearch.matches(n, ItemSearch.terms("shop")))
    }

    @Test fun matchesLabel() = assertTrue(ItemSearch.matches(recording(name = ""), ItemSearch.terms("14 nov"), label = "Recording 14 Nov, 21:14"))

    @Test fun accentsAreNotFolded() = assertFalse(ItemSearch.matches(photo(caption = "été"), ItemSearch.terms("ete")))

    @Test fun upperCaseAccentsMatch() = assertTrue(ItemSearch.matches(photo(caption = "ÉTÉ"), ItemSearch.terms("été")))

    @Test
    fun aWordDoesNotMatchAcrossTwoFields() {
        val f = file(name = "tax", caption = "return")
        assertFalse(ItemSearch.matches(f, ItemSearch.terms("taxreturn")))
    }

    @Test
    fun countsPerTab() {
        val items = listOf(photo(caption = "red"), video(caption = "red"), file(name = "red.pdf"), note(title = "red"), recording(name = "blue"))
        assertEquals(
            mapOf(VaultTab.PHOTOS to 2, VaultTab.AUDIO to 0, VaultTab.FILES to 1, VaultTab.NOTES to 1),
            ItemSearch.counts(items, ItemSearch.terms("red")) { "" },
        )
    }

    @Test
    fun closingTheSearchClearsTheTextForEveryTab() {
        val s = VaultSearch()
        s.openSearch()
        s.query = "pier"
        assertTrue(s.open)
        s.close()
        assertFalse(s.open)
        assertEquals("", s.query)
        assertFalse(s.active)
    }

    @Test
    fun vaultSearchActiveOnlyWithWords() {
        val s = VaultSearch()
        s.query = "  "
        assertFalse(s.active)
        s.query = "a"
        assertTrue(s.active)
    }

    // ---- Late answers of the search by what is in photos (review fix 2026-12-26) ----

    private fun hits(word: String) = com.cairnlabs.core.smart.photo.MeaningHits(listOf(word), listOf(ObjectId.random()))

    @Test
    fun onlyTheLatestSearchInPhotosIsUsed() {
        try {
            val dog = ItemSearch.askMeaning()
            val cat = ItemSearch.askMeaning()
            assertTrue(ItemSearch.answerMeaning(cat, hits("cat")))
            assertFalse(ItemSearch.answerMeaning(dog, hits("dog")), "the older one comes last")
            assertEquals(listOf("cat"), ItemSearch.meaning?.terms)

            // A category or a person opened meanwhile, and a search that ended.
            val typed = ItemSearch.askMeaning()
            val opened = hits("dogs")
            ItemSearch.meaning = opened
            assertFalse(ItemSearch.answerMeaning(typed, null))
            assertTrue(ItemSearch.meaning === opened)
            val left = ItemSearch.askMeaning()
            ItemSearch.forgetAsked()
            assertFalse(ItemSearch.isWanted(left))
            assertFalse(ItemSearch.answerMeaning(left, hits("sea")))
            assertTrue(ItemSearch.meaning === opened)
        } finally {
            ItemSearch.meaning = null
        }
    }

}
