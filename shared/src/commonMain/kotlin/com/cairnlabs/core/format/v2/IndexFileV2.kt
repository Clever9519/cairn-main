package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason

/**
 * One area's sealed index: the head and the body, without filler (§10.2).
 *
 * ```
 * head_nonce(24) || sealed(head 16)(32) || body_nonce(24) || sealed(body)
 * head = u32 body_ct_length || u64 generation || 4 reserved
 * ```
 *
 * `body_ct_length` is the sealed body's length, tag included. The anchor
 * hashes exactly these bytes (§12), and a backup carries them (§17).
 */
class SealedIndexRecord internal constructor(bytes: ByteArray) {
    private val b = bytes.copyOf()
    val bytes: ByteArray get() = b.copyOf()
    val size: Int get() = b.size
    fun hash(): ByteArray = VaultCrypto.hash(b)
}

/** What [IndexFileV2.openRecord] found: the manifest (owned; close it) and the sealed bytes. */
class OpenedIndexRecord internal constructor(val manifest: ManifestV2, val sealed: SealedIndexRecord) : AutoCloseable {
    override fun close() = manifest.close()
}

/**
 * The `index` file (§10.1): one record per area, every record the same length.
 *
 * ```
 * 0   3  magic "VLI"           8   2  area_count = 3
 * 3   1  index_version = 1     10  2  reserved2
 * 4   1  min_reader_version=1  12  4  record_length (u32)
 * 5   3  reserved              16  …  3 × record_length, area 0 first
 * ```
 */
object IndexFileV2 {

