package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** docs/SAFETY_REVIEW_CLOUD_3.md, fault 7, the parts only a phone can run: both recorders ask for the room left, and the microphone says how it ended. */
class RecordingKeptSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private fun code(path: String) = root.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun bothRecordersAskHowMuchRoomIsLeft() {
        assertTrue("freeSpace = { files.usableSpace() }" in code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").substringAfter("override fun newAudioRecorder(").substringBefore(".also { audioRecorder = it }"))
        assertTrue("freeSpace = { app.files.usableSpace() }" in code("androidApp/src/main/kotlin/app/fl/RecordCapture.kt"))
    }

    @Test
    fun onlySoundThatCouldNotBeWrittenEndsAsFailed() {
        val run = code("shared/src/androidMain/kotlin/com/cairnlabs/core/audio/AndroidAudioCapture.kt").substringAfter("private fun run(").substringBefore("\n    }\n")
        assertEquals(1, Regex("failed = true").findAll(run).count())
        assertTrue("catch (_: NotTaken) {" in run && run.substringAfter("catch (_: NotTaken) {").substringBefore("}").contains("failed = true"))
        assertTrue("if (early && !failed) events.onStoppedEarly()" in run)
    }

    @Test
    fun theLockedSavedPageSaysThatItStoppedEarly() {
        val page = code("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/LockedRecorderScreen.kt")
        assertTrue("text = model.problem?.let(::lockedRecorderProblemText) ?: LockedRecorderText.SAVED" in page)
    }
}
