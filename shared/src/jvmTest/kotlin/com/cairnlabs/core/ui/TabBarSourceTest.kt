package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.35: the floating frosted tab bar, and what stays while a tab scrolls. */
class TabBarSourceTest {
    private val main = File("src/commonMain/kotlin/com/cairnlabs/core")
    private fun ui(name: String) = File(main, "ui/$name").readText()
    private val tabs = listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt", "SettingsScreens.kt")

    @Test
    fun scrollingHidesNeitherTheBarNorTheButtons() {
        for (name in tabs) assertFalse("HideOnScroll" in ui(name), name)
    }

    @Test
    fun everyTabGivesTheBarItsContentOnce() {
        for (name in tabs) assertEquals(1, Regex("glassSource\\(\\)").findAll(ui(name)).count(), name)
    }

    @Test
    fun theBlurNeverCopiesTheScreenToABitmap() {
        val bar = ui("TabBar.kt")
        assertFalse("toImageBitmap" in bar)
        assertFalse("ImageBitmap(" in bar)
    }

    @Test
    fun theGlassLivesInsideTheUnlockedScreenOnly() {
        val app = File(main, "VaultApp.kt").readText()
        val unlocked = app.substringAfter("host.isUnlocked() -> FingerprintScope(host)")
        assertTrue("GlassScope {" in unlocked)
        assertEquals(1, Regex("GlassScope \\{").findAll(app).count())
    }
}
