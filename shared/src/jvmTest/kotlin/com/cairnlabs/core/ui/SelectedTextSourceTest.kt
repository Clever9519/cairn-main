package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Selected text is never handed to Android's TextClassifier (review fix 2026-12-26, rules 2 and 3): Compose's smart
 * selection is off in every process with a window.
 */
class SelectedTextSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    @Test
    fun smartSelectionIsOffBeforeTheFirstScreen() {
        val off = text("shared/src/androidMain/kotlin/com/cairnlabs/core/ui/SelectedText.android.kt")
        assertTrue(Regex("^ *ComposeFoundationFlags\\.isSmartSelectionEnabled = false$", RegexOption.MULTILINE).containsMatchIn(off))
        val start = text("androidApp/src/main/kotlin/app/fl/App.kt").substringAfter("override fun onCreate() {").substringBefore("\n    }\n")
        val call = Regex("^ *com\\.cairnlabs\\.core\\.ui\\.SelectedText\\.keepInTheApp\\(\\)$", RegexOption.MULTILINE).find(start)
        assertTrue(call != null, "the app's start turns it off")
        assertTrue("return" !in start.substring(0, call.range.first).replace("if (isIsolatedProcess()) return", ""), "in every process but the decoder's")
    }

    @Test
    fun everyActivityRunsInTheProcessThatTurnsItOff() {
        val manifest = text("androidApp/src/main/AndroidManifest.xml")
        val activities = Regex("<activity\\s[^>]*>").findAll(manifest).map { it.value }.toList()
        assertEquals(4, activities.size)
        assertTrue(activities.none { "android:process" in it })
    }

    /** Nothing turns it on again. */
    @Test
    fun nothingElseTouchesTheFlag() {
        val users = listOf("shared/src", "androidApp/src").flatMap { File(root, it).walk().filter { f -> f.extension == "kt" && "Test" !in f.path } }
            .filter { "isSmartSelectionEnabled" in it.readText() }.map { it.name }
        assertEquals(listOf("SelectedText.android.kt"), users)
    }

    /**
     * What the flag stops was read in this version's bytecode: SelectionContainer, CoreTextField and BasicTextField make
     * PlatformSelectionBehaviors, the only caller of TextClassifier, only while it is on. After an update of Compose, look
     * again for any other caller (search the foundation jar for "textclassifier"), then change the version here.
     */
    @Test
    fun aNewComposeIsLookedAtAgain() {
        assertTrue("composeMultiplatform = \"1.12.2\"" in text("gradle/libs.versions.toml"), "check that the flag still keeps selected text in the app")
    }
}
