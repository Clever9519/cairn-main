package com.cairnlabs.core.crypto

import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/**
 * Reads one item container: docs/VAULT_FORMAT.md §5, enforcing every reader
 * obligation of §5.3.
 *
 * [open] checks the whole structure before decrypting anything: magic, version,
 * `chunk_size`, `item_id`, `plaintext_length` against the manifest, and the file
 * size against the length. Because the file size must be **exactly**
 * `128 + length + 16 × chunks`, trailing data (obligation 1) and truncation
 * (obligation 2) are both caught there, and every chunk's position and its
 * `is_last` flag follow from the length — which the last chunk's associated
 * data then authenticates. Editing the header's length to match a truncated
 * file therefore still fails: the new last chunk was sealed with `is_last = 0`.
 *
 * After that, [readChunk] gives random access for video seeking (P6.4) and
 * [readAll] streams the whole item. Every chunk is authenticated as it is read.
 *
 * Holds the unwrapped content key until [close].
 */
class ItemContainerReader private constructor(
    private val source: RandomAccessSource,
    private val kind: ItemKind,
    private val vaultId: ByteArray,
    private val itemId: ByteArray,
    private val noncePrefix: ByteArray,
    private val contentKey: SecretBytes,
    /** Verified against the manifest and the file size. */
    val plaintextLength: Long,
    val chunkCount: Int,
) : AutoCloseable {

    /** Plaintext bytes in chunk [index]: 65536, except possibly the last. */
    fun chunkLength(index: Int): Int {
        require(index in 0 until chunkCount) { "chunk $index out of range 0 until $chunkCount" }
        if (index < chunkCount - 1) return ItemContainerFormat.CHUNK_SIZE
        return (plaintextLength - index.toLong() * ItemContainerFormat.CHUNK_SIZE).toInt()
    }

    /**
     * Decrypts and returns chunk [index]. The caller owns the plaintext.
     *
     * @throws VaultTamperedException if the chunk does not authenticate.
     */
    fun readChunk(index: Int): ByteArray {
        val length = chunkLength(index)
        val sealed = ByteArray(length + VaultCrypto.TAG_BYTES)
        val position = ItemContainerFormat.HEADER_BYTES +
            index.toLong() * ItemContainerFormat.SEALED_CHUNK_BYTES
        source.readFully(position, sealed, 0, sealed.size)
        val plaintext = VaultCrypto.open(
            key = contentKey,
            nonce = VaultCrypto.chunkNonce(noncePrefix, index.toLong()),
            ciphertextAndTag = sealed,
            associatedData = VaultCrypto.chunkAssociatedData(
                kind = kind,
                vaultId = vaultId,
                itemId = itemId,
                chunkIndex = index.toLong(),
                isLast = index == chunkCount - 1,
                chunkSize = ItemContainerFormat.CHUNK_SIZE,
            ),
        )
        check(plaintext.size == length) { "chunk $index opened to the wrong length" }
        return plaintext
    }

    /**
     * Decrypts every chunk in order into [sink], wiping each plaintext chunk
     * once written. Returns the number of bytes written, which is always
     * [plaintextLength] (obligation 3's check against the chunks actually opened).
     */
    fun readAll(sink: ByteSink): Long {
        var total = 0L
        for (index in 0 until chunkCount) {
            val chunk = readChunk(index)
            try {
                sink.write(chunk, 0, chunk.size)
                total += chunk.size
            } finally {
                VaultCrypto.wipe(chunk)
            }
        }
        check(total == plaintextLength) { "opened $total bytes, expected $plaintextLength" }
        return total
    }

    /** Wipes the content key. */
    override fun close() = contentKey.close()

    companion object {

        /**
         * Validates the container in [source] and unwraps its content key.
         *
         * @param expectedItemId the id the manifest names; also the filename.
         * @param wrappingKey `file_key` or `thumb_key` per [ItemKind.wrappingSubKey].
         *   The caller keeps ownership.
         * @param expectedPlaintextLength the size recorded in the manifest. The
         *   container header is not authenticated on its own; the manifest's
         *   copy is, and that is what makes lying about the length useless.
         *   **Required for blobs.** May be null only for a thumbnail, because
         *   the manifest records no thumbnail size (§6.3); a thumbnail's single
         *   chunk is sealed with `is_last = 1` over its exact ciphertext, so its
         *   length is already fixed by that chunk's authentication.
         * @throws DamagedContainerException for a structural problem.
         * @throws VaultTamperedException if the content key does not unwrap.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun open(
            source: RandomAccessSource,
            kind: ItemKind,
            vaultId: ByteArray,
            expectedItemId: ByteArray,
            wrappingKey: SecretBytes,
            expectedPlaintextLength: Long?,
        ): ItemContainerReader {
            require(vaultId.size == VaultCrypto.VAULT_ID_BYTES) { "vault_id must be 16 bytes" }
            require(expectedItemId.size == VaultCrypto.ITEM_ID_BYTES) { "item_id must be 16 bytes" }
            require(expectedPlaintextLength == null || expectedPlaintextLength >= 0) {
                "expected length must not be negative"
            }
            require(expectedPlaintextLength != null || kind.singleChunk) {
                "a blob must be checked against the manifest's size (spec §5.3)"
            }
            val f = ItemContainerFormat
            fun damaged(reason: DamagedContainerException.Reason): Nothing =
                throw DamagedContainerException(reason)

            if (source.size < f.HEADER_BYTES) damaged(DamagedContainerException.Reason.TRUNCATED_HEADER)
            val header = ByteArray(f.HEADER_BYTES)
            source.readFully(0, header, 0, header.size)

            if (!header.copyOf(f.MAGIC.size).contentEquals(f.MAGIC)) {
                damaged(DamagedContainerException.Reason.BAD_MAGIC)
            }
            val minReader = header[f.OFFSET_MIN_READER_VERSION].toInt() and 0xFF
            if (minReader > f.READER_VERSION) {
                throw UnsupportedFormatVersionException(minReader, f.READER_VERSION)
            }
            // blob_version and the reserved bytes are ignored (spec §0).

            if (VaultCrypto.readU32(header, f.OFFSET_CHUNK_SIZE) != f.CHUNK_SIZE.toLong()) {
                damaged(DamagedContainerException.Reason.BAD_CHUNK_SIZE)
            }
            val itemId = header.copyOfRange(f.OFFSET_ITEM_ID, f.OFFSET_ITEM_ID + VaultCrypto.ITEM_ID_BYTES)
            if (!VaultCrypto.constantTimeEquals(itemId, expectedItemId)) {
                damaged(DamagedContainerException.Reason.WRONG_ITEM_ID)
            }

            // Obligation 3, against the manifest.
            val plaintextLength = VaultCrypto.readU64(header, f.OFFSET_PLAINTEXT_LENGTH)
            if (plaintextLength < 0 || (expectedPlaintextLength != null && plaintextLength != expectedPlaintextLength)) {
                damaged(DamagedContainerException.Reason.LENGTH_MISMATCH)
            }
            if (plaintextLength > f.MAX_PLAINTEXT_LENGTH) {
                damaged(DamagedContainerException.Reason.TOO_MANY_CHUNKS)
            }
            val chunkCount = f.chunkCount(plaintextLength)
            if (kind.singleChunk && chunkCount > 1) {
                damaged(DamagedContainerException.Reason.TOO_MANY_CHUNKS)
            }

            // Obligations 1 and 2: exactly the right number of bytes, no more, no fewer.
            if (source.size != f.containerSize(plaintextLength)) {
                damaged(DamagedContainerException.Reason.WRONG_SIZE)
            }

            val keyNonce = header.copyOfRange(f.OFFSET_KEY_NONCE, f.OFFSET_KEY_NONCE + VaultCrypto.NONCE_BYTES)
            val wrappedKey = header.copyOfRange(
                f.OFFSET_WRAPPED_CONTENT_KEY,
                f.OFFSET_WRAPPED_CONTENT_KEY + f.WRAPPED_CONTENT_KEY_BYTES,
            )
            val contentKey = VaultCrypto.unwrapKey(
                wrappingKey = wrappingKey,
                nonce = keyNonce,
                wrapped = wrappedKey,
                associatedData = VaultCrypto.contentKeyAssociatedData(kind, vaultId, itemId),
            )
            return ItemContainerReader(
                source = source,
                kind = kind,
                vaultId = vaultId.copyOf(),
                itemId = itemId,
                noncePrefix = header.copyOfRange(
                    f.OFFSET_NONCE_PREFIX,
                    f.OFFSET_NONCE_PREFIX + VaultCrypto.NONCE_PREFIX_BYTES,
                ),
                contentKey = contentKey,
                plaintextLength = plaintextLength,
                chunkCount = chunkCount.toInt(),
            )
        }
    }
}
