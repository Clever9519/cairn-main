package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P4.5: the sweeps the app runs at launch and on lock (spec §1, §9; CLAUDE.md rule 6). */
class HousekeepingTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun atLaunchEverythingTemporaryGoesAndTheVaultStays() {
        val files = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        AppVaults.create(files).close()
        files.writeDurably("vault/tmp/manifest", ByteArray(10))
        files.createDirectories("vault.new/files")
        files.createDirectories("share")
        files.writeDurably("share/photo.jpg", ByteArray(10))
        noBackup.createDirectories("rec")
        noBackup.writeDurably("rec/clip.mp4", ByteArray(10))

        Housekeeping(files, noBackup).atLaunch()

        assertTrue(files.list("vault/tmp").isEmpty())
        assertFalse(files.exists("vault.new"))
        assertTrue(files.list("share").isEmpty())
        assertTrue(noBackup.list("rec").isEmpty())
        AppVaults.open(files).close()
    }

    @Test
    fun onLockShareAndRecAreEmptied() {
        val files = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        files.createDirectories("share")
        files.writeDurably("share/photo.jpg", ByteArray(10))
        noBackup.createDirectories("rec")
        noBackup.writeDurably("rec/clip.mp4", ByteArray(10))

        Housekeeping(files, noBackup).onLock()

        assertTrue(files.list("share").isEmpty())
        assertTrue(noBackup.list("rec").isEmpty(), "a recording not saved by the lock is deleted (P7.3, spec §1)")
    }

    /** P8.6: the phone camera's temp photo, in `<filesDir>/capture/`, goes at launch and on lock like `share/`. */
    @Test
    fun thePhoneCamerasTempPhotoGoesAtLaunchAndOnLock() {
        val files = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        files.createDirectories("capture")
        files.writeDurably("capture/0123456789abcdef0123456789abcdef.jpg", ByteArray(10))
        Housekeeping(files, noBackup).atLaunch()
        assertTrue(files.list("capture").isEmpty(), "swept at launch: a photo written while the app was killed")

        files.writeDurably("capture/fedcba9876543210fedcba9876543210.jpg", ByteArray(10))
        Housekeeping(files, noBackup).onLock()
        assertTrue(files.list("capture").isEmpty(), "swept on lock: a shot the vault can no longer take in")
    }

    /** P8.8: one sweep that fails neither stops the ones after it nor escapes to crash the worker thread. */
    @Test
    fun aSweepThatFailsDoesNotStopTheOthers() {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        AppVaults.create(disk).close()
        disk.writeDurably("vault/tmp/manifest", ByteArray(10))
        disk.createDirectories("share")
        disk.writeDurably("share/stuck.jpg", ByteArray(10))
        disk.createDirectories("capture")
        disk.writeDurably("capture/0123456789abcdef0123456789abcdef.jpg", ByteArray(10))
        noBackup.createDirectories("rec")
        noBackup.writeDurably("rec/clip.mp4", ByteArray(10))
        val files = com.cairnlabs.core.io.FailingFileSystem(disk).apply {
            undeletable += "vault/tmp/manifest"
            undeletable += "share/stuck.jpg"
        }

        Housekeeping(files, noBackup).atLaunch()
        assertTrue(disk.list("capture").isEmpty(), "at launch: the folders after the failed ones are still swept")
        assertTrue(noBackup.list("rec").isEmpty())

        disk.writeDurably("capture/fedcba9876543210fedcba9876543210.jpg", ByteArray(10))
        noBackup.writeDurably("rec/clip.mp4", ByteArray(10))
        Housekeeping(files, noBackup).onLock()
        assertTrue(disk.list("capture").isEmpty(), "on lock too")
        assertTrue(noBackup.list("rec").isEmpty())

        files.undeletable.clear()
        Housekeeping(files, noBackup).atLaunch()
        assertTrue(disk.list("share").isEmpty(), "what a failed sweep left goes at the next one")
        assertTrue(disk.list("vault/tmp").isEmpty())
    }

    @Test
    fun aFreshInstallHasNothingToSweep() {
        Housekeeping(MemoryFileSystem(), MemoryFileSystem()).atLaunch()
    }
}
