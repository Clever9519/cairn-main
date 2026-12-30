package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's Photos bridge after Android's groups, sorting and filters, read as text (neither Swift nor the iOS
 * Kotlin runs on a PC). The sums behind them are the shared model's tests.
 * - A tile's identity in the grid is its own, since a photo can stand under two headers; a tap opens its own place.
 * - Emptying Recently Deleted deletes what the question was asked about, and nothing newer.
 * - A person or a category is an album that cannot be renamed, deleted or emptied out as the owner's own.
 * - A lock empties the bridge inside itself.
 */
class IosPhotosBridgeSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun bridge(name: String) = code("shared/src/iosMain/kotlin/com/cairnlabs/core/session/$name")
    private fun swift(name: String) = code("iosApp/Cairn/Photos/$name")

    @Test
    fun tilesAreToldApartByTheirHeaderToo() {
        assertTrue("slot = section + \"|\" + item.id.toHex()" in bridge("IosGallery.kt"))
        val screen = swift("PhotosScreen.swift")
        assertTrue("ForEach(month.tiles, id: \\.slot)" in screen)
        assertFalse("ForEach(month.tiles, id: \\.key)" in screen)
        assertTrue("frames.frames[tile.slot]" in screen)
        assertTrue(".matchedTransitionSource(id: tile.slot, in: zoom)" in screen)
        assertTrue("tab.openViewer(key: tile.key, index: tile.index)" in screen)
        assertTrue("fun openViewer(key: String, index: Int): IosViewer?" in bridge("IosGallery.kt"))
    }

    @Test
    fun emptyingDeletesOnlyWhatWasAsked() {
        assertTrue("fun empty(asked: List<String>) = model.empty(" in bridge("IosGallery.kt"))
        assertFalse("model.empty()" in bridge("IosGallery.kt"))
        val deleted = swift("DeletedScreen.swift")
        val asked = deleted.indexOf("emptyAsked = deleted.tiles.map(\\.key)")
        assertTrue(asked in 0 until deleted.indexOf("askEmpty = true"), "noted as the question is asked")
        assertTrue("deleted.empty(asked: emptyAsked)" in deleted)
    }

    @Test
    fun theFifthOrderAndTheTwoFiltersAreInTheMenu() {
        val screen = swift("PhotosScreen.swift")
        assertTrue("Text(tab.sortLargestLabel).tag(4)" in screen)
        assertTrue("if tab.offersWithNote { Text(tab.withNoteLabel).tag(4) }" in screen)
        assertTrue("if tab.offersOnTimer { Text(tab.onTimerLabel).tag(5) }" in screen)
        val gallery = bridge("IosGallery.kt")
        assertTrue("findShowOf(model.filter).ordinal" in gallery && "findShowFilter(it)" in gallery)
    }

    @Test
    fun onlyAnOwnAlbumIsChangedAsOne() {
        val screen = swift("PhotosScreen.swift")
        assertTrue(Regex("if tab\\.inOwnAlbum \\{\\s+Button\\(W\\.RENAME_ALBUM").containsMatchIn(screen))
        assertTrue(Regex("inAlbum && tab\\.inOwnAlbum \\{\\s+Button\\(W\\.USE_AS_COVER").containsMatchIn(screen))
        assertTrue(Regex("inAlbum && tab\\.inOwnAlbum \\{\\s+Button\\(W\\.REMOVE_FROM_ALBUM").containsMatchIn(screen))
        val gallery = bridge("IosGallery.kt")
        assertTrue("val inAlbum: Boolean get() = model.open != null" in gallery)
        assertTrue("val inOwnAlbum: Boolean get() = model.openAlbumId != null" in gallery)
    }

    @Test
    fun aLockEmptiesTheBridge() {
        val gallery = bridge("IosGallery.kt")
        assertTrue("host.addLockListener { forget() }" in gallery)
        val forget = gallery.substringAfter("private fun forget() {").substringBefore("\n    }\n")
        for (dropped in listOf("monthsMade = emptyList()", "byKey = emptyMap()", "albumsMade = emptyList()", "memories.closePlayer()", "model.locked()")) {
            assertTrue(dropped in forget, dropped)
        }
        assertTrue("endLockWatch()" in gallery)
        // Nothing is read again after it.
        assertTrue("if (closed || vault.isLocked) return emptyList()" in gallery)
        assertTrue("if (closed || vault.isLocked) emptyList() else model.items.mapIndexed" in gallery)
    }

    @Test
    fun theNewPartsReadNothingOfALockedVaultAndKeepNothingElsewhere() {
        val dates = code("shared/src/iosLogic/kotlin/com/cairnlabs/core/session/DateChoice.kt")
        for ((name, text) in listOf("IosFolders.kt", "IosMemories.kt").map { it to bridge(it) } + ("DateChoice.kt" to dates)) {
            assertTrue("vault.isLocked" in text, name)
            for (banned in listOf("println", "NSLog", "NSUserDefaults", "UIPasteboard", "NSFileManager")) {
                assertFalse(banned in text, "$name: $banned")
            }
        }
        val memories = bridge("IosMemories.kt")
        assertTrue("player?.close()" in memories)
        assertTrue("viewer.close()" in memories && "model.closeMemory()" in memories)
    }

    @Test
    fun theFoldersMemoriesAndDatesAreDrawnAndClosed() {
        val screen = swift("PhotosScreen.swift")
        assertTrue("MemoriesRow(tab: tab" in screen && "tab.memories.shows(searching:" in screen)
        assertTrue("MemoryPlayerScreen(box: box" in screen && ".onDisappear { box.close() }" in screen)
        assertTrue("FilterDatesSheet(dates: tab.dates)" in screen)
        assertTrue(".modifier(GridSearch(" in screen, "the search field leaves with one line")
        assertTrue("SmartFolderPages(gallery: gallery, page: \$smartPage, enabled: !inAlbum)" in screen)
        val tiles = swift("AlbumViews.swift")
        assertTrue("box?.close()" in tiles)
        val player = swift("MemoriesViews.swift")
        assertTrue("player.keepAwake(on:" in player && "reduceMotion" in player)
        val memories = bridge("IosMemories.kt")
        assertTrue(memories.indexOf("keepAwake(false)") in 0 until memories.indexOf("viewer.close()"))
    }

    @Test
    fun aNamedPersonOrCategoryAskedForOpensAsItsAlbum() {
        val take = bridge("IosGallery.kt").substringAfter("fun takeAskedSearch(): String? {").substringBefore("\n    }\n")
        assertTrue("model.row.filter { it.smart && it.name.equals(asked, ignoreCase = true) }" in take)
        assertTrue("?: return asked" in take && "model.openAlbum(card)" in take)
    }

    @Test
    fun theLargestAskedForClosesTheAlbumClearsTheSearchAndGoesToTheTop() {
        val gallery = bridge("IosGallery.kt")
        assertTrue("LargestAsk.take()" in gallery)
        val take = gallery.substringAfter("fun takeAskedLargest(): Boolean {").substringBefore("\n    }\n")
        assertTrue("LargestAsk.take()" in take && "model.showLargest()" in take)
        val swift = swift("PhotosScreen.swift").substringAfter("private func takeAskedLargest() {").substringBefore("\n    }\n")
        assertTrue("tab.closeAlbumIfLargestAsked()" in swift)
        assertTrue("searchText = \"\"" in swift && "toTop += 1" in swift)
    }
}
