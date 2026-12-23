package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultKeys
import com.cairnlabs.core.format.DamagedBackupException.Reason
import com.cairnlabs.core.io.RandomAccessSource

/**
 * Reads a backup file, docs/VAULT_FORMAT.md §10.
 *
 * - [verify] answers "is this file intact?" with no phrase and no keys, from the
 *   trailer alone.
 * - [open] takes the recovery phrase and returns an [OpenedBackup]: header
 *   checked (CRC, versions, §2.1 bounds), recovery slot opened at its recorded
 *   index, manifest opened, and every section located. Section payloads are not
 *   read until asked for, and each is authenticated as it is read.
 */
object BackupReader {

    /** True if the trailer's magic, length and BLAKE2b hash all match. Needs no keys. */
    fun verify(source: RandomAccessSource): Boolean {
        val f = BackupFormat
        val size = source.size
        if (size < f.HEADER_BYTES + f.TRAILER_BYTES) return false
        val trailer = ByteArray(f.TRAILER_BYTES)
        source.readFully(size - f.TRAILER_BYTES, trailer, 0, trailer.size)
        if (!trailer.copyOf(6).contentEquals(f.TRAILER_MAGIC)) return false
        if (VaultCrypto.readU64(trailer, 6) != size) return false

        val hash = VaultCrypto.streamingHash()
        val buffer = ByteArray(64 * 1024)
        val covered = size - VaultCrypto.HASH_BYTES
        var position = 0L
        while (position < covered) {
            val n = minOf(buffer.size.toLong(), covered - position).toInt()
            source.readFully(position, buffer, 0, n)
            hash.update(buffer, 0, n)
            position += n
        }
        return VaultCrypto.constantTimeEquals(hash.finish(), trailer.copyOfRange(14, f.TRAILER_BYTES))
    }

    /**
     * Parses and checks the plaintext header: magic, `min_reader_version`,
     * `header_length`, `prefix_crc32` and `kdf_algorithm_id`.
     */
    fun readHeader(source: RandomAccessSource): BackupHeader {
        val f = BackupFormat
        if (source.size < f.HEADER_BYTES) throw DamagedBackupException(Reason.TRUNCATED)
        val h = ByteArray(f.HEADER_BYTES)
        source.readFully(0, h, 0, h.size)
        if (!h.copyOf(3).contentEquals(f.MAGIC)) throw DamagedBackupException(Reason.BAD_MAGIC)
        val minReader = h[f.OFFSET_MIN_READER_VERSION].toInt() and 0xFF
        if (minReader > f.READER_VERSION) throw UnsupportedFormatVersionException(minReader, f.READER_VERSION)
        if (VaultCrypto.readU32(h, f.OFFSET_PREFIX_CRC32) != f.crcOf(h)) throw DamagedBackupException(Reason.BAD_CRC)
        val headerLength = VaultCrypto.readU32(h, f.OFFSET_HEADER_LENGTH)
        if (headerLength < f.HEADER_BYTES || headerLength > source.size) throw DamagedBackupException(Reason.TRUNCATED)
        if (VaultCrypto.readU32(h, f.OFFSET_KDF_ALGORITHM_ID) and 0xFFFF != f.KDF_ARGON2ID.toLong()) {
            throw DamagedBackupException(Reason.UNKNOWN_KDF)
        }
        val memLimit = VaultCrypto.readU64(h, f.OFFSET_RECOVERY_MEMLIMIT)
        if (memLimit < 0) throw DamagedBackupException(Reason.PARAMETERS_OUT_OF_BOUNDS)
        return BackupHeader(
            vaultId = h.copyOfRange(f.OFFSET_VAULT_ID, f.OFFSET_VAULT_ID + 16),
            recoverySlotIndex = (VaultCrypto.readU32(h, f.OFFSET_RECOVERY_SLOT_INDEX) and 0xFFFF).toInt(),
            recoverySalt = h.copyOfRange(f.OFFSET_RECOVERY_SALT, f.OFFSET_RECOVERY_SALT + 16),
            recoveryOpsLimit = VaultCrypto.readU32(h, f.OFFSET_RECOVERY_OPSLIMIT),
            recoveryMemLimit = memLimit,
            createdAt = VaultCrypto.readU64(h, f.OFFSET_CREATED_AT),
            headerLength = headerLength.toInt(),
        )
    }

