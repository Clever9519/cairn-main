package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.closedTo
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.IndexFileV2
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

/** P14.5c: decoys, the duress erase and repair (spec v2 §2, §13, §10.4). */
class DecoysV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = TestVaultsV2.otherPin
    private val duressPin = "4646".encodeToByteArray()
    private val deepPin = "9999".encodeToByteArray()
    private fun decoyPhrase() = TestVaultsV2.otherPhrase()
    private fun deepPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })

    private val ownerPhoto = content(80_000, 1)
    private val decoyPhoto = content(30_000, 2)

    /** An owner with one photo, and a decoy with one photo. Returns the disk and both area numbers. */
    private fun withDecoy(): Triple<MemoryFileSystem, Int, Int> {
        val fs = MemoryFileSystem()
        val (owner, decoy) = TestVaultsV2.create(fs).use { v ->
            v.addItem(photo(), source(ownerPhoto), null)
            v.area to decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
        }
        TestVaultsV2.open(fs, decoyPin).use { it.addItem(photo(), source(decoyPhoto), null) }
        return Triple(fs, owner, decoy)
    }

    @Test
    fun aDecoyIsAVaultOfItsOwnThatKnowsNothingOfItsParent() {
        val (fs, owner, decoy) = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            assertEquals(owner, v.area)
            assertEquals(emptyList(), v.manifest.freeAreas)
            assertEquals(decoy, v.manifest.children.single().area)
            assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()))
            assertEquals(0, v.sweepOrphans(), "the decoy's files are left alone")
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertEquals(decoy, v.area)
            assertEquals(listOf(3 - owner - decoy), v.manifest.freeAreas, "the decoy can set up a decoy too (V-3)")
            assertTrue(v.manifest.children.isEmpty())
            assertContentEquals(decoyPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()))
            assertEquals(0, v.sweepOrphans(), "the owner's files are left alone")
        }
        decoyPhrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).use { assertEquals(decoy, it.area) } }
        assertEquals(fs.list("vault/files").size, fs.list("vault/thumbs").size)
    }

    @Test
    fun aParentRefusesASecretInUseAndOneDecoyIsAllThereIs() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            assertFailsWith<SecretInUseException> { decoyPhrase().use { p -> v.setUpDecoy(TestVaultsV2.pin, p, hardware) } }
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
            assertFailsWith<DecoyExistsException> { deepPhrase().use { p -> v.setUpDecoy(deepPin, p, hardware) } }
            assertFailsWith<SecretInUseException> { v.setDuressSecret(decoyPin, hardware) }
        }
    }

    @Test
    fun aDecoysDecoyTakesTheLastAreaAndNeverTouchesTheVaultAbove() {
        val (fs, owner, decoy) = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { v -> deepPhrase().use { p -> v.setUpDecoy(deepPin, p, hardware) } }
        TestVaultsV2.open(fs, deepPin).use { v ->
            assertEquals(3 - owner - decoy, v.area)
            assertTrue(v.manifest.freeAreas.isEmpty())
            assertFailsWith<NoFreeAreaException> { RecoveryPhrase.fromEntropy(ByteArray(16)).use { p -> v.setUpDecoy("1111".encodeToByteArray(), p, hardware) } }
        }
        TestVaultsV2.open(fs).use { assertContentEquals(ownerPhoto, TestVaultsV2.readAll(it, it.manifest.items.single())) }
        TestVaultsV2.open(fs, decoyPin).use { assertEquals(1, it.manifest.items.size) }
    }

    /** W-4: a secret set inside a decoy never opens the vault above it. */
    @Test
    fun whenTwoAreasShareASecretTheOneBelowOpens() {
        val (fs, _, decoy) = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { it.changeUnlockSecret(TestVaultsV2.pin, hardware) }
        TestVaultsV2.open(fs, TestVaultsV2.pin).use { assertEquals(decoy, it.area) }
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).use { assertFalse(it.area == decoy) } }
    }

    @Test
    fun deletingTheDecoyDestroysItsFilesAndGivesItsAreasBack() {
        val (fs, owner, _) = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { v -> deepPhrase().use { p -> v.setUpDecoy(deepPin, p, hardware) } }
        TestVaultsV2.open(fs).use { v ->
            v.deleteDecoy()
            assertTrue(v.manifest.children.isEmpty())
            assertEquals((0..2).filter { it != owner }, v.manifest.freeAreas)
        }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, decoyPin) }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, deepPin) }
        assertEquals(listOf(1, 1), listOf(fs.list("vault/files").size, fs.list("vault/thumbs").size))
        TestVaultsV2.open(fs).use { assertContentEquals(ownerPhoto, TestVaultsV2.readAll(it, it.manifest.items.single())) }
    }

    @Test
    fun theDuressPinDestroysEveryOtherKeyFirstThenTheFilesAfterTheScreenIsLeft() {
        val (fs, _, decoy) = withDecoy()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, hardware) }
        TestVaultsV2.open(fs, duressPin).use { v ->
            assertEquals(decoy, v.area)
            assertTrue(v.openedByDuress)
            // Step 1 is done: the owner's keys are gone from the phone.
            assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, TestVaultsV2.pin) }
            TestVaultsV2.phrase().use { p -> assertFailsWith<WrongCredentialException> { VaultStoreV2(fs).unlockWithPhrase(p) } }
            assertTrue(v.duressEraseDue)
            assertEquals(2, fs.list("vault/files").size, "nothing deleted while on screen")
            v.continueDuressErase()
            assertTrue(v.manifest.erasePending)
            assertEquals(16 + 3 * 524_288, fs.size("vault/index").toInt())
            v.eraseList().also { assertEquals(2, it.paths.size) }.run(fs)
        }
        assertEquals(listOf(1, 1), listOf(fs.list("vault/files").size, fs.list("vault/thumbs").size))
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertFalse(v.manifest.erasePending)
            assertTrue(v.manifest.duressSpent)
            assertEquals((0..2).filter { it != decoy }, v.manifest.freeAreas, "an ordinary vault with no decoy now")
            assertContentEquals(decoyPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()))
            deepPhrase().use { p -> v.setUpDecoy(deepPin, p, hardware) }
        }
        // W-7: a spent duress slot erases nothing more, and is disarmed when used.
        TestVaultsV2.open(fs, duressPin).use { assertFalse(it.duressEraseDue) }
        TestVaultsV2.open(fs, deepPin).close()
        TestVaultsV2.open(fs, duressPin).use { assertFalse(it.openedByDuress) }
    }

    @Test
    fun aRepairTouchesOneAreaOnly() {
        val (fs, owner, decoy) = withDecoy()
        val result = TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, "7777".encodeToByteArray(), hardware, now = 5) }
        result.vault.use { v ->
            assertEquals(owner, v.area)
            assertFalse(result.rebuiltIndex)
            assertEquals(decoy, v.manifest.children.single().area)
        }
        TestVaultsV2.open(fs, "7777".encodeToByteArray()).close()
        TestVaultsV2.open(fs, decoyPin).use { assertContentEquals(decoyPhoto, TestVaultsV2.readAll(it, it.manifest.items.single())) }
        decoyPhrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, "8888".encodeToByteArray(), hardware, now = 6).vault.use { assertEquals(decoy, it.area) } }
        TestVaultsV2.open(fs, "7777".encodeToByteArray()).use { assertEquals(1, it.manifest.items.size) }
    }

    @Test
    fun aRepairThatLostTheIndexAdoptsItsFilesAndCanTakeTheDecoyBack() {
        val (fs, owner, decoy) = withDecoy()
        // Damage the owner's index record only.
        val index = fs.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + owner * record + i] = (index[16 + owner * record + i].toInt() xor 0x55).toByte()
        fs.writeDurably("vault/index", index)
        val result = TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, hardware, now = 9) }
        result.vault.use { v ->
            assertTrue(result.rebuiltIndex)
            assertEquals(1, result.adoptedItems.size)
            assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()))
            assertTrue(v.manifest.freeAreas.isEmpty() && v.manifest.children.isEmpty(), "W-12")
            assertEquals(decoy, v.adoptDecoy(decoyPin, hardware))
        }
        TestVaultsV2.open(fs, decoyPin).use { assertEquals(1, it.manifest.items.size) }
        TestVaultsV2.open(fs).use { assertEquals(decoy, it.manifest.children.single().area) }
    }

    // ---- Crashes ----------------------------------------------------------------------

    private fun crashEverywhere(before: MemoryFileSystem, op: (VaultFileSystem) -> Unit, check: (MemoryFileSystem, String) -> Unit) {
        val counter = CrashingFileSystem(before.copy())
        op(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            check(disk, "crash before step $step of ${counter.steps}")
        }
        val done = before.copy()
        op(done)
        check(done, "no crash")
    }

    private fun opens(fs: VaultFileSystem, pin: ByteArray): Boolean = try {
        TestVaultsV2.open(fs, pin).close()
        true
    } catch (e: WrongCredentialException) {
        false
    }

    @Test
    fun aDecoySetupCutShortIsWholeOrUndone() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { it.addItem(photo(), source(ownerPhoto), null) }
        val outcomes = mutableSetOf<Boolean>()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).use { v -> decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) } } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()), where)
                val hasDecoy = v.manifest.children.isNotEmpty()
                outcomes += hasDecoy
                assertEquals(hasDecoy, opens(disk, decoyPin), "$where: the decoy opens exactly when the owner knows it")
                if (!hasDecoy) assertEquals(2, v.manifest.freeAreas.size, "$where: undone, the areas are back")
            }
        }
        assertEquals(setOf(false, true), outcomes)
    }

    @Test
    fun aDecoyDeleteCutShortFinishesAtTheNextUnlock() {
        val (fs, _, _) = withDecoy()
        crashEverywhere(fs, { d -> TestVaultsV2.open(d).use { it.deleteDecoy() } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            val decoyBefore = opens(disk, decoyPin)
            TestVaultsV2.open(disk).use { v ->
                assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()), where)
                if (v.manifest.children.isNotEmpty()) assertTrue(decoyBefore, "$where: a decoy the owner still has opens")
            }
            if (!decoyBefore) assertEquals(listOf(1, 1), listOf(disk.list("vault/files").size, disk.list("vault/thumbs").size), where)
        }
    }

    // ---- Whose backup the phone's is, by the areas held (P35.27) ------------------------------

    /** On a phone with no backup: the areas [pin]'s vault accounts for, and whether the backup page is the switched-off one. */
    private fun standing(disk: VaultFileSystem, pin: ByteArray = TestVaultsV2.pin): Pair<Int?, Boolean> = TestVaultsV2.open(disk, pin).use { standing(it) }

    private fun standing(v: UnlockedVaultV2): Pair<Int?, Boolean> {
        v.settleAreasHeld()
        assertFalse(closedTo(v, SetStatus.OWNED) && !v.isDecoyForBackup, "a backup of its own is never closed to it")
        return v.areasHeld to closedTo(v, SetStatus.NONE)
    }

    private val main = 2 to false
    private val decoyKind = 1 to true

    /** The owner, its decoy and the decoy's own decoy, each with one photo. */
    private fun withThree(): MemoryFileSystem {
        val fs = withDecoy().first
        TestVaultsV2.open(fs, decoyPin).use { v -> deepPhrase().use { p -> v.setUpDecoy(deepPin, p, hardware) } }
        TestVaultsV2.open(fs, deepPin).use { it.addItem(photo(), source(content(10_000, 3)), null) }
        return fs
    }

    /** One area's index record no longer opens. */
    private fun damage(fs: MemoryFileSystem, area: Int) {
        val index = fs.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + area * record + i] = (index[16 + area * record + i].toInt() xor 0x55).toByte()
        fs.writeDurably("vault/index", index)
    }

    private fun repair(fs: VaultFileSystem, phrase: RecoveryPhrase, pin: ByteArray) =
        phrase.use { p -> VaultStoreV2(fs).repairWithPhrase(p, pin, hardware, now = 1) }

    @Test
    fun aMainVaultHoldsBothOtherAreasAndADecoyOne() {
        val fresh = MemoryFileSystem()
        TestVaultsV2.create(fresh).use { v ->
            assertFalse(closedTo(v, SetStatus.NONE), "not asked yet: as before")
            assertEquals(main, standing(v))
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
            assertEquals(main, standing(v), "kept up to date in the session")
            v.deleteDecoy()
            assertEquals(main, standing(v))
        }
        val two = withDecoy().first
        assertEquals(main, standing(two))
        TestVaultsV2.open(two, decoyPin).use { d ->
            assertEquals(decoyKind, standing(d))
            assertFalse(closedTo(d, SetStatus.OWNED), "a set of its own, from an older build, is the main vault's to stop")
            deepPhrase().use { p -> d.setUpDecoy(deepPin, p, hardware) }
            assertEquals(decoyKind, standing(d))
            d.deleteDecoy()
            assertEquals(decoyKind, standing(d))
        }
        val three = withThree()
        assertEquals(main, standing(three))
        assertEquals(decoyKind, standing(three, decoyPin))
        assertEquals(0 to false, standing(three, deepPin), "a decoy's decoy holds nothing: known gap, as before")
        TestVaultsV2.open(three).use { v -> v.deleteDecoy(); assertEquals(main, standing(v)) }
        assertEquals(main, standing(three))
    }

    @Test
    fun theAreasHeldAfterARepair() {
        // With the index: everything as it was.
        for ((phrase, pin, expected) in listOf(Triple(TestVaultsV2.phrase(), TestVaultsV2.pin, main), Triple(decoyPhrase(), decoyPin, decoyKind))) {
            val fs = withThree()
            repair(fs, phrase, pin).vault.use { assertEquals(expected, standing(it)) }
            assertEquals(main, standing(fs))
            assertEquals(decoyKind, standing(fs, decoyPin))
        }
        // Without it: nothing is known, until the decoy is taken back or the areas are claimed.
        for (claims in listOf(false, true)) {
            val fs = withThree()
            damage(fs, TestVaultsV2.open(fs).use { it.area })
            repair(fs, TestVaultsV2.phrase(), TestVaultsV2.pin).vault.use { v ->
                assertEquals(0 to false, standing(v))
                if (claims) v.claimAllAreas() else v.adoptDecoy(decoyPin, hardware)
                assertEquals(main, standing(v))
            }
            assertEquals(main, standing(fs))
        }
    }

    /** What a main vault cannot read of its decoy is no proof against it. */
    @Test
    fun aMainVaultWhoseDecoyLostItsIndexIsNotClosed() {
        val (fs, _, decoy) = withDecoy()
        damage(fs, decoy)
        assertEquals(AREAS_UNSURE to false, standing(fs))
        // Rebuilt by the decoy's own words, it opens again, but says nothing of the area it held.
        repair(fs, decoyPhrase(), decoyPin).vault.use { d -> assertEquals(0 to false, standing(d), "known gap, as before") }
        assertEquals(AREAS_UNSURE to false, standing(fs))
    }

    /** An older build's delete, cut short, lost an area for good. Its backup stays its own; without one it is closed (testers only). */
    @Test
    fun aMainVaultAnOlderBuildLeftWithOneAreaKeepsTheBackupItHas() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, freeAreas = v.manifest.freeAreas.take(1))) }
            v.settleAreasHeld()
            assertFalse(closedTo(v, SetStatus.OWNED))
            assertTrue(closedTo(v, SetStatus.NONE))
        }
    }

    /** After a crash anywhere: the next unlock of the owner leaves it whole, with both areas, and nothing of a decoy that is gone. */
    private fun checkWhole(disk: MemoryFileSystem, where: String) {
        VaultStoreV2(disk).launchSweep()
        val gone = TestVaultsV2.open(disk).use { v ->
            assertEquals(main, standing(v), where)
            assertContentEquals(ownerPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()), where)
            val child = v.manifest.children.singleOrNull()
            if (child != null) assertTrue(v.manifest.freeAreas.isEmpty(), "$where: no area is both free and a decoy's")
            else assertEquals((0..2).filter { it != v.area }, v.manifest.freeAreas, where)
            child == null
        }
        assertEquals(main, standing(disk), "$where: and at the unlock after")
        if (gone) {
            assertFalse(opens(disk, decoyPin) || opens(disk, deepPin), where)
            assertEquals(listOf(1, 1), listOf(disk.list("vault/files").size, disk.list("vault/thumbs").size), "$where: no file of a decoy is left")
        } else {
            assertEquals(decoyKind, standing(disk, decoyPin), where)
        }
    }

    @Test
    fun aDeleteCutShortAnywhereHandsBothAreasBack() {
        crashEverywhere(withDecoy().first, { d -> TestVaultsV2.open(d).use { it.deleteDecoy() } }, ::checkWhole)
        crashEverywhere(withThree(), { d -> TestVaultsV2.open(d).use { it.deleteDecoy() } }, ::checkWhole)
    }

    /** Cut short, and the unlock that carries on cut short too: the second time reads what the first one read. */
    @Test
    fun aDeleteCutShortTwiceHandsBothAreasBack() {
        val before = withThree()
        val op = { d: VaultFileSystem -> TestVaultsV2.open(d).use { it.deleteDecoy() }; Unit }
        val steps = CrashingFileSystem(before.copy()).also(op).steps
        for (step in 1..steps step 4) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            crashEverywhere(disk, { d -> TestVaultsV2.open(d).close() }) { d, where -> checkWhole(d, "first at $step, then $where") }
        }
    }

    /** The decoy of a setup cut short opens with its own PIN until the owner unlocks: by then it may have a decoy of its own. */
    @Test
    fun theUndoOfASetupCutShortAnywhereHandsBothAreasBack() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { it.addItem(photo(), source(ownerPhoto), null) }
        val op = { d: VaultFileSystem -> TestVaultsV2.open(d).use { v -> decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) } }; Unit }
        crashEverywhere(fs, op, ::checkWhole)

        val steps = CrashingFileSystem(fs.copy()).also(op).steps
        val half = (1..steps).map { step -> fs.copy().also { disk -> assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) } } }
            .first { opens(it, decoyPin) }
        for (deep in listOf(false, true)) {
            val disk = half.copy()
            TestVaultsV2.open(disk, decoyPin).use { d ->
                d.addItem(photo(), source(decoyPhoto), null)
                if (deep) deepPhrase().use { p -> d.setUpDecoy(deepPin, p, hardware) }
            }
            if (deep) TestVaultsV2.open(disk, deepPin).use { it.addItem(photo(), source(content(10_000, 3)), null) }
            crashEverywhere(disk, { d -> TestVaultsV2.open(d).use { assertTrue(it.decoySetupUndone && it.manifest.children.isEmpty()) } }, ::checkWhole)
        }
    }

    /** P35.16: a decoy a duress secret opened is known as one in that session, while the erase is pending, and for good. */
    @Test
    fun aDuressSurvivorIsADecoyForBackupForGood() {
        val (fs, _, _) = withDecoy()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, hardware) }
        TestVaultsV2.open(fs, decoyPin).use { assertFalse(it.isDecoyForBackup, "its own index does not say so") }
        val list = TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.isDecoyForBackup)
            v.continueDuressErase()
            v.eraseList()
        }
        TestVaultsV2.open(fs, decoyPin).use { v -> assertTrue(v.manifest.erasePending && v.isDecoyForBackup) }
        list.run(fs)
        TestVaultsV2.open(fs, decoyPin).close() // the unlock that finds nothing left
        TestVaultsV2.open(fs, decoyPin).use { v -> assertTrue(v.manifest.duressSpent && v.isDecoyForBackup && !v.mayUseDriveSync) }
        decoyPhrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, decoyPin, hardware, now = 1) }.vault.use { assertTrue(it.isDecoyForBackup) }
    }

    @Test
    fun aDuressUnlockCutShortNeverLeavesTheDecoyUnopenable() {
        val (fs, _, _) = withDecoy()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, hardware) }
        crashEverywhere(fs, { d -> TestVaultsV2.open(d, duressPin).use { v -> v.continueDuressErase() } }) { disk, where ->
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk, decoyPin).use { v -> assertContentEquals(decoyPhoto, TestVaultsV2.readAll(v, v.manifest.items.single()), where) }
            // Once the keys are gone they stay gone; until then the owner still opens.
            val ownerOpens = opens(disk, TestVaultsV2.pin)
            if (ownerOpens) TestVaultsV2.open(disk).use { assertEquals(1, it.manifest.items.size, where) }
        }
    }
}
