package com.cairnlabs.core.crypto

/**
 * Key material. The only type in this project that holds a key.
 *
 * CLAUDE.md security rule 2: key material lives in a [ByteArray] and is wiped on
 * lock, and never reaches a `String`, a log, a `Bundle`, saved state, an
 * exception message or a crash report. This class is how that rule is kept:
 *
 * - the bytes are private and are never returned by reference except through
 *   [use], which hands them to a block and nothing else;
 * - [close] overwrites them with `sodium_memzero` and marks the instance dead,
 *   so a use-after-close is an exception rather than a silent read of stale key
 *   material;
 * - [toString] prints the size and nothing else, so an accidental
 *   `"key is $key"` in a log statement or an exception message leaks nothing;
 * - [contentEquals] is constant-time.
 *
 * **It takes ownership of the array it is given.** The caller must not keep a
 * reference to it and must not read it afterwards. [of] copies for callers who
 * cannot give up ownership, and says so in its name.
 *
 * Read docs/VAULT_FORMAT.md §14 before trusting this class further than it goes:
 * it covers the key material *this* code controls. It cannot reach the copies
 * JNA makes for each native call, nor bytes a copying garbage collector leaves
 * behind at an old address. [VaultCryptoWipeTest] proves the part that is
 * reachable; the rest is documented rather than implied away.
 */
class SecretBytes private constructor(
    bytes: ByteArray?,
) : AutoCloseable {

    @kotlin.concurrent.Volatile
    private var bytes: ByteArray? = bytes

    /**
     * Makes [close] wait for every [use] in flight (P4.2). Without it, locking
     * the vault on one thread could wipe a key while another thread was
     * sealing with it, and an item key wrapped under a half-zeroed key is
     * unopenable for us and close to readable for anyone.
     */
    private val guard = UseGuard()

    /** Size in bytes. Readable after [close]; it is not secret. */
    val size: Int = bytes?.size ?: 0

    val isClosed: Boolean get() = bytes == null

    /**
     * Runs [block] with the raw bytes.
     *
     * The array passed in is the live one, not a copy, so [block] must not
     * retain it, must not mutate it, and must not pass it anywhere that outlives
     * the call. This is deliberately the only way to reach the bytes: it makes
     * every access to key material a visible, searchable call site.
     *
     * [close] on another thread waits for [block] to return before wiping. A
     * [use] that starts after [close] throws.
     */
    fun <R> use(block: (ByteArray) -> R): R = guard.shared { block(raw()) }

    /**
     * An independent copy, which the caller then owns and must wipe itself.
     *
     * Named to be awkward. Prefer [use]. Every call to this is one more copy of
     * a key on the heap that nothing will wipe automatically.
     */
    fun copyToUnmanagedByteArray(): ByteArray = guard.shared { raw().copyOf() }

    /** Constant-time comparison. Two closed instances are never equal. */
    fun contentEquals(other: SecretBytes): Boolean = guard.shared {
        other.guard.shared {
            val a = bytes
            val b = other.bytes
            a != null && b != null && VaultCrypto.constantTimeEquals(a, b)
        }
    }

    /**
     * Overwrites the bytes with zeroes via `sodium_memzero`. Idempotent.
     *
     * Waits for every [use] in flight on other threads first. Calling it from
     * inside this instance's own [use] is a bug — the block is still holding
     * the bytes — and throws instead of deadlocking or wiping under it.
     */
    override fun close() {
        check(!guard.heldSharedByCurrentThread) { "SecretBytes closed from inside its own use { }" }
        guard.exclusive {
            bytes?.let {
                VaultCrypto.wipe(it)
                bytes = null
            }
        }
    }

    /** Never prints the contents. See the class docs. */
    override fun toString(): String =
        "SecretBytes(size=$size, closed=$isClosed)"

    /**
     * Deliberately not implemented. A key is not a value to be compared with
     * `==` or put in a hash-based collection: [hashCode] would leak information
     * about the contents into a structure nothing wipes, and the default
     * identity [equals] would silently answer the wrong question. Use
     * [contentEquals].
     */
    override fun equals(other: Any?): Boolean =
        throw UnsupportedOperationException("Use contentEquals; see SecretBytes docs")

    override fun hashCode(): Int =
        throw UnsupportedOperationException("Use contentEquals; see SecretBytes docs")

    private fun raw(): ByteArray =
        bytes ?: throw IllegalStateException("SecretBytes has been closed and wiped")

    companion object {
        /**
         * Takes ownership of [bytes]. The caller must drop its reference.
         *
         * Used by [VaultCrypto] to adopt the array a libsodium call just
         * produced, with no copy — see the note on `asByteArray` in
         * [VaultCrypto].
         */
        fun adopt(bytes: ByteArray): SecretBytes = SecretBytes(bytes)

        /** Copies [bytes]. For callers that cannot give up ownership. */
        fun of(bytes: ByteArray): SecretBytes = SecretBytes(bytes.copyOf())

        /** [size] bytes from `randombytes_buf`. */
        fun random(size: Int): SecretBytes = SecretBytes(VaultCrypto.randomBytes(size))

        /** [size] zero bytes, to be filled in place through [use]. */
        fun zeroes(size: Int): SecretBytes = SecretBytes(ByteArray(size))
    }
}
