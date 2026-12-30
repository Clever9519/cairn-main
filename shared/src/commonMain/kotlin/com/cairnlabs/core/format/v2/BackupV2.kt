package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.RandomAccessSource

/** A window onto part of a [RandomAccessSource]: one section's container. */
class SourceSlice(private val source: RandomAccessSource, private val offset: Long, override val size: Long) : RandomAccessSource {
    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && position + length <= size) { "read past the end of the section" }
        source.readFully(this.offset + position, into, offset, length)
    }
}

/**
 * The parts a backup and a share file have in common (§17, §18): sections
 * `u8 type | u64 length | payload`, an end marker `u8 0 | u64 0`, and a
 * trailer `magic(6) | u64 total_bytes | BLAKE2b-256 of every preceding byte`.
 * Unlike v1 there is no id in a section header: sections follow the index's
 * item order, each item's container then its thumbnail's, and each
 * container names itself.
 */
internal object Sections {
    const val HEADER_BYTES = 9
    const val TYPE_END = 0
    const val TYPE_BLOB = 1
    const val TYPE_THUMBNAIL = 2

    /** §27.7: a text shard's container, after every item's sections; an older reader skips it by its length. */
    const val TYPE_SMART = 3
    const val TRAILER_BYTES = 6 + 8 + 32
    const val MAX_INDEX_BYTES = 64L * 1024 * 1024

    class Writer(private val sink: ByteSink, private val trailerMagic: ByteArray) {
        private val hash = VaultCrypto.streamingHash()
        private val buffer = ByteArray(64 * 1024)
        var written = 0L
            private set
        private var finished = false

        fun emit(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            check(!finished)
            hash.update(bytes, offset, length)
            sink.write(bytes, offset, length)
            written += length
        }

        fun section(type: Int, container: RandomAccessSource) {
            require(type == TYPE_BLOB || type == TYPE_THUMBNAIL || type == TYPE_SMART) { "unknown section type $type" }
            emit(byteArrayOf(type.toByte()) + VaultCrypto.u64(container.size))
            var p = 0L
            while (p < container.size) {
                val n = minOf(buffer.size.toLong(), container.size - p).toInt()
                container.readFully(p, buffer, 0, n)
                emit(buffer, 0, n)
                p += n
            }
        }

        fun finish(): Long {
            emit(ByteArray(HEADER_BYTES))
            val total = written + TRAILER_BYTES
            emit(trailerMagic)
            emit(VaultCrypto.u64(total))
            val digest = hash.finish()
            sink.write(digest, 0, digest.size)
            written += digest.size
            finished = true
            return total
        }
    }

    /** Checks the trailer's hash against every preceding byte. Needs no key. */
    fun verify(source: RandomAccessSource, trailerMagic: ByteArray): Boolean {
        if (source.size < TRAILER_BYTES) return false
        val trailer = ByteArray(TRAILER_BYTES)
        source.readFully(source.size - TRAILER_BYTES, trailer, 0, TRAILER_BYTES)
        if (!trailer.copyOf(6).contentEquals(trailerMagic) || VaultCrypto.readU64(trailer, 6) != source.size) return false
        val hash = VaultCrypto.streamingHash()
        val buffer = ByteArray(64 * 1024)
        var p = 0L
        val end = source.size - 32
        while (p < end) {
            val n = minOf(buffer.size.toLong(), end - p).toInt()
            source.readFully(p, buffer, 0, n)
            hash.update(buffer, 0, n)
            p += n
        }
        return VaultCrypto.constantTimeEquals(hash.finish(), trailer.copyOfRange(14, TRAILER_BYTES))
    }

    class Found(val type: Int, val offset: Long, val length: Long)

