package com.cairnlabs.core.backup.set

import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource

/** The few file operations [FolderHeadSwap] needs in a set's folder. P10.7 implements them over a SAF tree. */
interface FolderOps {
    fun exists(name: String): Boolean
    fun open(name: String): FileSource

    /** Writes [source] as [name], replacing any file of that name, and returns only once the bytes are durable. */
    fun writeSynced(name: String, source: RandomAccessSource)
    fun delete(name: String)
    fun rename(from: String, to: String)
}

/**
 * Replaces a folder set's head by §24.6's four steps, which keep a complete
 * `head.new` beside `head` always the newer one, so a reader choosing by
 * [BackupSetV1.chooseHead] finds a whole head after a cut at any point.
 */
object FolderHeadSwap {

    /**
     * Makes [head] the folder's `head`:
     *
     * 1. If `head.new` verifies (§24.4's trailer check), delete `head` if
     *    present and rename `head.new` to `head`; otherwise delete any `head.new`.
     * 2. Write `head.new`, durably.
     * 3. Delete `head`.
     * 4. Rename `head.new` to `head`.
     *
     * What [ops] throws is not caught; the destination wraps it.
     */
    fun replace(ops: FolderOps, head: RandomAccessSource) {
        if (ops.exists(BackupSetV1.HEAD_NEW)) {
            val complete = ops.open(BackupSetV1.HEAD_NEW).use { BackupSetV1.verify(it) }
            if (complete) {
                if (ops.exists(BackupSetV1.HEAD)) ops.delete(BackupSetV1.HEAD)
                ops.rename(BackupSetV1.HEAD_NEW, BackupSetV1.HEAD)
            } else {
                ops.delete(BackupSetV1.HEAD_NEW)
            }
        }
        ops.writeSynced(BackupSetV1.HEAD_NEW, head)
        if (ops.exists(BackupSetV1.HEAD)) ops.delete(BackupSetV1.HEAD)
        ops.rename(BackupSetV1.HEAD_NEW, BackupSetV1.HEAD)
    }

    /**
     * True only if the folder has no `head.new` and its `head` is byte for byte
     * [head] (P10.8 decision 6): then [replace] would change nothing. A
     * `head.new` means a swap was cut off, so it is never held. The size is
     * compared first, and the bytes in chunks, since a head can be large.
     * Changes nothing; what [ops] throws is not caught.
     */
    fun holds(ops: FolderOps, head: ByteArray): Boolean {
        if (ops.exists(BackupSetV1.HEAD_NEW) || !ops.exists(BackupSetV1.HEAD)) return false
        return ops.open(BackupSetV1.HEAD).use { there ->
            if (there.size != head.size.toLong()) return@use false
            val buffer = ByteArray(minOf(COMPARE_CHUNK, head.size))
            var at = 0
            while (at < head.size) {
                val n = minOf(buffer.size, head.size - at)
                there.readFully(at.toLong(), buffer, 0, n)
                for (i in 0 until n) if (buffer[i] != head[at + i]) return@use false
                at += n
            }
            true
        }
    }

    private const val COMPARE_CHUNK = 64 * 1024
}
