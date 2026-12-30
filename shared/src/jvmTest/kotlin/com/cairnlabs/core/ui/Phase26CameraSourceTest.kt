package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P26.5: the camera's layout fixes of the UI audit (H6, L12), read as text. CRLF-proof. Layout only: no window flag moves. */
class Phase26CameraSourceTest {

    private val main = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun text(path: String) = main.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun thePhoneCameraSaysItsNameUnderItsIcon() {
        val camera = text("ui/CameraScreen.kt")
        val button = camera.substringAfter("private fun PhoneCameraButton(").substringBefore("/** The words under the phone camera button")
        assertTrue("onLongClick = { words = true }" in button)
        // P36.16: the new look says the name all the time; the old one only after the long press.
        assertTrue("PhoneCameraWords(shown = ember || words)" in button)
        assertTrue("PHONE_CAMERA_BUTTON" in button, "a screen reader hears the label on the old look's long press")
        assertFalse("PhoneCameraWords(shown = true)" in camera)
    }

    @Test
    fun theEmptyLastShotSlotShowsTheVaultMark() {
        val shutter = text("ui/CameraShutter.kt")
        assertTrue("VaultIcons.LockFilled" in shutter.substringAfter("internal fun EmptyShot("))
    }

    @Test
    fun thePhotographersWordsWaitUnderAdvanced() {
        val sheet = text("ui/CameraSettingsSheet.kt")
        assertTrue("if (advanced) ChoiceRow(\n                        \"Shutter\"," in sheet)
        assertTrue("if (advanced) JpegQuality(model)" in sheet)
        assertTrue("title = \"Advanced\"" in sheet)
    }

    @Test
    fun theLayoutNeverTouchesTheWindowFlagOrTheGrace() {
        for (name in listOf("ui/CameraScreen.kt", "ui/CameraLayout.kt", "ui/CameraSettingsSheet.kt", "ui/CameraShutter.kt")) {
            // Code only: a comment may name the rule it keeps.
            val code = text(name).replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
            assertFalse("FLAG_SECURE" in code || "ScreenCapturePolicy" in code || "GRACE" in code, name)
        }
    }
}
