package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason

/**
 * The `keys` file of a v2 set (§26.2): what makes a set v2, and what the 12
 * words open to join a set with no head. Exactly 318 bytes.
 *
 * ```
 * 0    56   set header: §24.1's, magic "VBK", set_version and min_reader_version both 2, or both 3
 * 56   128  the area's backup slot (§15.2), unchanged
 * 184  24   nonce
 * 208  64   sealed set record (48) + tag, under backup_info_key, AD "vault/setkeys/v2"
 * 272  46   trailer: "VBSEND" || u64 total_bytes || BLAKE2b-256 of every preceding byte
 * ```
 *
 * Set record (48): `vault_id(16) || set_id(16) || created_at i64 || reserved(8)`.
 *
 * Version 3 differs in those two numbers alone. Its set never has a `head`, so an app that knows only version 2, or only
 * heads, cannot join it (§26.2). Which one a file is does not change what it opens to.
 */
object SetKeysV2 {
    const val NAME = "keys"
    const val BYTES = 318
    const val OFFSET_SLOT = 56
    const val OFFSET_NONCE = 184
    const val OFFSET_SEALED = 208
    const val RECORD_BYTES = 48
    val MAGIC: ByteArray = "VBK".encodeToByteArray()

    /**
     * The `keys` file for [manifest]'s area. The slot comes from the manifest,
     * so it is the same one every head of this area carries. [infoKey] stays
     * the caller's. Draws the nonce (24). [version] is 2, or 3 for a set that has no `head`.
     */
    fun write(
        manifest: ManifestV2,
        infoKey: SecretBytes,
        vaultId: ByteArray,
        setId: ByteArray,
        createdAt: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
        version: Int = V2.SET_KEYS_VERSION,
    ): ByteArray {
        require(version in V2.SET_KEYS_VERSION..V2.SET_KEYS_NO_HEAD_VERSION) { "a keys file is version 2 or 3" }
        require(vaultId.size == 16 && setId.size == 16) { "vault_id and set_id are 16 bytes" }
        val slot = requireNotNull(manifest.backupSlot) { "every v2 area has a backup slot" }
        val header = BackupHeader.encode(MAGIC, version, version, slot)
        val record = vaultId + setId + VaultCrypto.i64(createdAt) + ByteArray(8)
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealed = VaultCrypto.seal(infoKey, nonce, record, V2.setKeysAd())
        val body = header + slot.slot + nonce + sealed + BackupSetV1.TRAILER_MAGIC + VaultCrypto.u64(BYTES.toLong())
        val out = body + VaultCrypto.hash(body)
        check(out.size == BYTES)
        return out
    }

    /** The plain parts once §24.4's structural checks pass. */
    internal class Parts(val header: BackupHeader.Parsed, val slot: ByteArray, val nonce: ByteArray, val sealed: ByteArray)

    internal fun readParts(keys: ByteArray): Parts {
        fun bad(r: Reason): Nothing = damaged(Part.BACKUP, r)
        if (keys.size != BYTES) bad(Reason.BAD_LENGTH)
        val body = keys.copyOf(BYTES - 32)
        if (!keys.copyOfRange(BYTES - 46, BYTES - 40).contentEquals(BackupSetV1.TRAILER_MAGIC) ||
            VaultCrypto.readU64(keys, BYTES - 40) != BYTES.toLong() ||
            !VaultCrypto.constantTimeEquals(VaultCrypto.hash(body), keys.copyOfRange(BYTES - 32, BYTES))
        ) {
            bad(Reason.WRONG_HASH)
        }
        val header = BackupHeader.parse(
            keys.copyOf(BackupHeader.BYTES), MAGIC, V2.SET_KEYS_NO_HEAD_VERSION, Part.BACKUP, oldest = V2.SET_KEYS_MIN_READER_VERSION,
        )
        val slot = keys.copyOfRange(OFFSET_SLOT, OFFSET_SLOT + V2.SLOT_BYTES)
        if (!SlotsV2.isIntact(slot)) bad(Reason.BAD_CHECKSUM)
        return Parts(header, slot, keys.copyOfRange(OFFSET_NONCE, OFFSET_SEALED), keys.copyOfRange(OFFSET_SEALED, OFFSET_SEALED + RECORD_BYTES + VaultCrypto.TAG_BYTES))
    }

    /**
     * What the set record says, and the file's [version]: its `min_reader_version`, 2 or 3. The number is outside the seal,
     * as in every header.
     */
    class Record(val vaultId: ByteArray, val setId: ObjectId, val createdAt: Long, val version: Int)

    private fun recordOf(plain: ByteArray, version: Int, expectedSetId: ByteArray?): Record {
        val setId = plain.copyOfRange(16, 32)
        if (expectedSetId != null && !expectedSetId.contentEquals(setId)) damaged(Part.BACKUP, Reason.BAD_LAYOUT)
        return Record(plain.copyOfRange(0, 16), ObjectId.of(setId), VaultCrypto.readU64(plain, 32), version)
    }

    /**
     * Opens [keys] with the 12 words (§26.2): the same Argon2id and slot as a
     * head. [expectedSetId] is the set folder's name.
     *
     * @return the set record, the area and the VMK; the caller closes [Opened].
     * @throws DamagedV2Exception for a structural fault or a `set_id` not matching the folder.
     * @throws WrongRecoveryPhraseException if the words do not open the slot.
     * @throws VaultTamperedException if the set record does not open.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     */
    fun open(keys: ByteArray, phrase: RecoveryPhrase, expectedSetId: ByteArray? = null): Opened {
        val parts = readParts(keys)
        val payload = BackupOpening.unlockSlot(phrase, parts.header, parts.slot)
        try {
            val plain = BackupOpening.openInfo(payload.vmk, parts.nonce + parts.sealed, V2.setKeysAd())
            return Opened(recordOf(plain, parts.header.minReader, expectedSetId), payload.area, payload.vmk, BackupSlotRecord(parts.header.salt, parts.header.ops, parts.header.mem, parts.slot))
        } catch (e: Throwable) {
            payload.vmk.close()
            throw e
        }
    }

    /**
     * Whether [keys] is this unlocked area's own, read with its `backup_info_key`
     * (no Argon2id): the set record opens and names [vaultId]. Null for anything else.
     */
    fun readOwn(keys: ByteArray, infoKey: SecretBytes, vaultId: ByteArray): Record? = try {
        val parts = readParts(keys)
        val plain = BackupOpening.openInfoWithKey(infoKey, parts.nonce + parts.sealed, V2.setKeysAd())
        recordOf(plain, parts.header.minReader, null).takeIf { it.vaultId.contentEquals(vaultId) }
    } catch (e: VaultTamperedException) {
        null
    } catch (e: UnsupportedFormatVersionException) {
        null
    }

    /**
     * A `keys` file opened with the words. Holds the VMK; [close] wipes it.
     * [backupSlot] is the area's backup slot as the file carries it, so a
     * phone that joins (§26.12) keeps the same one in its manifest.
     */
    class Opened internal constructor(val record: Record, val area: Int, val vmk: SecretBytes, val backupSlot: BackupSlotRecord) : AutoCloseable {
        override fun close() = vmk.close()
    }
}
