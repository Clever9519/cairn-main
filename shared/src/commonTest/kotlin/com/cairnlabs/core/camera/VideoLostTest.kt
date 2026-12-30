package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * docs/SAFETY_REVIEW_CLOUD_3.md, fault 6: a long video still being saved when the app was left was lost without a word, as the camera screen
 * that counts the failure was gone. The model now says it to whoever is left to tell the owner.
 */
class VideoLostTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private var events: RecordingEvents? = null
    private var done: ((CameraSaved?) -> Unit)? = null
    private var lost = 0

    private inner class Engine : CameraEngine {
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setMode(mode: CaptureMode) {}
        override fun setTorch(on: Boolean) {}
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
            this@VideoLostTest.events = events
            return true
        }
        override fun stopRecording() {}
        override fun release() {}
    }

    private fun recording(): CameraModel {
        val allowed = object : CameraPermission {
            override fun granted() = true
            override fun request(onResult: (Boolean) -> Unit) = onResult(true)
            override fun openSettings() {}
        }
        lateinit var opened: CameraEvents
        val m = CameraModel(
            permission = allowed,
            hasLens = { true },
            newEngine = { _, events -> opened = events; Engine() },
            microphone = allowed,
            saveVideo = { _, _, _, done -> this.done = done },
            clock = { 1L },
        )
        m.onVideoLost = { lost++ }
        m.start()
        opened.onOpened()
        m.selectMode(CaptureMode.VIDEO)
        m.record()
        return m
    }

    @Test
    fun aVideoThatCouldNotBeSavedIsSaidAlsoAfterTheScreenIsGone() {
        val m = recording()
        events!!.onDuration(600_000)
        m.release() // the app was left, and the screen went with it
        events!!.onFinished("rec/a.mp4")
        assertEquals(0, lost, "still being saved")
        done!!(null) // the 60 s ran out: the vault locked
        assertEquals(1, lost)
    }

    @Test
    fun aRecordingThatEndedWithNoFileIsSaidOnlyIfSomethingWasRecorded() {
        recording()
        events!!.onDuration(9_000)
        events!!.onFinished(null)
        done!!(null)
        assertEquals(1, lost)

        recording()
        events!!.onFinished(null) // let go again at once: nothing there to lose
        done!!(null)
        assertEquals(1, lost)
    }

    @Test
    fun aSavedVideoIsNotLost() {
        recording()
        events!!.onDuration(9_000)
        events!!.onFinished("rec/a.mp4")
        done!!(
            CameraSaved.InVault(
                ItemV2(
                    id = ObjectId.random { Random(1).nextBytes(it) }, thumbId = ObjectId.of(ByteArray(16) { 0x7f }), mediaType = ItemV2.MEDIA_VIDEO,
                    mimeType = "video/mp4", plaintextSize = 10, createdAt = 1, addedAt = 1, width = 1920, height = 1080,
                    durationMs = 9_000, albumIds = emptyList(), modifiedOnImport = false,
                ),
            ),
        )
        assertEquals(0, lost)
    }
}
