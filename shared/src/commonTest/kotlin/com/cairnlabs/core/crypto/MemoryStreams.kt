package com.cairnlabs.core.crypto

import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.SeekableSink
import kotlin.random.Random

/** In-memory [SeekableSink] for tests. */
internal class MemorySink : SeekableSink {
    private var buffer = ByteArray(4096)
    var size = 0
        private set

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (size + length > buffer.size) {
            buffer = buffer.copyOf(maxOf(buffer.size * 2, size + length))
        }
        bytes.copyInto(buffer, size, offset, offset + length)
        size += length
    }

    override fun writeAt(position: Long, bytes: ByteArray) {
        require(position >= 0 && position + bytes.size <= size) { "writeAt past the end" }
        bytes.copyInto(buffer, position.toInt())
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)
}

/** In-memory [RandomAccessSource] for tests. */
internal class MemorySource(private val bytes: ByteArray) : RandomAccessSource {
    override val size: Long get() = bytes.size.toLong()

    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && position + length <= bytes.size) { "read past the end" }
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
    }
}

/**
 * Repeatable "randomness" for tests that need two containers to share a content
 * key or nonce prefix. Test-only: spec §0 forbids any source but
 * `randombytes_buf` in production.
 */
internal fun seededRandom(seed: Int): (Int) -> ByteArray {
    val random = Random(seed)
    return { size -> random.nextBytes(size) }
}
