package com.cairnlabs.core.crypto

import java.security.UnrecoverableKeyException

/**
 * Sorts a Keystore failure into "the key is gone" or "try again" (spec §3.3,
 * finding N-13).
 *
 * - **Permanent** ([HardwareSecretUnavailableException]): only when the
 *   Keystore says so — the key cannot be recovered
 *   ([UnrecoverableKeyException]), or [isPermanent] recognises the error (on
 *   Android, `KeyPermanentlyInvalidatedException`, or a Keystore error saying
 *   the key does not exist). Only the recovery phrase helps.
 * - **Temporary** ([HardwareSecretTemporarilyUnavailableException]): anything
 *   [isTemporary] recognises (on Android, a locked phone), and **anything not
 *   known to be permanent**. Retrying costs nothing; wrongly saying the key is
 *   gone sends the user to the recovery phrase for no reason.
 *
 * **A plain `InvalidKeyException` is not permanent.** Found on both test
 * phones (P4.7 device run): with the phone locked, Android reports the
 * `setUnlockedDeviceRequired` refusal as a generic
 * `InvalidKeyException("Keystore operation failed")`, the real reason ("Device
 * locked") only in its cause. P4.R5 had treated every `InvalidKeyException` as
 * permanent, which would have told a user with a locked phone that their key
 * was gone.
 *
 * The whole cause chain is examined, since the Keystore wraps the real error.
 */
internal object KeystoreFailures {

    fun classify(
        failure: Throwable,
        isTemporary: (Throwable) -> Boolean,
        isPermanent: (Throwable) -> Boolean,
    ): Exception {
        val chain = generateSequence(failure) { it.cause }.take(MAX_DEPTH).toList()
        return when {
            chain.any(isTemporary) -> HardwareSecretTemporarilyUnavailableException(failure)
            chain.any { it is UnrecoverableKeyException || isPermanent(it) } -> HardwareSecretUnavailableException(failure)
            else -> HardwareSecretTemporarilyUnavailableException(failure)
        }
    }

    /** Guards against a cause chain that loops. */
    private const val MAX_DEPTH = 16
}
