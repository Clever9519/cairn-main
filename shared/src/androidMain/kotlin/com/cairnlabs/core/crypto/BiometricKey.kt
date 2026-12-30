package com.cairnlabs.core.crypto

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import com.cairnlabs.core.engine.v2.FingerprintSlotInput
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The biometric key was invalidated (a fingerprint enrolled, all removed, or the screen lock removed). */
class BiometricKeyInvalidatedException(cause: Throwable? = null) :
    Exception("Biometric unlock was turned off because the phone's fingerprints or screen lock changed. Use your pattern.", cause)

/** The prompt succeeded but the slot would not open: damage, never a wrong guess (spec §2.2). */
class BiometricSlotDamagedException(cause: Throwable? = null) :
    Exception("Biometric unlock could not open the vault. Use your pattern.", cause)

/**
 * The Keystore key of the biometric slot, spec §2.2 layout B (P4.7):
 * `vault.bio.v1`, AES-256-GCM for encrypt and decrypt, a **strong fingerprint
 * for every use**, **invalidated when a fingerprint is enrolled**, StrongBox
 * when the phone has it (falling back to the TEE on any `ProviderException`,
 * as §3.3 does), and the IV chosen by the Keystore. **API 28 and later
 * only**; no device-PIN fallback.
 *
 * "Biometrics is on" means this key exists (P4.7, decision 1). Stale states —
 * a key with no slot after a crash mid-enable, or after a repair — fail safely
 * at the next biometric attempt, and [afterPatternUnlock] cleans them up.
 *
 * The cipher dance a per-use key requires:
 * - **Enable:** [create], then [encryptCipher] → prompt → `vault.enableBiometric(sealWith(cipher))`.
 * - **Unlock:** `store.readFingerprintSlot()` → [decryptCipher] → prompt → [open] → `store.unlockWithFingerprint(plaintext)` (spec v2 §3.4).
 * - **Disable:** `vault.disableBiometric()`, then [delete].
 */
object BiometricKey {

    /** Spec §2.2. Reserved for this one use, like `vault.hw.v2`. */
    const val ALIAS = "vault.bio.v1"

    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    /**
     * True if this phone can offer biometric unlock: API 28+ and a strong
     * biometric enrolled. False, rather than a crash, if the app somehow lacks
     * `USE_BIOMETRIC`, as the device-test APK did on its first run.
     */
    fun isAvailable(context: Context): Boolean = try {
        availability(context)
    } catch (e: SecurityException) {
        false
    }

    private fun availability(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 ->
            context.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        Build.VERSION.SDK_INT == 29 ->
            @Suppress("DEPRECATION")
            (context.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)
        // API 28 has no BiometricManager; [create] fails if no fingerprint is enrolled.
        Build.VERSION.SDK_INT == 28 -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        else -> false
    }

    fun exists(alias: String = ALIAS): Boolean = keyStore().containsAlias(alias)

    /** Makes a fresh key, deleting any old one first (§2.2: a fresh key per enable). */
    @RequiresApi(28)
    fun create(alias: String = ALIAS) {
        delete(alias)
        try {
            generate(alias, strongBox = true)
        } catch (e: ProviderException) {
            // No usable StrongBox; as §3.3 does, leave nothing half-made and use the TEE.
            delete(alias)
            generate(alias, strongBox = false)
        }
    }

    fun delete(alias: String = ALIAS) {
        keyStore().deleteEntry(alias)
    }

    /**
     * An encrypting cipher for the prompt's `CryptoObject` when enabling.
     *
     * @throws BiometricKeyInvalidatedException if the key was invalidated.
     */
    fun encryptCipher(alias: String = ALIAS): Cipher = initCipher {
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(alias)) }
    }

    /**
     * A decrypting cipher for the prompt's `CryptoObject` when unlocking, set
     * to the slot's IV before the prompt, as a per-use key requires.
     *
     * @throws BiometricKeyInvalidatedException if the key was invalidated.
     */
    fun decryptCipher(input: FingerprintSlotInput, alias: String = ALIAS): Cipher = initCipher {
        Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(TAG_BITS, input.iv))
        }
    }

    /**
     * After the prompt authorised [cipher]: the sealer `UnlockedVaultV2.enableFingerprint`
     * takes. It gets slot 2's plaintext (`VMK ‖ area ‖ reserved`, owned and
     * wiped by the engine) and returns the IV and GCM output.
     */
    fun sealWith(cipher: Cipher): (ByteArray, ByteArray) -> Pair<ByteArray, ByteArray> = { plaintext, associatedData ->
        cipher.updateAAD(associatedData)
        cipher.iv to cipher.doFinal(plaintext)
    }

    /**
     * After the prompt authorised [cipher]: slot 2's plaintext, owned by the
     * caller, for `VaultStoreV2.unlockWithFingerprint`.
     *
     * @throws BiometricSlotDamagedException if the slot does not open (damage, a
     *   stale slot, or a key from before a repair); fall back to the pattern.
     */
    fun open(cipher: Cipher, input: FingerprintSlotInput): SecretBytes =
        try {
            cipher.updateAAD(input.associatedData)
            SecretBytes.adopt(cipher.doFinal(input.ciphertextAndTag))
        } catch (e: AEADBadTagException) {
            throw BiometricSlotDamagedException(e)
        }

    /** True if the key exists but can never be used again. Needs no prompt. */
    fun isInvalidated(alias: String = ALIAS): Boolean {
        if (!exists(alias)) return false
        return try {
            encryptCipher(alias)
            false
        } catch (e: BiometricKeyInvalidatedException) {
            true
        }
    }

    /**
     * Run after every pattern unlock (spec §2.2, P4.7 decision 1). If the key
     * was invalidated, or a biometric attempt this session ended in
     * [BiometricSlotDamagedException], slot 2 is cleared and the key deleted —
     * in that order (decision 2). Returns true if it cleaned up, so the app
     * can say biometrics was turned off.
     */
    fun afterPatternUnlock(vault: UnlockedVaultV2, biometricFailedThisSession: Boolean, alias: String = ALIAS): Boolean {
        if (!exists(alias)) return false
        if (!biometricFailedThisSession && !isInvalidated(alias)) return false
        vault.disableFingerprint()
        delete(alias)
        return true
    }

    private fun initCipher(block: () -> Cipher): Cipher =
        try {
            block()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw BiometricKeyInvalidatedException(e)
        }

    private fun key(alias: String): SecretKey =
        keyStore().getKey(alias, null) as? SecretKey ?: throw IllegalStateException("biometric unlock is not enabled")

    @RequiresApi(28)
    private fun generate(alias: String, strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
            }
            .setInvalidatedByBiometricEnrollment(true)
            .setIsStrongBoxBacked(strongBox)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(spec)
            generateKey()
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
}
