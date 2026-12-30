package com.cairnlabs.core.session

import com.cairnlabs.core.PHONE_CAMERA_CUT_SHORT
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlockNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21 phone check F7: a phone-camera shot lost because Android closed the app is said once after the next unlock. */
class PhoneCameraCutShortTest {

    @Test
    fun aLeftoverCaptureFileIsSweptAndToldOnce() {
        val files = MemoryFileSystem()
        files.createDirectories("capture")
        files.writeDurably("capture/0123456789abcdef0123456789abcdef.jpg", ByteArray(10))
        val housekeeping = Housekeeping(files, MemoryFileSystem())

        housekeeping.atLaunch()

        assertTrue(files.list("capture").isEmpty(), "the plaintext still goes (rule 6)")
        assertTrue(housekeeping.takePhoneCameraCutShort())
        assertFalse(housekeeping.takePhoneCameraCutShort(), "said once")
    }

    @Test
    fun nothingLeftNothingSaid() {
        val files = MemoryFileSystem()
        files.createDirectories("capture")
        val housekeeping = Housekeeping(files, MemoryFileSystem())
        housekeeping.atLaunch()
        assertFalse(housekeeping.takePhoneCameraCutShort())

        val none = Housekeeping(MemoryFileSystem(), MemoryFileSystem())
        none.atLaunch()
        assertFalse(none.takePhoneCameraCutShort(), "no capture folder at all")
    }

    @Test
    fun aLockSweepIsNotACutShortShot() {
        val files = MemoryFileSystem()
        files.createDirectories("capture")
        files.writeDurably("capture/a.jpg", ByteArray(10))
        val housekeeping = Housekeeping(files, MemoryFileSystem())
        housekeeping.onLock()
        assertFalse(housekeeping.takePhoneCameraCutShort(), "a lock has its own notice (P8.6)")
    }

    @Test
    fun theNoticeSaysWhatHappenedAndWhatToChange() {
        assertTrue(PHONE_CAMERA_CUT_SHORT.contains("deleted, not saved"))
        assertTrue(PHONE_CAMERA_CUT_SHORT.contains("While using the app"))
        assertEquals("$PHONE_CAMERA_CUT_SHORT\n1 item", unlockNotice(null, PHONE_CAMERA_CUT_SHORT, "1 item"))
    }
}
