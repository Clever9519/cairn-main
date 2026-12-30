package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ember, area e (camera, locked camera, locked Record, locked share, scanner): the Ember look is behind the flag,
 * the camera stays dark, and the locked windows turn Ember on without touching their secure set-up.
 */
class CameraEmberTest {

    private fun File.text(): String = readText().replace("\r\n", "\n")

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private val fl = root.resolve("androidApp/src/main/kotlin/app/fl")

    @Test
    fun theCameraIsAlwaysDarkUnderEmber() {
        val camera = ui.resolve("CameraScreen.kt").text()
        val screen = camera.substringAfter("\nfun CameraScreen(").substringBefore("\n}\n")
        assertTrue("if (emberUi()) DarkChrome(body) else body()" in screen, "a light app theme still opens a dark camera")
        assertTrue("CameraBody(" in screen.substringAfter("val body: @Composable () -> Unit = {"))
    }

    /**
     * P36.14: the preview and a recording's controls keep their place in the composition when light and dark change: nothing
     * in the camera asks which theme is on, so nothing in it is made again.
     */
    @Test
    fun aChangeOfThemeDoesNotRemakeTheCamera() {
        for (name in listOf("CameraScreen.kt", "CameraPreviewArea.kt", "CameraTopBar.kt", "CameraShutter.kt", "CameraZoom.kt", "CameraFocus.kt", "LockedCameraScreen.kt")) {
            val src = ui.resolve(name).text()
            for (asks in listOf("isDark", "isSystemInDarkTheme", "LocalAppearance")) assertFalse(asks in src, "$name asks for the theme ($asks)")
        }
        // The wrapper itself is one shape: it always provides the dark tokens.
        val chrome = ui.resolve("theme/VaultTheme.kt").text().substringAfter("private fun EmberDarkChrome(").substringBefore("\n}\n")
        assertFalse("isDark" in chrome || "if (" in chrome)
    }

    @Test
    fun theEmberCameraPartsAreBehindTheFlag() {
        for (name in listOf("CameraTopBar.kt", "CameraShutter.kt", "CameraZoom.kt", "CameraFocus.kt", "CameraPreviewArea.kt",
            "CameraSettingsSheet.kt", "CameraScreen.kt", "LockedCameraScreen.kt", "PhoneCameraSheet.kt", "LockedShareScreen.kt",
            "LockedRecorderScreen.kt", "ScanScreens.kt")) {
            assertTrue("emberUi()" in ui.resolve(name).text(), "$name keeps the old look when the flag is off")
        }
        assertTrue("if (emberUi()) {\n        EmberShutter(" in ui.resolve("CameraShutter.kt").text())
    }

    @Test
    fun theLockedWindowsTurnEmberOnAndStaySecure() {
        for (name in listOf("Capture.kt", "RecordCapture.kt")) {
            val src = fl.resolve(name).text()
            assertTrue("EmberRoot(rememberAppearance(app.host)) {" in src, "$name turns Ember on as the vault does")
            assertTrue(src.indexOf("EmberRoot(") < src.indexOf(if (name == "Capture.kt") "VaultTheme(dark = true)" else "LockedRecorderTheme("))
        }
        val window = fl.resolve("LockedWindow.kt").text()
        assertTrue("window.setFlags(WindowManager.LayoutParams.FLAG_SECURE" in window)
        assertFalse("EmberRoot" in window, "the secure base window is untouched")
    }

    @Test
    fun theLockedRecorderFollowsTheAppearanceChoiceUnderEmber() {
        val src = ui.resolve("LockedRecorderScreen.kt").text()
        val ember = src.substringAfter("private fun EmberLockedRecorderTheme(").substringBefore("\n}")
        assertTrue("LocalAppearance.current?.mode" in ember)
        assertTrue("SideEffect { lightBars(!dark) }" in ember, "bar icons still match")
    }
}
