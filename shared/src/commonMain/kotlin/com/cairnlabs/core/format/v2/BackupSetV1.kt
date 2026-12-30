package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.RandomAccessSource

/**
 * A backup set, version 1 (§24): one area's backup as one sealed `head` plus
 * the area's containers as separate pieces, `<item_id hex>.blob` and
 * `<thumb_id hex>.thumb`, byte for byte as on disk.
 *
 * ```
 * 0    56   set header: the §15.1 backup header, magic "VBS", set_version 1, min_reader_version 1
 * 56   128  the area's backup slot (§15.2), unchanged
 * 184  128  info record: nonce(24) || sealed(info 88)(104), under backup_info_key
 * 312  8    u64 index_record_length
 * 320  …    the area's sealed index (children left out), then random filler to index_record_length
 *      46   trailer: "VBSEND" | u64 total_bytes | BLAKE2b-256 of every preceding byte
 * ```
 *
 * Info (88): `vault_id(16) || set_id(16) || generation u64 || created_at i64 ||
 * item_count u32 || reserved(4) || index_hash(32)`, where `index_hash` is
 * BLAKE2b-256 of the `index_record_length` bytes that follow the length.
 * No sections and no end marker: a head is exactly `366 + index_record_length` bytes.
 */
object BackupSetV1 {
    const val HEADER_BYTES = BackupHeader.BYTES
    const val OFFSET_SLOT = 56
    const val OFFSET_INFO = 184
    const val INFO_BYTES = 128
    const val INFO_PLAIN_BYTES = 88
    const val OFFSET_INDEX_LENGTH = 312
    const val OFFSET_INDEX = 320
    val MAGIC: ByteArray = "VBS".encodeToByteArray()
    val TRAILER_MAGIC: ByteArray = "VBSEND".encodeToByteArray()
    const val HEAD = "head"
    const val HEAD_NEW = "head.new"

    /** The bytes around the index record: `366`, so a head is `366 + index_record_length` (§24.1). */
    const val FIXED_BYTES = OFFSET_INDEX + Sections.TRAILER_BYTES

    /** §24.4: the smallest head, with a 524,288-byte index record. */
    const val MIN_HEAD_BYTES = FIXED_BYTES + V2.MIN_INDEX_RECORD_BYTES

    /** §24.4: the largest head, with a 67,108,864-byte index record ([Sections.MAX_INDEX_BYTES]). */
    const val MAX_HEAD_BYTES = FIXED_BYTES + Sections.MAX_INDEX_BYTES

    /** §24.2: a set's folder, `set_id` as 32 lowercase hex characters. */
    fun folderName(setId: ByteArray): String = ObjectId.of(setId).toHex()

    /** §24.2: `<item_id hex>.blob` for an item, `<thumb_id hex>.thumb` for a thumbnail. */
    fun pieceName(id: ObjectId, kind: ItemKind): String =
        id.toHex() + if (kind == ItemKind.THUMBNAIL) ".thumb" else ".blob"

    /**
     * The head (§24.3) of [area], from its open [manifest]. **It seals the
     * index itself, with `children` left out** (§15.3), so a decoy's master key
     * can never reach a head, whatever the caller passes; the slot and the
     * item count come from [manifest] too. [indexKey] and [infoKey] stay the
     * caller's, and [manifest] is not changed. Draws: the index record's
     * (as [IndexFileV2.sealRecord]), then the filler, then the info nonce (24).
     *
     * @throws IllegalArgumentException, before anything is drawn, if [vaultId]
     *   or [setId] is not 16 bytes, [generation] is below 1, [manifest] has no
     *   backup slot, or an entry still has `pending_fold` (its fold key would
     *   be sealed into the head; the fold finishes at unlock, §14.4); and after
     *   sealing, if the index is too large for a head the reader would open.
     */
    fun writeHead(
        manifest: ManifestV2,
        area: Int,
        indexKey: SecretBytes,
        infoKey: SecretBytes,
        vaultId: ByteArray,
        setId: ByteArray,
        generation: Long,
        createdAt: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
        /** §27.7: the `smart` the head keeps (text reading's, [textForBackup]); null for none, as before. */
        smart: SmartState? = null,
    ): ByteArray {
        require(vaultId.size == 16) { "vault_id must be 16 bytes" }
        require(setId.size == 16) { "set_id must be 16 bytes" }
        require(generation >= 1) { "generation starts at 1" }
        val slot = requireNotNull(manifest.backupSlot) { "every v2 area has a backup slot" }
        require(manifest.items.none { it.pendingFold != null }) { "a head is made only when nothing is mid-fold" }
        // P19.1: a backup never holds the words (the phrase opens it) nor the "not saved" flag. §8.4: nor `backup_only`.
        // §27.7: of the smart index, only what the caller passes, text reading's.
        val forHead = manifest.copy(children = emptyList(), recoveryEntropy = null, wordsNotSaved = false, backupOnly = emptyList(), smart = smart.textForBackup())
        val index = IndexFileV2.sealRecord(forHead, area, indexKey, vaultId, random)
        val itemCount = forHead.items.size
        val recordLength = V2.indexRecordLength(index.size.toLong())
        requireHeadFits(recordLength)
        val h = BackupHeader.encode(MAGIC, V2.SET_VERSION, V2.SET_MIN_READER_VERSION, slot)
        val sealedIndex = index.bytes
        val record = sealedIndex + random((recordLength - sealedIndex.size).toInt())
        val info = vaultId + setId + VaultCrypto.u64(generation) + VaultCrypto.i64(createdAt) +
            VaultCrypto.u32(itemCount.toLong()) + ByteArray(4) + VaultCrypto.hash(record)
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealedInfo = VaultCrypto.seal(infoKey, nonce, info, V2.backupSetInfoAd())

        val body = h + slot.slot + nonce + sealedInfo + VaultCrypto.u64(record.size.toLong()) + record +
            TRAILER_MAGIC + VaultCrypto.u64(OFFSET_INDEX.toLong() + record.size + Sections.TRAILER_BYTES)
        return body + VaultCrypto.hash(body)
    }

