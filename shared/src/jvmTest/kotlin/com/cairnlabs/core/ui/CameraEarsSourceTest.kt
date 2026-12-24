package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.12: the camera's small additions. Its preview, layout and buttons are as before. */
class CameraEarsSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun code(name: String) = main.resolve(name).readText().replace("\r\n", "\n")
    private val screen = code("ui/CameraScreen.kt")

    @Test
    fun noEarsWithReducedMotionOrWhereNotAllowed() {
        assertTrue(earsShown(allowed = true, calm = false))
        assertFalse(earsShown(allowed = true, calm = true))
        assertFalse(earsShown(allowed = false, calm = false))
        assertTrue("ears = ember && earsShown(ears, emberCalm())," in screen)
    }

    @Test
    fun theEarsStartAndEndTuckedAndPeekOnce() {
        assertEquals(earPose(0f), earPose(1f))
        assertEquals(EarPose(0f, 1f), earPose(0.5f))
        assertTrue(earPose(0.22f).down < 0f, "a little overshoot")
        assertTrue(EARS_MS < 1000, "short")
    }

    @Test
    fun theEarsAreOnlyADrawingBehindTheShutter() {
        val ears = code("ui/CameraEars.kt")
        for (never in listOf("clickable", "pointerInput", "semantics", "focusable", "padding(", "offset(")) assertFalse(never in ears, never)
        val box = screen.substringAfter("Box(Modifier.height(ShutterRowHeight), contentAlignment = Alignment.Center) {")
        assertTrue(box.indexOf("CameraEars(model.shots, Modifier.matchParentSize())") in 0 until box.indexOf("Shutter("))
        assertFalse("CameraEars" in code("ui/CameraPreviewArea.kt"))
    }

    @Test
    fun aDisguisedLockedCameraHasNoCat() {
        val locked = code("ui/LockedCameraScreen.kt")
        assertTrue("disguised: Boolean = true," in locked)
        assertTrue("ears = !disguised," in locked)
        val window = root.resolve("androidApp/src/main/kotlin/app/fl/Capture.kt").readText()
        assertTrue("disguised = app.host.disguiseControl.current() != com.cairnlabs.core.protection.Disguise.DEFAULT," in window)
    }

    @Test
    fun thePreviewIsNeverScaledFadedOrCopiedByTheOpening() {
        val container = code("ui/ember/EmberContainer.kt").substringAfter("fun Modifier.emberReveal(").substringBefore("\n}\n")
        // What is done to the page itself: it is cut to a shape, no more. (The dimming behind it is drawn first.)
        val page = container.substringAfter(".graphicsLayer {")
        assertTrue("shape = GrowShape(" in page)
        for (never in listOf("scaleX", "scaleY", "alpha", ".record", "translation")) assertFalse(never in page, never)
        val retract = code("ui/ember/EmberStage.kt").substringAfter("fun Modifier.emberRetractFrom(").substringBefore("\n}\n")
        assertTrue(retract.indexOf("if (!retract.picture) return this") in 0 until retract.indexOf("graphicsLayer"))
        val layer = code("VaultApp.kt").substringAfter("GalleryParts.CameraLayer(").substringBefore("GalleryParts.ViewerLayer()")
        assertTrue("rememberEmberRetract(com.cairnlabs.core.ui.ember.EmberPlace.CAMERA, picture = false)" in code("VaultApp.kt"))
        for (never in listOf("graphicsLayer", "arriveZoom", ".alpha(", ".scale(")) assertFalse(never in layer, never)
    }

    @Test
    fun everyControlOfTheShutterRowIsStillThere() {
        val row = screen.substringAfter("private fun ShutterRow(").substringBefore("internal const val PHONE_CAMERA_BUTTON")
        for (control in listOf("ScanStack(", "PhoneCameraButton(", "\"Pause recording\"", "Shutter(", "\"Take a photo while recording\"", "ScanDoneButton(", "LockedLastShot(", "LastShot(")) {
            assertTrue(control in row, control)
        }
    }

    @Test
    fun bothPhotosCameraButtonsAreWhereTheCameraGrowsFrom() {
        assertEquals(2, code("ui/GalleryScreen.kt").split(".emberOrigin(EmberKeys.CAMERA").size - 1)
    }
}
