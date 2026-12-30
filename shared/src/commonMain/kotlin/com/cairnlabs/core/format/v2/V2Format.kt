package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Format v2, docs/VAULT_FORMAT.md: the sizes, version bytes and every domain
 * string, in one place so the spec's table (§0, "Domain strings") can be
 * checked against one file.
 *
 * **Frozen.** Nothing here changes without spec §15. v1 structures keep their
 * own constants beside the v1 code (`format/`, `crypto/`), unchanged; a v2
 * reader opens v1 vaults through that code (D9a).
 */
object V2 {

    // ---- Areas and slots (§5, §6) -----------------------------------------

    /** Every v2 vault has exactly three areas (D2b). */
    const val AREA_COUNT = 3

    const val SLOT_COUNT = 16
    const val SLOT_BYTES = 128

    /** The fingerprint slot (layout B) is always index 2 and belongs to no area's row. */
    const val FINGERPRINT_SLOT = 2

    // ---- Items and thumbnails (§8, §9) ------------------------------------

    /** D3a: every item is padded to at least 64 KiB, then Padmé. */
    const val MIN_ITEM_BYTES = 65_536L

    /** One 64 KiB chunk with its tag: every thumbnail's padded plaintext. */
    const val THUMB_PLAINTEXT_BYTES = 65_520

    /** §10.2: the smallest index record, 512 KiB. */
    const val MIN_INDEX_RECORD_BYTES = 524_288L

    /** §18: the smallest share index region. */
    const val MIN_SHARE_INDEX_BYTES = 4_096L

    // ---- Version bytes ----------------------------------------------------

    const val HEADER_FORMAT_VERSION = 3
    const val HEADER_MIN_READER_VERSION = 3
    const val BLOB_VERSION = 2
    const val BLOB_MIN_READER_VERSION = 2
    const val INDEX_VERSION = 1
    const val INDEX_MIN_READER_VERSION = 1
    const val STATE_VERSION = 2
    const val STATE_MIN_READER_VERSION = 2
    const val ATTEMPTS_VERSION = 3
    const val ATTEMPTS_MIN_READER_VERSION = 3
    const val BACKUP_VERSION = 2
    const val BACKUP_MIN_READER_VERSION = 2
    const val SHARE_VERSION = 1
    const val SHARE_MIN_READER_VERSION = 1
    const val SET_VERSION = 1
    const val SET_MIN_READER_VERSION = 1
    const val MANIFEST_SCHEMA_VERSION = 7L

    /** §26.5: the schema written when the index holds `sync` (field 18). An index without it is still written as 7. */
    const val MANIFEST_SCHEMA_SYNC = 8L

    /** §8.4: the schema written when the index holds `backup_only` (field 20), whatever else it holds: the highest one in use. */
    const val MANIFEST_SCHEMA_BACKUP_ONLY = 11L

    /** §27.1: the schema written when the index holds `smart` (field 19) and nothing newer. An index without it is written as 7 or 8. */
    const val MANIFEST_SCHEMA_SMART = 9L

    /** §26.10.1: the schema written when the index's `sync` names an AVIF copy. Never carried on, as 9 is not. */
    const val MANIFEST_SCHEMA_AVIF = 10L

    /** §26.2: the `keys` file of a v2 set. */
    const val SET_KEYS_VERSION = 2
    const val SET_KEYS_MIN_READER_VERSION = 2

    /** §26.2: `keys` of a set that never has a `head`, so no older app can join it. Version and minimum reader are both this. */
    const val SET_KEYS_NO_HEAD_VERSION = 3

    /** §26.4: device records. A record is written as version 1, for every reader, unless it holds an AVIF copy or is a relying device's `seen`. */
    const val SYNC_RECORD_VERSION = 1
    const val SYNC_RECORD_MIN_READER_VERSION = 1

    /** §26.10.1: a snapshot or change record that names an AVIF copy. Version and minimum reader are both this. Never used on another kind. */
    const val SYNC_RECORD_AVIF_VERSION = 2

    /** §26.4: a `seen` of a device that relies on the set. Version and minimum reader are both this. Never used on another kind. */
    const val SYNC_SEEN_RELYING_VERSION = 3

    // ---- Domain strings (§0 table). ASCII, no NUL. ------------------------

