package com.cairnlabs.core.crypto

import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.AttemptCounter
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [IosEnclaveHardwareSecret] (P33.4 job B; VAULT_FORMAT §25.1, §25.2; SECURITY_REVIEW "P33.4 gate" R1–R4): the order of
 * steps, gone and temporary, the "before `Z`" rule, and the wipes on every path.
 */
class IosEnclaveHardwareSecretTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val input = ByteArray(VaultCrypto.HW_SECRET_INPUT_BYTES) { (it * 3 + 1).toByte() }
    private val keychain = FakeKeychain()
    private val enclave = FakeEnclave()
    private val key = IosHardwareKey(keychain, enclave)

    /** Step 4, watched: the `Z` and `c_j` it is given, and an optional failure after `Z`. */
    private class Derive(var fail: Boolean = false) : (ByteArray, ByteArray, ByteArray) -> SecretBytes {
        val zs = mutableListOf<ByteArray>()
        val cjs = mutableListOf<ByteArray>()
        override fun invoke(z: ByteArray, cj: ByteArray, input: ByteArray): SecretBytes {
            zs += z
            cjs += cj
            if (fail) throw IllegalStateException("after Z")
            return VaultCrypto.hardwareSecretP256(z, cj, input)
        }
    }

    private fun secret(derive: Derive = Derive()) = IosEnclaveHardwareSecret(keychain, enclave, derive)

    @Test
    fun theSecretIsMadeFromZAndTheFirstValidCandidate() {
        key.getOrCreate()
        val got = key.existing().compute(input).bytes()

        val all = VaultCrypto.hwPointCandidates(input)
        assertContentEquals(all, enclave.candidatesAtCall.single(), "the Enclave is given all 128 candidates")
        assertContentEquals(enclave.wrapped(), keychain.items.getValue(KeychainCodes.ACCOUNT_DEVICE_KEY).value)
        val j = enclave.lastJ
        val cj = all.copyOfRange(j * 32, j * 32 + 32)
        assertContentEquals(VaultCrypto.hardwareSecretP256(enclave.zFor(cj), cj, input).bytes(), got)

        assertContentEquals(got, key.existing().compute(input).bytes(), "one input, one secret")
        val other = input.copyOf().also { it[76] = (it[76] + 1).toByte() }
        assertFalse(got.contentEquals(key.existing().compute(other).bytes()), "another input, another secret")
        assertEquals(HardwareSecurityLevel.SECURE_HARDWARE, key.existing().securityLevel)
    }

    @Test
    fun aMissingItemIsGoneAndTheEnclaveIsNotAsked() {
        assertFailsWith<HardwareSecretUnavailableException> { secret().compute(input) }
        assertEquals(0, enclave.calls)
        assertEquals(0, enclave.keysMade, "never made by computing")
    }

    @Test
    fun anyOtherKeychainFailureIsTemporary() {
        key.getOrCreate()
        for (status in listOf(KeychainCodes.INTERACTION_NOT_ALLOWED, KeychainCodes.AUTH_FAILED, -34018, -1, 1)) {
            keychain.readStatus[KeychainCodes.ACCOUNT_DEVICE_KEY] = status
            assertFailsWith<HardwareSecretTemporarilyUnavailableException>("status $status") { secret().compute(input) }
        }
        assertEquals(0, enclave.calls, "nothing reaches the Enclave before the key is read")
    }

    @Test
    fun anEnclaveFailureBeforeZIsTemporaryWhileTheGoneListIsEmpty() {
        key.getOrCreate()
        val failures = listOf(
            EnclaveCodes.DOMAIN_NO_VALID_POINT to 0,
            EnclaveCodes.DOMAIN_CRYPTOKIT to 3,
            EnclaveCodes.DOMAIN_OSSTATUS to KeychainCodes.ITEM_NOT_FOUND,
            EnclaveCodes.DOMAIN_OTHER to 42,
            EnclaveCodes.DOMAIN_BAD_ARGUMENT to 0,
        )
        for (failure in failures) {
            enclave.agreeFailure = failure
            assertFailsWith<HardwareSecretTemporarilyUnavailableException>("$failure") { secret().compute(input) }
        }
    }

    @Test
    fun anythingThatFailsOnceZMayExistIsAGuessSpent() {
        key.getOrCreate()
        assertFailsWith<GuessSpentException>("step 4 failed") { secret(Derive(fail = true)).compute(input) }

        enclave.forcedJ = VaultCrypto.HW_POINT_CANDIDATES
        assertFailsWith<GuessSpentException>("j out of range") { secret().compute(input) }
        enclave.forcedJ = null

        enclave.throwAfterZ = true
        assertFailsWith<GuessSpentException>("the shim threw") { secret().compute(input) }
        enclave.throwAfterZ = false

        enclave.failAfterZ = true
        assertFailsWith<GuessSpentException>("a failure reported with Z written") { secret().compute(input) }
    }

    @Test
    fun everyBufferIsWipedOnEveryPath() {
        key.getOrCreate()
        val scenarios: List<Pair<String, () -> Unit>> = listOf(
            "success" to {},
            "keychain temporary" to { keychain.readStatus[KeychainCodes.ACCOUNT_DEVICE_KEY] = KeychainCodes.INTERACTION_NOT_ALLOWED },
            "no valid point" to { enclave.agreeFailure = EnclaveCodes.DOMAIN_NO_VALID_POINT to 0 },
            "j out of range" to { enclave.forcedJ = 200 },
            "shim threw" to { enclave.throwAfterZ = true },
            "failure with Z written" to { enclave.failAfterZ = true },
            "step 4 failed" to {},
        )
        for ((name, arrange) in scenarios) {
            keychain.readStatus.clear()
            keychain.handedOut.clear()
            enclave.agreeFailure = null
            enclave.forcedJ = null
            enclave.throwAfterZ = false
            enclave.failAfterZ = false
            enclave.candidateBuffers.clear()
            enclave.zBuffers.clear()
            arrange()
            val derive = Derive(fail = name == "step 4 failed")
            runCatching { secret(derive).compute(input).close() }
            assertTrue(keychain.handedOut.all { it.allZero() }, "$name: the wrapped key")
            assertTrue(enclave.candidateBuffers.all { it.allZero() }, "$name: the 128 candidates")
            assertTrue(enclave.zBuffers.all { it.allZero() }, "$name: Z")
            assertTrue(derive.zs.all { it.allZero() } && derive.cjs.all { it.allZero() }, "$name: Z and c_j as step 4 got them")
            if (name == "success" || name == "step 4 failed") {
                assertEquals(1, derive.cjs.size, "$name: step 4 ran")
                assertEquals(1, enclave.candidateBuffers.size, "$name: the Enclave was asked")
            }
        }
    }

    // ---- The count (AttemptCounter, the unlock screen's rule) --------------------------------------------------------

    private class Clock : LockoutClock {
        override fun sinceBootMs() = 10_000_000L
        override fun bootCount(): Long? = null
    }

    @Test
    fun aFailureBeforeZPutsTheCountBackAndOneAfterZKeepsIt() {
        val fs = MemoryFileSystem()
        AppVaults.phrase().use { VaultStoreV2(fs).create(AppVaults.pattern, it, key.getOrCreate(), AppVaults.PARAMETERS, AppVaults.PARAMETERS) }.lock()
        val store = VaultStoreV2(fs)
        val counter = AttemptCounter(store, Clock())
        fun failures() = (store.readAttempts() as AttemptsState.Known).failedAttempts
        fun guess(pattern: ByteArray, hw: HardwareSecret = key.existing()) = counter.guess { store.unlock(pattern, hw) }

        val opened = assertIs<AttemptCounter.Result.Opened<*>>(guess(AppVaults.pattern))
        (opened.value as UnlockedVaultV2).lock()
        assertIs<AttemptCounter.Result.Wrong>(guess(AppVaults.wrongPattern))
        assertEquals(1, failures())

        // Before Z: a locked phone, a key gone, the Enclave refusing. None is counted.
        keychain.readStatus[KeychainCodes.ACCOUNT_DEVICE_KEY] = KeychainCodes.INTERACTION_NOT_ALLOWED
        val locked = assertIs<AttemptCounter.Result.NotAGuess>(guess(AppVaults.wrongPattern))
        assertIs<HardwareSecretTemporarilyUnavailableException>(locked.cause)
        assertEquals(1, failures(), "a locked phone is not a guess")
        keychain.readStatus.clear()

        enclave.agreeFailure = EnclaveCodes.DOMAIN_NO_VALID_POINT to 0
        assertIs<HardwareSecretTemporarilyUnavailableException>(assertIs<AttemptCounter.Result.NotAGuess>(guess(AppVaults.wrongPattern)).cause)
        assertEquals(1, failures(), "the Enclave refusing is not a guess")
        enclave.agreeFailure = null

        val saved = keychain.items.remove(KeychainCodes.ACCOUNT_DEVICE_KEY)!!
        assertIs<HardwareSecretUnavailableException>(assertIs<AttemptCounter.Result.NotAGuess>(guess(AppVaults.pattern)).cause)
        assertEquals(1, failures(), "a key gone is not a guess")
        assertEquals(1, enclave.keysMade, "and no key is made at unlock")
        keychain.items[KeychainCodes.ACCOUNT_DEVICE_KEY] = saved

        // After Z: counted, even for the right PIN, and reported as no guess so the screen says "try again".
        val spent = assertIs<AttemptCounter.Result.NotAGuess>(guess(AppVaults.pattern, secret(Derive(fail = true))))
        assertIs<GuessSpentException>(spent.cause)
        assertEquals(2, failures(), "a failure after Z stays counted")
        assertEquals(2, spent.state.failedAttempts, "and the screen is shown the counted state")

        assertFailsWith<WrongCredentialException> { store.unlock(AppVaults.wrongPattern, key.existing()) }
    }
}
