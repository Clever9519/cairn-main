package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.io.Crc32

/**
 * `vault.hdr`, docs/VAULT_FORMAT.md §2: 1120 bytes, unencrypted by necessity.
 *
 * [decode] runs every check §2.1 requires **before** anyone runs Argon2id:
 * magic, both version bytes, the length, `header_crc32` over every other byte
 * of the file (format 2, finding N-5), the fixed layout, and the Argon2id
 * bounds on both parameter sets. A header that fails any of them is a
 * [DamagedVaultException], which must never count as a wrong pattern (§2.1:
 * a flipped bit is not 20 wrong guesses, and must never trigger the wipe).
 *
 * The CRC catches corruption only. Integrity against an attacker comes from
 * elsewhere: the salts and parameters are in slot associated data, and the
 * whole file is hashed into `vault.state` (§7).
 */
class VaultHeader(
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
        require(vaultIdBytes.size == VaultCrypto.VAULT_ID_BYTES) { "vault_id must be 16 bytes" }
        require(unlockSaltBytes.size == VaultCrypto.SALT_BYTES) { "unlock_salt must be 16 bytes" }
        require(recoverySaltBytes.size == VaultCrypto.SALT_BYTES) { "recovery_salt must be 16 bytes" }
        require(slots.size == KeySlots.TABLE_BYTES) { "slot table must be ${KeySlots.TABLE_BYTES} bytes" }
    }

    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val unlockSalt: ByteArray get() = unlockSaltBytes.copyOf()
    val recoverySalt: ByteArray get() = recoverySaltBytes.copyOf()
    val slotTable: ByteArray get() = slots.copyOf()

    fun encode(): ByteArray {
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = FORMAT_VERSION.toByte()
        out[4] = MIN_READER_VERSION.toByte()
        VaultCrypto.u32(SIZE.toLong()).copyInto(out, 8)
        VaultCrypto.u16(VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID).copyInto(out, 12)
        VaultCrypto.u16(KeySlots.SLOT_COUNT).copyInto(out, 14)
        VaultCrypto.u16(KeySlots.SLOT_BYTES).copyInto(out, 16)
        vaultIdBytes.copyInto(out, 20)
        unlockSaltBytes.copyInto(out, 36)
        recoverySaltBytes.copyInto(out, 52)
        VaultCrypto.u32(unlockParameters.opsLimit).copyInto(out, 68)
        VaultCrypto.u64(unlockParameters.memLimit).copyInto(out, 72)
        VaultCrypto.u32(recoveryParameters.opsLimit).copyInto(out, 80)
        VaultCrypto.u64(recoveryParameters.memLimit).copyInto(out, 84)
        slots.copyInto(out, PREFIX_BYTES)
        VaultCrypto.u32(checksum(out)).copyInto(out, OFFSET_CRC)
        return out
    }

    companion object {
        const val SIZE = 1120
        const val FORMAT_VERSION = 2
        const val MIN_READER_VERSION = 2
        const val READER_VERSION = 2

        /**
         * Format 1 of this file was never released (spec §16, option A of the
         * second review): only test builds wrote it. A format 1 header is
         * refused as [DamagedVaultException.Reason.UNRELEASED_VERSION], not read.
         */
        const val OLDEST_READABLE_VERSION = 2
        val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x54) // "VLT"

        private const val OFFSET_CRC = 92
        private const val CRC_BYTES = 4
        private const val PREFIX_BYTES = 96

        /**
         * Parses and validates [bytes] as §2.1 requires, before any key work.
         *
         * @throws DamagedVaultException for any structural fault, including
         *   Argon2id parameters outside the §2.1 bounds.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun decode(bytes: ByteArray): VaultHeader {
            fun damaged(reason: DamagedVaultException.Reason): Nothing =
                throw DamagedVaultException(DamagedVaultException.Part.HEADER, reason)

            if (bytes.size < PREFIX_BYTES) damaged(DamagedVaultException.Reason.TRUNCATED)
            if (!bytes.copyOf(3).contentEquals(MAGIC)) damaged(DamagedVaultException.Reason.BAD_MAGIC)
            val formatVersion = bytes[3].toInt() and 0xFF
            val minReader = bytes[4].toInt() and 0xFF
            if (formatVersion == 0 || minReader == 0) damaged(DamagedVaultException.Reason.BAD_VERSION)
            if (minReader < OLDEST_READABLE_VERSION) damaged(DamagedVaultException.Reason.UNRELEASED_VERSION)
            // The length comes before the CRC, which covers the whole file.
            val headerLength = VaultCrypto.readU32(bytes, 8)
            if (headerLength < SIZE || headerLength != bytes.size.toLong()) {
                damaged(DamagedVaultException.Reason.BAD_LENGTH)
            }
            if (VaultCrypto.readU32(bytes, OFFSET_CRC) != checksum(bytes)) damaged(DamagedVaultException.Reason.BAD_CHECKSUM)
            // Only now is the version byte known to be what was written.
            if (minReader > READER_VERSION) throw UnsupportedFormatVersionException(minReader, READER_VERSION)
            if (readU16(bytes, 12) != VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID ||
                readU16(bytes, 14) != KeySlots.SLOT_COUNT ||
                readU16(bytes, 16) != KeySlots.SLOT_BYTES
            ) {
                damaged(DamagedVaultException.Reason.BAD_LAYOUT)
            }

            val unlock = boundedParameters(VaultCrypto.readU32(bytes, 68), VaultCrypto.readU64(bytes, 72))
                ?: damaged(DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS)
            val recovery = boundedParameters(VaultCrypto.readU32(bytes, 80), VaultCrypto.readU64(bytes, 84))
                ?: damaged(DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS)

            return VaultHeader(
                vaultId = bytes.copyOfRange(20, 36),
                unlockSalt = bytes.copyOfRange(36, 52),
                recoverySalt = bytes.copyOfRange(52, 68),
                unlockParameters = unlock,
                recoveryParameters = recovery,
                slotTable = bytes.copyOfRange(PREFIX_BYTES, PREFIX_BYTES + KeySlots.TABLE_BYTES),
            )
        }

        /**
         * The lenient read for a repair (spec §7.4). A header that passes
         * [decode] is returned as is, marked intact. One that fails it as
         * damaged is read anyway at the format 2 offsets, ignoring the magic,
         * versions, length, layout fields and `header_crc32`, because a repair
         * only needs `vault_id`, the recovery salt and parameters, and the slot
         * table — and if any of those is damaged the recovery slot simply will
         * not open.
         *
         * **The Argon2id bounds are still enforced**, on the recovery
         * parameters, before anyone runs Argon2id (§2.1): a hostile header must
         * not be able to run the phone out of memory just because it is
         * damaged. The unlock parameters are not needed and not checked.
         *
         * @throws DamagedVaultException if the file is not exactly [SIZE]
         *   bytes, or the recovery parameters are out of bounds.
         * @throws UnsupportedFormatVersionException if an intact header comes
         *   from a newer app; that is not damage, and is never salvaged.
         */
        fun salvage(bytes: ByteArray): SalvagedHeader {
            try {
                val h = decode(bytes)
                return SalvagedHeader(h.vaultId, h.recoverySalt, h.recoveryParameters, h.slotTable, intact = true)
            } catch (e: DamagedVaultException) {
                // Fall through to the lenient read below.
            }
            if (bytes.size != SIZE) {
                throw DamagedVaultException(DamagedVaultException.Part.HEADER, DamagedVaultException.Reason.BAD_LENGTH)
            }
            val recovery = boundedParameters(VaultCrypto.readU32(bytes, 80), VaultCrypto.readU64(bytes, 84))
                ?: throw DamagedVaultException(
                    DamagedVaultException.Part.HEADER,
                    DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS,
                )
            return SalvagedHeader(
                vaultId = bytes.copyOfRange(20, 36),
                recoverySalt = bytes.copyOfRange(52, 68),
                recoveryParameters = recovery,
                slotTable = bytes.copyOfRange(PREFIX_BYTES, PREFIX_BYTES + KeySlots.TABLE_BYTES),
                intact = false,
            )
        }

        /**
         * `header_crc32`: CRC32 over every byte of the file except the four
         * bytes of the field itself (§2.1). It covers the slot table as well as
         * the prefix, so a flipped bit in a slot is damage, not a wrong guess.
         */
        internal fun checksum(bytes: ByteArray): Long =
            Crc32.of(bytes.copyOfRange(0, OFFSET_CRC) + bytes.copyOfRange(OFFSET_CRC + CRC_BYTES, bytes.size))

        private fun boundedParameters(opsLimit: Long, memLimit: Long): Argon2idParameters? {
            if (opsLimit !in VaultCrypto.OPSLIMIT_MIN..VaultCrypto.OPSLIMIT_MAX) return null
            if (memLimit !in VaultCrypto.MEMLIMIT_MIN..VaultCrypto.MEMLIMIT_MAX) return null
            return Argon2idParameters(opsLimit, memLimit)
        }

        private fun readU16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}

