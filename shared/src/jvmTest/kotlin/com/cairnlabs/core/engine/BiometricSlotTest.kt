package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.BiometricSlot
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The biometric slot (spec §2.2 layout B, P4.7) in the engine. The JDK's
 * AES-GCM stands in for the Android Keystore key, which is the only part a
 * phone and a fingerprint are needed for (see the device tests).
 */
class BiometricSlotTest {

    /** A stand-in for `vault.bio.v1`: AES-256-GCM, IV chosen by the cipher. */
    private class FakeBiometricKey {
        private val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")

        fun seal(vmk: SecretBytes, associatedData: ByteArray): BiometricSlot.Sealed {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            cipher.updateAAD(associatedData)
            val sealed = vmk.use { cipher.doFinal(it) }
            return BiometricSlot.Sealed(cipher.iv, sealed)
        }

        fun open(input: BiometricUnlockInput, associatedData: ByteArray = input.associatedData): SecretBytes {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, input.sealed.iv))
            cipher.updateAAD(associatedData)
            return SecretBytes.adopt(cipher.doFinal(input.sealed.ciphertextAndTag))
        }
    }

    private val bytes = content(70_000)

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun vaultWithItem(): Pair<MemoryFileSystem, com.cairnlabs.core.format.ManifestItem> {
        val fs = MemoryFileSystem()
        val item = TestVaults.create(fs).use { it.addItem(photo(), source(bytes), null) }
        return fs to item
    }

    private fun unlockWith(key: FakeBiometricKey, fs: VaultFileSystem): UnlockedVault {
        val store = VaultStore(fs)
        return store.openWithBiometric(key.open(store.readBiometricSlot()))
    }

    @Test
    fun enablingLetsTheBiometricKeyOpenTheVault() {
        val (fs, item) = vaultWithItem()
        val key = FakeBiometricKey()
        TestVaults.open(fs).use { it.enableBiometric(key::seal) }
        unlockWith(key, fs).use { vault -> assertContentEquals(bytes, TestVaults.readAll(vault, vault.manifest.items.single { it.id == item.id })) }
    }

    @Test
    fun thePatternAndThePhraseStillWorkAndTheManifestIsUntouched() {
        val (fs, _) = vaultWithItem()
        val manifestBefore = fs.readBytes("vault/manifest")
        val generation = TestVaults.open(fs).use { vault ->
            vault.enableBiometric(FakeBiometricKey()::seal)
            vault.manifest.generation
        }
        assertContentEquals(manifestBefore, fs.readBytes("vault/manifest"), "a header-only commit leaves the manifest alone")
        TestVaults.open(fs).use { assertEquals(generation, it.manifest.generation) }
        TestVaults.phrase().use { VaultStore(fs).openWithRecoveryPhrase(it).close() }
    }

    @Test
    fun enablingChangesSlotTwoAndNoOther() {
        val (fs, _) = vaultWithItem()
        fun slots() = VaultHeader.decode(fs.readBytes("vault/vault.hdr")).slotTable.toList().chunked(KeySlots.SLOT_BYTES)
        val before = slots()
        TestVaults.open(fs).use { it.enableBiometric(FakeBiometricKey()::seal) }
        val after = slots()
        for (i in 0 until KeySlots.SLOT_COUNT) {
            if (i == BiometricSlot.INDEX) assertTrue(before[i] != after[i], "slot 2 written")
            else assertEquals(before[i], after[i], "slot $i untouched")
        }
    }

    @Test
    fun theSlotIsBoundToItsIndexAndToThisVault() {
        val (fs, _) = vaultWithItem()
        val key = FakeBiometricKey()
        TestVaults.open(fs).use { it.enableBiometric(key::seal) }
        val input = VaultStore(fs).readBiometricSlot()
        val vaultId = VaultHeader.decode(fs.readBytes("vault/vault.hdr")).vaultId
        assertFailsWith<AEADBadTagException>("moved to index 3") {
            key.open(input, VaultCrypto.biometricSlotAssociatedData(vaultId, 3))
        }
        assertFailsWith<AEADBadTagException>("another vault") {
            key.open(input, VaultCrypto.biometricSlotAssociatedData(ByteArray(16) { 1 }, BiometricSlot.INDEX))
        }
    }

    @Test
    fun disablingMakesTheSlotUnopenable() {
        val (fs, _) = vaultWithItem()
        val key = FakeBiometricKey()
        TestVaults.open(fs).use { it.enableBiometric(key::seal) }
        TestVaults.open(fs).use { it.disableBiometric() }
        assertFailsWith<AEADBadTagException> { unlockWith(key, fs) }
        TestVaults.open(fs).close()
    }

    @Test
    fun aRepairDropsTheSlot() {
        val (fs, _) = vaultWithItem()
        val key = FakeBiometricKey()
        TestVaults.open(fs).use { it.enableBiometric(key::seal) }
        TestVaults.phrase().use {
            VaultStore(fs).repairWithRecoveryPhrase(it, byteArrayOf(3, 4, 5), TestVaults.hardware, TestVaults.PARAMETERS, now = 0).vault.close()
        }
        assertFailsWith<AEADBadTagException> { unlockWith(key, fs) }
    }

    @Test
    fun exportStillWorksAfterAHeaderCommit() {
        val (fs, _) = vaultWithItem()
        TestVaults.open(fs).use { vault ->
            vault.enableBiometric(FakeBiometricKey()::seal)
            val sink = MemorySink()
            vault.exportBackup(sink, createdAt = 0) // checks the header on disk is the one it holds
            assertTrue(verifyBackup(com.cairnlabs.core.crypto.MemorySource(sink.toByteArray())))
        }
    }

    @Test
    fun aDamagedHeaderIsDamageNotABiometricFailure() {
        val (fs, _) = vaultWithItem()
        fs.writeDurably("vault/vault.hdr", fs.readBytes("vault/vault.hdr").also { it[400] = (it[400].toInt() xor 1).toByte() })
        assertFailsWith<DamagedVaultException> { VaultStore(fs).readBiometricSlot() }
    }

    // ---- The header-only commit under crashes and power cuts (§7.2, §9) ----------

    private fun checkAfter(disk: MemoryFileSystem, key: FakeBiometricKey, itemId: String, where: String, returned: Boolean) {
        CrashChecks.recoverAndCheck(disk, mapOf(itemId to bytes), where = where)
        val opened = runCatching { unlockWith(key, disk).close() }.isSuccess
        if (returned) assertTrue(opened, "$where: the enabled slot survives")
    }

    @Test
    fun aCrashAtAnyStepOfEnablingLeavesTheOldHeaderOrTheNew() {
        val (before, item) = vaultWithItem()
        val key = FakeBiometricKey()
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.enableBiometric(key::seal) } }
        val counter = CrashingFileSystem(before.copy())
        operation(counter)
        for (step in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(disk, step)) }
            checkAfter(disk, key, item.id.toHex(), "crash before step $step", returned = false)
        }
    }

    @Test
    fun aPowerCutAtAnyStepOfEnablingLeavesTheOldHeaderOrTheNewAndAFinishedOneSurvives() {
        val (before, item) = vaultWithItem()
        val key = FakeBiometricKey()
        val operation = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.enableBiometric(key::seal) } }
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(before.copy()))
        operation(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(before.copy())
            assertFailsWith<SimulatedCrash> { operation(CrashingFileSystem(live, step)) }
            checkAfter(live.afterPowerCut(), key, item.id.toHex(), "power cut before step $step", returned = false)
        }
        val live = PowerCutFileSystem.startingFrom(before.copy())
        operation(live)
        checkAfter(live.afterPowerCut(), key, item.id.toHex(), "power cut after it returned", returned = true)
    }
}
