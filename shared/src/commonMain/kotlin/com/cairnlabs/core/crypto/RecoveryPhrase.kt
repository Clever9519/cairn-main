package com.cairnlabs.core.crypto

/**
 * A 12-word recovery phrase: docs/VAULT_FORMAT.md §3.4.
 *
 * **The secret is the 16 bytes of entropy, not the words.** The words are BIP-39's
 * encoding of those bytes for pen and paper: 128 bits of entropy plus a 4-bit
 * checksum (the top 4 bits of SHA-256 over the entropy), split into twelve
 * 11-bit indices into the official English list. [deriveRecoveryKey] runs
 * Argon2id over the raw entropy, so there is no text normalisation question and
 * no `String` holding key material.
 *
 * **This is not a BIP-39 wallet seed.** The wordlist and checksum are BIP-39's;
 * the derivation deliberately is not (no PBKDF2-HMAC-SHA512). A wallet cannot
 * import this phrase and a wallet's phrase cannot open a vault. A test pins
 * that, so nobody later "fixes" it into compatibility.
 *
 * Holds the entropy in [SecretBytes] and wipes it on [close]. The words are
 * handed out as references to the wordlist's own strings, so showing a phrase
 * creates no new string that contains it. Parsing reads the caller's characters
 * in place for the same reason. What the UI does with them afterwards (P5.2) is
 * its own responsibility.
 */
