package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** P36.7: Audio, Files and Notes use the same parts as Photos, so their buttons hide on scroll like its own. */
class TabEmberSourceTest {
    private fun screen(name: String) = File("src/commonMain/kotlin/com/cairnlabs/core/ui/$name.kt").readText()

    @Test
    fun everyTabUsesTheSharedParts() {
        for (name in listOf("AudioScreens", "FileScreens", "NoteScreens")) {
            val text = screen(name)
            for (part in listOf("rememberFloatingHide(", "EmberListControls(", "EmberChosenBar(", "tabMenu(")) {
                assertTrue(part in text, "$name is missing $part")
            }
        }
    }
}