    /**
     * Lists the sections from [start] to the end marker, which must sit just
     * before the trailer. Unknown types are skipped by their length (v1 §15).
     */
    fun scan(
        source: RandomAccessSource,
        start: Long,
        part: Part,
        trailerMagic: ByteArray,
        /** The types listed; any other is skipped. A share file lists items and thumbnails only. */
        keep: Set<Int> = setOf(TYPE_BLOB, TYPE_THUMBNAIL),
    ): List<Found> {
        val end = source.size - TRAILER_BYTES
        val trailer = ByteArray(TRAILER_BYTES)
        if (end < start) damaged(part, Reason.TRUNCATED)
        source.readFully(end, trailer, 0, TRAILER_BYTES)
        if (!trailer.copyOf(6).contentEquals(trailerMagic) || VaultCrypto.readU64(trailer, 6) != source.size) {
            damaged(part, Reason.BAD_LENGTH)
        }
        val out = mutableListOf<Found>()
        var p = start
        val h = ByteArray(HEADER_BYTES)
        while (true) {
            if (p + HEADER_BYTES > end) damaged(part, Reason.TRUNCATED)
            source.readFully(p, h, 0, HEADER_BYTES)
            val type = h[0].toInt() and 0xFF
            val length = VaultCrypto.readU64(h, 1)
            p += HEADER_BYTES
            if (type == TYPE_END) {
                if (length != 0L || p != end) damaged(part, Reason.BAD_LAYOUT)
                return out
            }
            if (length < 0 || p + length > end) damaged(part, Reason.BAD_LENGTH)
            if (type in keep) out += Found(type, p, length)
            p += length
        }
    }

    /**
     * V-23: the sections must be each item's container then its thumbnail's,
     * in index order, and each container's own `item_id` must be the one its
     * place calls for.
     */
    fun matchInOrder(
        source: RandomAccessSource,
        found: List<Found>,
        expected: List<Pair<Int, ByteArray>>,
        part: Part,
    ): List<Found> {
        if (found.size != expected.size) damaged(part, Reason.WRONG_ORDER)
        val id = ByteArray(16)
        for ((f, e) in found.zip(expected)) {
            if (f.type != e.first || f.length < ContainerV2.HEADER_BYTES) damaged(part, Reason.WRONG_ORDER)
            source.readFully(f.offset + ContainerV2.OFFSET_ITEM_ID, id, 0, 16)
            if (!id.contentEquals(e.second)) damaged(part, Reason.WRONG_ORDER)
        }
        return found
    }

    fun readExactly(source: RandomAccessSource, at: Long, n: Int, part: Part): ByteArray {
        if (at < 0 || at + n > source.size) damaged(part, Reason.TRUNCATED)
        return ByteArray(n).also { source.readFully(at, it, 0, n) }
    }
}

/**
 * The 56-byte header a backup file and a backup set's head share (§15.1, the
 * table under [BackupV2]); only the magic and the versions differ. It holds
 * the backup slot's salt and Argon2id parameters, nothing secret.
 */
internal object BackupHeader {
    const val BYTES = 56

    class Parsed(val salt: ByteArray, val ops: Long, val mem: Long, val minReader: Int)

    /** The header for [slot], with its CRC. */
    fun encode(magic: ByteArray, version: Int, minReader: Int, slot: BackupSlotRecord): ByteArray {
        val h = ByteArray(BYTES)
        magic.copyInto(h, 0)
        h[3] = version.toByte()
        h[4] = minReader.toByte()
        VaultCrypto.u32(BYTES.toLong()).copyInto(h, 8)
        VaultCrypto.u16(VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID).copyInto(h, 12)
        slot.salt.copyInto(h, 16)
        VaultCrypto.u32(slot.opsLimit).copyInto(h, 32)
        VaultCrypto.u64(slot.memLimit).copyInto(h, 40)
        VaultCrypto.u32(Crc32.of(h, 0, 48)).copyInto(h, 48)
        return h
    }

    /**
     * The §15.4 checks on [h], in order: magic, CRC, `min_reader_version`,
     * `header_length`, `kdf_algorithm_id`, Argon2id bounds. [minReader] is the
     * version this reader implements; [oldest], for a structure with more
     * than one version in use, the lowest it still reads.
     *
     * @throws DamagedV2Exception naming [part] for any fault.
     * @throws UnsupportedFormatVersionException if `min_reader_version` is above [minReader].
     */
    fun parse(h: ByteArray, magic: ByteArray, minReader: Int, part: Part, oldest: Int = minReader): Parsed {
        fun bad(r: Reason): Nothing = damaged(part, r)
        if (!h.copyOf(3).contentEquals(magic)) bad(Reason.BAD_MAGIC)
        if (VaultCrypto.readU32(h, 48) != Crc32.of(h, 0, 48)) bad(Reason.BAD_CHECKSUM)
        val found = h[4].toInt() and 0xFF
        if (found < oldest) bad(Reason.BAD_VERSION)
        if (found > minReader) throw UnsupportedFormatVersionException(found, minReader)
        if (VaultCrypto.readU32(h, 8) != BYTES.toLong()) bad(Reason.BAD_LENGTH)
        if (HeaderV2.u16(h, 12) != VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID) bad(Reason.BAD_LAYOUT)
        val salt = h.copyOfRange(16, 32)
        val ops = VaultCrypto.readU32(h, 32)
        val mem = VaultCrypto.readU64(h, 40)
        HeaderV2.bounded(ops, mem) ?: bad(Reason.PARAMETERS_OUT_OF_BOUNDS)
        return Parsed(salt, ops, mem, found)
    }
}

