package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.Crc32

/**
 * `vault.state`, version 2 (§12): one anchor record per area.
 *
 * ```
 * 0   3  magic "VSA"
 * 3   1  version = 2
 * 4   1  min_reader_version = 2
 * 5   3  reserved
 * 8   3 × 256  records, area 0 first: nonce(24) || sealed(216)(232)
 * ```
 *
 * A record's 216-byte payload is v1 §7's 192 bytes (committed and pending
 * `(generation, index hash, header hash)`, the migration fields) and 24
 * reserved. The hashes are [indexHash] and [headerHash]: the area's own
 * sealed index record, and the prefix with the area's own row of slots.
 */
object AnchorV2 {

    const val SIZE = 8 + V2.AREA_COUNT * 256
    const val RECORD_BYTES = 256
    private const val PAYLOAD_BYTES = 216
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x53, 0x41) // "VSA"

    /** §12: BLAKE2b of the area's head and body ciphertext (§10.2), not the whole file. */
    fun indexHash(record: SealedIndexRecord): ByteArray = record.hash()

    /**
     * §12: BLAKE2b of the header prefix without its CRC (bytes 0–91) and the
     * area's own row of slots, unlock, recovery, duress, in use or not. Slot
     * 2 is in no area's hash (§6.3).
     */
    fun headerHash(header: HeaderV2, area: Int): ByteArray {
        var input = header.prefixForHash()
        for (i in SlotTable.row(area)) input += header.slot(i)
        return VaultCrypto.hash(input)
    }

    /** Seals [record] as [area]'s 256 bytes. Draws the nonce (24). */
    fun sealRecord(
        record: VaultStateRecord,
        area: Int,
        stateKey: SecretBytes,
        vaultId: ByteArray,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        val plain = ByteArray(PAYLOAD_BYTES)
        writeCommit(plain, 0, record.committed)
        record.pending?.let { writeCommit(plain, 72, it) }
        plain[144] = record.migrationTargetVersion.toByte()
        record.migrationLastItem.copyInto(plain, 145)
        val nonce = random(VaultCrypto.NONCE_BYTES)
        return nonce + VaultCrypto.seal(stateKey, nonce, plain, V2.stateAd(vaultId, area))
    }

    /**
     * A new `vault.state` with [records] (area → sealed 256 bytes) and every
     * other record copied from [current], or random at creation. Two records
     * at once is a parent's change to a child's slot (§12). Draws 256 random
     * bytes per missing record, in area order.
     */
    fun write(
        current: ByteArray?,
        records: Map<Int, ByteArray>,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        require(records.values.all { it.size == RECORD_BYTES })
        if (current != null) parse(current)
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = V2.STATE_VERSION.toByte()
        out[4] = V2.STATE_MIN_READER_VERSION.toByte()
        for (a in 0 until V2.AREA_COUNT) {
            val r = records[a] ?: current?.copyOfRange(8 + a * RECORD_BYTES, 8 + (a + 1) * RECORD_BYTES) ?: random(RECORD_BYTES)
            r.copyInto(out, 8 + a * RECORD_BYTES)
        }
        return out
    }

    /** Structural checks only. @throws DamagedV2Exception */
    fun parse(bytes: ByteArray) {
        if (bytes.size != SIZE) damaged(Part.STATE, Reason.BAD_LENGTH)
        if (!bytes.copyOf(3).contentEquals(MAGIC)) damaged(Part.STATE, Reason.BAD_MAGIC)
        val minReader = bytes[4].toInt() and 0xFF
        if (minReader < V2.STATE_MIN_READER_VERSION) damaged(Part.STATE, Reason.BAD_VERSION)
        if (minReader > V2.STATE_MIN_READER_VERSION) throw UnsupportedFormatVersionException(minReader, V2.STATE_MIN_READER_VERSION)
    }

    /** Opens [area]'s record. @throws com.cairnlabs.core.crypto.VaultTamperedException if it does not open. */
    fun openRecord(bytes: ByteArray, area: Int, stateKey: SecretBytes, vaultId: ByteArray): VaultStateRecord {
        parse(bytes)
        val r = bytes.copyOfRange(8 + area * RECORD_BYTES, 8 + (area + 1) * RECORD_BYTES)
        val plain = VaultCrypto.open(stateKey, r.copyOfRange(0, 24), r.copyOfRange(24, RECORD_BYTES), V2.stateAd(vaultId, area))
        val committed = VaultCrypto.readU64(plain, 0)
        if (committed < 1) damaged(Part.STATE, Reason.FAILED_TO_OPEN)
        val pending = VaultCrypto.readU64(plain, 72)
        if (pending < 0) damaged(Part.STATE, Reason.FAILED_TO_OPEN)
        return VaultStateRecord(
            committed = readCommit(plain, 0),
            pending = if (pending == 0L) null else readCommit(plain, 72),
            migrationTargetVersion = plain[144].toInt() and 0xFF,
            migrationLastItem = plain.copyOfRange(145, 161),
        )
    }

    private fun writeCommit(into: ByteArray, offset: Int, c: Commit) {
        VaultCrypto.u64(c.generation).copyInto(into, offset)
        c.manifestHash.copyInto(into, offset + 8)
        c.headerHash.copyInto(into, offset + 40)
    }

    private fun readCommit(from: ByteArray, offset: Int) = Commit(
        generation = VaultCrypto.readU64(from, offset),
        manifestHash = from.copyOfRange(offset + 8, offset + 40),
        headerHash = from.copyOfRange(offset + 40, offset + 72),
    )
}

