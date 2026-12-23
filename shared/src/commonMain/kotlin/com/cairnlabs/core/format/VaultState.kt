package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException

/**
 * One (generation, manifest hash, header hash) triple from `vault.state`
 * (docs/VAULT_FORMAT.md §7). The hashes are unkeyed 32-byte BLAKE2b over the
 * whole file as written.
 */
class Commit(
    val generation: Long,
    manifestHash: ByteArray,
    headerHash: ByteArray,
) {
    private val manifestHashBytes = manifestHash.copyOf()
    private val headerHashBytes = headerHash.copyOf()

    init {
        require(generation >= 1) { "a commit's generation starts at 1" }
        require(manifestHashBytes.size == VaultCrypto.HASH_BYTES) { "manifest hash must be 32 bytes" }
        require(headerHashBytes.size == VaultCrypto.HASH_BYTES) { "header hash must be 32 bytes" }
    }

    val manifestHash: ByteArray get() = manifestHashBytes.copyOf()
    val headerHash: ByteArray get() = headerHashBytes.copyOf()

    /** Constant time on both hashes (spec §0, §7.1 step 2). */
    fun matches(manifestHash: ByteArray, headerHash: ByteArray): Boolean {
        val m = VaultCrypto.constantTimeEquals(manifestHashBytes, manifestHash)
        val h = VaultCrypto.constantTimeEquals(headerHashBytes, headerHash)
        return m and h
    }
}

/** The decrypted 192-byte record of `vault.state`. */
class VaultStateRecord(
    val committed: Commit,
    val pending: Commit?,
    val migrationTargetVersion: Int = 0,
    migrationLastItem: ByteArray = ByteArray(16),
) {
    private val migrationLastItemBytes = migrationLastItem.copyOf()

    init {
        require(migrationTargetVersion in 0..0xFF) { "migration_target_version is a u8" }
        require(migrationLastItemBytes.size == 16) { "migration_last_item is 16 bytes" }
    }

    val migrationLastItem: ByteArray get() = migrationLastItemBytes.copyOf()
}

/**
 * `vault.state`, spec §7: 240 bytes, sealed under `state_key` with associated
 * data `"vault/state/v1" || vault_id`. A fresh nonce on every write.
 */
object VaultStateCodec {

    const val SIZE = 240
    const val VERSION = 1
    const val MIN_READER_VERSION = 1
    const val READER_VERSION = 1
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x53, 0x54) // "VST"

    private const val RECORD_BYTES = 192
    private const val OFFSET_NONCE = 8
    private const val OFFSET_SEALED = 32

    fun seal(
        record: VaultStateRecord,
        stateKey: SecretBytes,
        vaultId: ByteArray,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        val plain = ByteArray(RECORD_BYTES)
        writeCommit(plain, 0, record.committed)
        record.pending?.let { writeCommit(plain, 72, it) } // absent = all zeroes, generation 0
        plain[144] = record.migrationTargetVersion.toByte()
        record.migrationLastItem.copyInto(plain, 145)

        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealed = VaultCrypto.seal(stateKey, nonce, plain, VaultCrypto.stateAssociatedData(vaultId))
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = VERSION.toByte()
        out[4] = MIN_READER_VERSION.toByte()
        nonce.copyInto(out, OFFSET_NONCE)
        sealed.copyInto(out, OFFSET_SEALED)
        return out
    }

    /**
     * @throws DamagedVaultException if the file is the wrong size or shape.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     * @throws VaultTamperedException if it does not open under [stateKey].
     */
    fun open(bytes: ByteArray, stateKey: SecretBytes, vaultId: ByteArray): VaultStateRecord {
        fun damaged(reason: DamagedVaultException.Reason): Nothing =
            throw DamagedVaultException(DamagedVaultException.Part.STATE, reason)

        if (bytes.size != SIZE) damaged(DamagedVaultException.Reason.BAD_LENGTH)
        if (!bytes.copyOf(3).contentEquals(MAGIC)) damaged(DamagedVaultException.Reason.BAD_MAGIC)
        val minReader = bytes[4].toInt() and 0xFF
        if (minReader > READER_VERSION) throw UnsupportedFormatVersionException(minReader, READER_VERSION)

        val plain = VaultCrypto.open(
            key = stateKey,
            nonce = bytes.copyOfRange(OFFSET_NONCE, OFFSET_NONCE + VaultCrypto.NONCE_BYTES),
            ciphertextAndTag = bytes.copyOfRange(OFFSET_SEALED, SIZE),
            associatedData = VaultCrypto.stateAssociatedData(vaultId),
        )
        val committedGeneration = VaultCrypto.readU64(plain, 0)
        if (committedGeneration < 1) damaged(DamagedVaultException.Reason.FAILED_TO_OPEN)
        val pendingGeneration = VaultCrypto.readU64(plain, 72)
        if (pendingGeneration < 0) damaged(DamagedVaultException.Reason.FAILED_TO_OPEN)
        return VaultStateRecord(
            committed = readCommit(plain, 0),
            pending = if (pendingGeneration == 0L) null else readCommit(plain, 72),
            migrationTargetVersion = plain[144].toInt() and 0xFF,
            migrationLastItem = plain.copyOfRange(145, 161),
        )
    }

    private fun writeCommit(into: ByteArray, offset: Int, commit: Commit) {
        VaultCrypto.u64(commit.generation).copyInto(into, offset)
        commit.manifestHash.copyInto(into, offset + 8)
        commit.headerHash.copyInto(into, offset + 40)
    }

    private fun readCommit(from: ByteArray, offset: Int) = Commit(
        generation = VaultCrypto.readU64(from, offset),
        manifestHash = from.copyOfRange(offset + 8, offset + 40),
        headerHash = from.copyOfRange(offset + 40, offset + 72),
    )
}
