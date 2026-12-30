package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.FullSyncReason
import com.cairnlabs.core.backup.auto.LOOK_AGAIN_MS
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.Opening
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.WorkAnswer
import com.cairnlabs.core.backup.auto.cloudStanding
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.keepForDrive
import com.cairnlabs.core.backup.auto.lookIsDue
import com.cairnlabs.core.backup.auto.sealWhileOpen
import com.cairnlabs.core.backup.auto.workResultFor
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.LockedNotes
import com.cairnlabs.core.backup.set.LockedRemove
import com.cairnlabs.core.backup.set.LockedSnap
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ACCOUNT = "a@example.com"

/** docs/DESIGN_CLOUD_2.md, part B: the whole background job without keys, as the app wires it ([BackupRun]), between the locks and openings of whole phones on one set. */
class LockedFetchTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val drive = TestDrive()
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean = true) {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        lateinit var vault: UnlockedVaultV2
        lateinit var me: ObjectId
        val states = AutoBackupStateStore(noBackup)
        val bundles = BackupSetStore(noBackup)
        val lists = LockedLists(noBackup)
        val sets = BackupSets(bundles, clock = now, driveNow = { states.read().drive?.deleting == false }, accountNow = { states.read().drive?.account }, cloudItems = cloud)
        val views = mutableListOf<DriveSyncView>()
        val sync = DeviceSync(
            sets, states, { _, _, _ -> drive }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, onView = { _, view -> views += view }, lists = lists, cloudItems = cloud,
        )

        init { phones += this }

        fun first(vararg photos: Int): Phone {
            vault = TestVaultsV2.create(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
            for (size in photos) add(size)
            states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
            sets.startSet(vault)
            full()
            return this
        }

        fun joins(): Phone {
            ms += 1000
            vault = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                    VaultStoreV2(disk).joinFromSet(drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace = false, now = now).first
                }
            }
            vault.syncClock = now
            states.write(AutoBackupState(drive = DriveDestinationState(ACCOUNT, qualityAsked = true), sharesSet = true))
            sets.afterUnlock(vault)
            sets.holdJoinedSet(vault, states)
            full()
            return this
        }

        /** "Back up now". */
        fun full(): VaultSyncOutcome.Synced {
            ms += 1000
            return assertIs<VaultSyncOutcome.Synced>(sync.run(vault)).also { me = vault.activeSync!!.deviceId }
        }

        fun add(size: Int = SMALL, kind: Long = ItemV2.MEDIA_PHOTO): ItemV2 {
            ms += 1000
            val bytes = TestVaultsV2.content(size, seeds++)
            val new = if (kind == ItemV2.MEDIA_NOTE) TestVaultsV2.note() else NewItemV2(kind, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$name.jpg")
            return vault.addItem(new, TestVaultsV2.source(bytes), TestVaultsV2.content(300, seeds)).also { contents[it.id] = bytes }
        }

        /** As `App.beforeLock`. Whether there is an outbox for the job. */
        fun lock(): Boolean {
            ms += 1000
            val bundle = sets.sealAtLock(vault)
            val outbox = sets.outboxAtLock(vault)
            vault.lock()
            bundle?.invoke()
            val waiting = keepForDrive(states, outbox)
            sets.locked(vault)
            return waiting
        }

        /** The background job, on [on]. */
        fun job(on: MemoryFileSystem = noBackup, open: () -> Boolean = { false }, stop: () -> Boolean = { false }): RunOutcome {
            ms += 1000
            val states = AutoBackupStateStore(on)
            return BackupRun(
                DestinationKind.DRIVE, BackupSetStore(on), states, { s, _, _ -> if (s.drive == null) null else ofTheCopier }, LocalPieces(disk)::open,
                openSet = { _, _, _ -> drive }, vaultIsOpen = open, lists = LockedLists(on), cloudItems = cloud, now = now,
            ).run(stop) { _, _ -> }
        }

        fun unlock() {
            ms += 1000
            vault = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
        }

        fun opens(): Opening {
            val before = drive.before
            drive.before = { call, name -> throw AssertionError("the opening asks Drive: $call $name") }
            vault.waitForLists()
            try {
                return assertNotNull(sync.openFromLists(vault) {})
            } finally {
                drive.before = before
            }
        }

        /** Locks, its job runs, and it is opened again: a day of this phone. */
        fun day(sends: RunOutcome? = null): Opening {
            lock()
            val end = job()
            assertTrue(end == (sends ?: end) && end in setOf(RunOutcome.SENT, RunOutcome.LOOKED), "$end")
            unlock()
            return opens()
        }

        fun has(item: ItemV2) = vault.manifest.items.any { it.id == item.id }
        fun listed(item: ItemV2) = item.id in vault.manifest.listedItems()
        fun isHere(item: ItemV2) = disk.exists(vault.paths.blob(item.id))
        val removals get() = vault.manifest.sync!!.removals

        /** What its `seen` on Drive says. */
        fun hasSeen(of: Phone): Long = DeviceRecordV1.openSeen(drive.files.getValue(SyncNames.seen(me)), anyOpen.keys.syncKey, anyOpen.vaultId, anyOpen.area, me).second
            .firstOrNull { it.deviceId == of.me }?.upto ?: 0L

        val info get() = DeviceRecordV1.openInfo(drive.files.getValue(SyncNames.info(me)), anyOpen.keys.syncKey, anyOpen.vaultId, anyOpen.area, me).second
        val logs get() = drive.files.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Log)?.takeIf { l -> l.device == me }?.n }.sorted()
        val snapN get() = DeviceRecordV1.snapshotNOf(drive.files.getValue(SyncNames.snap(me)), me)
        fun beside() = noBackup.list("backupset").toSet() - setOf("sealed", "state")

        fun assertOpens(item: ItemV2, why: String = "") {
            assertTrue(isHere(item) && !listed(item), why)
            assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(vault, vault.manifest.items.single { it.id == item.id }), why)
        }
    }

    /** The copier's view of the same folder: it has nothing to do in a set that syncs, but to find that out. */
    private val ofTheCopier = object : BackupDestination {
        override fun list(): Set<String> = drive.list().keys
        override fun put(name: String, piece: RandomAccessSource) = error("no list of a phone's own in a set that syncs")
        override fun putHead(head: RandomAccessSource) = error("no head in a set that syncs")
        override fun delete(name: String) = error("the copier deletes nothing there")
    }

    private val phones = mutableListOf<Phone>()

    /** One whose keys are at hand: they are the same on every phone. */
    private val anyOpen get() = phones.map { it.vault }.first { !it.isLocked }

    private var first: Phone? = null
    private val setId: ObjectId get() = checkNotNull(first).vault.manifest.sync!!.setId

    private fun two(photos: Int = 1): Pair<Phone, Phone> {
        val a = Phone("A").also { first = it }.first(*IntArray(photos) { SMALL })
        return a to Phone("B").joins()
    }

    private fun onDrive(item: ItemV2) = listOf(SyncNames.blob(item.id), SyncNames.thumb(item.thumbId)).count { it in drive.files }

    /** Every request of [block], in order. */
    private fun requests(block: () -> Unit): List<Pair<String, String>> {
        val asked = mutableListOf<Pair<String, String>>()
        val before = drive.before
        drive.before = { call, name -> asked += call to name }
        try { block() } finally { drive.before = before }
        return asked
    }

    // ---- What another phone wrote ---------------------------------------------------------------------------------

    @Test
    fun aNoteFromAnotherPhoneIsHereAfterOneRun() {
        val (a, b) = two()
        val note = a.add(kind = ItemV2.MEDIA_NOTE)
        val video = a.add(BIG)
        a.lock()
        assertEquals(RunOutcome.SENT, a.job())
        b.lock()
        assertEquals(RunOutcome.LOOKED, b.job())
        assertEquals(WorkAnswer.SUCCESS, workResultFor(RunOutcome.LOOKED, startedFromApp = true, afterChanges = true))
        b.unlock()
        val opening = b.opens()
        assertTrue(opening.merged && opening.changed)
        assertNull(opening.fullSync)
        b.assertOpens(note)
        assertTrue(b.listed(video) && !b.isHere(video))
        assertContentEquals(a.disk.readBytes(a.vault.paths.thumb(video.thumbId)), b.disk.readBytes(b.vault.paths.thumb(video.thumbId)))
        assertEquals(emptySet(), opening.notesAway)
        // "N of M", and when that was looked at.
        assertEquals(3, b.states.read().drive!!.itemsThere)
        assertEquals(opening.listedAt, b.views.last().checkedAt)
        assertEquals(1, assertNotNull(cloudStanding(b.vault, b.states.read(), b.views.last(), owns = true, on = true)).onlyOnDrive)
        assertNull(cloudStanding(b.vault, b.states.read(), b.views.last(), owns = true, on = false))
        assertNull(cloudStanding(b.vault, b.states.read(), b.views.last(), owns = false, on = true))
    }

    /** The trap of part G, 4: a job without keys sees a small file that is not on this phone, and has to leave one alone that the owner freed. */
    @Test
    fun aFreedSmallFileDoesNotComeBack() {
        val (a, b) = two()
        val x = a.vault.manifest.items.single()
        val own = b.add()
        b.full()
        assertEquals(setOf(x.id, own.id), b.sync.takeOffPhone(b.vault, listOf(x.id, own.id)).freed)
        for (round in 1..3) {
            val y = a.add()
            a.day(sends = RunOutcome.SENT)
            b.day()
            b.assertOpens(y, "round $round")
            for (item in listOf(x, own)) assertTrue(b.listed(item) && !b.isHere(item), "round $round")
            if (round == 2) {
                // Nor after a sync of the open vault, or once nothing says any more what was there before.
                b.full()
                b.noBackup.delete("backupset/known")
                a.add().let { late -> a.day(); b.day(); assertTrue(b.has(late)) }
            }
        }
        // One that came and does not open is no reason to stop asking for it.
        val z = a.add()
        a.day()
        b.lock()
        b.job()
        b.noBackup.writeDurably("backupset/thumbs/${SyncNames.blob(z.id)}", ByteArray(100))
        b.unlock()
        b.opens()
        assertTrue(b.listed(z))
        b.day()
        b.assertOpens(z)
    }

    /** What is deleted for good here is not fetched again while the others still need to hear of it. */
    @Test
    fun thePreviewOfADeletedItemIsNotFetchedAgain() {
        val (a, b) = two(photos = 6)
        val (x, y) = a.vault.manifest.items
        a.vault.deleteForGood(x.id)
        a.day(sends = RunOutcome.SENT)
        assertEquals(2, onDrive(x))
        assertEquals(emptyList(), requests { a.day() }.filter { x.id.toHex() in it.second || x.thumbId.toHex() in it.second })
        b.day()
        assertFalse(b.has(x))
        assertEquals(emptyList(), requests { b.lock(); b.job() }.filter { x.id.toHex() in it.second || x.thumbId.toHex() in it.second })
        assertEquals(2, onDrive(y))
    }

    @Test
    fun aPhoneAloneInItsSetAsksForOneListing() {
        val a = Phone("A").also { first = it }.first(SMALL, BIG)
        a.lock()
        assertEquals(listOf("list" to ""), requests { assertEquals(RunOutcome.LOOKED, a.job()) })
        a.unlock()
        val opening = a.opens()
        assertTrue(opening.merged && !opening.changed)
        assertNull(opening.fullSync)
        assertEquals(opening.listedAt, a.vault.heardSetAt, "nobody else wrote anything: its 30 days run as if it had synced")
        val view = a.views.last()
        assertEquals(true, view.aloneOn(ACCOUNT, ms))
        assertNull(view.aloneOn(ACCOUNT, ms + 25 * HOUR), "older than a day: Drive is asked")
        assertNull(view.aloneOn("b@example.com", ms))
        assertFalse(view.onlyThisPhoneOn(ACCOUNT))
        assertTrue(a.sync.askOnlyPhone(a.vault, ACCOUNT))
        drive.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        assertFalse(a.sync.askOnlyPhone(a.vault, ACCOUNT))
        drive.before = { _, _ -> }
        // What Drive lost is seen by that one listing too.
        val gone = a.vault.manifest.items.first()
        drive.files.remove(SyncNames.blob(gone.id))
        assertEquals(1, a.day().sentAgain)
        a.day(sends = RunOutcome.SENT)
        assertEquals(2, onDrive(gone))
        // With a second phone it is another thing.
        Phone("B").joins()
        assertFalse(a.sync.askOnlyPhone(a.vault, ACCOUNT))
        a.day()
        assertEquals(false, a.views.last().aloneOn(ACCOUNT, ms))
    }

    // ---- What this phone says ---------------------------------------------------------------------------------------

    /** `info` once a day or when what this phone needs of the set changed, `seen` when it read something; and behind the record, never before it. */
    @Test
    fun theJobLeavesTheNotesBehindTheRecord() {
        val (a, b) = two()
        a.add(BIG)
        a.day(sends = RunOutcome.SENT)
        b.day()
        assertTrue(b.hasSeen(a) < a.logs.last(), "read, and not said yet")
        assertEquals(0L, b.info.reliesOn)
        drive.writes.clear()
        b.add()
        b.lock()
        assertEquals(RunOutcome.SENT, b.job())
        val record = SyncNames.log(b.me, b.logs.last())
        assertEquals(listOf(record, SyncNames.seen(b.me), SyncNames.info(b.me)), drive.writes.filter { it.startsWith("d/") })
        assertEquals(a.logs.last(), b.hasSeen(a))
        assertEquals(1L, b.info.reliesOn, "the others hear that it needs the set")
        assertEquals(V2.SYNC_SEEN_RELYING_VERSION, DeviceRecordV1.readHead(drive.files.getValue(SyncNames.seen(b.me))).version)
        // Nothing new, nothing written; with the lists, and without any.
        drive.writes.clear()
        b.unlock()
        b.opens()
        b.day(sends = RunOutcome.LOOKED)
        b.lock()
        b.lists.empty()
        b.unlock()
        assertFalse(b.opens().merged)
        b.day(sends = RunOutcome.LOOKED)
        assertEquals(emptyList(), drive.writes)
        // A day later it says that it is still there.
        ms += 25 * HOUR
        b.day()
        assertEquals(listOf(SyncNames.info(b.me)), drive.writes)
        assertTrue(ms - b.info.lastSeen < HOUR)
        // A record that could not go keeps both back.
        a.add()
        a.day()
        b.day()
        b.add()
        val seen = drive.files.getValue(SyncNames.seen(b.me))
        b.lock()
        drive.before = { call, _ -> if (call == "upload") throw DestinationException(Problem.FULL) }
        assertEquals(RunOutcome.FAILED, b.job())
        drive.before = { _, _ -> }
        assertContentEquals(seen, drive.files.getValue(SyncNames.seen(b.me)))
        assertEquals(RunOutcome.SENT, b.job())
        assertEquals(a.logs.last(), b.hasSeen(a))
    }

    @Test
    fun noSeenWhileADeleteWaits() {
        val (a, b) = two(photos = 12)
        val gone = a.vault.manifest.items.take(5)
        val own = b.vault.manifest.items.first { i -> gone.none { it.id == i.id } }
        for (item in gone) a.vault.deleteForGood(item.id)
        a.day(sends = RunOutcome.SENT)
        b.day()
        assertNotNull(b.vault.manifest.sync!!.heldDeletes)
        val seen = drive.files.getValue(SyncNames.seen(b.me))
        b.vault.deleteForGood(own.id)
        b.lock()
        assertNull(b.bundles.readRemove())
        assertEquals(RunOutcome.SENT, b.job())
        assertContentEquals(seen, drive.files.getValue(SyncNames.seen(b.me)))
        assertTrue(b.hasSeen(a) < a.logs.last())
        a.day()
        a.day()
        for (item in gone) assertEquals(2, onDrive(item), "its owner may still keep them")
        // Answered, it says so, behind what the answer has to tell.
        b.unlock()
        b.opens()
        b.vault.decideHeldDeletes(keep = false, ms)
        drive.writes.clear()
        b.lock()
        assertEquals(RunOutcome.SENT, b.job())
        assertTrue(drive.writes.indexOf(SyncNames.log(b.me, b.logs.last())) in 0 until drive.writes.indexOf(SyncNames.seen(b.me)))
        assertTrue(b.hasSeen(a) >= a.logs.last())
        a.day()
        a.day()
        for (item in gone) assertEquals(0, onDrive(item))
    }

    /** Rule 5: a snapshot holds the whole index, so the lock never seals one; the open vault does, and it goes only behind the very record it was sealed after. */
    @Test
    fun theLockSealsNoSnapshot() {
        val (a, b) = two()
        val x = a.vault.manifest.items.single()
        var n = 0
        while (a.logs.size < SetSync.SNAP_EVERY - 1) { a.vault.setCaption(x.id, "c${n++}"); a.full() }
        val old = a.snapN
        a.vault.setCaption(x.id, "c${n++}")
        a.day(sends = RunOutcome.SENT)
        assertEquals(SetSync.SNAP_EVERY, a.logs.size)
        a.vault.setCaption(x.id, "late")
        a.lock()
        assertNull(a.bundles.readSnap())
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(old, a.snapN)
        a.unlock()
        a.opens()
        // Sealed ahead of a lock that then seals more under the same number: it says less than that record, and must not go.
        a.vault.setCaption(x.id, "sealed")
        assertTrue(sealWhileOpen(a.sets, a.vault, a.states))
        assertEquals(a.logs.last() + 1, assertNotNull(a.bundles.readSnap()).n)
        a.vault.setCaption(x.id, "later")
        a.day(sends = RunOutcome.SENT)
        assertEquals(old, a.snapN)
        assertTrue(a.logs.size > SetSync.SNAP_EVERY)
        // Nothing waits now.
        assertFalse(sealWhileOpen(a.sets, a.vault, a.states))
        val snap = assertNotNull(a.bundles.readSnap())
        assertEquals(a.logs.last(), snap.n)
        assertFalse(a.sets.snapWhileOpen(a.vault), "once")
        a.day(sends = RunOutcome.LOOKED)
        assertEquals(snap.n, a.snapN)
        assertEquals(listOf(snap.n), a.logs, "the newest stays, to show that its number is used")
        assertNull(a.bundles.readSnap())
        b.day()
        assertEquals("later", b.vault.manifest.items.single { it.id == x.id }.caption)
        // And the next record follows on it.
        a.vault.setCaption(x.id, "after")
        a.day(sends = RunOutcome.SENT)
        b.day()
        assertEquals("after", b.vault.manifest.items.single { it.id == x.id }.caption)
    }

    // ---- What leaves Drive -------------------------------------------------------------------------------------------

    @Test
    fun aDeletedPhotoLeavesDriveOnceBothHaveReadEachOther() {
        val (a, b) = two(photos = 6)
        val (x, y) = a.vault.manifest.items
        a.vault.deleteForGood(x.id)
        a.day(sends = RunOutcome.SENT)
        b.day()
        assertFalse(b.has(x))
        a.day()
        assertEquals(2, onDrive(x), "read, and not said yet")
        b.day()
        a.day()
        assertEquals(2, onDrive(x), "said, and not heard yet")
        a.lock()
        assertEquals(setOf(SyncNames.blob(x.id), SyncNames.thumb(x.thumbId)), assertNotNull(a.bundles.readRemove()).names.toSet())
        assertEquals(RunOutcome.LOOKED, a.job())
        assertEquals(0, onDrive(x))
        assertEquals(2, onDrive(y))
        a.unlock()
        assertNull(a.bundles.readRemove(), "an open vault takes it back")
        a.opens()
        assertEquals(emptyList(), a.removals, "done with")
        assertEquals(5, Phone("C").joins().vault.manifest.items.size)
    }

    @Test
    fun aPhoneAloneRemovesWithTheRecordThatDeletes() {
        val a = Phone("A").also { first = it }.first(BIG, SMALL)
        val (x, y) = a.vault.manifest.items
        a.vault.deleteForGood(x.id)
        a.lock()
        // Not before that record is up.
        drive.before = { call, name -> if (call == "write" && "/log/" in name) throw DestinationException(Problem.UNREACHABLE) }
        assertEquals(RunOutcome.UNREACHED, a.job())
        drive.before = { _, _ -> }
        assertEquals(2, onDrive(x))
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(0, onDrive(x))
        assertEquals(2, onDrive(y))
        a.unlock()
        a.opens()
        assertEquals(emptyList(), a.removals)
    }

    @Test
    fun theJobDeletesNothingAfterANewRecordOfAnotherPhone() {
        val (a, b) = two(photos = 6)
        val x = a.vault.manifest.items.first()
        a.vault.deleteForGood(x.id)
        a.day()
        b.day()
        b.day()
        a.day()
        a.lock()
        assertNotNull(a.bundles.readRemove())
        // It says nothing of that photo, but that is for the open vault to know.
        val late = b.add()
        b.day(sends = RunOutcome.SENT)
        assertEquals(RunOutcome.LOOKED, a.job())
        assertEquals(2, onDrive(x))
        // Nor with a phone that it has never heard of.
        a.unlock()
        a.opens()
        assertTrue(a.has(late))
        a.lock()
        assertNotNull(a.bundles.readRemove())
        val c = Phone("C").joins()
        assertEquals(RunOutcome.LOOKED, a.job())
        assertEquals(2, onDrive(x))
        a.unlock()
        a.opens()
        // All heard and said, it goes.
        for (round in 1..2) for (p in listOf(a, c, b, a)) p.day()
        assertEquals(0, onDrive(x))
    }

    @Test
    fun anItemBroughtBackIsNotRemoved() {
        val (a, b) = two(photos = 12)
        val (x, z) = a.vault.manifest.items
        a.vault.deleteForGood(setOf(x.id, z.id))
        a.day(sends = RunOutcome.SENT)
        // Changed on the other phone, later and without having heard: that brings it back, for both.
        b.vault.setCaption(x.id, "mine")
        b.day(sends = RunOutcome.SENT)
        assertTrue(b.has(x) && !b.has(z))
        b.day(sends = RunOutcome.SENT)
        a.day()
        assertTrue(a.has(x) && a.listed(x))
        assertEquals("mine", a.vault.manifest.items.single { it.id == x.id }.caption)
        assertTrue(a.removals.any { it.pieceId == x.id }, "it was to go once")
        a.lock()
        assertEquals(setOf(SyncNames.blob(z.id), SyncNames.thumb(z.thumbId)), assertNotNull(a.bundles.readRemove()).names.toSet())
        a.job()
        assertEquals(listOf(2, 0), listOf(onDrive(x), onDrive(z)))
        a.unlock()
        a.opens()
        assertTrue(a.vault.isBack(drive, x.id))
        a.assertOpens(x)
    }

    // ---- A stop anywhere ----------------------------------------------------------------------------------------------

    /** [LockedListsTest.aCutOffFetchLeavesTheLastWholeOne], for the whole job: the connection goes, or the vault opens, at each request in turn. */
    @Test
    fun aCutOffFetchLeavesTheLastWholeOne() {
        val (a, b) = two()
        a.add(BIG)
        a.day()
        b.lock()
        b.job()
        val y = a.add()
        a.day()
        val before = b.noBackup.copy()
        val old = assertNotNull(b.lists.read(setId, ACCOUNT)).at
        fun whole(on: MemoryFileSystem) = LockedLists(on).let { l -> assertNotNull(l.read(setId, ACCOUNT)).also { assertNotNull(it.asStore(b.me, l.readMarks(setId, ACCOUNT))) } }
        fun assertGoesOn(on: MemoryFileSystem, why: String) {
            assertEquals(RunOutcome.LOOKED, b.job(on), why)
            assertTrue(SyncNames.blob(y.id) in whole(on).names, why)
            assertTrue(LockedLists(on).pieces().containsAll(listOf(SyncNames.blob(y.id), SyncNames.thumb(y.thumbId))), why)
            assertNull(AutoBackupStateStore(on).read().drive!!.lastProblem, why)
        }
        var cut = 1
        while (true) {
            val on = before.copy()
            var calls = 0
            drive.before = { _, _ -> if (++calls == cut) throw DestinationException(Problem.UNREACHABLE) }
            val end = b.job(on)
            drive.before = { _, _ -> }
            if (calls < cut) break
            assertEquals(RunOutcome.UNREACHED, end, "cut at $cut")
            assertEquals(Problem.UNREACHABLE, AutoBackupStateStore(on).read().drive!!.lastProblem)
            whole(on).let { assertEquals(it.at != old, SyncNames.blob(y.id) in it.names, "cut at $cut") }
            assertGoesOn(on, "cut at $cut")
            cut++
        }
        assertTrue(cut > 4, "the listing, the records and two files: $cut")
        // The vault opens: nothing more is asked for, and what the opening reads stays as it is.
        for (at in 1 until cut) {
            val on = before.copy()
            var calls = 0
            var open = false
            drive.before = { _, _ -> if (++calls == at) open = true }
            val end = b.job(on, open = { open })
            drive.before = { _, _ -> }
            assertEquals(at, calls, "opened at $at")
            assertTrue(end == RunOutcome.HELD || end == RunOutcome.LOOKED && at == cut - 1, "no try of the job is used up: $end")
            whole(on)
            assertGoesOn(on, "opened at $at")
        }
        // Stopped by the system it is tried again.
        var asked = 0
        assertEquals(RunOutcome.STOPPED, b.job(before.copy(), stop = { ++asked > 3 }))
    }

    @Test
    fun aRecordThatWaitsMakesTheNextOpeningSync() {
        val (a, _) = two()
        val x = a.add(BIG)
        a.lock()
        a.disk.delete(a.vault.paths.blob(x.id))
        assertEquals(RunOutcome.HELD, a.job())
        a.unlock()
        assertEquals(FullSyncReason.JOB_WAITS, a.opens().fullSync)
        // Until one ended: also when the app was killed, or locked before it could.
        a.lock()
        a.unlock()
        assertEquals(FullSyncReason.JOB_WAITS, a.opens().fullSync)
        assertEquals(1, a.full().lost)
        a.lock()
        a.unlock()
        assertNull(a.opens().fullSync)
    }

    // ---- When a job looks, and what is left ------------------------------------------------------------------------------

    @Test
    fun aLockThatSealedNothingHasTheSetLookedAtOnceAnHour() {
        val (_, b) = two()
        fun due(p: Phone, at: Long = ms, cloud: Boolean = true) = lookIsDue(p.states, p.bundles, p.lists, at, cloudItems = cloud)
        assertFalse(b.lock())
        assertFalse(due(b), "a sync has just looked")
        assertTrue(due(b, ms + LOOK_AGAIN_MS))
        assertFalse(due(b, ms + LOOK_AGAIN_MS, cloud = false))
        assertTrue(due(b, ms - 10 * HOUR), "a clock set back")
        ms += LOOK_AGAIN_MS
        assertEquals(RunOutcome.LOOKED, b.job())
        assertFalse(due(b))
        b.states.update { it.copy(drive = null) }
        assertFalse(due(b, ms + LOOK_AGAIN_MS))
        // One that has never heard of another phone has no reason to.
        drive.files.clear()
        val alone = Phone("C").also { first = it }.first(SMALL)
        alone.lock()
        assertFalse(due(alone, ms + LOOK_AGAIN_MS))
    }

    @Test
    fun duressAndTurnOffLeaveNothing() {
        val (a, b) = two(photos = 6)
        val x = b.vault.manifest.items.first()
        b.vault.deleteForGood(x.id)
        b.day()
        a.day()
        a.day()
        a.add(BIG)
        a.day()
        b.day()
        b.vault.setCaption(b.vault.manifest.items.last().id, "late")
        b.lock()
        b.bundles.keepSnap(LockedSnap(setId, b.me, LockedLists.tagOf(ACCOUNT), ByteArray(32) { 1 }, 9, 9, ByteArray(10)))
        val full = b.noBackup.copy()
        val made = setOf("lists", "known", "notes", "outbox", "read", "remove", "snap", "thumbs")
        assertEquals(made - "thumbs", b.beside() - "thumbs")
        assertTrue(b.lists.lookedAt(setId, ACCOUNT) > 0)
        // Drive off or another account, with a folder on.
        b.sets.forgetOutbox()
        assertEquals(emptySet(), b.beside())
        // A duress unlock, an auto-wipe; and the job is in the middle of it.
        val there = LinkedHashMap(drive.files)
        var at = 1
        while (true) {
            val on = full.copy()
            drive.files.clear()
            drive.files += there
            var calls = 0
            drive.before = { _, _ -> if (++calls == at) BackupSetStore(on).forget() }
            b.job(on)
            drive.before = { _, _ -> }
            if (calls < at) break
            assertFalse(on.exists("backupset"), "at $at")
            at++
        }
        assertTrue(at > 8)
    }

    @Test
    fun withTheSwitchOffNothingOfThisHappens() {
        val a = Phone("A", cloud = false).also { first = it }.first(BIG, *IntArray(6) { SMALL })
        val b = Phone("B", cloud = false).joins()
        a.full()
        val x = a.vault.manifest.items.first()
        a.vault.deleteForGood(x.id)
        a.add()
        val notes = listOf(a, b).flatMap { listOf(SyncNames.seen(it.me), SyncNames.info(it.me)) }.associateWith { drive.files.getValue(it) }
        assertTrue(a.lock())
        assertEquals(setOf("outbox"), a.beside())
        drive.writes.clear()
        assertEquals(RunOutcome.SENT, a.job())
        assertEquals(1, drive.writes.count { it.startsWith("d/") }, "the record, and no other")
        assertEquals(RunOutcome.HELD, a.job())
        for ((name, bytes) in notes) assertContentEquals(bytes, drive.files.getValue(name))
        assertEquals(2, onDrive(x))
        assertEquals(setOf("outbox"), a.beside())
        assertFalse(b.lock())
        assertEquals(RunOutcome.HELD, b.job())
        assertEquals(emptySet(), b.beside())
        assertFalse(lookIsDue(b.states, b.bundles, b.lists, ms + 2 * LOOK_AGAIN_MS, cloudItems = false))
        b.unlock()
        assertNull(b.vault.setLook)
        assertNull(b.sync.openFromLists(b.vault) { error("the caller sweeps") })
        assertFalse(sealWhileOpen(b.sets, b.vault, b.states))
        // The sync at the unlock does it all, as it always did.
        b.full()
        assertFalse(b.has(x))
        a.unlock()
        a.full()
        assertEquals(0, onDrive(x))
        assertEquals(emptySet(), a.beside())
    }

    /** What is damaged is nothing at all, and nothing is sent or removed by it. */
    @Test
    fun theFilesReadBackAndDamageReadsAsNone() {
        fun id(n: Int) = ObjectId.of(ByteArray(16) { (it + n).toByte() })
        val tag = LockedLists.tagOf(ACCOUNT)
        val hash = VaultCrypto.hash(byteArrayOf(1))
        val notes = LockedNotes(id(1), id(2), tag, hash, all = true, shared = false, needsSync = true, seen = ByteArray(50) { 5 }, info = null, seenSent = false, infoSent = true)
        assertNotNull(LockedNotes.decode(notes.encode())).let {
            assertEquals(listOf(id(1), id(2)), listOf(it.setId, it.deviceId))
            assertEquals(listOf(true, false, true, false, true), listOf(it.all, it.shared, it.needsSync, it.seenSent, it.infoSent))
            assertContentEquals(hash, it.after)
            assertContentEquals(notes.seen, it.seen)
            assertNull(it.info)
            assertTrue(it.waits && it.isOf(id(1).toByteArray(), "A@example.com") && !it.isOf(id(1).toByteArray(), "b@example.com"))
            assertFalse(it.onlyWhatWent().waits)
        }
        val snap = LockedSnap(id(1), id(2), tag, null, 70, 71, ByteArray(500) { 7 })
        assertNotNull(LockedSnap.decode(snap.encode())).let { assertEquals(listOf(70L, 71L), listOf(it.n, it.committedN)); assertNull(it.after); assertContentEquals(snap.record, it.record) }
        val remove = LockedRemove(id(1), id(2), tag, hash, listOf(LockedRemove.Phone(id(3), 5, null, inSet = true), LockedRemove.Phone(id(4), -1, 9, inSet = false)), listOf(SyncNames.blob(id(5))))
        assertNotNull(LockedRemove.decode(remove.encode())).let {
            assertEquals(listOf(5L to null, -1L to 9L), it.phones.map { p -> p.read to p.upTo })
            assertEquals(listOf(true, false), it.phones.map { p -> p.inSet })
            assertEquals(remove.names, it.names)
        }
        assertNull(LockedRemove.decode(remove.encode() + "\nkeys".encodeToByteArray()), "only an item's file or preview is ever removed")
        assertNull(LockedRemove.decode(ByteArray(0)))
        for (bytes in listOf(notes.encode(), snap.encode())) for (bad in listOf(ByteArray(0), bytes.copyOf(bytes.size - 1), bytes + 0, bytes.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() })) {
            assertNull(LockedNotes.decode(bad))
            assertNull(LockedSnap.decode(bad))
        }
    }

    private companion object {
        const val SMALL = 2_000
        const val HOUR = 60 * 60_000L

        /** Above [SetSync.SMALL_FILE_BYTES] once sealed. */
        const val BIG = 200_000
    }
}
