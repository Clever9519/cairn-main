package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Choosing in Search over new words and a filter, where it lies in Swift; the rest is `IphoneSearchChoiceTest`. */
class IosSearchChoiceSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val page by lazy { code("iosApp/Cairn/Search/SearchPage.swift") }

    /** The filter's button stands in the bar while choosing too, or no filter could change under a choice. */
    @Test
    fun theFilterIsThereWhileChoosing() {
        val choosing = page.substringAfter("private var bar: some ToolbarContent {").substringAfter("if selecting {").substringBefore("ToolbarItemGroup(placement: .bottomBar)")
        assertTrue("SearchFilterMenu(box: results, columns: columns) { showDates = true }" in choosing)
        assertTrue("Button(W.DONE)" in choosing)
    }

    /** Before Delete and before Share, which cannot be taken back; the other tabs' questions stay as they are. */
    @Test
    fun theQuestionsSayWhatIsNotOnThePage() {
        assertTrue("first: { results?.session.notOnPage(keys: \$0, columns: columns) }" in page)
        assertTrue("onDeleted: onDeleted, first: first" in page)
        val flows = code("iosApp/Cairn/Tabs/ItemFlows.swift").substringAfter("struct ItemFlows: ViewModifier {").substringBefore("struct ProgressCard")
        assertTrue("Text(said(share, actions.shareLines))" in flows && "Text(said(delete, W.KEPT_30_DAYS))" in flows)
        assertTrue("var first: ([String]) -> String? = { _ in nil }" in flows)
        val share = flows.substringAfter("actions.shareTitle(").substringBefore("message:")
        assertTrue("Button(W.SHARE)" in share && "Button(W.CANCEL, role: .cancel)" in share)
        assertTrue("com.cairnlabs.core.find.itemsUnder(vault, keys)" in code("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosItemActions.kt"))
    }

    /** The tab bar goes while choosing, and the field may go with it: it stands at the top then. */
    @Test
    fun theFieldIsThereWhileChoosing() {
        assertTrue(".toolbar(selecting ? .hidden : .automatic, for: .tabBar)" in page)
        assertTrue(".searchable(text: \$text, placement: selecting ? .navigationBarDrawer(displayMode: .always) : .automatic," in page)
    }

    /** The title's count, the questions and the bar's actions have the one list: all that is chosen. */
    @Test
    fun theCountAndTheActionsAreOfOneList() {
        assertTrue("W.selected(count: Int32(chosen.count))" in page)
        assertTrue("private var chosen: [String] { results?.session.chosenKeys(columns: columns) ?? [] }" in page)
        val bar = page.substringAfter("private var choosingBar: some View {").substringBefore("\n    }\n")
        assertTrue("let keys: [String] = chosen" in bar)
        for (act in listOf("share = keys", "delete = keys", "setFavourite(keys: keys", "addAlbum(keys: keys", "MoveTarget(keys: keys)")) assertTrue(act in bar, act)
    }

    /** A photo chosen elsewhere never was in Dogs: "Not in Dogs" must not be written down for it. */
    @Test
    fun aCorrectionIsOnlyForThoseInThePersonOrCategory() {
        val smart = page.substringAfter("if let held, held.smart {").substringBefore("if let held, !held.folder, !held.smart")
        val narrowed = smart.indexOf("let keys: [String] = search.inPlace(keys: chosen)")
        assertTrue(narrowed in 0 until smart.indexOf("takeOutTitle(keys: keys)"))
        assertTrue(narrowed < smart.indexOf("takeOut(keys: keys)"))
        assertTrue("!held.smart, !search.inPlace(keys: keys).isEmpty" in page && "held.folder, !search.inPlace(keys: keys).isEmpty" in page)
        assertFalse("clearChosen" in code("shared/src/iosLogic/kotlin/com/cairnlabs/core/find/IphoneSearch.kt"))
    }
}
