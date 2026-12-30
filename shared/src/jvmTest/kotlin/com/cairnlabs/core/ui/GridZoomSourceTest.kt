package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Private gallery 2b: the pinch sits on the Photos grid only, and its choice belongs to no area. */
class GridZoomSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val ui = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    @Test
    fun thePinchIsOnThePhotosGridAlone() {
        val users = File(root, "shared/src").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "GridZoom.kt" && "Test" !in it.name }
            .filter { ".pinchToResize(" in it.readText() }
            .map { it.name }.toList()
        assertEquals(listOf("GalleryScreen.kt"), users)
        assertEquals(1, Regex("""\.pinchToResize\(""").findAll(File(ui, "GalleryScreen.kt").readText()).count())
    }

    @Test
    fun theChoiceIsKeptOutsideTheVaultAndNotInAnArea() {
        val zoom = File(ui, "GridZoom.kt").readText()
        for (word in listOf("UnlockedVaultV2", "updateSettings", "manifest", "areaSettings")) {
            assertFalse(word in zoom, "the grid's choice is the same for every area ($word)")
        }
        val android = File(root, "shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("File(appContext.noBackupFilesDir, \"photo_grid\")" in android)
        assertTrue("CustomAccessibilityAction(BIGGER_PHOTOS)" in zoom && "CustomAccessibilityAction(SMALLER_PHOTOS)" in zoom)
    }
}
