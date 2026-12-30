package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDeleteAnswer
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.FullSyncReason
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.Opening
import com.cairnlabs.core.backup.auto.OutboxEnd
import com.cairnlabs.core.backup.auto.OutboxRun
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.RepairNeedsConsentException
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.gallery.Timers
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val ACCOUNT = "a@example.com"

/** docs/DESIGN_CLOUD_2.md, part B: the opening asks Drive nothing. Whole phones on one set; [fetchLists] is the part of the job that fetches ([LockedFetchTest]). */
class LockedListsTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val day = 24L * 60 * 60 * 1000
    private val drive = TestDrive()
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** One phone with everything the app keeps beside its vault. [cloud]: the switch, as this phone's app has it. */
    private inner class Phone(
        val name: String, val cloud: Boolean = true, var disk: MemoryFileSystem = MemoryFileSystem(), val noBackup: MemoryFileSystem = MemoryFileSystem(),
        /** Makes the smaller copies of photos; null: they go as they are. */
        val copies: PhotoJpegMaker? = null,
    ) {
        lateinit var vault: UnlockedVaultV2
        lateinit var me: ObjectId
        val states = AutoBackupStateStore(noBackup)
        val bundles = BackupSetStore(noBackup)
        val sets = BackupSets(bundles, clock = now, driveNow = { states.read().drive?.deleting == false })
        val lists = LockedLists(noBackup)

        /** With no internet: whoever only asks for the way to Drive has gone wrong already. */
        var offline = false
        val views = mutableListOf<DriveSyncView>()
        val sync = deviceSync(lists)

        fun deviceSync(lists: LockedLists?) = DeviceSync(
            sets, states, { _, _, _ -> check(!offline) { "the way to Drive was asked for" }; drive }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, copies,
            onView = { _, view -> views += view }, lists = lists, cloudItems = cloud,
        )

        /** The first phone of the set, with [photos] on Drive. */
        fun first(vararg photos: Int): Phone {
            vault = TestVaultsV2.create(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
            for (size in photos) add(size)
            states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
            sets.startSet(vault)
            full()
            return this
        }

        /** One more, which has everything when it begins, as phones have today. */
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

        /** The sync with the network, as "Back up now" makes it. */
        fun full(): VaultSyncOutcome.Synced {
            ms += 1000
            return assertIs<VaultSyncOutcome.Synced>(sync.run(vault)).also { me = vault.activeSync!!.deviceId }
        }

        fun add(size: Int = SMALL): ItemV2 {
            ms += 1000
            val bytes = TestVaultsV2.content(size, seeds++)
            val new = NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$name.jpg")
            return vault.addItem(new, TestVaultsV2.source(bytes), TestVaultsV2.content(300, seeds)).also { contents[it.id] = bytes }
        }

        /** Locks as the app does, and what waits is sealed. */
        fun lock() {
            val bundle = sets.sealAtLock(vault)
            val outbox = sets.outboxAtLock(vault)
            vault.lock()
            bundle?.invoke()
            outbox?.invoke()
            sets.locked(vault)
        }

        /** The job: sends what the lock sealed, as today. */
        fun send() {
            val box = bundles.readOutbox()?.takeIf { !it.sent } ?: return
            assertEquals(OutboxEnd.SENT, OutboxRun(drive, LocalPieces(disk)::open, { false }, { true }).send(box))
            bundles.markSent(box)
        }

        /** Then it fetches. */
        fun fetch(previews: Boolean = true, into: LockedLists = lists): Boolean {
            ms += 1000
            return fetchLists(into, drive, setId, ACCOUNT, me, now, has = { LocalPieces(disk).open(it)?.use { true } ?: false }, previews = previews)
        }

        /** The unlock, up to where the gallery is on the screen. */
        fun unlock() {
            ms += 1000
            vault = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
        }

        var swept: Int? = null

        /** Then the opening, with Drive out of reach. */
        fun opens(): Opening {
            val before = drive.before
            drive.before = { call, name -> throw AssertionError("the opening asks Drive: $call $name") }
            offline = true
            vault.waitForLists()
            assertEquals(0, Timers.sweep(vault, ms), "not before the lists are merged")
            try {
                return assertNotNull(sync.openFromLists(vault) { swept = Timers.sweep(vault, ms) })
            } finally {
                drive.before = before
                offline = false
            }
        }

        fun lockAndOpen(): Opening {
            lock()
            send()
            assertTrue(fetch())
            unlock()
            return opens()
        }

        fun has(item: ItemV2) = vault.manifest.items.any { it.id == item.id }
        fun listed(item: ItemV2) = item.id in vault.manifest.listedItems()
        fun isHere(item: ItemV2) = disk.exists(vault.paths.blob(item.id))
        val pending get() = vault.manifest.sync!!.pending?.ops.orEmpty()

        fun assertOpens(item: ItemV2, why: String = "") {
            assertTrue(isHere(item) && !listed(item), why)
            assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(vault, vault.manifest.items.single { it.id == item.id }), why)
        }
    }

    private val setId: ObjectId get() = checkNotNull(first).vault.manifest.sync!!.setId
    private var first: Phone? = null

    /** Two phones on one set, each with the same small photos. */
    private fun two(photos: Int = 1): Pair<Phone, Phone> {
        val a = Phone("A").also { first = it }.first(*IntArray(photos) { SMALL })
        return a to Phone("B").joins()
    }

    private fun hold(vararg items: ItemV2) = BackupHold(BackupHold.DRIVE, setId, ACCOUNT, items.map { HeldItem(it.id) })

    // ---- The opening --------------------------------------------------------------------------------------------

    @Test
    fun openingMakesNoRequest() {
        val (a, b) = two()
        val big = a.add(BIG)
        a.vault.setCaption(big.id, "from A")
        a.full()
        val opening = b.lockAndOpen()
        assertTrue(opening.merged && opening.changed)
        assertNull(opening.fullSync)
        assertEquals(b.views.last().listedAt, opening.listedAt)
        assertEquals(2, b.views.last().devices.size)
        assertFalse(b.views.last().onlyThisPhoneOn(ACCOUNT))
        assertEquals("from A", b.vault.manifest.items.single { it.id == big.id }.caption)
        assertEquals(listOf(hold(big)), b.vault.manifest.backupOnly)
        assertContentEquals(a.vault.readThumbnail(big.id), b.vault.readThumbnail(big.id), "its preview came with the lists")
        assertEquals(emptyList(), b.lists.pieces())
        // The same lists again change nothing, in this session and in the next.
        val index = b.vault.manifest
        assertFalse(b.opens().changed)
        assertSame(index, b.vault.manifest)
        b.lock()
        b.unlock()
        assertFalse(b.opens().changed)
        assertEquals(index.generation, b.vault.manifest.generation)
    }

    /** What the job stopped at, and what the process died in, is never half a list. */
    @Test
    fun aCutOffFetchLeavesTheLastWholeOne() {
        val (a, b) = two()
        a.add(BIG)
        a.full()
        assertTrue(b.fetch())
        val old = assertNotNull(b.lists.read(setId, ACCOUNT)).at
        val y = a.add(BIG)
        a.full()
        fun whole(lists: LockedLists) = assertNotNull(lists.read(setId, ACCOUNT)).also { assertNotNull(it.asStore(b.me, lists.readMarks(setId, ACCOUNT))) }
        // The connection goes at each call in turn.
        var stops = 0
        while (true) {
            var calls = 0
            drive.before = { _, _ -> if (++calls == stops + 1) throw DestinationException(Problem.UNREACHABLE) }
            val done = try { b.fetch(previews = false) } catch (e: DestinationException) { false }
            drive.before = { _, _ -> }
            if (done) break
            stops++
            whole(b.lists).let { assertEquals(old, it.at); assertFalse(SyncNames.blob(y.id) in it.names) }
        }
        assertTrue(stops >= 2, "the listing and the records: $stops")
        whole(b.lists).let { assertTrue(it.at > old); assertTrue(SyncNames.blob(y.id) in it.names) }
        // The process dies at each file.
        val z = a.add(BIG)
        a.full()
        val before = b.noBackup.copy()
        val last = whole(b.lists).at
        val steps = CrashingFileSystem(before.copy()).let { fs -> assertTrue(b.fetch(into = LockedLists(fs))); fs.steps }
        for (step in 1..steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { b.fetch(into = LockedLists(CrashingFileSystem(disk, step))) }
            val then = whole(LockedLists(disk))
            assertEquals(then.at != last, SyncNames.blob(z.id) in then.names, "at $step")
        }
        // Nothing is kept by one that was let go of on the way, or that may not any more.
        assertFalse(fetchLists(b.lists, drive, setId, ACCOUNT, b.me, now, has = { true }, mayStill = { false }))
        assertEquals(last, whole(b.lists).at)
    }

    @Test
    fun anItemFromAnotherPhoneIsListedNotDownloaded() {
        val (a, b) = two()
        val off = Phone("C", cloud = false).joins()
        val big = a.add(BIG)
        val small = a.add()
        a.full()
        drive.parts.clear()
        assertEquals(1 + 2, b.full().received, "the small file and both previews")
        assertTrue(drive.parts.none { it.first == SyncNames.blob(big.id) })
        assertEquals(listOf(hold(big)), b.vault.manifest.backupOnly)
        b.assertOpens(small)
        assertEquals(1L, DeviceRecordV1.openInfo(drive.files.getValue(SyncNames.info(b.me)), b.vault.keys.syncKey, b.vault.vaultId, b.vault.area, b.me).second.reliesOn, "the others hear that it needs the set")
        assertEquals(1, b.full().let { b.vault.manifest.backupOnly.single().items.size })
        assertTrue(b.vault.isBack(drive, big.id))
        b.assertOpens(big)
        // With the switch off everything is as it was.
        off.full()
        assertEquals(emptyList(), off.vault.manifest.backupOnly)
        off.assertOpens(big)
        off.assertOpens(small)
        assertFalse(off.noBackup.allFiles().any { it.startsWith("backupset/") && it.substringAfter('/').substringBefore('/') in setOf("lists", "next", "thumbs", "read") })
        val index = off.vault.manifest
        assertNull(off.sync.openFromLists(off.vault) { error("the caller sweeps") })
        assertSame(index, off.vault.manifest)
    }

    // ---- docs/PLAN_CLOUD_3.md, job 5: the original, not the smaller picture ----------------------------------------------------

    private val smaller = TestVaultsV2.content(700, seed = 8)
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(smaller.copyOf(), null, 2048, 1536) }
    private fun Phone.copyOf(item: ItemV2) = vault.manifest.sync!!.meta.item(item.id)?.driveCopy
    private fun Phone.shows(item: ItemV2) = TestVaultsV2.readAll(vault, vault.manifest.items.single { it.id == item.id })

    /** B has a photo of A only as its smaller copy when A puts the original on Drive instead of it, and says so. B hears of it at an opening. */
    @Test
    fun anOriginalOnTheSetWinsOverTheCopyHere() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photo = a.add(BIG)
        a.full()
        val b = Phone("B").joins()
        val copy = assertNotNull(b.copyOf(photo))
        assertContentEquals(smaller, b.shows(photo))
        assertFalse(b.isHere(photo))
        b.lock()

        // The copy is gone from Drive, and the photos go as they are by now: A sends its original.
        drive.files.remove(SyncNames.blob(copy.id))
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        val other = a.add()
        a.full()
        assertNull(a.copyOf(photo))
        assertTrue(SyncNames.blob(photo.id) in drive.files && SyncNames.blob(copy.id) !in drive.files)

        // Without the network B cannot have it. It says nothing of it, goes on showing what it has, and asks for a sync, at every opening until one came.
        assertTrue(b.fetch())
        repeat(2) {
            b.unlock()
            val before = b.vault.manifest
            val opening = b.opens()
            assertEquals(FullSyncReason.BETTER_FORM, opening.fullSync)
            assertFalse(opening.merged)
            assertSame(before, b.vault.manifest)
            assertEquals(emptyList(), b.pending)
            assertContentEquals(smaller, b.shows(photo))
            if (it == 0) {
                b.lock()
                b.send()
                assertTrue(b.fetch())
            }
        }
        b.full()
        b.assertOpens(photo, "the original came")
        assertTrue(b.has(other))
        assertNull(b.copyOf(photo))
        assertEquals(1, b.vault.sweepOrphans(), "the smaller copy goes at the next launch")
        assertFalse(b.disk.exists(b.vault.paths.blob(copy.id)))
        b.assertOpens(photo)

        // Nobody was told otherwise, and whoever joins gets the original too.
        a.full()
        assertNull(a.copyOf(photo))
        assertFalse(SyncNames.blob(copy.id) in drive.files)
        Phone("C").joins().assertOpens(photo, "a new phone")
        assertNull(b.lockAndOpen().fullSync)
    }

    /** The original on Drive has the right length and does not open. The smaller copy may be the only good file there is, so it stays, and every phone hears of it. */
    @Test
    fun aDamagedOriginalDoesNotTakeThePlaceOfTheCopy() {
        // In the middle; the byte that says which app can read it; and one byte short.
        for ((at, short) in listOf(null to false, 4 to false, null to true)) {
            drive.files.clear()
            val a = Phone("A", copies = maker).also { first = it }.first()
            a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
            val photo = a.add(BIG)
            a.full()
            val b = Phone("B").joins()
            val copy = assertNotNull(b.copyOf(photo))
            b.lock()
            drive.files.remove(SyncNames.blob(copy.id))
            a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
            a.full()
            val name = SyncNames.blob(photo.id)
            drive.files[name] = drive.files.getValue(name).copyOf().also { val i = at ?: (it.size / 2); it[i] = (it[i] + 1).toByte() }.let { if (short) it.copyOf(it.size - 1) else it }
            assertTrue(b.fetch())
            b.unlock()
            assertEquals(if (short) null else FullSyncReason.BETTER_FORM, b.opens().fullSync, "one of another length is no original")
            drive.parts.clear()
            b.full()
            assertEquals(if (short) 0 else 1, drive.parts.count { it.first == name && it.second == 0L }, "asked for once")
            assertFalse(b.isHere(photo))
            assertContentEquals(smaller, b.shows(photo))
            assertEquals(copy, b.copyOf(photo))
            assertEquals(0, b.vault.sweepOrphans())
            assertTrue(SyncNames.blob(copy.id) in drive.files, "and it is on Drive again")
            b.lock()
        }
    }

    /** The original on Drive is good and the way here spoils it. Nobody hears that it is bad, and the next sync has it. */
    @Test
    fun aSpoiledDownloadSaysNothingOfTheOriginal() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photo = a.add(BIG)
        a.full()
        val b = Phone("B").joins()
        val copy = assertNotNull(b.copyOf(photo))
        drive.files.remove(SyncNames.blob(copy.id))
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        a.full()
        val name = SyncNames.blob(photo.id)
        drive.gives = { n, bytes -> if (n == name) bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte() }
        assertFalse(b.sync.run(b.vault) is VaultSyncOutcome.Synced)
        assertEquals(copy, b.copyOf(photo))
        assertFalse(b.isHere(photo))
        assertTrue(b.pending.isEmpty(), "nothing is said of it")
        drive.gives = { _, _ -> }
        b.full()
        assertTrue(b.isHere(photo) && b.copyOf(photo) == null)
        b.assertOpens(photo)
    }

    /** "Turn off and delete" hears of everything first. It cannot say yes or no while the original has not come, so that comes then, and the set is asked about after it. */
    @Test
    fun theOriginalComesBeforeTheSetIsDeleted() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photo = a.add(BIG)
        a.full()
        val b = Phone("B").joins()
        drive.files.remove(SyncNames.blob(assertNotNull(b.copyOf(photo)).id))
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        a.full()
        val written = drive.writes.size
        var marked = false
        val answer = b.sync.beforeDelete(b.vault, emptySet()) { marked = true }
        assertFalse(answer == DriveDeleteAnswer.Unreached, "Drive answered")
        assertEquals(answer == DriveDeleteAnswer.Marked, marked)
        assertTrue(b.isHere(photo) && b.copyOf(photo) == null)
        b.assertOpens(photo)
        assertTrue(drive.writes.drop(written).none { SyncNames.PIECE.matches(it) }, "nothing is sent that would go with the set")
    }

    /** The same, and that original does not open: the copy that is here counts, and Drive can be let go of. */
    @Test
    fun aDamagedOriginalDoesNotHoldTheSet() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photo = a.add(BIG)
        a.full()
        val b = Phone("B").joins()
        val copy = assertNotNull(b.copyOf(photo))
        drive.files.remove(SyncNames.blob(copy.id))
        a.vault.setDriveQuality(PhotoQuality.ORIGINAL, ms)
        a.full()
        drive.files.getValue(SyncNames.blob(photo.id)).let { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertFalse(b.sync.beforeDelete(b.vault, emptySet()) {} == DriveDeleteAnswer.Unreached, "Drive answered")
        assertFalse(b.isHere(photo))
        assertEquals(copy, b.copyOf(photo))
        assertContentEquals(smaller, b.shows(photo))
    }

    /** A folder has only the smaller copy, the set the original. Looked at or fetched from there, the copy is not taken for the photo's own file. */
    @Test
    fun aCopyFromElsewhereDoesNotReplaceTheOriginalOnTheSet() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        val photo = a.add(BIG)
        a.full()
        val copy = assertNotNull(a.copyOf(photo))
        val bytes = drive.files.getValue(SyncNames.blob(copy.id))
        val original = a.disk.readBytes(a.vault.paths.blob(photo.id))
        val folder = BackupHold(BackupHold.FOLDER, setId, "content://tree/1", listOf(HeldItem(photo.id, copy)))
        fun away(vararg holds: BackupHold) {
            a.vault.change {
                a.vault.commitIndex(
                    a.vault.manifest.let { m ->
                        val s = m.sync!!
                        m.copy(generation = m.generation + 1, backupOnly = holds.toList(), sync = s.copy(meta = s.meta.copy(items = s.meta.items.map { if (it.id == photo.id) it.copy(driveCopy = null) else it })))
                    },
                    recordSync = false,
                )
            }
            a.disk.delete(a.vault.paths.blob(photo.id))
            a.disk.delete(a.vault.paths.blob(copy.id))
        }
        away(hold(photo), folder)
        assertNull(a.vault.takeInPiece(SyncNames.blob(copy.id), bytes, account = ACCOUNT))
        assertTrue(a.listed(photo) && a.copyOf(photo) == null && a.pending.isEmpty())
        // Nor where another account has the copy, nor while nobody knows to which account the owner signs in again.
        val copyOnB = BackupHold(BackupHold.DRIVE, setId, "b@example.com", listOf(HeldItem(photo.id, copy)))
        for ((holds, account) in listOf(arrayOf(hold(photo), folder, copyOnB) to ACCOUNT, arrayOf(hold(photo), folder) to "")) {
            away(*holds)
            assertNull(a.vault.takeInPiece(SyncNames.blob(copy.id), bytes, account))
            assertTrue(a.listed(photo) && a.copyOf(photo) == null && a.pending.isEmpty())
        }
        // The original itself comes in, and so does the copy where nothing better can be had.
        assertEquals(true, a.vault.takeInPiece(SyncNames.blob(photo.id), original, account = ACCOUNT))
        a.vault.takeOffWhatIsHere()
        a.assertOpens(photo)
        away(folder)
        assertEquals(true, a.vault.takeInPiece(SyncNames.blob(copy.id), bytes, account = ACCOUNT))
        assertEquals(copy, a.copyOf(photo))
        // With Drive off, or on another account, the original is out of reach.
        for (account in listOf(null, "b@example.com")) {
            away(hold(photo), folder)
            assertEquals(true, a.vault.takeInPiece(SyncNames.blob(copy.id), bytes, account = account))
        }
    }

    /** The same photo, only in the backup on B: once the original is there and its record names it, the list says so, also while the copy is still there. */
    @Test
    fun theListNamesTheOriginalOnceTheRecordDoes() {
        val a = Phone("A", copies = maker).also { first = it }.first()
        a.vault.setDriveQuality(PhotoQuality.SAVER, ms)
        a.add()
        a.full()
        val b = Phone("B").joins()
        val photo = a.add(BIG)
        a.full()
        b.full()
        val copy = assertNotNull(a.copyOf(photo))
        // So small a copy comes by itself; here it stays in the backup.
        b.vault.commitIndex(b.vault.manifest.let { it.copy(generation = it.generation + 1, backupOnly = listOf(BackupHold(BackupHold.DRIVE, setId, ACCOUNT, listOf(HeldItem(photo.id, copy))))) }, recordSync = false)
        b.disk.delete(b.vault.paths.blob(copy.id))
        b.lock()

        drive.files[SyncNames.blob(photo.id)] = a.disk.readBytes(a.vault.paths.blob(photo.id))
        ms += 1000
        a.vault.change { a.vault.commitIndex(LocalRecord.setCopies(a.vault.manifest, mapOf(photo.id to ItemMeta(photo.id)), ms).let { it.copy(generation = it.generation + 1) }, recordSync = false) }
        a.full()
        assertTrue(SyncNames.blob(copy.id) in drive.files)

        assertTrue(b.fetch())
        b.unlock()
        assertTrue(b.opens().merged)
        assertEquals(listOf(HeldItem(photo.id)), b.vault.manifest.backupOnly.single().items)
        assertEquals(emptyList(), b.pending)
    }

    @Test
    fun aSmallFileComesWithTheNextOpening() {
        val (a, b) = two()
        val small = a.add()
        a.full()
        b.lock()
        // The lists alone first: the photo shows, and is in the backup.
        assertTrue(b.fetch(previews = false))
        b.unlock()
        b.opens()
        assertTrue(b.has(small) && b.listed(small))
        assertTrue(b.lockAndOpen().changed)
        b.assertOpens(small)
        assertEquals(emptyList(), b.vault.manifest.backupOnly)
        assertEquals(emptyList(), b.lists.pieces())
    }

    /** What the job left in `thumbs/` is opened first; and a file of an item nobody told of yet waits for its record. */
    @Test
    fun aPieceThatDoesNotOpenIsNeverPutIn() {
        val (a, b) = two()
        val small = a.add()
        a.full()
        b.lock()
        assertTrue(b.fetch())
        for (path in b.lists.pieces().map { "backupset/thumbs/$it" }) b.noBackup.overwriteDurably(path, b.noBackup.size(path) / 2, ByteArray(64) { 7 })
        val stray = "ab".repeat(16) + ".thumb"
        b.noBackup.writeDurably("backupset/thumbs/$stray", ByteArray(10))
        b.unlock()
        b.opens()
        assertTrue(b.listed(small) && !b.isHere(small))
        assertFalse(b.disk.exists(b.vault.paths.thumb(small.thumbId)))
        assertEquals(emptyList(), b.lists.pieces(), "thrown away, and the one that Drive does not have as well")
        b.lockAndOpen()
        b.assertOpens(small)
    }

    // ---- What the job sent ---------------------------------------------------------------------------------------

    @Test
    fun aSentRecordIsTakenAsSentWithoutNetwork() {
        val (a, b) = two()
        val number = a.vault.manifest.sync!!.nextN
        val x = a.add(BIG)
        a.lock()
        // Nothing went up yet: it goes on waiting.
        a.unlock()
        a.opens()
        assertEquals(1, a.pending.size)
        assertEquals(number, a.vault.manifest.sync!!.nextN)
        assertNotNull(a.bundles.readOutbox())
        val opening = a.lockAndOpen()
        assertNull(opening.fullSync)
        assertEquals(emptyList(), a.pending)
        assertEquals(number + 1, a.vault.manifest.sync!!.nextN)
        assertNull(a.bundles.readOutbox())
        assertEquals(0, opening.sentAgain)
        // The next record goes on from there, and a delete in it lets its files go.
        val y = a.add(BIG)
        a.vault.deleteForGood(x.id)
        a.lockAndOpen()
        assertEquals(number + 2, a.vault.manifest.sync!!.nextN)
        assertTrue(a.vault.manifest.sync!!.removals.isNotEmpty() && a.vault.manifest.sync!!.removals.all { it.n == number + 1 })
        b.full()
        assertTrue(b.has(y) && !b.has(x))
        assertEquals(emptyList(), a.full().let { a.pending })
        b.full()
        a.full()
        assertFalse(SyncNames.blob(x.id) in drive.files)
    }

    /** The record is up, and the word that it is was lost: the index counts it as waiting. Only a sync can read what it holds. */
    @Test
    fun aRecordNobodyMarkedAsksForAFullSync() {
        val (a, _) = two()
        a.add(BIG)
        a.lock()
        val box = assertNotNull(a.bundles.readOutbox())
        a.send()
        a.bundles.forgetOutbox()
        assertTrue(a.fetch())
        a.unlock()
        assertEquals(FullSyncReason.OWN_RECORD, a.opens().fullSync)
        assertEquals(1, a.pending.size)
        // One of another place in the set is not this phone's.
        assertFalse(a.vault.takeSentRecord(com.cairnlabs.core.backup.set.Outbox(box.setId, ObjectId.of(ByteArray(16) { 1 }), box.committedN, box.n, box.before, box.ops, box.all, box.items, true, box.pieces, box.record)))
        a.full()
        assertEquals(emptyList(), a.pending)
        a.lockAndOpen().let { assertNull(it.fullSync) }
    }

    @Test
    fun aFileThatDriveLostIsSentAgain() {
        val (a, b) = two(photos = 12) // so many that nobody is asked about two deletes
        val (x, y, z) = a.vault.manifest.items
        // Something that A has not heard of: a file that is sent again must not undo it.
        b.vault.setCaption(x.id, "from B")
        b.vault.deleteForGood(z.id)
        b.vault.moveToRecentlyDeleted(listOf(y.id), ms)
        a.lock()
        assertTrue(a.fetch())
        for (gone in listOf(SyncNames.blob(x.id), SyncNames.thumb(y.thumbId))) assertNotNull(drive.files.remove(gone))
        a.unlock()
        assertEquals(0, a.opens().sentAgain, "the listing is from before")
        assertEquals(2, a.lockAndOpen().sentAgain)
        assertEquals(2, a.pending.size)
        val index = a.vault.manifest
        assertEquals(2, a.opens().sentAgain)
        assertSame(index, a.vault.manifest, "said once")
        a.lock()
        a.send()
        assertTrue(SyncNames.blob(x.id) in drive.files && SyncNames.thumb(y.thumbId) in drive.files)
        assertContentEquals(a.disk.readBytes(a.vault.paths.blob(x.id)), drive.files.getValue(SyncNames.blob(x.id)))
        assertTrue(a.fetch())
        a.unlock()
        assertEquals(0, a.opens().sentAgain)
        assertEquals(emptyList(), a.pending)
        for (p in listOf(b, a, b)) p.full()
        for (p in listOf(a, b)) {
            assertEquals("from B", p.vault.manifest.items.single { it.id == x.id }.caption)
            assertFalse(p.has(z))
            assertEquals(listOf(y.id), p.vault.recentlyDeleted.map { it.id })
        }
    }

    /** A listing from before this phone's last record does not know what that one brought. */
    @Test
    fun anOldListingSaysNothingOfWhatWasSentSince() {
        val (a, _) = two()
        a.lock()
        assertTrue(a.fetch())
        a.unlock()
        a.opens()
        a.add(BIG)
        a.lock()
        a.send()
        // The fetch after it did not come through.
        a.unlock()
        assertEquals(0, a.opens().sentAgain)
        assertEquals(emptyList(), a.pending)
    }

    // ---- What is not here ----------------------------------------------------------------------------------------

    @Test
    fun aLostIndexListsWhatDriveHas() {
        val a = Phone("A").also { first = it }.first(BIG, BIG, SMALL)
        val (away, here, small) = a.vault.manifest.items
        a.vault.setCaption(away.id, "away")
        a.full()
        assertEquals(setOf(away.id), a.sync.takeOffPhone(a.vault, listOf(away.id)).freed)
        a.lock()
        a.disk.writeDurably("vault/index", ByteArray(a.disk.size("vault/index").toInt()))
        a.vault = TestVaultsV2.phrase().use { p -> VaultStoreV2(a.disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, cloudItems = true) }.vault.also { it.syncClock = now }
        a.sets.afterUnlock(a.vault)
        assertNull(a.vault.manifest.sync)
        assertFalse(a.has(away), "nobody here knows of it any more")
        // The lists of before are not enough: this phone has no place in the set now.
        assertEquals(FullSyncReason.NO_PLACE, a.opens().fullSync)
        drive.parts.clear()
        a.full()
        assertTrue(drive.parts.none { it.first == SyncNames.blob(away.id) }, "${drive.parts}")
        assertEquals(listOf(hold(away)), a.vault.manifest.backupOnly)
        assertEquals("away", a.vault.manifest.items.single { it.id == away.id }.caption)
        a.assertOpens(here)
        a.assertOpens(small)
        assertEquals(3, a.vault.manifest.items.size)
        assertTrue(a.vault.isBack(drive, away.id))
        a.assertOpens(away)
    }

    @Test
    fun aNewItemOnItsWayIsNotMissing() {
        val (a, b) = two()
        val x = a.add(BIG)
        a.full()
        val file = assertNotNull(drive.files.remove(SyncNames.blob(x.id)))
        val opening = b.lockAndOpen()
        assertTrue(opening.merged && b.has(x) && !b.listed(x))
        assertEquals(setOf(x.id), b.vault.notCome)
        assertEquals(0, b.vault.itemsLost())
        assertNull(opening.fullSync)
        // Nor in a sync, which leaves it alone.
        b.full().let {
            assertEquals(listOf(0, 0, 0, 1), listOf(it.lost, it.missingFromBackup, it.waiting, it.notHereYet))
            assertEquals(emptyList(), b.pending)
        }
        assertEquals(0, b.vault.itemsLost())
        // Nor for "Forgot PIN". Without the switch that asks, as it always did.
        b.lock()
        fun forgotPin(cloud: Boolean) = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(b.disk.copy()).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, cloudItems = cloud)
        }
        assertFailsWith<RepairNeedsConsentException> { forgotPin(cloud = false) }
        forgotPin(cloud = true).let { r ->
            assertEquals(emptyList(), r.droppedItems)
            assertEquals(x.thumbId, r.vault.manifest.items.single { it.id == x.id }.thumbId)
            r.vault.lock()
        }
        // One of its own that is gone from the phone is another thing.
        b.unlock()
        val own = b.add(BIG)
        b.disk.delete(b.vault.paths.blob(own.id))
        assertEquals(1, b.full().lost)
        // It came: the next lists say so.
        drive.files[SyncNames.blob(x.id)] = file
        b.lockAndOpen()
        assertTrue(b.listed(x))
        assertEquals(emptySet(), b.vault.notCome)
    }

    @Test
    fun aCoverWithoutPreviewIsAPlainTile() {
        val (a, b) = two()
        val cover = a.add(BIG)
        val album = a.vault.createAlbum("Trip", ms)
        a.vault.addToAlbum(album.id, listOf(cover.id))
        a.vault.setAlbumCover(album.id, cover.id)
        a.full()
        b.lock()
        assertTrue(b.fetch(previews = false))
        b.unlock()
        val cache = b.vault.thumbnailBytes()
        val tiles = object : ThumbnailSource<ByteArray> {
            override fun lease(id: ObjectId): ThumbnailLease<ByteArray>? = cache.lease(id)
            override fun clear() = cache.clear()
            override fun close() = cache.close()
        }
        b.opens()
        assertEquals(cover.id, b.vault.manifest.albums.single().coverItemId)
        val model = GalleryModel(b.vault, tiles, { it() }, { it() }, { _, _ -> false }, now = now)
        fun tile(): ByteArray? {
            var got: ByteArray? = null
            var asked = 0
            model.requestThumbnail(cover.id) { lease -> asked++; got = lease?.value?.copyOf(); lease?.close() }
            assertEquals(1, asked)
            return got
        }
        assertNull(tile())
        // It comes with a later run, and the cover shows it.
        fetchLists(b.lists, drive, setId, ACCOUNT, b.me, now, has = { LocalPieces(b.disk).open(it)?.use { true } ?: false })
        assertTrue(b.opens().changed)
        assertContentEquals(a.vault.readThumbnail(cover.id), tile())
        model.dispose()
    }

    // ---- Recently deleted and timers ----------------------------------------------------------------------------

    /** [DriveSyncVaultTest.anOldListDoesNotEmptyTheTrash], by lists that a job fetched. */
    @Test
    fun anOldLockedListDoesNotEmptyTheTrash() {
        for (case in listOf("nothing happened", "restored", "a record is damaged")) {
            drive.files.clear()
            val (a, b) = two(photos = 6)
            val x = a.vault.manifest.items.first()
            a.vault.moveToRecentlyDeleted(listOf(x.id), ms)
            val binnedAt = ms
            a.full()
            b.full()
            assertEquals(listOf(x.id), b.vault.recentlyDeleted.map { it.id })
            b.lock()
            ms = binnedAt + 29 * day
            assertTrue(b.fetch())
            ms = binnedAt + 31 * day
            b.unlock()
            assertTrue(b.opens().merged)
            assertTrue(b.has(x), "$case: on its 30th day nobody asked yet")
            if (case == "restored") {
                a.vault.syncClock = { binnedAt + 20 * day }
                a.vault.restore(listOf(x.id))
                a.vault.syncClock = now
                a.full()
            }
            if (case == "a record is damaged") drive.files[SyncNames.snap(a.me)] = ByteArray(200)
            val opening = b.lockAndOpen()
            assertEquals(case != "nothing happened", b.has(x), case)
            assertEquals(case == "restored", b.has(x) && b.vault.recentlyDeleted.isEmpty(), case)
            assertEquals(case != "a record is damaged", opening.changed, case)
        }
    }

    @Test
    fun aTimerThatAnotherPhoneTookOffIsHeardOfBeforeTheSweep() {
        val (a, b) = two(photos = 6)
        val (kept, left) = a.vault.manifest.items
        a.vault.setDeleteAfter(listOf(kept.id, left.id), ms + 5 * day)
        a.full()
        b.full()
        a.vault.setDeleteAfter(listOf(kept.id), 0)
        a.full()
        b.lock()
        assertTrue(b.fetch())
        ms += 6 * day
        b.unlock()
        b.vault.waitForLists()
        assertEquals(0, b.vault.deleteDue(ms))
        assertEquals(0, b.vault.purgeExpired(ms))
        b.opens()
        assertEquals(1, b.swept)
        assertTrue(b.has(kept) && !b.has(left))
    }

    // ---- Whose lists they are ------------------------------------------------------------------------------------

    @Test
    fun aDecoyNeitherReadsNorDeletesTheLockedLists() {
        val (a, b) = two()
        val big = a.add(BIG)
        a.full()
        TestVaultsV2.otherPhrase().use { p -> b.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        b.lock()
        assertTrue(b.fetch())
        fun files() = b.noBackup.allFiles().filter { it.startsWith("backupset/") }.associateWith { shaOf(b.noBackup.readBytes(it)) }
        val before = files()
        assertTrue(before.keys.any { it.startsWith("backupset/lists/") } && before.keys.any { it.startsWith("backupset/thumbs/") })
        // Whoever reads or changes one of them is found out.
        val guarded = object : VaultFileSystem by b.noBackup {
            private fun ask(path: String): Nothing = error("a decoy asks for $path")
            override fun exists(path: String) = ask(path)
            override fun isDirectory(path: String) = ask(path)
            override fun readBytes(path: String) = ask(path)
            override fun openRead(path: String) = ask(path)
            override fun list(path: String) = ask(path)
            override fun delete(path: String) = ask(path)
            override fun deleteRecursively(path: String) = ask(path)
            override fun writeDurably(path: String, bytes: ByteArray) = ask(path)
        }
        TestVaultsV2.open(b.disk, TestVaultsV2.otherPin).use { decoy ->
            b.sets.afterUnlock(decoy)
            val index = decoy.manifest
            decoy.waitForLists()
            var sweeps = 0
            val opening = assertNotNull(b.deviceSync(LockedLists(guarded)).openFromLists(decoy) { sweeps++ })
            assertEquals(listOf(false, false, false), listOf(opening.changed, opening.merged, opening.revoked))
            assertNull(opening.fullSync)
            assertEquals(1, sweeps, "its own timers run out all the same")
            assertFalse(decoy.listsFirst)
            assertSame(index, decoy.manifest)
            b.sets.locked(decoy)
        }
        assertEquals(before, files())
        b.unlock()
        b.opens()
        assertTrue(b.listed(big))
    }

    @Test
    fun aRemovedPhoneHearsOfItAtTheOpening() {
        val (a, b) = two()
        val big = b.add(BIG)
        b.lock()
        a.sync.removeDevice(a.vault, b.me, a.vault.manifest.sync!!.seenFrom(b.me))
        assertTrue(b.fetch())
        b.unlock()
        val opening = b.opens()
        assertTrue(opening.revoked)
        assertTrue(b.vault.takenOverUnread)
        assertNull(b.states.read().drive)
        assertTrue(b.views.last().revoked)
        assertNull(b.lists.read(setId, ACCOUNT))
        b.assertOpens(big)
    }

    /** One that is damaged, half, of another set or another account is no list: never a damaged vault, and the next run fetches it anew. */
    @Test
    fun aListThatIsNotWholeOrNotThisSetsIsNone() {
        val (a, b) = two()
        val big = a.add(BIG)
        a.full()
        b.lock()
        assertTrue(b.fetch())
        assertNotNull(b.lists.read(setId, "A@Example.com"))
        assertNull(b.lists.read(setId, "b@example.com"))
        assertNull(b.lists.read(b.me, ACCOUNT))
        assertEquals(emptyMap(), b.lists.readMarks(setId, "b@example.com"))
        val whole = b.noBackup.copy()
        val records = whole.list("backupset/lists")
        assertTrue(records.size > 4)
        for (name in records) for (how in listOf("changed", "half", "gone")) {
            val disk = whole.copy()
            val path = "backupset/lists/$name"
            val bytes = disk.readBytes(path)
            when (how) {
                "changed" -> disk.overwriteDurably(path, bytes.size / 2L, byteArrayOf((bytes[bytes.size / 2].toInt() xor 1).toByte()))
                "half" -> disk.writeDurably(path, bytes.copyOf(bytes.size / 2))
                else -> disk.delete(path)
            }
            val lists = LockedLists(disk)
            val read = lists.read(setId, ACCOUNT)
            if (name == "listing") assertNull(read, how) else assertNull(assertNotNull(read, "$name $how").asStore(b.me, lists.readMarks(setId, ACCOUNT)), "$name $how")
            // Fetched again, all of it or only that one.
            assertTrue(b.fetch(previews = false, into = lists))
            assertNotNull(assertNotNull(lists.read(setId, ACCOUNT)).asStore(b.me, lists.readMarks(setId, ACCOUNT)), "$name $how")
        }
        // The opening goes on without, and changes nothing.
        b.noBackup.writeDurably("backupset/lists/keys", ByteArray(3))
        b.unlock()
        val index = b.vault.manifest
        b.opens().let { assertFalse(it.merged || it.changed); assertNull(it.fullSync) }
        assertSame(index, b.vault.manifest)
        b.lockAndOpen()
        assertTrue(b.listed(big))
    }

    /** What the phone has read already is not fetched again, nor is a file that Drive has as it was. */
    @Test
    fun aFetchLeavesOutWhatIsReadAndWhatIsUnchanged() {
        val (a, b) = two()
        a.add(BIG)
        a.full()
        a.vault.setCaption(a.vault.manifest.items.last().id, "one")
        a.full()
        val asked = mutableListOf<String>()
        fun records(): List<String> {
            asked.clear()
            drive.before = { call, name -> if (call == "read") asked += name }
            assertTrue(b.fetch(previews = false))
            drive.before = { _, _ -> }
            return asked.toList()
        }
        b.lock()
        assertEquals(2, records().count { it.startsWith("d/${a.me.toHex()}/log/") })
        assertEquals(emptyList(), records())
        b.unlock()
        b.opens()
        a.vault.setCaption(a.vault.manifest.items.last().id, "two")
        a.full()
        b.lock()
        assertEquals(listOf(SyncNames.log(a.me, a.vault.manifest.sync!!.nextN - 1)), records().filter { "/log/" in it })
        b.unlock()
        b.opens()
        assertEquals("two", b.vault.manifest.items.last().caption)
    }

    @Test
    fun nothingIsLeftOnceDriveIsOffOrTheVaultIsWiped() {
        val (a, b) = two()
        a.add(BIG)
        a.full()
        val mine = { b.noBackup.list("backupset").filter { it in setOf("lists", "next", "thumbs", "read") } }
        // A sync of the open vault knows more than any list.
        assertTrue(b.fetch())
        assertEquals(listOf("lists", "read", "thumbs"), mine())
        b.full()
        assertEquals(listOf("read"), mine())
        assertTrue(b.fetch())
        b.sets.forgetOutbox() // Drive off with a folder on, or another account
        assertEquals(emptyList(), mine())
        // A fetch that was under way then keeps nothing.
        val names = drive.list()
        val fetch = b.lists.begin(setId, ACCOUNT, b.me, ms, names.map { LockedLists.Entry(it.key, it.value, null, it.key, "") })
        b.sets.forgetOutbox()
        for (name in fetch.missing) fetch.put(name, drive.read(name))
        assertFalse(fetch.finish { true })
        assertFalse(fetch.putPiece(names.keys.first { it.endsWith(".thumb") }, drive.read(names.keys.first { it.endsWith(".thumb") })))
        assertEquals(emptyList(), mine())
        assertTrue(b.fetch())
        b.sets.forget()
        assertFalse(b.noBackup.exists("backupset"))
    }

    // ---- A stop anywhere -----------------------------------------------------------------------------------------

    @Test
    fun anOpeningThatDiesAnywhereIsFinishedByTheNext() {
        val (a, b) = two()
        val big = a.add(BIG)
        val small = a.add()
        a.full()
        val own = b.add(BIG)
        b.lock()
        b.send()
        assertTrue(b.fetch())
        val disk = b.disk.copy()
        val kept = b.noBackup.copy()

        fun open(files: VaultFileSystem, beside: VaultFileSystem): UnlockedVaultV2 {
            val states = AutoBackupStateStore(beside)
            val sets = BackupSets(BackupSetStore(beside), clock = now, driveNow = { true })
            VaultStoreV2(files).launchSweep()
            val v = TestVaultsV2.open(files).also { it.syncClock = now }
            sets.afterUnlock(v)
            v.sweepOrphans()
            v.waitForLists()
            DeviceSync(sets, states, { _, _, _ -> error("asked") }, { error("asked") }, now, lists = LockedLists(beside), cloudItems = true).openFromLists(v) {}
            return v
        }

        fun assertDone(v: UnlockedVaultV2, files: MemoryFileSystem, why: String) {
            assertEquals(setOf(big.id), v.manifest.listedItems(), why)
            assertEquals(4, v.manifest.items.size, why)
            for (item in listOf(small, own)) {
                assertTrue(files.exists(v.paths.blob(item.id)), why)
                assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(v, item), why)
            }
            assertTrue(files.exists(v.paths.thumb(big.thumbId)), why)
            assertNull(v.manifest.sync!!.pending, why)
        }

        val counts = listOf(CrashingFileSystem(disk.copy()), CrashingFileSystem(kept.copy()))
        open(counts[0], counts[1]).use { }
        for ((which, all) in counts.map { it.steps }.withIndex()) for (step in 1..all) {
            val files = disk.copy()
            val beside = kept.copy()
            var died: Pair<MemoryFileSystem, MemoryFileSystem>? = null
            // Something may catch it and go on, which nothing can after a real one: what counts is the disk of that moment.
            val die: () -> Nothing = { if (died == null) died = files.copy() to beside.copy(); throw SimulatedCrash() }
            try {
                open(CrashingFileSystem(files, if (which == 0) step else null, die), CrashingFileSystem(beside, if (which == 1) step else null, die)).lock()
            } catch (e: SimulatedCrash) {
                // as meant
            }
            val (filesThen, besideThen) = assertNotNull(died, "$which at $step")
            open(filesThen, besideThen).use { assertDone(it, filesThen, "$which at $step") }
        }
    }

    private companion object {
        const val SMALL = 2_000

        /** Above [com.cairnlabs.core.sync.SetSync.SMALL_FILE_BYTES] once sealed. */
        const val BIG = 200_000
    }
}