    /**
     * Opens the backup with [phrase].
     *
     * @throws DamagedBackupException for a structural problem, including recovery
     *   parameters outside the §2.1 bounds, which are refused before Argon2id runs.
     * @throws WrongRecoveryPhraseException if the phrase does not open the recovery slot.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     */
    fun open(source: RandomAccessSource, phrase: RecoveryPhrase): OpenedBackup =
        open(source, phrase, enforceArgon2idFloor = true)

    /**
     * [open] with the §2.1 **floor** optionally skipped, for the test vectors
     * only (§12 uses parameters far below it). The ceilings on memory and passes
     * are enforced either way: they are what stop a hostile header from crashing
     * or hanging the reader, and no test needs to exceed them. `internal` keeps
     * this out of reach of production code in other modules.
     */
    internal fun open(source: RandomAccessSource, phrase: RecoveryPhrase, enforceArgon2idFloor: Boolean): OpenedBackup {
        val f = BackupFormat
        val header = readHeader(source)
        if (header.recoverySlotIndex !in 0 until KeySlots.SLOT_COUNT) {
            throw DamagedBackupException(Reason.PARAMETERS_OUT_OF_BOUNDS)
        }
        val aboveCeiling = header.recoveryMemLimit > VaultCrypto.MEMLIMIT_MAX ||
            header.recoveryOpsLimit > VaultCrypto.OPSLIMIT_MAX
        val belowFloor = header.recoveryMemLimit < VaultCrypto.MEMLIMIT_MIN ||
            header.recoveryOpsLimit < VaultCrypto.OPSLIMIT_MIN
        if (aboveCeiling || (enforceArgon2idFloor && belowFloor)) {
            throw DamagedBackupException(Reason.PARAMETERS_OUT_OF_BOUNDS)
        }

        // Structure before any key work: the trailer frames the file.
        val size = source.size
        val slotAt = header.headerLength.toLong()
        val manifestLengthAt = slotAt + KeySlots.SLOT_BYTES
        val sectionsEnd = size - f.TRAILER_BYTES // where the trailer starts
        if (manifestLengthAt + 8 + f.SECTION_HEADER_BYTES > sectionsEnd) throw DamagedBackupException(Reason.TRUNCATED)
        val trailer = ByteArray(f.TRAILER_BYTES)
        source.readFully(sectionsEnd, trailer, 0, trailer.size)
        if (!trailer.copyOf(6).contentEquals(f.TRAILER_MAGIC) || VaultCrypto.readU64(trailer, 6) != size) {
            throw DamagedBackupException(Reason.BAD_TRAILER)
        }

        val slot = ByteArray(KeySlots.SLOT_BYTES).also { source.readFully(slotAt, it, 0, it.size) }
        val lengthBytes = ByteArray(8).also { source.readFully(manifestLengthAt, it, 0, 8) }
        val manifestLength = VaultCrypto.readU64(lengthBytes, 0)
        val manifestAt = manifestLengthAt + 8
        if (manifestLength < 0 || manifestLength > f.MAX_MANIFEST_BYTES ||
            manifestAt + manifestLength + f.SECTION_HEADER_BYTES > sectionsEnd
        ) {
            throw DamagedBackupException(Reason.BAD_MANIFEST_LENGTH)
        }

        val vaultId = header.vaultId
        val salt = header.recoverySalt
        val recoveryKey: SecretBytes = if (enforceArgon2idFloor) {
            phrase.deriveRecoveryKey(salt, header.recoveryOpsLimit, header.recoveryMemLimit)
        } else {
            phrase.deriveRecoveryKeyUnbounded(salt, header.recoveryOpsLimit, header.recoveryMemLimit)
        }
        val vmk = try {
            KeySlots.open(
                wrappingKey = recoveryKey,
                slot = slot,
                vaultId = vaultId,
                slotIndex = header.recoverySlotIndex,
                salt = salt,
                opsLimit = header.recoveryOpsLimit,
                memLimit = header.recoveryMemLimit,
            ) ?: throw WrongRecoveryPhraseException()
        } finally {
            recoveryKey.close()
        }
        val keys = VaultKeys.fromVmk(vmk)
        try {
            val manifestBytes = ByteArray(manifestLength.toInt()).also { source.readFully(manifestAt, it, 0, it.size) }
            val manifest = ManifestContainer.open(manifestBytes, keys.indexKey, vaultId)
            val sections = scanSections(source, manifestAt + manifestLength, sectionsEnd)
            return OpenedBackup(source, header, manifest, keys, sections)
        } catch (e: Throwable) {
            keys.close()
            throw e
        }
    }

