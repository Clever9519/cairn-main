package com.cairnlabs.core.io

/**
 * The few byte-stream shapes the vault needs, kept as our own interfaces so
 * that common code needs no I/O library (CLAUDE.md: ask before adding one).
 * Phase 4 implements them over app-private files; tests implement them in
 * memory.
 */

/**
 * Somewhere to read bytes from in order: a photo being imported, a video being
 * recorded. Streaming, so a 2 GB video never has to fit in memory.
 */
fun interface ByteSource {
    /**
     * Reads up to `into.size` bytes into [into] from index 0 and returns how
     * many were read, or -1 at the end. May return fewer than asked for.
     */
    fun read(into: ByteArray): Int
}

/** Somewhere to write bytes in order. */
fun interface ByteSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)
}

/**
 * A [ByteSink] that can also overwrite bytes it already wrote. The item
 * container writer uses this to fill in `plaintext_length` once the length is
 * known (docs/VAULT_FORMAT.md §5.1).
 */
interface SeekableSink : ByteSink {

    /**
     * Overwrites [bytes] at [position]. The whole range must already have been
     * written; this never extends the output.
     */
    fun writeAt(position: Long, bytes: ByteArray)
}

/** Bytes that can be read at any position, of a known total [size]. */
interface RandomAccessSource {

    val size: Long

    /**
     * Reads exactly [length] bytes from [position] into [into] at [offset].
     * Throws if fewer are available; a short read is never returned silently.
     */
    fun readFully(position: Long, into: ByteArray, offset: Int, length: Int)
}
