package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [KeyCheck], the debug check page's Keychain and Enclave checks (P33.0b plan §1.B and §2): all pass; each failure is
 * reported with its number and the rest still run; the throwaway item is deleted even after a failure; only the
 * throwaway account is touched; nothing secret reaches the result text; every buffer is wiped.
 */
class KeyCheckTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val fake = FakeKeychain()
    private val keychain = Recording(fake)
    private val enclave = FakeEnclave()

    /** [FakeKeychain], also keeping the arrays it was given to write, to check the caller wiped them. */
    private class Recording(val inner: FakeKeychain) : KeychainStore by inner {
        val given = mutableListOf<ByteArray>()
        var throwOnRead = false
        var deleteStatus: Int? = null

        override fun write(account: String, value: ByteArray, protection: Int): Int {
            given += value
            return inner.write(account, value, protection)
        }

        override fun read(account: String, authContext: Any?, statusOut: IntArray): ByteArray? {
            if (throwOnRead) throw IllegalStateException("secret 0123456789abcdef")
            return inner.read(account, authContext, statusOut)
        }

        override fun delete(account: String): Int {
            val forced = deleteStatus
            if (forced != null) {
                inner.deletes += account
                return forced
            }
            return inner.delete(account)
        }
    }

    private val names = listOf(
        KeyCheck.WRITE, KeyCheck.READ, KeyCheck.OVERWRITE, KeyCheck.PROBE, KeyCheck.DELETE,
        KeyCheck.AVAILABLE, KeyCheck.MAKE_KEY, KeyCheck.AGREE, KeyCheck.AGREE_AGAIN,
    )

    private fun run(e: EnclaveShim = enclave): List<KeyCheckResult> = KeyCheck(keychain, e).run()

    private fun List<KeyCheckResult>.of(name: String) = single { it.name == name }

    /** The item is gone, no other account was touched, and every buffer the check held is wiped. */
    private fun assertCleanAfter() {
        assertFalse(KeyCheck.ACCOUNT in fake.items, "the throwaway item is deleted")
        assertTrue(fake.deletes.isNotEmpty() && fake.deletes.last() == KeyCheck.ACCOUNT, "deleted at the end")
        val accounts = fake.writes.map { it.first }.toSet() + fake.deletes.toSet()
        assertEquals(setOf(KeyCheck.ACCOUNT), accounts, "only the throwaway account")
        assertTrue(fake.writes.all { it.second == KeychainCodes.PROTECTION_DEVICE_KEY }, "this device only, no Face ID")
        assertEquals(0, fake.deleteAlls, "never every item")
        assertTrue(keychain.given.all { it.allZero() }, "the values written are wiped")
        assertTrue(fake.handedOut.all { it.allZero() }, "the values read back are wiped")
        assertTrue(enclave.wrappedSeen.all { it.allZero() }, "the wrapped key is wiped")
        assertTrue(enclave.candidateBuffers.all { it.allZero() }, "the candidates are wiped")
        assertTrue(enclave.zBuffers.all { it.allZero() }, "both Zs are wiped")
    }

    /** Only a known name, passed or failed, and numbers: no value, no key byte, no exception text. */
    private fun assertOnlyNamesAndNumbers(results: List<KeyCheckResult>) {
        val line = Regex("""^[A-Za-z ]+: (passed|failed) \((-?\d+/)?-?\d+\)$""")
        for (r in results) {
            assertTrue(r.name in names, r.name)
            assertTrue(line.matches(r.line), r.line)
            assertEquals(r.line, r.toString())
        }
    }

    @Test
    fun everyCheckPassesInOrder() {
        val results = run()

        assertEquals(names, results.map { it.name })
        assertTrue(results.all { it.passed }, results.toString())
        assertEquals(KeychainCodes.SUCCESS, results.of(KeyCheck.WRITE).status)
        assertEquals("Keychain write: passed (0)", results.of(KeyCheck.WRITE).line)
        assertEquals(1, enclave.keysMade)
        assertEquals(2, enclave.calls, "two agreements with the same key")
        assertContentEqualsCandidates()
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
        // Written, read back, overwritten: the second write replaced the first.
        assertEquals(2, fake.writes.size)
    }

    private fun assertContentEqualsCandidates() {
        val (a, b) = enclave.candidatesAtCall
        assertTrue(a.contentEquals(b), "the same candidates both times")
        assertEquals(VaultCrypto.HW_POINT_CANDIDATES_BYTES, a.size)
    }

    @Test
    fun aFailedWriteIsReportedWithItsNumberAndTheRestStillRun() {
        fake.writeStatus = -34018
        val results = run()

        assertEquals(names, results.map { it.name })
        assertEquals("Keychain write: failed (-34018)", results.of(KeyCheck.WRITE).line)
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, results.of(KeyCheck.READ).status)
        assertEquals(-34018, results.of(KeyCheck.OVERWRITE).status)
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, results.of(KeyCheck.PROBE).status)
        assertFalse(results.of(KeyCheck.DELETE).passed)
        assertTrue(names.drop(5).all { results.of(it).passed }, "the Enclave checks still run: $results")
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun aFailedReadStillDeletesTheItem() {
        fake.readStatus[KeyCheck.ACCOUNT] = KeychainCodes.INTERACTION_NOT_ALLOWED
        val results = run()

        assertTrue(results.of(KeyCheck.WRITE).passed)
        assertEquals(KeychainCodes.INTERACTION_NOT_ALLOWED, results.of(KeyCheck.READ).status)
        assertFalse(results.of(KeyCheck.READ).passed)
        assertTrue(names.drop(5).all { results.of(it).passed })
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun aThrowingKeychainIsReportedWithNoMessageAndTheItemIsStillDeleted() {
        keychain.throwOnRead = true
        val results = run()

        assertEquals(KeyCheck.THREW, results.of(KeyCheck.READ).status)
        assertEquals(KeyCheck.THREW, results.of(KeyCheck.OVERWRITE).status)
        assertTrue(results.of(KeyCheck.PROBE).passed, "the next step still runs")
        assertFalse(results.joinToString { it.line }.contains("secret"), "no exception text")
        assertTrue(names.drop(5).all { results.of(it).passed })
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun aFailedDeleteIsReportedAndTheItemIsDeletedAgainAtTheEnd() {
        keychain.deleteStatus = -25244
        val results = run()

        assertEquals("Keychain delete: failed (-25244)", results.of(KeyCheck.DELETE).line)
        assertEquals(2, fake.deletes.count { it == KeyCheck.ACCOUNT }, "the step's delete, then the final one")
        assertTrue(names.drop(5).all { results.of(it).passed })
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun aWrongValueReadBackIsAMismatch() {
        val lying = object : KeychainStore by keychain {
            override fun read(account: String, authContext: Any?, statusOut: IntArray): ByteArray? =
                keychain.read(account, authContext, statusOut)?.also { it[0] = (it[0] + 1).toByte() }
        }
        val results = KeyCheck(lying, enclave).run()

        assertEquals(KeyCheck.MISMATCH, results.of(KeyCheck.READ).status)
        assertEquals(KeyCheck.MISMATCH, results.of(KeyCheck.OVERWRITE).status)
        assertTrue(results.of(KeyCheck.PROBE).passed)
        assertCleanAfter()
    }

    @Test
    fun aFailedAgreementIsReportedWithItsDomainAndCode() {
        enclave.agreeFailure = EnclaveCodes.DOMAIN_CRYPTOKIT to 7
        val results = run()

        assertTrue(names.take(7).all { results.of(it).passed }, "the Keychain checks and the key still pass: $results")
        assertEquals("Enclave agree: failed (3/7)", results.of(KeyCheck.AGREE).line)
        assertEquals(KeyCheck.NOT_RUN, results.of(KeyCheck.AGREE_AGAIN).status)
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun noKeyMeansNoAgreementButEveryCheckIsListed() {
        enclave.available = false
        enclave.createFailure = EnclaveCodes.DOMAIN_NO_ENCLAVE to 0
        val results = run()

        assertEquals(names, results.map { it.name })
        assertEquals("Enclave available: failed (0)", results.of(KeyCheck.AVAILABLE).line)
        assertEquals("Enclave make key: failed (2/0)", results.of(KeyCheck.MAKE_KEY).line)
        assertEquals(KeyCheck.NOT_RUN, results.of(KeyCheck.AGREE).status)
        assertEquals(KeyCheck.NOT_RUN, results.of(KeyCheck.AGREE_AGAIN).status)
        assertEquals(0, enclave.calls)
        assertTrue(names.take(5).all { results.of(it).passed })
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun anotherAnswerTheSecondTimeIsAMismatch() {
        val changing = object : EnclaveShim by enclave {
            override fun agree(wrappedKey: ByteArray, candidates: ByteArray, zOut: ByteArray, failureOut: IntArray): Int {
                val j = enclave.agree(wrappedKey, candidates, zOut, failureOut)
                if (enclave.calls == 2) zOut[0] = (zOut[0] + 1).toByte()
                return j
            }
        }
        val results = run(changing)

        assertTrue(results.of(KeyCheck.AGREE).passed)
        assertEquals(KeyCheck.MISMATCH, results.of(KeyCheck.AGREE_AGAIN).status)
        assertCleanAfter()
    }

    @Test
    fun aThrowingEnclaveIsReportedAndEverythingIsWiped() {
        enclave.throwAfterZ = true
        val results = run()

        assertEquals(KeyCheck.THREW, results.of(KeyCheck.AGREE).status)
        assertEquals(KeyCheck.NOT_RUN, results.of(KeyCheck.AGREE_AGAIN).status)
        assertCleanAfter()
        assertOnlyNamesAndNumbers(results)
    }

    @Test
    fun theThrowawayCandidatesAreNewEachRunAndTheRightSize() {
        run()
        run()
        val calls = enclave.candidatesAtCall
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.size == VaultCrypto.HW_POINT_CANDIDATES_BYTES })
        assertFalse(calls[0].contentEquals(calls[2]), "a new random input each run")
    }

    @Test
    fun noValueOrKeyByteReachesTheText() {
        val results = run()
        val text = results.joinToString("\n") { it.line }
        // The values that existed: the candidates and Z (copied at the call), and the wrapped key.
        val secrets = enclave.candidatesAtCall + listOf(enclave.wrapped())
        for (bytes in secrets) {
            for (i in 0 until bytes.size - 3 step 4) {
                val hex = bytes.copyOfRange(i, i + 4).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
                assertFalse(text.contains(hex, ignoreCase = true), "no key bytes in the text")
            }
        }
        assertOnlyNamesAndNumbers(results)
    }
}
