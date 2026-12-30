package com.cairnlabs.core.session

import com.cairnlabs.core.audio.AudioCapture
import com.cairnlabs.core.audio.AudioCaptureEvents
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.audio.RecordingDraft
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.recorderProblemText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Final review, finding 2: why a recording stopped by itself is said after its page, which closes once it is saved. */
class RecorderLastWordTest {
    private lateinit var vault: UnlockedVaultV2
    private val fs = MemoryFileSystem()
    private val said = mutableListOf<String>()
    private val word = RecorderLastWord { said += it }
    private lateinit var events: AudioCaptureEvents

    private val capture = object : AudioCapture {
        override fun start(events: AudioCaptureEvents): Boolean {
            this@RecorderLastWordTest.events = events
            return true
        }
        override fun pause() {}
        override fun resume() {}
        override fun stop() {}
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** As `IosRecorder`: its page closes when `savedCount` rises. */
    private fun recorder(): AudioRecorderModel {
        lateinit var model: AudioRecorderModel
        model = AudioRecorderModel(
            newCapture = { capture },
            beginDraft = { RecordingDraft.inVault(vault.beginItem()) },
            makeThumbnail = { null },
            main = { it() },
            clock = { 1_763_000_000_000 },
            onSaved = { word.saved(model.problem) },
            freeSpace = { fs.usableSpace() },
        )
        model.start()
        events.onAudio(ByteArray(4_096) { it.toByte() }, 0, 4_096)
        return model
    }

    private fun closePage(model: AudioRecorderModel) {
        word.closed(model.problem)
        model.release()
    }

    @Test
    fun aPhoneThatFillsUpIsSaidOnceThePageHasClosed() {
        val model = recorder()
        fs.usable = 1L shl 20
        events.onLevel(0.5f, 10_000)
        events.onEnded(10_100, failed = false)
        assertEquals(1, vault.items.size, "what was recorded is kept")
        assertTrue(model.savedCount == 1 && said.isEmpty(), "its page is still up")
        closePage(model)
        assertEquals(listOf(recorderProblemText(RecorderProblem.PHONE_FULL)), said)
        closePage(model)
        assertEquals(1, said.size)
    }

    @Test
    fun aCallThatEndedItIsSaid() {
        val model = recorder()
        events.onStoppedEarly()
        events.onEnded(5_000, failed = false)
        closePage(model)
        assertEquals(listOf(recorderProblemText(RecorderProblem.STOPPED_EARLY)), said)
    }

    /** The page was left first, and the recording was still being saved. */
    @Test
    fun itIsSaidAlsoWhenThePageWasLeftFirst() {
        val model = recorder()
        events.onStoppedEarly()
        closePage(model)
        assertTrue(said.isEmpty())
        events.onEnded(5_000, failed = false)
        assertEquals(listOf(recorderProblemText(RecorderProblem.STOPPED_EARLY)), said)
    }

    @Test
    fun anOrdinaryRecordingSaysNothing() {
        val model = recorder()
        model.stop()
        events.onEnded(5_000, failed = false)
        closePage(model)
        assertTrue(said.isEmpty() && vault.items.size == 1)
    }
}
