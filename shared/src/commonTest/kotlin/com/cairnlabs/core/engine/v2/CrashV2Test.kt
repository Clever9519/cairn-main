package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * P14.5a under a killed process and a power cut (v1 §9, v2 §10, §12): for
 * every disk step of an operation, die just before it, then check the vault
 * opens in the old state or the new one, every item named reads back, the
 * disk holds nothing extra after the sweep, and **no other area's records
 * changed**.
 */
class CrashV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun crashAtEveryStep(
        before: MemoryFileSystem,
        operation: (VaultFileSystem) -> Unit,
        check: (disk: MemoryFileSystem, where: String) -> Unit,
    ): Int {
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        val steps = counter.steps
        assertTrue(steps > 0)
        for (step in 1..steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step of $steps") { operation(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of $steps")
        }
        val done = before.copy()
        operation(done)
        check(done, "no crash")
        return steps
    }

    private fun cutPowerAtEveryStep(
        before: MemoryFileSystem,
        operation: (VaultFileSystem) -> Unit,
        check: (disk: MemoryFileSystem, where: String, returned: Boolean) -> Unit,
    ) {
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        operation(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(live, step)) }
            check(live.afterPowerCut(), "power cut before step $step of ${counter.steps}", false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        operation(live)
        check(live.afterPowerCut(), "power cut after it returned", true)
    }

    /**
     * After a crash: sweep at launch, open, read every item, sweep orphans,
     * and check `files/` and `thumbs/` hold exactly what the index names.
     * Returns the item ids.
     */
    private fun recover(
        disk: MemoryFileSystem,
        expected: Map<String, ByteArray>,
        where: String,
        secret: ByteArray = TestVaultsV2.pin,
        anyNew: ByteArray? = null,
    ): Set<String> {
        VaultStoreV2(disk).launchSweep()
        val ids = try {
            TestVaultsV2.open(disk, secret).use { v ->
                for (item in v.manifest.items) {
                    val want = expected[item.id.toHex()] ?: anyNew ?: fail("$where: unexpected item")
                    assertContentEquals(want, TestVaultsV2.readAll(v, item), "$where: content")
                    v.readThumbnail(item.id)
                }
                v.sweepOrphans()
                assertEquals(v.manifest.items.map { "${it.id.toHex()}.blob" }.sorted(), disk.list("vault/files"), "$where: files/")
                assertEquals(v.manifest.items.map { "${it.thumbId.toHex()}.thumb" }.sorted(), disk.list("vault/thumbs"), "$where: thumbs/")
                v.manifest.items.map { it.id.toHex() }.toSet()
            }
        } catch (e: WrongCredentialException) {
            throw e
        } catch (e: Exception) {
            fail("$where: the vault did not open: $e")
        }
        assertTrue(disk.list("vault/tmp").isEmpty(), "$where: tmp/")
        return ids
    }

    private fun vaultWithOne(): Triple<MemoryFileSystem, Map<String, ByteArray>, Int> {
        val fs = MemoryFileSystem()
        val bytes = content(70_000, 5)
        val (id, area) = TestVaultsV2.create(fs).use { v -> v.addItem(photo(), source(bytes), content(500)).id.toHex() to v.area }
        return Triple(fs, mapOf(id to bytes), area)
    }

    @Test
    fun create() {
        val seen = mutableSetOf<Boolean>()
        crashAtEveryStep(MemoryFileSystem(), { TestVaultsV2.create(it).close() }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            assertFalse(disk.exists("vault.new"), where)
            val exists = VaultStoreV2(disk).exists()
            seen += exists
            if (exists) recover(disk, emptyMap(), where)
        }
        assertEquals(setOf(false, true), seen)
    }

    @Test
    fun addAnItem() {
        val (fs, before, area) = vaultWithOne()
        val snapshot = TestVaultsV2.othersSnapshot(fs, area)
        val bytes = content(140_000, 9)
        val outcomes = mutableSetOf<Int>()
        crashAtEveryStep(fs, { d -> TestVaultsV2.open(d).use { it.addItem(photo(), source(bytes), null) } }) { disk, where ->
            val ids = recover(disk, before, where, anyNew = bytes)
            outcomes += ids.size
            assertEquals(snapshot, TestVaultsV2.othersSnapshot(disk, area), "$where: another area changed")
        }
        assertEquals(setOf(1, 2), outcomes)
    }

    @Test
    fun deleteAnItem() {
        val (fs, before, area) = vaultWithOne()
        val snapshot = TestVaultsV2.othersSnapshot(fs, area)
        val id = before.keys.single()
        crashAtEveryStep(fs, { d ->
            TestVaultsV2.open(d).use { v -> v.deleteForGood(v.manifest.items.single { it.id.toHex() == id }.id) }
        }) { disk, where ->
            recover(disk, before, where)
            assertEquals(snapshot, TestVaultsV2.othersSnapshot(disk, area), where)
        }
    }

    @Test
    fun changeTheSecret() {
        val (fs, before, area) = vaultWithOne()
        val snapshot = TestVaultsV2.othersSnapshot(fs, area)
        crashAtEveryStep(fs, { d -> TestVaultsV2.open(d).use { it.changeUnlockSecret(TestVaultsV2.otherPin, TestVaultsV2.hardware) } }) { disk, where ->
            val opened = listOf(TestVaultsV2.pin, TestVaultsV2.otherPin).count { secret ->
                try {
                    recover(disk, before, "$where (${secret.decodeToString()})", secret)
                    true
                } catch (e: WrongCredentialException) {
                    false
                }
            }
            assertEquals(1, opened, "$where: exactly one of the old and new PIN opens")
            assertEquals(snapshot, TestVaultsV2.othersSnapshot(disk, area), where)
            TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).unlockWithPhrase(p).close() }
        }
    }

    @Test
    fun turnOnTheFingerprint() {
        val (fs, before, _) = vaultWithOne()
        crashAtEveryStep(fs, { d -> TestVaultsV2.open(d).use { it.enableFingerprint(TestVaultsV2::fakeSeal) } }) { disk, where ->
            recover(disk, before, where)
            // Either it works, or it is refused as not this area's: never a broken vault.
            try {
                VaultStoreV2(disk).unlockWithFingerprint(TestVaultsV2.fakeOpen(disk)).close()
            } catch (e: FingerprintRefusedException) {
                // A slot written before the index named it (§3.4).
            }
        }
    }

    @Test
    fun aPowerCutNeverLosesWhatWasSaved() {
        val (fs, before, _) = vaultWithOne()
        val bytes = content(90_000, 3)
        cutPowerAtEveryStep(fs, { d -> TestVaultsV2.open(d).use { it.addItem(photo(), source(bytes), null) } }) { disk, where, returned ->
            val ids = recover(disk, before, where, anyNew = bytes)
            if (returned) assertEquals(2, ids.size, "$where: a saved item was lost")
        }
    }

    @Test
    fun aCreatedVaultSurvivesAPowerCut() {
        cutPowerAtEveryStep(MemoryFileSystem(), { TestVaultsV2.create(it).close() }) { disk, where, returned ->
            VaultStoreV2(disk).launchSweep()
            if (returned) assertTrue(VaultStoreV2(disk).exists(), "$where: the vault is gone")
            if (VaultStoreV2(disk).exists()) recover(disk, emptyMap(), where)
        }
    }
}
