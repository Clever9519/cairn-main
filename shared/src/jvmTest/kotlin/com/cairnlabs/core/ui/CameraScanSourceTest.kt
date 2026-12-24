package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.6: the camera's and the scanner's wiring read as text (they cannot run on a JVM), for CLAUDE.md rules 4 and 5,
 * DESIGN principle 3 and plan review focus 1 and 4:
 * - the camera, its settings sheet, the phone camera sheet, the scan editor and the locked camera have no cascade or
 *   cross-fade, and the camera is never wrapped in something that animates it away, so a lock removes it at once;
 * - the locked camera's window keeps FLAG_SECURE before any content, shows over the lock screen and stays out of
 *   recents, and the camera previews keep `setSecure(true)`;
 * - the Phone Camera button is left of the shutter and the flip sits in the zoom row;
 * - the phone camera sheet is a [VaultSheet] (the window's secure flag) and the "explain before" setting still
 *   decides whether it shows.
 */
class CameraScanSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        assertTrue(file.isFile, "${file.path} was not found")
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    private val files = listOf(
        "CameraScreen.kt", "CameraFrame.kt", "CameraTopBar.kt", "CameraZoom.kt", "CameraPreviewArea.kt", "CameraShutter.kt", "CameraFocus.kt", "CameraGestures.kt",
        "CameraSettingsSheet.kt", "PhoneCameraSheet.kt", "ScanScreens.kt", "ScanEditor.kt", "ScanMarkup.kt", "ScanTools.kt", "LockedCameraScreen.kt",
    )

    @Test
    fun noCascadeOrCrossFadeOnTheCameraOrTheScan() {
        for (name in files) {
            val text = ui(name)
            for (term in listOf("riseIn(", "Crossfade", "SecureOff", "securePolicy")) assertFalse(term in text, "$name uses $term")
        }
        // The controls arrive; the preview's own surface is in nothing that scales, fades or animates it away (P22.11).
        val app = code(main.resolve("VaultApp.kt"))
        val camera = app.substringBefore("CameraScreen(\n                model = camera,").substringAfterLast("Box(")
        for (term in listOf("arriveZoom", "graphicsLayer", ".alpha(", ".scale(")) assertFalse(term in camera, "the preview is under $term")
        val screen = ui("CameraScreen.kt")
        assertTrue("if (arrives) Modifier.arriveZoom() else Modifier" in screen, "the controls arrive")
        assertFalse("arriving" in screen.substringAfter("preview = {").substringBefore("onPicture = {"), "the preview stays put")
        assertFalse("AnimatedVisibility" in camera, "the camera leaves in one frame")
        // The scan editor over it has no exit of its own either.
        val scan = app.substringAfter("if (scan != null && scan.reviewing) {").substringBefore("ScanScreen(")
        assertFalse("AnimatedVisibility" in scan, "the scan editor leaves in one frame")
    }

    @Test
    fun theLockedCameraWindowIsUntouched() {
        // P23.3: the window's set-up moved to LockedWindow, which Capture and ScanCapture share.
        val capture = code(root.resolve("androidApp/src/main/kotlin/app/fl/LockedWindow.kt"))
        val onCreate = capture.substringAfter("override fun onCreate(")
        val secure = onCreate.indexOf("FLAG_SECURE")
        assertTrue(secure in 0 until onCreate.indexOf("super.onCreate("), "FLAG_SECURE before any content")
        assertTrue(onCreate.indexOf("showOverLockScreen()") in 0 until onCreate.indexOf("open()"))
        assertTrue("setShowWhenLocked(true)" in capture)
        val manifest = root.resolve("androidApp/src/main/AndroidManifest.xml").readText()
        val entry = manifest.substringAfter("android:name=\"app.fl.Capture\"").substringBefore(">")
        assertTrue("android:excludeFromRecents=\"true\"" in entry, "not in recents")
        assertTrue("android:showWhenLocked=\"true\"" in entry)
        // The camera previews' own surfaces stay secure.
        val engine = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/camera/CameraXEngine.kt").readText()
        assertTrue("setSecure(true)" in engine)
    }

    @Test
    fun thePhoneCameraIsLeftOfTheShutterAndTheFlipBesideTheZoom() {
        val camera = ui("CameraScreen.kt")
        val row = camera.substringAfter("Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {")
        val left = row.substringBefore("Shutter(")
        assertTrue("PhoneCameraButton(" in left, "the phone camera is left of the shutter")
        assertFalse("LensSwitch(" in left, "the flip is no longer beside the shutter")
        val zoom = camera.substringAfter("val showFlip =").substringBefore("ModeTabs(model)")
        assertTrue("ZoomRow(model)" in zoom && "LensSwitch(model," in zoom, "the flip is in the zoom row")
        assertTrue("PHONE_CAMERA_BUTTON" in camera.substringAfter("private fun PhoneCameraButton("), "the button is labelled")
    }

    @Test
    fun thePhoneCameraSheetIsAVaultSheetAndTheSettingStillDecides() {
        val sheet = ui("PhoneCameraSheet.kt")
        assertTrue("VaultSheet(" in sheet)
        assertFalse("ModalBottomSheet(" in sheet)
        val app = code(main.resolve("VaultApp.kt"))
        val entry = app.substringAfter("onPhoneCamera = { mode ->").substringBefore("explainPhone?.let")
        assertTrue("hidePhoneCameraNote" in entry, "the \"explain before\" setting decides whether the sheet shows")
        assertTrue("explainPhone = mode" in entry)
    }
}