    const val D_SLOT = "vault/slot/v2"
    const val D_BIOSLOT = "vault/bioslot/v2"
    const val D_BACKUP_SLOT = "vault/backupslot/v2"
    const val D_FILE_KEY = "vault/filekey/v2"
    const val D_THUMB_KEY = "vault/thumbkey/v2"
    const val D_BLOB = "vault/blob/v2"
    const val D_THUMB = "vault/thumb/v2"
    const val D_INDEX_HEAD = "vault/indexhead/v2"
    const val D_INDEX = "vault/index/v2"
    const val D_STATE = "vault/state/v2"
    const val D_BACKUP_INFO = "vault/backupinfo/v2"
    const val D_SHARE_KEY = "vault/sharekey/v1"
    const val D_SHARE_INDEX_HEAD = "vault/shareindexhead/v1"
    const val D_SHARE_INDEX = "vault/shareindex/v1"
    const val D_SHARE_FILE_KEY = "vault/sharefilekey/v1"
    const val D_SHARE_THUMB_KEY = "vault/sharethumbkey/v1"
    const val D_SHARE_BLOB = "vault/shareblob/v1"
    const val D_SHARE_THUMB = "vault/sharethumb/v1"
    const val D_BACKUP_SET_INFO = "vault/backupsetinfo/v1"
    const val D_SET_KEYS = "vault/setkeys/v2"
    const val D_SYNC_INFO = "vault/syncinfo/v1"
    const val D_SYNC_SNAP = "vault/syncsnap/v1"
    const val D_SYNC_CHANGE = "vault/syncchange/v1"
    const val D_SYNC_SEEN = "vault/syncseen/v1"
    const val D_SYNC_SEEN_RELYING = "vault/syncseen/v2"
    const val D_SYNC_REVOKE = "vault/syncrevoke/v1"
    /** §27.7: a device's words record (§26.4 kind 6). */
    const val D_SYNC_WORDS = "vault/syncwords/v1"

    // ---- Associated data --------------------------------------------------

    internal fun ascii(s: String) = s.encodeToByteArray()
    internal fun u8(v: Int): ByteArray {
        require(v in 0..0xFF) { "u8 out of range: $v" }
        return byteArrayOf(v.toByte())
    }

    private fun id16(id: ByteArray, what: String): ByteArray {
        require(id.size == 16) { "$what must be 16 bytes, was ${id.size}" }
        return id
    }

    private fun area(a: Int): ByteArray {
        require(a in 0 until AREA_COUNT) { "area must be 0..2, was $a" }
        return u8(a)
    }

    /** §6.2 layout A: `"vault/slot/v2" || vault_id || u16(i) || salt || u32(ops) || u64(mem)`. */
    fun slotAd(vaultId: ByteArray, index: Int, salt: ByteArray, ops: Long, mem: Long): ByteArray {
        require(index in 0 until SLOT_COUNT) { "slot index must be 0..15, was $index" }
        require(salt.size == VaultCrypto.SALT_BYTES) { "salt must be 16 bytes" }
        return ascii(D_SLOT) + id16(vaultId, "vault_id") + VaultCrypto.u16(index) + salt +
            VaultCrypto.u32(ops) + VaultCrypto.u64(mem)
    }

    /** §6.2 layout B: `"vault/bioslot/v2" || vault_id || u16(2)`. */
    fun bioSlotAd(vaultId: ByteArray): ByteArray =
        ascii(D_BIOSLOT) + id16(vaultId, "vault_id") + VaultCrypto.u16(FINGERPRINT_SLOT)

    /** §17: `"vault/backupslot/v2" || backup_salt || u32(ops) || u64(mem)`. No `vault_id`. */
    fun backupSlotAd(backupSalt: ByteArray, ops: Long, mem: Long): ByteArray {
        require(backupSalt.size == VaultCrypto.SALT_BYTES) { "backup_salt must be 16 bytes" }
        return ascii(D_BACKUP_SLOT) + backupSalt + VaultCrypto.u32(ops) + VaultCrypto.u64(mem)
    }

    /** §10.2: `"vault/indexhead/v2" || vault_id || u8(area)`. */
    fun indexHeadAd(vaultId: ByteArray, a: Int): ByteArray = ascii(D_INDEX_HEAD) + id16(vaultId, "vault_id") + area(a)

    /** §10.2: `"vault/index/v2" || vault_id || u8(area) || u64(generation)`. */
    fun indexBodyAd(vaultId: ByteArray, a: Int, generation: Long): ByteArray =
        ascii(D_INDEX) + id16(vaultId, "vault_id") + area(a) + VaultCrypto.u64(generation)

    /** §12: `"vault/state/v2" || vault_id || u8(area)`. */
    fun stateAd(vaultId: ByteArray, a: Int): ByteArray = ascii(D_STATE) + id16(vaultId, "vault_id") + area(a)

    /** §17: `"vault/backupinfo/v2"`, nothing else: the key is the area's own. */
    fun backupInfoAd(): ByteArray = ascii(D_BACKUP_INFO)

    /** §24.1: `"vault/backupsetinfo/v1"`, nothing else: the key is the area's own. */
    fun backupSetInfoAd(): ByteArray = ascii(D_BACKUP_SET_INFO)

    /** §26.2: `"vault/setkeys/v2"`, nothing else: the key is the area's own `backup_info_key`. */
    fun setKeysAd(): ByteArray = ascii(D_SET_KEYS)

