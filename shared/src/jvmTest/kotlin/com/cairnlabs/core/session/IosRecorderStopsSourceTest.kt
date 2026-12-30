package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Final review, finding 2: a phone that fills up, and a call, end a sound recording with what there is, and say so; what it says is held by [RecorderLastWordTest]. Read as text: Kotlin/Native is not run on a PC. */
class IosRecorderStopsSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code(ios.resolve("IosAppHost.kt")) }

    private fun bridge(file: String, name: String) =
        code(ios.resolve("session/$file")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    @Test
    fun theRecorderAsksForTheRoomLeftAsAndroidDoes() {
        val made = host.substringAfter("override fun newAudioRecorder(").substringBefore(".also { audioRecorder = it }")
        assertTrue("freeSpace = { files.usableSpace() }" in made)
        assertTrue("indexSize = { files.size(vault.paths.index) }" in made)
    }

    @Test
    fun aCallEndsTheRecordingAsStoppedEarly() {
        val capture = code(ios.resolve("audio/IosAudioCapture.kt"))
        assertTrue("if (type == AVAudioSessionInterruptionTypeBegan) dispatch_async(work) { endEarly() }" in capture)
        assertTrue("if (!back) endEarly()" in capture)
        assertTrue(capture.substringAfter("private fun endEarly() {").substringBefore("\n    }").contains("early = true"))
        val end = capture.substringAfter("private fun end() {").substringBefore("\n    }")
        assertTrue(end.indexOf("if (early && !failed) told?.onStoppedEarly()") in 0 until end.indexOf("told?.onEnded("))
    }

    @Test
    fun theRecorderSaysWhyOnceItsPageHasClosed() {
        val recorder = bridge("IosAudioTab.kt", "IosRecorder")
        assertTrue("RecorderLastWord { host.nav.sayLate(area, it) }" in recorder)
        assertTrue("saved()" in recorder.substringAfter("onSaved = {").substringBefore("onLost"))
        assertTrue("private fun saved() = lastWord.saved(model.problem)" in recorder)
        assertTrue("lastWord.closed(model.problem)" in recorder.substringAfter("fun close() {"))
    }
}
