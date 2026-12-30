package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Where cloud storage (§8.4, §26.14) and the smart features (§26.10.1, §27) meet in one index and on one set (joined 2026-12-27). */
class CloudAndSmartFormatTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val dev = oid(40)

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { (b + it).toByte() })
    private fun key() = SecretBytes.of(ByteArray(32) { (it + 5).toByte() })

    private val item = ItemV2(id = oid(10), thumbId = oid(110), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg", plaintextSize = 1234, createdAt = 1, addedAt = 2, width = 4000, height = 3000)
    private val avif = DriveCopy(oid(70), 3, 900, 2048, 1536, DriveCopy.AVIF)
    private val held = listOf(BackupHold(BackupHold.DRIVE, oid(60), "a@example.com", listOf(HeldItem(item.id, avif))))
    private val smart = SmartState(shards = listOf(SmartShard(oid(80), oid(180), SmartShard.KIND_TEXT, "model-r1", 0, 1, 5000)), textOn = true)

    private fun sync(copy: DriveCopy?) =
        SyncState(deviceId = dev, setId = oid(60), nextN = 4, clock = 12345, meta = if (copy == null) SyncMeta() else SyncMeta(items = listOf(ItemMeta(item.id, driveCopy = copy))), copiesCheckedFrom = 300, avifCopies = true)

    private fun schema(m: ManifestV2) = ManifestV2Codec.encode(m).let { assertEquals(8, it[0]); it[1].toLong() }

    /** §8.4, approved by Owner 2026-12-27. */
    @Test
    fun theHighestSchemaInUseIsWritten() {
        val plain = ManifestV2(2, listOf(item))
        assertEquals(7, schema(plain))
        assertEquals(8, schema(plain.copy(sync = sync(null))))
        assertEquals(9, schema(plain.copy(sync = sync(null), smart = smart)))
        assertEquals(10, schema(plain.copy(sync = sync(avif), smart = smart)))
        for (m in listOf(plain, plain.copy(smart = smart), plain.copy(sync = sync(avif)), plain.copy(sync = sync(avif), smart = smart))) assertEquals(11, schema(m.copy(backupOnly = held)))
    }

    @Test
    fun anIndexWithBothComesBackWholeAndCarriesNoNumberOn() {
        val both = ManifestV2(2, listOf(item), sync = sync(avif), backupOnly = held, smart = smart)
        val bytes = ManifestV2Codec.encode(both)
        val back = ManifestV2Codec.decode(bytes)
        assertEquals(held, back.backupOnly)
        assertEquals(DriveCopy.AVIF, back.backupOnly.single().items.single().copy?.format)
        assertEquals(smart, back.smart)
        assertEquals(both.sync, back.sync)
        assertContentEquals(bytes, ManifestV2Codec.encode(back))
        // What is left once the one or the other is gone says only what it holds.
        assertEquals(10, schema(back.copy(backupOnly = emptyList())))
        assertEquals(9, schema(back.copy(backupOnly = emptyList(), sync = sync(null))))
        assertEquals(8, schema(back.copy(backupOnly = emptyList(), smart = null, sync = sync(null))))
    }

    /** §26.4: 2 is a snap's or a change's, 3 a `seen`'s; no other kind reads either. */
    @Test
    fun recordVersionsGoByKind() {
        val k = key()
        val allowed = mapOf(DeviceRecordV1.SNAP to setOf(1, 2), DeviceRecordV1.CHANGE to setOf(1, 2), DeviceRecordV1.SEEN to setOf(1, 3))
        for (kind in DeviceRecordV1.INFO..DeviceRecordV1.WORDS) {
            assertEquals(allowed[kind] ?: setOf(1), DeviceRecordV1.versionsOf(kind), "kind $kind")
            val record = DeviceRecordV1.seal(kind, byteArrayOf(1), k, vaultId, 0, dev, 1)
            for (v in 0..4) {
                record[4] = v.toByte()
                record[5] = v.toByte()
                if (v in DeviceRecordV1.versionsOf(kind)) assertEquals(v, DeviceRecordV1.readHead(record).version)
                else if (v == 0) assertFailsWith<DamagedV2Exception> { DeviceRecordV1.readHead(record) }
                else assertFailsWith<UnsupportedFormatVersionException> { DeviceRecordV1.readHead(record) }
            }
        }
        k.close()
    }

    /** Neither this phone's list nor its smart index goes to the others with the snapshot, also while the snapshot is a version 2. */
    @Test
    fun aSnapshotOfBothHoldsNeither() {
        val k = key()
        val with = ManifestV2(4, listOf(item), sync = sync(avif), backupOnly = held, smart = smart)
        val meta = with.sync!!.meta
        val rec = DeviceRecordV1.sealSnapshot(with, meta, k, vaultId, 0, dev, 3) { ByteArray(it) { 7 } }
        assertEquals(2, DeviceRecordV1.readHead(rec).version)
        DeviceRecordV1.openSnapshot(rec, k, vaultId, 0, dev).second.use {
            assertTrue(it.manifest.backupOnly.isEmpty())
            assertEquals(null, it.manifest.smart)
            assertEquals(avif, it.meta.items.single().driveCopy)
        }
        k.close()
    }

    @Test
    fun infoSaysAllOfIt() {
        val k = key()
        val d = SyncDevice("Pixel 9", SyncDevice.ANDROID, 1000, 2000, 7, knowsBackupOnly = true, reliesOn = 5, deletingAt = 10, readsAvif = true)
        assertEquals(5L to d, DeviceRecordV1.openInfo(DeviceRecordV1.sealInfo(d, k, vaultId, 2, dev, 5), k, vaultId, 2, dev))
        k.close()
    }
}
