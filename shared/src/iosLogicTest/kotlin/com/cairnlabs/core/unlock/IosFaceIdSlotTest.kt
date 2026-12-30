package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.AesGcmCodes
import com.cairnlabs.core.crypto.FakeAesGcm
import com.cairnlabs.core.crypto.FakeKeychain
import com.cairnlabs.core.crypto.KeychainCodes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.allZero
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [IosFaceIdSlot] (VAULT_FORMAT §25.3; P33.4 plan §2): seal and open rules, results, and wipes. */
class IosFaceIdSlotTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val fs = MemoryFileSystem()
    private val keychain = FakeKeychain()
    private val aes = FakeAesGcm()
    private val keysMade = mutableListOf<ByteArray>()
    private val slot = IosFaceIdSlot(keychain, aes) { n -> VaultCrypto.randomBytes(n).also { keysMade += it } }
    private val context = Any()

    private fun vault(): UnlockedVaultV2 = AppVaults.create(fs)

    private fun slotHash(v: UnlockedVaultV2) = v.manifest.fingerprintSlotHash

    @Test
    fun turningOnSavesANewKeyThisDeviceOnlyAndSealsSlot2() {
        vault().use { v ->
            assertEquals(FingerprintSetup.ON, slot.turnOn(v))
            assertEquals(listOf(KeychainCodes.ACCOUNT_FACE_ID to KeychainCodes.PROTECTION_FACE_ID), keychain.writes)
            assertEquals(32, keychain.items.getValue(KeychainCodes.ACCOUNT_FACE_ID).value.size)
            assertNotNull(slotHash(v), "slot 2 sealed and recorded")
            assertTrue(v.fingerprintIsMine())
        }
        assertTrue(slot.isOn())
        assertTrue(keysMade.single().allZero(), "the key made in memory is wiped")
        assertTrue(aes.keysSeen.all { it.allZero() })
    }

    @Test
    fun aGoodFaceOpensTheVaultWithNoSecondPrompt() {
        vault().use { slot.turnOn(it) }
        val result = slot.open(VaultStoreV2(fs), context)
        val opened = assertIs<FingerprintResult.Opened>(result)
        opened.vault.lock()
        assertSame(context, keychain.contexts.last(), "the Keychain is read with the context that passed")
        assertTrue(keychain.handedOut.all { it.allZero() }, "the key read from the Keychain is wiped")
        assertTrue(aes.keysSeen.all { it.allZero() })
    }

    @Test
    fun turningOnAgainReplacesTheKey() {
        vault().use { v ->
            slot.turnOn(v)
            val first = keychain.items.getValue(KeychainCodes.ACCOUNT_FACE_ID).value
            slot.turnOn(v)
            assertFalse(first.contentEquals(keychain.items.getValue(KeychainCodes.ACCOUNT_FACE_ID).value), "a new key each time")
        }
        slot.open(VaultStoreV2(fs), context).let { assertIs<FingerprintResult.Opened>(it).vault.lock() }
    }

    @Test
    fun aMissingOrRefusedItemAfterAGoodFaceTurnsItOff() {
        vault().use { slot.turnOn(it) }
        keychain.readStatus[KeychainCodes.ACCOUNT_FACE_ID] = KeychainCodes.AUTH_FAILED
        assertSame(FingerprintResult.TurnedOff, slot.open(VaultStoreV2(fs), context))
        keychain.readStatus.clear()
        keychain.items.remove(KeychainCodes.ACCOUNT_FACE_ID)
        assertSame(FingerprintResult.TurnedOff, slot.open(VaultStoreV2(fs), context))
        assertFalse(slot.isOn())
    }

    @Test
    fun otherReadFailuresAreEndedOrFailed() {
        vault().use { slot.turnOn(it) }
        keychain.readStatus[KeychainCodes.ACCOUNT_FACE_ID] = KeychainCodes.USER_CANCELED
        assertSame(FingerprintResult.Ended, slot.open(VaultStoreV2(fs), context))
        keychain.readStatus[KeychainCodes.ACCOUNT_FACE_ID] = KeychainCodes.INTERACTION_NOT_ALLOWED
        assertSame(FingerprintResult.Failed, slot.open(VaultStoreV2(fs), context))
    }

    @Test
    fun aSlotTheKeyDoesNotOpenOpensNothing() {
        vault().use { v ->
            slot.turnOn(v)
            // What a duress erase leaves: slot 2 random, the key kept (W-7).
            v.disableFingerprint()
        }
        assertSame(FingerprintResult.OpensNothing, slot.open(VaultStoreV2(fs), context))
        assertTrue(keychain.handedOut.all { it.allZero() })
        aes.openStatus = AesGcmCodes.FAILED
        assertSame(FingerprintResult.Failed, slot.open(VaultStoreV2(fs), context))
    }

    @Test
    fun aSlotTheOpenedAreaDidNotRecordIsSlotFailed() {
        vault().use { v ->
            slot.turnOn(v)
            // The area forgets slot 2's hash, as when slot 2 was sealed for another area.
            v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, fingerprintSlotHash = null)) }
        }
        assertSame(FingerprintResult.SlotFailed, slot.open(VaultStoreV2(fs), context))
    }

    @Test
    fun noVaultIsFailedOrDamagedNeverOpened() {
        assertIs<FingerprintResult>(slot.open(VaultStoreV2(fs), context)).let {
            assertTrue(it == FingerprintResult.Failed || it == FingerprintResult.VaultDamaged)
        }
    }

    @Test
    fun aFailedTurnOnLeavesNoKeyAndNoSlot() {
        vault().use { v ->
            keychain.writeStatus = KeychainCodes.INTERACTION_NOT_ALLOWED
            assertEquals(FingerprintSetup.FAILED, slot.turnOn(v))
            assertNull(slotHash(v))
            keychain.writeStatus = KeychainCodes.SUCCESS

            aes.sealStatus = AesGcmCodes.FAILED
            assertEquals(FingerprintSetup.FAILED, slot.turnOn(v))
            assertNull(slotHash(v), "nothing sealed")
            assertFalse(slot.isOn(), "the saved key is deleted again")
            aes.sealStatus = AesGcmCodes.OK

            aes.zeroIv = true
            assertEquals(FingerprintSetup.FAILED, slot.turnOn(v), "never seal with an IV the shim did not write")
            assertNull(slotHash(v))
            assertFalse(slot.isOn())
        }
        assertTrue(keysMade.all { it.allZero() }, "the key is wiped on every path")
    }

    @Test
    fun turningOffClearsSlot2ThenDeletesTheKey() {
        vault().use { v ->
            slot.turnOn(v)
            slot.turnOff(v)
            assertNull(slotHash(v))
        }
        assertFalse(slot.isOn())
        assertTrue(KeychainCodes.ACCOUNT_FACE_ID in keychain.deletes)
    }

    @Test
    fun isOnAsksForNoFace() {
        keychain.items[KeychainCodes.ACCOUNT_FACE_ID] = FakeKeychain.Item(ByteArray(32), KeychainCodes.PROTECTION_FACE_ID)
        keychain.readStatus[KeychainCodes.ACCOUNT_FACE_ID] = KeychainCodes.INTERACTION_NOT_ALLOWED
        assertTrue(slot.isOn(), "an item that needs a face to read is still there")
        keychain.readStatus[KeychainCodes.ACCOUNT_FACE_ID] = KeychainCodes.ITEM_NOT_FOUND
        assertFalse(slot.isOn())
        assertTrue(keychain.contexts.isEmpty(), "no read, so no prompt")
    }

    @Test
    fun afterAPinUnlockAFaceThatFailedThisSessionIsTurnedOff() {
        vault().use { v ->
            slot.turnOn(v)
            assertFalse(slot.afterPatternUnlock(v, faceIdFailedThisSession = false))
            assertTrue(slot.isOn())
            assertTrue(slot.afterPatternUnlock(v, faceIdFailedThisSession = true))
            assertFalse(slot.isOn())
            assertNull(slotHash(v))
            assertFalse(slot.afterPatternUnlock(v, faceIdFailedThisSession = true), "nothing left to turn off")
        }
    }
}