/**
 * What [VaultHeader.salvage] could read: the fields the recovery slot needs.
 * [intact] is false when the header failed its normal checks and was read
 * leniently, in which case no slot opening may mean damage, not a wrong phrase.
 */
class SalvagedHeader internal constructor(
    vaultId: ByteArray,
    recoverySalt: ByteArray,
    val recoveryParameters: Argon2idParameters,
    slotTable: ByteArray,
    val intact: Boolean,
) {
    private val vaultIdBytes = vaultId.copyOf()
    private val recoverySaltBytes = recoverySalt.copyOf()
    private val slots = slotTable.copyOf()

    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val recoverySalt: ByteArray get() = recoverySaltBytes.copyOf()
    val slotTable: ByteArray get() = slots.copyOf()
}

/**
 * A vault file is structurally broken: truncated, the wrong magic, a bad
 * checksum, impossible parameters, or missing. **Not** a wrong pattern: the
 * app reports a damaged vault and offers the recovery phrase, and the attempt
 * never counts toward lockout or the wipe (spec §2.1).
 */
class DamagedVaultException internal constructor(val part: Part, val reason: Reason) :
    VaultTamperedException(
        "The vault's ${part.name.lowercase()} file is damaged (${reason.name.lowercase()}).",
    ) {

    enum class Part {
        HEADER,
        STATE,
        MANIFEST,

        /** An item's `.blob` or `.thumb` that the manifest names. */
        ITEM,
    }

    enum class Reason {
        MISSING,
        TRUNCATED,
        BAD_MAGIC,
        BAD_VERSION,

        /** A `vault.hdr` of format 1, which only test builds ever wrote (spec §16). */
        UNRELEASED_VERSION,
        BAD_CHECKSUM,
        BAD_LENGTH,
        BAD_LAYOUT,
        PARAMETERS_OUT_OF_BOUNDS,

        /** A sealed file did not open under a key that opened the vault. */
        FAILED_TO_OPEN,
    }
}
