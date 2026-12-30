package com.cairnlabs.core.session

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.test.assertTrue

/** Similar photos, the spoken words and Search, read as text (Swift cannot be compiled on a PC): every Kotlin name exists. */
class IosSoundScreensSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private fun swift(path: String) = code(root.resolve("iosApp/Cairn/$path"))

    private fun kotlinClass(file: String, name: String): String = code(ios.resolve(file)).substringAfter("class $name").substringBefore("\n}\n")

    /** Every `receiver.member` in [text] is in [body], a call with the same first label. */
    private fun assertCalls(where: String, text: String, receiver: String, body: String) {
        var seen = 0
        for (m in Regex("(?<![\\w.])${Regex.escape(receiver)}\\??\\.(\\w+)(\\((\\w+):|\\()?").findAll(text.replace(Regex("\"[^\"]*\""), "\"\""))) {
            val member = m.groupValues[1]
            val label = m.groupValues[3]
            val functions = Regex("\\bfun $member\\((\\w*)").findAll(body).map { it.groupValues[1] }.toList()
            val property = Regex("\\bva[lr] $member\\b").containsMatchIn(body)
            assertTrue(functions.isNotEmpty() || property, "$where: $receiver.$member is not in Kotlin")
            if (label.isNotEmpty()) assertTrue(label in functions, "$where: $receiver.$member's first label")
            seen++
        }
        assertTrue(seen > 0, "$where: no $receiver. found")
    }

    /** As on the tabs: a delete ends choosing, the tab bar is away while choosing, and favourites are asked of once. */
    @Test
    fun choosingOnSearchBehavesAsOnTheTabs() {
        val page = swift("Search/SearchPage.swift")
        assertTrue("onDeleted:" in page && "select(on: false)" in page.substringAfter("onDeleted:"), "a delete ends choosing")
        assertTrue(".toolbar(selecting ? .hidden : .automatic, for: .tabBar)" in page)
        val found = kotlinClass("IosFound.kt", "IosFound internal")
        assertTrue("favourite(it)" !in found.substringAfter("fun allFavourite(").substringBefore("\n\n"))
    }

    /** The tabs' view keeps and closes the Search session, as theirs, and the lock ends it whole. */
    @Test
    fun theSearchSessionOutlivesAChangeOfTabAndNotALock() {
        val home = swift("Photos/PhotosHome.swift")
        assertTrue("@State private var search: SessionBox<IosSearchTab>?" in home && "search?.close()" in home)
        val page = swift("Search/SearchPage.swift")
        assertTrue("let box: SessionBox<IosSearchTab>" in page && "gallery.open" !in page, "the page opens no session of its own")
        val tab = kotlinClass("IosSearch.kt", "IosSearchTab internal")
        assertTrue("host.addLockListener { close() }" in tab && "unlisten()" in tab)
        for (part in listOf("search", "found", "files", "notes", "audio")) assertTrue("$part.close()" in tab, part)
    }

    /** What waited for the Photos piece is that piece's own, over what Search found: nothing of it is a copy. */
    @Test
    fun searchUsesThePhotosPiecesParts() {
        val page = swift("Search/SearchPage.swift")
        assertTrue("over: .grid(photos.session, inAlbum: false)" in page, "the viewer with all its actions, Who and Text")
        assertTrue("AddToAlbumSheet(tab: photos.session" in page && "NameAlert(tab: photos.session" in page)
        assertTrue("SmartCorrectionMessages(box: fix" in page && "FilterDatesSheet(dates: results.session.dates)" in page)
        assertTrue("box.session.showAlbum(key: key)" in page && "SearchPhotosPage" !in page, "a person or a category opens as its album")
        val results = swift("Search/SearchResultsView.swift")
        assertTrue("SelectPan(enabled: search.selecting" in results && "MagnifyGesture()" in results && "matchedTransitionSource(id: key, in: zoom)" in results)
        assertTrue("if now > old { searching = true }" in swift("Photos/PhotosHome.swift"), "leaving the album comes back to Search")
        val tab = kotlinClass("IosSearch.kt", "IosSearchTab internal")
        assertTrue("host.openSmartAlbum(of)" in tab && "returns++" in tab && "photos.close()" in tab)
    }

    /** Nothing the Notes tab's search gave is lost: its orders in its words, and its field's Smart search hint. */
    @Test
    fun searchHasTheNotesOrdersAndTheTabsHint() {
        val menus = swift("Search/SearchMenus.swift")
        val notes = swift("Notes/NotesScreen.swift")
        val order = code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/find/IphoneSearch.kt"))
            .substringAfter("enum class IphoneNoteSort").substringBefore(";")
        val words = Regex("\\(\"([^\"]+)\"\\)").findAll(order).map { it.groupValues[1] }.toList()
        assertEquals(3, words.size)
        words.forEachIndexed { i, word -> assertTrue("Text(\"$word\").tag($i)" in notes, word) }
        assertTrue("search.noteSortLabels" in menus && "search.chooseNoteSort(index: Int32(\$0))" in menus)
        val page = swift("Search/SearchPage.swift")
        assertTrue("prompt: gallery.searchPrompt(plain: results?.session.hint ?? W.SEARCH))" in page)
        assertTrue("let _ = results?.watch.tick" in page, "the hint is drawn again as reading goes on")
        val watched = kotlinClass("IosSearch.kt", "IosSearch internal").substringAfter("fun watched()").substringBefore("\n    }")
        for (progress in listOf("photoSearchProgress", "facesProgress", "coloursProgress")) assertTrue("host.$progress" in watched, progress)
    }

    /** A Swift class's members, for [assertCalls]. */
    private fun swiftClass(path: String, name: String): String =
        swift(path).substringAfter("class $name").substringBefore("\n}\n").replace("func ", "fun ")

    private fun iosClass(file: String, name: String): String = kotlinClass(file, "$name internal")

    /** What Search opens, and each part's watch, against the class it really is. */
    @Test
    fun everythingSearchOpensIsReadAndClosedAsItsClassCan() {
        val page = swift("Search/SearchPage.swift")
        val notes = iosClass("IosNotesTab.kt", "IosNotesTab")
        fun opened(text: String, function: String, call: String, by: String, body: String) {
            val made = text.substringAfter("private func $function").substringBefore("\n    }\n")
            assertTrue(Regex("let made = [\\w?.]*$call\\(").containsMatchIn(made), "$function asks $call")
            assertTrue(Regex("fun $call\\(").containsMatchIn(by), call)
            assertCalls(function, made, "made", body)
        }
        opened(page, "openNote(", "openNote", notes, iosClass("IosNotesTab.kt", "IosNoteEditor"))
        opened(page, "showText(", "openTranscript", iosClass("IosAudioTab.kt", "IosAudioTab"), iosClass("IosSmart.kt", "IosShownText"))
        val tab = iosClass("IosSearch.kt", "IosSearchTab")
        assertCalls("openSearch", swift("Photos/PhotosHome.swift").substringAfter("private func openSearch(").substringBefore("\n    }\n"), "made", tab)

        val parts = swift("Search/SearchParts.swift")
        assertCalls("SearchParts", parts, "session", tab)
        assertCalls("SearchParts", parts, "search", iosClass("IosSearch.kt", "IosSearch"))
        assertCalls("SearchParts", parts, "actions", iosClass("IosFound.kt", "IosFound"))
        assertCalls("SearchParts", parts, "fileTab", iosClass("IosFilesTab.kt", "IosFilesTab"))
        assertCalls("SearchParts", parts, "noteTab", notes)
        assertCalls("SearchParts", parts, "audioTab", iosClass("IosAudioTab.kt", "IosAudioTab"))
        assertCalls("SearchParts", parts, "photoTab", iosClass("IosGallery.kt", "IosPhotosTab"))
        val fixes = code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/session/IosCorrections.kt"))
        assertCalls("SearchParts", parts, "made", fixes.substringAfter("class IosCorrections internal").substringBefore("\n}\n"))
    }

    @Test
    fun everyKotlinNameTheScreensUseExists() {
        val audio = kotlinClass("IosAudioTab.kt", "IosAudioTab internal")
        val search = kotlinClass("IosSearch.kt", "IosSearch internal")
        val found = kotlinClass("IosFound.kt", "IosFound internal")
        val similar = kotlinClass("IosSimilar.kt", "IosSimilar internal")

        assertCalls("SimilarSection", swift("Vault/SimilarSection.swift"), "model", similar)
        val spoken = swift("Audio/SpokenWords.swift")
        assertCalls("SpokenWords", spoken, "page", kotlinClass("IosTranscriptPage.kt", "IosTranscriptPage internal"))
        assertCalls("SpokenWords", spoken, "tab", audio)
        assertCalls("RecordingDetail", swift("Audio/RecordingDetail.swift"), "tab", audio)
        assertCalls("SearchRecording", swift("Search/SearchRecording.swift"), "tab", audio)
        assertCalls("SearchResultsView", swift("Search/SearchResultsView.swift"), "search", search)
        val page = swift("Search/SearchPage.swift")
        assertCalls("SearchPage", page.replace("results?.session.", "search.").replace("results.session.", "search."), "search", search)
        val tabs = kotlinClass("IosSearch.kt", "IosSearchTab internal")
        assertCalls("SearchPage", page, "session", tabs.replace("    val ", "val ") + "val search val found val files val notes val audio")
        assertCalls("SearchPage", page.replace("found?.session.", "found.").replace("found.session.", "found."), "found", found + "val session val watch")
        assertCalls("SearchPage", page, "finder", found)
        assertTrue("fun open(gallery: IosGallery)" in tabs, "PhotosHome opens it as IosSearchTab.companion.open(gallery:)")
        val menus = swift("Search/SearchMenus.swift")
        assertCalls("SearchMenus", menus, "search", search)
        assertCalls("SearchMenus", menus, "found", found)
        assertTrue("SmartShortcut(gallery: gallery, typed: text)" in page, "Vault > Smart Search is offered")
        val files = kotlinClass("IosFilesTab.kt", "IosFilesTab internal")
        assertCalls("SearchMenus files", menus, "files", files + "val session val watch")
        assertCalls("SearchJournal", swift("Search/SearchJournal.swift"), "tab", kotlinClass("IosNotesTab.kt", "IosNotesTab internal"))
        val results = swift("Search/SearchResultsView.swift")
        assertTrue(".swipeActions(edge: .trailing)" in results && "taps.swipeDelete(row.key)" in results, "rows swipe to delete")
        assertTrue("swipeDelete: { delete = [\$0] }" in page, "with the question the tabs ask")
        assertTrue("ScanToolSheet(tab: files.session, watch: files.watch)" in menus && "files.openCombine(key: key)" in menus && "files.openSplit(key: key)" in menus)
        assertTrue("FolderPicker(tab: files.session, watch: files.watch, keys: target.keys" in page, "the Files tab's picker, New Folder first")
        val photos = code(ios.resolve("IosGallery.kt")).substringAfter("class IosPhotosTab internal").substringBefore("\nclass ")
        assertCalls("SearchPage photos", page.replace("photos.session.", "tab.").replace("photos?.session.", "tab."), "tab", photos)
        assertCalls("SearchResultsView scroller", swift("Search/SearchResultsView.swift"), "frames", swiftClass("Photos/ShareFlow.swift", "TileFrames"))
    }
}