    /** §26.4: `domain || vault_id || u8(area) || device_id || u64(n)`, under `sync_key`. */
    fun deviceRecordAd(domain: String, vaultId: ByteArray, a: Int, deviceId: ByteArray, n: Long): ByteArray =
        ascii(domain) + id16(vaultId, "vault_id") + area(a) + id16(deviceId, "device_id") + VaultCrypto.u64(n)

    /** §18: `"vault/sharekey/v1" || share_id || share_salt || u32(ops) || u64(mem)`. */
    fun shareKeyAd(shareId: ByteArray, salt: ByteArray, ops: Long, mem: Long): ByteArray {
        require(salt.size == VaultCrypto.SALT_BYTES) { "share_salt must be 16 bytes" }
        return ascii(D_SHARE_KEY) + id16(shareId, "share_id") + salt + VaultCrypto.u32(ops) + VaultCrypto.u64(mem)
    }

    /** §18: `"vault/shareindexhead/v1" || share_id`. */
    fun shareIndexHeadAd(shareId: ByteArray): ByteArray = ascii(D_SHARE_INDEX_HEAD) + id16(shareId, "share_id")

    /** §18: `"vault/shareindex/v1" || share_id`. */
    fun shareIndexBodyAd(shareId: ByteArray): ByteArray = ascii(D_SHARE_INDEX) + id16(shareId, "share_id")

    // ---- Padmé (§8.3) -----------------------------------------------------

    /**
     * Padmé: `E = floor(log2 L)`, `S = floor(log2 E) + 1`, `b = E − S`, and L
     * rounded up to a multiple of `2^b`. Lengths below 2 are returned as they are.
     */
    fun padme(length: Long): Long {
        require(length >= 0) { "length must not be negative" }
        if (length < 2) return length
        val e = 63 - length.countLeadingZeroBits()
        val s = (63 - e.toLong().countLeadingZeroBits()) + 1
        val b = e - s
        val mask = (1L shl b) - 1
        return (length + mask) and mask.inv()
    }

    /** §8.3: an item's stored plaintext length, `padme(max(true_length, 64 KiB))`. */
    fun paddedItemLength(trueLength: Long): Long = padme(maxOf(trueLength, MIN_ITEM_BYTES))

    /** §10.2: a record length for [needed] bytes: `padme(max(needed, 512 KiB))`. */
    fun indexRecordLength(needed: Long): Long = padme(maxOf(needed, MIN_INDEX_RECORD_BYTES))
}

/** §6.2: the role of a place in the slot table. */
enum class SlotRole { UNLOCK, RECOVERY, DURESS }

/**
 * The slot table, fixed by area number (§6.2, W-1). Slot 2 is the
 * fingerprint's; slots 10 to 15 are always random.
 *
 * | Area | Unlock | Recovery | Duress |
 * |---:|---:|---:|---:|
 * | 0 | 0 | 1 | 3 |
 * | 1 | 4 | 5 | 6 |
 * | 2 | 7 | 8 | 9 |
 */
object SlotTable {

    private val ROWS = arrayOf(intArrayOf(0, 1, 3), intArrayOf(4, 5, 6), intArrayOf(7, 8, 9))

    /** The index of [role]'s place in [area]'s row. */
    fun index(area: Int, role: SlotRole): Int {
        require(area in 0 until V2.AREA_COUNT) { "area must be 0..2, was $area" }
        return ROWS[area][role.ordinal]
    }

    /** [area]'s row in order: unlock, recovery, duress. The anchor hashes exactly these (§12). */
    fun row(area: Int): List<Int> = SlotRole.entries.map { index(area, it) }

    /** The (area, role) a slot index belongs to, or null for slot 2 and slots 10–15. */
    fun placeOf(index: Int): Pair<Int, SlotRole>? {
        for (a in 0 until V2.AREA_COUNT) for (r in SlotRole.entries) if (index(a, r) == index) return a to r
        return null
    }
}

/**
 * A v2 structure is broken before any key could tell: the wrong size, magic,
 * CRC, layout, or a length that runs past the end. Like every failed open,
 * it carries nothing from the file (spec §0).
 */
class DamagedV2Exception internal constructor(val part: Part, val reason: Reason) :
    com.cairnlabs.core.crypto.VaultTamperedException(
        "The vault's ${part.name.lowercase()} is damaged (${reason.name.lowercase()}).",
    ) {

    enum class Part { HEADER, SLOT, ITEM, INDEX, STATE, ATTEMPTS, BACKUP, SHARE, SYNC }

    enum class Reason {
        TRUNCATED,
        BAD_MAGIC,
        BAD_VERSION,
        BAD_LENGTH,
        BAD_CHECKSUM,
        BAD_LAYOUT,
        PARAMETERS_OUT_OF_BOUNDS,
        WRONG_ITEM_ID,
        WRONG_SIZE,
        FAILED_TO_OPEN,
        WRONG_HASH,
        WRONG_ORDER,
    }
}

internal fun damaged(part: DamagedV2Exception.Part, reason: DamagedV2Exception.Reason): Nothing =
    throw DamagedV2Exception(part, reason)
