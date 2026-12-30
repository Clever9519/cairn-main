package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Final review, finding 3: how the iPhone uses [OpenNotes]. Read as text: Kotlin/Native is not run on a PC. */
class IosOpenNotesSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code(ios.resolve("IosAppHost.kt")) }

    private fun bridge(file: String, name: String) =
        code(ios.resolve("session/$file")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    private fun hostLock() = host.substringAfter("lock.manager.addLockListener {").substringBefore("main {")

    @Test
    fun everyOpenNoteIsSavedAtTheLockAndThenForgotten() {
        assertFalse("noteEditor" in host.replace("newNoteEditor", ""), "one place for one note is what lost the other")
        assertTrue("openNotes.locked()" in hostLock())
        assertTrue("openNotes.saveAtLock {" in host.substringAfter("internal fun saveOpenNote()").substringBefore("\n    }"))
        val leaving = host.substringAfter("private fun saveBeforeLock(").substringBefore("\n    }")
        assertTrue("val forNotes = noteWait.leaving(remainingMs())" in leaving && "wait({ forNotes }, openNotes::saveNow)" in leaving)
        assertTrue("noteWait.locking() *" in host.substringAfter("internal fun saveOpenNote()").substringBefore("\n    }"), "both wait behind one worker, for one time")
        assertTrue("OpenNotes(worker) { area, text -> nav.sayLate(area, text) }" in host)
    }

    @Test
    fun aNoteThatIsNotSavedYetOpensAgainInPlaceOfItsCard() {
        val tab = bridge("IosNotesTab.kt", "IosNotesTab")
        val open = tab.substringAfter("fun openNote(key: String)").substringBefore("\n    }")
        assertTrue(open.indexOf("host.openNotes.open(vault, key) {") in 0 until open.indexOf("host.newSwiftNote("), "never a second editor over a note that is held")
        assertTrue("host.openNotes.take(vault)" in tab.substringAfter("fun openKept()"))
        assertTrue("host.openNotes.anyWaiting" in tab.substringAfter("fun watched()").substringBefore("return null"))
        val editor = bridge("IosNotesTab.kt", "IosNoteEditor")
        assertTrue("fun saveAndClose(then: () -> Unit) = model.closeFully({ vault.isLocked }, then)" in editor)
        assertTrue("host.openNotes.closed(it, letGo)" in editor.substringAfter("fun close() {"))
        val page = code(root.resolve("iosApp/Cairn/Notes/NotesScreen.swift"))
        assertEquals(1, Regex("\\.onAppear \\{\\s+onScreen = true\\s+if tab\\.takeNoteRequest\\(\\) \\{ start\\(0\\) \\} else \\{ openKept\\(\\) \\}").findAll(page).count())
        assertTrue("if tab.takeNoteRequest() { start(0) } else if onScreen { openKept() }" in page, "a hidden tab opens none: Search may have it")
        assertEquals(2, Regex("openKept\\(\\) \\}").findAll(page).count())
        assertTrue(".onDisappear { onScreen = false }" in page && "@State private var onScreen = false" in page)
        assertTrue("guard editor == nil, let made = tab.openKept() else { return }" in page)
    }
}
