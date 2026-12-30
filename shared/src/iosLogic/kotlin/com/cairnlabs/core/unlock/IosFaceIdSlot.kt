package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.AesGcmCodes
import com.cairnlabs.core.crypto.AesGcmShim
import com.cairnlabs.core.crypto.KeychainCodes
import com.cairnlabs.core.crypto.KeychainStore
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.engine.v2.FingerprintRefusedException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.SlotsV2

/**
 * The Face ID and Touch ID slot's rules (VAULT_FORMAT §25.3; P33.4 plan §2): slot 2, layout B, unchanged. The prompts
 * are `IosFaceId`'s (`iosMain`, LocalAuthentication); this class does the Keychain and AES-GCM work after a good face,
 * **on the vault's worker**. Results are the shared [FingerprintResult] and [FingerprintSetup].
 *
 * - **Turning it on** ([turnOn], after the one prompt): a new random 32-byte key, saved as
 *   [KeychainCodes.ACCOUNT_FACE_ID] with [KeychainCodes.PROTECTION_FACE_ID] (replacing any old one), then slot 2 sealed by
 *   [UnlockedVaultV2.enableFingerprint] through [AesGcmShim.seal], with CryptoKit's random 12-byte IV. Any failure
 *   deletes the item again (P4.7's order on Android: the key first, then the slot).
 * - **Unlocking** ([open], after the face): the key read with the `LAContext` that passed (no second prompt), slot 2
 *   opened by [AesGcmShim.open], then [VaultStoreV2.unlockWithFingerprint]. A missing or refused item after a good face
 *   is [FingerprintResult.TurnedOff]; a slot the key does not open is [FingerprintResult.OpensNothing] (W-7, what a
 *   duress erase leaves).
 * - **Every copy of the key and of the plaintext this class holds is wiped**, on every path.
 */
class IosFaceIdSlot(
    private val keychain: KeychainStore,
    private val aes: AesGcmShim,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    /** On for this vault: the item exists. Asks for no face ([KeychainStore.probe]). */
    fun isOn(): Boolean = when (keychain.probe(KeychainCodes.ACCOUNT_FACE_ID)) {
        KeychainCodes.SUCCESS, KeychainCodes.INTERACTION_NOT_ALLOWED -> true
        else -> false
    }

    /** After the one Face ID prompt of turning it on: a new key, then slot 2 sealed for [vault]. */
    fun turnOn(vault: UnlockedVaultV2): FingerprintSetup {
        val key = random(KEY_BYTES)
        try {
            if (key.size != KEY_BYTES) return failed()
            if (keychain.write(KeychainCodes.ACCOUNT_FACE_ID, key, KeychainCodes.PROTECTION_FACE_ID) != KeychainCodes.SUCCESS) {
                return failed()
            }
            vault.enableFingerprint { plaintext, associatedData ->
                val iv = ByteArray(SlotsV2.BIO_IV_BYTES)
                val sealed = ByteArray(plaintext.size + TAG_BYTES)
                val status = aes.seal(key, plaintext, associatedData, iv, sealed)
                // An IV still all zeros means the shim wrote none: never seal with it.
                check(status == AesGcmCodes.OK && iv.any { it != 0.toByte() }) { "AES-GCM seal failed" }
                iv to sealed
            }
            return FingerprintSetup.ON
        } catch (_: Exception) {
            return failed()
        } finally {
            VaultCrypto.wipe(key)
        }
    }

    /**
     * After a good face: opens the vault through slot 2. [authContext] is the `LAContext` that passed, so the Keychain
     * asks for no second face. Never throws.
     */
    fun open(store: VaultStoreV2, authContext: Any?): FingerprintResult {
        val input = try {
            store.readFingerprintSlot()
        } catch (_: DamagedVaultException) {
            return FingerprintResult.VaultDamaged
        } catch (_: DamagedV2Exception) {
            return FingerprintResult.VaultDamaged
        } catch (_: Exception) {
            return FingerprintResult.Failed
        }
        val status = IntArray(1)
        val key = try {
            keychain.read(KeychainCodes.ACCOUNT_FACE_ID, authContext, status)
        } catch (_: Exception) {
            null
        }
        val plain = ByteArray(SlotsV2.BIO_PLAINTEXT_BYTES)
        var opened = false
        try {
            if (key == null || status[0] != KeychainCodes.SUCCESS) return afterRefusedRead(status[0])
            if (key.size != KEY_BYTES) return FingerprintResult.TurnedOff
            val sealed = input.ciphertextAndTag
            if (sealed.size != plain.size + TAG_BYTES) return FingerprintResult.VaultDamaged
            when (aes.open(key, input.iv, sealed, input.associatedData, plain)) {
                AesGcmCodes.OK -> opened = true
                AesGcmCodes.AUTHENTICATION_FAILED -> return FingerprintResult.OpensNothing
                else -> return FingerprintResult.Failed
            }
        } finally {
            key?.let(VaultCrypto::wipe)
            if (!opened) VaultCrypto.wipe(plain)
        }
        // From here the plaintext belongs to the SecretBytes, which unlockWithFingerprint closes; closed again below
        // in case it threw first (close is idempotent).
        val secret = SecretBytes.adopt(plain)
        return try {
            FingerprintResult.Opened(store.unlockWithFingerprint(secret))
        } catch (_: FingerprintRefusedException) {
            FingerprintResult.SlotFailed
        } catch (_: DamagedVaultException) {
            FingerprintResult.VaultDamaged
        } catch (_: DamagedV2Exception) {
            FingerprintResult.VaultDamaged
        } catch (_: RollbackDetectedException) {
            FingerprintResult.Rollback
        } catch (_: Exception) {
            FingerprintResult.Failed
        } finally {
            secret.close()
        }
    }

    /** Face ID off: slot 2 random first, then the item (P4.7's order). Never throws. */
    fun turnOff(vault: UnlockedVaultV2) {
        runCatching { vault.disableFingerprint() }
        deleteKey()
    }

    /**
     * Deletes the item, so the face opens nothing and is not offered: lockdown (before slot 2 is made random with no
     * vault open), a reset, and [afterPatternUnlock]. Never throws.
     */
    fun deleteKey() {
        runCatching { keychain.delete(KeychainCodes.ACCOUNT_FACE_ID) }
    }

    /**
     * After every PIN or pattern unlock: if Face ID failed to open the vault this session, slot 2 is cleared and the item
     * deleted, as Android's `BiometricKey.afterPatternUnlock`. Returns true if it turned Face ID off.
     */
    fun afterPatternUnlock(vault: UnlockedVaultV2, faceIdFailedThisSession: Boolean): Boolean {
        if (!faceIdFailedThisSession || !isOn()) return false
        turnOff(vault)
        return true
    }

    /** A read refused after a good face. */
    private fun afterRefusedRead(status: Int): FingerprintResult = when (status) {
        // Gone: a new face or finger was enrolled (biometryCurrentSet), or the passcode was removed.
        KeychainCodes.ITEM_NOT_FOUND, KeychainCodes.AUTH_FAILED -> FingerprintResult.TurnedOff
        KeychainCodes.USER_CANCELED -> FingerprintResult.Ended
        else -> FingerprintResult.Failed
    }

    private fun failed(): FingerprintSetup {
        deleteKey()
        return FingerprintSetup.FAILED
    }

    private companion object {
        const val KEY_BYTES = 32
        const val TAG_BYTES = 16
    }
}