/**
 * The opening steps a backup file (§15.4) and a backup set's head (§24.4)
 * share once their structure has been checked. Every key derived here is
 * wiped before returning; the VMK stays the caller's to wipe.
 */
internal object BackupOpening {

    /**
     * Argon2id on [phrase] with [header]'s salt and parameters, then the backup
     * slot. The derived key is wiped.
     *
     * @throws WrongRecoveryPhraseException if the slot does not open.
     */
    fun unlockSlot(phrase: RecoveryPhrase, header: BackupHeader.Parsed, slot: ByteArray): SlotPayload {
        val key = phrase.deriveRecoveryKey(header.salt, header.ops, header.mem)
        try {
            return SlotsV2.openA(key, slot, V2.backupSlotAd(header.salt, header.ops, header.mem))
                ?: throw WrongRecoveryPhraseException()
        } finally {
            key.close()
        }
    }

    /**
     * The info record `nonce(24) || sealed` opened under `backup_info_key` and [ad].
     *
     * @throws VaultTamperedException if it does not open.
     */
    fun openInfo(vmk: SecretBytes, info: ByteArray, ad: ByteArray): ByteArray {
        val k = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        try {
            return openInfoWithKey(k, info, ad)
        } finally {
            k.close()
        }
    }

    /**
     * [openInfo] with `backup_info_key` already in hand. [infoKey] stays the caller's.
     *
     * @throws VaultTamperedException if it does not open.
     */
    fun openInfoWithKey(infoKey: SecretBytes, info: ByteArray, ad: ByteArray): ByteArray =
        VaultCrypto.open(infoKey, info.copyOfRange(0, VaultCrypto.NONCE_BYTES), info.copyOfRange(VaultCrypto.NONCE_BYTES, info.size), ad)

    /**
     * Checks [record] against the info's [indexHash], opens it under
     * `index_key` with [vaultId] and [area], and checks its item count against
     * [itemCount]. The caller closes the manifest.
     *
     * @throws DamagedV2Exception naming [part]: `WRONG_HASH` or `BAD_LAYOUT`.
     * @throws VaultTamperedException if the record does not open.
     */
    fun openIndex(
        vmk: SecretBytes,
        record: ByteArray,
        area: Int,
        vaultId: ByteArray,
        indexHash: ByteArray,
        itemCount: Long,
        part: Part,
    ): ManifestV2 {
        val k = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
        try {
            return openIndexWithKey(k, record, area, vaultId, indexHash, itemCount, part)
        } finally {
            k.close()
        }
    }

    /**
     * [openIndex] with `index_key` already in hand. [indexKey] stays the caller's.
     *
     * @throws DamagedV2Exception naming [part]: `WRONG_HASH` or `BAD_LAYOUT`.
     * @throws VaultTamperedException if the record does not open.
     */
    fun openIndexWithKey(
        indexKey: SecretBytes,
        record: ByteArray,
        area: Int,
        vaultId: ByteArray,
        indexHash: ByteArray,
        itemCount: Long,
        part: Part,
    ): ManifestV2 {
        if (!VaultCrypto.constantTimeEquals(indexHash, VaultCrypto.hash(record))) damaged(part, Reason.WRONG_HASH)
        val manifest = IndexFileV2.openRecord(record, area, indexKey, vaultId).manifest
        if (manifest.items.size.toLong() != itemCount) {
            manifest.close()
            damaged(part, Reason.BAD_LAYOUT)
        }
        return manifest
    }

