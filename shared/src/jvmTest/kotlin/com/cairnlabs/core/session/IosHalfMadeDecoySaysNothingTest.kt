package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** As `HalfMadeDecoySaysNothingTest`, for the iPhone's own code (Owner, 2026-12-28: "a half-made decoy leaves nothing behind that shows it was started"). */
class IosHalfMadeDecoySaysNothingTest {
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val sources = listOf("shared/src/iosMain", "shared/src/iosLogic", "iosApp/Cairn")
        .flatMap { d -> root.resolve(d).walkTopDown().filter { it.extension == "kt" || it.extension == "swift" } }

    @Test
    fun noIphonePageSaysItAfterTheNextOpening() {
        assertTrue(sources.size > 150, "all of the iPhone's code is read: ${sources.size}")
        for (words in listOf("decoySetupUndone", "decoyNoticeShown", "decoyNotice", "decoy was not set up. Try again")) {
            assertEquals(emptyList(), sources.filter { words in it.readText() }.map { it.name }, words)
        }
    }
}
