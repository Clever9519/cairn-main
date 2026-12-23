package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/**
 * Writes a backup file, docs/VAULT_FORMAT.md §10, in one streaming pass.
 *
 * **It takes no keys.** The recovery slot, the manifest container and every
 * blob and thumbnail are already encrypted at rest and are copied byte for
 * byte. The writer never decrypts anything and never holds plaintext, so a bug
 * here cannot leak a photo. Copies go through a 64 KiB buffer, so a 60 GB vault
 * needs no more memory than a small one.
 *
 * The caller adds sections in manifest order, each item's blob followed by its
 * thumbnail (§10 as clarified in §16), then calls [finish].
 */
class BackupWriter(
    private val sink: ByteSink,
    header: BackupHeader,
    recoverySlot: ByteArray,
    manifestContainer: ByteArray,
) {
    private val hash = VaultCrypto.streamingHash()
    private var written = 0L
    private var finished = false
    private val copyBuffer = ByteArray(COPY_BUFFER_BYTES)

    init {
        require(recoverySlot.size == SLOT_BYTES) { "the recovery slot is $SLOT_BYTES bytes" }
        emit(header.encode())
        emit(recoverySlot)
        emit(VaultCrypto.u64(manifestContainer.size.toLong()))
        emit(manifestContainer)
    }

    /** Copies one container verbatim as a section of [type] ([BackupFormat.TYPE_BLOB] or [BackupFormat.TYPE_THUMBNAIL]). */
    fun writeSection(type: Int, id: ObjectId, container: RandomAccessSource) {
        check(!finished) { "backup already finished" }
        require(type == BackupFormat.TYPE_BLOB || type == BackupFormat.TYPE_THUMBNAIL) { "unknown section type $type" }
        emit(byteArrayOf(type.toByte()) + id.toByteArray() + VaultCrypto.u64(container.size))
        var position = 0L
        while (position < container.size) {
            val n = minOf(copyBuffer.size.toLong(), container.size - position).toInt()
            container.readFully(position, copyBuffer, 0, n)
            emit(copyBuffer, 0, n)
            position += n
        }
    }

    /** Writes the end marker and the trailer. Returns the total file size. */
    fun finish(): Long {
        check(!finished) { "backup already finished" }
        finished = true
        emit(ByteArray(BackupFormat.SECTION_HEADER_BYTES)) // type 0, zero id, length 0
        val total = written + BackupFormat.TRAILER_BYTES
        emit(BackupFormat.TRAILER_MAGIC)
        emit(VaultCrypto.u64(total))
        val digest = hash.finish()
        sink.write(digest, 0, digest.size)
        written += digest.size
        check(written == total)
        return total
    }

    private fun emit(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        hash.update(bytes, offset, length)
        sink.write(bytes, offset, length)
        written += length
    }

    private companion object {
        const val SLOT_BYTES = 128
        const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
