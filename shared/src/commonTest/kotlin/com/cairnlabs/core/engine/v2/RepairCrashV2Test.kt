package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.IndexFileV2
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
import kotlin.test.assertTrue

/**
 * P12.3c case 1.7: a repair cut short (spec §10.4 says nothing about it). After a kill or a power cut at every disk
 * step of `repairWithPhrase`, the decoy is untouched, and the owner's area is either repaired already, still in its
 * old state, or put right by a second repair with the same words; its photo reads back every time.
 */
class RepairCrashV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = TestVaultsV2.otherPin
    private val newPin = "7777".encodeToByteArray()
    private val ownerPhoto = content(60_000, 1)
    private val decoyPhoto = content(25_000, 2)

    /** An owner with one photo and a decoy with one photo. */
    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.addItem(photo(), source(ownerPhoto), null)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
        }
        TestVaultsV2.open(fs, decoyPin).use { it.addItem(photo(), source(decoyPhoto), null) }
        return fs
    }

    /** [withDecoy] with the owner's index record damaged, so the owner's PIN no longer opens it: the case repair is for. */
    private fun damaged(): MemoryFileSystem {
        val fs = withDecoy()
        val owner = TestVaultsV2.open(fs).use { it.area }
        val index = fs.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + owner * record + i] = (index[16 + owner * record + i].toInt() xor 0x55).toByte()
        fs.writeDurably("vault/index", index)
        return fs
    }

    private fun repair(fs: VaultFileSystem, now: Long) {
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, newPin, hardware, now = now, dropUnreadable = true) }.vault.close()
    }

    private fun opensWith(fs: VaultFileSystem, pin: ByteArray): Boolean = try {
        TestVaultsV2.open(fs, pin).close()
        true
    } catch (e: Exception) {
        false // wrong PIN, damage or a rollback: not this state
    }

    /**
     * After a cut: the decoy as it was; then the owner opens with the new PIN (repaired) or the old one (not yet),
     * or a second repair puts it right. Either way the owner's photo reads back. Returns which of the three it was.
     */
    private fun check(disk: MemoryFileSystem, where: String): String {
        VaultStoreV2(disk).launchSweep()
        TestVaultsV2.open(disk, decoyPin).use { d ->
            assertContentEquals(decoyPhoto, TestVaultsV2.readAll(d, d.manifest.items.single()), "$where: the decoy is untouched")
        }
        val outcome = when {
            opensWith(disk, newPin) -> "repaired"
            opensWith(disk, TestVaultsV2.pin) -> "old"
            else -> {
                repair(disk, now = 99)
                "repaired again"
            }
        }
        val pin = if (outcome == "old") TestVaultsV2.pin else newPin
        TestVaultsV2.open(disk, pin).use { v ->
            assertEquals(1, v.manifest.items.size, "$where ($outcome)")
            assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()), "$where ($outcome)")
        }
        TestVaultsV2.open(disk, decoyPin).close()
        return outcome
    }

    private fun killAtEveryStep(before: MemoryFileSystem): Set<String> {
        val outcomes = mutableSetOf<String>()
        val counter = CrashingFileSystem(before.copy())
        repair(counter, now = 5)
        assertTrue(counter.steps > 0)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step") { repair(CrashingFileSystem(disk, step), now = 5) }
            outcomes += check(disk, "kill before step $step of ${counter.steps}")
        }
        val done = before.copy()
        repair(done, now = 5)
        assertEquals("repaired", check(done, "no kill"))
        return outcomes
    }

    private fun cutPowerAtEveryStep(before: MemoryFileSystem): Set<String> {
        val outcomes = mutableSetOf<String>()
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        repair(counter, now = 5)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash>("step $step") { repair(CrashingFileSystem(live, step), now = 5) }
            outcomes += check(live.afterPowerCut(), "power cut before step $step of ${counter.steps}")
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        repair(live, now = 5)
        outcomes += check(live.afterPowerCut(), "power cut after it returned")
        return outcomes
    }

    @Test
    fun aRepairOfADamagedIndexKilledAtAnyStepIsRepairedOrRepairsAgain() {
        val outcomes = killAtEveryStep(damaged())
        assertEquals(setOf("repaired again", "repaired"), outcomes, "every cut is cured by the words")
        assertTrue("old" !in outcomes, "the damaged index never opens with the old PIN: $outcomes")
    }

    @Test
    fun aForgotMyPinResetKilledAtAnyStepIsWholeOrRepairsAgain() {
        // Some cuts leave neither PIN opening (the new index before its anchor); the words, still in hand, cure them.
        assertEquals(setOf("old", "repaired again", "repaired"), killAtEveryStep(withDecoy()))
    }

    @Test
    fun aRepairOfADamagedIndexCutByPowerAtAnyStepIsRepairedOrRepairsAgain() {
        assertEquals(setOf("repaired again", "repaired"), cutPowerAtEveryStep(damaged()))
    }

    @Test
    fun aForgotMyPinResetCutByPowerAtAnyStepIsWholeOrRepairsAgain() {
        assertEquals(setOf("old", "repaired again", "repaired"), cutPowerAtEveryStep(withDecoy()))
    }
}
