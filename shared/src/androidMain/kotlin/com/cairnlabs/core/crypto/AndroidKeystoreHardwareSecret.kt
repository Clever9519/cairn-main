package com.cairnlabs.core.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * The hardware secret of docs/VAULT_FORMAT.md §3.3 on Android: a non-exportable
 * Keystore HMAC-SHA256 key at alias `vault.hw.v2`.
 *
 * - **StrongBox first** on API 28+, falling back to the TEE when StrongBox
 *   generation fails in any way (any `ProviderException`, of which
 *   `StrongBoxUnavailableException` is one; finding N-13). minSdk is 26, so
 *   26–27 is TEE-only.
 * - **Unusable while the phone is locked** on API 28+
 *   (`setUnlockedDeviceRequired`, finding N-3): code running as this app
 *   cannot guess patterns overnight while the owner sleeps; only while the
 *   phone is unlocked. Reversed from P4.1, which declined it.
 * - **No user authentication** (§3.3): the key is an input to the unlock itself,
 *   so it must work before the user has authenticated anything in the app.
 * - **Never recreated behind the caller's back.** [existing] throws if the key is
 *   gone; only [getOrCreate], at vault creation, makes one.
 * - **Failures are sorted** into gone ([HardwareSecretUnavailableException])
 *   and try again ([HardwareSecretTemporarilyUnavailableException]); a locked
 *   phone is the second. See [KeystoreFailures].
 *
 * The alias is reserved for this one computation (§3.3).
 */
class AndroidKeystoreHardwareSecret private constructor(
    private val alias: String,
) : HardwareSecret {

    override val securityLevel: HardwareSecurityLevel
        get() = levelOf(loadKey())

    override fun compute(input: ByteArray): SecretBytes {
        val key = loadKey()
        val mac = try {
            Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256).apply { init(key) }
        } catch (e: Exception) {
            throw classify(e)
        }
        return try {
            SecretBytes.adopt(mac.doFinal(input))
        } catch (e: Exception) {
            throw classify(e)
        }
    }

    private fun loadKey(): SecretKey {
        val key = try {
            keyStore().getKey(alias, null)
        } catch (e: Exception) {
            throw classify(e)
        }
        // Absent: deleted, or the Keystore was cleared. That is permanent.
        return key as? SecretKey ?: throw HardwareSecretUnavailableException()
    }

    override fun toString(): String = "AndroidKeystoreHardwareSecret($alias)"

    companion object {
        /**
         * Spec §3.3. Reserved for this computation; any other use takes a new
         * alias. `vault.hw.v1` (no `setUnlockedDeviceRequired`) is retired and
         * never reused; only test builds created it.
         */
        const val ALIAS = "vault.hw.v2"

        private const val PROVIDER = "AndroidKeyStore"
        private const val KEY_BITS = 256

        /**
         * At vault creation: the key at [alias], made now if it does not exist.
         * An existing key is reused — the HMAC input includes `vault_id`, so one
         * device key serves any vault safely.
         */
        fun getOrCreate(alias: String = ALIAS): AndroidKeystoreHardwareSecret {
            if (!contains(alias)) generate(alias)
            return AndroidKeystoreHardwareSecret(alias)
        }

        /**
         * At unlock: the key at [alias], which must already exist.
         *
         * @throws HardwareSecretUnavailableException if it does not.
         * @throws HardwareSecretTemporarilyUnavailableException if the Keystore could not say.
         */
        fun existing(alias: String = ALIAS): AndroidKeystoreHardwareSecret {
            if (!contains(alias)) throw HardwareSecretUnavailableException()
            return AndroidKeystoreHardwareSecret(alias)
        }

        /** Deletes the key. For a full vault wipe, and for tests. */
        fun delete(alias: String = ALIAS) {
            keyStore().deleteEntry(alias)
        }

        private fun contains(alias: String): Boolean =
            try {
                keyStore().containsAlias(alias)
            } catch (e: Exception) {
                throw classify(e)
            }

        private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

        private fun classify(e: Exception): Exception =
            KeystoreFailures.classify(e, isTemporary = ::isTemporary, isPermanent = ::isPermanent)

        /**
         * A locked phone: `UserNotAuthenticatedException` on older Keystores; on
         * Keystore 2 a generic `InvalidKeyException` whose cause says "Device
         * locked" and requires user authentication (seen on both test phones).
         */
        private fun isTemporary(e: Throwable): Boolean {
            if (e is UserNotAuthenticatedException) return true
            if (Build.VERSION.SDK_INT >= 33 && e is android.security.KeyStoreException) {
                return e.requiresUserAuthentication() || e.isTransientFailure
            }
            return false
        }

        private fun isPermanent(e: Throwable): Boolean {
            if (e is KeyPermanentlyInvalidatedException) return true
            if (Build.VERSION.SDK_INT >= 33 && e is android.security.KeyStoreException) {
                return e.numericErrorCode == android.security.KeyStoreException.ERROR_KEY_DOES_NOT_EXIST
            }
            return false
        }

        private fun generate(alias: String) {
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    generate(alias, strongBox = true)
                    return
                } catch (e: ProviderException) {
                    // No usable StrongBox (N-13: some phones throw a plain
                    // ProviderException rather than StrongBoxUnavailableException).
                    // Leave nothing half-made behind, then use the TEE.
                    if (keyStore().containsAlias(alias)) keyStore().deleteEntry(alias)
                }
            }
            generate(alias, strongBox = false)
        }

        private fun generate(alias: String, strongBox: Boolean) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(KEY_BITS)
                .apply {
                    if (Build.VERSION.SDK_INT >= 28) {
                        setUnlockedDeviceRequired(true)
                        if (strongBox) setIsStrongBoxBacked(true)
                    }
                }
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER).apply {
                init(spec)
                generateKey()
            }
        }

        private fun levelOf(key: SecretKey): HardwareSecurityLevel {
            val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER)
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= 31) {
                return when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> HardwareSecurityLevel.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> HardwareSecurityLevel.TRUSTED_ENVIRONMENT
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> HardwareSecurityLevel.SOFTWARE
                    else -> HardwareSecurityLevel.SECURE_HARDWARE
                }
            }
            @Suppress("DEPRECATION")
            return if (info.isInsideSecureHardware) HardwareSecurityLevel.SECURE_HARDWARE else HardwareSecurityLevel.SOFTWARE
        }
    }
}
