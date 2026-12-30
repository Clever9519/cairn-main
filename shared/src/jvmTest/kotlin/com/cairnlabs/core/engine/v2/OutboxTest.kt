package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveTurn
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.sealWhileOpen
import com.cairnlabs.core.backup.drive.DriveClient
import com.cairnlabs.core.backup.drive.DriveHttp
import com.cairnlabs.core.backup.drive.DriveSyncStore
import com.cairnlabs.core.backup.drive.DriveTokens
import com.cairnlabs.core.backup.drive.FakeDrive
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P35.21 to P35.23: what a vault had still to tell its Drive set when it locked goes up without keys, and nothing is lost or doubled. */
class OutboxTest {

    private class Drive : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        val writes = mutableListOf<String>()

        /** Runs before each call with what it is; may throw. */
        var before: (call: String, name: String) -> Unit = { _, _ -> }

        /** The write of this name lands, but its answer is lost. */
        var loseAnswerTo: String? = null

        override fun list(): Map<String, Long> { before("list", ""); return files.mapValues { it.value.size.toLong() } }
        override fun isThere(name: String): Boolean { before("isThere", name); return name in files }
        override fun read(name: String): ByteArray { before("read", name); return files.getValue(name).copyOf() }
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        override fun write(name: String, bytes: ByteArray) {
            before("write", name)
            writes += name
            files[name] = bytes.copyOf()
            if (name == loseAnswerTo) { loseAnswerTo = null; throw DestinationException(Problem.UNREACHABLE) }
        }
        override fun upload(name: String, source: RandomAccessSource) {
            before("upload", name)
            writes += name
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) { before("delete", name); files.remove(name) }
    }

    private val drive = Drive()
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val copyBytes = TestVaultsV2.content(700, seed = 8)

    /** Runs while a photo's copy is made; answers its bytes. */
    private var making: (ItemV2) -> ByteArray = { copyBytes.copyOf() }
    private val maker = PhotoJpegMaker { _, item, _, _, _ -> EditedPhoto(making(item), null, 2048, 1536) }
    private var store: SyncStore = drive
    private var seeds = 10

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** A phone as the app wires it: unlock, sync, lock, and the background job between. */
    private inner class Phone(val name: String, val fs: MemoryFileSystem = MemoryFileSystem(), opened: UnlockedVaultV2 = TestVaultsV2.create(fs)) {
        val noBackup = MemoryFileSystem()
        val bundles = BackupSetStore(noBackup)
        var sets = BackupSets(bundles, now, VaultCrypto::randomBytes)
        val states = AutoBackupStateStore(noBackup).apply { update { it.copy(drive = DriveDestinationState("a@b.c")) } }
        var vault = opened
        var sync = DeviceSync(sets, states, { _, _, _ -> store }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, copies = maker)
        val me get() = vault.manifest.sync!!.deviceId
        val outbox get() = bundles.readOutbox()

        init {
            vault.syncClock = now
            if (vault.activeSync == null) sets.startSet(vault) else { sets.afterUnlock(vault); sets.holdJoinedSet(vault, states) }
        }

        fun sync() { ms += 1000; assertIs<VaultSyncOutcome.Synced>(sync.run(vault)) }

        /** As `App.beforeLock`. Answers whether a run is queued for the outbox. */
        fun lock(): Boolean {
            ms += 1000
            val task = sets.sealAtLock(vault)
            val box = sets.outboxAtLock(vault)
            vault.lock()
            task?.invoke()
            val waiting = box?.invoke() ?: false
            sets.locked(vault)
            return waiting
        }

        fun unlock() {
            ms += 1000
            vault = TestVaultsV2.open(fs)
            vault.syncClock = now
            sets.afterUnlock(vault)
        }

        val progress = mutableListOf<Pair<Int, Int>>()

        /** As the host's `sealWhileOpen` on `vault-io`. Answers whether a job has to be there. */
        fun sealEarly(): Boolean = sealWhileOpen(sets, vault, states)

        /** The app is killed with the vault open: no lock ran, and nothing it had in memory is there. Its vault is opened again later by [unlock]. */
        fun kill() {
            vault.lock()
            sets = BackupSets(bundles, now, VaultCrypto::randomBytes)
            sync = DeviceSync(sets, states, { _, _, _ -> store }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, copies = maker)
        }

        fun job(open: () -> Boolean = { false }, stop: () -> Boolean = { false }): RunOutcome = BackupRun(
            DestinationKind.DRIVE, bundles, states, { s, _, _ -> if (s.drive == null) null else OnDrive },
            LocalPieces(fs)::open, openSet = { _, _, _ -> drive }, vaultIsOpen = open, now = now,
        ).run(stop) { done, total -> progress += done to total }

        fun add(mime: String = "image/jpeg", title: String = ""): ItemV2 {
            ms += 1000
            val item = vault.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, mime, createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(9_000, seed = seeds++)), TestVaultsV2.content(300),
            )
            if (title.isNotEmpty()) vault.setCaption(item.id, title)
            return item
        }

        fun ids() = vault.manifest.items.map { it.id }.toSet()
    }

    /** The copier's view of the same folder. */
    private val OnDrive = object : BackupDestination {
        override fun list(): Set<String> = drive.list().keys
        override fun put(name: String, piece: RandomAccessSource) = drive.upload(name, piece)
        override fun putHead(head: RandomAccessSource) = error("no head on a set that syncs")
        override fun delete(name: String) = error("a keyless run deletes nothing from a set that syncs")
    }

    private fun syncing(): Phone = Phone("A").apply { add(); sync() }

    private fun setId(p: Phone) = p.vault.activeSync!!.setId

    private fun join(p: Phone, name: String = "B"): Phone {
        val fs = MemoryFileSystem()
        ms += 1000
        val vault = TestVaultsV2.phrase().use { words ->
            assertNotNull(JoinSource.fromKeys(drive, setId(p), words)).use { source ->
                VaultStoreV2(fs).joinFromSet(
                    drive, source, words, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS,
                    SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                ).first
            }
        }
        return Phone(name, fs, vault)
    }

    private fun logsOf(p: Phone) = drive.files.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Log)?.takeIf { l -> l.device == p.me }?.n }.sorted()

    // ---- What it is for ---------------------------------------------------------------------

    @Test
    fun aPhotoTakenBeforeTheLockIsOnDriveAndOnAnyOtherPhone() {
        val a = syncing()
        val b = join(a)
        a.sync()
        val photo = a.add(title = "beach")
        val record = SyncNames.log(a.me, a.vault.manifest.sync!!.nextN)
        val sentBefore = a.states.read().drive!!.lastSuccessAt
        assertTrue(a.lock())
        drive.writes.clear()
        ms += 120_000
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(listOf(0 to 1, 1 to 1), a.progress, "shown from the start, in items")
        assertEquals(listOf(SyncNames.blob(photo.id), SyncNames.thumb(photo.thumbId), record), drive.writes, "the record goes last, and nothing else")
        val state = a.states.read().drive!!
        assertTrue(state.lastSuccessAt > sentBefore && state.lastSuccessAt == ms)
        assertEquals(2, state.itemsThere)
        assertNull(state.lastProblem)

        // With A still locked, the phone beside it and a new one both get the photo.
        b.sync()
        assertEquals("beach", b.vault.manifest.items.single { it.id == photo.id }.caption)
        val c = join(b, "C")
        assertEquals(2, c.ids().size)
        assertContentEquals(TestVaultsV2.readAll(b.vault, b.vault.manifest.items.last()), TestVaultsV2.readAll(c.vault, c.vault.manifest.items.single { it.id == b.vault.manifest.items.last().id }))

        // A again: its next sync lets go of what went up, and writes it no second time.
        drive.writes.clear()
        a.progress.clear()
        assertEquals(RunOutcome.HELD, a.job(), "sent once")
        assertTrue(a.progress.isEmpty(), "nothing to send shows nothing")
        assertTrue(drive.writes.isEmpty())
        a.unlock()
        a.sync()
        assertNull(a.vault.manifest.sync!!.pending)
        assertEquals(0, drive.writes.count { it == record || it.endsWith(".blob") })
        assertNull(a.outbox, "settled")
        assertEquals(2, a.ids().size)
    }

    @Test
    fun editsAlbumsAndDeletesGoToo() {
        val a = syncing()
        val keep = List(6) { a.add() }
        a.sync()
        val b = join(a)
        a.sync()
        val album = a.vault.createAlbum("Trip", ms)
        a.vault.addToAlbum(album.id, keep.take(2).map { it.id })
        a.vault.setCaption(keep[0].id, "one")
        a.vault.setMarks(keep[1].id, listOf(5L))
        a.vault.deleteForGood(keep[5].id)
        assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(SyncNames.blob(keep[5].id) in drive.files, "the job deletes nothing")
        b.sync()
        assertFalse(keep[5].id in b.ids())
        assertEquals("one", b.vault.manifest.items.single { it.id == keep[0].id }.caption)
        assertEquals(2, b.vault.manifest.items.count { it.albumIds == listOf(album.id) })
        // The next syncs find every op in the record, and then free the deleted photo's pieces.
        val n = logsOf(a).last()
        a.unlock(); a.sync()
        assertNull(a.vault.manifest.sync!!.pending)
        assertEquals(n, logsOf(a).last(), "nothing was sent twice")
        assertFalse(SyncNames.blob(keep[5].id) in drive.files)
    }

    @Test
    fun nothingWaitingMakesNoOutbox() {
        val a = syncing()
        assertFalse(a.lock())
        assertNull(a.outbox)
        assertEquals(RunOutcome.HELD, a.job())
    }

    // ---- Nothing lost, nothing doubled ------------------------------------------------------

    @Test
    fun morePhotosBeforeTheNextSyncGoAsTheNextRecord() {
        val a = syncing()
        val b = join(a)
        a.sync()
        val first = a.add()
        a.lock(); assertEquals(RunOutcome.SENT, a.job())
        // Twice unlocked and locked with no sync between, as without Wi-Fi.
        a.unlock(); val second = a.add(); assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        a.unlock(); val third = a.add(); assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(3, logsOf(a).takeLast(3).zipWithNext().count { (x, y) -> y == x + 1 } + 1)
        b.sync()
        assertTrue(b.ids().containsAll(listOf(first.id, second.id, third.id)))
        val last = logsOf(a).last()
        a.unlock()
        assertTrue(a.vault.manifest.sync!!.nextN < last, "its index does not know yet")
        val fourth = a.add()
        a.sync()
        assertEquals(last + 1, logsOf(a).last())
        assertNull(a.vault.manifest.sync!!.pending)
        b.sync()
        assertEquals(a.ids(), b.ids())
        assertTrue(fourth.id in b.ids())
    }

    /**
     * §26.7: a phone was removed, and one number has no record, only this phone's snapshot. The same after Drive was off and on, with
     * more numbers skipped. What a lock leaves goes up all the same, and is read.
     */
    @Test
    fun aSnapshotStandsForTheRecordBefore() {
        for (removed in listOf(true, false)) {
            drive.files.clear()
            val a = syncing()
            val b = join(a)
            val c = join(a, "C")
            b.sync(); c.sync(); a.sync()
            if (removed) a.sync.removeDevice(a.vault, c.me, 0) else {
                a.vault.forgetWhatDriveHolds()
                a.sync()
            }
            val n = a.vault.manifest.sync!!.nextN
            assertFalse(SyncNames.log(a.me, n - 1) in drive.files)
            val photo = a.add(title = "beach")
            assertTrue(a.lock())
            assertEquals(RunOutcome.SENT, a.job(), "removed: $removed")
            assertTrue(SyncNames.log(a.me, n) in drive.files)
            b.sync()
            assertEquals("beach", b.vault.manifest.items.single { it.id == photo.id }.caption)
            assertEquals("beach", join(b, "D").vault.manifest.items.single { it.id == photo.id }.caption, "also for one that joins")
        }
    }

    /** A sync wrote a snapshot under the next number and stopped before its commit: a record under it too would be read by nobody. */
    @Test
    fun aSnapshotOfTheSameNumberMakesTheRecordWait() {
        val a = syncing()
        val b = join(a)
        repeat(2) { a.add(); a.sync() }
        val photo = a.add()
        val n = a.vault.manifest.sync!!.nextN
        for ((upTo, end) in listOf(n - 2 to RunOutcome.HELD, n to RunOutcome.HELD, n - 1 to RunOutcome.SENT)) {
            val v = a.vault
            drive.files.keys.removeAll { SyncNames.parse(it).let { l -> l is SyncNames.Log && l.device == v.manifest.sync!!.deviceId } }
            val before = v.manifest.let { m -> m.copy(items = m.items.filter { it.id != photo.id }) }
            drive.files[SyncNames.snap(a.me)] = DeviceRecordV1.sealSnapshot(before, before.sync!!.meta, v.keys.syncKey, v.vaultId, v.area, a.me, upTo, VaultCrypto::randomBytes)
            a.lock()
            assertEquals(end, a.job(), "$upTo of $n")
            a.unlock()
            if (end == RunOutcome.SENT) break
        }
        b.sync()
        assertTrue(photo.id in b.ids())
    }

    /** The record of an earlier lock went up, but the phone never heard: the number is used, with fewer changes in it. */
    @Test
    fun aRecordIsNeverReplaced() {
        val a = syncing()
        val b = join(a)
        a.sync()
        val first = a.add()
        val name = SyncNames.log(a.me, a.vault.manifest.sync!!.nextN)
        a.lock()
        drive.loseAnswerTo = name
        assertEquals(RunOutcome.UNREACHED, a.job(), "tried again soon")
        assertEquals(Problem.UNREACHABLE, a.states.read().drive!!.lastProblem)
        val there = drive.files.getValue(name)
        a.unlock()
        val second = a.add()
        assertTrue(a.lock())
        assertEquals(RunOutcome.HELD, a.job())
        assertContentEquals(there, drive.files.getValue(name))
        // The sync sends the rest, once.
        a.unlock(); a.sync()
        assertNull(a.vault.manifest.sync!!.pending)
        b.sync()
        assertTrue(b.ids().containsAll(listOf(first.id, second.id)))
        assertEquals(a.ids(), b.ids())
    }

    @Test
    fun aLostAnswerIsFoundByTheNextTry() {
        val a = syncing()
        a.add()
        a.lock()
        drive.loseAnswerTo = SyncNames.log(a.outbox!!.deviceId, a.outbox!!.n)
        assertEquals(RunOutcome.UNREACHED, a.job())
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(a.outbox!!.sent)
        assertNull(a.states.read().drive!!.lastProblem)
    }

    @Test
    fun aJobCutShortAnywhereLosesNothing() {
        // Stopped before each call it makes, one after the other; then a sync, or the job again.
        for (again in listOf("job", "sync")) {
            var at = 0
            while (true) {
                drive.files.clear()
                val a = syncing()
                val b = join(a)
                a.sync()
                val photos = List(2) { a.add() }
                a.lock()
                var calls = 0
                drive.before = { _, _ -> if (calls++ == at) throw DestinationException(Problem.UNREACHABLE) }
                val end = a.job()
                drive.before = { _, _ -> }
                if (end == RunOutcome.SENT) break
                assertEquals(RunOutcome.UNREACHED, end)
                if (again == "job") assertEquals(RunOutcome.SENT, a.job(), "call $at")
                a.unlock()
                a.sync()
                b.sync()
                assertTrue(b.ids().containsAll(photos.map { it.id }), "$again after call $at")
                assertEquals(a.ids(), b.ids())
                assertNull(a.vault.manifest.sync!!.pending)
                assertEquals(0, a.sync.run(a.vault).let { assertIs<VaultSyncOutcome.Synced>(it).uploaded })
                at++
            }
            assertTrue(at > 5, "$at")
        }
    }

    /** A sync that wrote its record but was cut short before it was committed used the number. */
    @Test
    fun aSyncCutShortBeforeItsCommitIsNotOverwritten() {
        val a = syncing()
        a.add()
        val name = SyncNames.log(a.me, a.vault.manifest.sync!!.nextN)
        drive.loseAnswerTo = name
        assertNull(a.sync.run(a.vault))
        val there = drive.files.getValue(name)
        a.add()
        assertTrue(a.lock())
        assertEquals(RunOutcome.HELD, a.job())
        assertContentEquals(there, drive.files.getValue(name))
        a.unlock(); a.sync()
        assertEquals(a.ids(), join(a).ids())
    }

    @Test
    fun aPhotoDeletedWhileItWaitsHoldsTheRecordBack() {
        val a = syncing()
        val gone = a.add()
        a.lock()
        a.unlock()
        a.vault.deleteForGood(gone.id)
        val before = logsOf(a)
        assertEquals(RunOutcome.HELD, a.job())
        assertEquals(before, logsOf(a))
        // The next lock's record says both, and needs no file of it.
        assertTrue(a.lock())
        assertTrue(a.outbox!!.pieces.isEmpty())
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(1, join(a).ids().size)
    }

    @Test
    fun aLockWithNothingNewKeepsTheSameRecord() {
        val a = syncing()
        a.add()
        a.lock()
        val box = a.outbox!!
        a.unlock()
        assertTrue(a.lock(), "still to be sent")
        assertTrue(a.outbox!!.isSameAs(box))
        assertEquals(RunOutcome.SENT, a.job())
        a.unlock()
        assertFalse(a.lock(), "sent")
        assertTrue(a.outbox!!.sent)
    }

    /** A lock between a sync's last commit and its tidying up: the newer outbox stays. */
    @Test
    fun aSyncDoesNotThrowAwayANewerOutbox() {
        val a = syncing()
        a.add()
        a.lock()
        val box = a.outbox!!
        a.bundles.settleOutbox(box.committedN, oldApp = false)
        assertNotNull(a.outbox)
        a.bundles.settleOutbox(box.committedN + 1, oldApp = false)
        assertNull(a.outbox)
    }

    /** The job sent the record while the vault was open: what the lock sealed under the same number is dropped. */
    @Test
    fun aRecordSentWhileTheVaultWasOpenIsKept() {
        val a = syncing()
        a.add()
        a.lock()
        a.unlock()
        assertEquals(RunOutcome.SENT, a.job())
        val sent = a.outbox!!
        a.add()
        assertFalse(a.lock())
        assertTrue(a.outbox!!.isSameAs(sent) && a.outbox!!.sent)
        a.unlock()
        assertTrue(a.lock(), "the next lock knows")
        assertEquals(sent.n + 1, a.outbox!!.n)
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(3, join(a).ids().size)
    }

    // ---- Who may send, and when -------------------------------------------------------------

    @Test
    fun aPhoneAnotherOneTookOverSendsNothing() {
        val a = syncing()
        a.add()
        a.lock()
        val me = a.outbox!!.deviceId
        val mark = { drive.files[SyncNames.revoked(me)] = ByteArray(21) }
        // Between two files, which a listing at the start would not show.
        drive.writes.clear()
        drive.before = { call, _ -> if (call == "upload") mark() }
        assertEquals(RunOutcome.HELD, a.job())
        assertEquals(1, drive.writes.size)
        drive.before = { _, _ -> }
        assertEquals(RunOutcome.HELD, a.job())
        assertEquals(1, drive.writes.size)
        assertFalse(SyncNames.log(me, a.outbox!!.n) in drive.files)
    }

    @Test
    fun aSetWithoutThisPhoneIsLeftToTheSync() {
        // Another Google account, or a set deleted on Drive: no `keys`, so the copier's rules count. With them but no place of ours: nothing.
        val a = syncing()
        a.add()
        a.lock()
        val box = a.outbox!!
        for (name in listOf(SyncNames.info(box.deviceId), SyncNames.snap(box.deviceId))) {
            val kept = drive.files.remove(name)!!
            drive.writes.clear()
            assertEquals(RunOutcome.HELD, a.job())
            assertTrue(drive.writes.isEmpty())
            drive.files[name] = kept
        }
        assertEquals(RunOutcome.SENT, a.job())
    }

    @Test
    fun aGapInThisPhonesRecordsWaitsForTheSync() {
        val a = syncing()
        a.add(); a.sync()
        val b = join(a)
        a.add()
        a.lock()
        val box = a.outbox!!
        assertNotNull(drive.files.remove(SyncNames.log(box.deviceId, box.n - 1)))
        assertEquals(RunOutcome.HELD, a.job())
        assertFalse(SyncNames.log(box.deviceId, box.n) in drive.files)
        a.unlock(); a.sync(); b.sync()
        assertEquals(a.ids(), b.ids())
    }

    @Test
    fun noOutboxWhileAnOlderAppWritesToTheSet() {
        val a = syncing()
        a.sets.synced(a.vault, oldApp = true)
        a.add()
        assertFalse(a.lock())
        assertNull(a.outbox)
        // Also one that was there before, and after the app was closed: the mark is on the phone.
        a.unlock()
        a.sets.synced(a.vault, oldApp = false)
        assertTrue(a.lock())
        a.unlock()
        a.sets.synced(a.vault, oldApp = true)
        assertNull(a.outbox)
    }

    @Test
    fun aForgetTakesTheOutboxWithIt() {
        val a = syncing()
        a.add()
        a.lock()
        val box = a.outbox!!
        drive.before = { call, _ -> if (call == "upload") a.sets.forget() } // a duress unlock while the job runs
        drive.writes.clear()
        a.job()
        drive.before = { _, _ -> }
        assertFalse(drive.files.containsKey(SyncNames.log(box.deviceId, box.n)), "no record after it")
        assertFalse(a.noBackup.isDirectory("backupset"), "and nothing comes back")
        a.bundles.markSent(box)
        assertFalse(a.bundles.keepOutbox(box), "nor from a lock whose task ran late")
        assertFalse(a.noBackup.isDirectory("backupset"))

        // The bundle alone, as when a decoy's set is let go of.
        val b = syncing()
        b.add(); b.lock()
        b.bundles.forgetBundle()
        assertNull(b.outbox)
    }

    @Test
    fun aDecoyMakesNoneAndLeavesTheOwnersAlone() {
        val a = syncing()
        TestVaultsV2.otherPhrase().use { p -> a.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        a.add()
        assertTrue(a.lock())
        val box = a.outbox!!
        val decoy = TestVaultsV2.open(a.fs, TestVaultsV2.otherPin)
        a.sets.afterUnlock(decoy)
        decoy.addItem(TestVaultsV2.photo(ms), TestVaultsV2.source(TestVaultsV2.content(500)), TestVaultsV2.content(300))
        assertNull(a.sets.outboxAtLock(decoy))
        assertNull(decoy.sealOutbox(null, VaultCrypto::randomBytes))
        decoy.lock()
        assertTrue(a.outbox!!.isSameAs(box))
        assertEquals(RunOutcome.SENT, a.job())
    }

    @Test
    fun aPhoneThatJoinedSendsToo() {
        val a = syncing()
        val b = join(a)
        b.sync()
        val photo = b.add()
        assertTrue(b.lock())
        assertEquals(RunOutcome.SENT, b.job())
        a.sync()
        assertTrue(photo.id in a.ids())
    }

    @Test
    fun aStopIsNoProblemAndOtherFailuresAre() {
        val a = syncing()
        a.add()
        a.lock()
        assertEquals(RunOutcome.STOPPED, a.job(stop = { true }))
        assertNull(a.states.read().drive!!.lastProblem)
        var stopped = false
        drive.before = { call, _ -> if (call == "upload") { stopped = true; throw DestinationException(Problem.UNREACHABLE) } }
        assertEquals(RunOutcome.STOPPED, a.job(stop = { stopped }))
        assertNull(a.states.read().drive!!.lastProblem, "the stop's doing")
        drive.before = { call, _ -> if (call == "upload") throw DestinationException(Problem.SIGNED_OUT) }
        assertEquals(RunOutcome.FAILED, a.job())
        assertEquals(Problem.SIGNED_OUT, a.states.read().drive!!.lastProblem)
        drive.before = { _, _ -> }
        assertEquals(RunOutcome.SENT, a.job())
        assertNull(a.states.read().drive!!.lastProblem)
    }

    // ---- Photo quality (P35.23) -------------------------------------------------------------

    @Test
    fun aPhotoWhoseCopyIsReadyGoesAsThatCopy() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        val photos = List(3) { a.add("image/heic") }
        var asked = 0
        assertEquals(3, a.sync.prepareCopies(a.vault) { asked++; true })
        assertEquals(3, asked, "asked before each")
        assertEquals(0, a.sync.prepareCopies(a.vault) { true })
        assertTrue(a.lock())
        assertTrue(a.outbox!!.all)
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(photos.none { SyncNames.blob(it.id) in drive.files }, "no original")
        val b = join(a)
        assertContentEquals(copyBytes, TestVaultsV2.readAll(b.vault, b.vault.manifest.items.single { it.id == photos[0].id }))
    }

    @Test
    fun aPhotoWithoutItsCopyWaitsAndWhatCameBeforeItGoes() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        val ready = a.add("image/heic")
        a.sync.prepareCopies(a.vault) { true }
        val late = a.add("image/heic")
        a.vault.setCaption(ready.id, "after it")
        val success = a.states.read().drive!!.lastSuccessAt
        assertTrue(a.lock())
        assertFalse(a.outbox!!.all)
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(success, a.states.read().drive!!.lastSuccessAt, "not everything is there")
        assertFalse(SyncNames.blob(late.id) in drive.files, "its original is not sent instead")
        assertEquals(2, join(a).ids().size)
        a.unlock()
        a.sync()
        val b = join(a, "C")
        assertEquals(a.ids(), b.ids())
        assertEquals("after it", b.vault.manifest.items.single { it.id == ready.id }.caption)
    }

    /** Review 1: a record must not name a file that is gone: a photo deleted, or given another thumbnail, after the cut. */
    @Test
    fun aRecordIsNotCutInTheMiddleOfAnItemsStory() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        val early = a.add("image/gif") // no copy is made of it
        val gone = a.add("image/gif")
        a.add("image/heic") // not ready
        a.vault.deleteForGood(gone.id)
        assertTrue(a.lock())
        assertEquals(3, a.outbox!!.ops, "with its delete, or not at all")
        assertEquals(listOf(SyncNames.blob(early.id), SyncNames.thumb(early.thumbId)), a.outbox!!.pieces)
        assertEquals(RunOutcome.SENT, a.job())
        val b = join(a)
        assertFalse(gone.id in b.ids())
        a.unlock(); a.sync(); b.sync()
        assertEquals(a.ids(), b.ids())

        // The thumbnail: the same, for an item put before the photo that waits.
        val edited = a.add("image/gif")
        a.add("image/heic")
        val item = a.vault.manifest.items.single { it.id == edited.id }
        a.vault.setThumbnail(item.id, TestVaultsV2.content(301))
        assertTrue(a.lock())
        assertEquals(2, a.outbox!!.ops)
        val thumb = TestVaultsV2.open(a.fs).use { v -> v.manifest.items.single { it.id == edited.id }.thumbId }
        assertTrue(SyncNames.thumb(thumb) in a.outbox!!.pieces, "the thumbnail of now")
    }

    /** P36.18: of photos added together the ones whose copies are made go at the lock; the others wait for the next unlock. */
    @Test
    fun aHalfPreparedBatchGoesAsFarAsItIsReady() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        repeat(4) { a.add("image/heic") }
        assertEquals(2, a.sync.prepareCopies(a.vault, limit = 2) { true })
        assertTrue(a.lock())
        assertFalse(a.outbox!!.all)
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(3, join(a).ids().size)
        a.unlock()
        assertEquals(2, a.sync.prepareCopies(a.vault) { true }, "an earlier session's too")
        assertTrue(a.lock())
        assertTrue(a.outbox!!.all)
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(5, join(a).ids().size)
    }

    /** Review 3: a photo whose copy was tried and not kept goes as it is, also after an unlock that has not tried again. */
    @Test
    fun whatWasReadyAtOneLockIsReadyAtTheNext() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        val photo = a.add("image/heic")
        a.vault.driveCopySkipped.add(photo.id, PhotoQuality.SAVER)
        assertTrue(a.lock())
        val box = a.outbox!!
        a.unlock()
        assertTrue(a.lock())
        assertTrue(a.outbox!!.isSameAs(box))
        a.unlock()
        a.vault.setCaption(photo.id, "more")
        assertTrue(a.lock())
        assertEquals(box.ops, a.outbox!!.ops.coerceAtMost(box.ops))
        assertEquals(RunOutcome.SENT, a.job())
        assertTrue(SyncNames.blob(photo.id) in drive.files)
    }

    @Test
    fun onlyPhotosNoSyncHasSentAreMadeReady() {
        val a = syncing()
        a.add("image/heic")
        a.sync()
        assertEquals(0, a.sync.prepareCopies(a.vault) { true }, "nothing to do at Original")
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val new = a.add("image/heic")
        assertEquals(0, a.sync.prepareCopies(a.vault) { false })
        assertEquals(1, a.sync.prepareCopies(a.vault) { true })
        assertNotNull(a.vault.manifest.sync!!.meta.item(new.id)?.driveCopy)
        a.add("image/heic")
        a.states.update { it.copy(drive = null) }
        assertEquals(0, a.sync.prepareCopies(a.vault) { true }, "Drive is off")
    }

    @Test
    fun theWordOfAChangeIsPassedOnOnlyForThisPhonesOwn() {
        val a = syncing()
        var told = 0
        a.vault.onChangeToSend = { told++ }
        a.add()
        assertEquals(1, told)
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync.prepareCopies(a.vault) { true }
        a.sync()
        assertEquals(1, told, "not for a copy or a sync: it would never end")
    }

    // ---- Sealed while the vault is open (P35.26) --------------------------------------------

    @Test
    fun anAppKilledWithTheVaultOpenLeavesWhatItHadSealed() {
        val a = syncing()
        val b = join(a)
        a.sync()
        assertFalse(a.sealEarly(), "nothing waits")
        val photo = a.add()
        assertTrue(a.sealEarly())
        val box = a.outbox!!
        assertTrue(a.sealEarly(), "still waits")
        assertTrue(a.outbox!!.isSameAs(box), "nothing new: the same record")
        a.kill()
        assertFalse(a.sets.isOpen, "a new process has no vault open")
        assertEquals(RunOutcome.SENT, a.job({ a.sets.isOpen }))
        b.sync()
        assertTrue(photo.id in b.ids())
        val n = logsOf(a).last()
        a.unlock(); a.sync()
        assertEquals(n, logsOf(a).last(), "nothing goes twice")
        assertNull(a.vault.manifest.sync!!.pending)
        assertNull(a.outbox)
        assertEquals(a.ids(), b.ids())
    }

    @Test
    fun theLocksOwnSealReplacesTheEarlyOne() {
        val a = syncing()
        val first = a.add()
        assertTrue(a.sealEarly())
        val early = a.outbox!!
        val second = a.add()
        assertTrue(a.sealEarly())
        val third = a.add()
        assertTrue(a.lock())
        assertFalse(a.sets.isOpen)
        assertEquals(early.n, a.outbox!!.n, "one record, with everything")
        assertTrue(a.outbox!!.ops > early.ops)
        assertEquals(RunOutcome.SENT, a.job({ a.sets.isOpen }))
        assertEquals(1, logsOf(a).count { it >= early.n })
        assertTrue(join(a).ids().containsAll(listOf(first.id, second.id, third.id)))
        // Sent meanwhile: the next early one takes the next number, and the lock after it the same.
        a.unlock()
        a.add()
        assertTrue(a.sealEarly())
        assertEquals(early.n + 1, a.outbox!!.n)
        a.add()
        assertTrue(a.lock())
        assertEquals(early.n + 1, a.outbox!!.n)
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(a.run { unlock(); ids() }, join(a, "C").ids())
    }

    @Test
    fun aJobSendsNothingWhileTheVaultIsOpen() {
        val a = syncing()
        a.add()
        assertTrue(a.sealEarly())
        val problem = a.states.read()
        drive.writes.clear()
        var calls = 0
        drive.before = { _, _ -> calls++ }
        repeat(8) { assertEquals(RunOutcome.VAULT_OPEN, a.job({ a.sets.isOpen })) }
        // Also when the sync has the turn, as right after the unlock.
        DriveTurn.forSync { assertEquals(RunOutcome.VAULT_OPEN, a.job({ a.sets.isOpen })) }
        assertEquals(0, calls, "no request")
        assertEquals(problem, a.states.read(), "and no problem shown")
        drive.before = { _, _ -> assertTrue(DriveTurn.running) }
        assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job({ a.sets.isOpen }))
        drive.before = { _, _ -> }
        assertFalse(DriveTurn.running)
        // With nothing to send, an open vault changes nothing.
        a.unlock()
        assertTrue(a.sets.isOpen)
        assertEquals(RunOutcome.HELD, a.job({ a.sets.isOpen }))
    }

    /** The vault is opened before any one request of the run: at most that request still goes, and the sync makes it whole. */
    @Test
    fun anUnlockRacingTheSendNeverMakesTwoRecordsOfOneNumber() {
        var at = 0
        var cut = 0
        while (true) {
            drive.files.clear()
            val a = syncing()
            val b = join(a)
            a.sync()
            repeat(2) { a.add() }
            a.lock()
            val name = SyncNames.log(a.outbox!!.deviceId, a.outbox!!.n)
            drive.writes.clear()
            var calls = 0
            var after = 0
            drive.before = { _, _ ->
                if (a.sets.isOpen) after++
                if (calls++ == at) a.unlock()
            }
            val end = a.job({ a.sets.isOpen })
            drive.before = { _, _ -> }
            assertEquals(0, after, "request $at: none after the unlock")
            if (end == RunOutcome.SENT && calls <= at) break
            if (end != RunOutcome.SENT) { assertEquals(RunOutcome.VAULT_OPEN, end, "request $at"); cut++ }
            val there = drive.files[name]
            val third = a.add()
            a.sync()
            there?.let { assertContentEquals(it, drive.files.getValue(name)) }
            assertEquals(1, drive.writes.count { it == name }, "request $at")
            assertNull(a.vault.manifest.sync!!.pending)
            b.sync()
            assertEquals(a.ids(), b.ids(), "request $at")
            assertTrue(third.id in b.ids())
            at++
        }
        assertTrue(cut > 3, "$cut")
    }

    @Test
    fun aLockDuringAnEarlySealWins() {
        val a = syncing()
        a.add()
        // The vault locks after the early record was made and before it is written.
        val early = assertNotNull(a.sets.outboxWhileOpen(a.vault))
        a.add()
        assertTrue(a.lock())
        val box = a.outbox!!
        assertFalse(early(), "nothing for a locked vault")
        assertTrue(a.outbox!!.isSameAs(box))
        assertNull(a.sets.outboxWhileOpen(a.vault))

        // Written between the lock's seal and the lock's own task: the lock's is the last word.
        a.unlock()
        a.add()
        val second = assertNotNull(a.sets.outboxWhileOpen(a.vault))
        a.add()
        val task = a.sets.sealAtLock(a.vault)
        val locks = assertNotNull(a.sets.outboxAtLock(a.vault))
        assertTrue(second())
        val ops = a.outbox!!.ops
        a.vault.lock()
        task?.invoke()
        assertTrue(a.sets.isOpen, "until the lock's outbox is written")
        assertTrue(locks())
        a.sets.locked(a.vault)
        assertTrue(a.outbox!!.ops > ops)
        assertEquals(RunOutcome.SENT, a.job({ a.sets.isOpen }))
        assertEquals(5, join(a).ids().size)
    }

    /** The real thing: the seal on its thread, the lock on another, at any moment of it. */
    @Test
    fun aLockAtAnyMomentOfAnEarlySealKeepsEverything() {
        val io = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val a = syncing()
            repeat(25) { round ->
                a.add()
                io.execute { a.sealEarly() }
                if (round % 5 > 0) Thread.sleep(0, round * 30_000)
                val task = a.sets.sealAtLock(a.vault)
                val box = a.sets.outboxAtLock(a.vault)
                val locked = a.vault
                locked.lock()
                val waiting = io.submit<Boolean> { task?.invoke(); (box?.invoke() ?: false).also { a.sets.locked(locked) } }.get()
                assertTrue(waiting, "round $round")
                assertTrue(a.outbox!!.all)
                if (round % 3 == 0) assertEquals(RunOutcome.SENT, a.job({ a.sets.isOpen }), "round $round")
                a.unlock()
            }
            a.sync()
            assertEquals(a.ids(), join(a).ids())
        } finally {
            io.shutdownNow()
        }
    }

    @Test
    fun aSyncThatCommitsDuringAnEarlySealSettlesIt() {
        val a = syncing()
        a.add()
        val early = assertNotNull(a.sets.outboxWhileOpen(a.vault))
        a.sync()
        assertFalse(early(), "its changes went up by the sync")
        assertNull(a.outbox)
        // And one sealed before the sync is let go of by it.
        a.add()
        assertTrue(a.sealEarly())
        a.sync()
        assertNull(a.outbox)
        assertFalse(a.lock())
    }

    @Test
    fun driveOffAForgetAndADuressUnlockTakeTheEarlyOutboxToo() {
        val a = syncing()
        a.add()
        assertTrue(a.sealEarly())
        // Drive off, with the folder still on: the set stays.
        val drive = a.states.read().drive
        a.states.update { it.copy(drive = null) }
        a.sets.forgetOutbox()
        assertNull(a.outbox)
        assertNotNull(a.bundles.read())
        assertFalse(a.sealEarly())
        assertNull(a.outbox)
        a.states.update { it.copy(drive = drive!!.copy(deleting = true)) }
        assertFalse(a.sealEarly(), "nor while its copy is being deleted")

        // An erase while one is being written: nothing comes back, and no vault counts as open.
        a.states.update { it.copy(drive = drive) }
        assertTrue(a.sealEarly())
        a.add()
        val early = assertNotNull(a.sets.outboxWhileOpen(a.vault))
        a.sets.forget()
        assertFalse(a.sets.isOpen)
        assertFalse(early())
        assertFalse(a.sealEarly())
        assertFalse(a.noBackup.isDirectory("backupset"))
    }

    @Test
    fun aDuressUnlockAndADecoySealNothingEarly() {
        val a = syncing()
        TestVaultsV2.otherPhrase().use { p -> a.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        a.add()
        assertTrue(a.sealEarly())
        val early = assertNotNull(a.sets.outboxWhileOpen(a.vault))
        a.vault.lock()
        val decoy = TestVaultsV2.open(a.fs, TestVaultsV2.otherPin)
        a.sets.afterUnlock(decoy)
        assertFalse(a.sets.isOpen, "a decoy does not hold the owner's upload back")
        assertFalse(sealWhileOpen(a.sets, decoy, a.states))
        assertFalse(early())
        // Its duress unlock forgets the set (BackupSets.afterUnlock does so before anything else).
        a.sets.forget()
        assertFalse(sealWhileOpen(a.sets, decoy, a.states))
        assertNull(a.outbox)
        decoy.lock()
    }

    // ---- Copies beside a sync (P35.26) ------------------------------------------------------

    @Test
    fun copiesAheadAndASyncNeverMakeOneTwiceAndALockDoesNotWait() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        val photos = List(12) { a.add("image/heic") }
        val made = java.util.concurrent.ConcurrentHashMap<ObjectId, Int>()
        val atOnce = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        making = { item ->
            made.merge(item.id, 1, Int::plus)
            most.accumulateAndGet(atOnce.incrementAndGet(), ::maxOf)
            Thread.sleep(5)
            atOnce.decrementAndGet()
            copyBytes.copyOf()
        }
        val ahead = Thread { while (a.sync.prepareCopies(a.vault) { true } > 0) Unit }
        ahead.start()
        a.sync()
        ahead.join()
        assertEquals(1, most.get(), "one at a time")
        assertEquals(photos.associate { it.id to 1 }, made.toMap())
        a.sync()
        assertTrue(photos.none { SyncNames.blob(it.id) in drive.files }, "no original")
        assertEquals(13, join(a).ids().size)

        // A lock while one is made and another thread waits for its turn.
        repeat(3) { a.add("image/heic") }
        val inside = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        making = { inside.countDown(); go.await(); copyBytes.copyOf() }
        val threads = listOf(
            Thread { runCatching { a.sync.prepareCopies(a.vault) { true } } },
            Thread { runCatching { a.vault.makeDriveCopies(maker, now) } },
        )
        threads.forEach { it.start() }
        inside.await()
        val lock = java.util.concurrent.FutureTask { a.lock() }
        Thread(lock).start()
        assertFalse(lock.get(20, java.util.concurrent.TimeUnit.SECONDS), "no copy was ready")
        go.countDown()
        threads.forEach { it.join() }
        a.unlock()
        assertEquals(16, a.ids().size)
    }

    /** P35.26: the slow unlock with nothing new: each photo whose copy is not smaller was decoded again at every one. */
    @Test
    fun aPhotoWhoseCopyIsNotSmallerIsTriedOnceInAProcess() {
        val a = syncing()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.sync()
        var made = 0
        making = { made++; ByteArray(20_000) }
        repeat(30) { a.add("image/heic") }
        a.sync()
        val first = made
        assertEquals(30, first)
        repeat(3) { a.lock(); a.unlock(); a.sync(); a.sync.prepareCopies(a.vault) { true } }
        assertEquals(first, made)
        // P36.18: they are on Drive as they are, so neither another level nor a new process asks again.
        a.vault.setDriveQuality(PhotoQuality.HIGH, ms)
        a.sync()
        a.kill(); a.unlock(); a.sync()
        assertEquals(first, made)
    }

    /** P35.28: the keyless job writes a record and no head, so the next sync writes it, though it finds nothing new to send. */
    @Test
    fun theSyncAfterAnOutboxWentWritesTheHead() {
        val a = syncing()
        drive.files[SyncNames.KEYS] = TestVaultsV2.oldKeys(a.vault, a.vault.manifest.sync!!.setId, ms)
        a.sync()
        drive.writes.clear()
        a.sync()
        assertTrue(drive.writes.isEmpty(), "nothing new: ${drive.writes}")
        val photo = a.add(title = "beach")
        assertTrue(a.lock())
        assertEquals(RunOutcome.SENT, a.job())
        assertFalse(SyncNames.HEAD in drive.writes)
        a.unlock(); a.sync()
        assertTrue(SyncNames.HEAD in drive.writes)
        TestVaultsV2.phrase().use { p ->
            com.cairnlabs.core.format.v2.OpenedBackupSet.open(com.cairnlabs.core.crypto.MemorySource(drive.files.getValue(SyncNames.HEAD)), p).use { head ->
                assertEquals("beach", head.manifest.items.single { it.id == photo.id }.caption)
            }
        }
        drive.writes.clear()
        a.sync()
        assertTrue(drive.writes.isEmpty(), "and once: ${drive.writes}")
    }

    /** P35.26: what an unlock asks of Drive when nothing changed, for the next one who looks at how long it takes. */
    @Test
    fun theRequestsOfASyncWithNothingNew() {
        val fake = FakeDrive()
        val client = DriveClient(
            DriveHttp(fake) { true },
            object : DriveTokens {
                override fun get() = "tok"
                override fun refresh(old: String) = "tok"
            },
            { }, { 0.5 },
        )
        var bytes = 0L
        fun count(photos: Int): List<String> {
            val a = Phone("A$photos")
            repeat(photos) { a.add() }
            // A store of its own for each sync, as the app makes one.
            store = DriveSyncStore(client, a.sets.setIdHex()!!, { null }, { }, { false })
            a.sync()
            a.lock(); a.unlock()
            store = DriveSyncStore(client, a.sets.setIdHex()!!, { null }, { }, { false })
            fake.sent.clear()
            a.sync()
            bytes = fake.sent.sumOf { it.bodySize.toLong() }
            return fake.sent.map { "${it.method} ${it.path.substringBefore("?").replace(Regex("/[A-Za-z0-9_-]*[0-9][A-Za-z0-9_-]*$"), "/id")}" }
        }
        val few = count(1)
        val sentFew = bytes
        val many = count(1_000)
        println("a sync with nothing new: ${few.size} requests and $sentFew bytes sent with 1 photo, ${many.size} and $bytes with 1,000; $few")
        assertEquals(few.filter { it.endsWith("/id") }, many.filter { it.endsWith("/id") }, "the same files read however many photos: only the two listings have more pages")
        assertTrue(many.size <= 12, "$many")
        assertTrue((few + many).all { it.startsWith("GET ") }, "P35.28: nothing is written, $few")
        assertEquals(listOf(0L, 0L), listOf(sentFew, bytes))
        assertTrue(few.size <= 8, "$few")
    }

    // ---- The file, and the time it takes ----------------------------------------------------

    @Test
    fun theFileReadsBackAndDamageReadsAsNone() {
        fun id(seed: Int) = ObjectId.of(ByteArray(16) { (it + seed).toByte() })
        val box = Outbox(id(1), id(2), 3, 5, 7, 9, all = true, items = 11, sent = false, pieces = listOf(SyncNames.blob(id(4)), SyncNames.thumb(id(5))), record = ByteArray(40) { it.toByte() })
        for (b in listOf(box, box.asSent())) {
            val read = assertNotNull(Outbox.decode(b.encode()))
            assertTrue(read.isSameAs(b))
            assertEquals(listOf<Any>(b.before, b.ops, b.all, b.items, b.sent, b.pieces), listOf<Any>(read.before, read.ops, read.all, read.items, read.sent, read.pieces))
        }
        val bytes = box.encode()
        for (i in bytes.indices) assertNull(Outbox.decode(bytes.copyOf().also { it[i] = (it[i] + 1).toByte() }))
        for (n in 0 until bytes.size) assertNull(Outbox.decode(bytes.copyOf(n)))
    }

    /** Rule 5: the seal runs on the main thread right before the lock. */
    @Test
    fun aLockWithManyChangesIsQuickAndBounded() {
        val a = syncing()
        val items = List(6_000) { i ->
            ItemV2(
                id = ObjectId.random(VaultCrypto::randomBytes), thumbId = ObjectId.random(VaultCrypto::randomBytes), mediaType = ItemV2.MEDIA_PHOTO,
                mimeType = "image/jpeg", plaintextSize = 100, createdAt = ms, addedAt = ms, originalName = "IMG_$i.jpg",
            )
        }
        a.vault.change { a.vault.commitIndex(a.vault.manifest.copy(generation = a.vault.manifest.generation + 1, items = a.vault.manifest.items + items)) }
        assertEquals(6_000, a.vault.manifest.sync!!.pending!!.ops.size)
        assertNotNull(a.vault.sealOutbox(null, VaultCrypto::randomBytes)) // warm
        val start = System.nanoTime()
        val box = assertNotNull(a.vault.sealOutbox(null, VaultCrypto::randomBytes))
        val took = (System.nanoTime() - start) / 1_000_000
        println("outbox of ${box.ops} changes: $took ms, ${box.record.size} bytes")
        assertEquals(OUTBOX_MAX_OPS, box.ops)
        assertFalse(box.all)
        assertTrue(took < 1_000, "$took ms")

        // Every photo put twice, each second time among later first ones: the worst order for finding where to end.
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val metas = items.map { ItemMeta(it.id, driveCopy = DriveCopy(it.thumbId, PhotoQuality.SAVER.level, 10, 10, 10)) }
        val ops = items.indices.flatMap { i ->
            listOfNotNull(SyncOp.putItem(items[i], 1L + 2 * i), if (i >= 1) SyncOp.putItem(items[i - 1], 2L + 2 * i, metas[i - 1]) else null)
        }
        a.vault.change {
            val sync = a.vault.manifest.sync!!
            a.vault.commitIndex(
                a.vault.manifest.copy(generation = a.vault.manifest.generation + 1, sync = sync.copy(meta = sync.meta.copy(items = metas), pending = SyncChange(ops))),
                recordSync = false,
            )
        }
        val again = System.nanoTime()
        a.vault.sealOutbox(null, VaultCrypto::randomBytes)
        val worst = (System.nanoTime() - again) / 1_000_000
        println("worst order of ${ops.size} changes: $worst ms")
        assertTrue(worst < 1_000, "$worst ms")
    }
}
