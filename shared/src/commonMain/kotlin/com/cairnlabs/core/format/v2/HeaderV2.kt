package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.Crc32

/**
 * `vault.hdr`, format 3 (§6.1): a 96-byte prefix and 16 slots of 128 bytes,
 * 2,144 bytes in all.
 *
 * ```
 * 0   3  magic "VLT"            20  16 vault_id
 * 3   1  format_version = 3     36  16 unlock_salt
 * 4   1  min_reader_version = 3 52  16 recovery_salt
 * 5   3  reserved               68   4 unlock_opslimit    72 8 unlock_memlimit
 * 8   4  header_length = 2144   80   4 recovery_opslimit  84 8 recovery_memlimit
 * 12  2  kdf_algorithm_id = 1   92   4 header_crc32 over bytes 0–91
 * 14  2  slot_count = 16        96 2048 slot_table
 * 16  2  slot_size = 128
 * 18  2  reserved2
 * ```
 *
 * **The prefix never changes after creation** (W-12), and its CRC covers the
 * prefix only: each slot carries its own (§6.1), so one area rewriting its
 * slots never touches a CRC that covers another's.
 */
class HeaderV2(
    vaultId: ByteArray,
    unlockSalt: ByteArray,
    recoverySalt: ByteArray,
    val unlockParameters: Argon2idParameters,
    val recoveryParameters: Argon2idParameters,
    slotTable: ByteArray,
) {
    private val vaultIdBytes = vaultId.copyOf()
    private val unlockSaltBytes = unlockSalt.copyOf()
    private val recoverySaltBytes = recoverySalt.copyOf()
    private val slots = slotTable.copyOf()

    init {
        require(vaultIdBytes.size == 16 && unlockSaltBytes.size == 16 && recoverySaltBytes.size == 16)
        require(slots.size == TABLE_BYTES) { "slot table must be $TABLE_BYTES bytes" }
    }

    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val unlockSalt: ByteArray get() = unlockSaltBytes.copyOf()
    val recoverySalt: ByteArray get() = recoverySaltBytes.copyOf()
    val slotTable: ByteArray get() = slots.copyOf()

    fun slot(index: Int): ByteArray {
        require(index in 0 until V2.SLOT_COUNT) { "slot index must be 0..15" }
        return slots.copyOfRange(index * V2.SLOT_BYTES, (index + 1) * V2.SLOT_BYTES)
    }

    /** The same header with slot [index] replaced. Every other slot keeps its bytes, CRC and all. */
    fun withSlot(index: Int, slot: ByteArray): HeaderV2 {
        require(slot.size == V2.SLOT_BYTES) { "a slot is 128 bytes" }
        require(index in 0 until V2.SLOT_COUNT) { "slot index must be 0..15" }
        val table = slots.copyOf()
        slot.copyInto(table, index * V2.SLOT_BYTES)
        return HeaderV2(vaultIdBytes, unlockSaltBytes, recoverySaltBytes, unlockParameters, recoveryParameters, table)
    }

    fun encode(): ByteArray {
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = V2.HEADER_FORMAT_VERSION.toByte()
        out[4] = V2.HEADER_MIN_READER_VERSION.toByte()
        VaultCrypto.u32(SIZE.toLong()).copyInto(out, 8)
        VaultCrypto.u16(VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID).copyInto(out, 12)
        VaultCrypto.u16(V2.SLOT_COUNT).copyInto(out, 14)
        VaultCrypto.u16(V2.SLOT_BYTES).copyInto(out, 16)
        vaultIdBytes.copyInto(out, 20)
        unlockSaltBytes.copyInto(out, 36)
        recoverySaltBytes.copyInto(out, 52)
        VaultCrypto.u32(unlockParameters.opsLimit).copyInto(out, 68)
        VaultCrypto.u64(unlockParameters.memLimit).copyInto(out, 72)
        VaultCrypto.u32(recoveryParameters.opsLimit).copyInto(out, 80)
        VaultCrypto.u64(recoveryParameters.memLimit).copyInto(out, 84)
        VaultCrypto.u32(Crc32.of(out, 0, OFFSET_CRC)).copyInto(out, OFFSET_CRC)
        slots.copyInto(out, PREFIX_BYTES)
        return out
    }

    /** Bytes 0–91: the prefix without its CRC, as every anchor hashes it (§12). */
    fun prefixForHash(): ByteArray = encode().copyOfRange(0, OFFSET_CRC)

    companion object {
        const val SIZE = 2144
        const val PREFIX_BYTES = 96
        const val TABLE_BYTES = V2.SLOT_COUNT * V2.SLOT_BYTES
        const val OFFSET_CRC = 92
        val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x54) // "VLT"

        /**
         * Every check §6.1 and v1 §2.1 require, before any Argon2id runs.
         *
         * @throws DamagedV2Exception for any structural fault or parameters out of bounds.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun decode(bytes: ByteArray): HeaderV2 {
            fun bad(r: Reason): Nothing = damaged(Part.HEADER, r)
            if (bytes.size < PREFIX_BYTES) bad(Reason.TRUNCATED)
            if (!bytes.copyOf(3).contentEquals(MAGIC)) bad(Reason.BAD_MAGIC)
            if (VaultCrypto.readU32(bytes, OFFSET_CRC) != Crc32.of(bytes, 0, OFFSET_CRC)) bad(Reason.BAD_CHECKSUM)
            val minReader = bytes[4].toInt() and 0xFF
            // A format 2 header is a v1 vault: the v1 engine opens it, never this (D9a).
            if (minReader < V2.HEADER_MIN_READER_VERSION) bad(Reason.BAD_VERSION)
            if (minReader > V2.HEADER_MIN_READER_VERSION) {
                throw UnsupportedFormatVersionException(minReader, V2.HEADER_MIN_READER_VERSION)
            }
            if (VaultCrypto.readU32(bytes, 8) != SIZE.toLong() || bytes.size != SIZE) bad(Reason.BAD_LENGTH)
            if (u16(bytes, 12) != VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID ||
                u16(bytes, 14) != V2.SLOT_COUNT || u16(bytes, 16) != V2.SLOT_BYTES
            ) {
                bad(Reason.BAD_LAYOUT)
            }
            val unlock = bounded(VaultCrypto.readU32(bytes, 68), VaultCrypto.readU64(bytes, 72))
                ?: bad(Reason.PARAMETERS_OUT_OF_BOUNDS)
            val recovery = bounded(VaultCrypto.readU32(bytes, 80), VaultCrypto.readU64(bytes, 84))
                ?: bad(Reason.PARAMETERS_OUT_OF_BOUNDS)
            return HeaderV2(
                bytes.copyOfRange(20, 36), bytes.copyOfRange(36, 52), bytes.copyOfRange(52, 68),
                unlock, recovery, bytes.copyOfRange(PREFIX_BYTES, SIZE),
            )
        }

        internal fun bounded(ops: Long, mem: Long): Argon2idParameters? {
            if (ops !in VaultCrypto.OPSLIMIT_MIN..VaultCrypto.OPSLIMIT_MAX) return null
            if (mem !in VaultCrypto.MEMLIMIT_MIN..VaultCrypto.MEMLIMIT_MAX) return null
            return Argon2idParameters(ops, mem)
        }

        internal fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    }
}
