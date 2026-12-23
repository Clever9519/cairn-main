package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.closedTo
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.fingerprint.CheckOutcome
import com.cairnlabs.core.fingerprint.FingerprintCheck
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two whole vaults on one Drive set: photos held only as their Drive copy (§26.10), and a sync beside the app's own work (P35.10). */
class DriveSyncVaultTest {

    private class MemoryStore : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()

        /** Runs inside every call, as Drive's answer would be awaited there. */
        var during: (String) -> Unit = {}

        override fun list(): Map<String, Long> { during("list"); return files.mapValues { it.value.size.toLong() } }
        /** A name whose next read fails, as with no network. */
        var failRead: String? = null

        override fun read(name: String): ByteArray {
            during("read")
            if (name == failRead) { failRead = null; throw DestinationException(Problem.UNREACHABLE) }
            return files.getValue(name).copyOf()
        }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
            during("readRange")
            return files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        }
        override fun write(name: String, bytes: ByteArray) { during("write"); files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) {
            during("upload")
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) { during("delete"); files.remove(name) }
    }

    private val store = MemoryStore()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val original = TestVaultsV2.content(9_000, seed = 4)
    /** Starts as a JPEG does, so that a repair finds it as a photo. */
    private val copyBytes = TestVaultsV2.content(700, seed = 8).also { byteArrayOf(-1, 0xD8.toByte(), -1, 0xE0.toByte()).copyInto(it) }
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

    private fun UnlockedVaultV2.sync(name: String): VaultSyncOutcome.Synced {
        ms += 1000
        syncClock = now
        return assertIs<VaultSyncOutcome.Synced>(syncWithSet(store, device(name), now))
    }

    private fun attached(fs: MemoryFileSystem): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(store, setId, now)
    }

    private fun UnlockedVaultV2.add(name: String = "IMG_1.heic", mime: String = "image/heic"): ItemV2 =
        addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, mime, createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
            TestVaultsV2.source(original), TestVaultsV2.content(300),
        )

    private fun join(fs: MemoryFileSystem, name: String = "B"): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(store, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                store, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    /** A, whose photo went to Drive as a Saver copy, and B, which joined and holds only that copy. */
    private fun withCopyOnly(block: (a: UnlockedVaultV2, b: UnlockedVaultV2, item: ItemV2, fsB: MemoryFileSystem) -> Unit) {
        attached(MemoryFileSystem()).use { a ->
            val item = a.add()
            assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
            assertEquals(1, a.makeDriveCopies(maker, now))
            a.sync("A")
            assertFalse(SyncNames.blob(item.id) in store.files, "the original does not go to Drive")
            val fsB = MemoryFileSystem()
            join(fsB).use { b -> block(a, b, item, fsB) }
        }
    }

    // ---- A photo held only as its Drive copy ------------------------------------------------

    @Test
    fun aPhotoReceivedAsItsCopyOpensFromIt() = withCopyOnly { a, b, item, fsB ->
        val here = b.manifest.items.single()
        assertEquals(item.id, here.id)
        assertFalse(fsB.exists("vault/files/${SyncNames.blob(item.id)}"))
        assertContentEquals(copyBytes, TestVaultsV2.readAll(b, here))
        assertContentEquals(original, TestVaultsV2.readAll(a, item), "the phone that took it still opens the original")
        assertTrue(b.hasContainer(item.id))
        assertEquals(0, b.sweepOrphans(), "the copy is not an orphan")
        // The fingerprint is the original's: a copy is never called changed or damaged.
        assertNotNull(here.captureSha256)
        assertEquals(CheckOutcome.NotRecorded, FingerprintCheck.run(b, here))
        assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(a, item))
    }

    @Test
    fun aCopyLeavesTheVaultAsTheJpegItIs() = withCopyOnly { a, b, item, _ ->
        val held = b.asHeld(b.manifest.items.single())
        assertEquals(listOf("image/jpeg", "IMG_1.jpg", copyBytes.size.toLong(), 2048L), listOf<Any>(held.mimeType, held.originalName, held.plaintextSize, held.width))
        assertNull(held.captureSha256)
        assertEquals(item.id, held.id)
        assertTrue(a.asHeld(item) === item, "a photo with its own file is left as it is")
    }

    @Test
    fun deletingForGoodDestroysTheCopyAtOnce() = withCopyOnly { _, b, item, fsB ->
        b.deleteForGood(item.id)
        assertTrue(fsB.allFiles().none { it.endsWith(".blob") }, "nothing of the photo is left")
    }

    @Test
    fun emptyingRecentlyDeletedDestroysTheCopyAtOnce() = withCopyOnly { _, b, item, fsB ->
        b.deleteForGood(listOf(item.id))
        assertTrue(fsB.allFiles().none { it.endsWith(".blob") })
    }

    @Test
    fun aVaultBackupHoldsTheCopyAndRestores() = withCopyOnly { _, b, item, _ ->
        val plain = b.addItem(TestVaultsV2.photo(ms), TestVaultsV2.source(original), TestVaultsV2.content(300))
        b.setLinks(plain.id, listOf(item.id))
        val album = b.createAlbum("Trip", ms)
        b.addToAlbum(album.id, listOf(item.id))
        b.setAlbumCover(album.id, item.id)
        val sink = MemorySink().also { b.exportBackup(it, createdAt = 77) }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(sink.toByteArray()), p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS)
        }.use { r ->
            assertEquals(2, r.manifest.items.size)
            assertNull(r.manifest.sync, "a restored vault is in no set")
            val photo = r.manifest.items.single { it.originalName == "IMG_1.jpg" }
            assertContentEquals(copyBytes, TestVaultsV2.readAll(r, photo))
            assertEquals(listOf(photo.id), r.manifest.items.single { it.id == plain.id }.linkedIds, "links follow")
            assertEquals(photo.id, r.manifest.albums.single().coverItemId, "the cover follows")
        }
    }

    @Test
    fun forgotMyPinKeepsTheCopyAndThePhonesPlaceInTheSet() = withCopyOnly { _, b, item, fsB ->
        val place = b.manifest.sync!!.deviceId
        b.lock()
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(fsB).repairWithPhrase(p, TestVaultsV2.otherPin, TestVaultsV2.hardware, now = ms)
        }.let { r ->
            r.vault.use { v ->
                assertTrue(r.droppedItems.isEmpty() && r.adoptedItems.isEmpty())
                assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single { it.id == item.id }))
                assertEquals(place, v.manifest.sync?.deviceId)
                v.sync("B")
            }
        }
    }

    @Test
    fun theOriginalIsUsedOnceItArrives() = withCopyOnly { a, b, item, _ ->
        assertTrue(a.setDriveQuality(PhotoQuality.ORIGINAL, ms))
        assertEquals(1, a.makeDriveCopies(maker, now))
        a.sync("A")
        b.sync("B")
        val here = b.manifest.items.single()
        assertContentEquals(original, TestVaultsV2.readAll(b, here))
        assertTrue(b.asHeld(here) === here)
        assertEquals(CheckOutcome.Unchanged, FingerprintCheck.run(b, here))
        assertEquals(item.id, here.id)
    }

    /** A vault with years of photos in it turns on Drive sync: the phone that joins gets them all. */
    @Test
    fun whatTheVaultHeldBeforeSyncReachesTheOtherPhone() {
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            val ids = (1..6).map { a.add("IMG_$it.jpg", "image/jpeg").id }
            val album = a.createAlbum("Trip", ms)
            a.addToAlbum(album.id, ids.take(2))
            a.setCaption(ids[0], "beach")
            a.attachToSet(store, setId, now)
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                assertEquals(ids.toSet(), b.manifest.items.map { it.id }.toSet())
                assertEquals("beach", b.manifest.items.single { it.id == ids[0] }.caption)
                assertEquals(2, b.manifest.items.count { it.albumIds == listOf(album.id) })
                for (item in b.manifest.items) assertContentEquals(original, TestVaultsV2.readAll(b, item))
                assertFalse(b.sync("B").changed, "the first snapshot is read once")
                // And from then on a delete of one of them is seen by both.
                a.sync("A")
                b.deleteForGood(ids[5])
                b.sync("B")
                a.sync("A")
                assertEquals(ids.take(5).toSet(), a.manifest.items.map { it.id }.toSet())
            }
        }
    }

    // ---- The app beside a sync (P35.10) -----------------------------------------------------

    @Test
    fun editsGoThroughWhileDriveIsSlowAndNoneIsLost() {
        attached(MemoryFileSystem()).use { a ->
            val item = a.add()
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                a.setCaption(item.id, "from A")
                a.add("IMG_2.jpg", "image/jpeg")
                a.sync("A")
                b.add("IMG_3.jpg", "image/jpeg")

                // In every Drive call of B's sync, another thread edits B. With the change lock held it could not finish.
                var edits = 0
                store.during = { call ->
                    val n = ++edits
                    val t = thread { b.setMarks(item.id, listOf(n.toLong())); b.openItem(item.id).close() }
                    t.join(10_000)
                    assertFalse(t.isAlive, "the vault was held during $call")
                }
                val outcome = b.sync("B")
                store.during = {}
                assertTrue(outcome.changed && edits > 5, "$edits")
                assertEquals(3, b.manifest.items.size)
                val mine = b.manifest.items.single { it.id == item.id }
                assertEquals("from A", mine.caption)
                assertEquals(listOf(edits.toLong()), mine.marksMs, "the last edit stands")
                assertNotNull(b.manifest.sync!!.pending, "what came after the record waits for the next one")

                b.sync("B")
                assertNull(b.manifest.sync!!.pending)
                assertTrue(a.sync("A").changed)
                assertEquals(listOf(edits.toLong()), a.manifest.items.single { it.id == item.id }.marksMs)
                assertEquals(3, a.manifest.items.size)
                assertFalse(a.sync("A").changed, "nothing new")
            }
        }
    }

    @Test
    fun anEditMadeWhileAttachingReachesTheOthers() {
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            val item = a.add()
            var done = false
            a.attachToSet(store, setId, now)
            store.during = { if (it == "write" && !done) { done = true; ms += 5; a.setCaption(item.id, "late") } }
            a.sync("A")
            store.during = {}
            a.sync("A")
            join(MemoryFileSystem()).use { b -> assertEquals("late", b.manifest.items.single().caption) }
        }
    }

    @Test
    fun aLockDuringADownloadStopsTheSyncAndWritesNothingMore() {
        attached(MemoryFileSystem()).use { a ->
            a.add()
            a.sync("A")
            val fsB = MemoryFileSystem()
            val b = join(fsB)
            a.add("IMG_2.jpg", "image/jpeg")
            a.add("IMG_3.jpg", "image/jpeg")
            a.sync("A")
            val index = fsB.readBytes("vault/index")
            var ranges = 0
            store.during = { if (it == "readRange" && ++ranges == 3) b.lock() }
            assertFailsWith<VaultLockedException> { b.syncWithSet(store, device("B"), now) }
            store.during = {}
            assertContentEquals(index, fsB.readBytes("vault/index"), "nothing half done is committed")
            TestVaultsV2.open(fsB).use { again ->
                again.sweepOrphans()
                again.sync("B")
                assertEquals(3, again.manifest.items.size)
                for (item in again.manifest.items) assertContentEquals(original, TestVaultsV2.readAll(again, item))
            }
        }
    }

    @Test
    fun aLockDuringAnUploadLetsThatFileFinishAndSendsTheRestNextTime() {
        val fs = MemoryFileSystem()
        val a = attached(fs)
        val ids = (1..3).map { a.add("IMG_$it.jpg", "image/jpeg").id }
        var uploads = 0
        store.during = { if (it == "upload" && ++uploads == 2) a.lock() }
        assertFailsWith<VaultLockedException> { a.syncWithSet(store, device("A"), now) }
        assertEquals(2, uploads, "no new file starts after the lock")
        store.during = {}
        TestVaultsV2.open(fs).use { again ->
            assertNotNull(again.manifest.sync!!.pending)
            again.sync("A")
            assertNull(again.manifest.sync!!.pending)
            assertTrue(ids.all { SyncNames.blob(it) in store.files })
        }
    }

    /** "Another phone took over" outlives the app, belongs to the vault it happened to, and goes when it is read. */
    @Test
    fun theTakenOverNoticeStaysUntilRead() {
        val fsA = MemoryFileSystem()
        attached(fsA).use { a ->
            a.add()
            TestVaultsV2.otherPhrase().use { p -> a.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                b.sync("B")
                b.removeSyncDevice(store, a.manifest.sync!!.deviceId, 1, now)
            }
            val noBackup = MemoryFileSystem()
            val states = AutoBackupStateStore(noBackup).apply { update { it.copy(drive = DriveDestinationState("a@b.c")) } }
            val before = a.manifest.items
            val seen = mutableListOf<DriveSyncView>()
            fun sync() = DeviceSync(BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes), states, { _, _, _ -> store }, { device("A") }, now, onView = { _, v -> seen += v })
            assertNull(sync().viewAtUnlock(a))
            assertIs<VaultSyncOutcome.Revoked>(sync().run(a))
            assertTrue(seen.single().revoked)
            assertNull(states.read().drive, "Drive backup is off")
            assertEquals(before, a.manifest.items, "everything on the phone stays")
            assertTrue(sync().viewAtUnlock(a)!!.revoked, "a new app run still says so")
            TestVaultsV2.open(fsA, TestVaultsV2.otherPin).use { decoy -> assertNull(sync().viewAtUnlock(decoy), "a decoy never hears of it") }
            sync().dismissTakenOver(a)
            assertNull(sync().viewAtUnlock(a))
        }
    }

    /**
     * P35.14, seen on two phones: Drive turned off and on again on A, then B restored with "Stop other phones". The
     * background job and the sync must use one set, or B restores from one A is not in and nobody is stopped.
     */
    @Test
    fun aTakeoverStopsAPhoneThatTurnedDriveOffAndOn() = TestVaultsV2.create(MemoryFileSystem()).use { a ->
        a.syncClock = now
        val noBackup = MemoryFileSystem()
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes)
        val drive = HashMap<String, MemoryStore>()
        fun sync() = DeviceSync(sets, states, { _, hex, _ -> drive.getOrPut(hex) { MemoryStore() } }, { device("A") }, now).run(a)
        fun turnOn() {
            sets.startSet(a)
            states.update { it.copy(drive = DriveDestinationState("a@b.c")) }
        }
        a.add()
        turnOn()
        assertIs<VaultSyncOutcome.Synced>(sync())
        sets.forget()
        states.delete()
        turnOn()
        ms += 1000
        assertIs<VaultSyncOutcome.Synced>(sync())

        val (hex, there) = drive.entries.single()
        assertEquals(hex, sets.setIdHex(), "the upload job's set is the one that syncs")
        ms += 1000
        val joined = TestVaultsV2.phrase().use { p ->
            assertNotNull(JoinSource.fromKeys(there, ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }), p)).use { source ->
                VaultStoreV2(MemoryFileSystem()).joinFromSet(
                    there, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = true, now = now,
                )
            }
        }
        joined.first.use { b -> assertEquals(1, b.manifest.items.size) }
        assertIs<VaultSyncOutcome.Revoked>(sync())
        assertNull(states.read().drive, "A stops")
        assertEquals(1, a.manifest.items.size, "and keeps what it has")
    }

    /** P35.16, what the delete dialog says: the set another phone deleted comes back whole from a phone that still syncs. */
    @Test
    fun aDeletedSetIsPutBackByAPhoneThatStillSyncs() = attached(MemoryFileSystem()).use { a ->
        val item = a.add()
        a.sync("A")
        join(MemoryFileSystem()).use { b ->
            b.sync("B")
            store.files.clear()
            assertTrue(b.sync("B").uploaded >= 2)
            assertTrue(SyncNames.blob(item.id) in store.files && SyncNames.KEYS in store.files)
            join(MemoryFileSystem(), "C").use { c -> assertContentEquals(original, TestVaultsV2.readAll(c, c.manifest.items.single())) }
        }
    }

    // ---- "Use mobile data" off (P35.18) -------------------------------------------------------

    private val wifi = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
    private val mobile = wifi.copy(unmetered = false)
    private val noNetwork = PhoneConditions(connected = false, unmetered = false, batteryLow = false)

    /** A phone whose Drive backup is on, with [phone] as its network; [opened] counts the times Drive was asked for. */
    private inner class OnPhone(val vault: UnlockedVaultV2) {
        var phone = wifi
        var opened = 0
        var goOn: () -> Boolean = { error("not opened") }
        /** What happens while a run waits to hear whether Wi-Fi is gone; [settled] counts the waits. */
        var settling: () -> Unit = {}
        var settled = 0
        var networkFails = false
        val views = mutableListOf<DriveSyncView>()
        private val noBackup = MemoryFileSystem()
        val sets = BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes).apply { startSet(vault) }
        val states = AutoBackupStateStore(noBackup).apply {
            update { it.copy(drive = DriveDestinationState("a@b.c", itemsThere = 7, lastSuccessAt = 5, lastAttemptAt = 6)) }
        }
        val sync = DeviceSync(
            sets, states, { _, _, on -> opened++; goOn = on; store }, { device("A") }, now,
            onView = { _, v -> views += v },
            network = { check(!networkFails); phone }, letNetworkSettle = { settled++; settling() },
        )

        fun run(): VaultSyncOutcome? { ms += 1000; return sync.run(vault) }
        fun catchUp(): VaultSyncOutcome? { ms += 1000; return sync.catchUp(vault) }
    }

    @Test
    fun withoutWifiASyncOpensNothingAndGoesWhenItMay() = attached(MemoryFileSystem()).use { a ->
        a.add()
        val on = OnPhone(a)
        val before = on.states.read()
        for (network in listOf(mobile, noNetwork)) {
            on.phone = network
            assertNull(on.run())
            assertEquals(0, on.opened)
            assertTrue(store.files.isEmpty())
            assertEquals(before, on.states.read(), "no success, no attempt and no problem: the last success stays true")
            assertTrue(on.sync.waiting)
            assertNull(on.catchUp(), "not yet")
            assertEquals(0, on.opened)
        }
        // Wi-Fi is back: once, and then nothing is owed.
        on.phone = wifi
        assertIs<VaultSyncOutcome.Synced>(on.catchUp())
        assertEquals(ms, on.states.read().drive!!.lastSuccessAt)
        assertFalse(on.sync.waiting)
        assertNull(on.catchUp())
        assertEquals(1, on.opened)
        // Or the owner turns "Use mobile data" on.
        on.phone = mobile
        assertNull(on.run())
        on.states.update { it.copy(driveOnMobileData = true) }
        assertIs<VaultSyncOutcome.Synced>(on.catchUp())
        assertIs<VaultSyncOutcome.Synced>(on.run())
        assertFalse(on.sync.waiting)
    }

    /** Wherever on its way a sync loses Wi-Fi: not one call more, no warning, and the next one ends what is left. */
    @Test
    fun aSyncThatLosesWifiStopsThereAndIsFinishedLater() {
        var calls = Int.MAX_VALUE
        var after = 0
        while (after < calls) {
            after++
            store.files.clear()
            store.during = {}
            TestVaultsV2.create(MemoryFileSystem()).use { b ->
                // Both directions: B gets A's photo and sends its own.
                b.syncClock = now
                b.attachToSet(store, setId, now)
                val other = attachedOther(b)
                val on = OnPhone(b)
                val mine = (1..2).map { b.add("B_$it.jpg", "image/jpeg").id }
                val before = on.states.read()
                var seen = 0
                val sent = mutableListOf<Set<String>>()
                store.during = { if (++seen == after) { on.phone = mobile; sent += store.files.keys.toSet() } }
                val first = on.run()
                if (calls == Int.MAX_VALUE && first != null) calls = after
                if (first == null) {
                    assertEquals(after, seen, "the call under way ends, and no other starts")
                    assertEquals(before, on.states.read(), "stopped at $after")
                    assertTrue(on.sync.waiting)
                    assertNull(on.catchUp())
                    assertTrue(store.files.keys.containsAll(sent.single()), "what went up stays")
                }
                store.during = {}
                on.phone = wifi
                on.run()
                assertNull(on.states.read().drive!!.lastProblem)
                assertEquals((mine + other).toSet(), b.manifest.items.map { it.id }.toSet(), "stopped at $after")
                assertTrue(mine.all { SyncNames.blob(it) in store.files }, "stopped at $after")
            }
        }
        assertTrue(calls > 10, "every call was tried, $calls")
    }

    /** Another phone of [b]'s vault, with one photo in the set; returns its id. */
    private fun attachedOther(b: UnlockedVaultV2): ObjectId {
        b.sync("B")
        return join(MemoryFileSystem(), "C").use { c ->
            val id = c.add("C.jpg", "image/jpeg").id
            c.sync("C")
            id
        }
    }

    /** A failure with Wi-Fi there is still one; Drive's client ends a stopped upload with FAILED, and that is none. */
    @Test
    fun onlyTheLossOfWifiIsNoProblem() = attached(MemoryFileSystem()).use { a ->
        a.add()
        val on = OnPhone(a)
        store.during = { throw DestinationException(Problem.UNREACHABLE) }
        assertNull(on.run())
        assertEquals(Problem.UNREACHABLE, on.states.read().drive?.lastProblem)
        assertFalse(on.sync.waiting)

        on.states.update { it.copy(drive = DriveDestinationState("a@b.c")) }
        val pending = com.cairnlabs.core.backup.auto.PendingUpload("x", "https://example.invalid/s", 9)
        store.during = { call ->
            if (call == "upload") {
                on.phone = mobile
                // As between two parts of a long video: asked, it keeps its place and fails.
                if (!on.goOn()) {
                    on.states.update { s -> s.copy(drive = s.drive!!.copy(pending = pending)) }
                    on.phone = wifi // back at once: this run is over all the same
                    throw DestinationException(Problem.FAILED)
                }
            }
        }
        assertNull(on.run())
        assertNull(on.states.read().drive?.lastProblem)
        assertEquals(pending, on.states.read().drive?.pending)
        assertTrue(on.sync.waiting)
        store.during = {}
        assertIs<VaultSyncOutcome.Synced>(on.catchUp())
        assertNull(on.states.read().drive?.pending)
    }

    /** The system may name Wi-Fi a moment longer than it is there: a run that can't reach Drive asks again before it warns. */
    @Test
    fun aWifiLossTheSystemTellsLateIsNoProblem() = attached(MemoryFileSystem()).use { a ->
        a.add()
        val on = OnPhone(a)
        val before = on.states.read()
        store.during = { throw DestinationException(Problem.UNREACHABLE) }
        on.settling = {
            // Nothing is held during the wait: a backup job may go.
            assertEquals(true, com.cairnlabs.core.backup.auto.DriveTurn.forRun { true })
            on.phone = mobile
        }
        assertNull(on.run())
        assertEquals(1, on.settled)
        assertEquals(before, on.states.read())
        assertTrue(on.sync.waiting)
        store.during = {}
        on.phone = wifi
        assertIs<VaultSyncOutcome.Synced>(on.catchUp())
        assertEquals(1, on.settled, "no wait where nothing failed")
    }

    @Test
    fun driveOutOfReachOnWifiIsStillAProblem() = attached(MemoryFileSystem()).use { a ->
        a.add()
        val on = OnPhone(a)
        store.during = { throw DestinationException(Problem.UNREACHABLE) }
        assertNull(on.run())
        val first = on.states.read().drive!!
        assertEquals(Triple(Problem.UNREACHABLE, ms, ms), Triple(first.lastProblem, first.lastAttemptAt, first.problemSince))
        assertEquals(5, first.lastSuccessAt)
        assertFalse(on.sync.waiting)
        assertEquals(1, on.settled)
        // A backup job that tried during the wait is not written over.
        on.settling = { on.states.update { it.copy(drive = it.drive!!.copy(lastAttemptAt = ms + 1, lastSuccessAt = ms + 1, lastProblem = null, problemSince = 0)) } }
        assertNull(on.run())
        assertNull(on.states.read().drive!!.lastProblem)
        // Drive turned off during the wait: nothing is owed and nothing comes back.
        on.settling = { on.states.update { it.copy(drive = null) }; on.phone = mobile }
        assertNull(on.run())
        assertNull(on.states.read().drive)
        assertFalse(on.sync.waiting)
        // Other failures, and any with mobile data allowed, are told at once.
        on.settling = {}
        on.phone = wifi
        on.settled = 0
        on.states.update { it.copy(drive = DriveDestinationState("a@b.c")) }
        store.during = { throw DestinationException(Problem.FULL) }
        assertNull(on.run())
        assertEquals(Problem.FULL, on.states.read().drive?.lastProblem)
        on.states.update { it.copy(driveOnMobileData = true) }
        store.during = { throw DestinationException(Problem.UNREACHABLE) }
        assertNull(on.run())
        assertEquals(Problem.UNREACHABLE, on.states.read().drive?.lastProblem)
        assertEquals(0, on.settled)
        // A lock during the wait changes nothing: Drive was out of reach before it.
        on.states.update { it.copy(drive = DriveDestinationState("a@b.c"), driveOnMobileData = false) }
        on.settling = { a.lock() }
        assertNull(on.run())
        assertEquals(1, on.settled)
        assertEquals(Problem.UNREACHABLE, on.states.read().drive?.lastProblem)
    }

    /** A network that can't be read is not taken for Wi-Fi. */
    @Test
    fun aFailedNetworkCheckCountsAsNoWifi() = attached(MemoryFileSystem()).use { a ->
        a.add()
        val on = OnPhone(a)
        val before = on.states.read()
        on.networkFails = true
        assertNull(on.run())
        assertNull(on.catchUp())
        assertEquals(0, on.opened)
        assertEquals(before, on.states.read())
        assertTrue(on.sync.waiting)
        on.networkFails = false
        assertIs<VaultSyncOutcome.Synced>(on.catchUp())
        assertFalse(on.sync.waiting)
    }

    /** A lost phone can be stopped on mobile data: its two small files go, the rest waits. */
    @Test
    fun removingAPhoneGoesOnMobileDataAndNothingElse() = attached(MemoryFileSystem()).use { a ->
        a.add()
        a.sync("A")
        join(MemoryFileSystem()).use { b ->
            b.sync("B")
            val on = OnPhone(a)
            assertIs<VaultSyncOutcome.Synced>(on.run())
            on.phone = mobile
            val target = b.manifest.sync!!.deviceId
            val late = a.add("LATE.jpg", "image/jpeg")
            val before = store.files.keys.toSet()
            val state = on.states.read()
            on.sync.removeDevice(a, target, on.views.last().devices.single { it.id == target }.merged)
            assertEquals(setOf(SyncNames.revoke(a.manifest.sync!!.deviceId, target), SyncNames.revoked(target)), store.files.keys - before)
            assertEquals(state, on.states.read())
            assertTrue(on.sync.waiting)
            assertEquals(1, on.views.size, "no sync, so no new list: the page marks the phone itself")
            assertTrue(on.views.last().withRemoved(target).devices.single { it.id == target }.revoked)
            assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(store, device("B"), now))
            on.phone = wifi
            assertIs<VaultSyncOutcome.Synced>(on.catchUp())
            assertTrue(SyncNames.blob(late.id) in store.files)
            assertTrue(on.views.last().devices.single { it.id == target }.revoked)
        }
    }

    /** What finishes a takeover is on the phone only, so it waits for no network. */
    @Test
    fun aTakeoverIsFinishedWithoutWifi() = attached(MemoryFileSystem()).use { a ->
        a.add()
        a.sync("A")
        join(MemoryFileSystem()).use { b -> b.sync("B"); b.removeSyncDevice(store, a.manifest.sync!!.deviceId, 1, now) }
        val on = OnPhone(a)
        assertIs<VaultSyncOutcome.Revoked>(a.syncWithSet(store, device("A"), now)) // the app closed right after the mark
        on.phone = mobile
        assertNull(on.run())
        assertNull(on.states.read().drive)
        assertTrue(on.views.single().revoked)
        assertFalse(on.sync.waiting)
        assertEquals(0, on.opened)
    }

    /** P35.16: the sync refuses an area the phone's Drive backup is not for, even one with a place in a set of its own. */
    @Test
    fun anAreaTheBackupIsNotForNeverSyncs() {
        val fs = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes)
        var opened = 0
        fun run(v: UnlockedVaultV2) = DeviceSync(sets, states, { _, _, _ -> opened++; store }, { device("A") }, now).run(v)
        TestVaultsV2.create(fs).use { v ->
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            sets.startSet(v)
            states.update { it.copy(drive = DriveDestinationState("a@b.c")) }
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            d.attachToSet(store, setId, now) // as a build before P35.16 could
            assertNull(run(d), "another area's bundle")
        }
        // With no bundle, an area in no set has none to name.
        sets.forget()
        states.write(com.cairnlabs.core.backup.auto.AutoBackupState(drive = DriveDestinationState("a@b.c"), sharesSet = true))
        val other = MemoryFileSystem()
        TestVaultsV2.create(other).use { assertNull(run(it), "no place in any set") }
        assertEquals(0, opened)
        // The vault that joined syncs, but not to an account its owner has to choose again.
        attached(MemoryFileSystem()).use { v ->
            assertIs<VaultSyncOutcome.Synced>(run(v))
            opened = 0
            states.update { it.copy(drive = DriveDestinationState("", lastProblem = Problem.SIGNED_OUT)) }
            assertNull(run(v))
            assertEquals(0, opened)
        }
    }

    /**
     * P35.16: a phone that joined and then lost its index ("Forgot PIN") is in no set any more. Its bundle still says the
     * backup is its own, so it syncs again, and what it found again takes its names from the set, not the other way round.
     */
    @Test
    fun aJoinedPhoneThatLostItsIndexKeepsItsBackup() = attached(MemoryFileSystem()).use { a ->
        val items = listOf(a.add("IMG_1.jpg", "image/jpeg"), a.add("IMG_2.jpg", "image/jpeg"))
        a.setCaption(items[0].id, "mine")
        a.sync("A")
        val fsB = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes)
        states.write(com.cairnlabs.core.backup.auto.AutoBackupState(drive = DriveDestinationState("a@b.c"), sharesSet = true))
        join(fsB).use { b -> sets.afterUnlock(b); sets.holdJoinedSet(b, states); b.sync("B"); assertTrue(sets.owns(b)) }
        for (bundle in listOf(true, false)) {
            val disk = fsB.copy()
            disk.writeDurably("vault/index", ByteArray(disk.size("vault/index").toInt()))
            val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms) }
            r.vault.use { v ->
                assertTrue(r.rebuiltIndex)
                assertNull(v.manifest.sync)
                if (!bundle) noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
                sets.afterUnlock(v)
                sets.holdJoinedSet(v, states)
                assertFalse(closedTo(v, sets.settle(v)), "never taken for another area")
                assertEquals(bundle, sets.owns(v))
                if (!bundle) return@use // nothing proves it is the owner's: the page is real and off
                ms += 1000
                v.syncClock = now
                assertIs<VaultSyncOutcome.Synced>(DeviceSync(sets, states, { _, _, _ -> store }, { device("B") }, now).run(v))
                assertEquals(setOf("IMG_1.jpg", "IMG_2.jpg"), v.manifest.items.map { it.originalName }.toSet())
                a.sync("A")
                assertEquals(setOf("IMG_1.jpg", "IMG_2.jpg"), a.manifest.items.map { it.originalName }.toSet())
                assertEquals("mine", a.manifest.items.single { it.id == items[0].id }.caption)
            }
        }
    }

    /** [fsB]'s vault with its index lost and repaired with the 12 words, in no set until it is attached again. */
    private fun repaired(fsB: MemoryFileSystem): UnlockedVaultV2 {
        val disk = fsB.copy()
        disk.writeDurably("vault/index", ByteArray(disk.size("vault/index").toInt()))
        val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms) }
        repairedFs = disk
        assertNull(r.vault.manifest.sync)
        return r.vault.also { it.syncClock = now }
    }

    private lateinit var repairedFs: MemoryFileSystem

    /** P35.16: the repair finds the Drive copy as a file of its own. It is the photo's, not a second photo, on both phones. */
    @Test
    fun aCopyFoundByARepairIsNotASecondPhoto() = withCopyOnly { a, _, item, fsB ->
        repaired(fsB).use { v ->
            val found = v.manifest.items.single()
            assertEquals(ItemV2.MEDIA_PHOTO, found.mediaType)
            assertTrue(found.id != item.id)
            v.attachToSet(store, setId, now)
            v.sync("B")
            val here = v.manifest.items.single()
            assertEquals(item.id, here.id)
            assertEquals("IMG_1.heic", here.originalName)
            assertTrue(repairedFs.exists("vault/files/${SyncNames.blob(found.id)}"), "the only copy here stays")
            assertFalse(repairedFs.exists("vault/thumbs/${SyncNames.thumb(found.thumbId)}"))
            assertContentEquals(copyBytes, TestVaultsV2.readAll(v, here))
            assertEquals(0, v.sweepOrphans(), "nothing is left over, and the copy is named")
            assertContentEquals(copyBytes, TestVaultsV2.readAll(v, here))
            a.sync("A")
            assertEquals(listOf(item.id), a.manifest.items.map { it.id })
            assertContentEquals(original, TestVaultsV2.readAll(a, a.manifest.items.single()))
            v.sync("B")
            assertEquals(listOf(item.id), v.manifest.items.map { it.id })
            assertTrue(SyncNames.blob(found.id) in store.files, "Drive keeps the copy")
        }
    }

    /** P35.16: the photo is deleted, or the owner has touched what was found: it may be all that is left, so it stays an item. */
    @Test
    fun aCopyFoundByARepairStaysWhenAnythingIsUnsure() {
        for (case in listOf("recently deleted", "deleted for good", "touched")) {
            store.files.clear()
            withCopyOnly { a, _, item, fsB ->
                when (case) {
                    "recently deleted" -> a.moveToRecentlyDeleted(listOf(item.id), ms)
                    "deleted for good" -> a.deleteForGood(item.id)
                }
                a.sync("A")
                repaired(fsB).use { v ->
                    val found = v.manifest.items.single()
                    if (case == "touched") v.setCaption(found.id, "mine")
                    v.attachToSet(store, setId, now)
                    v.sync("B")
                    assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single { it.id == found.id }), case)
                    v.sync("B")
                    v.sweepOrphans()
                    assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single { it.id == found.id }), case)
                }
            }
        }
    }

    /**
     * P35.17: items from before Drive sync are at clock 0 in the set, as is what a repair finds. The set's entry wins whole:
     * the repair's time and empty thumbnail reach no phone, whatever happened to the item on the other one.
     */
    @Test
    fun whatARepairFoundNeverReplacesTheSetsEntry() {
        // "held": so many are in Recently deleted that the owner is asked first.
        for ((case, deleted) in listOf("live" to 0, "recently deleted" to 1, "held" to 4, "for good" to 1)) {
            store.files.clear()
            TestVaultsV2.create(MemoryFileSystem()).use { a ->
                a.syncClock = now
                val all = (1..8).map { a.add("IMG_$it.jpg", "image/jpeg") }
                val album = a.createAlbum("Trip", ms)
                a.addToAlbum(album.id, listOf(all[7].id))
                a.attachToSet(store, setId, now)
                a.sync("A")
                val fsB = MemoryFileSystem()
                join(fsB).close()
                val gone = all.take(deleted).map { it.id }
                if (case == "for good") a.deleteForGood(gone) else if (deleted > 0) a.moveToRecentlyDeleted(gone, ms)
                a.sync("A")
                ms += 60_000
                repaired(fsB).use { v ->
                    assertTrue(v.manifest.items.none { f -> all.any { it.thumbId == f.thumbId || it.addedAt == f.addedAt } })
                    v.attachToSet(store, setId, now)
                    assertEquals(if (case == "held") 4 else 0, v.sync("B").heldDeletes)
                    a.sync("A")
                    v.sync("B")
                    val left = if (case == "for good") all.drop(1) else all
                    for ((phone, vault) in listOf("A" to a, "B" to v)) {
                        assertEquals(left.map { it.id }.toSet(), vault.manifest.items.map { it.id }.toSet(), "$case on $phone")
                        for (item in left) {
                            val here = vault.manifest.items.single { it.id == item.id }
                            assertEquals(listOf(item.thumbId, item.addedAt, item.createdAt, item.originalName), listOf(here.thumbId, here.addedAt, here.createdAt, here.originalName), "$case on $phone")
                            assertContentEquals(item.captureSha256, here.captureSha256)
                            assertContentEquals(original, TestVaultsV2.readAll(vault, here))
                            assertContentEquals(TestVaultsV2.content(300), vault.readThumbnail(here.id))
                        }
                        assertEquals(listOf(album.id), vault.manifest.items.single { it.id == all[7].id }.albumIds)
                        val inRecentlyDeleted = vault.manifest.items.filter { it.deletedAt != 0L }.map { it.id }
                        assertEquals(if (case == "for good" || (case == "held" && phone == "B")) emptyList() else gone, inRecentlyDeleted, "$case on $phone")
                    }
                    if (case == "for good") assertFalse(repairedFs.exists("vault/files/${SyncNames.blob(gone[0])}"), "deleted is deleted")
                }
            }
        }
    }

    /**
     * P35.17: a copy a repair found, kept as an item since the owner touched it, is also the file another photo opens from.
     * Either can be deleted, here or on the other phone, and the file goes with the last one only.
     */
    @Test
    fun aFileTwoItemsOpenFromGoesWithTheLast() {
        for (first in listOf("found", "photo")) for (onA in listOf(false, true)) for (batch in listOf(false, true)) {
            val case = "$first first, on A: $onA, batch: $batch"
            store.files.clear()
            withCopyOnly { a, _, item, fsB ->
                repaired(fsB).use { v ->
                    val found = v.manifest.items.single().id
                    v.setCaption(found, "mine")
                    repeat(if (batch) 0 else 10) { v.add("X_$it.jpg", "image/jpeg") } // enough for a delete on A not to be held
                    v.attachToSet(store, setId, now)
                    v.sync("B")
                    a.sync("A")
                    v.sync("B")
                    val file = "vault/files/${SyncNames.blob(found)}"
                    val by = if (onA) a else v
                    fun delete(id: ObjectId) {
                        if (batch) by.deleteForGood(listOf(id)) else by.deleteForGood(id)
                        by.sync("by")
                        if (onA && v.sync("B").heldDeletes > 0) v.decideHeldDeletes(keep = false, nowMs = ms)
                        assertTrue(v.manifest.items.none { it.id == id }, case)
                    }
                    val (one, other) = if (first == "found") found to item.id else item.id to found
                    delete(one)
                    assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single { it.id == other }), case)
                    v.sync("B"); a.sync("A"); v.sync("B")
                    assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single { it.id == other }), case)
                    delete(other)
                    assertFalse(repairedFs.exists(file), "$case: nothing uses it any more")
                }
            }
        }
    }

    /** P35.16: what the keyless run already put is not sent again, and a photo with a copy goes up as that copy alone. */
    @Test
    fun theSyncFinishesWhatTheKeylessRunPut() = attached(MemoryFileSystem()).use { a ->
        a.add()
        assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
        assertEquals(1, a.makeDriveCopies(maker, now))
        fun names(onlyForDrive: Boolean) =
            BackupSets(BackupSetStore(MemoryFileSystem()), now, VaultCrypto::randomBytes, onlyForDrive = { onlyForDrive }).startSet(a).pieces.map { it.name }
        val copy = a.manifest.sync!!.meta.items.single().driveCopy!!
        assertEquals(SyncNames.blob(a.manifest.items.single().id), names(onlyForDrive = false).first(), "a folder always gets the original")
        val pieces = names(onlyForDrive = true)
        assertEquals(SyncNames.blob(copy.id), pieces.first())
        val uploads = a.sync("A").uploaded
        val sent = store.files.filterKeys { it in pieces }
        assertEquals(uploads, sent.size)
        assertEquals(pieces.toSet(), sent.keys)
        // The same pieces, and nothing else, as the keyless run leaves them.
        store.files.keys.retainAll(sent.keys)
        assertEquals(0, a.sync("A").uploaded)
        assertTrue(SyncNames.KEYS in store.files)
    }

    /** A phone that holds only Drive copies keeps every photo when another phone takes over, and can join again. */
    @Test
    fun aRevokedPhoneKeepsThePhotosItHoldsAsCopies() = withCopyOnly { a, b, item, _ ->
        a.sync("A")
        a.removeSyncDevice(store, b.manifest.sync!!.deviceId, 0, now)
        assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(store, device("B"), now))
        assertNull(b.activeSync)
        assertEquals(0, b.sweepOrphans(), "the copy is still named")
        b.setCaption(item.id, "mine")
        assertNull(b.manifest.sync!!.pending, "nothing is kept to send")
        assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single()))
        assertIs<VaultSyncOutcome.NotAttached>(b.syncWithSet(store, device("B"), now))

        b.attachToSet(store, setId, now)
        b.sync("B")
        a.sync("A")
        assertEquals("mine", a.manifest.items.single().caption, "joined again, its later edit counts")
        assertContentEquals(copyBytes, TestVaultsV2.readAll(b, b.manifest.items.single()))
    }

    /** The first snapshot is the only record of what a phone held before: one failed read must not skip it. */
    @Test
    fun aFailedReadOfTheFirstSnapshotIsTriedAgain() {
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            val old = a.add()
            a.attachToSet(store, setId, now)
            a.sync("A")
            a.setCaption(old.id, "beach")
            a.sync("A")
            store.failRead = SyncNames.snap(a.manifest.sync!!.deviceId)
            assertFailsWith<DestinationException> { join(MemoryFileSystem()) }
            assertNull(store.failRead, "the snapshot was asked for")
            join(MemoryFileSystem()).use { b -> assertEquals("beach", b.manifest.items.single().caption) }
        }
    }

    @Test
    fun aRunThatStopsDuringTheFirstSyncLeavesOnePhoneInTheSet() {
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            a.add()
            repeat(3) { stopAt ->
                a.attachToSet(store, setId, now)
                var writes = 0
                store.during = { if (it == "write" && writes++ == stopAt) throw IllegalStateException("offline") }
                assertFailsWith<IllegalStateException> { a.syncWithSet(store, device("A"), now) }
                ms += 1000
            }
            store.during = {}
            assertEquals(1, a.sync("A").devices.size)
            join(MemoryFileSystem()).use { b -> assertEquals(1, b.manifest.items.size) }
        }
    }

    @Test
    fun aSetNeverHasKeysBeforeAPhoneToReadFrom() {
        attached(MemoryFileSystem()).use { a ->
            a.add()
            store.during = { assertTrue(SyncNames.KEYS !in store.files || store.files.keys.any { it.endsWith("/snap") }) }
            a.sync("A")
            store.during = {}
            assertTrue(SyncNames.KEYS in store.files)
        }
    }

    @Test
    fun aRepairUsesTheCopyWhenTheOriginalIsDamaged() {
        val fs = MemoryFileSystem()
        val a = attached(fs)
        val item = a.add()
        assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
        assertEquals(1, a.makeDriveCopies(maker, now))
        a.lock()
        val path = "vault/files/${SyncNames.blob(item.id)}"
        fs.overwriteDurably(path, com.cairnlabs.core.format.v2.ContainerV2.OFFSET_KEY_REGION.toLong(), ByteArray(com.cairnlabs.core.format.v2.ContainerV2.KEY_REGION_BYTES))
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.otherPin, TestVaultsV2.hardware, now = ms) }.vault.use { v ->
            assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.single()))
            assertFalse(fs.exists(path))
            v.exportBackup(MemorySink(), createdAt = 1)
        }
    }

    /** The app closed right after the mark: the next unlock finishes stopping, and does not join again by itself. */
    @Test
    fun aRevokedPhoneNeverJoinsAgainByItself() = withCopyOnly { a, b, _, _ ->
        val noBackup = MemoryFileSystem()
        val states = AutoBackupStateStore(noBackup).apply { update { it.copy(drive = DriveDestinationState("a@b.c")) } }
        val sets = BackupSets(BackupSetStore(noBackup), now, VaultCrypto::randomBytes).apply { startSet(b) }
        a.sync("A")
        a.removeSyncDevice(store, b.manifest.sync!!.deviceId, 0, now)
        b.syncWithSet(store, device("B"), now)
        val seen = mutableListOf<DriveSyncView>()
        assertNull(DeviceSync(sets, states, { _, _, _ -> store }, { device("B") }, now, onView = { _, v -> seen += v }).run(b))
        assertTrue(seen.single().revoked)
        assertNull(states.read().drive)
        assertNull(b.activeSync)
    }

    @Test
    fun theFolderBackupAndTheV1HeadNameTheFilesThatAreThere() = withCopyOnly { a, b, _, fsB ->
        val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), now, VaultCrypto::randomBytes).startSet(b)
        for (piece in bundle.pieces) {
            val path = listOf("vault/files/", "vault/thumbs/").map { it + piece.name }.single { fsB.exists(it) }
            assertEquals(piece.size, fsB.size(path))
        }
        // A, the only writer of the head so far, holds the original; Drive holds the copy.
        val keeper = if (a.manifest.sync!!.deviceId.toHex() < b.manifest.sync!!.deviceId.toHex()) a else b
        keeper.sync("keeper")
        TestVaultsV2.phrase().use { p ->
            OpenedBackupSet.open(MemorySource(store.files.getValue(SyncNames.HEAD)), p).use { head ->
                assertTrue(head.manifest.items.all { SyncNames.blob(it.id) in store.files })
            }
        }
    }

    @Test
    fun aPhotoDeletedForGoodLeavesDriveOnceEveryPhoneSawIt() {
        attached(MemoryFileSystem()).use { a ->
            val ids = (1..6).map { a.add("IMG_$it.jpg", "image/jpeg").id }
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                a.sync("A")
                a.deleteForGood(ids[0])
                a.sync("A")
                assertTrue(SyncNames.blob(ids[0]) in store.files, "B has not seen the delete yet")
                b.sync("B")
                assertEquals(5, b.manifest.items.size)
                a.sync("A")
                assertFalse(SyncNames.blob(ids[0]) in store.files, "Drive's space is given back")
                assertTrue(ids.drop(1).all { SyncNames.blob(it) in store.files })
                assertTrue(a.manifest.sync!!.removals.isEmpty())
            }
        }
    }
}
