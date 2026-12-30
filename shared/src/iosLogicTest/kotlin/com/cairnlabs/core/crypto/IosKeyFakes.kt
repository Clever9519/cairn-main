package com.cairnlabs.core.crypto

/** True when every byte is 0: the tests' check that a buffer was wiped. */
internal fun ByteArray.allZero(): Boolean = all { it == 0.toByte() }

/** A key's bytes, copied out for a test to compare. */
internal fun SecretBytes.bytes(): ByteArray = use { it.copyOf() }

/**
 * [KeychainStore] in memory. Keeps its own copies; every array it hands out is recorded in [handedOut], so the tests
 * can check the caller wiped it.
 */
internal class FakeKeychain : KeychainStore {
    class Item(val value: ByteArray, val protection: Int)

    val items = mutableMapOf<String, Item>()
    val handedOut = mutableListOf<ByteArray>()
    val writes = mutableListOf<Pair<String, Int>>()
    val deletes = mutableListOf<String>()
    val contexts = mutableListOf<Any?>()
    var deleteAlls = 0

    /** A status to answer instead, per account, for read and probe. */
    val readStatus = mutableMapOf<String, Int>()
    var writeStatus = KeychainCodes.SUCCESS

    override fun read(account: String, authContext: Any?, statusOut: IntArray): ByteArray? {
        contexts += authContext
        readStatus[account]?.let { statusOut[0] = it; return null }
        val item = items[account] ?: run { statusOut[0] = KeychainCodes.ITEM_NOT_FOUND; return null }
        statusOut[0] = KeychainCodes.SUCCESS
        return item.value.copyOf().also { handedOut += it }
    }

    override fun write(account: String, value: ByteArray, protection: Int): Int {
        writes += account to protection
        if (writeStatus != KeychainCodes.SUCCESS) return writeStatus
        items[account] = Item(value.copyOf(), protection)
        return KeychainCodes.SUCCESS
    }

    override fun probe(account: String): Int =
        readStatus[account] ?: if (account in items) KeychainCodes.SUCCESS else KeychainCodes.ITEM_NOT_FOUND

    override fun delete(account: String): Int {
        deletes += account
        return if (items.remove(account) != null) KeychainCodes.SUCCESS else KeychainCodes.ITEM_NOT_FOUND
    }

    override fun deleteAll(): Int {
        deleteAlls++
        items.clear()
        return KeychainCodes.SUCCESS
    }
}

/**
 * [EnclaveShim] standing in for CryptoKit. It does no curve maths: a candidate counts as "valid" when its first byte
 * is even (about half, as on the curve), and `Z` is a keyed hash of `c_j` under a fixed "private key". So one input
 * always gives one `Z`, as the Enclave does. Records the live buffers it was given, to check they are wiped.
 */
internal class FakeEnclave : EnclaveShim {
    private val d = ByteArray(32) { (it * 11 + 5).toByte() }

    var available = true
    var keysMade = 0
    var createFailure: Pair<Int, Int>? = null

    /** Fail every agree with this `[domain, code]`. */
    var agreeFailure: Pair<Int, Int>? = null

    /** Answer this `j` instead of the right one (after writing `Z`). */
    var forcedJ: Int? = null

    /** Throw from agree, after writing `Z`. */
    var throwAfterZ = false

    /** Report a failure but write `Z` first (a broken shim). */
    var failAfterZ = false

    var calls = 0
    var lastJ = -1
    val wrappedSeen = mutableListOf<ByteArray>()
    val candidateBuffers = mutableListOf<ByteArray>()
    val candidatesAtCall = mutableListOf<ByteArray>()
    val zBuffers = mutableListOf<ByteArray>()

    /** The wrapped form this fake makes: not secret, but recognisable. */
    fun wrapped(): ByteArray = ByteArray(40) { (it + 100).toByte() }

    fun zFor(cj: ByteArray): ByteArray = SecretBytes.of(d).closing { VaultCrypto.keyedHash(cj, it).bytes() }

    override fun isAvailable(): Boolean = available

