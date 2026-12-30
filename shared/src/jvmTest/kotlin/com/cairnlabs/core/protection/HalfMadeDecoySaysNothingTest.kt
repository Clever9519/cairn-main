package com.cairnlabs.core.protection

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-28: "a half-made decoy leaves nothing behind that shows it was started", and "Remove it" of the line in Settings that said so after the next opening. Read as text: they are screens.
 */
class HalfMadeDecoySaysNothingTest {

    private val sources: List<File> = run {
        var root = File("").absoluteFile
        while (!root.resolve("shared/src/commonMain").isDirectory) root = root.parentFile
        listOf("shared/src/commonMain", "shared/src/androidMain", "androidApp/src/main").flatMap { d -> root.resolve(d).walkTopDown().filter { it.extension == "kt" || it.extension == "xml" } }
    }

    private fun filesWith(text: String) = sources.filter { text in it.readText() }.map { it.name }.toSet()

    @Test
    fun noPageSaysThatADecoyWasNotSetUpOnceItIsGone() {
        assertTrue(sources.size > 300, "the whole app is read")
        // The page that makes it says so while the owner is there. No other.
        assertEquals(setOf("ProtectionScreens.kt"), filesWith("decoy was not set up\""))
        assertEquals(emptySet(), filesWith("decoy was not set up. Try again"))
        // What an opening took away is known to the engine only, and no screen asks.
        assertEquals(setOf("UnlockedVaultV2.kt", "DecoysV2.kt"), filesWith("decoySetupUndone"))
    }
}
