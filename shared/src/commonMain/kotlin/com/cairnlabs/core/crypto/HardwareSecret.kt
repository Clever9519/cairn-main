package com.cairnlabs.core.crypto

/**
 * The device-bound secret of docs/VAULT_FORMAT.md §3.3: a keyed function whose
 * key never leaves the phone's secure hardware.
 *
 * On Android this is a non-exportable Keystore HMAC-SHA256 key
 * (`AndroidKeystoreHardwareSecret`). A future iOS app supplies its own; §3.3
 * records that iOS cannot yet match the property that every guess needs the
 * device.
 *
 * The format only ever sees the 32 bytes [compute] returns.
 */
interface HardwareSecret {

    /** Where the key actually lives, for Settings to show (P5.4). */
    val securityLevel: HardwareSecurityLevel

    /**
     * The keyed function over [input]. [input] contains `pattern_key`, so the
     * caller wipes it; the result is key material owned by the caller.
     *
     * @throws HardwareSecretUnavailableException if the key no longer exists.
     * @throws HardwareSecretTemporarilyUnavailableException if it exists but
     *   could not be used just now (phone locked, chip busy).
     */
    fun compute(input: ByteArray): SecretBytes
}

/** Where a hardware secret's key lives. */
enum class HardwareSecurityLevel {
    /** A separate secure chip (Android StrongBox). */
    STRONGBOX,

    /** The main processor's trusted execution environment. */
    TRUSTED_ENVIRONMENT,

    /** Secure hardware of a kind the platform does not say (Android before 12). */
    SECURE_HARDWARE,

    /** No secure hardware: emulators and some low-end phones. P5.4 warns about it. */
    SOFTWARE,
}

/**
 * The hardware key is gone — after a factory reset, or anything else that clears
 * the Keystore. The unlock slot can never open again on this phone (§3.3); only
 * the recovery phrase can.
 *
 * **This is not a wrong pattern** and must never count toward lockout (P5).
 * The key is never silently recreated: a new key would make the unlock slot
 * unopenable while looking exactly like a wrong guess.
 */
class HardwareSecretUnavailableException(cause: Throwable? = null) : Exception(
    "The hardware key that lets your pattern open this vault is no longer on this " +
        "phone (for example after a factory reset). Use your recovery phrase.",
    cause,
)

/**
 * The hardware key exists but could not be used just now: the phone is
 * locked (spec §3.3, `setUnlockedDeviceRequired`), the secure chip is busy,
 * or the Keystore reported an error it does not call permanent (finding
 * N-13). The app says "try again".
 *
 * **Not a wrong pattern** and never counted toward lockout, like
 * [HardwareSecretUnavailableException]. An error the Keystore does not
 * classify is treated as this one, not as the key being gone: retrying is
 * harmless, and the recovery phrase is always on offer anyway.
 */
class HardwareSecretTemporarilyUnavailableException(cause: Throwable? = null) : Exception(
    "The phone's secure hardware did not respond. Unlock the phone if it is locked, and try again.",
    cause,
)

/**
 * The hardware answered for this guess, then something after it failed (VAULT_FORMAT §25.1, SECURITY_REVIEW "P33.4
 * gate" (e)). On iPhone the Secure Enclave had already made `Z`, so whoever made the guess could have learnt from it:
 * **the guess stays counted** ([com.cairnlabs.core.unlock.AttemptCounter]), unlike the two exceptions above, which only
 * ever come before the hardware answered. Only the iPhone's hardware secret throws it; Android never does.
 */
class GuessSpentException(cause: Throwable? = null) : Exception(
    "The unlock could not finish. Try again.",
    cause,
)