    /** A record over [Sections.MAX_INDEX_BYTES] makes a head no reader opens (§24.4). */
    internal fun requireHeadFits(recordLength: Long) =
        require(recordLength <= Sections.MAX_INDEX_BYTES) { "the sealed index is too large for a head" }

    /**
     * §24.4's first check: the trailer. Needs no key. A source whose size is
     * outside [MIN_HEAD_BYTES]..[MAX_HEAD_BYTES] fails without being hashed,
     * so a stray multi-gigabyte `head.new` costs nothing.
     */
    fun verify(head: RandomAccessSource): Boolean =
        head.size in MIN_HEAD_BYTES..MAX_HEAD_BYTES && Sections.verify(head, TRAILER_MAGIC)

    /** §24.6: a `head.new` whose trailer verifies, else `head`. Needs no key. */
    fun chooseHead(head: RandomAccessSource?, headNew: RandomAccessSource?): RandomAccessSource? =
        if (headNew != null && verify(headNew)) headNew else head

    /**
     * Whether [head] is [area]'s own, read with the unlocked area's
     * [indexKey] and [infoKey] instead of the phrase: no Argon2id. Runs §24.4's
     * checks before Argon2id, then opens the info record under [infoKey],
     * checks its `vault_id` against [vaultId] and `index_hash`, and opens the
     * index record with [vaultId] and [area]. The manifest it opens is closed
     * before returning. The keys stay the caller's.
     *
     * Returns null, and does not throw, for anything in the head's bytes: a
     * trailer, header or length that fails §24.4, an info record that does not
     * open under [infoKey] (another area's head, a decoy's keys), another
     * vault's `vault_id`, or an index record that does not match or open.
     */
    fun readOwnHead(head: RandomAccessSource, area: Int, indexKey: SecretBytes, infoKey: SecretBytes, vaultId: ByteArray): OwnHead? =
        readOwn(head, area, indexKey, infoKey, vaultId) { info, manifest -> OwnHead(info.copyOfRange(16, 32), VaultCrypto.readU64(info, 32), manifest.generation, manifest.smart) }

    /** [read] gets the opened info record and the index, which is closed afterwards. */
    private fun <R> readOwn(head: RandomAccessSource, area: Int, indexKey: SecretBytes, infoKey: SecretBytes, vaultId: ByteArray, read: (ByteArray, ManifestV2) -> R?): R? =
        try {
            val parts = readParts(head)
            val info = BackupOpening.openInfoWithKey(infoKey, parts.info, V2.backupSetInfoAd())
            if (!info.copyOfRange(0, 16).contentEquals(vaultId)) {
                null
            } else {
                BackupOpening.openIndexWithKey(
                    indexKey, parts.record, area, vaultId, info.copyOfRange(56, 88), VaultCrypto.readU32(info, 48), Part.BACKUP,
                ).use { manifest -> read(info, manifest) }
            }
        } catch (e: VaultTamperedException) {
            null // DamagedV2Exception too: a structural fault
        } catch (e: UnsupportedFormatVersionException) {
            null
        } catch (e: MalformedManifestException) {
            null
        }

    /**
     * §26.14: the names of the pieces that [head] lists, if it is [area]'s own head of the set [setId], read as [readOwnHead]
     * reads it; null if it is not, or does not open.
     */
    fun piecesNamed(head: RandomAccessSource, area: Int, indexKey: SecretBytes, infoKey: SecretBytes, vaultId: ByteArray, setId: ByteArray): Set<String>? =
        readOwn(head, area, indexKey, infoKey, vaultId) { info, manifest ->
            if (!info.copyOfRange(16, 32).contentEquals(setId)) null
            else manifest.items.flatMapTo(HashSet(manifest.items.size * 4)) { listOf(pieceName(it.id, ItemKind.BLOB), pieceName(it.thumbId, ItemKind.THUMBNAIL)) }
        }

