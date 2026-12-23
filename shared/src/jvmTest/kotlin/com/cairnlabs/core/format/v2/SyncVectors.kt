package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId

/**
 * Builds every file under `testvectors/sync/` (docs/VAULT_FORMAT.md §26, P34.8)
 * from one fixed seed: a v2 set's `keys` file and one device's records, laid
 * out under the names they have on Drive (§26.3). Every byte comes from the
 * seeded stream below, in the order testvectors/sync/README.md gives, so the
 * files reproduce exactly.
 */
internal object SyncVectors {

    const val SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/sync/r"
    const val CREATED_AT = 1_766_000_000_000L

    class Generated(val files: Map<String, ByteArray>, val facts: Map<String, String>)

    /** The same seeded stream as SampleV2's, kept here so this file stands alone. */
    class Stream(seed: String, total: Int) {
        private val bytes = VaultCrypto.randomBytesDeterministic(total, seed.encodeToByteArray().also { check(it.size == 32) })
        private var position = 0
        fun next(n: Int): ByteArray {
            check(position + n <= bytes.size) { "seeded stream exhausted" }
            return bytes.copyOfRange(position, position + n).also { position += n }
        }
    }

    fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    fun itemA(a: ObjectId, at: ObjectId, album: ObjectId) = ItemV2(
        id = a, thumbId = at, mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 2_400_000, createdAt = 1_765_900_000_000, addedAt = 1_765_900_100_000,
        width = 4000, height = 3000, albumIds = listOf(album), caption = "Lake", favourite = true,
    )

    fun itemB(b: ObjectId, bt: ObjectId) = ItemV2(
        id = b, thumbId = bt, mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/heic",
        plaintextSize = 1_800_000, createdAt = 1_765_910_000_000, addedAt = 1_765_910_100_000,
        width = 3024, height = 4032,
    )

    fun generate(): Generated {
        val s = Stream(SEED, 4096)
        val entropy = s.next(16)
        val vmk = SecretBytes.adopt(s.next(32))
        val vaultId = s.next(16)
        val setId = s.next(16)
        val devA = ObjectId.of(s.next(16))
        val devB = ObjectId.of(s.next(16))
        val a = ObjectId.of(s.next(16)); val at = ObjectId.of(s.next(16))
        val b = ObjectId.of(s.next(16)); val bt = ObjectId.of(s.next(16))
        val album = ObjectId.of(s.next(16))
        val files = LinkedHashMap<String, ByteArray>()
        val phrase = RecoveryPhrase.fromEntropy(entropy)
        try {
            // 1. keys (§26.2): the area 0 backup slot, then the sealed info record.
            val slot = BackupV2.makeBackupSlot(phrase, vmk, 0, VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN, s::next)
            val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
            files["keys"] = SetKeysV2.write(ManifestV2(1, emptyList(), backupSlot = slot), info, vaultId, setId, CREATED_AT, s::next)
            info.close()

            // 2. Device A's records under sub-key 7 (§26.4).
            val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
            val d = "d/${devA.toHex()}"
            files["$d/info"] = DeviceRecordV1.sealInfo(SyncDevice("Pixel 9", SyncDevice.ANDROID, 1_766_000_100_000, 1_766_000_900_000, 4), key, vaultId, 0, devA, 3, s::next)
            val albumA = Album(album, "Trips", 1_765_800_000_000, a)
            val manifest = ManifestV2(4, listOf(itemA(a, at, album), itemB(b, bt)), listOf(albumA))
            val meta = SyncMeta(backupQuality = SyncMeta.QUALITY_HIGH, backupQualityClock = 1_766_000_200_000L shl 16)
            files["$d/snap"] = DeviceRecordV1.sealSnapshot(manifest, meta, key, vaultId, 0, devA, 2, s::next)
            files["$d/log/0000000000000003"] = DeviceRecordV1.sealChange(
                SyncChange(listOf(
                    SyncOp.setFields(itemA(a, at, album).copy(caption = "Lake at dawn"), listOf(ItemFields.CAPTION), (1_766_000_300_000L shl 16) + 1),
                    SyncOp.purge(b, (1_766_000_300_000L shl 16) + 2),
                )),
                key, vaultId, 0, devA, 3, s::next,
            )
            files["$d/seen"] = DeviceRecordV1.sealSeen(listOf(SyncMark(devB, 5)), key, vaultId, 0, devA, 3, s::next)
            files["$d/revoke/${devB.toHex()}"] = DeviceRecordV1.sealRevoke(SyncRevoke(devB, 5, 1_766_000_400_000, SyncRevoke.REMOVED), key, vaultId, 0, devA, 3, s::next)
            key.close()
            files["d/${devB.toHex()}/revoked"] = DeviceRecordV1.revokedHint(devA)

            val facts = linkedMapOf(
                "phrase" to phrase.words().joinToString(" "),
                "vmk" to hex(vmk.copyToUnmanagedByteArray()),
                "vault_id" to hex(vaultId),
                "set_id" to hex(setId),
                "device_a" to devA.toHex(),
                "device_b" to devB.toHex(),
                "item_a" to a.toHex(),
                "item_b" to b.toHex(),
                "album" to album.toHex(),
                "backup_salt" to hex(slot.salt),
            )
            return Generated(files, facts)
        } finally {
            phrase.close()
            vmk.close()
        }
    }
}
