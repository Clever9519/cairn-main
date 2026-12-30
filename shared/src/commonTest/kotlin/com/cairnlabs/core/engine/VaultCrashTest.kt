package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * docs/VAULT_FORMAT.md §9: "P4.2 tests every step by killing the process at
 * each point." Each test counts the disk steps an operation takes, then, for
 * every step, starts again from the same disk, dies just before that step,
 * and checks the vault still opens in the old state or the new one, never a
 * broken one. [VaultProcessKillTest] repeats the add and delete cases with a
 * real process killed by `Runtime.halt`.
 */
class VaultCrashTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** Runs [operation] once to count its steps, then crashes before each one. */
    private fun crashAtEveryStep(
        before: MemoryFileSystem,
        operation: (VaultFileSystem) -> Unit,
        check: (disk: MemoryFileSystem, where: String) -> Unit,
    ): Int {
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        val steps = counter.steps
        assertTrue(steps > 0)
        println("crash test: $steps steps")
        for (step in 1..steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step of $steps") { operation(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of $steps")
        }
        val completed = before.copy()
        operation(completed)
        check(completed, "no crash")
        return steps
    }

    @Test
    fun crashDuringCreateLeavesNoVaultOrAWholeOne() {
        val outcomes = mutableSetOf<Boolean>()
        crashAtEveryStep(
            before = MemoryFileSystem(),
            operation = { fs -> TestVaults.create(fs).close() },
        ) { disk, where ->
            VaultStore(disk).launchSweep()
            assertFalse(disk.exists("vault.new"), where)
            val exists = VaultStore(disk).exists()
            outcomes += exists
            if (exists) {
                CrashChecks.recoverAndCheck(disk, emptyMap(), where = where)
            } else {
                assertFailsWith<VaultNotFoundException>(where) { TestVaults.open(disk) }
                TestVaults.create(disk).close() // and creating again works
            }
        }
        assertEquals(setOf(true, false), outcomes, "both outcomes occur")
    }

    @Test
    fun crashDuringAddLeavesTheOldVaultOrTheNewOne() {
        val before = MemoryFileSystem()
        val existing = content(1_000, seed = 3)
        val existingItem = TestVaults.create(before).use { it.addItem(photo(), source(existing), null) }
        val bytes = content(140_000) // three chunks
        val thumb = content(2_000, seed = 5)

        val outcomes = mutableSetOf<Int>()
        val steps = crashAtEveryStep(
            before = before,
            operation = { fs -> TestVaults.open(fs).use { it.addItem(photo(), source(bytes), thumb) } },
        ) { disk, where ->
            // The new item's id is random, so accept any second item with the right content.
            val names = disk.list("vault/files").map { it.removeSuffix(".blob") }
            val expected = names.associateWith { if (it == existingItem.id.toHex()) existing else bytes }
            val items = CrashChecks.recoverAndCheck(disk, expected, names.associateWith { thumb } - existingItem.id.toHex(), where)
            assertTrue(items.any { it.id == existingItem.id }, "$where: the existing item survives")
            outcomes += items.size
        }
        assertEquals(setOf(1, 2), outcomes, "both outcomes occur across $steps steps")
    }

    @Test
    fun crashDuringDeleteLeavesTheItemOrRemovesItCompletely() {
        val before = MemoryFileSystem()
        val bytes = content(70_000)
        val thumb = content(500)
        val item = TestVaults.create(before).use { it.addItem(photo(), source(bytes), thumb) }

        val outcomes = mutableSetOf<Int>()
        crashAtEveryStep(
            before = before,
            operation = { fs -> TestVaults.open(fs).use { it.deleteItem(item.id) } },
        ) { disk, where ->
            val items = CrashChecks.recoverAndCheck(
                disk,
                mapOf(item.id.toHex() to bytes),
                mapOf(item.id.toHex() to thumb),
                where,
            )
            outcomes += items.size
        }
        assertEquals(setOf(0, 1), outcomes)
    }

    @Test
    fun crashWhileFinishingAnInterruptedCommit() {
        // A disk where the manifest was renamed into place but the final state
        // write never happened: open must finish the commit (spec §7.1 step 3).
        val clean = MemoryFileSystem()
        TestVaults.create(clean).close()
        val counter = CrashingFileSystem(clean.copy())
        TestVaults.open(counter).use { it.addItem(photo(), source(content(10)), null) }
        // The last two steps of an add are "write final state to tmp" and "rename it".
        val pendingDisk = clean.copy()
        assertFailsWith<SimulatedCrash> {
            TestVaults.open(CrashingFileSystem(pendingDisk, counter.steps - 1)).use { it.addItem(photo(), source(content(10)), null) }
        }
        crashAtEveryStep(
            before = pendingDisk,
            operation = { fs -> TestVaults.open(fs).close() },
        ) { disk, where ->
            val names = disk.list("vault/files").map { it.removeSuffix(".blob") }
            val items = CrashChecks.recoverAndCheck(disk, names.associateWith { content(10) }, where = where)
            assertEquals(1, items.size, "$where: the interrupted add is kept, not lost")
        }
    }

    @Test
    fun crashDuringTheOrphanSweep() {
        val before = MemoryFileSystem()
        TestVaults.create(before).close()
        val orphan = ObjectId.random()
        before.writeDurably("vault/files/${orphan.toHex()}.blob", ByteArray(300) { 1 })
        before.writeDurably("vault/thumbs/${orphan.toHex()}.thumb", ByteArray(300) { 2 })
        crashAtEveryStep(
            before = before,
            operation = { fs -> TestVaults.open(fs).use { it.sweepOrphans() } },
        ) { disk, where ->
            CrashChecks.recoverAndCheck(disk, emptyMap(), where = where)
        }
    }

    @Test
    fun crashDuringRestoreLeavesNoVaultOrAWholeOne() {
        val source = MemoryFileSystem()
        val bytes = content(70_000)
        val thumb = content(800, seed = 6)
        val backupSink = com.cairnlabs.core.crypto.MemorySink()
        val item = TestVaults.create(source).use { vault ->
            val item = vault.addItem(photo(), source(bytes), thumb)
            vault.exportBackup(backupSink, createdAt = 0)
            item
        }
        val backup = backupSink.toByteArray()
        val newPattern = byteArrayOf(4, 5, 6)
        val newPhone = FakeHardwareSecret(ByteArray(32) { 50 })
        fun restore(fs: VaultFileSystem) = TestVaults.phrase().use { phrase ->
            VaultStore(fs).restoreFromBackup(
                com.cairnlabs.core.crypto.MemorySource(backup), phrase, newPattern, newPhone, TestVaults.PARAMETERS,
            ).vault.close()
        }

        val outcomes = mutableSetOf<Boolean>()
        crashAtEveryStep(MemoryFileSystem(), ::restore) { disk, where ->
            VaultStore(disk).launchSweep()
            assertFalse(disk.exists("vault.new"), where)
            val exists = VaultStore(disk).exists()
            outcomes += exists
            if (exists) {
                val items = CrashChecks.recoverAndCheck(
                    disk, mapOf(item.id.toHex() to bytes), mapOf(item.id.toHex() to thumb), where,
                    open = { VaultStore(it).openWithPattern(newPattern, newPhone) },
                )
                assertEquals(1, items.size, "$where: a restored vault is whole")
            } else {
                restore(disk) // nothing half-made blocks a second attempt
            }
        }
        assertEquals(setOf(true, false), outcomes)
    }

    @Test
    fun crashDuringExportLeavesTheVaultAloneAndABackupThatFailsVerify() {
        val before = MemoryFileSystem()
        val bytes = content(70_000)
        val item = TestVaults.create(before).use { it.addItem(photo(), source(bytes), content(300)) }
        before.createDirectories("exports")
        fun export(fs: VaultFileSystem) {
            TestVaults.open(fs).use { vault ->
                fs.openWrite("exports/b.vault").use { sink ->
                    vault.exportBackup(sink, createdAt = 0)
                    sink.sync()
                }
            }
        }
        val complete = before.copy().also(::export).readBytes("exports/b.vault")

        crashAtEveryStep(before, ::export) { disk, where ->
            if (disk.exists("exports/b.vault")) {
                val written = disk.readBytes("exports/b.vault")
                val verifies = verifyBackup(com.cairnlabs.core.crypto.MemorySource(written))
                assertEquals(written.contentEquals(complete), verifies, "$where: only a complete backup verifies")
            }
            val items = CrashChecks.recoverAndCheck(disk, mapOf(item.id.toHex() to bytes), where = where)
            assertEquals(listOf(item), items, "$where: the vault is untouched")
        }
    }

    @Test
    fun crashDuringALockoutCounterWriteKeepsTheOldValue() {
        val before = MemoryFileSystem()
        TestVaults.create(before).close()
        VaultStore(before).writeAttempts(AttemptsState.Known(2))
        crashAtEveryStep(
            before = before,
            operation = { fs -> VaultStore(fs).writeAttempts(AttemptsState.Known(3, bootCount = 1, lockoutStartedAt = 99, lockoutMs = 30_000)) },
        ) { disk, where ->
            val state = VaultStore(disk).readAttempts()
            assertTrue(state == AttemptsState.Known(2) || state == AttemptsState.Known(3, bootCount = 1, lockoutStartedAt = 99, lockoutMs = 30_000), "$where: $state")
        }
    }
}
