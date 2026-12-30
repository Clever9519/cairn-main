package com.cairnlabs.core.camera

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P13.1 (CLAUDE.md rule 4, exception approved 2026-12-05): the debug screenshot build can leave capture on, and
 * nothing else can. Read as text: the release build's flag is the literal false, the Gradle property is refused
 * when a release task is in the graph, the policy is secure by default and only `App` can turn it on, and every
 * capture block is the old line behind one `if (!ScreenCapturePolicy.allowed)`.
 */
class ScreenshotBuildSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun text(path: String): String {
        val f = root.resolve(path)
        assertTrue(f.isFile, "$path was not found")
        return f.readText().replace("\r\n", "\n")
    }

    @Test
    fun releaseNeverHasTheFlagAndTheGraphRefusesTheProperty() {
        val gradle = text("androidApp/build.gradle.kts")
        val release = gradle.substringAfter("        release {").substringBefore("isMinifyEnabled")
        assertTrue("""buildConfigField("boolean", "ALLOW_SCREENSHOTS", "false")""" in release, "release is hard-coded false")
        assertFalse("allowScreenshots" in release, "release does not read the property")
        val debug = gradle.substringAfter("        debug {").substringBefore("        release {")
        assertTrue("""buildConfigField("boolean", "ALLOW_SCREENSHOTS", allowScreenshots.toString())""" in debug)
        val refusal = gradle.substringAfter("gradle.taskGraph.whenReady").substringBefore("val uploadKey")
        assertTrue("""contains("Release", ignoreCase = true)""" in refusal && "throw GradleException" in refusal, "a release task refuses the property")
    }

    @Test
    fun secureByDefaultAndOnlyAppTurnsItOn() {
        val policy = text("shared/src/androidMain/kotlin/com/cairnlabs/core/ScreenCapturePolicy.kt")
        assertTrue("var allowed: Boolean = false" in policy && "private set" in policy)
        val callers = mutableListOf<String>()
        for (dir in listOf("shared/src", "androidApp/src")) {
            root.resolve(dir).walkTopDown().filter { it.isFile && it.extension == "kt" && "Test" !in it.path.substringAfter("src") && "allowCapture()" in it.readText() }
                .forEach { callers += it.name }
        }
        assertEquals(listOf("App.kt", "ScreenCapturePolicy.kt"), callers.sorted(), "only App turns capture on")
        val app = text("androidApp/src/main/kotlin/app/fl/App.kt")
        assertTrue("if (com.cairnlabs.core.BuildConfig.ALLOW_SCREENSHOTS) com.cairnlabs.core.ScreenCapturePolicy.allowCapture()" in app)
    }

    @Test
    fun everyCaptureBlockIsGuardedAndStillSecureOtherwise() {
        val guard = "if (!com.cairnlabs.core.ScreenCapturePolicy.allowed)"
        val locked = text("androidApp/src/main/kotlin/app/fl/LockedWindow.kt")
        assertTrue("$guard window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)" in locked)
        val main = text("androidApp/src/main/kotlin/app/fl/Main.kt")
        assertTrue("$guard window.setFlags(\n            WindowManager.LayoutParams.FLAG_SECURE," in main)
        assertTrue("if (!ScreenCapturePolicy.allowed) setSecure(true)" in text("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
        assertTrue("$guard setSecure(true)" in text("shared/src/androidMain/kotlin/com/cairnlabs/core/camera/CameraXEngine.kt"))
        // No other site: every FLAG_SECURE / setSecure( in code is one of the above (counted per file, comments aside).
        val sites = mapOf(
            "androidApp/src/main/kotlin/app/fl" to 3,
            "shared/src/androidMain" to 2,
            "shared/src/commonMain" to 0,
        )
        for ((dir, expected) in sites) {
            var n = 0
            root.resolve(dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                f.readLines().map { it.trim() }
                    .filter { !it.startsWith("*") && !it.startsWith("//") && !it.startsWith("/*") }
                    .forEach { if ("FLAG_SECURE" in it || "setSecure(" in it) n++ }
            }
            assertEquals(expected, n, "capture-block sites under $dir")
        }
    }
}