class RecoveryPhrase private constructor(
    private val entropy: SecretBytes,
) : AutoCloseable {

    val isClosed: Boolean get() = entropy.isClosed

    /**
     * The twelve words, in order, to show the user once at vault creation.
     *
     * Each element is the wordlist's own `String` instance, not a copy. The list
     * itself still says which words, in which order, so do not keep it longer
     * than the screen that shows it.
     */
    fun words(): List<String> {
        val indices = wordIndices()
        try {
            return List(WORD_COUNT) { Bip39EnglishWordlist.words[indices[it]] }
        } finally {
            indices.fill(0)
        }
    }

    /**
     * The recovery key of spec §3.4:
     * `crypto_pwhash(passwd = entropy(16), salt = recovery_salt, ...)`.
     *
     * Goes through [VaultCrypto.deriveKeyFromPassword], so the §2.1 bounds are
     * enforced before anything is allocated.
     */
    fun deriveRecoveryKey(recoverySalt: ByteArray, parameters: Argon2idParameters): SecretBytes =
        deriveRecoveryKey(recoverySalt, parameters.opsLimit, parameters.memLimit)

    /**
     * The same, with the parameters as read from a header. The §2.1 bounds are
     * enforced by [VaultCrypto.deriveKeyFromPassword] before any allocation.
     */
    fun deriveRecoveryKey(recoverySalt: ByteArray, opsLimit: Long, memLimit: Long): SecretBytes =
        entropy.use { bytes ->
            VaultCrypto.deriveKeyFromPassword(
                password = bytes,
                salt = recoverySalt,
                opsLimit = opsLimit,
                memLimit = memLimit,
            )
        }

    /**
     * [deriveRecoveryKey] without the §2.1 bounds, for the test vectors only
     * (§12 uses parameters far below the floor so the suite is fast). `internal`
     * so production code in other modules cannot reach it.
     */
    internal fun deriveRecoveryKeyUnbounded(recoverySalt: ByteArray, opsLimit: Long, memLimit: Long): SecretBytes {
        require(recoverySalt.size == VaultCrypto.SALT_BYTES) { "salt must be 16 bytes" }
        return entropy.use { bytes ->
            VaultCrypto.argon2idUnbounded(bytes, recoverySalt, opsLimit, memLimit, VaultCrypto.KEY_BYTES)
        }
    }

    /** Runs [block] with the raw entropy. For tests and test vectors only. */
    internal fun <R> useEntropy(block: (ByteArray) -> R): R = entropy.use(block)

    /**
     * A copy of the entropy, for the area's index to keep sealed (P19.1, spec §8.3 field 16) so the words can be
     * shown again later. The caller owns it and closes it (the manifest does, on lock).
     */
    fun entropyForIndex(): SecretBytes = entropy.use { SecretBytes.of(it) }

    /** Wipes the entropy. Idempotent. */
    override fun close() = entropy.close()

    /** Never prints the words. */
    override fun toString(): String = "RecoveryPhrase($WORD_COUNT words, closed=$isClosed)"

    /** Not a value type, for the same reasons as [SecretBytes.equals]. */
    override fun equals(other: Any?): Boolean =
        throw UnsupportedOperationException("RecoveryPhrase is not comparable; see SecretBytes")

    override fun hashCode(): Int =
        throw UnsupportedOperationException("RecoveryPhrase is not comparable; see SecretBytes")

    /** The twelve 11-bit indices: `entropy || checksum nibble`, read 11 bits at a time. */
    private fun wordIndices(): IntArray {
        val bits = ByteArray(ENTROPY_BYTES + 1)
        try {
            val hash = entropy.use { bytes ->
                bytes.copyInto(bits)
                VaultCrypto.sha256(bytes)
            }
            bits[ENTROPY_BYTES] = (hash[0].toInt() and CHECKSUM_MASK).toByte()
            VaultCrypto.wipe(hash)
            return IntArray(WORD_COUNT) { word -> readBits(bits, word * BITS_PER_WORD) }
        } finally {
            VaultCrypto.wipe(bits)
        }
    }

    companion object {
        const val WORD_COUNT = 12
        const val ENTROPY_BYTES = 16
        private const val BITS_PER_WORD = 11
        private const val CHECKSUM_MASK = 0xF0

        /** A new phrase from 16 bytes of `randombytes_buf` (spec §0). */
        fun generate(): RecoveryPhrase = RecoveryPhrase(SecretBytes.random(ENTROPY_BYTES))

        /**
         * Parses a phrase typed as one piece of text: words separated by any
         * whitespace, letter case ignored.
         *
         * @throws InvalidRecoveryPhraseException
         */
        fun parse(text: CharSequence): RecoveryPhrase {
            val starts = IntArray(WORD_COUNT)
            val ends = IntArray(WORD_COUNT)
            var count = 0
            var i = 0
            while (i < text.length) {
                while (i < text.length && text[i].isWhitespace()) i++
                if (i == text.length) break
                val start = i
                while (i < text.length && !text[i].isWhitespace()) i++
                if (count < WORD_COUNT) {
                    starts[count] = start
                    ends[count] = i
                }
                count++
            }
            if (count != WORD_COUNT) throw InvalidRecoveryPhraseException.wrongWordCount(count)
            val indices = IntArray(WORD_COUNT)
            try {
                for (w in 0 until WORD_COUNT) {
                    indices[w] = indexOfWord(text, starts[w], ends[w])
                    if (indices[w] < 0) throw InvalidRecoveryPhraseException.unknownWord(w + 1)
                }
                return fromIndices(indices)
            } finally {
                indices.fill(0)
                starts.fill(0)
                ends.fill(0)
            }
        }

        /**
         * Parses a phrase entered one word per field. Surrounding whitespace and
         * letter case are ignored.
         *
         * @throws InvalidRecoveryPhraseException
         */
        fun fromWords(words: List<CharSequence>): RecoveryPhrase {
            if (words.size != WORD_COUNT) {
                throw InvalidRecoveryPhraseException.wrongWordCount(words.size)
            }
            val indices = IntArray(WORD_COUNT)
            try {
                for (w in 0 until WORD_COUNT) {
                    val word = words[w]
                    var start = 0
                    var end = word.length
                    while (start < end && word[start].isWhitespace()) start++
                    while (end > start && word[end - 1].isWhitespace()) end--
                    indices[w] = indexOfWord(word, start, end)
                    if (indices[w] < 0) throw InvalidRecoveryPhraseException.unknownWord(w + 1)
                }
                return fromIndices(indices)
            } finally {
                indices.fill(0)
            }
        }

        /**
         * Whether [word] is in the BIP-39 English list, ignoring case and
         * surrounding whitespace. For the recovery screen in P5 to flag a typo
         * as soon as it is typed.
         */
        fun isWord(word: CharSequence): Boolean {
            var start = 0
            var end = word.length
            while (start < end && word[start].isWhitespace()) start++
            while (end > start && word[end - 1].isWhitespace()) end--
            return indexOfWord(word, start, end) >= 0
        }

        /** The words kept in an area's index (P19.1): a phrase from a copy of [stored], which stays the caller's. */
        fun fromIndex(stored: SecretBytes): RecoveryPhrase = stored.use { fromEntropy(it) }

        /** Takes a copy of [entropy]. For test vectors; production uses [generate]. */
        internal fun fromEntropy(entropy: ByteArray): RecoveryPhrase {
            require(entropy.size == ENTROPY_BYTES) {
                "entropy must be $ENTROPY_BYTES bytes, was ${entropy.size}"
            }
            return RecoveryPhrase(SecretBytes.of(entropy))
        }

        /** Packs twelve 11-bit indices back into entropy and checks the checksum. */
        private fun fromIndices(indices: IntArray): RecoveryPhrase {
            val bits = ByteArray(ENTROPY_BYTES + 1)
            val expected = ByteArray(1)
            val actual = ByteArray(1)
            var entropy: ByteArray? = null
            try {
                for (w in 0 until WORD_COUNT) writeBits(bits, w * BITS_PER_WORD, indices[w])
                entropy = bits.copyOf(ENTROPY_BYTES)
                val hash = VaultCrypto.sha256(entropy)
                expected[0] = (hash[0].toInt() and CHECKSUM_MASK).toByte()
                VaultCrypto.wipe(hash)
                actual[0] = (bits[ENTROPY_BYTES].toInt() and CHECKSUM_MASK).toByte()
                // Spec §0: every checksum comparison is sodium_memcmp.
                if (!VaultCrypto.constantTimeEquals(expected, actual)) {
                    throw InvalidRecoveryPhraseException.badChecksum()
                }
                val phrase = RecoveryPhrase(SecretBytes.adopt(entropy))
                entropy = null // now owned by the phrase
                return phrase
            } finally {
                VaultCrypto.wipe(bits)
                VaultCrypto.wipe(expected)
                VaultCrypto.wipe(actual)
                entropy?.let { VaultCrypto.wipe(it) }
            }
        }

        /**
         * Binary search of the sorted wordlist for `text[start until end]`,
         * folding ASCII upper case to lower case on the fly. Returns -1 when
         * absent. Allocates nothing, so the caller's word is never copied.
         */
        private fun indexOfWord(text: CharSequence, start: Int, end: Int): Int {
            if (start >= end) return -1
            val list = Bip39EnglishWordlist.words
            var low = 0
            var high = list.size - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val cmp = compareFolded(list[mid], text, start, end)
                when {
                    cmp < 0 -> low = mid + 1
                    cmp > 0 -> high = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        /** Compares a list word with a slice of input, input folded to ASCII lower case. */
        private fun compareFolded(word: String, text: CharSequence, start: Int, end: Int): Int {
            val length = end - start
            val shared = minOf(word.length, length)
            for (k in 0 until shared) {
                var c = text[start + k]
                if (c in 'A'..'Z') c += 'a' - 'A'
                if (word[k] != c) return word[k] - c
            }
            return word.length - length
        }

        /** Reads [BITS_PER_WORD] bits, most significant first, starting at bit [offset]. */
        private fun readBits(buffer: ByteArray, offset: Int): Int {
            var value = 0
            for (n in offset until offset + BITS_PER_WORD) {
                val bit = (buffer[n / 8].toInt() ushr (7 - n % 8)) and 1
                value = (value shl 1) or bit
            }
            return value
        }

        /** Writes [value]'s low [BITS_PER_WORD] bits, most significant first, at bit [offset]. */
        private fun writeBits(buffer: ByteArray, offset: Int, value: Int) {
            for (k in 0 until BITS_PER_WORD) {
                val bit = (value ushr (BITS_PER_WORD - 1 - k)) and 1
                val n = offset + k
                if (bit == 1) {
                    buffer[n / 8] = (buffer[n / 8].toInt() or (1 shl (7 - n % 8))).toByte()
                }
            }
        }
    }
}

/**
 * The words do not form a valid recovery phrase. The message is safe to show and
 * never contains a word: a mistyped word is usually one letter away from the
 * real one.
 *
 * @param position 1-based word number for [Reason.UNKNOWN_WORD], else null.
 */
class InvalidRecoveryPhraseException private constructor(
    val reason: Reason,
    val position: Int?,
    message: String,
) : Exception(message) {

    enum class Reason { WRONG_WORD_COUNT, UNKNOWN_WORD, BAD_CHECKSUM }

    internal companion object {
        fun wrongWordCount(count: Int) = InvalidRecoveryPhraseException(
            Reason.WRONG_WORD_COUNT,
            null,
            "A recovery phrase has ${RecoveryPhrase.WORD_COUNT} words; this has $count.",
        )

        fun unknownWord(position: Int) = InvalidRecoveryPhraseException(
            Reason.UNKNOWN_WORD,
            position,
            "Word $position is not in the recovery word list. Check its spelling.",
        )

        fun badChecksum() = InvalidRecoveryPhraseException(
            Reason.BAD_CHECKSUM,
            null,
            "Every word is valid, but they do not form a recovery phrase. " +
                "One may be wrong or out of order.",
        )
    }
}
