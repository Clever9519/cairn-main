package com.cairnlabs.core.crypto

/**
 * One line of the debug check page (P33.0b, Debug builds only): a fixed [name], whether it [passed], and numbers only.
 * **Never a value or a key byte** (rule 2): nothing here can hold one.
 *
 * @param status the `OSStatus` for a Keychain step; for an Enclave step 0, or on failure the code of [EnclaveCodes]'s
 *   `[domain, code]`; or one of [KeyCheck.THREW], [KeyCheck.NOT_RUN], [KeyCheck.MISMATCH].
 * @param domain an Enclave failure's [EnclaveCodes] domain; 0 otherwise.
 */
class KeyCheckResult(val name: String, val passed: Boolean, val status: Int, val domain: Int = 0) {

    /** What the page shows and the `-autoCheck` log prints: the name, passed or failed, and the numbers. */
    val line: String
        get() = "$name: ${if (passed) "passed" else "failed"} (${if (domain != 0) "$domain/$status" else "$status"})"

    override fun toString(): String = line
}

/**
 * The debug check of the iPhone's key pieces (P33.0b plan §1.B, items 1 and 2), run one after another on the vault's
 * worker by `IosDebugCheck`. A failure is reported and the checks after it still run; nothing throws out of [run].
 *
 * 1. **Keychain**: write, read back, overwrite, probe, delete one throwaway item under its own account [ACCOUNT], never a
 *    vault account. It is deleted at the end whatever happened.
 * 2. **Secure Enclave**: available, make a key, one key agreement with a throwaway public key, and again with the same
 *    key and candidates (same `j`, same `Z`). The wrapped key is held only here and wiped; nothing is stored.
 *
 * The throwaway public key is what an unlock gives the Enclave: [VaultCrypto.hwPointCandidates] of a random input, 128
 * x-coordinates that CryptoKit itself checks are on the curve (VAULT_FORMAT §25.1). No curve arithmetic of our own.
 *
 * **Wipes** every array it holds: the item's values, what the Keychain reads back, the wrapped key, the candidates, both
 * `Z`s, the random input.
 *
 * @param candidates the throwaway candidates; tests replace it.
 */