    override fun createKey(failureOut: IntArray): ByteArray? {
        createFailure?.let { failureOut[0] = it.first; failureOut[1] = it.second; return null }
        keysMade++
        return wrapped()
    }

    override fun agree(wrappedKey: ByteArray, candidates: ByteArray, zOut: ByteArray, failureOut: IntArray): Int {
        calls++
        wrappedSeen += wrappedKey
        candidateBuffers += candidates
        candidatesAtCall += candidates.copyOf()
        zBuffers += zOut
        agreeFailure?.let { failureOut[0] = it.first; failureOut[1] = it.second; return EnclaveCodes.FAILED }
        if (!wrappedKey.contentEquals(wrapped())) {
            failureOut[0] = EnclaveCodes.DOMAIN_CRYPTOKIT
            failureOut[1] = 1
            return EnclaveCodes.FAILED
        }
        var j = -1
        for (i in 0 until VaultCrypto.HW_POINT_CANDIDATES) {
            if (j < 0 && (candidates[i * 32].toInt() and 1) == 0) j = i
        }
        if (j < 0) {
            failureOut[0] = EnclaveCodes.DOMAIN_NO_VALID_POINT
            return EnclaveCodes.FAILED
        }
        val z = zFor(candidates.copyOfRange(j * 32, j * 32 + 32))
        z.copyInto(zOut)
        VaultCrypto.wipe(z)
        lastJ = j
        if (throwAfterZ) throw IllegalStateException("shim threw")
        if (failAfterZ) {
            failureOut[0] = EnclaveCodes.DOMAIN_OTHER
            return EnclaveCodes.FAILED
        }
        return forcedJ ?: j
    }
}

/**
 * [AesGcmShim] standing in for CryptoKit's AES-GCM, in common code: a keyed-hash stream and a 16-byte keyed-hash tag.
 * Not AES; it only has to seal, refuse a wrong key or a changed byte, and let the tests see the buffers.
 */
internal class FakeAesGcm : AesGcmShim {
    var sealStatus = AesGcmCodes.OK
    var openStatus: Int? = null

    /** Leave the IV all zeros, as a shim that wrote none would. */
    var zeroIv = false
    val keysSeen = mutableListOf<ByteArray>()

    override fun seal(key: ByteArray, plaintext: ByteArray, associatedData: ByteArray, ivOut: ByteArray, sealedOut: ByteArray): Int {
        keysSeen += key
        if (sealStatus != AesGcmCodes.OK) return sealStatus
        if (!zeroIv) VaultCrypto.randomBytes(12).copyInto(ivOut)
        val stream = stream(key, ivOut, plaintext.size)
        for (i in plaintext.indices) sealedOut[i] = (plaintext[i].toInt() xor stream[i].toInt()).toByte()
        tag(key, ivOut, associatedData, sealedOut.copyOf(plaintext.size)).copyInto(sealedOut, plaintext.size)
        return AesGcmCodes.OK
    }

    override fun open(key: ByteArray, iv: ByteArray, sealed: ByteArray, associatedData: ByteArray, plainOut: ByteArray): Int {
        keysSeen += key
        openStatus?.let { return it }
        val n = sealed.size - 16
        if (!tag(key, iv, associatedData, sealed.copyOf(n)).contentEquals(sealed.copyOfRange(n, sealed.size))) {
            return AesGcmCodes.AUTHENTICATION_FAILED
        }
        val stream = stream(key, iv, n)
        for (i in 0 until n) plainOut[i] = (sealed[i].toInt() xor stream[i].toInt()).toByte()
        return AesGcmCodes.OK
    }

    private fun stream(key: ByteArray, iv: ByteArray, size: Int): ByteArray =
        SecretBytes.of(key).closing { VaultCrypto.keyedHash(byteArrayOf(1) + iv, it, size).bytes() }

    private fun tag(key: ByteArray, iv: ByteArray, ad: ByteArray, ct: ByteArray): ByteArray =
        SecretBytes.of(key).closing { VaultCrypto.keyedHash(byteArrayOf(2) + iv + ad + ct, it, 16).bytes() }
}
