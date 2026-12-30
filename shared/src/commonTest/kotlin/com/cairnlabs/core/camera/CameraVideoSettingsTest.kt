package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P8.12: video quality up to 4K, mirrored front videos, mute while recording, early-stop notices. */
class CameraVideoSettingsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Engine(val events: CameraEvents) : CameraEngine {
        val videoOptions = mutableListOf<VideoOptions>()
        val mutes = mutableListOf<Boolean>()
        var recordingEvents: RecordingEvents? = null
        var withAudio: Boolean? = null
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setVideoOptions(options: VideoOptions) { videoOptions += options }
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
            this.withAudio = withAudio
            recordingEvents = events
            return true
        }
        override fun setRecordingMuted(muted: Boolean) { mutes += muted }
        override fun release() {}
    }

    private val engines = mutableListOf<Engine>()
    private val choices = mutableListOf<CameraChoices>()
    private var micGranted = true

    private fun model(initial: CameraChoices = CameraChoices(), qualities: Set<VideoQuality> = setOf(VideoQuality.HD, VideoQuality.FHD, VideoQuality.UHD)): CameraModel {
        val mic = object : CameraPermission {
            override fun granted() = micGranted
            override fun request(onResult: (Boolean) -> Unit) = onResult(micGranted)
            override fun openSettings() {}
        }
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engines += it } },
            microphone = mic,
            choices = initial,
            onChoices = { choices += it },
        )
        m.start()
        engines.last().events.onOpened()
        m.selectMode(CaptureMode.VIDEO)
        engines.last().events.onVideoAbilities(VideoAbilities(qualities = qualities))
        return m
    }

    @Test
    fun theChosenQualityGoesToTheEngineAndIsSaved() {
        val m = model()
        m.selectVideoQuality(VideoQuality.UHD)
        assertEquals(VideoQuality.UHD, engines.last().videoOptions.last().quality)
        assertEquals(VideoQuality.UHD, choices.last().video.quality)
        assertEquals(VideoQuality.UHD, m.recordingQuality)
        model(choices.last())
        assertEquals(VideoQuality.UHD, engines.last().videoOptions.first().quality, "a new camera opens with it")
    }

    @Test
    fun aQualityTheLensLacksRecordsAtTheNextSmaller() {
        val m = model(CameraChoices(video = VideoOptions(quality = VideoQuality.UHD)), qualities = setOf(VideoQuality.HD, VideoQuality.FHD))
        assertEquals(VideoQuality.FHD, m.recordingQuality)
        val tiny = model(CameraChoices(video = VideoOptions(quality = VideoQuality.SD)), qualities = setOf(VideoQuality.HD))
        assertEquals(VideoQuality.HD, tiny.recordingQuality, "nothing smaller: the smallest it has")
    }

    @Test
    fun theChipCyclesThroughWhatTheLensCanRecord() {
        val m = model(qualities = setOf(VideoQuality.HD, VideoQuality.FHD, VideoQuality.UHD))
        val seen = (1..3).map { m.cycleVideoQuality(); m.videoOptions.quality }
        assertEquals(listOf(VideoQuality.UHD, VideoQuality.HD, VideoQuality.FHD), seen)
    }

    @Test
    fun beforeTheLensReportsItsSizesNothingIsGuessed() {
        val m = model(qualities = emptySet())
        assertNull(m.recordingQuality)
        m.cycleVideoQuality()
        assertEquals(VideoQuality.FHD, m.videoOptions.quality)
    }

    @Test
    fun mirroringFrontVideosIsAVideoOption() {
        val m = model()
        m.setMirrorFrontVideos(false)
        assertFalse(engines.last().videoOptions.last().mirrorFront)
        assertFalse(choices.last().video.mirrorFront)
    }

    @Test
    fun aRecordingWithSoundCanBeMutedAndUnmutedAndStartsUnmuted() {
        val m = model()
        m.record()
        assertTrue(m.recordingWithSound)
        m.toggleMute()
        m.toggleMute()
        m.toggleMute()
        assertEquals(listOf(true, false, true), engines.last().mutes)
        assertTrue(m.muted)
        engines.last().recordingEvents!!.onFinished(null)
        assertFalse(m.muted)
        m.record()
        assertFalse(m.muted, "the next recording starts with sound")
    }

    @Test
    fun aSilentRecordingHasNothingToMute() {
        micGranted = false
        val m = model()
        m.record()
        assertFalse(m.recordingWithSound)
        m.toggleMute()
        assertTrue(engines.last().mutes.isEmpty())
    }

    @Test
    fun anEarlyStopIsShownUntilTheNextRecording() {
        val m = model()
        m.record()
        engines.last().recordingEvents!!.onStoppedEarly(RecordingStop.STORAGE_FULL)
        engines.last().recordingEvents!!.onFinished(null)
        assertEquals(RecordingStop.STORAGE_FULL, m.recordingNotice)
        m.record()
        assertNull(m.recordingNotice)
    }

    @Test
    fun theOptionsCannotChangeWhileRecording() {
        val m = model()
        m.record()
        m.selectVideoQuality(VideoQuality.UHD)
        assertEquals(VideoQuality.FHD, m.videoOptions.quality)
    }
}
