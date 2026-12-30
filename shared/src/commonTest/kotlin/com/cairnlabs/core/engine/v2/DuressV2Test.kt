package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P15.2a: the engine's part of the duress PIN. Removing it (plan D4), changing
 * it, a spent slot made random by the next change of pattern or PIN (§13,
 * behaviour 4), and the erase list that stops when asked (V-5).
 */
class DuressV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = TestVaultsV2.otherPin
    private val duressPin = "4646".encodeToByteArray()
    private val newDuressPin = "7373".encodeToByteArray()

    private val ownerPhoto = content(80_000, 1)
    private val decoyPhoto = content(30_000, 2)

    /** An owner with one photo, a decoy with one photo, and (if [duress]) a duress PIN for the decoy. */
    private fun withDecoy(duress: ByteArray? = duressPin): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.addItem(photo(), source(ownerPhoto), null)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
            if (duress != null) v.setDuressSecret(duress, hardware)
        }
        TestVaultsV2.open(fs, decoyPin).use { it.addItem(photo(), source(decoyPhoto), null) }
        return fs
    }

    /** True if [pin] opens a duress slot. Tried on a copy, since a duress unlock erases. */
    private fun opensAsDuress(fs: MemoryFileSystem, pin: ByteArray): Boolean = try {
        TestVaultsV2.open(fs.copy(), pin).use { it.openedByDuress }
    } catch (e: WrongCredentialException) {
        false
    }

    private fun duressSet(fs: VaultFileSystem) = TestVaultsV2.open(fs).use { it.manifest.children.single().duressSet }

    private fun ownerAndDecoyIntact(fs: VaultFileSystem, where: String) {
        TestVaultsV2.open(fs).use { assertContentEquals(ownerPhoto, TestVaultsV2.readAll(it, it.manifest.items.single()), where) }
        TestVaultsV2.open(fs, decoyPin).use { assertContentEquals(decoyPhoto, TestVaultsV2.readAll(it, it.manifest.items.single()), where) }
    }

    @Test
    fun removingTheDuressPinMakesItAWrongGuessAndLeavesTheDecoyAsItWas() { // behaviour 6
        val fs = withDecoy()
        assertTrue(opensAsDuress(fs, duressPin))
        val decoyIndexBefore = TestVaultsV2.open(fs, decoyPin).use { it.manifest.generation }
        TestVaultsV2.open(fs).use { v ->
            v.removeDuressSecret()
            assertFalse(v.manifest.children.single().duressSet)
        }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, duressPin) }
        ownerAndDecoyIntact(fs, "after removing")
        TestVaultsV2.open(fs, decoyPin).use { assertEquals(decoyIndexBefore, it.manifest.generation, "the decoy's own index is not written") }
        // Removing again, or with none set, changes nothing.
        TestVaultsV2.open(fs).use { it.removeDuressSecret() }
        ownerAndDecoyIntact(fs, "removed twice")
        TestVaultsV2.create(MemoryFileSystem()).use { assertFailsWith<NoDecoyException> { it.removeDuressSecret() } }
    }

    @Test
    fun changingTheDuressPinOverwritesItAndTheSameOneMayBeSetAgain() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            v.setDuressSecret(duressPin, hardware) // the same one: not "in use" by itself
            v.setDuressSecret(newDuressPin, hardware)
            assertFailsWith<SecretInUseException> { v.setDuressSecret(decoyPin, hardware) }
            assertFailsWith<SecretInUseException> { v.setDuressSecret(TestVaultsV2.pin, hardware) }
            assertTrue(v.manifest.children.single().duressSet)
        }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, duressPin) }
        assertTrue(opensAsDuress(fs, newDuressPin))
        ownerAndDecoyIntact(fs, "after the change")
    }

    @Test
    fun aDecoysOwnDuressSlotIsNotFreeForItsDecoysDuressPin() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { d ->
            com.cairnlabs.core.crypto.RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() }).use { p -> d.setUpDecoy("9090".encodeToByteArray(), p, hardware) }
            assertFailsWith<SecretInUseException>("the parent's duress PIN opens the decoy's own row") { d.setDuressSecret(duressPin, hardware) }
        }
    }

    /** Behaviour 4: after the erase, the duress PIN opens the decoy only, and the next change of the decoy's PIN makes it random. */
    @Test
    fun aSpentDuressSlotGoesAtTheNextChangeOfPin() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, duressPin).use { v ->
            v.continueDuressErase()
            v.eraseList().run(fs)
        }
        TestVaultsV2.open(fs, decoyPin).use { assertTrue(it.manifest.duressSpent) }
        TestVaultsV2.open(fs, duressPin).use { v ->
            assertFalse(v.duressEraseDue, "spent: erases nothing more")
            assertEquals(1, v.manifest.items.size)
        }
        val renewed = "1212".encodeToByteArray()
        TestVaultsV2.open(fs, decoyPin).use { it.changeUnlockSecret(renewed, hardware) }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, duressPin) }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, decoyPin) }
        TestVaultsV2.open(fs, renewed).use { assertContentEquals(decoyPhoto, TestVaultsV2.readAll(it, it.manifest.items.single())) }
    }

    /** A change of the decoy's PIN while its duress slot is armed (not spent) leaves the parent's duress PIN working. */
    @Test
    fun aDecoysPinChangeLeavesAnArmedDuressPinAlone() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { it.changeUnlockSecret("1212".encodeToByteArray(), hardware) }
        assertTrue(opensAsDuress(fs, duressPin))
    }

    @Test
    fun theEraseListStopsWhenAskedAndFinishesWhenRunAgain() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, duressPin).use { v ->
            v.continueDuressErase()
            val list = v.eraseList()
            assertEquals(2, list.paths.size)
            var asked = 0
            assertFalse(list.run(fs) { asked++ < 1 }, "stopped after one")
            assertEquals(1, list.paths.count { fs.exists(it) })
            assertTrue(list.run(fs))
            assertTrue(list.paths.none { fs.exists(it) })
            assertTrue(list.run(fs), "a second run finds nothing to do")
        }
    }

    // ---- Crashes ----------------------------------------------------------------------

    private fun crashEverywhere(before: MemoryFileSystem, op: (VaultFileSystem) -> Unit, check: (MemoryFileSystem, String) -> Unit) {
        val counter = CrashingFileSystem(before.copy())
        op(counter)
        assertTrue(counter.steps > 0)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of ${counter.steps}")
        }
        val done = before.copy()
        op(done)
        check(done, "no crash")
    }

    /** D4: a remove cut short never leaves a duress PIN the index calls off; removing again finishes it. */
    @Test
    fun aRemoveCutShortIsWholeOrSaysOnAndRemovingAgainFinishesIt() {
        val fs = withDecoy()
        val seen = mutableSetOf<Pair<Boolean, Boolean>>()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).use { it.removeDuressSecret() } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            ownerAndDecoyIntact(disk, where)
            val set = duressSet(disk)
            val opens = opensAsDuress(disk, duressPin)
            seen += set to opens
            assertFalse(!set && opens, "$where: the index says off while the duress PIN still opens")
            TestVaultsV2.open(disk).use { it.removeDuressSecret() }
            assertFalse(opensAsDuress(disk, duressPin), where)
            assertFalse(duressSet(disk), where)
            ownerAndDecoyIntact(disk, "$where, removed again")
        }
        assertTrue((true to true) in seen && (false to false) in seen, "$seen")
    }

    /** M1: a first set cut short never leaves an armed PIN behind "Set up" (On first, then the slot); setting it again finishes it. */
    @Test
    fun aFirstSetCutShortNeverArmsBehindSetUp() {
        val fs = withDecoy(duress = null)
        val seen = mutableSetOf<Pair<Boolean, Boolean>>()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).use { it.setDuressSecret(duressPin, hardware) } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            ownerAndDecoyIntact(disk, where)
            val set = duressSet(disk)
            val opens = opensAsDuress(disk, duressPin)
            seen += set to opens
            assertFalse(opens && !set, "$where: armed while the row says Set up")
            TestVaultsV2.open(disk).use { it.setDuressSecret(duressPin, hardware) }
            assertTrue(duressSet(disk) && opensAsDuress(disk, duressPin), where)
        }
        assertEquals(setOf(false to false, true to false, true to true), seen, "Off, On with nothing armed, On")
    }

    // ---- Fix round (I1, M6) ---------------------------------------------------------

    /** I1(a), §13: only an unlock by the duress slot destroys other keys; the decoy's own PIN, while pending, writes no slot. */
    @Test
    fun anUnlockByTheDecoysOwnPinWhilePendingLeavesEverySlotAlone() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, duressPin).use { it.continueDuressErase() }
        val header = fs.readBytes("vault/vault.hdr").toList()
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertTrue(v.manifest.erasePending)
            assertFalse(v.duressUnlockDue)
            assertTrue(v.duressEraseDue, "step 5 still repeats (step 6)")
        }
        assertEquals(header, fs.readBytes("vault/vault.hdr").toList())
        TestVaultsV2.open(fs, duressPin).use { assertTrue(it.duressUnlockDue, "the duress slot does steps 1 and 3 again") }
    }

    /** I1(b): no decoy can be set up while the erase is pending; once it is spent, one can. */
    @Test
    fun noDecoyIsSetUpWhileTheEraseIsPending() {
        val fs = withDecoy()
        val deep = "9090".encodeToByteArray()
        fun deepPhrase() = com.cairnlabs.core.crypto.RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })
        TestVaultsV2.open(fs, duressPin).use { v ->
            v.continueDuressErase()
            assertFailsWith<DecoySetupNotNowException> { deepPhrase().use { p -> v.setUpDecoy(deep, p, hardware) } }
            assertTrue(v.manifest.children.isEmpty() && v.manifest.freeAreas.size == 2, "nothing written")
            v.eraseList().run(fs)
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertTrue(v.manifest.duressSpent)
            deepPhrase().use { p -> v.setUpDecoy(deep, p, hardware) }
        }
        TestVaultsV2.open(fs, deep).close()
    }

    /** M6: a container the decoy's own index names is never listed, even with its key region damaged. */
    @Test
    fun theEraseListNeverHoldsAContainerTheIndexNames() {
        val fs = withDecoy()
        val own = TestVaultsV2.open(fs, decoyPin).use { v -> "vault/files/${v.manifest.items.single().id.toHex()}.blob" }
        fs.overwriteDurably(own, com.cairnlabs.core.format.v2.ContainerV2.OFFSET_KEY_REGION.toLong(), ByteArray(16) { 7 })
        TestVaultsV2.open(fs, duressPin).use { v ->
            v.continueDuressErase()
            val list = v.eraseList()
            assertFalse(own in list.paths)
            assertEquals(2, list.paths.size, "the owner's photo and its thumbnail")
        }
    }

    /** A change cut short: the old or the new duress PIN works, never both, never neither, and the index says on. */
    @Test
    fun aChangeCutShortLeavesExactlyOneDuressPin() {
        val fs = withDecoy()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).use { it.setDuressSecret(newDuressPin, hardware) } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            ownerAndDecoyIntact(disk, where)
            assertTrue(duressSet(disk), where)
            assertTrue(opensAsDuress(disk, duressPin) != opensAsDuress(disk, newDuressPin), where)
        }
    }

    /** Behaviour 4 cut short: the change of PIN is one header commit, so the spent slot and the old PIN go together. */
    @Test
    fun aPinChangeAfterTheEraseCutShortKeepsOldOrNew() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, duressPin).use { v ->
            v.continueDuressErase()
            v.eraseList().run(fs)
        }
        TestVaultsV2.open(fs, decoyPin).close() // marks it spent
        val renewed = "1212".encodeToByteArray()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d, decoyPin).use { it.changeUnlockSecret(renewed, hardware) } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            val old = try { TestVaultsV2.open(disk.copy(), decoyPin).close(); true } catch (e: WrongCredentialException) { false }
            val duress = try { TestVaultsV2.open(disk.copy(), duressPin).close(); true } catch (e: WrongCredentialException) { false }
            assertEquals(old, duress, "$where: the spent slot goes with the old PIN")
            val unlocked = if (old) decoyPin else renewed
            TestVaultsV2.open(disk, unlocked).use { assertContentEquals(decoyPhoto, TestVaultsV2.readAll(it, it.manifest.items.single()), where) }
        }
    }
}
