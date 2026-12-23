package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B11: the rest of the app's motion, read as text. */
class RestMotionSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private fun src(name: String) = ui.resolve(name).readText()

    @Test
    fun thePillFillSlidesAsOneShapeReadInTheDrawPhase() {
        val pill = src("Components.kt").substringAfter("internal fun PillSwitch(").substringBefore("/** A row of a sheet")
        assertTrue("VaultMotion.move<Float>().orAtOnce()" in pill)
        assertTrue("drawBehind {" in pill && "place * w" in pill)
        assertFalse("animateColorAsState(if (on) scheme.primary" in pill, "no per-half fill any more")
    }

    @Test
    fun theEditorTurnsAndSettlesItsFrameButSavingIsUntouched() {
        val edit = src("PhotoEditScreen.kt")
        assertTrue("turnSettle((model.rotation / 90) and 3, image.width, image.height, Unit)" in edit)
        assertTrue("shown.snapTo(to) else shown.animateTo(to, settle)" in edit)
        assertTrue("grabbed != null || turned || !moving" in edit, "under the finger the frame follows at once")
        assertFalse("animate" in edit.substringAfter("fun PhotoEditScreen(").substringBefore("private fun CropArea("), "the screen and its saving do not animate")
    }

    @Test
    fun playAndPauseSwapAndTheRecorderIsLeftAlone() {
        val audio = src("AudioScreens.kt")
        assertTrue("AnimatedContent(model.playing, transitionSpec = { swap.together }" in audio)
        val recorder = audio.substringAfter("Discard top left (away from the thumb)")
        assertFalse("AnimatedContent" in recorder, "the recorder keeps its arrival and its instant exit")
    }

    @Test
    fun checklistTicksDrawAndSearchChipsFadeIn() {
        assertTrue("VaultCheckbox(checked = row.done" in src("NoteScreens.kt"))
        assertFalse("Checkbox(checked = row.done" in src("NoteScreens.kt").replace("VaultCheckbox(", ""))
        assertTrue("Role.Checkbox" in src("DrawnTick.kt"))
        for (name in listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt")) {
            assertEquals(1, Regex("Box[(]Modifier.fadeArrive[(][)]").findAll(src(name)).count(), name)
        }
        assertFalse("exit" in src("PageMotion.kt").substringAfter("fun Modifier.fadeArrive("))
    }
}
