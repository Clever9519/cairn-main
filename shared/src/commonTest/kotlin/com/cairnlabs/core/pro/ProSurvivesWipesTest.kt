package com.cairnlabs.core.pro

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Plan §3.1: `pro` is not vault data. The auto-wipe, the sweeps and the backup set's forget leave it; the duress
 * erase is in `DuressEraseTest`. Here one file system stands for both `filesDir` and `noBackupFilesDir`, the worst case.
 */
class ProSurvivesWipesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val state = ProState(trialStartWall = 1_800_000_000_000, trialUsedMs = 1_000, playStatus = PlayStatus.OWNED)

    private fun vaultWithPro(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { it.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(2_000)), null) }
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        ProStore(fs).write(state)
        return fs
    }

    @Test
    fun theAutoWipeLeavesItAndTheNextSetupDoesNotRestartTheTrial() {
        val fs = vaultWithPro()
        assertTrue(VaultEraser(fs, deleteKeys = {}).erase())
        assertEquals(listOf("pro"), fs.allFiles())
        ProModel(ProStore(fs), FakeProClock(), FakePurchaseStore()).startTrial()
        assertEquals(state, ProStore(fs).read())
    }

    @Test
    fun aWipeFinishedAtLaunchLeavesIt() {
        val fs = vaultWithPro()
        fs.writeDurably(VaultEraser.PENDING, byteArrayOf(0x56, 0x57, 0x50, 1))
        assertTrue(VaultEraser(fs, deleteKeys = {}).finishIfPending())
        assertEquals(state, ProStore(fs).read())
    }

    @Test
    fun theSweepsAndTheBackupSetsForgetLeaveIt() {
        val fs = vaultWithPro()
        val housekeeping = Housekeeping(fs, fs)
        housekeeping.atLaunch()
        housekeeping.onLock()
        BackupSets(BackupSetStore(fs), clock = { 0L }).forget()
        assertEquals(state, ProStore(fs).read())
    }
}
