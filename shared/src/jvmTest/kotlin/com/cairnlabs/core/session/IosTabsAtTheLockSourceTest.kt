package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Final review, finding 4: nothing of the vault stays in a page after the lock, although iOS may suspend the app before the page goes. Read as text: Kotlin/Native is not run on a PC. */
class IosTabsAtTheLockSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code(ios.resolve("IosAppHost.kt")) }

    private fun bridge(file: String, name: String) =
        code(ios.resolve("session/$file")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    @Test
    fun everyPageLetsGoInsideTheLockAndOnlyOnce() {
        val pages = listOf(
            "IosNotesTab.kt" to "IosNotesTab", "IosNotesTab.kt" to "IosNoteEditor", "IosFilesTab.kt" to "IosFilesTab",
            "IosAudioTab.kt" to "IosAudioTab", "IosAudioTab.kt" to "IosRecorder", "IosGallery.kt" to "IosDeleted",
        )
        for ((file, name) in pages) {
            val body = bridge(file, name)
            assertEquals(1, Regex("private val unlisten: \\(\\) -> Unit = host\\.addLockListener \\{").findAll(body).count(), name)
            val close = body.substringAfter("fun close() {").substringBefore("\n    }")
            assertTrue(Regex("if \\(closed\\) return\\s+closed = true\\s+unlisten\\(\\)").containsMatchIn(close), "$name closes once, and is not heard twice")
        }
    }

    @Test
    fun whatEachPageHeldIsLetGoOf() {
        val files = bridge("IosFilesTab.kt", "IosFilesTab").substringAfter("private fun atLock() {").substringBefore("\n    }")
        for (part in listOf("close()", "rowsFor = null", "rowsMade = emptyList()", "blocksFor = null", "blocksMade = emptyList()", "askedElsewhere = null", "library.dispose()", "library = host.newFilesLibrary(vault)", "tab = newTab()")) {
            assertTrue(part in files, part)
        }
        val audio = bridge("IosAudioTab.kt", "IosAudioTab").substringAfter("private fun atLock() {").substringBefore("\n    }")
        for (part in listOf("close()", "madeFor = null", "made = emptyList()", "selection = emptySet()", "library.dispose()", "library = host.newAudioLibrary(vault)")) assertTrue(part in audio, part)
        val deleted = bridge("IosGallery.kt", "IosDeleted")
        assertTrue("pictures.locked()" in audio)
        assertTrue("model.locked()" in deleted.substringAfter("host.addLockListener {").substringBefore("}"))
        val editor = bridge("IosNotesTab.kt", "IosNoteEditor")
        val gone = editor.substringAfter("private fun atLock() {").substringBefore("\n    }")
        assertTrue("close()" in gone && "model = host.blankNote(vault, model.kind)" in gone && "gallery?.locked()" in gone && "gallery = null" in gone)
        for (typed in listOf("changeTitle", "changeBody", "changeRow")) {
            assertTrue("if (closed) return" in editor.substringAfter("fun $typed(").substringBefore("\n    }"), "$typed: a field that still draws can't put the text back")
        }
        val actions = bridge("IosItemActions.kt", "IosItemActions").substringAfter("fun close() {").substringBefore("\n    }")
        assertTrue("deleted = emptyList()" in actions && "note = null" in actions)
        val recorder = bridge("IosAudioTab.kt", "IosRecorder")
        assertTrue("model.changeName(\"\")" in recorder && "model.changeNote(\"\")" in recorder)
    }
}
