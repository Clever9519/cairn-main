package com.cairnlabs.core.crypto

import com.cairnlabs.core.io.SeekableSink

/**
 * Writes one item container: docs/VAULT_FORMAT.md §5.
 *
 * Call [write] as often as needed, then [finish]. The writer holds at most one
 * 64 KiB chunk of plaintext, which is how it knows which chunk is the last one
 * without knowing the length in advance — a chunk is sealed only once more data
 * arrives after it, or at [finish]. So a 2 GB video streams through in constant
 * memory, and an import whose size the picker reports wrongly still produces a
 * correct container.
 *
 * `plaintext_length` is written as 0 in the header and filled in by [finish].
 * That is safe because the field is in no associated data; the reader checks it
 * against the file size and the manifest instead (§5.3).
 *
 * Each container gets a fresh random content key, `nonce_prefix` and
 * `key_nonce`. The content key is wiped by [finish] or [close], and the
 * plaintext buffer with it.
 *
 * This writes bytes and nothing else. Writing into `tmp/`, fsync and rename
 * (§9) are the caller's job in Phase 4; an unfinished container is garbage the
 * caller deletes.
 */
class ItemContainerWriter internal constructor(
    private val sink: SeekableSink,
    private val kind: ItemKind,
    vaultId: ByteArray,
    itemId: ByteArray,
    wrappingKey: SecretBytes,
    random: (Int) -> ByteArray,
) : AutoCloseable {

    private val vaultId = vaultId.copyOf()
    private val itemId = itemId.copyOf()
    private val noncePrefix: ByteArray
    private val contentKey: SecretBytes

    private val buffer = ByteArray(ItemContainerFormat.CHUNK_SIZE)
    private var buffered = 0
    private var chunkIndex = 0L
    private var totalLength = 0L
    private var state = State.OPEN

    private enum class State { OPEN, FINISHED, CLOSED }

    init {
        require(vaultId.size == VaultCrypto.VAULT_ID_BYTES) { "vault_id must be 16 bytes" }
        require(itemId.size == VaultCrypto.ITEM_ID_BYTES) { "item_id must be 16 bytes" }
        require(wrappingKey.size == VaultCrypto.KEY_BYTES) { "wrapping key must be 32 bytes" }

        contentKey = SecretBytes.adopt(random(VaultCrypto.KEY_BYTES))
        try {
            noncePrefix = random(VaultCrypto.NONCE_PREFIX_BYTES)
            val keyNonce = random(VaultCrypto.NONCE_BYTES)
            val wrappedKey = VaultCrypto.wrapKey(
                wrappingKey = wrappingKey,
                nonce = keyNonce,
                keyToWrap = contentKey,
                associatedData = VaultCrypto.contentKeyAssociatedData(kind, this.vaultId, this.itemId),
            )
            sink.write(header(keyNonce, wrappedKey), 0, ItemContainerFormat.HEADER_BYTES)
        } catch (e: Throwable) {
            contentKey.close()
            throw e
        }
    }

    /** Appends plaintext. Throws for a thumbnail that would exceed one chunk. */
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        check(state == State.OPEN) { "container writer is $state" }
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "range out of bounds" }
        var position = offset
        var remaining = length
        try {
            while (remaining > 0) {
                if (buffered == ItemContainerFormat.CHUNK_SIZE) {
                    // More data after a full buffer: that chunk is not the last.
                    require(!kind.singleChunk) {
                        "a thumbnail must fit in one ${ItemContainerFormat.CHUNK_SIZE}-byte chunk (spec §6.4)"
                    }
                    sealBufferedChunk(isLast = false)
                }
                val take = minOf(remaining, ItemContainerFormat.CHUNK_SIZE - buffered)
                bytes.copyInto(buffer, buffered, position, position + take)
                buffered += take
                position += take
                remaining -= take
                totalLength += take
                require(totalLength <= ItemContainerFormat.MAX_PLAINTEXT_LENGTH) { "item too large" }
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /**
     * Seals the final chunk, fills in `plaintext_length`, wipes the keys, and
     * returns the plaintext length. The container is then complete.
     */
    fun finish(): Long {
        check(state == State.OPEN) { "container writer is $state" }
        try {
            // Always exactly one final chunk: empty for an empty item, and the
            // full buffer itself when the length is an exact multiple of 64 KiB.
            sealBufferedChunk(isLast = true)
            sink.writeAt(ItemContainerFormat.OFFSET_PLAINTEXT_LENGTH.toLong(), VaultCrypto.u64(totalLength))
            state = State.FINISHED
            return totalLength
        } finally {
            if (state == State.OPEN) state = State.CLOSED
            wipe()
        }
    }

    /** Wipes the keys and plaintext. An unfinished container must be deleted by the caller. */
    override fun close() {
        if (state == State.OPEN) state = State.CLOSED
        wipe()
    }

    private fun wipe() {
        contentKey.close()
        VaultCrypto.wipe(buffer)
        buffered = 0
    }

    private fun sealBufferedChunk(isLast: Boolean) {
        val plaintext = if (buffered == buffer.size) buffer else buffer.copyOf(buffered)
        try {
            val sealed = VaultCrypto.seal(
                key = contentKey,
                nonce = VaultCrypto.chunkNonce(noncePrefix, chunkIndex),
                plaintext = plaintext,
                associatedData = VaultCrypto.chunkAssociatedData(
                    kind = kind,
                    vaultId = vaultId,
                    itemId = itemId,
                    chunkIndex = chunkIndex,
                    isLast = isLast,
                    chunkSize = ItemContainerFormat.CHUNK_SIZE,
                ),
            )
            sink.write(sealed, 0, sealed.size)
        } finally {
            if (plaintext !== buffer) VaultCrypto.wipe(plaintext)
        }
        chunkIndex++
        buffered = 0
    }

    private fun header(keyNonce: ByteArray, wrappedKey: ByteArray): ByteArray {
        val f = ItemContainerFormat
        val h = ByteArray(f.HEADER_BYTES)
        f.MAGIC.copyInto(h, 0)
        h[f.OFFSET_BLOB_VERSION] = f.BLOB_VERSION.toByte()
        h[f.OFFSET_MIN_READER_VERSION] = f.MIN_READER_VERSION.toByte()
        itemId.copyInto(h, f.OFFSET_ITEM_ID)
        noncePrefix.copyInto(h, f.OFFSET_NONCE_PREFIX)
        VaultCrypto.u32(f.CHUNK_SIZE.toLong()).copyInto(h, f.OFFSET_CHUNK_SIZE)
        // plaintext_length stays 0 until finish().
        keyNonce.copyInto(h, f.OFFSET_KEY_NONCE)
        wrappedKey.copyInto(h, f.OFFSET_WRAPPED_CONTENT_KEY)
        return h
    }

    companion object {
        /**
         * Starts a container in [sink], which must be empty. [wrappingKey] is
         * `file_key` for a blob or `thumb_key` for a thumbnail
         * ([ItemKind.wrappingSubKey]); the caller keeps ownership of it.
         */
        fun create(
            sink: SeekableSink,
            kind: ItemKind,
            vaultId: ByteArray,
            itemId: ByteArray,
            wrappingKey: SecretBytes,
        ): ItemContainerWriter =
            ItemContainerWriter(sink, kind, vaultId, itemId, wrappingKey, VaultCrypto::randomBytes)
    }
}
