package com.cairnlabs.core.ui

import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.FlashMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P17.2: the locked camera's words. */
class LockedCameraScreenTest {

    private fun refused(): CameraModel = CameraModel(
        permission = object : CameraPermission {
            override fun granted() = false
            override fun request(onResult: (Boolean) -> Unit) = onResult(false)
            override fun openSettings() {}
        },
        hasLens = { true },
        newEngine = { _: com.cairnlabs.core.camera.Lens, _: CameraEvents ->
            object : CameraEngine {
                override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
                override fun setFlash(mode: FlashMode) {}
                override fun focusAt(x: Float, y: Float) {}
                override fun release() {}
            }
        },
    ).also { it.start() }

    @Test
    fun aRefusedCameraSaysToUnlockThePhoneNotThatTheVaultWillLock() {
        val (locked, retry) = message(refused(), locked = true)!!
        assertEquals(LockedCameraText.DENIED, locked)
        assertTrue(retry)
        val (open, _) = message(refused(), locked = false)!!
        assertFalse("Unlock your phone" in open)
    }

    @Test
    fun theLineAfterEachCaptureIsE2s() {
        assertEquals("Saved. Unlock to see it in the vault.", LockedCameraText.SAVED)
    }

    @Test
    fun withNoVaultItSaysSetUpTheVaultFirst() {
        assertTrue(LockedCameraText.NO_VAULT.startsWith("Set up the vault first"))
        assertTrue(LockedCameraText.NOT_READY.startsWith("Set up the vault first"))
    }

    /** Review M1: in the locked camera, a recording that started and left nothing usable is said as a loss. */
    @Test
    fun anEmptyRecordingCountsAsLostInTheLockedCamera() {
        for (locked in listOf(true, false)) {
            var cameraEvents: CameraEvents? = null
            var recording: com.cairnlabs.core.camera.RecordingEvents? = null
            val m = CameraModel(
                permission = object : CameraPermission {
                    override fun granted() = true
                    override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                    override fun openSettings() {}
                },
                hasLens = { true },
                newEngine = { _: com.cairnlabs.core.camera.Lens, e: CameraEvents ->
                    cameraEvents = e
                    object : CameraEngine {
                        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
                        override fun setFlash(mode: FlashMode) {}
                        override fun focusAt(x: Float, y: Float) {}
                        override fun release() {}
                        override fun startRecording(withAudio: Boolean, events: com.cairnlabs.core.camera.RecordingEvents): Boolean {
                            recording = events
                            return true
                        }
                    }
                },
                saveVideo = { _, _, _, done -> done(null) },
                emptyRecordingIsLost = locked,
            )
            m.start()
            cameraEvents!!.onOpened()
            m.selectMode(com.cairnlabs.core.camera.CaptureMode.VIDEO)
            m.record()
            assertTrue(m.recording)
            recording!!.onFinished(null)
            assertFalse(m.recording)
            assertEquals(if (locked) 1 else 0, m.failed, "locked: $locked")
        }
    }

    /** P24.5 (plan F3.4): no vault says so first; then Pro ended asks for Pro; then not ready; only READY takes anything. */
    @Test
    fun theStartAsksForProAfterAVaultExistsAndBeforeAnythingElse() {
        assertEquals(LockedCameraStart.NO_VAULT, lockedStart(vaultExists = false, proEnded = true, available = false))
        assertEquals(LockedCameraStart.NO_VAULT, lockedStart(vaultExists = false, proEnded = false, available = true))
        assertEquals(LockedCameraStart.NEEDS_PRO, lockedStart(vaultExists = true, proEnded = true, available = true))
        assertEquals(LockedCameraStart.NEEDS_PRO, lockedStart(vaultExists = true, proEnded = true, available = false))
        assertEquals(LockedCameraStart.NOT_READY, lockedStart(vaultExists = true, proEnded = false, available = false))
        assertEquals(LockedCameraStart.READY, lockedStart(vaultExists = true, proEnded = false, available = true))
    }

    @Test
    fun theNeedsProWords() {
        assertEquals("Camera from your home screen is part of Pro.", LockedCameraText.NEEDS_PRO)
        assertEquals("Recording from your home screen is part of Pro.", LockedRecorderText.NEEDS_PRO)
        // The disguise may be on: the button never names the app.
        assertEquals("Open the app", LockedCameraText.OPEN_APP)
    }
}