    /**
     * Opens [item]'s container ([kind] 1 only, W-10) or its thumbnail's from
     * [source], under the area's wrapping key, and checks an item's
     * `true_length` against its `plaintext_size`. The caller closes the reader.
     *
     * @throws DamagedV2Exception naming [Part.ITEM] for a structural fault or the wrong length.
     * @throws VaultTamperedException if the key region or a chunk does not open.
     */
    /**
     * §27.7: a text shard's container from a backup or a set, opened as the area's own (kind 1, its id as associated
     * data). Refused over [SmartShardCodec.MAX_BYTES] of plaintext, before a chunk is opened. The caller closes it.
     */
    fun openShardPiece(source: RandomAccessSource, shard: SmartShard, vmk: SecretBytes, vaultId: ByteArray, area: Int): ContainerV2Reader {
        if (source.size > ContainerV2.containerSize(ItemKind.BLOB, SmartShardCodec.MAX_BYTES.toLong())) damaged(Part.ITEM, Reason.WRONG_SIZE)
        val key = VaultCrypto.deriveSubKey(vmk, ItemKind.BLOB.wrappingSubKey)
        try {
            val reader = ContainerV2Reader.open(
                source, ItemKind.BLOB, ContainerContext.Vault(vaultId, area), shard.id.toByteArray(), KeyRegionOpener.Wrapped(key),
            )
            if (reader.trueLength > SmartShardCodec.MAX_BYTES) {
                reader.close()
                damaged(Part.ITEM, Reason.WRONG_SIZE)
            }
            return reader
        } finally {
            key.close()
        }
    }

    fun openPiece(
        source: RandomAccessSource,
        kind: ItemKind,
        item: ItemV2,
        vmk: SecretBytes,
        vaultId: ByteArray,
        area: Int,
    ): ContainerV2Reader {
        val key = VaultCrypto.deriveSubKey(vmk, kind.wrappingSubKey)
        try {
            val reader = ContainerV2Reader.open(
                source, kind, ContainerContext.Vault(vaultId, area),
                (if (kind == ItemKind.BLOB) item.id else item.thumbId).toByteArray(), KeyRegionOpener.Wrapped(key),
            )
            if (kind == ItemKind.BLOB && reader.trueLength != item.plaintextSize) {
                reader.close()
                damaged(Part.ITEM, Reason.WRONG_SIZE)
            }
            return reader
        } finally {
            key.close()
        }
    }
}

/**
 * The v2 backup file (§17): one area, written while it is open.
 *
 * ```
 * 0    56   backup header (below)
 * 56   128  backup slot: layout A v2, under the recovery phrase with backup_salt
 * 184  104  info record: nonce(24) || sealed(info 64)(80), under backup_info_key
 * 288  8    u64 index_record_length
 * 296  …    the area's sealed index (§10.2), then random filler to index_record_length
 *      …    sections: u8 type | u64 length | container      1 = item, 2 = thumbnail
 *      9    end marker: u8 0 | u64 0
 *      46   trailer: "VBKEND" | u64 total_bytes | BLAKE2b-256 of every preceding byte
 * ```
 *
 * Header:
 * ```
 * 0  3  magic "VBK"            16 16  backup_salt
 * 3  1  backup_version = 2     32  4  backup_opslimit (u32)
 * 4  1  min_reader_version = 2 36  4  reserved2
 * 5  3  reserved               40  8  backup_memlimit (u64)
 * 8  4  header_length = 56     48  4  prefix_crc32 over bytes 0–47
 * 12 2  kdf_algorithm_id = 1   52  4  reserved3
 * 14 2  reserved1
 * ```
 *
 * Info (64): `vault_id(16) || created_at i64 || item_count u32 || index_hash(32) || reserved(4)`,
 * where `index_hash` is BLAKE2b-256 of the `index_record_length` bytes that follow.
 */
