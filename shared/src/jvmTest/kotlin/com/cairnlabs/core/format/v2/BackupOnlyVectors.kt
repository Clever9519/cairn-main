package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId

/**
 * Builds every file under `testvectors/backuponly/` (docs/VAULT_FORMAT.md §8.4, §26.2, §26.4, §26.14) from one fixed seed
 * of its own: an index with items that are only in a backup, and what goes with it on Drive. Every byte comes from the
 * seeded stream, in the order testvectors/backuponly/README.md gives, so the files reproduce exactly.
 */
internal object BackupOnlyVectors {

    const val SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/bkonly"
    const val CREATED_AT = 1_766_600_000_000L
    const val EMAIL = "owner@example.com"
    const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3ACairn"
    const val CHECKED_FROM = 1_766_600_200_000L shl 16

    /** A file a reader must refuse, whatever else is right about it. */
    const val REFUSED_SNAP = "snap-refused"

    val info = SyncDevice("Pixel 9", SyncDevice.ANDROID, 1_766_600_100_000, 1_766_600_900_000, 0, knowsBackupOnly = true, reliesOn = 2, deletingAt = 1_766_600_950_000)

    class Ids(val setId: ObjectId, val folderSet: ObjectId, val devA: ObjectId, val devB: ObjectId, val a: ObjectId, val at: ObjectId, val b: ObjectId, val bt: ObjectId, val copy: ObjectId)

    fun copyOfB(i: Ids) = DriveCopy(i.copy, SyncMeta.QUALITY_HIGH, 950_000, 3464, 4618)

    /** Item A is in the Drive set and in the folder as its original; item B is in the Drive set as its smaller copy only. */
    fun holds(i: Ids) = listOf(
        BackupHold(BackupHold.DRIVE, i.setId, EMAIL, listOf(HeldItem(i.a), HeldItem(i.b, copyOfB(i)))),
        BackupHold(BackupHold.FOLDER, i.folderSet, FOLDER, listOf(HeldItem(i.a))),
    )

    /** The index without the list: schema 8. */
    fun index(i: Ids) = ManifestV2(
        generation = 9,
        items = listOf(
            ItemV2(
                id = i.a, thumbId = i.at, mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg", plaintextSize = 2_400_000,
                createdAt = 1_766_500_000_000, addedAt = 1_766_500_100_000, width = 4000, height = 3000, caption = "Lake", favourite = true,
            ),
            ItemV2(
                id = i.b, thumbId = i.bt, mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/heic", plaintextSize = 1_800_000,
                createdAt = 1_766_510_000_000, addedAt = 1_766_510_100_000, width = 6048, height = 8064,
            ),
        ),
        sync = SyncState(
            deviceId = i.devA, setId = i.setId, nextN = 5, seen = listOf(SyncMark(i.devB, 5)), clock = (1_766_600_300_000L shl 16) + 2,
            meta = SyncMeta(items = listOf(ItemMeta(i.b, driveCopy = copyOfB(i))), backupQuality = SyncMeta.QUALITY_HIGH, backupQualityClock = 1_766_600_200_000L shl 16),
            contentAbsent = listOf(i.b), copiesCheckedFrom = CHECKED_FROM,
        ),
    )

    fun generate(): SyncVectors.Generated {
        val s = SyncVectors.Stream(SEED, 1024)
        val entropy = s.next(16)
        val vmk = SecretBytes.adopt(s.next(32))
        val vaultId = s.next(16)
        fun id() = ObjectId.of(s.next(16))
        val i = Ids(setId = id(), folderSet = id(), devA = id(), devB = id(), a = id(), at = id(), b = id(), bt = id(), copy = id())
        val files = LinkedHashMap<String, ByteArray>()
        val phrase = RecoveryPhrase.fromEntropy(entropy)
        try {
            // 1. A version 3 `keys` (§26.2).
            val slot = BackupV2.makeBackupSlot(phrase, vmk, 0, VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN, s::next)
            val infoKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
            files["keys"] = SetKeysV2.write(ManifestV2(1, emptyList(), backupSlot = slot), infoKey, vaultId, i.setId.toByteArray(), CREATED_AT, s::next, V2.SET_KEYS_NO_HEAD_VERSION)
            infoKey.close()

            // 2. The index records (§8.2), sealed part only: with the list, and the same index without it.
            val indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
            val plain = index(i)
            val held = plain.copy(backupOnly = holds(i))
            files["index-11"] = IndexFileV2.sealRecord(held, 0, indexKey, vaultId, s::next).bytes
            files["index-8"] = IndexFileV2.sealRecord(plain, 0, indexKey, vaultId, s::next).bytes
            indexKey.close()

            // 3. Device A's records (§26.4).
            val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
            files["info"] = DeviceRecordV1.sealInfo(info, key, vaultId, 0, i.devA, 3, s::next)
            files["seen"] = DeviceRecordV1.sealSeen(listOf(SyncMark(i.devB, 5)), key, vaultId, 0, i.devA, 4, s::next, relying = true)
            // Built by hand: no writer puts the list into a snapshot.
            val shared = ManifestV2(plain.generation, plain.items, backupOnly = holds(i))
            val body = SyncWire.encode(SyncWire.Snapshot.serializer(), SyncWire.Snapshot(ManifestV2Codec.encode(shared), SyncWire.meta(SyncMeta())))
            files[REFUSED_SNAP] = DeviceRecordV1.seal(DeviceRecordV1.SNAP, body, key, vaultId, 0, i.devA, 4, s::next)
            key.close()

            val facts = linkedMapOf(
                "phrase" to phrase.words().joinToString(" "),
                "vmk" to SyncVectors.hex(vmk.copyToUnmanagedByteArray()),
                "vault_id" to SyncVectors.hex(vaultId),
                "set_id" to i.setId.toHex(),
                "folder_set_id" to i.folderSet.toHex(),
                "device_a" to i.devA.toHex(),
                "device_b" to i.devB.toHex(),
                "item_a" to i.a.toHex(),
                "thumb_a" to i.at.toHex(),
                "item_b" to i.b.toHex(),
                "thumb_b" to i.bt.toHex(),
                "copy_b" to i.copy.toHex(),
                "backup_salt" to SyncVectors.hex(slot.salt),
            )
            return SyncVectors.Generated(files, facts)
        } finally {
            phrase.close()
            vmk.close()
        }
    }
}
