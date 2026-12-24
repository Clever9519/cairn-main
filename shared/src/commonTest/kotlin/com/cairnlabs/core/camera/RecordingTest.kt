package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P7.3: video mode, the microphone, recording, saving, and what leaving the app does. */
class RecordingTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Engine(val events: CameraEvents) : CameraEngine {
        var boundMode: CaptureMode? = null
        var torchOn = false
        var recordingEvents: RecordingEvents? = null
        var withAudio: Boolean? = null
        var stops = 0
        var released = false
        var startResult = true
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setMode(mode: CaptureMode) { boundMode = mode }
        override fun setTorch(on: Boolean) { torchOn = on }
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
            this.withAudio = withAudio
            recordingEvents = events
            return startResult
        }
        override fun stopRecording() { stops++ }
        override fun release() { released = true }
        var micTold = 0
        override fun microphoneAllowed() { micTold++ }
    }

    private val engines = mutableListOf<Engine>()
    private var micGranted = false
    private var micRequests = 0
    private var pendingMic: ((Boolean) -> Unit)? = null
    private val saves = mutableListOf<Triple<String?, Long, Pair<(Float) -> Unit, (CameraSaved?) -> Unit>>>()
    private var started = 0
    private var holds = 0
    private var resumes = 0
    private val screen = mutableListOf<Boolean>()

    private val mic = object : CameraPermission {
        override fun granted() = micGranted
        override fun request(onResult: (Boolean) -> Unit) { micRequests++; pendingMic = onResult }
        override fun openSettings() {}
    }

    private fun item() = ItemV2(
        id = ObjectId.random { Random(1).nextBytes(it) }, thumbId = ObjectId.of(ByteArray(16) { 0x7f }), mediaType = ItemV2.MEDIA_VIDEO,
        mimeType = "video/mp4", plaintextSize = 10, createdAt = 1, addedAt = 1, width = 1920, height = 1080,
        durationMs = 3000, albumIds = emptyList(), modifiedOnImport = false,
    )

    private fun model(): CameraModel {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engines += it } },
            microphone = mic,
            saveVideo = { path, startedAt, progress, done -> saves += Triple(path, startedAt, progress to done) },
            recordingStarted = { started++ },
            holdIdle = { holds++; ({ resumes++ }) },
            keepScreenOn = { screen += it },
            clock = { 1_762_000_000_000 },
        )
        m.start()
        engines.last().events.onOpened()
        engines.last().events.onFlashAvailable(true)
        return m
    }

    @Test
    fun videoModeAsksForTheMicrophoneOnceAndRebindsTheCamera() {
        val m = model()
        assertEquals(CaptureMode.PHOTO, engines.last().boundMode)
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(CaptureMode.VIDEO, engines.last().boundMode)
        assertEquals(1, micRequests)
        pendingMic!!(true)
        micGranted = true
        assertFalse(m.withoutSound)
        m.selectMode(CaptureMode.PHOTO)
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(1, micRequests, "asked only once")
        assertFalse(m.canShoot, "no photo shutter in video mode")
        assertTrue(m.canRecord)
    }

    /** iPhone: Video is bound before the owner answers, so without this the first recording had no sound (build 19). */
    @Test
    fun theOpenCameraIsToldWhenTheMicrophoneIsAllowed() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(0, engines.last().micTold, "not before the answer")
        micGranted = true
        pendingMic!!(true)
        assertEquals(1, engines.last().micTold)
        m.record()
        assertEquals(true, engines.last().withAudio)
    }

    @Test
    fun aRefusedMicrophoneRecordsWithoutSoundAndSaysSo() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        pendingMic!!(false)
        assertEquals(0, engines.last().micTold)
        assertTrue(m.withoutSound)
        m.record()
        assertEquals(false, engines.last().withAudio)
        assertTrue(m.recording)
    }

    @Test
    fun recordingHoldsTheIdleLockKeepsTheScreenOnAndStopSavesTheFile() {
        micGranted = true
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.record()
        val e = engines.last()
        assertEquals(true, e.withAudio)
        assertTrue(m.recording)
        assertEquals(1, started, "the host is told, so leaving the app can still save it")
        assertEquals(1, holds)
        assertEquals(listOf(true), screen)
        e.recordingEvents!!.onDuration(4_200)
        assertEquals(4_200, m.recordedMs)
        m.switchLens()
        assertEquals(1, engines.size, "no lens switch while recording")
        m.selectMode(CaptureMode.PHOTO)
        assertEquals(CaptureMode.VIDEO, m.mode, "no mode switch while recording")

        m.record() // stop
        assertEquals(1, e.stops)
        e.recordingEvents!!.onFinished("rec/a.mp4")
        assertFalse(m.recording)
        assertEquals(1, resumes)
        assertEquals(false, screen.last())
        val (path, startedAt, callbacks) = saves.single()
        assertEquals("rec/a.mp4", path)
        assertEquals(1_762_000_000_000, startedAt)
        assertEquals(0f, m.videoSaving)
        callbacks.first(0.4f)
        assertEquals(0.4f, m.videoSaving)
        callbacks.second(CameraSaved.InVault(item()))
        assertNull(m.videoSaving)
        assertEquals(item().id, m.lastSaved!!.id)
    }

    @Test
    fun aRecordingThatEndsAfterReleaseIsStillSaved() {
        micGranted = true
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.record()
        val e = engines.last()
        m.release() // leaving the app
        assertTrue(e.released)
        assertEquals(1, resumes, "the idle hold goes with the screen")
        e.recordingEvents!!.onFinished("rec/b.mp4")
        assertEquals("rec/b.mp4", saves.single().first, "decision 3: finished and saved, not dropped")
    }

    @Test
    fun aRecordingWithNothingUsableStillReportsItsEnd() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        pendingMic!!(true)
        m.record()
        engines.last().recordingEvents!!.onFinished(null)
        assertFalse(m.recording)
        assertNull(saves.single().first, "the host hears that it ended")
        assertNull(m.videoSaving)
    }

    @Test
    fun aRecordingThatCannotStartIsCounted() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        engines.last().startResult = false
        m.record()
        assertFalse(m.recording)
        assertEquals(1, m.failed)
        assertEquals(0, started)
        assertEquals(0, holds)
    }

    @Test
    fun theTorchWorksInVideoModeOnlyAndGoesOffWhenLeavingIt() {
        val m = model()
        m.toggleTorch()
        assertFalse(m.torch, "photo mode has the flash, not the torch")
        m.selectMode(CaptureMode.VIDEO)
        m.toggleTorch()
        assertTrue(m.torch)
        assertTrue(engines.last().torchOn)
        m.selectMode(CaptureMode.PHOTO)
        assertFalse(m.torch)
        assertFalse(engines.last().torchOn)
    }

    @Test
    fun aNewLensKeepsTheMode() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.switchLens()
        assertEquals(CaptureMode.VIDEO, engines.last().boundMode)
    }
}