object BackupV2 {
    const val HEADER_BYTES = BackupHeader.BYTES
    const val OFFSET_SLOT = 56
    const val OFFSET_INFO = 184
    const val INFO_BYTES = 104
    const val OFFSET_INDEX_LENGTH = 288
    const val OFFSET_INDEX = 296
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x42, 0x4B) // "VBK"
    val TRAILER_MAGIC: ByteArray = "VBKEND".encodeToByteArray()

    /**
     * A backup slot for an area (§17, W-3): its VMK and area number, sealed
     * under the phrase's Argon2id with a salt of its own. Made whenever the
     * phrase is in hand. Draws: salt (16), then the slot's nonce (24) and
     * padding (36). [phrase] and [vmk] stay the caller's.
     */
    fun makeBackupSlot(
        phrase: RecoveryPhrase,
        vmk: SecretBytes,
        area: Int,
        ops: Long,
        mem: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): BackupSlotRecord {
        val salt = random(VaultCrypto.SALT_BYTES)
        val key = phrase.deriveRecoveryKey(salt, ops, mem)
        try {
            val payload = SlotPayload(SecretBytes.adopt(vmk.copyToUnmanagedByteArray()), area, duress = false)
            payload.use { p ->
                return BackupSlotRecord(salt, ops, mem, SlotsV2.sealA(key, p, V2.backupSlotAd(salt, ops, mem), random))
            }
        } finally {
            key.close()
        }
    }

    fun verify(source: RandomAccessSource): Boolean = Sections.verify(source, TRAILER_MAGIC)
}

/**
 * Writes a v2 backup (§17). The caller opens the area, then passes its
 * backup slot, its sealed index record and `backup_info_key`, and adds
 * every item's container and thumbnail in index order with [section].
 * Draws: the index filler, then the info record's nonce (24).
 */
class BackupV2Writer(
    sink: ByteSink,
    backupSlot: BackupSlotRecord,
    infoKey: SecretBytes,
    vaultId: ByteArray,
    createdAt: Long,
    itemCount: Int,
    index: SealedIndexRecord,
    random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    private val out = Sections.Writer(sink, BackupV2.TRAILER_MAGIC)

    init {
        require(vaultId.size == 16)
        val h = BackupHeader.encode(BackupV2.MAGIC, V2.BACKUP_VERSION, V2.BACKUP_MIN_READER_VERSION, backupSlot)

        val sealedIndex = index.bytes
        val record = sealedIndex + random((V2.indexRecordLength(sealedIndex.size.toLong()) - sealedIndex.size).toInt())
        val info = vaultId + VaultCrypto.i64(createdAt) + VaultCrypto.u32(itemCount.toLong()) + VaultCrypto.hash(record) + ByteArray(4)
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealedInfo = VaultCrypto.seal(infoKey, nonce, info, V2.backupInfoAd())

        out.emit(h)
        out.emit(backupSlot.slot)
        out.emit(nonce + sealedInfo)
        out.emit(VaultCrypto.u64(record.size.toLong()))
        out.emit(record)
    }

    /** One container, as it is on disk: type 1 for an item, 2 for its thumbnail. */
    fun section(type: Int, container: RandomAccessSource) = out.section(type, container)

    /** The end marker and the trailer. Returns the file's size. */
    fun finish(): Long = out.finish()
}

/**
 * A v2 backup opened with its phrase (§17 "Opening one"). Holds the area's
 * keys; [close] wipes them and the manifest's key material.
 */
