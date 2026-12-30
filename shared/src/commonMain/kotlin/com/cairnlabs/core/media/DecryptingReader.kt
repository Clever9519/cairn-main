package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.OpenedItemV2

/**
 * Random-access reads of an item's plaintext, decrypting one 64 KiB chunk at
 * a time (P4.6). For decoders that seek — `MediaMetadataRetriever` making a
 * video thumbnail now, and the P6.4 player later — without the item ever
 * being whole in memory or written to disk.
 *
 * Only the last chunk read is kept, and it is wiped when the next one is read
 * and on [close], which also closes the item and so wipes its content key.
 * **Locking the vault closes the item, and that wipes the kept chunk at once**
 * (P6.4: a video player holds a reader for minutes); every read after it
 * throws, the kept chunk's included.
 *
 * Thread-safe: a decoder may read from its own thread.
 */
class DecryptingReader(private val item: OpenedItemV2) : AutoCloseable {

    val size: Long = item.reader.trueLength

    private var chunkIndex = -1
    private var chunk: ByteArray? = null
    private var closed = false

    /** The item was closed under us, by the vault's lock. */
    private var itemClosed = false
    private val guard = UseGuard()

    init {
        item.addCloseListener {
            guard.exclusive {
                itemClosed = true
                chunk?.let(VaultCrypto::wipe)
                chunk = null
                chunkIndex = -1
            }
        }
    }

    /**
     * Copies up to [length] bytes from [position] into [into] at [offset].
     * Returns how many were copied — never more than to the end of one chunk
     * — or -1 at or past the end.
     */
    fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int = guard.exclusive {
        check(!closed) { "closed" }
        check(!itemClosed) { "the item was closed (the vault locked)" }
        require(position >= 0 && length >= 0 && offset >= 0 && offset + length <= into.size) { "bad range" }
        if (position >= size) return@exclusive -1
        if (length == 0) return@exclusive 0
        val index = (position / com.cairnlabs.core.format.v2.ContainerV2.CHUNK_SIZE).toInt()
        val plain = chunkAt(index)
        val within = (position - index.toLong() * com.cairnlabs.core.format.v2.ContainerV2.CHUNK_SIZE).toInt()
        val n = minOf(length, plain.size - within)
        plain.copyInto(into, offset, within, within + n)
        n
    }

    private fun chunkAt(index: Int): ByteArray {
        if (index != chunkIndex) {
            chunk?.let(VaultCrypto::wipe)
            chunk = null
            // Before the read: one that fails, or is ended by a jump (step 6), leaves no chunk, and the next read may be for the old one.
            chunkIndex = -1
            chunk = item.reader.readChunk(index)
            chunkIndex = index
        }
        return chunk!!
    }

    override fun close() {
        val first = guard.exclusive {
            if (closed) {
                false
            } else {
                closed = true
                chunk?.let(VaultCrypto::wipe)
                chunk = null
                true
            }
        }
        // Outside the guard: closing the item runs our close listener, which takes it.
        if (first) item.close()
    }
}
