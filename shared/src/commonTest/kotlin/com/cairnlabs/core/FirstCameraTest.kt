package com.cairnlabs.core

import com.cairnlabs.core.camera.CameraStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P31.9: the first camera after setup. */
class FirstCameraTest {
    private fun ends(saved: Boolean = false, busy: Boolean = false, status: CameraStatus = CameraStatus.PREVIEWING, scanning: Boolean = false) =
        firstCameraEnds(saved, busy, status, scanning)

    @Test
    fun itStaysOpenWhileThereIsNothingYet() {
        for (status in listOf(CameraStatus.OPENING, CameraStatus.ASKING, CameraStatus.PREVIEWING)) assertNull(ends(status = status))
    }

    @Test
    fun theFirstPhotoOrVideoInTheVaultEndsIt() {
        assertEquals(FirstCameraEnd.SAVED, ends(saved = true))
        // A photo taken during a recording waits for the video.
        assertNull(ends(saved = true, busy = true))
    }

    @Test
    fun noCameraToUseEndsIt() {
        for (status in listOf(CameraStatus.DENIED, CameraStatus.NO_CAMERA, CameraStatus.ERROR)) {
            assertEquals(FirstCameraEnd.NOTHING, ends(status = status), status.name)
            // Pages in hand are not thrown away.
            assertNull(ends(status = status, scanning = true), status.name)
        }
        assertEquals(FirstCameraEnd.SAVED, ends(saved = true, status = CameraStatus.ERROR))
    }

    @Test
    fun theWords() {
        assertEquals(
            "Saved straight to your vault. Not in your gallery, not anywhere else on your phone. Next: move photos in from your gallery.",
            FirstCameraEnd.SAVED.note,
        )
        assertEquals("Move photos in from your gallery.", FirstCameraEnd.NOTHING.note)
    }
}