class OpenedBackupV2 internal constructor(
    private val source: RandomAccessSource,
    val area: Int,
    vaultId: ByteArray,
    val createdAt: Long,
    val manifest: ManifestV2,
    private val vmk: SecretBytes,
    private val sections: List<Sections.Found>,
    /** §27.7: each text shard the index lists, with its section; empty when they do not match the index. */
    private val shardSections: List<Pair<SmartShard, Sections.Found>> = emptyList(),
) : AutoCloseable {
    private val vaultIdBytes = vaultId.copyOf()
    val vaultId: ByteArray get() = vaultIdBytes.copyOf()

    /** §27.7: text reading was on in the area this backup was made from. */
    val textOn: Boolean get() = manifest.smart.textReadingOn

    /** §27.7: colours were on in the area this backup was made from. */
    val coloursOn: Boolean get() = manifest.smart?.coloursOn == true

    /** §27.7: how many text shards the backup carries that match its index. */
    val textShardCount: Int get() = shardSections.size

    /**
     * §27.7: the words the backup carries, one shard's body at a time, so only one is open in memory; a bad one is left
     * out (the restored vault reads those photos again). Each body is closed after [each].
     */
    fun eachTextShard(each: (SmartShardBody) -> Unit) {
        for ((shard, f) in shardSections) {
            val body = runCatching {
                BackupOpening.openShardPiece(SourceSlice(source, f.offset, f.length), shard, vmk, vaultIdBytes, area).use { r -> readSmartBody(r, shard) }
            }.getOrNull() ?: continue
            body.use(each)
        }
    }

    /** Opens item [index]'s container (kind 1 only, W-10). The caller closes the reader. */
    fun openItem(index: Int): ContainerV2Reader = open(index, ItemKind.BLOB)

    /** Opens item [index]'s thumbnail. */
    fun openThumbnail(index: Int): ContainerV2Reader = open(index, ItemKind.THUMBNAIL)

    private fun open(index: Int, kind: ItemKind): ContainerV2Reader {
        val f = sections[index * 2 + if (kind == ItemKind.BLOB) 0 else 1]
        return BackupOpening.openPiece(SourceSlice(source, f.offset, f.length), kind, manifest.items[index], vmk, vaultIdBytes, area)
    }

    override fun close() {
        vmk.close()
        manifest.close()
    }

    companion object {
        /**
         * @throws DamagedV2Exception for any structural fault, including
         *   Argon2id parameters outside the bounds (checked before Argon2id runs).
         * @throws WrongRecoveryPhraseException if the phrase does not open the backup slot.
         * @throws VaultTamperedException if anything sealed fails to open after that.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun open(source: RandomAccessSource, phrase: RecoveryPhrase): OpenedBackupV2 {
            val part = Part.BACKUP
            fun bad(r: Reason): Nothing = damaged(part, r)
            val h = Sections.readExactly(source, 0, BackupV2.HEADER_BYTES, part)
            val header = BackupHeader.parse(h, BackupV2.MAGIC, V2.BACKUP_MIN_READER_VERSION, part)

            val slot = Sections.readExactly(source, BackupV2.OFFSET_SLOT.toLong(), V2.SLOT_BYTES, part)
            if (!SlotsV2.isIntact(slot)) bad(Reason.BAD_CHECKSUM)
            val info = Sections.readExactly(source, BackupV2.OFFSET_INFO.toLong(), BackupV2.INFO_BYTES, part)
            val recordLength = VaultCrypto.readU64(Sections.readExactly(source, BackupV2.OFFSET_INDEX_LENGTH.toLong(), 8, part), 0)
            if (recordLength < V2.MIN_INDEX_RECORD_BYTES || recordLength > Sections.MAX_INDEX_BYTES) bad(Reason.BAD_LENGTH)
            val record = Sections.readExactly(source, BackupV2.OFFSET_INDEX.toLong(), recordLength.toInt(), part)
            val all = Sections.scan(
                source, BackupV2.OFFSET_INDEX + recordLength, part, BackupV2.TRAILER_MAGIC,
                keep = setOf(Sections.TYPE_BLOB, Sections.TYPE_THUMBNAIL, Sections.TYPE_SMART),
            )
            val found = all.filter { it.type != Sections.TYPE_SMART }

            val payload = BackupOpening.unlockSlot(phrase, header, slot)
            val vmk = payload.vmk
            try {
                val plainInfo = BackupOpening.openInfo(vmk, info, V2.backupInfoAd())
                val vaultId = plainInfo.copyOfRange(0, 16)
                val createdAt = VaultCrypto.readU64(plainInfo, 16)
                val manifest = BackupOpening.openIndex(
                    vmk, record, payload.area, vaultId, plainInfo.copyOfRange(28, 60), VaultCrypto.readU32(plainInfo, 24), part,
                )
                val expected = manifest.items.flatMap {
                    listOf(Sections.TYPE_BLOB to it.id.toByteArray(), Sections.TYPE_THUMBNAIL to it.thumbId.toByteArray())
                }
                try {
                    Sections.matchInOrder(source, found, expected, part)
                } catch (e: Throwable) {
                    manifest.close()
                    throw e
                }
                return OpenedBackupV2(source, payload.area, vaultId, createdAt, manifest, vmk, found, matchShards(source, manifest, all))
            } catch (e: Throwable) {
                vmk.close()
                throw e
            }
        }
    }
}

