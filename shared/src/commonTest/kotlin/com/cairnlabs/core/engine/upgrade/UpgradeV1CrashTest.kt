package com.cairnlabs.core.engine.upgrade

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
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
 * P14.7b: the upgrade killed at every disk step, and cut by a power loss at
 * every step. After [UpgradeV1.launchSweep] there is always exactly one
 * whole vault, v1 or v2, holding every item; never neither, never leftovers.
 */
class UpgradeV1CrashTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val a = content(90_000, 1)
    private val b = content(1_000, 2)

    private fun v1Vault(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { v ->
            v.addItem(TestVaults.photo(), source(a), content(2_000, 3))
            v.addItem(TestVaults.photo(), source(b), null)
        }
        return fs
    }

    private val upgrade = { fs: VaultFileSystem ->
        val v1 = TestVaults.open(fs)
        try {
            TestVaults.phrase().use { p -> UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware).close() }
        } finally {
            v1.lock()
        }
    }

    /** Sweeps as a launch would, then opens whichever vault is there and checks both items. Returns its format. */
    private fun check(disk: MemoryFileSystem, where: String): VaultFolder {
        UpgradeV1.launchSweep(disk)
        assertFalse(disk.exists(VaultEraser.UPGRADE), "$where: vault.upgrade/ left")
        assertFalse(disk.exists(VaultEraser.UPGRADED_FROM), "$where: vault.v1/ left")
        val found = VaultFolder.detect(disk)
        val contents = when (found) {
            VaultFolder.V1 -> TestVaults.open(disk).use { v -> v.manifest.items.map { TestVaults.readAll(v, it) } }
            VaultFolder.V2 -> VaultStoreV2(disk).unlock(TestVaults.pattern, TestVaults.hardware).use { v ->
                v.sweepOrphans()
                assertEquals(v.manifest.items.size, disk.list("vault/files").size, "$where: files/")
                v.manifest.items.map { TestVaultsV2.readAll(v, it) }
            }
            VaultFolder.NONE -> fail("$where: no vault at all")
        }
        assertEquals(2, contents.size, where)
        assertContentEquals(a, contents[0], where)
        assertContentEquals(b, contents[1], where)
        return found
    }

    @Test
    fun aCrashAtEveryStepLeavesOneWholeVault() {
        val before = v1Vault()
        val counter = CrashingFileSystem(before.copy())
        upgrade(counter)
        val seen = mutableSetOf<VaultFolder>()
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step") { upgrade(CrashingFileSystem(disk, step)) }
            seen += check(disk, "crash before step $step of ${counter.steps}")
        }
        assertEquals(setOf(VaultFolder.V1, VaultFolder.V2), seen)
        // The upgrade starts again after a crash and finishes.
        val again = before.copy()
        assertFailsWith<SimulatedCrash> { upgrade(CrashingFileSystem(again, counter.steps / 2)) }
        UpgradeV1.launchSweep(again)
        if (VaultFolder.detect(again) == VaultFolder.V1) upgrade(again)
        assertEquals(VaultFolder.V2, check(again, "after starting again"))
    }

    @Test
    fun aPowerCutAtEveryStepLeavesOneWholeVault() {
        val before = v1Vault()
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        upgrade(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { upgrade(CrashingFileSystem(live, step)) }
            check(live.afterPowerCut(), "power cut before step $step of ${counter.steps}")
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        upgrade(live)
        assertEquals(VaultFolder.V2, check(live.afterPowerCut(), "power cut after it returned"))
    }

    @Test
    fun aV2VaultWithALeftoverCameraFileLosesIt() {
        val fs = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        com.cairnlabs.core.settings.CameraSettingsStore(fs).write(com.cairnlabs.core.camera.CameraChoices())
        UpgradeV1.launchSweep(fs)
        assertTrue(!fs.exists(com.cairnlabs.core.settings.CameraSettingsStore.PATH))
    }
}
