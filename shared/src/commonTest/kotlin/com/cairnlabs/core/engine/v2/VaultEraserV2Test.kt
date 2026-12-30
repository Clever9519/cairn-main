package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P14.7a: the auto-wipe on a v2 vault erases every area (spec v2 §11). */
class VaultEraserV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** An owner with an item and a decoy. */
    private fun twoAreas(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.addItem(TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(20_000)), null)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        }
        return fs
    }

    @Test
    fun theSlotTableOverwriteAloneLeavesNoAreaOpenable() {
        val fs = twoAreas()
        VaultEraser.destroySlotTable(fs, "vault") { ByteArray(it) { 7 } }
        // Wrong or damaged, it does not matter which: nothing opens, the phrases included.
        assertFailsWith<Exception> { TestVaultsV2.open(fs) }
        assertFailsWith<Exception> { TestVaultsV2.open(fs, TestVaultsV2.otherPin) }
        TestVaultsV2.phrase().use { p -> assertFailsWith<Exception> { VaultStoreV2(fs).unlockWithPhrase(p) } }
        TestVaultsV2.otherPhrase().use { p -> assertFailsWith<Exception> { VaultStoreV2(fs).unlockWithPhrase(p) } }
    }

    @Test
    fun eraseRemovesEveryVaultFolder() {
        val fs = twoAreas()
        fs.createDirectories(VaultEraser.UPGRADE)
        fs.writeDurably("${VaultEraser.UPGRADE}/index", byteArrayOf(1))
        var deleted = 0
        assertTrue(VaultEraser(fs, deleteKeys = { deleted++ }).erase())
        assertEquals(VaultFolder.NONE, VaultFolder.detect(fs))
        assertEquals(emptyList(), fs.allFiles())
        assertEquals(1, deleted)
    }

    @Test
    fun aWipeCutShortIsFinishedAtTheNextLaunch() {
        val before = twoAreas()
        val counter = CrashingFileSystem(before.copy())
        VaultEraser(counter, deleteKeys = {}).erase()
        for (step in 1..counter.steps) {
            val disk = before.copy()
            runCatching { VaultEraser(CrashingFileSystem(disk, step), deleteKeys = {}).erase() }.exceptionOrNull()?.let {
                assertTrue(it is SimulatedCrash, "step $step: $it")
            }
            val pending = disk.exists(VaultEraser.PENDING)
            VaultEraser(disk, deleteKeys = {}).finishIfPending()
            if (!pending && VaultFolder.detect(disk) == VaultFolder.V2) {
                // The marker was never written: nothing was destroyed.
                TestVaultsV2.open(disk).close()
            } else {
                assertEquals(emptyList(), disk.allFiles(), "step $step")
            }
        }
    }
}
