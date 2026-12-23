package com.cairnlabs.core.protection

import com.cairnlabs.core.DECOY_NOT_SET_UP
import com.cairnlabs.core.Page
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.decoyPage
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.repairNotice
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P15.1: the parent's decoy page (delete), "Find my decoy" / "Start again", and where the row leads. */
class DecoyPagesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val decoyPin = "58392047".encodeToByteArray()
    private val deepPin = "71120493".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })
    private fun deepPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })

    private fun open(fs: MemoryFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    /** An owner with a photo; a decoy with a photo; the decoy's own decoy. */
    private fun family(): Pair<MemoryFileSystem, Int> {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val owner = AppVaults.create(fs).use { v ->
            v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(4_000, 1)), null)
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
            v.area
        }
        open(fs, decoyPin).use { d ->
            d.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(3_000, 2)), null)
            deepPhrase().use { p -> d.setUpDecoy(deepPin, p, AppVaults.hardware) }
        }
        return fs to owner
    }

    @Test
    fun theRowLeadsWhereItsStatusSays() {
        assertEquals(Page.DECOY_SETUP, decoyPage(DecoyStatus.NONE))
        assertEquals(Page.DECOY, decoyPage(DecoyStatus.ON))
        assertEquals(Page.DECOY_FIND, decoyPage(DecoyStatus.MAY_BE_LOST))
        assertNull(decoyPage(DecoyStatus.CANT))
        assertEquals("The decoy was not set up. Try again.", DECOY_NOT_SET_UP)
    }

    /** Behaviour 5: the decoy's containers go, its own decoy too, and the row says "Set up" again. */
    @Test
    fun deletingTheDecoyTakesItsDecoyAndTheRowSaysSetUpAgain() {
        val (fs, owner) = family()
        AppVaults.open(fs).use { v ->
            assertEquals(DecoyStatus.ON, ProtectionModel.of(v.manifest).decoy)
            v.deleteDecoy() // what AppHost.deleteDecoy runs on the worker
            assertEquals(DecoyStatus.NONE, ProtectionModel.of(v.manifest).decoy)
            assertEquals((0..2).filter { it != owner }, v.manifest.freeAreas)
            assertEquals(1, v.items.size)
        }
        assertFailsWith<WrongCredentialException> { open(fs, decoyPin) }
        assertFailsWith<WrongCredentialException> { open(fs, deepPin) }
        assertEquals(listOf(1, 1), listOf(fs.list("vault/files").size, fs.list("vault/thumbs").size), "only the owner's photo is left")
    }

    /** Damages the owner's index record only, then repairs with the phrase: the index is rebuilt (W-12). */
    private fun repairLosingTheIndex(
        fs: MemoryFileSystem,
        area: Int,
        phrase: RecoveryPhrase = AppVaults.phrase(),
        newSecret: ByteArray = AppVaults.pattern,
    ): RepairResultV2 {
        val index = fs.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + area * record + i] = (index[16 + area * record + i].toInt() xor 0x55).toByte()
        fs.writeDurably("vault/index", index)
        return phrase.use { p -> VaultStoreV2(fs).repairWithPhrase(p, newSecret, AppVaults.hardware, now = 9) }
    }

    private fun findFlow(v: UnlockedVaultV2, fs: MemoryFileSystem) =
        DecoyFindFlow(v, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {}).also { it.start() }

    private fun failures(fs: MemoryFileSystem) = (VaultStoreV2(fs).readAttempts() as com.cairnlabs.core.format.AttemptsState.Known).failedAttempts

    @Test
    fun aRepairThatLostTheIndexOffersToFindTheDecoyAndItComesBack() {
        val (fs, owner) = family()
        val result = repairLosingTheIndex(fs, owner)
        assertTrue(result.rebuiltIndex)
        assertTrue("before the vault locks" in repairNotice(RepairReason.DAMAGED, result), "the repair notice says where, and for how long")
        result.vault.use { v ->
            assertEquals(DecoyStatus.CANT, ProtectionModel.of(v.manifest).decoy, "without the session's flag it reads like a decoy's decoy")
            assertEquals(DecoyStatus.MAY_BE_LOST, ProtectionModel.of(v.manifest, childrenMayBeLost = true).decoy)
            val f = findFlow(v, fs)
            assertEquals(UnlockKind.PIN, f.pad, "starts on the pad the unlock screen shows")
            val wrong = SecretBytes.of("11112222".encodeToByteArray())
            f.submit(wrong)
            assertTrue(f.notFound && f.step == FindStep.ENTER)
            assertTrue(wrong.isClosed)
            val own = SecretBytes.of(AppVaults.pattern)
            f.submit(own)
            assertTrue(f.notFound, "this vault's own secret finds no decoy")
            f.submit(SecretBytes.of(decoyPin))
            assertEquals(FindStep.FOUND, f.step)
            assertEquals(DecoyStatus.ON, ProtectionModel.of(v.manifest, childrenMayBeLost = true).decoy)
        }
        // The decoy is the owner's again, its own decoy with it: a delete reaches both.
        AppVaults.open(fs).use { it.deleteDecoy() }
        assertFailsWith<WrongCredentialException> { open(fs, decoyPin) }
        assertFailsWith<WrongCredentialException> { open(fs, deepPin) }
    }

    /** Review I1, spec §10.4: "a repair of a decoy cannot reach its parent", even with the parent's PIN typed in. */
    @Test
    fun aRepairedDecoyNeverAdoptsTheVaultAboveIt() {
        val (fs, _) = family()
        val decoyArea = open(fs, decoyPin).use { it.area }
        val repaired = repairLosingTheIndex(fs, decoyArea, decoyPhrase(), decoyPin)
        assertTrue(repaired.rebuiltIndex)
        repaired.vault.use { b ->
            assertEquals(decoyArea, b.area)
            val f = findFlow(b, fs)
            val before = failures(fs)
            f.submit(SecretBytes.of(AppVaults.pattern))
            assertTrue(f.notFound && f.step == FindStep.ENTER, "the vault above reads as no decoy")
            assertTrue(b.manifest.children.isEmpty())
            assertEquals(before + 1, failures(fs), "and the try is counted as an unlock guess")
            f.submit(SecretBytes.of(deepPin))
            assertEquals(FindStep.FOUND, f.step, "its own decoy is found")
            assertEquals(before + 1, failures(fs), "a found decoy puts the count back")
        }
        AppVaults.open(fs).use { a ->
            assertEquals(decoyArea, a.manifest.children.single().area, "the vault above still holds its decoy")
            assertEquals(1, a.items.size)
        }
    }

    /** "Start again" is not offered after a repair (fix round, review I2): the find page has no such action. */
    @Test
    fun findOffersNoStartAgain() {
        assertEquals(listOf("ENTER", "CHECKING", "FOUND"), FindStep.entries.map { it.name })
    }

    @Test
    fun theParentsMessageIsSaidOnceAndNeverInTheDecoy() {
        val (fs, _) = family()
        open(fs, decoyPin).use { assertFalse(it.decoySetupUndone) }
        AppVaults.open(fs).use { assertFalse(it.decoySetupUndone, "nothing was undone") }
    }
}
