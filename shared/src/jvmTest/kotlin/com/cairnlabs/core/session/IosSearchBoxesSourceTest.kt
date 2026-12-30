package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A `SessionBox` left open keeps its Kotlin session, with the names in it, for as long as the app runs: its watch is
 * registered with every snapshot (fifth review of Search, 2026-12-29). Read as text; what the search itself lets go of is
 * `IphoneSearchCloseTest`.
 */
class IosSearchBoxesSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val app = root.resolve("iosApp/Cairn")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val pages: Map<String, String> by lazy {
        app.walkTopDown().filter { it.extension == "swift" }.associate { it.relativeTo(app).invariantSeparatorsPath to code(it) }
    }

    private fun String.body(start: String): String {
        assertTrue(start in this, start)
        return substringAfter(start).substringBefore("\n    }\n")
    }

    private fun closes(text: String, name: String) = Regex("(?<![\\w.])$name\\??\\.close\\(\\)").findAll(text).count()

    /** A box whose session is closed elsewhere must be closed all the same: only that ends its watch. */
    @Test
    fun aBoxThatLeavesItsSessionToAnotherIsStillClosed() {
        val made = Regex("(\\w+) = SessionBox\\([^\\n]*close: \\{\\}\\)")
        var seen = 0
        for ((name, text) in pages) for (m in made.findAll(text)) {
            assertTrue(closes(text, m.groupValues[1]) > 0, "$name: ${m.groupValues[1]} is never closed")
            seen++
        }
        assertTrue(seen >= 9, "$seen")
    }

    /** Every box over a part of the Search session is made in one place and closed there, each once. */
    @Test
    fun everyPartOfSearchIsClosedOnce() {
        val parts = pages.getValue("Search/SearchParts.swift")
        val made = Regex("(\\w+) = SessionBox\\(").findAll(parts).map { it.groupValues[1] }.toList()
        assertEquals(listOf("results", "found", "files", "notes", "audio", "photos", "fix").sorted(), made.sorted())
        assertEquals(made.size, Regex("SessionBox\\(").findAll(parts).count())
        val close = parts.body("func close() {")
        for (name in made) assertEquals(1, closes(close, name), name)
        // The page itself makes only what it opens over itself, whose session it ends with the box.
        val page = pages.getValue("Search/SearchPage.swift")
        assertFalse("close: {})" in page)
        assertTrue("let parts: SearchParts" in page)
        assertEquals(2, Regex("SessionBox\\(").findAll(page).count())
        assertEquals(2, Regex("SessionBox\\([^\\n]*close: \\{ made\\.close\\(\\) \\}\\)").findAll(page).count())
        assertEquals(1, closes(page.body("private func closeEditor(now: Bool = false) {"), "closing"))
        assertTrue(".onDisappear { box.close() }" in pages.getValue("Smart/ShownTextScreen.swift"))
    }

    /** By the tabs' view, which a lock takes away also while another tab is up over Search. */
    @Test
    fun theTabsViewMakesThePartsWithTheSessionAndEndsThemWithIt() {
        assertEquals(listOf("Photos/PhotosHome.swift"), pages.filterValues { Regex("(?<!class )\\bSearchParts\\(").containsMatchIn(it) }.keys.toList())
        val home = pages.getValue("Photos/PhotosHome.swift")
        assertEquals(1, Regex("\\bSearchParts\\(").findAll(home).count())
        val open = home.body("private func openSearch() -> SessionBox<IosSearchTab>? {")
        assertTrue("if let search { return search }" in open && "searchParts = SearchParts(made)" in open)
        val gone = home.substringAfter("        .onDisappear {").substringBefore("\n        }\n")
        assertTrue("searchParts?.close()" in gone && "searchParts = nil" in gone)
        assertTrue("search?.close()" in gone && "search = nil" in gone)
        assertEquals(1, closes(home, "searchParts"))
        assertFalse("parts.close()" in pages.getValue("Search/SearchPage.swift"))
    }

    /** The Notes tab lets go of its titles and its entries as it closes, also when that is before the lock is done. */
    @Test
    fun theNotesTabLetsGoOfItsLists() {
        val tab = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosNotesTab.kt"))
            .substringAfter("class IosNotesTab internal").substringBefore("\n}\n")
        val close = tab.body("    fun close() {")
        assertTrue("notes = null" in close && "journal = null" in close && "selection = emptySet()" in close)
        assertTrue("private var notes: NotesLibrary? = host.newNotesLibrary(vault)" in tab)
        assertTrue("private var journal: JournalLibrary? = host.newJournalLibrary(vault)" in tab)
    }

    /** The Photos tab's corrections: a lock with a photo or a sheet up over the grid ends their watch too. */
    @Test
    fun theCorrectionsOfThePhotosTabCloseWithTheTab() {
        val home = pages.getValue("Photos/PhotosHome.swift")
        val box = home.substringAfter("final class PhotosBox {").substringBefore("\n}\n")
        assertTrue("fix = SessionBox(made," in box)
        assertEquals(1, closes(box.body("func close() {"), "fix"))
        assertEquals(2, Regex("PhotosScreen\\(gallery: gallery, tab: tab, watch: watch, fix: fix,").findAll(home).count())
        val screen = pages.getValue("Photos/PhotosScreen.swift")
        assertTrue("let fix: SessionBox<IosCorrections>?" in screen && "openCorrections" !in screen && "fix = " !in screen.replace("let fix = ", ""))
    }

    /** One Undo bar at a time, as on Photos: a delete's bar takes the place of a correction's. */
    @Test
    fun aNewUndoTakesThePlaceOfACorrections() {
        val page = pages.getValue("Search/SearchPage.swift")
        assertTrue("fix?.session.otherUndoShown()" in page.body("private var undoBars: some View {"))
        val texts = page.body("private var undoTexts: [String] {")
        for (part in listOf("photos?.session", "notes?.session.actions", "files?.session.actions", "audio?.session.actions", "found?.session.actions"))
            assertTrue("$part.undoText" in texts, part)
    }
}
