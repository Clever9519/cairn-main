package com.cairnlabs.core.crypto

/*
 * The three small interfaces the iPhone's key code stands on (P33.4 plan §1). Swift implements the first two (CryptoKit
 * is Swift-only), `iosMain` the third (Security framework C calls). The rules that use them are plain Kotlin here, so
 * the PC tests them with fakes.
 *
 * Kept implementable from the framework's exported header: plain `ByteArray`, `IntArray` and `Int` in and out, no
 * Kotlin-only types. **Buffers that hold key material are the caller's**: an implementation writes into the ones it is
 * given, keeps no reference, and overwrites every buffer of its own with zeros before returning. A returned `ByteArray` is
 * a new array that the caller owns and wipes. None of these may throw: every failure is a status code.
 */

/**
 * The Secure Enclave key agreement of VAULT_FORMAT §25.1 and §25.2, in Swift (`iosApp/CairnKeys/`). It never sees the
 * PIN, the input or `hardware_secret`: only the 128 candidates, and `Z` on its way out.
 */
interface EnclaveShim {

    /** `SecureEnclave.isAvailable`. A release build without one cannot keep a vault (§25.2); there is no fallback. */
    fun isAvailable(): Boolean

    /**
     * Makes a new key, `SecureEnclave.P256.KeyAgreement.PrivateKey` with `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`
     * and `.privateKeyUsage` only, no user presence (§25.2), and returns its `dataRepresentation` (the wrapped form,
     * useless off this phone's Enclave). Its public key is never read.
     *
     * @param failureOut two slots: on failure, `[domain, code]` from [EnclaveCodes]. Untouched on success.
     * @return the wrapped key, a new array, or null on failure ([EnclaveCodes.DOMAIN_NO_ENCLAVE] when there is none).
     */
    fun createKey(failureOut: IntArray): ByteArray?

    /**
     * One guess's Enclave call (§25.1). For every `i` in 0..127, builds `0x02 ‖ c_i` from [candidates] (`c_i` at
     * `i * 32`) in its own buffer and tries `P256.KeyAgreement.PublicKey(compressedRepresentation:)`, **all 128, with no
     * early exit**, keeping the first valid one as `j`. Then **one** `sharedSecretFromKeyAgreement` with the key
     * [wrappedKey] names, copies its 32 bytes into [zOut], wipes its own buffers and returns `j`.
     *
     * **Once `Z` exists it reports success; it never fails after it.** On failure [zOut] is left untouched (all zeros),
     * so the caller knows no guess was spent.
     *
     * @param wrappedKey the key's `dataRepresentation`, from the Keychain.
     * @param candidates [VaultCrypto.HW_POINT_CANDIDATES_BYTES] bytes.
     * @param zOut 32 bytes, zeros on entry.
     * @param failureOut two slots: on failure, `[domain, code]` from [EnclaveCodes]. Untouched on success.
     * @return `j`, 0..127, or [EnclaveCodes.FAILED]. No valid candidate is a failure with [EnclaveCodes.DOMAIN_NO_VALID_POINT].
     */
    fun agree(wrappedKey: ByteArray, candidates: ByteArray, zOut: ByteArray, failureOut: IntArray): Int
}

/** What [EnclaveShim] reports. The domain says where an error came from; the code is that source's own number. */
object EnclaveCodes {
    /** [EnclaveShim.agree]'s answer for any failure. */
    const val FAILED = -1

    /** None of the 128 candidates is a valid point (chance about 2^-128). Code 0. */
    const val DOMAIN_NO_VALID_POINT = 1

    /** `SecureEnclave.isAvailable` is false. Code 0. */
    const val DOMAIN_NO_ENCLAVE = 2

    /** A `CryptoKitError` other than `.underlyingCoreCryptoError`; the code is its `NSError` code. */
    const val DOMAIN_CRYPTOKIT = 3

    /** An error in `NSOSStatusErrorDomain`; the code is the `OSStatus`. */
    const val DOMAIN_OSSTATUS = 4

    /** A buffer of the wrong size was passed. Code 0. */
    const val DOMAIN_BAD_ARGUMENT = 5

    /** Any other error; the code is its `NSError` code, clamped to an `Int32`. */
    const val DOMAIN_OTHER = 6

    /** `CryptoKitError.underlyingCoreCryptoError(error:)`; the code is that inner number. */
    const val DOMAIN_CORECRYPTO = 7

    /** An error in `TKErrorDomain` (CryptoTokenKit, which serves the Secure Enclave key); the code is its `NSError` code. */
    const val DOMAIN_TOKENKIT = 8

    /** An error in `LAErrorDomain` (LocalAuthentication); the code is its `NSError` code. */
    const val DOMAIN_LOCALAUTH = 9
}