    /** How many leading bytes of a head [headGenerationOf] needs: the set header, the slot and the info record. */
    const val GENERATION_PREFIX_BYTES = OFFSET_INFO + INFO_BYTES

    /**
     * §26.11: the `generation` of a head of this vault, read from its first
     * [GENERATION_PREFIX_BYTES] bytes alone (the info record is sealed, so
     * the number cannot be forged without the key), or null if they are not
     * a head of [vaultId]. A v2 device asks this before every upload, so no
     * whole head (half a megabyte at least) is downloaded for it.
     */
    fun headGenerationOf(prefix: ByteArray, infoKey: SecretBytes, vaultId: ByteArray): Long? = try {
        if (prefix.size < GENERATION_PREFIX_BYTES || !prefix.copyOfRange(0, 3).contentEquals(MAGIC)) {
            null
        } else {
            val info = BackupOpening.openInfoWithKey(infoKey, prefix.copyOfRange(OFFSET_INFO, OFFSET_INFO + INFO_BYTES), V2.backupSetInfoAd())
            if (info.copyOfRange(0, 16).contentEquals(vaultId)) VaultCrypto.readU64(info, 32) else null
        }
    } catch (e: VaultTamperedException) {
        null
    }

    /** A head's parts once §24.4's checks before Argon2id have passed. */
    internal class Parts(val header: BackupHeader.Parsed, val slot: ByteArray, val info: ByteArray, val record: ByteArray)

    /**
     * §24.4's checks before Argon2id, in order: the size range (BAD_LENGTH,
     * nothing hashed), the trailer (WRONG_HASH), the header, the slot's CRC,
     * the index length and the file's size against it.
     *
     * @throws DamagedV2Exception naming [Part.BACKUP] for any fault.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     */
    internal fun readParts(head: RandomAccessSource): Parts {
        val part = Part.BACKUP
        fun bad(r: Reason): Nothing = damaged(part, r)
        // The same size range verify() refuses unhashed; checked here first to name it.
        if (head.size !in MIN_HEAD_BYTES..MAX_HEAD_BYTES) bad(Reason.BAD_LENGTH)
        if (!verify(head)) bad(Reason.WRONG_HASH)
        val h = Sections.readExactly(head, 0, HEADER_BYTES, part)
        val header = BackupHeader.parse(h, MAGIC, V2.SET_MIN_READER_VERSION, part)

        val slot = Sections.readExactly(head, OFFSET_SLOT.toLong(), V2.SLOT_BYTES, part)
        if (!SlotsV2.isIntact(slot)) bad(Reason.BAD_CHECKSUM)
        val info = Sections.readExactly(head, OFFSET_INFO.toLong(), INFO_BYTES, part)
        val recordLength = VaultCrypto.readU64(Sections.readExactly(head, OFFSET_INDEX_LENGTH.toLong(), 8, part), 0)
        if (recordLength < V2.MIN_INDEX_RECORD_BYTES || recordLength > Sections.MAX_INDEX_BYTES) bad(Reason.BAD_LENGTH)
        if (head.size != OFFSET_INDEX + recordLength + Sections.TRAILER_BYTES) bad(Reason.BAD_LENGTH)
        val record = Sections.readExactly(head, OFFSET_INDEX.toLong(), recordLength.toInt(), part)
        return Parts(header, slot, info, record)
    }
}

/**
 * What [BackupSetV1.readOwnHead] learns from an area's own head: its
 * `set_id`, its head `generation` (§24.1), and the generation of the index
 * sealed in it (§8.2).
 */
class OwnHead(
    val setId: ByteArray,
    val generation: Long,
    val indexGeneration: Long,
    /** §27.7: the `smart` the head keeps, text reading's; null for none. */
    val text: SmartState? = null,
)

/**
 * A backup set's head opened with its phrase (§24.4). Holds the area's VMK;
 * [close] wipes it and the manifest's key material. Pieces are handed in by
 * the caller, one at a time, and checked as §24.5.
 */
