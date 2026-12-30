package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.format.v2.BackupHeader
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.SetKeysV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** §26.2, §26.11: a set gets `keys` of version 3 and has no `head`, whatever stops the change; a set of version 2 stays as it is. */
class HeadlessSetTest {

    private var drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId

    private fun UnlockedVaultV2.sync(name: String = "A", ownHead: Long = 0): VaultSyncOutcome.Synced {
        ms += 1000
        syncClock = now
        return assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, device(name), now, place = "a@example.com", ownHead = ownHead))
    }

    private fun UnlockedVaultV2.add(): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    )

    private fun UnlockedVaultV2.headOf(generation: Long) = BackupSetV1.writeHead(
        manifest.withCopies(manifest.driveCopies()), area, keys.indexKey, keys.backupInfoKey, vaultId, setId.toByteArray(), generation, ms,
    )

    /** The set as version 0.2.0 leaves it: every piece and a head, no `keys` and no records. */
    private fun UnlockedVaultV2.asV1Set(generation: Long) {
        for (item in manifest.items) {
            drive.files[SyncNames.blob(item.id)] = fsForSync.readBytes(paths.blob(item.id))
            drive.files[SyncNames.thumb(item.thumbId)] = fsForSync.readBytes(paths.thumb(item.thumbId))
        }
        drive.files[SyncNames.HEAD] = headOf(generation)
    }

    private fun join(name: String = "B"): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        val set = object : com.cairnlabs.core.backup.set.BackupSetSource {
            override val setId = this@HeadlessSetTest.setId.toByteArray()
            override fun heads() = listOfNotNull(drive.files[SyncNames.HEAD]?.let { MemorySource(it) })
            override fun openPiece(name: String): com.cairnlabs.core.io.FileSource? = error("a join reads the store")
        }
        joinSourceFor(drive, set, setId, p).use { source ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(
                drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    private fun version(): Int = drive.files.getValue(SyncNames.KEYS)[4].toInt()

    private fun assertHeadless(v: UnlockedVaultV2, where: String = "") {
        assertEquals(V2.SET_KEYS_NO_HEAD_VERSION, version(), where)
        assertFalse(SyncNames.HEAD in drive.files, where)
        assertEquals(3, SetKeysV2.readOwn(drive.files.getValue(SyncNames.KEYS), v.keys.backupInfoKey, v.vaultId)?.version, where)
    }

    @Test
    fun aNewSetNeverHasAHead() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.attachToSet(drive, setId, now)
        a.add()
        a.sync()
        assertHeadless(a)
        val keys = drive.files.getValue(SyncNames.KEYS).copyOf()
        a.add()
        repeat(2) { a.sync() }
        join().use { b ->
            assertEquals(2, b.manifest.items.size)
            b.add(); b.sync("B"); a.sync()
            assertEquals(3, a.manifest.items.size)
        }
        assertHeadless(a)
        assertFalse(SyncNames.HEAD in drive.writes)
        assertContentEquals(keys, drive.files.getValue(SyncNames.KEYS), "written once")
    }

    /** What the builds in the testers' hands do with it: P35's reader takes version 2 alone, and one before it looks for a head. */
    @Test
    fun anOlderAppCannotJoin() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.attachToSet(drive, setId, now)
        a.add()
        a.sync()
        assertFailsWith<UnsupportedFormatVersionException> {
            BackupHeader.parse(drive.files.getValue(SyncNames.KEYS).copyOf(BackupHeader.BYTES), "VBK".encodeToByteArray(), V2.SET_KEYS_VERSION, DamagedV2Exception.Part.BACKUP)
        }
        assertFalse(SyncNames.HEAD in drive.files)
    }

    /** Whatever call the connection goes at, before or after it did its work, the set can be joined with everything in it, and the next sync ends it. */
    @Test
    fun aV1SetIsTakenOverWithAStopAtEveryCall() {
        val base = MemoryFileSystem()
        val ids = TestVaultsV2.create(base).use { a -> List(3) { a.add().id }.also { a.asV1Set(7) } }
        val start = LinkedHashMap(drive.files)
        var headStillThere = 0
        var at = 1
        while (true) {
            var done = true
            for (lost in listOf(false, true)) {
                drive = TestDrive().also { it.files.putAll(start) }
                TestVaultsV2.open(base.copy()).use { a ->
                    a.syncClock = now
                    a.attachToSet(drive, setId, now)
                    var calls = 0
                    drive.before = { call, name ->
                        if (++calls == at) {
                            done = false
                            if (lost && call == "delete") drive.files.remove(name)
                            throw DestinationException(Problem.UNREACHABLE)
                        }
                    }
                    ms += 1000
                    val r = runCatching { a.syncWithSet(drive, device("A"), now, place = "a@example.com") }
                    drive.before = { _, _ -> }
                    assertTrue(SyncNames.HEAD in drive.files || (SyncNames.KEYS in drive.files && SyncNames.snap(a.me) in drive.files), "call $at")
                    if (r.isFailure && SyncNames.KEYS in drive.files && SyncNames.HEAD in drive.files) headStillThere++
                    val before = LinkedHashMap(drive.files)
                    // Another phone finds everything, and leaves the set as it should be too.
                    join().use { b -> assertEquals(ids.toSet(), b.manifest.items.map { it.id }.toSet(), "call $at") }
                    assertFalse(SyncNames.HEAD in drive.files, "call $at: the phone that joins finishes it")
                    drive.files.clear()
                    drive.files.putAll(before)
                    assertFalse(a.sync().oldAppSeen, "call $at")
                    assertHeadless(a, "call $at")
                    drive.writes.clear()
                    a.sync()
                    assertEquals(emptyList(), drive.writes, "call $at")
                }
            }
            if (done) break
            at++
        }
        assertTrue(at > 6 && headStillThere > 0, "$at calls, $headStillThere with keys and head")
    }

    @Test
    fun noPieceIsUploadedAgain() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.add()
        a.asV1Set(7)
        a.syncClock = now
        a.attachToSet(drive, setId, now)
        assertEquals(0, a.sync().uploaded)
        assertHeadless(a)
    }

    /** §26.11: an older app wrote after this set was taken over: nobody may lose what only its head says. */
    @Test
    fun aHeadWrittenLaterStopsTheSyncAndStays() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.add()
        a.asV1Set(7)
        a.attachToSet(drive, setId, now)
        a.sync()
        drive.files[SyncNames.HEAD] = a.headOf(8)
        a.add()
        drive.writes.clear()
        repeat(2) { assertTrue(a.sync().oldAppSeen) }
        assertEquals(emptyList(), drive.writes)
        assertTrue(SyncNames.HEAD in drive.files)
        // Its own, put back by a run that did not know better, goes.
        assertFalse(a.sync(ownHead = 8).oldAppSeen)
        assertHeadless(a)
    }

    /** The same, between this phone's read and the delete. */
    @Test
    fun aHeadThatChangesMeanwhileIsNotDeleted() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.add()
        a.asV1Set(7)
        a.attachToSet(drive, setId, now)
        val newer = a.headOf(9)
        drive.before = { call, name -> if (call == "write" && name == SyncNames.KEYS) drive.files[SyncNames.HEAD] = newer }
        a.sync()
        drive.before = { _, _ -> }
        assertContentEquals(newer, drive.files.getValue(SyncNames.HEAD))
        assertTrue(a.sync().oldAppSeen)
    }

    /** On another account this phone finds the set it had there before, with a head that it cannot tell apart from an older app's. */
    @Test
    fun aHeadOnAnotherAccountIsOnlyTakenIfItIsThisPhonesOwn() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.add()
        a.attachToSet(drive, setId, now)
        a.sync()
        a.setCaption(a.manifest.items.single().id, "x")
        a.sync()
        drive = TestDrive()
        a.asV1Set(5)
        assertTrue(a.sync().oldAppSeen)
        assertFalse(SyncNames.KEYS in drive.files)
        assertFalse(a.sync(ownHead = 5).oldAppSeen)
        assertHeadless(a)
        join().use { assertEquals("x", it.manifest.items.single().caption) }
    }

    /** A build of P35 that was in the set already goes on writing its head, and says so in its `info` first. */
    @Test
    fun theHeadOfAPhoneThatIsInTheSetGoesAgain() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.add()
        a.attachToSet(drive, setId, now)
        a.sync()
        join().use { b ->
            val info = DeviceRecordV1.openInfo(drive.files.getValue(SyncNames.info(b.me)), b.keys.syncKey, b.vaultId, b.area, b.me).second
            drive.files[SyncNames.info(b.me)] = DeviceRecordV1.sealInfo(info.copy(headGeneration = 40, knowsBackupOnly = false), b.keys.syncKey, b.vaultId, b.area, b.me, 99)
            drive.files[SyncNames.HEAD] = b.headOf(40)
            assertFalse(a.sync().oldAppSeen)
            assertHeadless(a)
        }
    }

    /** While a photo's change waits for its smaller copy, and the set has its original, the head may be all that names it. */
    @Test
    fun theHeadWaitsForWhatTheRecordsLeaveOut() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        val ids = List(2) { a.add().id }
        a.asV1Set(7)
        a.attachToSet(drive, setId, now)
        val sync = com.cairnlabs.core.sync.SetSync(
            drive, com.cairnlabs.core.sync.SyncKeys(a.keys.syncKey, a.keys.backupInfoKey, a.vaultId, a.area), VaultPieces(a.fsForSync, a.paths), now,
        )
        val r = assertIs<com.cairnlabs.core.sync.PullResult.Merged>(sync.pull(a.manifest))
        val m = com.cairnlabs.core.sync.LocalRecord.putAgain(a.manifest.copy(sync = r.state), setOf(ids[0]), ms) { null }
        sync.push(m, device("A"), waiting = { setOf(ids[0]) })
        assertEquals(3, version())
        assertTrue(SyncNames.HEAD in drive.files)
        val next = sync.push(m, device("A"))
        assertTrue(next.sent.any { it.kind == SyncOp.PUT_ITEM })
        assertFalse(SyncNames.HEAD in drive.files)
    }

    @Test
    fun aVersion2SetGoesOnWithItsHead() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.attachToSet(drive, setId, now)
        val keys = TestVaultsV2.oldKeys(a, setId, ms)
        drive.files[SyncNames.KEYS] = keys
        a.add()
        a.sync()
        join().use { b ->
            b.add(); b.sync("B"); a.sync(); b.sync("B")
            assertContentEquals(keys, drive.files.getValue(SyncNames.KEYS))
            TestVaultsV2.phrase().use { p ->
                OpenedBackupSet.open(MemorySource(drive.files.getValue(SyncNames.HEAD)), p).use { assertEquals(2, it.manifest.items.size) }
            }
        }
    }

    /** `keys` that do not open say nothing of what set this is: no head goes in, and none is taken out. */
    @Test
    fun aSetWithUnreadableKeysIsLeftAsItIs() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        a.attachToSet(drive, setId, now)
        a.add()
        a.sync()
        drive.files[SyncNames.KEYS] = ByteArray(318)
        val head = a.headOf(1)
        drive.files[SyncNames.HEAD] = head
        a.add()
        a.sync()
        assertContentEquals(head, assertNotNull(drive.files[SyncNames.HEAD]))
        assertContentEquals(ByteArray(318), drive.files.getValue(SyncNames.KEYS))
    }
}
