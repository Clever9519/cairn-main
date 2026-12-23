package com.cairnlabs.core.crypto

/**
 * The hardware secret of VAULT_FORMAT §25 on iPhone: a Secure Enclave P-256 key-agreement key, its wrapped form in the
 * Keychain as [KeychainCodes.ACCOUNT_DEVICE_KEY]. Made only by [IosHardwareKey.getOrCreate]; this class never makes one.
 *
 * [compute], in this order (P33.4 plan §2):
 * 1. Read the wrapped key. Absent: gone. Anything else: temporary ([EnclaveFailures.keychain]).
 * 2. [VaultCrypto.hwPointCandidates]: all 128 `c_i` in one buffer.
 * 3. [EnclaveShim.agree]: `j` and `Z`. A failure is sorted by [EnclaveFailures.enclave].
 * 4. [VaultCrypto.hardwareSecretP256] from `Z`, `c_j` and the input.
 *
 * **The "before `Z`" rule** (SECURITY_REVIEW "P33.4 gate" (e)): a failure in steps 1–3 throws the existing gone or
 * temporary exception, which [com.cairnlabs.core.unlock.AttemptCounter] does not count; nothing was learnt. **Anything that
 * fails once the Enclave may have made `Z`** throws [GuessSpentException], which stays counted: step 4 failing, a `j`
 * out of range, the shim throwing (it must not, so whether `Z` was made is unknown), or a failure reported with
 * `zOut` written (the shim broke its promise).
 *
 * **Wipes, on every path, in `finally`:** the wrapped key, the 128 candidates, `Z`, the `c_j` copy. The input is the
 * caller's ([com.cairnlabs.core.crypto.UnlockPath] wipes it).
 *
 * @param derive step 4; tests replace it to fail after `Z` and to see the buffers it is given.
 */
class IosEnclaveHardwareSecret internal constructor(
    private val keychain: KeychainStore,
    private val enclave: EnclaveShim,
    private val derive: (z: ByteArray, cj: ByteArray, input: ByteArray) -> SecretBytes,
) : HardwareSecret {

    constructor(keychain: KeychainStore, enclave: EnclaveShim) : this(keychain, enclave, VaultCrypto::hardwareSecretP256)

    /** A separate secure chip, but not Android's StrongBox: Settings shows "Secure hardware". */
    override val securityLevel: HardwareSecurityLevel get() = HardwareSecurityLevel.SECURE_HARDWARE

    override fun compute(input: ByteArray): SecretBytes {
        require(input.size == VaultCrypto.HW_SECRET_INPUT_BYTES) { "the hardware secret input is 77 bytes" }
        var wrapped: ByteArray? = null
        var candidates: ByteArray? = null
        val z = ByteArray(Z_BYTES)
        var cj: ByteArray? = null
        try {
            // 1. Before Z: gone or temporary, never counted.
            val status = IntArray(1)
            wrapped = keychain.read(KeychainCodes.ACCOUNT_DEVICE_KEY, null, status)
            if (wrapped == null || status[0] != KeychainCodes.SUCCESS) {
                throw EnclaveFailures.keychain(if (status[0] == KeychainCodes.SUCCESS) UNKNOWN_STATUS else status[0])
            }
            if (wrapped.isEmpty()) throw EnclaveFailures.keychain(UNKNOWN_STATUS)
            // 2. Still before Z: a failure here learnt nothing.
            candidates = VaultCrypto.hwPointCandidates(input)
            // 3. The Enclave call. From here Z may exist.
            val failure = IntArray(2)
            val j = try {
                enclave.agree(wrapped, candidates, z, failure)
            } catch (e: Exception) {
                throw GuessSpentException(e)
            }
            if (j < 0) {
                if (z.any { it != 0.toByte() }) throw GuessSpentException() // a failure with Z written: count it
                throw EnclaveFailures.enclave(failure[0], failure[1])
            }
            // 4. After Z: anything that fails stays counted.
            try {
                if (j >= VaultCrypto.HW_POINT_CANDIDATES) throw IllegalStateException("j out of range")
                cj = candidates.copyOfRange(j * C_BYTES, (j + 1) * C_BYTES)
                return derive(z, cj, input)
            } catch (e: Exception) {
                throw GuessSpentException(e)
            }
        } finally {
            wrapped?.let(VaultCrypto::wipe)
            candidates?.let(VaultCrypto::wipe)
            VaultCrypto.wipe(z)
            cj?.let(VaultCrypto::wipe)
        }
    }

    override fun toString(): String = "IosEnclaveHardwareSecret"

    private companion object {
        const val Z_BYTES = 32
        const val C_BYTES = 32

        /** A read that said success but gave nothing: not a status iOS has, so temporary. */
        const val UNKNOWN_STATUS = Int.MIN_VALUE
    }
}
