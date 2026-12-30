package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P31.8: on Android 14 and older every window of ours draws behind see-through bars, so no bar is solid black. */
class SystemBarsSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private val sources = root.resolve("androidApp/src/main/kotlin/app/fl")
    private fun app(name: String) = sources.resolve(name).readText()

    @Test
    fun theBarsAreSeeThroughOnlyWhereAndroidKeepsThemSolid() {
        val src = app("SystemBars.kt")
        assertTrue("if (Build.VERSION.SDK_INT >= 35) return" in src, "Android 15 and later already draw behind the bars")
        assertTrue("enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)" in src)
        assertTrue("SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)" in src)
        assertTrue("window.isNavigationBarContrastEnforced = false" in src, "no strip of its own over the bottom bar")
        assertTrue("SOFT_INPUT_ADJUST_RESIZE" in src, "the keyboard's height still reaches the screens")
    }

    @Test
    fun everyWindowUsesItAfterItIsMadeSecure() {
        val calls = listOf("Main.kt" to "drawBehindSystemBars()", "LockedWindow.kt" to "drawBehindSystemBars(alwaysDark = true)")
        for ((file, call) in calls) {
            val src = app(file)
            assertTrue(call in src, file)
            assertTrue(src.indexOf("window.setFlags(") in 0 until src.indexOf(call), file)
        }
        // The only activities are Main and LockedWindow (the base of the locked camera's three).
        val activities = sources.walk().filter { it.extension == "kt" }.count { ": ComponentActivity()" in it.readText() }
        assertEquals(2, activities)
    }

    @Test
    fun noScreenPaintsTheBarsItself() {
        val code = sources.walk().filter { it.extension == "kt" }.joinToString { it.readText() }
        assertFalse("statusBarColor =" in code || "navigationBarColor =" in code)
    }
}
