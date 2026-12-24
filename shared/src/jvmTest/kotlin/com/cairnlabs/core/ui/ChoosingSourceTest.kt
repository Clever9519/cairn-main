package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P36.7: the wiring of choosing, order and filters that a logic test cannot reach. */
class ChoosingSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, "shared/src/$path").readText().replace("\r\n", "\n")
    private val app = text("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")

    @Test
    fun aLockForgetsEveryChoiceOrderFilterAndUndoInsideTheLock() {
        assertTrue("host.addLockListener(::locked)" in app)
        val locked = app.substringAfter("    fun locked() {\n        model.locked()").substringBefore("\n    }")
        for (term in listOf("audio.locked()", "files.locked()", "notes.locked()", "chosenDelete.cancel()", "fileActions.deleting = null")) {
            assertTrue(term in locked, term)
        }
    }

    @Test
    fun nothingIsDeletedUnderTheRecorderOrTheNoteEditor() {
        assertTrue("ChosenDelete(model, busy = { recording || editing != null })" in app)
        assertTrue("audioInUse || chosenDelete.asking > 0" in app, "the minute sweep waits for the question")
    }

    @Test
    fun undoReadsEveryListAgain() {
        assertTrue("model.undoLastDelete { files.refresh(); audio.refresh(); notes.refresh(); journal.refresh() }" in app)
        assertTrue("text = com.cairnlabs.core.ui.movedToDeletedText(model.lastDeleted.size)" in app)
    }

    /** The orders live in GalleryView, which the host makes again at every lock; the settings and the format do not know them. */
    @Test
    fun theOrdersAreHeldInMemoryOnly() {
        val host = text("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        for (view in listOf("view = galleryView.audio", "view = galleryView.files", "view = galleryView.notes")) assertTrue(view in host, view)
        val names = Regex("AudioSort|AudioShow|FilesSort|FilesShow|NotesSort|NotesShow|AudioView|FilesView|NotesView")
        val main = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core")
        val writers = listOf("format", "engine", "settings", "backup", "crypto").flatMap { dir ->
            File(main, dir).walkTopDown().filter { it.extension == "kt" && names.containsMatchIn(it.readText()) }.map { it.name }.toList()
        }
        assertEquals(emptyList(), writers)
    }

    @Test
    fun leavingTheAudioTabClosesTheOpenRecording() {
        assertTrue("DisposableEffect(library) { onDispose { library.closeOpen() } }" in text("commonMain/kotlin/com/cairnlabs/core/ui/AudioScreens.kt"))
    }
}
