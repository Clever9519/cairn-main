package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.media.AvifSniff
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §26.10.1 (approved by Owner 2026-12-24): AVIF Saver copies, what each device says it reads, and who may read them. */
class AvifCopyFormatTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val dev = ObjectId.of(ByteArray(16) { (it + 40).toByte() })

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun key(fill: Int) = SecretBytes.of(ByteArray(32) { (it + fill).toByte() })
    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { (b + it).toByte() })

    private fun item(b: Int) = ItemV2(
        id = oid(b), thumbId = oid(b + 100), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1234, createdAt = 1_700_000_000_000, addedAt = 1_700_000_100_000, width = 4000, height = 3000,
    )

    private fun copy(format: Int) = DriveCopy(oid(31), SyncMeta.QUALITY_SAVER, 999, 2048, 1536, format)
    private fun change(format: Int) = SyncChange(listOf(SyncOp.putItem(item(10), 5, ItemMeta(oid(10), driveCopy = copy(format)))))
    private fun meta(format: Int) = SyncMeta(items = listOf(ItemMeta(oid(10), driveCopy = copy(format))), backupQuality = SyncMeta.QUALITY_SAVER)

    @Test
    fun aJpegCopyIsWrittenAsBeforeAndAnAvifOneAddsField6() {
        val jpeg = SyncWire.encodeChange(change(DriveCopy.JPEG))
        val avif = SyncWire.encodeChange(change(DriveCopy.AVIF))
        // Field 6 is two bytes (tag 0x30, value 2); every length around it stays one byte at this size.
        assertEquals(jpeg.size + 2, avif.size)
        assertEquals(DriveCopy.JPEG, SyncWire.decodeChange(jpeg).ops.single().meta!!.driveCopy!!.format)
        assertEquals(DriveCopy.AVIF, SyncWire.decodeChange(avif).ops.single().meta!!.driveCopy!!.format)
        // A copy written by an older app (no field 6) reads as a JPEG.
        assertEquals(copy(DriveCopy.JPEG), SyncWire.decodeChange(jpeg).ops.single().meta!!.driveCopy)
    }

    @Test
    fun onlyASaverCopyCanBeAvifAndAnUnknownFormatIsDamage() {
        assertFailsWith<IllegalArgumentException> { DriveCopy(oid(1), SyncMeta.QUALITY_HIGH, 9, 1, 1, DriveCopy.AVIF) }
        assertFailsWith<IllegalArgumentException> { DriveCopy(oid(1), SyncMeta.QUALITY_SAVER, 9, 1, 1, 3) }
        val bad = SyncWire.Change(
            listOf(
                SyncWire.Op(
                    kind = 1, item = ManifestV2Codec.itemWire(item(10)) { it != ItemFields.PENDING_FOLD }, clock = 5,
                    itemMeta = SyncWire.ItemMetaW(oid(10).toByteArray(), driveCopy = SyncWire.DriveCopyW(oid(31).toByteArray(), 3, 999, 2048, 1536, 3)),
                ),
            ),
        )
        val bytes = SyncWire.encode(SyncWire.Change.serializer(), bad)
        assertFailsWith<MalformedManifestException> { SyncWire.decodeChange(bytes) }
    }

    @Test
    fun aDeviceSaysWhetherItReadsAvifAndAnOlderOneDoesNot() {
        val newer = SyncDevice("Pixel 9", SyncDevice.ANDROID, 1, 2, 3, readsAvif = true)
        assertEquals(newer, SyncWire.decodeDevice(SyncWire.encodeDevice(newer)))
        val older = SyncDevice("Pixel 7", SyncDevice.ANDROID, 1, 2, 3)
        val olderBytes = SyncWire.encodeDevice(older)
        assertFalse(SyncWire.decodeDevice(olderBytes).readsAvif)
        assertEquals(olderBytes.size + 2, SyncWire.encodeDevice(newer).size)
    }

    @Test
    fun theStateKeepsWhetherAvifCopiesMayBeMade() {
        val state = SyncState(deviceId = dev, setId = oid(60), meta = meta(DriveCopy.AVIF), avifCopies = true)
        val m = ManifestV2(2, listOf(item(10)), sync = state)
        val back = ManifestV2Codec.decode(ManifestV2Codec.encode(m))
        assertEquals(state, back.sync)
        assertTrue(back.sync!!.avifCopies)
        assertFalse(SyncState(deviceId = dev, setId = oid(60)).avifCopies, "false until a read shows every device reads them")
    }

    @Test
    fun aRecordThatNamesAnAvifCopyIsForReadersOfVersion2() {
        val k = key(5)
        val jpeg = DeviceRecordV1.sealChange(change(DriveCopy.JPEG), k, vaultId, 0, dev, 1)
        val avif = DeviceRecordV1.sealChange(change(DriveCopy.AVIF), k, vaultId, 0, dev, 2)
        assertContentEquals(byteArrayOf(1, 1), jpeg.copyOfRange(4, 6))
        assertContentEquals(byteArrayOf(2, 2), avif.copyOfRange(4, 6))
        assertEquals(DriveCopy.AVIF, DeviceRecordV1.openChange(avif, k, vaultId, 0, dev, 2).ops.single().meta!!.driveCopy!!.format)

        val shared = ManifestV2(4, listOf(item(10)))
        val snapJpeg = DeviceRecordV1.sealSnapshot(shared, meta(DriveCopy.JPEG), k, vaultId, 0, dev, 0)
        val snapAvif = DeviceRecordV1.sealSnapshot(shared, meta(DriveCopy.AVIF), k, vaultId, 0, dev, 0)
        assertContentEquals(byteArrayOf(1, 1), snapJpeg.copyOfRange(4, 6))
        assertContentEquals(byteArrayOf(2, 2), snapAvif.copyOfRange(4, 6))
        DeviceRecordV1.openSnapshot(snapAvif, k, vaultId, 0, dev).second.use { s ->
            assertTrue(s.meta.hasAvifCopy)
        }
        // A reader of version 1 refuses it and asks to update: what an older app does.
        assertTrue(2 > V2.SYNC_RECORD_MIN_READER_VERSION)
        val newer = avif.copyOf().also { it[5] = 3 }
        assertFailsWith<UnsupportedFormatVersionException> { DeviceRecordV1.open(newer, DeviceRecordV1.CHANGE, dev, k, vaultId, 0) }
        // The other kinds stay version 1.
        val info = DeviceRecordV1.sealInfo(SyncDevice("P", 1, 1, 2, readsAvif = true), k, vaultId, 0, dev, 3)
        assertContentEquals(byteArrayOf(1, 1), info.copyOfRange(4, 6))
        k.close()
    }

    @Test
    fun anIndexWithAnAvifCopyIsSchema10AndThe10IsNotCarriedOn() {
        val state = SyncState(deviceId = dev, setId = oid(60), meta = meta(DriveCopy.AVIF))
        val m = ManifestV2(2, listOf(item(10)), sync = state)
        val back = ManifestV2Codec.decode(ManifestV2Codec.encode(m))
        assertEquals(V2.MANIFEST_SCHEMA_SYNC, back.schemaVersion, "a reader does not carry the 10 on")
        // Written again: 10 while the copy is there, 8 once it is gone, 7 without sync.
        assertEquals(10, ManifestV2Codec.decode(ManifestV2Codec.encode(back)).let { ManifestV2Codec.encode(it) }.let(::schemaOf))
        assertEquals(10, schemaOf(ManifestV2Codec.encode(m)))
        assertEquals(8, schemaOf(ManifestV2Codec.encode(back.copy(sync = state.copy(meta = meta(DriveCopy.JPEG))))))
        assertEquals(7, schemaOf(ManifestV2Codec.encode(ManifestV2(2, listOf(item(10))))))
    }

    /** Field 1 of a Manifest message, `schema_version`, read straight from its bytes. */
    private fun schemaOf(bytes: ByteArray): Long {
        assertEquals(0x08, bytes[0].toInt(), "field 1 comes first")
        return bytes[1].toLong()
    }

    @Test
    fun anAvifIsToldApartByItsBrandAndItsSizeIsRead() {
        fun box(type: String, body: ByteArray): ByteArray {
            val n = 8 + body.size
            return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + type.encodeToByteArray() + body
        }
        fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        val ispe = box("ispe", byteArrayOf(0, 0, 0, 0) + u32(2048) + u32(1536))
        val avif = box("ftyp", "avif".encodeToByteArray() + u32(0) + "mif1miaf".encodeToByteArray()) + box("meta", ispe)
        assertTrue(AvifSniff.isAvif(avif))
        assertEquals(2048 to 1536, AvifSniff.size(avif))
        val compatible = box("ftyp", "mif1".encodeToByteArray() + u32(0) + "miafavif".encodeToByteArray())
        assertTrue(AvifSniff.isAvif(compatible))
        val heic = box("ftyp", "heic".encodeToByteArray() + u32(0) + "mif1heic".encodeToByteArray())
        assertFalse(AvifSniff.isAvif(heic))
        assertFalse(AvifSniff.isAvif(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(20)))
        assertNull(AvifSniff.size(heic))
    }
}