    const val HEADER_BYTES = 16
    const val HEAD_SEALED_BYTES = 32
    const val RECORD_PREFIX_BYTES = 2 * VaultCrypto.NONCE_BYTES + HEAD_SEALED_BYTES // 80 before the body's ciphertext
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x49) // "VLI"

    /**
     * Seals [manifest] as [area]'s record. Draws head nonce (24), then body
     * nonce (24). The serialized body is wiped once sealed.
     */
    fun sealRecord(
        manifest: ManifestV2,
        area: Int,
        indexKey: SecretBytes,
        vaultId: ByteArray,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): SealedIndexRecord {
        val body = ManifestV2Codec.encode(manifest)
        try {
            val headNonce = random(VaultCrypto.NONCE_BYTES)
            val bodyNonce = random(VaultCrypto.NONCE_BYTES)
            val sealedBody = VaultCrypto.seal(indexKey, bodyNonce, body, V2.indexBodyAd(vaultId, area, manifest.generation))
            val head = VaultCrypto.u32(sealedBody.size.toLong()) + VaultCrypto.u64(manifest.generation) + ByteArray(4)
            val sealedHead = VaultCrypto.seal(indexKey, headNonce, head, V2.indexHeadAd(vaultId, area))
            return SealedIndexRecord(headNonce + sealedHead + bodyNonce + sealedBody)
        } finally {
            VaultCrypto.wipe(body)
        }
    }

    /**
     * Opens a record (the full record, filler and all, or just the sealed
     * part) as [area]'s. Needs only the area's own key: the generation is in
     * the sealed head (W-11). Whether it is the *right* generation is the
     * anchor's job (§12).
     *
     * @throws DamagedV2Exception if the head names a body longer than the record.
     * @throws VaultTamperedException if it does not open under this key and area.
     */
    fun openRecord(record: ByteArray, area: Int, indexKey: SecretBytes, vaultId: ByteArray): OpenedIndexRecord {
        if (record.size < RECORD_PREFIX_BYTES + VaultCrypto.TAG_BYTES) damaged(Part.INDEX, Reason.TRUNCATED)
        val head = VaultCrypto.open(
            indexKey,
            record.copyOfRange(0, 24),
            record.copyOfRange(24, 24 + HEAD_SEALED_BYTES),
            V2.indexHeadAd(vaultId, area),
        )
        val bodyLength = VaultCrypto.readU32(head, 0)
        val generation = VaultCrypto.readU64(head, 4)
        if (generation < 1) throw VaultTamperedException()
        val end = RECORD_PREFIX_BYTES.toLong() + bodyLength
        if (bodyLength < VaultCrypto.TAG_BYTES || end > record.size) damaged(Part.INDEX, Reason.BAD_LENGTH)
        val plain = VaultCrypto.open(
            indexKey,
            record.copyOfRange(56, 80),
            record.copyOfRange(80, end.toInt()),
            V2.indexBodyAd(vaultId, area, generation),
        )
        try {
            val manifest = ManifestV2Codec.decode(plain)
            if (manifest.generation != generation) {
                manifest.close()
                throw VaultTamperedException()
            }
            return OpenedIndexRecord(manifest, SealedIndexRecord(record.copyOfRange(0, end.toInt())))
        } finally {
            VaultCrypto.wipe(plain)
        }
    }

    /** A parsed `index` file: the record length and each area's record, filler and all. */
    class Parsed internal constructor(val recordLength: Int, private val records: List<ByteArray>) {
        fun record(area: Int): ByteArray = records[area].copyOf()
    }

    /**
     * The reader checks of §10.1 (V-9): the magic, versions, `area_count` = 3,
     * `record_length` at least 512 KiB and a multiple of 4,096, and the file
     * exactly `16 + 3 × record_length` bytes.
     */
    fun parse(bytes: ByteArray): Parsed {
        fun bad(r: Reason): Nothing = damaged(Part.INDEX, r)
        if (bytes.size < HEADER_BYTES) bad(Reason.TRUNCATED)
        if (!bytes.copyOf(3).contentEquals(MAGIC)) bad(Reason.BAD_MAGIC)
        val minReader = bytes[4].toInt() and 0xFF
        if (minReader < V2.INDEX_MIN_READER_VERSION) bad(Reason.BAD_VERSION)
        if (minReader > V2.INDEX_MIN_READER_VERSION) throw UnsupportedFormatVersionException(minReader, V2.INDEX_MIN_READER_VERSION)
        if (HeaderV2.u16(bytes, 8) != V2.AREA_COUNT) bad(Reason.BAD_LAYOUT)
        val recordLength = VaultCrypto.readU32(bytes, 12)
        if (recordLength < V2.MIN_INDEX_RECORD_BYTES || recordLength % 4096 != 0L) bad(Reason.BAD_LENGTH)
        if (bytes.size.toLong() != HEADER_BYTES + V2.AREA_COUNT * recordLength) bad(Reason.BAD_LENGTH)
        val n = recordLength.toInt()
        return Parsed(n, List(V2.AREA_COUNT) { a -> bytes.copyOfRange(HEADER_BYTES + a * n, HEADER_BYTES + (a + 1) * n) })
    }

    /**
     * A new `index` file for a commit by [area] (§10.2): its record sealed
     * afresh (with fresh filler), **every other record copied byte for byte**,
     * lengthened with random bytes if `record_length` grew. The length only
     * grows: the larger of [current]'s and what [sealed] needs.
     *
     * [current] is null at creation: the other records are then random, as
     * unused areas' are. [shrink] is the duress erase's one exception (§15
     * step 3): the length becomes what [sealed] alone needs, and every other
     * record is random. Draws filler for [area] first, then for each other
     * area that needs random bytes, in area order.
     */
    fun write(
        current: Parsed?,
        area: Int,
        sealed: SealedIndexRecord,
        shrink: Boolean = false,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray = writeMany(current, mapOf(area to sealed), shrink, random)

    /**
     * As [write] for several areas at once: setting up a decoy writes the
     * parent's and the child's records in one commit (§5 step 1).
     */
    fun writeMany(
        current: Parsed?,
        records: Map<Int, SealedIndexRecord>,
        shrink: Boolean = false,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
        randomAreas: Set<Int> = emptySet(),
    ): ByteArray {
        require(records.isNotEmpty() && records.keys.all { it in 0 until V2.AREA_COUNT })
        val needed = V2.indexRecordLength(records.values.maxOf { it.size }.toLong())
        val length = if (shrink || current == null) needed else maxOf(needed, current.recordLength.toLong())
        require(length <= Int.MAX_VALUE / V2.AREA_COUNT) { "index too large" }
        val n = length.toInt()
        val out = ByteArray(HEADER_BYTES + V2.AREA_COUNT * n)
        MAGIC.copyInto(out, 0)
        out[3] = V2.INDEX_VERSION.toByte()
        out[4] = V2.INDEX_MIN_READER_VERSION.toByte()
        VaultCrypto.u16(V2.AREA_COUNT).copyInto(out, 8)
        VaultCrypto.u32(length).copyInto(out, 12)
        val order = records.keys.sorted() + (0 until V2.AREA_COUNT).filter { it !in records }
        for (a in order) {
            val at = HEADER_BYTES + a * n
            val own = records[a]
            val record = when {
                own != null -> own.bytes.let { it + random(n - it.size) }
                current == null || shrink || a in randomAreas -> random(n)
                else -> current.record(a).let { if (it.size < n) it + random(n - it.size) else it }
            }
            record.copyInto(out, at)
        }
        return out
    }
}
