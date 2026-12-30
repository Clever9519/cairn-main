package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.RandomAccessSource

/**
 * Byte layout of the backup file, docs/VAULT_FORMAT.md §10.
 *
 * ```
 * backup header   80 bytes
 * recovery slot   128 bytes (§2.2 layout A, verbatim)
 * u64 manifest_length | manifest container (§6.1, verbatim)
 * sections:       u8 type | bytes(16) id | u64 length | payload
 * end marker:     u8 0 | 16 zero bytes | u64 0
 * trailer         "VBKEND" | u64 total_bytes | BLAKE2b-256 of every preceding byte
 * ```
 */
object BackupFormat {

    const val HEADER_BYTES = 80
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x42, 0x4B) // "VBK"
    const val BACKUP_VERSION = 1
    const val MIN_READER_VERSION = 1
    const val READER_VERSION = 1
    const val KDF_ARGON2ID = 1

    const val OFFSET_BACKUP_VERSION = 3
    const val OFFSET_MIN_READER_VERSION = 4
    const val OFFSET_HEADER_LENGTH = 8
    const val OFFSET_KDF_ALGORITHM_ID = 12
    const val OFFSET_RECOVERY_SLOT_INDEX = 14
    const val OFFSET_VAULT_ID = 16
    const val OFFSET_RECOVERY_SALT = 32
    const val OFFSET_RECOVERY_OPSLIMIT = 48
    const val OFFSET_RECOVERY_MEMLIMIT = 56
    const val OFFSET_CREATED_AT = 64
    const val OFFSET_PREFIX_CRC32 = 72

    /** Bytes 0–71 are covered by `prefix_crc32`. */
    const val CRC_COVERED_BYTES = 72

    const val SECTION_HEADER_BYTES = 1 + ObjectId.BYTES + 8
    const val TYPE_END = 0
    const val TYPE_BLOB = 1
    const val TYPE_THUMBNAIL = 2

    val TRAILER_MAGIC: ByteArray = "VBKEND".encodeToByteArray()
    const val TRAILER_BYTES = 6 + 8 + VaultCrypto.HASH_BYTES

    /**
     * The largest manifest this reader will allocate for. An implementation
     * limit, not a format rule: about 300,000 items at §6.3's ~200 bytes each,
     * and it stops a hostile length from forcing a huge allocation.
     */
    const val MAX_MANIFEST_BYTES = 64 * 1024 * 1024

    /** `prefix_crc32` of a header whose bytes 0–71 are filled in. */
    internal fun crcOf(header: ByteArray): Long = Crc32.of(header, 0, CRC_COVERED_BYTES)
}

/**
 * The plaintext header of a backup. Everything needed to derive the recovery
 * key and find its slot, and nothing secret.
 */
class BackupHeader(
    vaultId: ByteArray,
    /** Where the recovery slot sat in `vault.hdr`; part of its associated data (§2.2). */
    val recoverySlotIndex: Int,
    recoverySalt: ByteArray,
    val recoveryOpsLimit: Long,
    val recoveryMemLimit: Long,
    /** Milliseconds since the epoch, UTC. */
    val createdAt: Long,
    val headerLength: Int = BackupFormat.HEADER_BYTES,
) {
    private val vaultIdBytes = vaultId.copyOf()
    private val saltBytes = recoverySalt.copyOf()

    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val recoverySalt: ByteArray get() = saltBytes.copyOf()

    init {
        require(vaultId.size == VaultCrypto.VAULT_ID_BYTES) { "vault_id must be 16 bytes" }
        require(recoverySalt.size == VaultCrypto.SALT_BYTES) { "salt must be 16 bytes" }
        require(recoverySlotIndex in 0..0xFFFF) { "slot index is a u16" }
        require(recoveryOpsLimit in 0..0xFFFF_FFFFL) { "opslimit is a u32" }
        require(recoveryMemLimit >= 0) { "memlimit is a u64" }
        require(headerLength >= BackupFormat.HEADER_BYTES) { "header_length is at least 80" }
    }

    /** The 80-byte header, CRC included. */
    fun encode(): ByteArray {
        val f = BackupFormat
        val h = ByteArray(f.HEADER_BYTES)
        f.MAGIC.copyInto(h, 0)
        h[f.OFFSET_BACKUP_VERSION] = f.BACKUP_VERSION.toByte()
        h[f.OFFSET_MIN_READER_VERSION] = f.MIN_READER_VERSION.toByte()
        VaultCrypto.u32(f.HEADER_BYTES.toLong()).copyInto(h, f.OFFSET_HEADER_LENGTH)
        VaultCrypto.u16(f.KDF_ARGON2ID).copyInto(h, f.OFFSET_KDF_ALGORITHM_ID)
        VaultCrypto.u16(recoverySlotIndex).copyInto(h, f.OFFSET_RECOVERY_SLOT_INDEX)
        vaultIdBytes.copyInto(h, f.OFFSET_VAULT_ID)
        saltBytes.copyInto(h, f.OFFSET_RECOVERY_SALT)
        VaultCrypto.u32(recoveryOpsLimit).copyInto(h, f.OFFSET_RECOVERY_OPSLIMIT)
        VaultCrypto.u64(recoveryMemLimit).copyInto(h, f.OFFSET_RECOVERY_MEMLIMIT)
        VaultCrypto.i64(createdAt).copyInto(h, f.OFFSET_CREATED_AT)
        VaultCrypto.u32(f.crcOf(h)).copyInto(h, f.OFFSET_PREFIX_CRC32)
        return h
    }
}

/** A byte range of another source, so a section can be read as if it were its own file. */
internal class SliceSource(
    private val parent: RandomAccessSource,
    private val start: Long,
    override val size: Long,
) : RandomAccessSource {
    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && position + length <= size) { "read past the end of the section" }
        parent.readFully(start + position, into, offset, length)
    }
}

/** The backup file is structurally wrong. Treated like any failed open (§0). */
class DamagedBackupException internal constructor(val reason: Reason) :
    VaultTamperedException("This backup is damaged or was altered (${reason.name.lowercase()}).") {

    enum class Reason {
        TRUNCATED,
        BAD_MAGIC,

        /** `prefix_crc32` does not match: corruption, before any key exists. */
        BAD_CRC,

        /** `kdf_algorithm_id` is not 1. */
        UNKNOWN_KDF,

        /** Recovery parameters outside the §2.1 bounds, or slot index past 7. */
        PARAMETERS_OUT_OF_BOUNDS,

        BAD_MANIFEST_LENGTH,

        /** A section runs past the end marker, or the end marker is malformed. */
        BAD_SECTION,
        DUPLICATE_SECTION,

        /** Trailer magic or `total_bytes` wrong. */
        BAD_TRAILER,
    }
}

/** The phrase is valid but does not open this backup's recovery slot. */
class WrongRecoveryPhraseException internal constructor() :
    Exception("This recovery phrase does not open this backup.")
