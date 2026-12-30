package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §26 (P34): sub-key 7, device records, the sync wire messages and manifest field 18. */
class SyncRecordsTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val dev = ObjectId.of(ByteArray(16) { (it + 40).toByte() })
    private val other = ObjectId.of(ByteArray(16) { (it + 90).toByte() })

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun key(fill: Int) = SecretBytes.of(ByteArray(32) { (it + fill).toByte() })
    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { (b + it).toByte() })

    private fun item(b: Int, caption: String = "") = ItemV2(
        id = oid(b), thumbId = oid(b + 100), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1234, createdAt = 1_700_000_000_000, addedAt = 1_700_000_100_000, width = 4000, height = 3000,
        albumIds = listOf(oid(7)), caption = caption, favourite = true,
    )

    @Test
    fun syncSubKeyIsSevenAndDiffersFromTheOthers() {
        val vmk = key(3)
        val sync = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
        assertEquals(7, VaultCrypto.SubKey.SYNC.id)
        for (other in VaultCrypto.SubKey.entries.filter { it != VaultCrypto.SubKey.SYNC }) {
            val k = VaultCrypto.deriveSubKey(vmk, other)
            assertTrue(!k.copyToUnmanagedByteArray().contentEquals(sync.copyToUnmanagedByteArray()))
            k.close()
        }
        sync.close()
        vmk.close()
    }

    @Test
    fun recordRoundTripsAndIsPaddedTo4096() {
        val k = key(5)
        val rec = DeviceRecordV1.seal(DeviceRecordV1.SEEN, byteArrayOf(1, 2, 3), k, vaultId, 0, dev, 9)
        assertEquals(DeviceRecordV1.HEADER_BYTES + 4096 + VaultCrypto.TAG_BYTES, rec.size)
        assertContentEquals("VSR".encodeToByteArray(), rec.copyOfRange(0, 3))
        val o = DeviceRecordV1.open(rec, DeviceRecordV1.SEEN, dev, k, vaultId, 0)
        assertContentEquals(byteArrayOf(1, 2, 3), o.message)
        assertEquals(9, o.head.n)
        k.close()
    }

    @Test
    fun recordRefusesAnotherPlaceDeviceAreaVaultOrNumber() {
        val k = key(5)
        val rec = DeviceRecordV1.seal(DeviceRecordV1.CHANGE, byteArrayOf(4), k, vaultId, 1, dev, 3)
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, DeviceRecordV1.SEEN, dev, k, vaultId, 1) }
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, DeviceRecordV1.CHANGE, other, k, vaultId, 1) }
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, DeviceRecordV1.CHANGE, dev, k, vaultId, 2) }
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, DeviceRecordV1.CHANGE, dev, k, ByteArray(16), 1) }
        // A copy with its n rewritten (an older record replayed as a newer number) does not open.
        val moved = rec.copyOf().also { VaultCrypto.u64(4).copyInto(it, 24) }
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(moved, DeviceRecordV1.CHANGE, dev, k, vaultId, 1) }
        // Another device's folder: the header's device_id rewritten does not open either.
        val other2 = rec.copyOf().also { other.toByteArray().copyInto(it, 8) }
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(other2, DeviceRecordV1.CHANGE, other, k, vaultId, 1) }
        val wrong = key(6)
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, DeviceRecordV1.CHANGE, dev, wrong, vaultId, 1) }
        wrong.close()
        k.close()
    }

    @Test
    fun recordFromANewerAppAsksForAnUpdate() {
        val k = key(5)
        val rec = DeviceRecordV1.seal(DeviceRecordV1.INFO, byteArrayOf(), k, vaultId, 0, dev, 1)
        rec[5] = 3 // 2 is now read (§26.10.1)
        assertFailsWith<UnsupportedFormatVersionException> { DeviceRecordV1.open(rec, DeviceRecordV1.INFO, dev, k, vaultId, 0) }
        k.close()
    }

    @Test
    fun changeRoundTripsEveryOpKind() {
        val k = key(8)
        val settings = AreaSettings(gallerySort = 2, backupReminderDays = 14)
        val c = SyncChange(
            listOf(
                SyncOp.putItem(item(10, "hi"), 100),
                SyncOp.setFields(item(10, "changed").copy(favourite = false, deletedAt = 55), listOf(ItemFields.CAPTION, ItemFields.FAVOURITE, ItemFields.DELETED_AT), 101),
                SyncOp.purge(oid(11), 102),
                SyncOp.putAlbum(Album(oid(7), "Trip", 5, null), 103),
                SyncOp.removeAlbum(oid(8), 104),
                SyncOp.albumAdd(oid(10), oid(7), 105),
                SyncOp.albumRemove(oid(10), oid(8), 106),
                SyncOp.settings(settings, listOf(SettingsFields.GALLERY_SORT, SettingsFields.BACKUP_REMINDER_DAYS), 107),
            ),
        )
        val rec = DeviceRecordV1.sealChange(c, k, vaultId, 0, dev, 1)
        val back = DeviceRecordV1.openChange(rec, k, vaultId, 0, dev, 1)
        assertEquals(c, back)
        val sf = back.ops[1]
        assertEquals("changed", sf.item!!.caption)
        assertEquals(false, sf.item.favourite)
        assertEquals(55, sf.item.deletedAt)
        assertEquals(listOf(ItemFields.DELETED_AT, ItemFields.FAVOURITE, ItemFields.CAPTION).sorted(), sf.fields)
        val put = back.ops[0].item!!
        assertEquals("hi", put.caption)
        assertEquals(listOf(oid(7)), put.albumIds)
        assertEquals(oid(110), put.thumbId)
        assertEquals(2, back.ops[7].settings!!.gallerySort)
        assertEquals(14, back.ops[7].settings!!.backupReminderDays)
        // The file's name and the header must agree on n.
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openChange(rec, k, vaultId, 0, dev, 2) }
        k.close()
    }

    @Test
    fun clearingAFieldTravelsAsAbsent() {
        val c = SyncChange(listOf(SyncOp.setFields(item(10).copy(caption = "", favourite = false), listOf(ItemFields.CAPTION, ItemFields.FAVOURITE), 5)))
        val back = SyncWire.decodeChange(SyncWire.encodeChange(c))
        assertEquals("", back.ops.single().item!!.caption)
        assertEquals(false, back.ops.single().item!!.favourite)
    }

    @Test
    fun unknownOpKindsAndFieldsAreSkipped() {
        val w = SyncWire.Change(
            listOf(
                SyncWire.Op(kind = 99, clock = 5),
                SyncWire.Op(kind = 2, item = ManifestV2Codec.itemWire(item(10)) { it == ItemFields.MEDIA_TYPE }, clock = 6, field = ItemFields.MEDIA_TYPE.toLong()),
                SyncWire.Op(kind = 3, itemId = oid(1).toByteArray(), clock = 7),
            ),
        )
        val back = SyncWire.changeOf(w)
        assertEquals(1, back.ops.size)
        assertEquals(SyncOp.PURGE, back.ops.single().kind)
    }

    @Test
    fun snapshotHoldsOnlyTheSharedFields() {
        val k = key(9)
        val fold = SecretBytes.of(ByteArray(80) { 1 })
        val child = ChildArea(1, key(20), false, ChildArea.STATE_IN_USE)
        val m = ManifestV2(
            4, listOf(item(10)), listOf(Album(oid(7), "Trip", 5, null)), AreaSettings(gallerySort = 1),
            children = listOf(child), recoveryEntropy = SecretBytes.of(ByteArray(16) { 2 }), wordsNotSaved = true,
            lastBackupAt = 99,
        )
        val meta = SyncMeta(items = listOf(ItemMeta(oid(10), listOf(FieldClock(ItemFields.CAPTION, 50)))), backupQuality = SyncMeta.QUALITY_HIGH)
        val rec = DeviceRecordV1.sealSnapshot(m, meta, k, vaultId, 0, dev, 3)
        val (n, snap) = DeviceRecordV1.openSnapshot(rec, k, vaultId, 0, dev)
        assertEquals(3, n)
        assertEquals(1, snap.manifest.items.size)
        assertTrue(snap.manifest.children.isEmpty())
        assertNull(snap.manifest.recoveryEntropy)
        assertEquals(false, snap.manifest.wordsNotSaved)
        assertEquals(0, snap.manifest.lastBackupAt)
        assertEquals(1, snap.manifest.areaSettings!!.gallerySort)
        assertEquals(meta, snap.meta)
        snap.close()
        // An item mid-fold cannot go into a snapshot.
        val folding = m.copy(items = listOf(item(10).copy(pendingFold = fold)))
        assertFailsWith<IllegalArgumentException> { DeviceRecordV1.sealSnapshot(folding, meta, k, vaultId, 0, dev, 3) }
        m.close()
        fold.close()
        k.close()
    }

    @Test
    fun aSnapshotCarryingAKeyIsRefused() {
        val k = key(9)
        val child = ChildArea(1, key(20), false, ChildArea.STATE_IN_USE)
        val m = ManifestV2(4, listOf(item(10)), children = listOf(child))
        // Hand-built, bypassing sharedPart(): a reader must still refuse it.
        val body = SyncWire.encode(SyncWire.Snapshot.serializer(), SyncWire.Snapshot(ManifestV2Codec.encode(m), SyncWire.meta(SyncMeta())))
        val rec = DeviceRecordV1.seal(DeviceRecordV1.SNAP, body, k, vaultId, 0, dev, 1)
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openSnapshot(rec, k, vaultId, 0, dev) }
        m.close()
        k.close()
    }

    @Test
    fun infoSeenAndRevokeRoundTrip() {
        val k = key(10)
        val d = SyncDevice("Pixel 9", SyncDevice.ANDROID, 1000, 2000, 7)
        assertEquals(5L to d, DeviceRecordV1.openInfo(DeviceRecordV1.sealInfo(d, k, vaultId, 2, dev, 5), k, vaultId, 2, dev))
        val marks = listOf(SyncMark(other, 12), SyncMark(oid(3), 0))
        assertEquals(2L to marks, DeviceRecordV1.openSeen(DeviceRecordV1.sealSeen(marks, k, vaultId, 2, dev, 2), k, vaultId, 2, dev))
        val r = SyncRevoke(other, 40, 3000, SyncRevoke.REPLACED_BY_RESTORE)
        assertEquals(r, DeviceRecordV1.openRevoke(DeviceRecordV1.sealRevoke(r, k, vaultId, 2, dev, 1), k, vaultId, 2, dev))
        k.close()
    }

    /** §26.4: 1 for every kind, 1 and 3 for `seen`, and 1 and 2, that of AVIF copies (§26.10.1), for `snap` and `change`. */
    @Test
    fun theVersionIsCheckedByKind() {
        val k = key(5)
        for (kind in DeviceRecordV1.INFO..DeviceRecordV1.WORDS) {
            val known = when (kind) {
                DeviceRecordV1.SEEN -> setOf(1, 3)
                DeviceRecordV1.SNAP, DeviceRecordV1.CHANGE -> setOf(1, 2)
                else -> setOf(1)
            }
            assertEquals(known, DeviceRecordV1.versionsOf(kind))
            for (version in (0..4) - known) {
                assertFailsWith<IllegalArgumentException> { DeviceRecordV1.seal(kind, byteArrayOf(), k, vaultId, 0, dev, 1, version = version) }
                val rec = DeviceRecordV1.seal(kind, byteArrayOf(), k, vaultId, 0, dev, 1)
                rec[4] = version.toByte()
                rec[5] = version.toByte()
                if (version == 0) {
                    assertFailsWith<DamagedV2Exception> { DeviceRecordV1.open(rec, kind, dev, k, vaultId, 0) }
                } else {
                    assertFailsWith<UnsupportedFormatVersionException>("kind $kind version $version") { DeviceRecordV1.open(rec, kind, dev, k, vaultId, 0) }
                }
            }
        }
        k.close()
    }

    @Test
    fun aRelyingSeenIsVersion3WithADomainOfItsOwn() {
        val k = key(10)
        val marks = listOf(SyncMark(other, 12))
        fun seen(relying: Boolean) = DeviceRecordV1.sealSeen(marks, k, vaultId, 2, dev, 2, { ByteArray(it) { 7 } }, relying = relying)
        val plain = seen(false)
        assertContentEquals(byteArrayOf(4, 1, 1, 0, 0), plain.copyOfRange(3, 8))
        assertContentEquals(plain, DeviceRecordV1.sealSeen(marks, k, vaultId, 2, dev, 2, { ByteArray(it) { 7 } }), "asked for only by the caller")
        val rec = seen(true)
        assertContentEquals(byteArrayOf(4, 3, 3, 0, 0), rec.copyOfRange(3, 8))
        assertEquals(2L to marks, DeviceRecordV1.openSeen(rec, k, vaultId, 2, dev))
        assertEquals(3, DeviceRecordV1.readHead(rec).version)
        assertEquals(1, DeviceRecordV1.readHead(plain).version)
        // The numbers changed by hand, either way: the domain is another one, so it does not open.
        for ((r, v) in listOf(rec to 1, plain to 3)) {
            r[4] = v.toByte()
            r[5] = v.toByte()
            assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openSeen(r, k, vaultId, 2, dev) }
        }
        k.close()
    }

    @Test
    fun infoCarriesWhatAPhoneReliesOn() {
        val k = key(10)
        val old = SyncDevice("Pixel 9", SyncDevice.ANDROID, 1000, 2000, 7)
        val d = old.copy(knowsBackupOnly = true, reliesOn = 0xFFFF_FFFFL, deletingAt = 3000)
        val rec = DeviceRecordV1.sealInfo(d, k, vaultId, 2, dev, 5)
        assertEquals(1, DeviceRecordV1.readHead(rec).version, "an older app still reads it")
        assertEquals(5L to d, DeviceRecordV1.openInfo(rec, k, vaultId, 2, dev))
        // Without them, the message is the one of before, and an older app's reads as knowing nothing of it.
        val before = SyncWire.encode(SyncWire.Device.serializer(), SyncWire.Device("Pixel 9", 1, 1000, 2000, 7))
        assertContentEquals(before, SyncWire.encodeDevice(old))
        assertEquals(old, SyncWire.decodeDevice(before))
        // 7 bool, 8 uint32, 9 sint64.
        assertContentEquals(before + byteArrayOf(0x38, 1, 0x40, 5, 0x48, 20), SyncWire.encodeDevice(old.copy(knowsBackupOnly = true, reliesOn = 5, deletingAt = 10)))
        // Never read as "relies on nothing".
        for (bad in listOf(-1L, 0x1_0000_0000L)) {
            val body = SyncWire.encode(SyncWire.Device.serializer(), SyncWire.Device("Pixel 9", 1, 1000, 2000, 7, knowsBackupOnly = true, reliesOn = bad))
            assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openInfo(DeviceRecordV1.seal(DeviceRecordV1.INFO, body, k, vaultId, 2, dev, 5), k, vaultId, 2, dev) }
        }
        k.close()
    }

    @Test
    fun copiesCheckedFromIsField13AndAbsentWhenZero() {
        val s = SyncState(deviceId = dev, setId = oid(60), nextN = 4, clock = 12345)
        val before = SyncWire.encode(SyncWire.State.serializer(), SyncWire.state(s))
        val with = s.copy(copiesCheckedFrom = 300)
        assertNotEquals(s, with)
        assertEquals(300, with.copy(nextN = 9).copiesCheckedFrom)
        assertContentEquals(before + byteArrayOf(0x68, 0xAC.toByte(), 0x02), SyncWire.encode(SyncWire.State.serializer(), SyncWire.state(with)))
        val m = ManifestV2(2, listOf(item(10)), sync = with)
        val back = ManifestV2Codec.decode(ManifestV2Codec.encode(m))
        assertEquals(with, back.sync)
        assertEquals(8, back.schemaVersion)
    }

    /** §8.4: the list of items only in a backup is this phone's own. */
    @Test
    fun aSnapshotNeverHoldsTheBackupOnlyList() {
        val k = key(9)
        val list = listOf(BackupHold(BackupHold.DRIVE, oid(60), "a@example.com", listOf(HeldItem(oid(10)))))
        val m = ManifestV2(4, listOf(item(10)))
        val with = ManifestV2Codec.decode(ManifestV2Codec.encode(m.copy(backupOnly = list)))
        val fixed = { n: Int -> ByteArray(n) { 7 } }
        val rec = DeviceRecordV1.sealSnapshot(with, SyncMeta(), k, vaultId, 0, dev, 3, fixed)
        assertContentEquals(DeviceRecordV1.sealSnapshot(m, SyncMeta(), k, vaultId, 0, dev, 3, fixed), rec, "not even the schema number tells")
        DeviceRecordV1.openSnapshot(rec, k, vaultId, 0, dev).second.use { assertTrue(it.manifest.backupOnly.isEmpty()) }
        // Hand-built, bypassing sharedPart(): a reader refuses it.
        val body = SyncWire.encode(SyncWire.Snapshot.serializer(), SyncWire.Snapshot(ManifestV2Codec.encode(with), SyncWire.meta(SyncMeta())))
        val bad = DeviceRecordV1.seal(DeviceRecordV1.SNAP, body, k, vaultId, 0, dev, 1)
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openSnapshot(bad, k, vaultId, 0, dev) }
        k.close()
    }

    @Test
    fun revokedHintIsTwentyOneBytesAndNothingElseReadsAsOne() {
        val h = DeviceRecordV1.revokedHint(dev)
        assertEquals(21, h.size)
        assertEquals(dev, DeviceRecordV1.readRevokedHint(h))
        assertNull(DeviceRecordV1.readRevokedHint(h.copyOf(20)))
        assertNull(DeviceRecordV1.readRevokedHint(h.copyOf().also { it[4] = 2 }))
    }

    @Test
    fun manifestCarriesSyncStateAsSchema8AndWithoutItStays7() {
        val plain = ManifestV2(2, listOf(item(10)))
        val back7 = ManifestV2Codec.decode(ManifestV2Codec.encode(plain))
        assertEquals(7, back7.schemaVersion)
        assertNull(back7.sync)

        val held = SyncChange(listOf(SyncOp.purge(oid(1), 9)))
        val state = SyncState(
            deviceId = dev, setId = oid(60), nextN = 4, seen = listOf(SyncMark(other, 3)),
            revoked = listOf(SyncMark(oid(70), 8)), heldDeletes = held, clock = 12345,
            meta = SyncMeta(
                items = listOf(
                    ItemMeta(
                        oid(10), listOf(FieldClock(ItemFields.CAPTION, 7)), listOf(AlbumClock(oid(7), 8, false)),
                        supersedes = oid(30), driveCopy = DriveCopy(oid(31), SyncMeta.QUALITY_SAVER, 999, 2048, 1536),
                    ),
                ),
                purged = listOf(Tombstone(oid(11), 4, 5)), albums = listOf(AlbumMeta(oid(7), 3, 0)),
                settingsClocks = listOf(FieldClock(SettingsFields.GALLERY_SORT, 2)), backupQuality = 2, backupQualityClock = 6,
            ),
            contentAbsent = listOf(oid(10)),
            removals = listOf(Removal(3, oid(12), thumb = false), Removal(0, oid(13), thumb = true)),
        )
        val withSync = plain.copy(sync = state)
        val back8 = ManifestV2Codec.decode(ManifestV2Codec.encode(withSync))
        assertEquals(8, back8.schemaVersion)
        assertEquals(state, back8.sync)
        // A schema 7 index's bytes do not change with this build (no existing vector changes).
        assertContentEquals(ManifestV2Codec.encode(plain), ManifestV2Codec.encode(back7))
        assertNotEquals(ManifestV2Codec.encode(plain).size, ManifestV2Codec.encode(withSync).size)
    }
}