class OpenedBackupSet internal constructor(
    val area: Int,
    vaultId: ByteArray,
    setId: ByteArray,
    val generation: Long,
    val createdAt: Long,
    val manifest: ManifestV2,
    private val vmk: SecretBytes,
) : AutoCloseable {
    private val vaultIdBytes = vaultId.copyOf()
    private val setIdBytes = setId.copyOf()
    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val setId: ByteArray get() = setIdBytes.copyOf()

    /** Each item's `.blob` then its `.thumb`, in index order (§24.5). */
    fun pieceNames(): List<String> = manifest.items.flatMap {
        listOf(BackupSetV1.pieceName(it.id, ItemKind.BLOB), BackupSetV1.pieceName(it.thumbId, ItemKind.THUMBNAIL))
    }

    /** §27.7: text reading was on in the area this head was made from. */
    val textOn: Boolean get() = manifest.smart.textReadingOn

    /** §27.7: colours were on in the area this head was made from. */
    val coloursOn: Boolean get() = manifest.smart?.coloursOn == true

    /**
     * §27.7: the words the set carries, one shard at a time: each listed text shard whose piece [open] finds, opens and
     * is whole. A missing or bad one is left out. Each body is closed after [each].
     */
    fun eachTextShard(open: (String) -> RandomAccessSource?, each: (SmartShardBody) -> Unit) {
        for (shard in manifest.smart?.shards.orEmpty().filter { it.kind in SmartShard.CARRIED }) {
            val body = runCatching {
                val piece = open(BackupSetV1.pieceName(shard.id, ItemKind.BLOB)) ?: return@runCatching null
                try {
                    BackupOpening.openShardPiece(piece, shard, vmk, vaultIdBytes, area).use { r -> readSmartBody(r, shard) }
                } finally {
                    (piece as? AutoCloseable)?.close()
                }
            }.getOrNull() ?: continue
            body.use(each)
        }
    }

    /** Opens item [index]'s piece (kind 1 only). The caller closes the reader. */
    fun openItem(index: Int, piece: RandomAccessSource): ContainerV2Reader = open(index, ItemKind.BLOB, piece)

    /** Opens item [index]'s thumbnail piece. */
    fun openThumbnail(index: Int, piece: RandomAccessSource): ContainerV2Reader = open(index, ItemKind.THUMBNAIL, piece)

    private fun open(index: Int, kind: ItemKind, piece: RandomAccessSource): ContainerV2Reader {
        val item = manifest.items[index]
        val trueLength = if (kind == ItemKind.BLOB) item.plaintextSize else 0L
        if (piece.size != ContainerV2.containerSize(kind, trueLength)) damaged(Part.ITEM, Reason.WRONG_SIZE)
        return BackupOpening.openPiece(piece, kind, item, vmk, vaultIdBytes, area)
    }

    /** A copy of the area's VMK, for a join that keeps it (§26.12). The caller closes it. */
    internal fun copyVmk(): SecretBytes = SecretBytes.adopt(vmk.copyToUnmanagedByteArray())

    override fun close() {
        vmk.close()
        manifest.close()
    }

    companion object {
        /**
         * Opens [head] (§24.4). [expectedSetId] is the set folder's name, when
         * opened from one.
         *
         * @throws DamagedV2Exception for a structural fault. Before Argon2id
         *   runs: the file's size (outside [BackupSetV1.MIN_HEAD_BYTES]..
         *   [BackupSetV1.MAX_HEAD_BYTES], BAD_LENGTH, nothing hashed), the
         *   trailer, the header, the slot's CRC, the index length and the
         *   file's size against it. After the slot opens: `index_hash` not
         *   matching the record (WRONG_HASH), the index's item count not
         *   matching `item_count` (BAD_LAYOUT), and `set_id` not matching
         *   [expectedSetId] (BAD_LAYOUT).
         * @throws WrongRecoveryPhraseException if the phrase does not open the backup slot.
         * @throws VaultTamperedException if anything sealed fails to open after that.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun open(head: RandomAccessSource, phrase: RecoveryPhrase, expectedSetId: ByteArray? = null): OpenedBackupSet {
            val part = Part.BACKUP
            val parts = BackupSetV1.readParts(head)

            val payload = BackupOpening.unlockSlot(phrase, parts.header, parts.slot)
            val vmk = payload.vmk
            try {
                val plainInfo = BackupOpening.openInfo(vmk, parts.info, V2.backupSetInfoAd())
                val vaultId = plainInfo.copyOfRange(0, 16)
                val setId = plainInfo.copyOfRange(16, 32)
                val generation = VaultCrypto.readU64(plainInfo, 32)
                val createdAt = VaultCrypto.readU64(plainInfo, 40)
                val manifest = BackupOpening.openIndex(
                    vmk, parts.record, payload.area, vaultId, plainInfo.copyOfRange(56, 88), VaultCrypto.readU32(plainInfo, 48), part,
                )
                if (expectedSetId != null && !expectedSetId.contentEquals(setId)) {
                    manifest.close()
                    damaged(part, Reason.BAD_LAYOUT)
                }
                return OpenedBackupSet(payload.area, vaultId, setId, generation, createdAt, manifest, vmk)
            } catch (e: Throwable) {
                vmk.close()
                throw e
            }
        }
    }
}
