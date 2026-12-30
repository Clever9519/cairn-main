package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The findings of the second review of Search (2026-12-29) that lie in Swift or the iOS Kotlin, read as text; the rest are
 * `IphoneListedTest` and `IphoneSearchReviewTest`.
 */
class IosSearchReviewSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private fun swift(name: String) = code("iosApp/Cairn/$name")
    private fun ios(name: String) = code("shared/src/iosMain/kotlin/com/cairnlabs/core/session/$name")
    private fun String.body(start: String): String {
        assertTrue(start in this, start)
        return substringAfter(start).substringBefore("\n    }\n")
    }

    /** What acts on Search's photos never asks the grid, which leaves out those in albums and cuts its selection. */
    @Test
    fun theActionsOverSearchGoThroughWhatIsListed() {
        val tab = ios("IosGallery.kt").substringAfter("class IosPhotosTab internal").substringBefore("\n}\n")
        assertTrue("listed.addToAlbum(target.id, itemKey)" in tab.body("fun addToAlbum(albumKey: String, itemKey: String) {"))
        assertTrue("listed.createAlbum(name, withSelection, itemKey)" in tab.body("fun createAlbum(name: String, withSelection: Boolean, itemKey: String): String? {"))
        assertTrue("listed.chosenKeys" in tab.substringAfter("val selectedKeys: List<String>").substringBefore("\n\n"))
        assertTrue("listed.item(key)" in tab.body("internal fun item(key: String): ItemV2? {"))
        assertTrue("listed.clear()" in tab.body("private fun forget() {"), "a lock drops it")
        val edit = tab.body("fun openEditor(")
        assertTrue(edit.indexOf("listed.edited(key, saved.id.toHex())") in 0 until edit.indexOf("model.refresh()"), "before the viewer reads its list again")
        assertFalse("model.toggle(it.id) }" in tab.body("fun chooseListed("), "nothing is chosen in the grid's own selection")
    }

    @Test
    fun whoIsThisAsksTheTabAndSeePhotosOpensTheAlbum() {
        val who = ios("IosWho.kt")
        assertFalse("model.items" in who, "the grid shows no photo that is in an album")
        assertFalse("askPhotosSearch" in who, "nothing depends on a tab's search field")
        assertTrue("OpenAlbum.Person(person)" in who)
        assertTrue("itemFor = ::item" in ios("IosGallery.kt"))
        val search = ios("IosSearch.kt").substringAfter("class IosSearchTab internal").substringBefore("\n}\n")
        assertTrue("photos.seeAlbum = ::openAlbum" in search && "leaves++" in search, "from Search it comes back to Search")
        assertTrue("search?.session.leaves" in swift("Photos/PhotosHome.swift"), "Search steps aside, also over Photos, where no tab changes")
        // An album open in Photos gives way too.
        val take = swift("Photos/PhotosScreen.swift").body("private func takeSmartAlbum() {")
        assertFalse("!inAlbum" in take.substringBefore("Task {"))
    }

    @Test
    fun whatFailsIsSaidOnSearchToo() {
        val said = swift("Search/SearchPage.swift").substringAfter("private struct SearchPhotoProblem").substringBefore("\n}\n")
        assertTrue("photos?.watch.tick" in said && "photos?.session.problem" in said && "photos?.session.dismissProblem()" in said)
        assertTrue("SearchPhotoProblem(photos: photos, active: viewing == nil && addToAlbum == nil" in swift("Search/SearchPage.swift"))
    }

    /** `KotlinWatch.swift`: what a kept closure draws is drawn again only if it reads the tick itself. */
    @Test
    fun whatAKeptClosureDrawsReadsTheTickItself() {
        for (file in listOf("Search/SearchResultsView.swift", "Search/SearchJournal.swift")) {
            assertTrue(Regex("ScrollViewReader \\{ scroll in\\s+Watched\\(box\\.watch\\) \\{").containsMatchIn(swift(file)), file)
        }
        val results = swift("Search/SearchResultsView.swift")
        for (name in listOf("photo(_ key: String, columns: Int32)", "found(_ row: IphoneSearchRow)", "head(_ section: IphoneSearchSection)")) {
            assertTrue(results.body("private func $name -> some View {").trimStart().startsWith("let _ = box.watch.tick"), name)
        }
        val questions = swift("Search/SearchPage.swift").substringAfter("private struct SearchFileQuestions").substringBefore("\n}\n")
        assertTrue("let _ = files?.watch.tick" in questions)
    }

    @Test
    fun whatATabsSearchCanDoSearchCan() {
        val page = swift("Search/SearchPage.swift")
        val bar = page.substringAfter("var choosingBar: some View {").substringBefore("\n    }\n")
        assertTrue("!held.folder" in bar && "W.REMOVE_FROM_ALBUM" in bar, "several photos out of the album held to")
        assertTrue("W.SELECT_NONE" in page && "W.SELECT_ALL" in page)
        assertTrue("setJournalShow(index:" in page && "journalWithAttachments" in page)
        val menus = swift("Search/SearchMenus.swift")
        assertTrue(Regex("if kind == \"audio\", showsText \\{\\s+Button\\(S\\.SHOW_TEXT").containsMatchIn(menus))
        assertTrue("ShownTextScreen(box: \$0)" in page && "openTranscript(key: key)" in page)
        assertTrue("W.ZOOM_IN" in menus && "W.ZOOM_OUT" in menus, "the grid's menu has them for who cannot pinch")
        assertTrue("tab.inListedAlbum" in swift("Photos/ViewerScreen.swift"), "the viewer's question offers it in an album")
    }

    @Test
    fun seeAllHasItsWayBackInTheBarAndForVoiceOver() {
        val page = swift("Search/SearchPage.swift")
        assertTrue("Button(\"Results\", systemImage: \"chevron.backward\")" in page.substringAfter("private var bar: some ToolbarContent {"))
        val results = swift("Search/SearchResultsView.swift")
        assertTrue(".accessibilityAction(.escape) { _ = search.leaveAll() }" in results)
        assertFalse("\"Results\"" in results, "not in the list, where it scrolls away")
    }

    /** The work on the main thread for one tile does not grow with the vault. */
    @Test
    fun aTilesItemIsLookedUpNotSearchedFor() {
        val search = ios("IosSearch.kt").substringAfter("class IosSearch internal").substringBefore("\n}\n")
        assertFalse("vault.items" in search)
        assertTrue("listed::item" in ios("IosGallery.kt").body("fun openViewerOver("))
    }
}
