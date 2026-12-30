package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * P21.14 F9: the three tabs that show an import's card bring their list to it (the screens cannot run on a JVM, so
 * the wiring is read as text).
 */
class ImportCardSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    @Test
    fun everyListWithAnImportCardScrollsToIt() {
        // P36.1: the list shown is the tab's own place, or the search results' place while searching. The card is only
        // in the tab's own, so that is the one scrolled.
        val lists = mapOf(
            "GalleryScreen.kt" to ("shownGrid" to "grid"),
            "AudioScreens.kt" to ("shownList" to "list"),
            "FileScreens.kt" to ("shownList" to "files"),
        )
        for ((name, states) in lists) {
            val (shown, state) = states
            val text = ui.resolve(name).readText()
            assertTrue("state = $shown," in text, "$name gives its list the state")
            assertTrue("results else $state" in text, "$name shows $state when not searching")
            assertTrue(
                Regex("""BringImportCardIntoView\([^\n]*\) \{ $state\.scrollToItem\(0\) }""").containsMatchIn(text),
                "$name scrolls $state to the card",
            )
        }
    }
}
