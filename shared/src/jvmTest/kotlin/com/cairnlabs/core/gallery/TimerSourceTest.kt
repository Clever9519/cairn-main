package com.cairnlabs.core.gallery

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P18.9b: the wiring read as text (the screens cannot run on a JVM): every ⋮ menu has the timer lines, the sweep
 * is reached from exactly the two places the plan names, and a timer never goes through Recently deleted.
 */
class TimerSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun allMain(): List<File> = main.walkTopDown().filter { it.extension == "kt" }.toList()

    @Test
    fun everyMenuOnAnItemHasTheTimerLines() {
        for (name in listOf(
            "ui/GalleryScreen.kt", // the selection's ⋮
            "ui/ViewerScreen.kt", // a photo or video open
            "ui/AudioScreens.kt", // a recording
            "ui/FileScreens.kt", // a file's ⋮ and the Files selection's ⋮
            "ui/NoteScreens.kt", // a note, a checklist, a journal entry
        )) {
            assertTrue("timerEntries(" in code(main.resolve(name)), "$name has no timer lines in its ⋮ menu")
        }
        assertTrue("timers = com.cairnlabs.core.ui.timerEntries(" in code(main.resolve("VaultApp.kt")), "a file reader's ⋮")
        assertEquals(2, Regex("timerEntries\\(").findAll(code(main.resolve("ui/FileScreens.kt"))).count(), "the row and the selection")
    }

    @Test
    fun theSweepIsStartedFromTheGalleryAfterTheFoldInAndFromTheMinuteLoopOnly() {
        val callers = allMain().filter { "sweepTimers(" in code(it) && it.name != "AppHost.kt" }.map { it.name }.sorted()
        assertEquals(listOf("VaultApp.kt"), callers)
        val app = code(main.resolve("VaultApp.kt"))
        // After the fold-in in the same effect, and the loop in the scope that has an open vault.
        assertTrue(Regex("host\\.afterFoldIn\\(vault\\)[^\\n]*\\n\\s*host\\.sweepTimers\\(vault, timers, minute = false\\)").containsMatchIn(app))
        assertTrue("SWEEP_EVERY_MS" in app)
        assertTrue("host.sweepTimers(vault, timers, minute = true)" in app)
        assertTrue("if (waiting || vault.isLocked) continue" in app, "one waiting sweep at most")
        // What the minute sweep waits for (review I3, M7): the Audio tab's open recording, the file sheets.
        val hold = app.substringAfter("timers.holdSweep = {").substringBefore("DisposableEffect(timers)")
        for (term in listOf("viewing != null", "cameraOpen", "recording", "editing != null", "fileReader != null", "share.running", "audioInUse", "fileActions.renaming")) {
            assertTrue(term in hold, "the hold does not cover $term")
        }
        assertTrue("fun held(): Boolean = asking != null || holdSweep()" in code(main.resolve("gallery/Timers.kt")))
        assertTrue("onInUse = { audioInUse = it }" in app)
        assertTrue("onInUse(inUse)" in code(main.resolve("ui/AudioScreens.kt")))
        // The engine's delete is reached from Timers.sweep alone.
        val deleteDue = allMain().filter { "deleteDue(" in code(it) && it.name != "UnlockedVaultV2.kt" }.map { it.name }
        assertEquals(listOf("Timers.kt"), deleteDue)
    }

    @Test
    fun aTimerNeverGoesThroughRecentlyDeleted() {
        val timers = code(main.resolve("gallery/Timers.kt"))
        assertFalse("moveToRecentlyDeleted" in timers)
        assertFalse("setDeletedAt" in timers)
        val engine = code(main.resolve("engine/v2/UnlockedVaultV2.kt"))
        val deleteDue = engine.substringAfter("fun deleteDue(").substringBefore("private fun deleteBatch")
        assertFalse("deletedAt =" in deleteDue)
        assertTrue("deleteBatch(" in deleteDue)
    }
}