/**
 * `vault.attempts`, version 3 (§13): v1 §8's 32 bytes exactly, with the
 * version bytes at 3. What changed is the rule, not the layout: an unlock no
 * longer clears the count; it falls by one every [FALL_MS] without a wrong
 * guess. The rule itself is the engine's (P14.5).
 */
object AttemptsV2 {

    const val SIZE = 32
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x41, 0x54) // "VAT"

    /** §13: the count falls by one for every 2 hours since the last wrong guess. */
    const val FALL_MS = 2L * 60 * 60 * 1000

    /** A well-formed file with every field as given. */
    fun encode(failedAttempts: Long, bootCount: Long = 0, lockoutStartedAt: Long = 0, lockoutMs: Long = 0): ByteArray {
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = V2.ATTEMPTS_VERSION.toByte()
        out[4] = V2.ATTEMPTS_MIN_READER_VERSION.toByte()
        VaultCrypto.u32(failedAttempts).copyInto(out, 8)
        VaultCrypto.u32(bootCount).copyInto(out, 12)
        VaultCrypto.i64(lockoutStartedAt).copyInto(out, 16)
        VaultCrypto.u32(lockoutMs).copyInto(out, 24)
        VaultCrypto.u32(Crc32.of(out, 0, 28)).copyInto(out, 28)
        return out
    }

    fun encode(state: com.cairnlabs.core.format.AttemptsState.Known): ByteArray =
        encode(state.failedAttempts, state.bootCount, state.lockoutStartedAt, state.lockoutMs)

    /** Never throws. Anything but a well-formed version 3 file is damaged and fails closed (§11). */
    fun decode(bytes: ByteArray?): com.cairnlabs.core.format.AttemptsState {
        if (bytes == null || failedAttempts(bytes) == null) return com.cairnlabs.core.format.AttemptsState.Damaged
        val startedAt = VaultCrypto.readU64(bytes, 16)
        if (startedAt < 0) return com.cairnlabs.core.format.AttemptsState.Damaged
        return com.cairnlabs.core.format.AttemptsState.Known(
            failedAttempts = VaultCrypto.readU32(bytes, 8),
            bootCount = VaultCrypto.readU32(bytes, 12),
            lockoutStartedAt = startedAt,
            lockoutMs = VaultCrypto.readU32(bytes, 24),
        )
    }

    /** `failed_attempts`, or null for anything v1 §8 calls damaged (fail closed), version 2 included. */
    fun failedAttempts(bytes: ByteArray): Long? {
        if (bytes.size != SIZE || !bytes.copyOf(3).contentEquals(MAGIC)) return null
        if (VaultCrypto.readU32(bytes, 28) != Crc32.of(bytes, 0, 28)) return null
        if ((bytes[4].toInt() and 0xFF) != V2.ATTEMPTS_MIN_READER_VERSION) return null
        return VaultCrypto.readU32(bytes, 8)
    }
}
