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
        val lists = mapOf("GalleryScreen.kt" to "grid", "AudioScreens.kt" to "list", "FileScreens.kt" to "files")
        for ((name, state) in lists) {
            val text = ui.resolve(name).readText()
            assertTrue("state = $state," in text, "$name gives its list the state")
            assertTrue(
                Regex("""BringImportCardIntoView\([^\n]*\) \{ $state\.scrollToItem\(0\) }""").containsMatchIn(text),
                "$name scrolls $state to the card",
            )
        }
    }
}