internal class KeyCheck(
    private val keychain: KeychainStore,
    private val enclave: EnclaveShim,
    private val candidates: () -> ByteArray = ::throwawayCandidates,
) {

    fun run(): List<KeyCheckResult> {
        val results = mutableListOf<KeyCheckResult>()
        checkKeychain(results)
        checkEnclave(results)
        return results
    }

    private fun checkKeychain(results: MutableList<KeyCheckResult>) {
        val first = VaultCrypto.randomBytes(VALUE_BYTES)
        val second = VaultCrypto.randomBytes(VALUE_BYTES)
        try {
            results += step(WRITE) {
                val status = keychain.write(ACCOUNT, first, KeychainCodes.PROTECTION_DEVICE_KEY)
                KeyCheckResult(WRITE, status == KeychainCodes.SUCCESS, status)
            }
            results += step(READ) { readBack(READ, first) }
            results += step(OVERWRITE) {
                val status = keychain.write(ACCOUNT, second, KeychainCodes.PROTECTION_DEVICE_KEY)
                if (status != KeychainCodes.SUCCESS) KeyCheckResult(OVERWRITE, false, status) else readBack(OVERWRITE, second)
            }
            results += step(PROBE) {
                val status = keychain.probe(ACCOUNT)
                KeyCheckResult(PROBE, status == KeychainCodes.SUCCESS, status)
            }
            results += step(DELETE) {
                val status = keychain.delete(ACCOUNT)
                if (status != KeychainCodes.SUCCESS) {
                    KeyCheckResult(DELETE, false, status)
                } else {
                    // Gone for certain: a probe after the delete finds nothing.
                    val after = keychain.probe(ACCOUNT)
                    KeyCheckResult(DELETE, after == KeychainCodes.ITEM_NOT_FOUND, after)
                }
            }
        } finally {
            // Whatever happened above. Not found counts as done.
            runCatching { keychain.delete(ACCOUNT) }
            VaultCrypto.wipe(first)
            VaultCrypto.wipe(second)
        }
    }

    /** Reads [ACCOUNT] and compares it with [expected]; the value read is wiped. */
    private fun readBack(name: String, expected: ByteArray): KeyCheckResult {
        val status = IntArray(1)
        val got = keychain.read(ACCOUNT, null, status)
        try {
            if (status[0] != KeychainCodes.SUCCESS || got == null) return KeyCheckResult(name, false, status[0])
            return if (got.contentEquals(expected)) {
                KeyCheckResult(name, true, status[0])
            } else {
                KeyCheckResult(name, false, MISMATCH)
            }
        } finally {
            got?.let(VaultCrypto::wipe)
        }
    }

    private fun checkEnclave(results: MutableList<KeyCheckResult>) {
        results += step(AVAILABLE) {
            val available = enclave.isAvailable()
            KeyCheckResult(AVAILABLE, available, 0)
        }
        var wrapped: ByteArray? = null
        var all: ByteArray? = null
        val z1 = ByteArray(Z_BYTES)
        val z2 = ByteArray(Z_BYTES)
        try {
            results += step(MAKE_KEY) {
                val failure = IntArray(2)
                val made = enclave.createKey(failure)
                wrapped = made
                when {
                    made == null -> KeyCheckResult(MAKE_KEY, false, failure[1], failure[0])
                    made.isEmpty() -> KeyCheckResult(MAKE_KEY, false, MISMATCH)
                    else -> KeyCheckResult(MAKE_KEY, true, 0)
                }
            }
            val key = wrapped?.takeIf { it.isNotEmpty() }
            if (key == null) {
                results += KeyCheckResult(AGREE, false, NOT_RUN)
                results += KeyCheckResult(AGREE_AGAIN, false, NOT_RUN)
                return
            }
            var firstJ = EnclaveCodes.FAILED
            results += step(AGREE) {
                val given = candidates()
                all = given
                val failure = IntArray(2)
                firstJ = enclave.agree(key, given, z1, failure)
                agreement(AGREE, firstJ, failure)
            }
            results += step(AGREE_AGAIN) {
                val given = all
                if (given == null || firstJ !in 0 until VaultCrypto.HW_POINT_CANDIDATES) {
                    return@step KeyCheckResult(AGREE_AGAIN, false, NOT_RUN)
                }
                val failure = IntArray(2)
                val j = enclave.agree(key, given, z2, failure)
                val answer = agreement(AGREE_AGAIN, j, failure)
                when {
                    !answer.passed -> answer
                    j == firstJ && z1.contentEquals(z2) -> answer
                    else -> KeyCheckResult(AGREE_AGAIN, false, MISMATCH) // the same key gave another answer
                }
            }
        } finally {
            wrapped?.let(VaultCrypto::wipe)
            all?.let(VaultCrypto::wipe)
            VaultCrypto.wipe(z1)
            VaultCrypto.wipe(z2)
        }
    }

    private fun agreement(name: String, j: Int, failure: IntArray): KeyCheckResult = when {
        j in 0 until VaultCrypto.HW_POINT_CANDIDATES -> KeyCheckResult(name, true, 0)
        j < 0 -> KeyCheckResult(name, false, failure[1], failure[0])
        else -> KeyCheckResult(name, false, MISMATCH) // a j out of range
    }

    /** Runs one step; if it throws, it is reported as [THREW], with no message (it could hold anything). */
    private inline fun step(name: String, block: () -> KeyCheckResult): KeyCheckResult =
        try {
            block()
        } catch (_: Exception) {
            KeyCheckResult(name, false, THREW)
        }

    companion object {
        /** The throwaway item's account. Not a vault account: never [KeychainCodes.ACCOUNT_DEVICE_KEY] or FACE_ID. */
        const val ACCOUNT = "debug-check"

        /** A step threw (the shims and the Keychain must not). Not an `OSStatus`. */
        const val THREW = Int.MIN_VALUE

        /** Not run: what it needs failed before it. */
        const val NOT_RUN = Int.MIN_VALUE + 1

        /** It answered, but not what was expected (another value read back, another `Z`, a `j` out of range). */
        const val MISMATCH = Int.MIN_VALUE + 2

        const val WRITE = "Keychain write"
        const val READ = "Keychain read"
        const val OVERWRITE = "Keychain overwrite"
        const val PROBE = "Keychain probe"
        const val DELETE = "Keychain delete"
        const val AVAILABLE = "Enclave available"
        const val MAKE_KEY = "Enclave make key"
        const val AGREE = "Enclave agree"
        const val AGREE_AGAIN = "Enclave agree again"

        private const val VALUE_BYTES = 32
        private const val Z_BYTES = 32

        /** [VaultCrypto.hwPointCandidates] of a random input, which is wiped. */
        private fun throwawayCandidates(): ByteArray {
            val input = VaultCrypto.randomBytes(VaultCrypto.HW_SECRET_INPUT_BYTES)
            try {
                return VaultCrypto.hwPointCandidates(input)
            } finally {
                VaultCrypto.wipe(input)
            }
        }
    }
}