/**
 * AES-256-GCM from CryptoKit, for the Face ID and Touch ID slot only (iPhone rule 1; VAULT_FORMAT §25.3, layout B).
 * Every method returns an [AesGcmCodes] status.
 */
interface AesGcmShim {

    /**
     * `AES.GCM.seal` of [plaintext] under [key] (32 bytes) with [associatedData] and **a random 12-byte nonce** chosen
     * by CryptoKit, written to [ivOut] (12 bytes). The ciphertext and its 16-byte tag go to [sealedOut]
     * (`plaintext.size + 16` bytes).
     */
    fun seal(key: ByteArray, plaintext: ByteArray, associatedData: ByteArray, ivOut: ByteArray, sealedOut: ByteArray): Int

    /**
     * `AES.GCM.open` of [sealed] (ciphertext and 16-byte tag) under [key] (32 bytes), [iv] (12 bytes) and
     * [associatedData]. The plaintext goes to [plainOut] (`sealed.size - 16` bytes); on any failure [plainOut] is left
     * all zeros. A wrong tag is [AesGcmCodes.AUTHENTICATION_FAILED].
     */
    fun open(key: ByteArray, iv: ByteArray, sealed: ByteArray, associatedData: ByteArray, plainOut: ByteArray): Int
}

/** What [AesGcmShim] reports. */
object AesGcmCodes {
    const val OK = 0

    /** The tag did not match: the slot opens nothing under this key. */
    const val AUTHENTICATION_FAILED = -1

    /** A buffer of the wrong size was passed. */
    const val BAD_ARGUMENT = -2

    /** Anything else. */
    const val FAILED = -3
}

/**
 * The app's Keychain items, generic passwords (`kSecClassGenericPassword`), in `iosMain` (`IosKeychain`, P33.4 job C).
 * **Every item is "this device only" and `kSecAttrSynchronizable` false** (iPhone rule 2); [KeychainCodes] lists the
 * only two protections there are. Statuses are `OSStatus` values ([KeychainCodes] names the ones the rules look at).
 */
interface KeychainStore {

    /**
     * The value of [account], a new array the caller owns and wipes.
     *
     * @param authContext the `LAContext` that already passed Face ID (so iOS asks for no second face), or null.
     * @param statusOut one slot: the `OSStatus`, written on every call.
     * @return the value, or null when [statusOut] is not [KeychainCodes.SUCCESS].
     */
    fun read(account: String, authContext: Any?, statusOut: IntArray): ByteArray?

    /**
     * Saves [value] as [account] with [protection] ([KeychainCodes.PROTECTION_DEVICE_KEY] or
     * [KeychainCodes.PROTECTION_FACE_ID]), **replacing any item of that account**. Keeps no reference to [value].
     */
    fun write(account: String, value: ByteArray, protection: Int): Int

    /**
     * Whether [account] exists, **without any prompt** (an `LAContext` with `interactionNotAllowed`, no data returned).
     * [KeychainCodes.SUCCESS] or [KeychainCodes.INTERACTION_NOT_ALLOWED] means it exists;
     * [KeychainCodes.ITEM_NOT_FOUND] means it does not.
     */
    fun probe(account: String): Int

    /** Deletes [account]. [KeychainCodes.ITEM_NOT_FOUND] counts as done. */
    fun delete(account: String): Int

    /**
     * Deletes **every Keychain item of the app**, of every class, synchronisable or not (P33.4 decision 3): a first
     * launch with no vault, a full erase, the auto-wipe.
     */
    fun deleteAll(): Int
}

/** The Keychain's names and the statuses the rules look at (Security framework values). */
object KeychainCodes {
    /** The Enclave key's wrapped form (§25.2). */
    const val ACCOUNT_DEVICE_KEY = "vault.hw.ios.v1"

    /** The Face ID and Touch ID slot's AES-256 key (§25.3). */
    const val ACCOUNT_FACE_ID = "vault.bio.ios.v1"

    /** `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, no access control. */
    const val PROTECTION_DEVICE_KEY = 1

    /** `kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly` with access control `biometryCurrentSet`, no passcode fallback. */
    const val PROTECTION_FACE_ID = 2

    /**
     * `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, no access control (build 22): Google Drive's renewal key, read by
     * a background backup while the phone is locked. Never in iCloud or an iPhone backup; erasing the vault deletes it.
     */
    const val PROTECTION_AFTER_FIRST_UNLOCK = 3

    /** Google Drive's renewal key (build 22, P33.14b). */
    const val ACCOUNT_DRIVE_REFRESH = "drive.refresh.v1"

    const val SUCCESS = 0
    const val USER_CANCELED = -128
    const val AUTH_FAILED = -25293
    const val DUPLICATE_ITEM = -25299
    const val ITEM_NOT_FOUND = -25300
    const val INTERACTION_NOT_ALLOWED = -25308
}