    /** Locates every section between the manifest and the trailer, checking the framing. */
    private fun scanSections(source: RandomAccessSource, start: Long, sectionsEnd: Long): Map<SectionKey, Section> {
        val f = BackupFormat
        val sections = HashMap<SectionKey, Section>()
        val sectionHeader = ByteArray(f.SECTION_HEADER_BYTES)
        var position = start
        while (true) {
            if (position + f.SECTION_HEADER_BYTES > sectionsEnd) throw DamagedBackupException(Reason.BAD_SECTION)
            source.readFully(position, sectionHeader, 0, sectionHeader.size)
            val type = sectionHeader[0].toInt() and 0xFF
            val idBytes = sectionHeader.copyOfRange(1, 1 + ObjectId.BYTES)
            val length = VaultCrypto.readU64(sectionHeader, 1 + ObjectId.BYTES)
            val payloadAt = position + f.SECTION_HEADER_BYTES
            if (type == f.TYPE_END) {
                if (idBytes.any { it != 0.toByte() } || length != 0L || payloadAt != sectionsEnd) {
                    throw DamagedBackupException(Reason.BAD_SECTION)
                }
                return sections
            }
            // Room must remain for the end marker after this payload.
            if (length < 0 || length > sectionsEnd - f.SECTION_HEADER_BYTES - payloadAt) {
                throw DamagedBackupException(Reason.BAD_SECTION)
            }
            if (type == f.TYPE_BLOB || type == f.TYPE_THUMBNAIL) {
                val key = SectionKey(type, ObjectId.of(idBytes))
                if (sections.put(key, Section(payloadAt, length)) != null) {
                    throw DamagedBackupException(Reason.DUPLICATE_SECTION)
                }
            }
            // Any other type is from a newer app and is skipped (§10).
            position = payloadAt + length
        }
    }

    internal data class SectionKey(val type: Int, val id: ObjectId)
    internal class Section(val offset: Long, val length: Long)
}

/**
 * A backup opened with its recovery phrase. Holds the vault's keys until
 * [close]; restore (Phase 4) re-wraps them under a fresh `vault_id` (§10).
 */
class OpenedBackup internal constructor(
    private val source: RandomAccessSource,
    val header: BackupHeader,
    val manifest: Manifest,
    val keys: VaultKeys,
    private val sections: Map<BackupReader.SectionKey, BackupReader.Section>,
) : AutoCloseable {

    /** Items in the manifest with no blob section. §10: restore must report these, never import silently. */
    val missingBlobs: List<ObjectId> = manifest.items
        .filter { BackupReader.SectionKey(BackupFormat.TYPE_BLOB, it.id) !in sections }
        .map { it.id }

    /** Items whose manifest entry names a thumbnail with no section. Recoverable: thumbnails can be regenerated. */
    val missingThumbnails: List<ObjectId> = manifest.items
        .filter { item -> item.thumbId?.let { BackupReader.SectionKey(BackupFormat.TYPE_THUMBNAIL, it) !in sections } == true }
        .map { it.id }

    val isComplete: Boolean get() = missingBlobs.isEmpty()

    /** Opens [item]'s blob, checked against the manifest's size (§5.3). */
    fun openBlob(item: ManifestItem): ItemContainerReader {
        val section = sections[BackupReader.SectionKey(BackupFormat.TYPE_BLOB, item.id)]
            ?: throw IllegalStateException("item ${item.id.toHex()} has no blob in this backup; see missingBlobs")
        return ItemContainerReader.open(
            source = SliceSource(source, section.offset, section.length),
            kind = ItemKind.BLOB,
            vaultId = header.vaultId,
            expectedItemId = item.id.toByteArray(),
            wrappingKey = keys.fileKey,
            expectedPlaintextLength = item.plaintextSize,
        )
    }

    /** Opens [item]'s thumbnail, or returns null if it has none. */
    fun openThumbnail(item: ManifestItem): ItemContainerReader? {
        val thumbId = item.thumbId ?: return null
        val section = sections[BackupReader.SectionKey(BackupFormat.TYPE_THUMBNAIL, thumbId)]
            ?: throw IllegalStateException("thumbnail ${thumbId.toHex()} is missing; see missingThumbnails")
        return ItemContainerReader.open(
            source = SliceSource(source, section.offset, section.length),
            kind = ItemKind.THUMBNAIL,
            vaultId = header.vaultId,
            expectedItemId = thumbId.toByteArray(),
            wrappingKey = keys.thumbKey,
            expectedPlaintextLength = null,
        )
    }

    /** Wipes the vault keys. */
    override fun close() = keys.close()
}
