package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P5.4c: erasing the vault for good, in an order a crash cannot undo. */
class VaultEraserTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private var keysDeleted = 0

    private fun fullVault(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { it.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(20_000)), null) }
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        AppSettingsStore(fs).write(AppSettings(autoWipe = true))
        // P8.10: the camera's settings go with the vault.
        com.cairnlabs.core.settings.CameraSettingsStore(fs).write(com.cairnlabs.core.camera.CameraChoices(selfLight = true))
        return fs
    }

    private fun eraser(fs: com.cairnlabs.core.io.VaultFileSystem) = VaultEraser(fs, deleteKeys = { keysDeleted++ })

    @Test
    fun everythingGoesAndTheKeysAreDeleted() {
        val fs = fullVault()
        assertTrue(eraser(fs).erase())
        assertEquals(emptyList(), fs.allFiles())
        assertFalse(VaultStore(fs).exists())
        assertEquals(1, keysDeleted)
    }

    @Test
    fun onceTheSlotTableIsOverwrittenNothingOpensItNotEvenThePhrase() {
        val fs = fullVault()
        // Stop right after step 2: the marker and the overwritten slot table.
        fs.writeDurably(VaultEraser.PENDING, byteArrayOf(0x56, 0x57, 0x50, 1))
        fs.overwriteDurably("vault/vault.hdr", VaultEraser.SLOT_TABLE_OFFSET, ByteArray(1024) { 3 })
        assertFailsWith<Exception> { TestVaults.open(fs) }
        assertFailsWith<Exception> {
            TestVaults.phrase().use { VaultStore(fs).repairWithRecoveryPhrase(it, byteArrayOf(3, 4, 5, 8), TestVaults.hardware, TestVaults.PARAMETERS, now = 1) }
        }
    }

    @Test
    fun aWipeCutShortAtAnyStepIsFinishedAtTheNextLaunchOrNeverStarted() {
        val before = fullVault()
        val counter = CrashingFileSystem(before.copy())
        eraser(counter).erase()
        for (step in 1..counter.steps) {
            val disk = before.copy()
            runCatching { eraser(CrashingFileSystem(disk, step)).erase() }.exceptionOrNull()?.let {
                assertTrue(it is SimulatedCrash, "step $step: $it")
            }
            if (disk.exists(VaultEraser.PENDING)) {
                assertTrue(eraser(disk).finishIfPending(), "step $step")
                assertEquals(emptyList(), disk.allFiles(), "step $step: finished at launch")
            } else if (disk.exists("vault/vault.hdr")) {
                // The marker never became durable, so nothing was destroyed.
                TestVaults.open(disk).close()
            } else {
                // Past the end: the marker itself was the last thing deleted.
                assertFalse(VaultStore(disk).exists(), "step $step")
            }
        }
    }

    @Test
    fun nothingPendingMeansNothingHappensAtLaunch() {
        val fs = fullVault()
        assertFalse(eraser(fs).finishIfPending())
        TestVaults.open(fs).close()
        assertEquals(0, keysDeleted)
    }

    @Test
    fun aMissingVaultStillClearsTheRest() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        assertTrue(eraser(fs).erase())
        assertEquals(emptyList(), fs.allFiles())
    }
}
