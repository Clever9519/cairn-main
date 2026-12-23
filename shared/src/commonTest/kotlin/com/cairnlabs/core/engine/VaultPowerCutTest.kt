package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Spec §9 under a power cut, not only a killed process (finding N-1). Each
 * test cuts the power before every disk step of an operation and once just
 * after it returns, keeps only what [PowerCutFileSystem] says reached storage,
 * and checks two things:
 *
 * - **Consistency:** the vault opens, in the old state or the new one, and
 *   every item the manifest names reads back intact.
 * - **Durability:** once the operation has returned, its result survives. A
 *   capture the app reported as saved is never lost.
 *
 * [VaultCrashTest] covers a killed process, where the kernel still writes
 * everything out; this covers the case where it does not.
 */
class VaultPowerCutTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** [check] gets the disk after the cut, where it was, and whether [operation] had returned. */
    private fun cutPowerAtEveryStep(
        before: MemoryFileSystem,
        operation: (VaultFileSystem) -> Unit,
        check: (disk: MemoryFileSystem, where: String, returned: Boolean) -> Unit,
    ) {
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        operation(counter)
        val steps = counter.steps
        assertTrue(steps > 0)
        for (step in 1..steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash>("step $step of $steps") { operation(CrashingFileSystem(live, step)) }
            check(live.afterPowerCut(), "power cut before step $step of $steps", false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        operation(live)
        check(live.afterPowerCut(), "power cut after it returned", true)
    }

    @Test
    fun aCreatedVaultSurvivesAPowerCut() {
        cutPowerAtEveryStep(MemoryFileSystem(), { TestVaults.create(it).close() }) { disk, where, returned ->
            VaultStore(disk).launchSweep()
            assertFalse(disk.exists("vault.new"), where)
            if (returned) assertTrue(VaultStore(disk).exists(), "$where: the vault is gone")
            if (VaultStore(disk).exists()) CrashChecks.recoverAndCheck(disk, emptyMap(), where = where)
        }
    }

    @Test
    fun anAddedItemSurvivesAPowerCut() {
        val before = MemoryFileSystem()
        val existing = content(1_000, seed = 3)
        val existingItem = TestVaults.create(before).use { it.addItem(photo(), source(existing), null) }
        val bytes = content(70_000)
        val thumb = content(900, seed = 4)

        cutPowerAtEveryStep(before, { fs -> TestVaults.open(fs).use { it.addItem(photo(), source(bytes), thumb) } }) { disk, where, returned ->
            val names = disk.list("vault/files").map { it.removeSuffix(".blob") }
            val expected = names.associateWith { if (it == existingItem.id.toHex()) existing else bytes }
            val items = CrashChecks.recoverAndCheck(disk, expected, names.associateWith { thumb } - existingItem.id.toHex(), where)
            assertTrue(items.any { it.id == existingItem.id }, "$where: the existing item survives")
            if (returned) assertEquals(2, items.size, "$where: the item reported as saved is gone")
        }
    }

    @Test
    fun aDeletedItemIsNeverLeftListedWithItsKeyDestroyed() {
        val before = MemoryFileSystem()
        val bytes = content(70_000)
        val thumb = content(500)
        val item = TestVaults.create(before).use { it.addItem(photo(), source(bytes), thumb) }

        cutPowerAtEveryStep(before, { fs -> TestVaults.open(fs).use { it.deleteItem(item.id) } }) { disk, where, returned ->
            // recoverAndCheck reads every listed item back, so a listed item
            // whose wrapped key was already overwritten fails here.
            val items = CrashChecks.recoverAndCheck(disk, mapOf(item.id.toHex() to bytes), mapOf(item.id.toHex() to thumb), where)
            if (returned) assertEquals(0, items.size, "$where: the delete was undone")
        }
    }

    @Test
    fun finishingAnInterruptedCommitSurvivesAPowerCut() {
        // As in VaultCrashTest: the manifest was renamed into place and the
        // final state write never happened, so open must finish the commit.
        val clean = MemoryFileSystem()
        TestVaults.create(clean).close()
        val counter = CrashingFileSystem(clean.copy())
        TestVaults.open(counter).use { it.addItem(photo(), source(content(10)), null) }
        val pendingDisk = clean.copy()
        val finalStateWrite = counter.steps - 2 // the last steps are: state to tmp, rename, sync vault/
        assertFailsWith<SimulatedCrash> {
            TestVaults.open(CrashingFileSystem(pendingDisk, finalStateWrite)).use { it.addItem(photo(), source(content(10)), null) }
        }

        cutPowerAtEveryStep(pendingDisk, { fs -> TestVaults.open(fs).close() }) { disk, where, _ ->
            val names = disk.list("vault/files").map { it.removeSuffix(".blob") }
            val items = CrashChecks.recoverAndCheck(disk, names.associateWith { content(10) }, where = where)
            assertEquals(1, items.size, "$where: the interrupted add is kept")
        }
    }

    @Test
    fun aRestoredVaultSurvivesAPowerCut() {
        val source = MemoryFileSystem()
        val bytes = content(70_000)
        val thumb = content(800, seed = 6)
        val backupSink = MemorySink()
        val item = TestVaults.create(source).use { vault ->
            vault.addItem(photo(), source(bytes), thumb).also { vault.exportBackup(backupSink, createdAt = 0) }
        }
        val backup = backupSink.toByteArray()
        val newPattern = byteArrayOf(4, 5, 6)
        val newPhone = FakeHardwareSecret(ByteArray(32) { 50 })
        fun restore(fs: VaultFileSystem) = TestVaults.phrase().use { phrase ->
            VaultStore(fs).restoreFromBackup(MemorySource(backup), phrase, newPattern, newPhone, TestVaults.PARAMETERS).vault.close()
        }

        cutPowerAtEveryStep(MemoryFileSystem(), ::restore) { disk, where, returned ->
            VaultStore(disk).launchSweep()
            if (returned) assertTrue(VaultStore(disk).exists(), "$where: the restored vault is gone")
            if (VaultStore(disk).exists()) {
                val items = CrashChecks.recoverAndCheck(
                    disk, mapOf(item.id.toHex() to bytes), mapOf(item.id.toHex() to thumb), where,
                    open = { VaultStore(it).openWithPattern(newPattern, newPhone) },
                )
                assertEquals(1, items.size, "$where: a restored vault is whole")
            }
        }
    }

    @Test
    fun aLockoutCounterWriteSurvivesAPowerCut() {
        val before = MemoryFileSystem()
        TestVaults.create(before).close()
        VaultStore(before).writeAttempts(AttemptsState.Known(2))
        cutPowerAtEveryStep(before, { fs -> VaultStore(fs).writeAttempts(AttemptsState.Known(3, bootCount = 1, lockoutStartedAt = 99, lockoutMs = 30_000)) }) { disk, where, returned ->
            val state = VaultStore(disk).readAttempts()
            if (returned) {
                assertEquals(AttemptsState.Known(3, bootCount = 1, lockoutStartedAt = 99, lockoutMs = 30_000), state, "$where: a counted guess was forgotten")
            } else {
                assertTrue(state == AttemptsState.Known(2) || state == AttemptsState.Known(3, bootCount = 1, lockoutStartedAt = 99, lockoutMs = 30_000), "$where: $state")
            }
        }
    }
}
