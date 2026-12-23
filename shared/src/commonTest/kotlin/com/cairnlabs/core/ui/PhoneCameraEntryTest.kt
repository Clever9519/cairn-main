package com.cairnlabs.core.ui

import com.cairnlabs.core.backToCameraAfter
import com.cairnlabs.core.AfterPhoneCamera
import com.cairnlabs.core.afterPhoneCamera
import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.PhoneCameraOutcome
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P8.17: the camera button opens the vault camera, and the phone's camera is inside it. */
class PhoneCameraEntryTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun thePhoneCameraFollowsTheVaultCamerasMode() {
        assertEquals("Phone camera photo", phoneCameraLabel(CaptureMode.PHOTO))
        assertEquals("Phone camera video", phoneCameraLabel(CaptureMode.VIDEO))
    }

    @Test
    fun itIsOfferedOnlyWhileTheCameraIsReadyAndIdle() {
        assertTrue(phoneCameraOffered(CameraStatus.PREVIEWING, recording = false, videoSaving = null))
        assertFalse(phoneCameraOffered(CameraStatus.PREVIEWING, recording = true, videoSaving = null), "pause takes its place")
        assertFalse(phoneCameraOffered(CameraStatus.PREVIEWING, recording = false, videoSaving = 0.4f), "a video is being saved")
        for (status in CameraStatus.entries - CameraStatus.PREVIEWING) {
            assertFalse(phoneCameraOffered(status, recording = false, videoSaving = null), "$status")
        }
    }

    /** 2026-11-16, asked for on the S25: a saved phone-camera photo goes straight back to the phone camera, for the next one. */
    @Test
    fun aSavedPhonePhotoOpensThePhoneCameraAgainForTheNextOne() {
        assertEquals(AfterPhoneCamera.PHONE_CAMERA, afterPhoneCamera(CaptureMode.PHOTO, PhoneCameraOutcome.SAVED))
        assertEquals(AfterPhoneCamera.VAULT_CAMERA, afterPhoneCamera(CaptureMode.PHOTO, PhoneCameraOutcome.CANCELLED), "Back in the phone camera ends the run")
        assertEquals(AfterPhoneCamera.VAULT_CAMERA, afterPhoneCamera(CaptureMode.VIDEO, PhoneCameraOutcome.SAVED), "a video is not looped")
        assertEquals(AfterPhoneCamera.VAULT_CAMERA, afterPhoneCamera(CaptureMode.PHOTO, PhoneCameraOutcome.BUSY))
        for (loud in listOf(PhoneCameraOutcome.LOCKED, PhoneCameraOutcome.FAILED, PhoneCameraOutcome.NO_PERMISSION)) {
            assertEquals(AfterPhoneCamera.GRID, afterPhoneCamera(CaptureMode.PHOTO, loud), "$loud stays on the grid, where its notice shows")
        }
    }

    @Test
    fun afterThePhoneCameraOnlyALossOrRefusalStaysOnTheGrid() {
        for (quiet in listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.BUSY)) {
            assertTrue(backToCameraAfter(quiet), "$quiet goes back to the vault camera")
        }
        for (loud in PhoneCameraOutcome.entries - listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.BUSY)) {
            assertFalse(backToCameraAfter(loud), "$loud stays on the grid, where its notice shows")
        }
    }

    /** P21.6: the sheet is Owner's one line (Camera board); only the words changed, not the grace rules. */
    @Test
    fun theSheetIsOwnersOneLine() {
        assertEquals("Use your phone's camera", PhoneCameraSheetText.TITLE)
        assertEquals(
            "Your phone maker's own camera gives you its sharpest photos and every mode it has. " +
                "What you take comes straight back into the vault.",
            PhoneCameraSheetText.BODY,
        )
        assertEquals("Open phone camera", PhoneCameraSheetText.OPEN)
        assertEquals("Don't show this again", PhoneCameraSheetText.DONT_SHOW)
        // It promises nothing the grace rules don't keep: no time, no gallery.
        for (word in listOf("second", "minute", "gallery")) assertFalse(word in PhoneCameraSheetText.BODY, word)
    }

    /** P21.6: the button left of the shutter says what it is in words, as Owner asked. */
    @Test
    fun thePhoneCameraButtonIsLabelled() {
        assertEquals("Phone camera", PHONE_CAMERA_BUTTON)
    }

    /** Coming back from a phone camera video, the vault camera opens in Video, set before it starts. */
    @Test
    fun aCameraToldVideoBeforeItStartsOpensInVideo() {
        var engineMode: CaptureMode? = null
        var events: CameraEvents? = null
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, e ->
                events = e
                object : CameraEngine {
                    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
                    override fun setFlash(mode: FlashMode) {}
                    override fun focusAt(x: Float, y: Float) {}
                    override fun setMode(mode: CaptureMode) { engineMode = mode }
                    override fun release() {}
                }
            },
        )
        m.selectMode(CaptureMode.VIDEO)
        m.start()
        events!!.onOpened()
        assertEquals(CaptureMode.VIDEO, m.mode)
        assertEquals(CaptureMode.VIDEO, engineMode, "the engine is bound for video from the start")
    }
}
