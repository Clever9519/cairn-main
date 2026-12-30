package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** P5.4: changing the pattern or PIN by a header-only commit (spec §2.3, §7.2). */
class ChangeUnlockSecretTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val newPin = "83920571".encodeToByteArray()
    private val photoBytes = content(70_000)

    private fun vaultWithPhoto(): Pair<MemoryFileSystem, String> {
        val fs = MemoryFileSystem()
        val item = TestVaults.create(fs).use { it.addItem(photo(), source(photoBytes), null) }
        return fs to item.id.toHex()
    }

    private fun openNew(fs: VaultFileSystem) = VaultStore(fs).openWithPattern(newPin, TestVaults.hardware)

    private fun slots(fs: VaultFileSystem) =
        VaultHeader.decode(fs.readBytes("vault/vault.hdr")).slotTable.toList().chunked(KeySlots.SLOT_BYTES)

    @Test
    fun onlyTheNewSecretOpensAndThePhotosAreUntouched() {
        val (fs, id) = vaultWithPhoto()
        val blobBefore = fs.readBytes("vault/files/$id.blob")
        val manifestBefore = fs.readBytes("vault/manifest")
        TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) }

        assertFailsWith<WrongCredentialException> { TestVaults.open(fs) }
        openNew(fs).use { vault ->
            assertContentEquals(photoBytes, TestVaults.readAll(vault, vault.manifest.items.single()))
        }
        assertContentEquals(blobBefore, fs.readBytes("vault/files/$id.blob"), "nothing re-encrypted")
        assertContentEquals(manifestBefore, fs.readBytes("vault/manifest"), "the manifest is untouched")
    }

    @Test
    fun theRecoveryPhraseStillOpensIt() {
        val (fs, _) = vaultWithPhoto()
        TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) }
        TestVaults.phrase().use { VaultStore(fs).openWithRecoveryPhrase(it).close() }
    }

    @Test
    fun onlySlotZeroChangesAndTheSaltAndParametersStay() {
        val (fs, _) = vaultWithPhoto()
        val before = slots(fs)
        val headerBefore = VaultHeader.decode(fs.readBytes("vault/vault.hdr"))
        TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) }
        val after = slots(fs)
        assertNotEquals(before[0], after[0])
        for (i in 1 until KeySlots.SLOT_COUNT) assertEquals(before[i], after[i], "slot $i")
        val headerAfter = VaultHeader.decode(fs.readBytes("vault/vault.hdr"))
        assertContentEquals(headerBefore.unlockSalt, headerAfter.unlockSalt, "spec §2.1: the salt does not change")
        assertEquals(headerBefore.unlockParameters, headerAfter.unlockParameters)
    }

    @Test
    fun itCanBeChangedTwiceAndBack() {
        val (fs, _) = vaultWithPhoto()
        TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) }
        openNew(fs).use { it.changeUnlockSecret(TestVaults.pattern, TestVaults.hardware) }
        TestVaults.open(fs).close()
    }

    @Test
    fun aRolledBackHeaderIsRefused() {
        val (fs, _) = vaultWithPhoto()
        val vault = TestVaults.open(fs)
        fs.writeDurably("vault/vault.hdr", fs.readBytes("vault/vault.hdr").also { it[300] = (it[300] + 1).toByte() })
        assertFailsWith<RollbackDetectedException> { vault.changeUnlockSecret(newPin, TestVaults.hardware) }
        vault.close()
    }

    @Test
    fun aLockedVaultRefuses() {
        val (fs, _) = vaultWithPhoto()
        val vault = TestVaults.open(fs)
        vault.lock()
        assertFailsWith<VaultLockedException> { vault.changeUnlockSecret(newPin, TestVaults.hardware) }
    }

    /** After a crash: the vault opens with the old secret or the new one, never neither, and the photo reads. */
    private fun checkAfter(disk: MemoryFileSystem, id: String, where: String, mustBeNew: Boolean) {
        val openEither = { fs: VaultFileSystem ->
            runCatching { openNew(fs) }.getOrNull() ?: TestVaults.open(fs).also {
                assertTrue(!mustBeNew, "$where: the new secret must have survived")
            }
        }
        CrashChecks.recoverAndCheck(disk, mapOf(id to photoBytes), where = where, open = openEither)
    }

    @Test
    fun aCrashAtAnyStepLeavesTheOldSecretOrTheNew() {
        val (before, id) = vaultWithPhoto()
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) } }
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(disk, step)) }
            checkAfter(disk, id, "crash before step $step", mustBeNew = false)
        }
    }

    @Test
    fun aPowerCutAtAnyStepLeavesTheOldSecretOrTheNewAndAFinishedOneSurvives() {
        val (before, id) = vaultWithPhoto()
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.changeUnlockSecret(newPin, TestVaults.hardware) } }
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        operation(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(live, step)) }
            checkAfter(live.afterPowerCut(), id, "power cut before step $step", mustBeNew = false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        operation(live)
        checkAfter(live.afterPowerCut(), id, "power cut after it returned", mustBeNew = true)
    }
}
