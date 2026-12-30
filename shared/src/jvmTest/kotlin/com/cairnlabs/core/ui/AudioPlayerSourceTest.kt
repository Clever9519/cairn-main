package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.10: the wiring that a logic test cannot reach. */
class AudioPlayerSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun source(path: String) = main.resolve(path).readText()

    @Test
    fun whatPlaysIsPausedBeforeARecordingAndUnderTheCamera() {
        val audio = source("ui/AudioScreens.kt")
        assertTrue("{ player?.pause(); onRecord() }" in audio)
        assertTrue("LaunchedEffect(covered) { if (covered) player?.pause() }" in audio)
        assertTrue("covered = recording || cameraOpen," in source("VaultApp.kt"))
    }

    /** The gestures outlive the first composition, when an imported file's length may still be 0. */
    @Test
    fun theScrollBarReadsTheLengthAsTheFingerMoves() {
        val audio = source("ui/RecordingPage.kt")
        assertTrue("model.seek(seekAt(at.x, size.width.toFloat(), model.durationMs))" in audio)
        assertTrue("model.scrub(seekAt(change.position.x, size.width.toFloat(), model.durationMs))" in audio)
        assertFalse("width * duration" in audio)
    }
}
