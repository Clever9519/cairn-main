package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The lead's wiring of Ember's container transforms into the app's layers (Android only, open only). */
class EmberWiringTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun code(file: File) = file.readText().replace("\r\n", "\n")

    @Test
    fun theEditorTheReaderAndTheRecorderGrowOutOfWhatWasTapped() {
        val app = code(main.resolve("VaultApp.kt"))
        for ((start, screen, key) in listOf(
            Triple("editing?.let { (item, kind) ->", "NoteEditorScreen(", "EmberKeys.NEW_NOTE"),
            Triple("if (fileReader != null) {", "PdfReaderScreen(", "EmberKeys.file(fileReader.item.id.toHex())"),
            Triple("if (recording) {", "RecorderScreen(", "EmberKeys.RECORDER"),
        )) {
            val block = app.substringAfter(start).substringBefore(screen)
            assertTrue("emberUi()) Modifier.emberRetractFrom(retract, " in block, "$screen grows under Ember and goes back")
            assertTrue(key in block, "$screen grows from $key")
            assertTrue("else Modifier.arriveZoom()" in block, "$screen keeps the old arrival off Ember")
            assertFalse("AnimatedVisibility" in block, "$screen itself still leaves in one frame; only its picture goes back")
        }
    }

    @Test
    fun theCameraControlsGrowButThePreviewStaysPut() {
        val screen = code(main.resolve("ui/CameraScreen.kt"))
        assertTrue("if (arrives) Modifier.emberGrowContent(EmberKeys.CAMERA) else Modifier" in screen)
        val grow = code(main.resolve("ui/ember/EmberContainer.kt")).substringAfter("fun Modifier.emberGrowContent(").substringBefore("\n}\n")
        assertFalse("clip" in grow, "nothing clips what grows over the preview")
        assertFalse("drawBehind" in grow, "no container is drawn over the preview")
    }

    @Test
    fun theGrownCameraControlsStartAtTheButtonsWidth() {
        assertEquals(0.25f, growStartScale(100f, 400f))
        assertEquals(0.2f, growStartScale(10f, 400f), "never smaller than a fifth")
        assertEquals(1f, growStartScale(800f, 400f))
        assertEquals(1f, growStartScale(100f, 0f))
    }

    @Test
    fun thePdfReadersBarIconsAreLightUnderEmber() {
        val app = code(main.resolve("VaultApp.kt"))
        assertTrue("emberUi() && filesTab.reader is com.cairnlabs.core.files.OpenFile.Pdf" in app)
        assertTrue("onDarkOverlay(darkOverlay)" in app)
    }
}
