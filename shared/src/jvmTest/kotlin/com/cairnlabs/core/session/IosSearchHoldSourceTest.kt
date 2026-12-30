package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The third review of Search (2026-12-29), where it lies in Swift or the iOS Kotlin; the rest is `IphoneSearchHoldTest`. */
class IosSearchHoldSourceTest {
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

    /** The next photo takes the place of one that leaves while Delete is asked: it must not be hit. */
    @Test
    fun theViewersQuestionsActOnThePhotoTheyWereAskedOn() {
        val viewer = swift("Photos/ViewerScreen.swift")
        assertTrue("@State private var deleteKey: String?" in viewer && "@State private var dateFor: KeyTarget?" in viewer)
        val dialog = viewer.substringAfter(".confirmationDialog(deleteTitle(viewer)").substringBefore("} message:")
        assertTrue("presenting: deleteKey" in dialog && "{ key in" in dialog)
        for (act in listOf("tab.delete(key: key)", "tab.removeFromAlbum(itemKey: key)", "who.who.takeOutHere(key: key)", "deleted.deleteNow(key: key)")) {
            assertTrue(act in dialog, act)
        }
        assertFalse("selection" in dialog.substringAfter("{ key in"))
        val date = viewer.substringAfter(".sheet(item: \$dateFor)").substringBefore("\n        }\n")
        assertTrue("tab.setTimerDate(keys: [target.key]" in date)
        val change = viewer.substringAfter(".onChange(of: keys) { old, new in").substringBefore("guard !new.contains(selection)")
        assertTrue("deleteKey = ViewerAsk.shared.still(asked: deleteKey, keys: new)" in change && "ViewerAsk.shared.still(asked: dateFor?.key, keys: new) == nil" in change)
    }

    @Test
    fun anAlbumsSearchButtonOpensSearchHeldToIt() {
        val screen = swift("Photos/PhotosScreen.swift").substringAfter("private struct GridSearch").substringBefore("\n}\n")
        assertTrue("if inAlbum, let searchAlbum { searchAlbum.open() } else { searching = true }" in screen)
        val home = swift("Photos/PhotosHome.swift")
        assertTrue("search.session.holdTo(photos: box.tab)" in home)
        val tab = ios("IosSearch.kt").substringAfter("class IosSearchTab internal").substringBefore("\n}\n")
        assertTrue("search.holdOver(photos)" in tab && "starts++" in tab.body("fun holdTo(photos: IosPhotosTab) {"))
        val page = swift("Search/SearchPage.swift")
        assertTrue("fix?.session.takeOut(keys: keys)" in page, "This Isn't Nina, or Not in Dogs, for what is chosen")
        assertTrue("box.session.starts" in page)
        assertTrue("!place.smart" in swift("Search/SearchMenus.swift"), "nothing of an own album for a person")
        assertTrue("if section.album { taps.smart(section.key) } else { search.seeAll(key: section.key) }" in swift("Search/SearchResultsView.swift"))
    }

    @Test
    fun seePhotosInsideAnAlbumFromSearchKeepsTheWayBack() {
        val gallery = ios("IosGallery.kt")
        assertTrue("{ host.openSmartAlbum(it, albumBack.takeIf { model.openSmart != null }) }" in gallery)
    }

    @Test
    fun closingTheTabLetsGoOfWhatALockLetsGoOf() {
        val tab = ios("IosGallery.kt").substringAfter("class IosPhotosTab internal").substringBefore("\n}\n")
        val close = tab.body("    fun close() {")
        assertTrue(close.indexOf("closed = true") in 0 until close.indexOf("forget()"))
        assertTrue(close.indexOf("forget()") < close.indexOf("model.dispose()"))
        // The camera's own tab closing is not what a "Largest" asked meanwhile is dropped by.
        val forget = tab.body("private fun forget() {")
        assertTrue("if (!closed) LargestAsk.due = false" in forget)
        // Nor are the order, the filter and the people, which every gallery of the open vault shares.
        assertTrue("if (!closed || vault.isLocked) model.locked()" in forget)
    }

    @Test
    fun theMonthsAreThePhotosTabsOwnHeader() {
        assertTrue("struct MonthLine: View" in swift("Photos/PhotosScreen.swift"))
        assertEquals(1, Regex("MonthLine\\(").findAll(swift("Photos/PhotosScreen.swift")).count())
        assertTrue("MonthLine(" in swift("Search/SearchResultsView.swift"))
    }
}
