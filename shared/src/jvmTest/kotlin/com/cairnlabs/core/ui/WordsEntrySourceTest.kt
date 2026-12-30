package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P27.3: the words entry puts nothing on a log, and its windows are untouched. */
class WordsEntrySourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/[*].*?[*]/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString(System.lineSeparator()) { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun noWordReachesALogOrTheWindowFlags() {
        for (path in listOf("ui/PhraseKeypad.kt", "setup/PhraseEntry.kt", "setup/PhraseSlots.kt")) {
            val code = code(File(main, path))
            for (term in listOf("println(", "Log.", "Logger", "printStackTrace", "FLAG_SECURE")) assertFalse(term in code, "$path $term")
        }
    }

    @Test
    fun theKeypadTakesAWholeWordThroughTheEntryRule() {
        val keypad = code(File(main, "ui/PhraseKeypad.kt"))
        assertTrue("entry.autoAcceptable()" in keypad)
        assertFalse("Type the word" in keypad, "the hint is in the slot now")
    }

    @Test
    fun deleteGoesThroughTheSlotsAndNotWhileTheWordsAreChecked() {
        val delete = code(File(main, "ui/PhraseKeypad.kt")).substringAfter("enabled = canDelete").substringBefore("onDelete()")
        assertTrue("if (!acceptsInput) return@LetterKey" in delete && delete.length < 300, "the guard comes before the delete")
        val entry = code(File(main, "ui/SetupScreens.kt")).substringAfter("internal fun TwelveWordEntry(").substringBefore("internal fun WordGrid(")
        assertTrue("canDelete = slots.canDelete" in entry && "onDelete = slots::delete" in entry)
        assertTrue("onDispose { slots.clear() }" in entry, "words and letters leave with the screen")
    }
}
