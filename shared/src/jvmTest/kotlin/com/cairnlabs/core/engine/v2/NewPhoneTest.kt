package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.ChosenFiles
import com.cairnlabs.core.backup.NewPhoneChoice
import com.cairnlabs.core.backup.WhatKind
import com.cairnlabs.core.backup.WhatPeriod
import com.cairnlabs.core.backup.WhatSize
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.CloudOpen
import com.cairnlabs.core.backup.auto.CloudQuestion
import com.cairnlabs.core.backup.auto.CloudState
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.backup.auto.DriveDeleteAnswer
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderHolds
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.LockedQueue
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.cloudStanding
import com.cairnlabs.core.backup.auto.downloadsWait
import com.cairnlabs.core.backup.auto.driveJobHasWork
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.keepForDrive
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.Wanted
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.InTheWay
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * docs/DESIGN_CLOUD_2.md, part C: a new phone after a restore from Google Drive, from the words to the last file, as the app wires it: the choice, the join
 * without a file, the queue while the vault is open and the job's half of it after a lock. Phone A made the set; its bytes are what every item must open to.
 */
class NewPhoneTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val drive = TestDrive()
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()
    private lateinit var a: Phone
    private val setId: ObjectId get() = a.vault.manifest.sync!!.setId

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** [all]: the vault's folder and what the app keeps beside it, on one disk. */
    private inner class Phone(val name: String, val all: VaultFileSystem = MemoryFileSystem()) {
        lateinit var vault: UnlockedVaultV2
        val states = AutoBackupStateStore(all)
        val bundles = BackupSetStore(all)
        val lists = LockedLists(all)
        val arriving = ArrivingFiles(all)
        val sets = BackupSets(
            bundles, clock = now, driveNow = { states.read().drive?.deleting == false }, accountNow = { states.read().drive?.account }, cloudItems = true, arriving = arriving,
        )
        var wifi = true
        val sync = DeviceSync(
            sets, states, { _, _, _ -> drive }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now,
            network = { PhoneConditions(connected = true, unmetered = wifi, batteryLow = false) }, lists = lists, cloudItems = true,
        )

        fun begins(): Phone {
            vault = TestVaultsV2.create(all).also { it.syncClock = now }
            sets.afterUnlock(vault)
            states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
            sets.startSet(vault)
            full()
            return this
        }

        fun full(): VaultSyncOutcome.Synced {
            ms += 1000
            return assertIs<VaultSyncOutcome.Synced>(sync.run(vault))
        }

        fun add(size: Int = SMALL, kind: Long = ItemV2.MEDIA_PHOTO, addedAt: Long = ms + 1000): ItemV2 {
            ms += 1000
            val bytes = TestVaultsV2.content(size, seeds++)
            val new = if (kind == ItemV2.MEDIA_NOTE) TestVaultsV2.note() else NewItemV2(kind, "image/jpeg", 0, addedAt, width = 4000, height = 3000, originalName = "$name$seeds")
            return vault.addItem(new, TestVaultsV2.source(bytes), TestVaultsV2.content(300, seeds)).also { contents[it.id] = bytes }
        }

        fun <R> opensTheSet(what: (JoinSource) -> R): R = TestVaultsV2.phrase().use { p -> assertNotNull(JoinSource.fromKeys(drive, setId, p)).use(what) }

        fun asks(free: Long = Long.MAX_VALUE, total: Long = Long.MAX_VALUE): NewPhoneChoice = NewPhoneChoice(opensTheSet { whatTheSetHolds(drive, it, ACCOUNT, now) }, free, total, ms)

        /** What `RestoreFlow` and its host do, in their order: up to where the state file says that Drive backup is on. */
        fun joins(choice: ChosenFiles = asks().also { it.choose(WhatPeriod.Everything) }.chosen(), replace: Boolean = false): JoinedSet {
            ms += 1000
            val (v, joined) = TestVaultsV2.phrase().use { p ->
                opensTheSet { source ->
                    VaultStoreV2(all).joinFromSet(
                        drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace, now,
                        asList = JoinAsList(ACCOUNT) { index -> bundles.writeWanted(Wanted(setId, LockedLists.tagOf(ACCOUNT), index.filesToFetch(setId, ACCOUNT, chosen = choice::has))) },
                    )
                }
            }
            vault = v
            states.write(AutoBackupState(drive = DriveDestinationState(ACCOUNT, itemsThere = v.manifest.items.size, qualityAsked = true, synced = bundles.hasWanted()), sharesSet = true))
            isOpen()
            return joined
        }

        /** "Turn off and delete", up to where the job may delete the set. */
        fun marksTheSet(): DriveDeleteAnswer = sync.beforeDelete(vault, emptySet()) { states.update { s -> s.copy(drive = s.drive!!.copy(deleting = true, deletingSetHex = setId.toHex())) } }

        private fun isOpen() {
            vault.syncClock = now
            sets.afterUnlock(vault)
            sets.holdJoinedSet(vault, states)
        }

        fun unlock() {
            ms += 1000
            VaultStoreV2(all).launchSweep()
            vault = TestVaultsV2.open(all)
            isOpen()
        }

        fun lock() {
            ms += 1000
            val bundle = sets.sealAtLock(vault)
            val outbox = sets.outboxAtLock(vault)
            vault.lock()
            bundle?.invoke()
            keepForDrive(states, outbox)
            sets.locked(vault)
        }

        fun job(): RunOutcome {
            ms += 1000
            return BackupRun(
                DestinationKind.DRIVE, bundles, states, { _, _, _ -> ofTheCopier }, LocalPieces(all)::open, openSet = { _, _, _ -> drive }, vaultIsOpen = { false },
                lists = lists, cloudItems = true, queue = LockedQueue(bundles, arriving, all::usableSpace, all::totalSpace), now = now,
            ).run({ false }) { _, _ -> }
        }

        /** The opening, with Drive out of reach. */
        fun opens() {
            offline { assertNotNull(sync.openFromLists(vault) {}) }
        }

        val shown = mutableListOf<DownloadState>()
        fun queue(): DownloadQueue {
            var q: DownloadQueue? = null
            q = DownloadQueue.of(vault, sync, bundles, arriving, states, worker = { it() }, main = { it(); q?.let { shown += it.state } }, on = true)
            return assertNotNull(q)
        }

        fun has(item: ItemV2) = all.exists("vault/files/${SyncNames.blob(item.id)}")
        fun hasPreview(item: ItemV2) = all.exists("vault/thumbs/${SyncNames.thumb(item.thumbId)}")
        fun listed(item: ItemV2) = item.id in vault.manifest.listedItems()

        fun assertOpens(item: ItemV2, why: String = "") {
            assertTrue(has(item) && !listed(item), "$why: here and off the list")
            assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(vault, vault.manifest.items.single { it.id == item.id }), why)
        }
    }

    private val ofTheCopier = object : BackupDestination {
        override fun list(): Set<String> = drive.list().keys
        override fun put(name: String, piece: RandomAccessSource) = error("nothing to copy")
        override fun putHead(head: RandomAccessSource) = error("no head in a set that syncs")
        override fun delete(name: String) = error("the copier deletes nothing there")
    }

    private fun offline(block: () -> Unit) {
        val before = drive.before
        drive.before = { call, name -> throw AssertionError("Drive is asked: $call $name") }
        try { block() } finally { drive.before = before }
    }

    /** The files that were asked for, in order, each once. */
    private fun fetched(): List<String> = drive.parts.map { it.first }.filter { SyncNames.PIECE.matches(it) }.distinct()

    private fun sealed(size: Int) = ContainerV2.containerSize(ItemKind.BLOB, size.toLong())
    private val preview = ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)

    // ---- The choice -------------------------------------------------------------------------------------------------

    @Test
    fun sizesFollowWhatTheSetHolds() {
        a = Phone("A").begins()
        a.add(BIG)
        a.add(SMALL, ItemV2.MEDIA_FILE)
        a.add(SMALL, ItemV2.MEDIA_NOTE)
        val old = a.add(BIG, ItemV2.MEDIA_VIDEO, addedAt = ms - 200L * DAY)
        val binned = a.add(BIG)
        a.vault.moveToRecentlyDeleted(listOf(binned.id), ms)
        a.full()
        drive.writes.clear()
        drive.parts.clear()
        val c = Phone("B").asks()
        assertEquals(WhatSize(4, 4 * preview + sealed(SMALL)), c.previewsAndNotes, "nothing of Recently deleted")
        assertEquals(WhatSize(3, c.previewsAndNotes.bytes + 2 * sealed(BIG) + sealed(SMALL)), c.everything)
        assertEquals(WhatSize(0, 0), c.files, "nothing for now")
        c.choose(com.cairnlabs.core.backup.WhatChoice.NEWEST)
        assertEquals(WhatSize(2, sealed(BIG) + sealed(SMALL)), c.files, "the last three months")
        assertEquals(old.addedAt, c.oldest)
        assertEquals(WhatSize(1, sealed(SMALL)), c.ofKind(WhatKind.FILES))
        assertEquals(emptyList(), drive.writes, "a look writes nothing")
        assertEquals(emptyList(), fetched())
    }

    // ---- The join, and what comes after ---------------------------------------------------------------------------------

    @Test
    fun theVaultOpensBeforeAnyPreview() {
        a = Phone("A").begins()
        val first = a.add(BIG)
        val note = a.add(SMALL, ItemV2.MEDIA_NOTE)
        val second = a.add(BIG)
        val third = a.add(SMALL)
        a.full()
        val b = Phone("B")
        val choice = b.asks().also { it.choose(WhatPeriod.Everything) }.chosen()
        drive.parts.clear()
        b.joins(choice)
        assertEquals(emptyList(), fetched())
        assertEquals(setOf(first, note, second, third).map { it.id }.toSet(), b.vault.manifest.items.map { it.id }.toSet())
        for (item in listOf(first, note, second, third)) assertTrue(b.listed(item) && !b.has(item) && !b.hasPreview(item))
        // Its note is up already, and its snapshot has no list.
        val me = b.vault.activeSync!!.deviceId
        val info = DeviceRecordV1.openInfo(drive.files.getValue(SyncNames.info(me)), b.vault.keys.syncKey, b.vault.vaultId, b.vault.area, me).second
        assertEquals(4L, info.reliesOn)
        // A tap works at once.
        val c = assertNotNull(CloudOpen.of(b.vault, b.sync, FolderHolds(b.sets, b.states) { _, _ -> null }, b.states, { it() }, { it() }, b.arriving::open, on = true))
        c.open(first)
        assertIs<CloudState.Shown>(c.state)
        c.close()

        // The first sync, which the opening asks for, leaves the previews to the queue.
        drive.parts.clear()
        b.full()
        assertEquals(emptyList(), fetched())
        assertTrue(b.bundles.hasWanted(), "a sync does not empty it")

        b.queue().opened()
        assertEquals(DownloadState.Done, b.shown.last())
        assertEquals(
            listOf(SyncNames.blob(note.id)) + listOf(third, second, first, note).map { SyncNames.thumb(it.thumbId) } + listOf(third, second, first).map { SyncNames.blob(it.id) },
            fetched(),
        )
        assertTrue(b.shown.any { it is DownloadState.Running })
        for (item in listOf(first, note, second, third)) b.assertOpens(item)
        for (item in listOf(first, note, second, third)) assertTrue(b.hasPreview(item))
        assertFalse(b.bundles.hasWanted() || b.all.exists("vault/arriving"))
        assertEquals(emptyList(), b.vault.manifest.backupOnly.flatMap { it.items })
    }

    /**
     * §26.12: "No, use only this phone", and Drive could not be told. It is owed over locks, jobs and openings without the network, nothing added meanwhile is lost,
     * and the first sync that ends removes the old phone.
     */
    @Test
    fun aPhoneThatCouldNotBeRemovedIsRemovedByTheNextSync() {
        a = Phone("A").begins()
        val first = a.add(BIG)
        a.full()
        val old = a.vault.activeSync!!.deviceId
        val b = Phone("B")
        drive.before = { call, name -> if (call == "write" && SyncNames.parse(name) is SyncNames.Revoke) throw java.io.IOException("no network") }
        assertTrue(b.joins(replace = true).notRemoved)
        assertTrue(b.sync.otherPhoneStays(b.vault))
        val second = b.add(SMALL)
        repeat(2) {
            b.lock()
            b.job()
            b.unlock()
            val opening = assertNotNull(b.sync.openFromLists(b.vault) {})
            assertEquals(com.cairnlabs.core.backup.auto.FullSyncReason.NO_PLACE, opening.fullSync, "asks for a sync with the network")
            assertFalse(b.sync.run(b.vault) is VaultSyncOutcome.Synced)
            assertTrue(b.sync.otherPhoneStays(b.vault), "round $it")
            assertFalse(SyncNames.revoked(old) in drive.files)
        }
        a.full()
        drive.before = { _, _ -> }
        b.full()
        assertFalse(b.sync.otherPhoneStays(b.vault))
        assertTrue(SyncNames.revoked(old) in drive.files)
        ms += 1000
        assertIs<VaultSyncOutcome.Revoked>(a.sync.run(a.vault))
        val c = Phone("C").also { it.joins() }
        assertEquals(setOf(first.id, second.id), c.vault.manifest.items.map { it.id }.toSet(), "what was added while it was owed is on the set")
    }

    @Test
    fun onlyTheNewestComesAndTheRestStaysOnTheList() {
        a = Phone("A").begins()
        val old = a.add(BIG, addedAt = ms - 200L * DAY)
        val new = a.add(BIG)
        val file = a.add(BIG, ItemV2.MEDIA_FILE)
        a.full()
        val b = Phone("B")
        b.joins(b.asks().also { it.tick(WhatKind.FILES, false) }.chosen())
        b.queue().opened()
        b.assertOpens(new)
        for (item in listOf(old, file)) assertTrue(b.listed(item) && !b.has(item) && b.hasPreview(item))
        // "Download everything", and it is all here.
        val q = b.queue()
        q.opened()
        assertEquals(2 to true, q.ahead!!.let { it.items to it.fits })
        q.everything()
        assertEquals(DownloadState.Done, q.state)
        b.assertOpens(old)
        b.assertOpens(file)
    }

    @Test
    fun anItemWithoutItsPreviewIsKept() {
        a = Phone("A").begins()
        val plain = a.add(BIG)
        val gone = a.add(BIG)
        val whole = a.add(SMALL)
        a.full()
        drive.files.remove(SyncNames.thumb(plain.thumbId))
        drive.files.remove(SyncNames.blob(gone.id))
        val b = Phone("B")
        val joined = b.joins()
        assertEquals(listOf(gone.id), joined.leftOutIds, "one whose file the set lacks is left out, and counted")
        assertEquals(setOf(plain.id, whole.id), b.vault.manifest.items.map { it.id }.toSet())
        assertFails { b.vault.readThumbnail(plain.id) }
        b.queue().opened()
        assertEquals(DownloadState.Done, b.shown.last(), "nothing waits for a preview that nobody has")
        b.assertOpens(plain)
        b.assertOpens(whole)
        assertFalse(b.bundles.hasWanted())
    }

    @Test
    fun replaceAndKeepBothBothWork() {
        for (replace in listOf(true, false)) {
            drive.files.clear()
            a = Phone("A").begins()
            val items = listOf(a.add(BIG), a.add(SMALL))
            a.full()
            val me = a.vault.activeSync!!.deviceId
            val b = Phone("B")
            val joined = b.joins(replace = replace)
            assertEquals(if (replace) listOf(me) else emptyList(), joined.revoked)
            assertEquals(replace, SyncNames.revoked(me) in drive.files)
            b.full()
            b.queue().opened()
            for (item in items) b.assertOpens(item, "replace $replace")
            ms += 1000
            if (replace) assertIs<VaultSyncOutcome.Revoked>(a.sync.run(a.vault)) else a.full()
            for (item in items) a.assertOpens(item, "replace $replace")
        }
    }

    @Test
    fun aFavouriteAndItsAlbumComeBack() {
        a = Phone("A").begins()
        val photo = a.add(BIG)
        val album = a.vault.createAlbum("Summer", ms)
        a.vault.addToAlbum(album.id, listOf(photo.id))
        a.vault.setAlbumCover(album.id, photo.id)
        a.vault.setFavourite(photo.id, true)
        a.full()
        val b = Phone("B")
        b.joins(b.asks().also { q -> WhatKind.entries.forEach { q.tick(it, false) } }.chosen())
        fun check() {
            val item = b.vault.manifest.items.single()
            assertTrue(item.favourite)
            assertEquals(listOf(album.id), item.albumIds)
            assertEquals(photo.id, b.vault.manifest.albums.single { it.id == album.id }.coverItemId)
        }
        check()
        b.queue().opened()
        check()
        assertTrue(b.hasPreview(photo) && !b.has(photo) && b.listed(photo), "only the previews were wanted")
    }

    // ---- A set that another phone is about to delete (§26.14) ------------------------------------------------------------------

    private fun phonesBesideA() = drive.files.keys.mapNotNull(SyncNames::deviceFolder).toSet() - a.vault.manifest.sync!!.deviceId

    @Test
    fun nobodyJoinsASetThatIsBeingDeletedWithItsFilesOnlyThere() {
        a = Phone("A").begins()
        val items = listOf(a.add(BIG), a.add(SMALL))
        a.full()
        val b = Phone("B")
        val choice = b.asks().also { it.choose(WhatPeriod.Everything) }.chosen()
        assertEquals(DriveDeleteAnswer.Marked, a.marksTheSet())
        assertFailsWith<SetIsBeingDeletedException> { b.asks() }
        assertFailsWith<SetIsBeingDeletedException> { b.joins(choice) }
        assertFalse(VaultStoreV2(b.all).exists() || b.bundles.hasWanted())
        assertEquals(emptySet(), phonesBesideA())
        // A may never come to it, so the way with every file first stays open. Then A's job runs.
        val c = Phone("C")
        c.vault = TestVaultsV2.phrase().use { p ->
            c.opensTheSet { source ->
                VaultStoreV2(c.all).joinFromSet(
                    drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice("C", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                )
            }
        }.first
        drive.files.clear()
        for (item in items) c.assertOpens(item)
    }

    @Test
    fun aJoinAndADeleteAtTheSameMomentSeeEachOther() {
        for (moment in listOf("before the note", "before the note, and its job ran", "after the note")) {
            drive.files.clear()
            a = Phone("A").begins()
            val items = listOf(a.add(BIG), a.add(SMALL))
            a.full()
            val b = Phone("B")
            val choice = b.asks().also { it.choose(WhatPeriod.Everything) }.chosen()
            var answer: DriveDeleteAnswer? = null
            val meanwhile = { call: String, name: String ->
                if (call == "write" && name.endsWith("/info") && answer == null) {
                    answer = DriveDeleteAnswer.Unreached
                    answer = a.marksTheSet()
                    if (moment.endsWith("ran")) drive.files.clear()
                }
            }
            if (moment.startsWith("before")) drive.before = meanwhile else drive.after = meanwhile
            val joined = runCatching { b.joins(choice) }
            drive.before = { _, _ -> }
            drive.after = { _, _ -> }
            if (moment.startsWith("before")) {
                assertEquals<DriveDeleteAnswer?>(DriveDeleteAnswer.Marked, answer, moment)
                assertIs<SetIsBeingDeletedException>(joined.exceptionOrNull(), moment)
                assertFalse(VaultStoreV2(b.all).exists() || b.bundles.hasWanted(), moment)
                assertEquals(emptySet(), phonesBesideA(), "$moment: its note is gone again")
            } else {
                joined.getOrThrow()
                assertIs<InTheWay.ReliedOn>(assertIs<DriveDeleteAnswer.No>(answer).because.single())
                b.queue().opened()
                for (item in items) b.assertOpens(item, moment)
            }
        }
    }

    // ---- Stops -------------------------------------------------------------------------------------------------------

    /** The process ends at any write from the join to the last file. Whatever is on the disk then opens with the PIN, and all that was wanted comes; or there is no vault yet. */
    @Test
    fun aStopAnywhereGoesOnWithoutTheWords() {
        a = Phone("A").begins()
        val items = listOf(a.add(BIG), a.add(SMALL), a.add(SMALL, ItemV2.MEDIA_NOTE))
        a.full()
        val there = LinkedHashMap(drive.files)

        fun run(stopAt: Int?): Pair<Int, MemoryFileSystem> {
            drive.files.clear()
            drive.files.putAll(there)
            val disk = MemoryFileSystem()
            var frozen: MemoryFileSystem? = null
            val fs = CrashingFileSystem(disk, stopAt) { frozen = disk.copy(); throw SimulatedCrash() }
            val b = Phone("B", fs)
            try {
                b.joins()
                b.queue().opened()
            } catch (e: SimulatedCrash) {
                // What was caught on the way and went on never happened: the disk is the one of that moment.
            }
            return fs.steps to (frozen ?: disk)
        }
        val steps = run(null).first
        var vaults = 0
        for (stop in 1..steps step 4) {
            val disk = run(stop).second
            VaultStoreV2(disk).launchSweep()
            if (!VaultStoreV2(disk).exists()) {
                assertTrue(vaults == 0, "stop $stop: once there is a vault it stays")
                continue
            }
            vaults++
            val b = Phone("B", disk)
            b.unlock()
            assertEquals(ACCOUNT, b.states.read().drive?.account, "stop $stop: Drive backup is on")
            b.queue().opened()
            for (item in items) b.assertOpens(item, "stop $stop")
            assertFalse(b.bundles.hasWanted(), "stop $stop")
            b.vault.lock()
        }
        assertTrue(vaults > 5)
    }

    /** Wanted by a vault that joined, with Drive backup turned off on purpose, is nothing: no unlock turns it on again. */
    @Test
    fun driveOffIsNoRestoreCutShort() {
        a = Phone("A").begins()
        a.add(BIG)
        a.full()
        val b = Phone("B")
        b.joins()
        val since = b.arriving.moment()
        assertTrue(b.arriving.append("0".repeat(32) + ".blob", 0, ByteArray(10), since))
        val m = model(b)
        m.turnDriveOff(deleteFromDrive = false)
        m.goOnWithout()
        assertNull(b.states.read().drive)
        assertFalse(b.bundles.hasWanted() || b.all.exists("vault/arriving"))
        assertFalse(b.arriving.append("0".repeat(32) + ".blob", 0, ByteArray(10), since), "a job that is still at it keeps nothing")
        b.lock()
        b.unlock()
        assertNull(b.states.read().drive)
    }

    // ---- After the app was closed ---------------------------------------------------------------------------------------

    @Test
    fun theJobGoesOnWithTheQueueWhereItWas() {
        a = Phone("A").begins()
        val large = a.add(HUGE)
        val photo = a.add(SMALL)
        a.full()
        val b = Phone("B")
        b.joins()
        b.full()
        // While open it is cut off in the middle of the large file.
        val name = SyncNames.blob(large.id)
        drive.before = { call, n -> if (call == "readRange" && n == name && drive.parts.last().second > 0) throw DestinationException(Problem.UNREACHABLE) }
        b.queue().opened()
        assertEquals(DownloadState.WaitsForInternet, b.shown.last())
        assertEquals(PART, b.arriving.size(name))
        b.assertOpens(photo)
        assertEquals(listOf(name), b.bundles.readWanted()!!.names)
        b.lock()
        assertTrue(downloadsWait(b.states, b.bundles, cloudItems = true) && driveJobHasWork(b.states, b.bundles))
        assertFalse(downloadsWait(b.states, b.bundles, cloudItems = false))

        drive.before = { _, _ -> }
        drive.parts.clear()
        assertTrue(b.job() in setOf(RunOutcome.SENT, RunOutcome.LOOKED))
        assertEquals(listOf(name to PART), drive.parts.filter { it.first == name }, "only the rest is asked for")
        assertEquals(sealed(HUGE), b.arriving.size(name))
        assertFalse(b.bundles.hasWanted())
        assertFalse(b.has(large), "a job has no key to look at it")
        drive.parts.clear()
        b.job()
        assertEquals(emptyList(), drive.parts.filter { it.first == name }, "it is not fetched twice")

        b.unlock()
        b.opens()
        offline { b.queue().opened() }
        b.assertOpens(large)
        assertFalse(b.all.exists("vault/arriving"))
    }

    /** Closed before any sync, right after the restore, or after one that was stopped before it wrote that Drive backup is on: the job goes on all the same. */
    @Test
    fun theJobGoesOnRightAfterTheRestore() {
        for (cutShort in listOf(false, true)) {
            drive.files.clear()
            a = Phone("A").begins()
            val items = listOf(a.add(BIG), a.add(SMALL), a.add(SMALL, ItemV2.MEDIA_NOTE))
            a.full()
            val b = Phone("B")
            b.joins()
            if (cutShort) {
                b.vault.lock()
                b.states.delete()
                b.bundles.forgetBundle()
                b.unlock()
            }
            assertEquals(ACCOUNT to true, b.states.read().drive?.let { it.account to it.synced })
            val me = b.vault.activeSync!!.deviceId
            b.lock()
            drive.parts.clear()
            assertTrue(b.job() in setOf(RunOutcome.SENT, RunOutcome.LOOKED), "cut short: $cutShort")
            assertFalse(b.bundles.hasWanted())
            assertTrue(SyncNames.seen(me) in drive.files, "and the other phone hears what this one has read")
            b.unlock()
            offline {
                val opening = assertNotNull(b.sync.openFromLists(b.vault) {})
                assertTrue(opening.merged)
                assertNull(opening.fullSync, "its place in the set is finished: no sync has to come first")
                b.queue().opened()
            }
            for (item in items) {
                b.assertOpens(item, "cut short: $cutShort")
                assertTrue(b.hasPreview(item))
            }
        }
    }

    /** The queue is all the job's: the vault was closed right after the first sync. */
    @Test
    fun theJobBringsPreviewsSmallAndLargeFiles() {
        a = Phone("A").begins()
        val items = listOf(a.add(BIG), a.add(SMALL), a.add(SMALL, ItemV2.MEDIA_NOTE))
        a.full()
        val b = Phone("B")
        b.joins()
        b.full()
        b.lock()
        drive.parts.clear()
        assertTrue(b.job() in setOf(RunOutcome.SENT, RunOutcome.LOOKED))
        assertFalse(b.bundles.hasWanted())
        b.unlock()
        b.opens()
        offline { b.queue().opened() }
        for (item in items) {
            b.assertOpens(item)
            assertTrue(b.hasPreview(item))
        }
    }

    @Test
    fun whatIsNotWhatDriveHasIsNeverTakenIn() {
        a = Phone("A").begins()
        val large = a.add(HUGE)
        a.full()
        val b = Phone("B")
        b.joins()
        b.full()
        val name = SyncNames.blob(large.id)
        val sha = shaOf(drive.files.getValue(name))
        // Half of a file that was changed on the way, or by a failing disk: Drive's SHA-256 says so, and it goes.
        val damaged = drive.files.getValue(name).copyOf(PART.toInt()).also { it[1_000_000] = (it[1_000_000] + 1).toByte() }
        assertTrue(b.arriving.append(name, 0, damaged, b.arriving.moment()))
        b.queue().opened()
        assertFalse(b.has(large))
        assertEquals(0L, b.arriving.size(name))
        assertEquals(listOf(name), b.bundles.readWanted()!!.names, "it is asked for again")
        b.queue().opened()
        b.assertOpens(large)
        assertEquals(sha, shaOf(b.all.readBytes("vault/files/$name")))

        // Drive gives no SHA-256, and what it has does not open: it is not asked for on and on, and the item stays on the list.
        val c = Phone("C")
        drive.givesSha = false
        drive.files[name] = drive.files.getValue(name).copyOf().also { it[2_000_000] = (it[2_000_000] + 1).toByte() }
        c.joins()
        c.queue().opened()
        assertTrue(c.listed(large) && !c.has(large))
        assertFalse(c.bundles.hasWanted() || c.all.exists("vault/arriving"))
    }

    // ---- Room, Wi-Fi, stop -------------------------------------------------------------------------------------------------

    @Test
    fun theQueueLeavesATenthOfThePhoneFree() {
        a = Phone("A").begins()
        val large = a.add(BIG)
        a.full()
        val disk = MemoryFileSystem()
        val b = Phone("B", disk)
        b.joins()
        disk.total = 1_000_000_000
        disk.usable = 100_000_000 + preview
        val q = b.queue()
        q.opened()
        assertTrue(b.hasPreview(large))
        assertFalse(b.has(large))
        assertEquals(DownloadState.NoSpace(needed = sealed(BIG) + 100_000_000, free = 100_000_000 + preview), q.state)
        assertEquals(emptyList(), disk.list("vault/arriving"))
        // Nor does the job.
        b.full()
        b.lock()
        b.job()
        assertEquals(emptyList(), disk.list("vault/arriving"))
        assertTrue(b.bundles.hasWanted())
        disk.usable = 100_000_000 + sealed(BIG)
        b.job()
        assertEquals(sealed(BIG), b.arriving.size(SyncNames.blob(large.id)), "to the byte")
    }

    /** Nobody tells the queue that the owner made room: it looks by itself now and then, at the phone alone. */
    @Test
    fun aFullQueueGoesOnOnceThereIsRoom() {
        a = Phone("A").begins()
        val large = a.add(BIG)
        a.full()
        val disk = MemoryFileSystem()
        val b = Phone("B", disk)
        b.joins()
        disk.total = 1_000_000_000
        disk.usable = 100_000_000 + preview
        val due = ArrayDeque<Pair<Long, () -> Unit>>()
        val q = assertNotNull(DownloadQueue.of(b.vault, b.sync, b.bundles, b.arriving, b.states, worker = { it() }, main = { it() }, later = { after, task -> due += after to task }, on = true))
        q.opened()
        assertIs<DownloadState.NoSpace>(q.state)
        repeat(3) {
            val (after, look) = due.removeFirst()
            assertTrue(after >= 60_000 && due.isEmpty())
            offline { look() }
            assertIs<DownloadState.NoSpace>(q.state)
        }
        disk.usable = 100_000_000 + preview + sealed(BIG)
        due.removeFirst().second()
        assertEquals(DownloadState.Done, q.state)
        b.assertOpens(large)
        assertTrue(due.isEmpty())
    }

    @Test
    fun itWaitsForWifiAndStopEmptiesIt() {
        a = Phone("A").begins()
        val large = a.add(HUGE)
        a.full()
        val b = Phone("B")
        b.joins()
        b.wifi = false
        val q = b.queue()
        offline { q.opened() }
        assertEquals(DownloadState.WaitsForWifi, q.state)
        // It comes, and goes again in the middle of a file.
        b.wifi = true
        val name = SyncNames.blob(large.id)
        drive.before = { call, n -> if (call == "readRange" && n == name) b.wifi = false }
        q.wake()
        assertEquals(DownloadState.WaitsForWifi, q.state)
        // The part that was on its way when it went is not kept, or is: never half of one.
        assertTrue(b.arriving.size(name) in setOf(0L, PART))
        drive.before = { _, _ -> }
        q.stop()
        assertEquals(DownloadState.None, q.state)
        assertFalse(b.bundles.hasWanted() || b.all.exists("vault/arriving"))
        assertTrue(b.listed(large) && b.hasPreview(large))
        b.wifi = true
        offline { q.wake() }
        assertEquals(DownloadState.None, q.state)
    }

    // ---- What may take it, and what may not -----------------------------------------------------------------------------------

    @Test
    fun theLaunchSweepLeavesWhatIsArriving() {
        a = Phone("A").begins()
        a.vault.lock()
        val name = "ab".repeat(16) + ".blob"
        assertTrue(a.arriving.append(name, 0, ByteArray(500) { 1 }, a.arriving.moment()))
        VaultStoreV2(a.all).launchSweep()
        assertEquals(500L, a.arriving.size(name))
        assertFalse(a.arriving.append(name, 0, ByteArray(5), a.arriving.moment()), "only behind what is there")
        assertTrue(a.arriving.append(name, 500, ByteArray(5), a.arriving.moment()))
        assertEquals(listOf(name), a.arriving.names())
        // Nothing on the list names it: the next opening takes it away, and the folder with it.
        a.vault = TestVaultsV2.open(a.all)
        a.vault.sweepOrphans()
        assertEquals(505L, a.arriving.size(name))
        assertEquals(emptySet(), a.vault.takeInArrived(a.arriving, wanted = setOf(name), account = ACCOUNT).items)
        assertFalse(a.all.exists("vault/arriving"))
        // With no vault there it makes no folder: setup would take that for one.
        val empty = MemoryFileSystem()
        assertFalse(ArrivingFiles(empty).let { it.append(name, 0, ByteArray(5), it.moment()) })
        assertFalse(empty.exists("vault"))
    }

    /** The last wrong try comes while a job fetches: a file made in a folder that is just being deleted would stop the wipe halfway. */
    @Test
    fun anAutoWipeIsNotStoppedByAJobThatStillFetches() {
        val name = "ab".repeat(16) + ".blob"
        // A job that was at it before, and one that began since.
        for (began in listOf(false, true)) {
            drive.files.clear()
            a = Phone("A").begins()
            a.add()
            a.lock()
            val disk = a.all
            val since = a.arriving.moment()
            var wrote: Boolean? = null
            val fs = object : VaultFileSystem by disk {
                /** As on a phone: one thing after the other, here the index last, and it fails if a folder is not empty by then. */
                override fun deleteRecursively(path: String) {
                    if (path == "vault") {
                        for (folder in listOf("files", "thumbs", "tmp", "arriving")) disk.deleteRecursively("vault/$folder")
                        wrote = a.arriving.append(name, 0, ByteArray(10), if (began) a.arriving.moment() else since)
                        if (disk.isDirectory("vault/arriving")) throw java.io.IOException("could not delete everything")
                    }
                    disk.deleteRecursively(path)
                }
            }
            assertTrue(a.arriving.closedWhile { VaultEraser(fs, deleteKeys = {}).erase() })
            assertEquals<Boolean?>(false, wrote)
            assertFalse(disk.exists("vault") || disk.exists(VaultEraser.PENDING))
        }
        // One that could not even start changes nothing for the next job.
        drive.files.clear()
        a = Phone("A").begins()
        val stuck = object : VaultFileSystem by a.all {
            override fun writeDurably(path: String, bytes: ByteArray) = throw java.io.IOException("no room")
        }
        assertFalse(a.arriving.closedWhile { VaultEraser(stuck, deleteKeys = {}).erase() })
        assertTrue(a.arriving.append(name, 0, ByteArray(10), a.arriving.moment()))
    }

    @Test
    fun theDuressEraseTakesWhatIsArriving() {
        val duress = "4646".encodeToByteArray()
        a = Phone("A").begins()
        val whole = a.add()
        val cutOff = a.add()
        TestVaultsV2.otherPhrase().use { p -> a.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        a.vault.setDuressSecret(duress, TestVaultsV2.hardware)
        a.lock()
        a.all.createDirectories("vault/arriving")
        a.all.rename("vault/files/${SyncNames.blob(whole.id)}", "vault/arriving/${SyncNames.blob(whole.id)}")
        a.all.writeDurably("vault/arriving/${SyncNames.blob(cutOff.id)}", a.all.readBytes("vault/files/${SyncNames.blob(cutOff.id)}").copyOf(20))
        a.bundles.writeWanted(Wanted(ObjectId.of(ByteArray(16)), ByteArray(32), listOf(SyncNames.blob(cutOff.id))))
        val since = a.arriving.moment()

        TestVaultsV2.open(a.all, duress).use { v ->
            a.sets.afterUnlock(v)
            assertFalse(a.all.exists("backupset"), "what is wanted goes with the rest, at once")
            assertFalse(a.arriving.append(SyncNames.blob(cutOff.id), 20, ByteArray(5), since), "and no job goes on")
            v.continueDuressErase()
            val list = v.eraseList()
            for (item in listOf(whole, cutOff)) assertTrue("vault/arriving/${SyncNames.blob(item.id)}" in list.paths)
            assertTrue(list.run(a.all))
            assertEquals(emptyList(), a.all.list("vault/arriving"))
        }
        TestVaultsV2.open(a.all, TestVaultsV2.otherPin).use { v ->
            assertTrue(v.manifest.duressSpent)
            assertFalse(a.all.exists("vault/arriving"), "that it was there says something")
        }
    }

    @Test
    fun aDecoyGetsNoStateAtAll() {
        a = Phone("A").begins()
        a.add(BIG)
        a.full()
        val b = Phone("B")
        b.joins()
        TestVaultsV2.otherPhrase().use { p -> b.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val wanted = b.bundles.readWanted()!!.names
        assertNull(DownloadQueue.of(b.vault, b.sync, b.bundles, b.arriving, b.states, { it() }, { it() }, on = false), "nor anybody with the switch off")
        b.lock()
        TestVaultsV2.open(b.all, TestVaultsV2.otherPin).use { decoy ->
            b.sets.afterUnlock(decoy)
            b.sets.holdJoinedSet(decoy, b.states)
            assertNull(DownloadQueue.of(decoy, b.sync, b.bundles, b.arriving, b.states, { it() }, { it() }, on = true))
            assertNull(CloudOpen.of(decoy, b.sync, FolderHolds(b.sets, b.states) { _, _ -> null }, b.states, { it() }, { it() }, on = true))
            assertNull(cloudStanding(decoy, b.states.read(), null, owns = b.sets.owns(decoy), on = true))
            assertNull(b.sets.joinedAndWanting(decoy))
            assertEquals(OnlyThere(0, 0), decoy.onlyOnDrive(null) { true })
            val m = AutoBackupModel(decoy, b.sets, b.states, platform(b), { it() }, { it() }, cloudItems = true)
            m.refresh()
            m.turnDriveOff(deleteFromDrive = false)
            assertNull(m.cloudQuestion)
            b.sets.locked(decoy)
        }
        assertEquals(wanted, b.bundles.readWanted()!!.names)
        assertEquals(ACCOUNT, b.states.read().drive?.account)
    }

    // ---- The questions ---------------------------------------------------------------------------------------------------------

    private var askedForAll = 0
    private var signsInAs = ACCOUNT

    private fun platform(p: Phone) = object : AutoBackupPlatform {
        override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
        override fun probe(folder: PickedFolder) = true
        override fun release(treeUri: String) = Unit
        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(signsInAs)
        override fun revokeDrive(account: String) = Unit
        override fun schedule(state: AutoBackupState) = Unit
        override fun runNow(kind: DestinationKind) = Unit
        override fun cancel(kind: DestinationKind) = Unit
        override fun cancelAll() = Unit
        override fun askNotifications() = Unit
        override fun now() = ms
        override fun downloadAll(vault: UnlockedVaultV2) { askedForAll++ }
        override fun newSecretCheck(vault: UnlockedVaultV2) = com.cairnlabs.core.backup.auto.TestSecretCheck(p.all).of(vault)
        override fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) = then(p.sync.beforeDelete(vault, emptySet(), mark))
    }

    private fun model(p: Phone) = AutoBackupModel(p.vault, p.sets, p.states, platform(p), worker = { it() }, main = { it() }, cloudItems = true).also { it.refresh() }

    /** A phone with two of its items only on Drive, and one of them in Recently deleted. */
    private fun withTwoOnlyThere(): Pair<Phone, List<ItemV2>> {
        drive.files.clear()
        a = Phone("A").begins()
        val items = listOf(a.add(BIG), a.add(SMALL))
        a.vault.moveToRecentlyDeleted(listOf(items[1].id), ms)
        a.full()
        val b = Phone("B")
        b.joins(b.asks().also { q -> WhatKind.entries.forEach { q.tick(it, false) } }.chosen())
        b.full()
        return b to items
    }

    @Test
    fun turningOffSaysWhatIsOnlyThere() {
        val (b, items) = withTwoOnlyThere()
        val m = model(b)
        m.turnDriveOff(deleteFromDrive = false)
        val asked = CloudQuestion.TurningOff(2, sealed(BIG) + sealed(SMALL), fits = true)
        assertEquals(asked, m.cloudQuestion)
        assertFalse(m.busy)
        assertEquals(ACCOUNT, b.states.read().drive?.account, "nothing has begun")
        m.leaveQuestion()
        assertNull(m.cloudQuestion)
        m.turnDriveOff(deleteFromDrive = false)
        m.downloadFirst()
        assertEquals(1, askedForAll)
        assertNull(m.cloudQuestion)
        assertEquals(ACCOUNT, b.states.read().drive?.account)

        m.turnDriveOff(deleteFromDrive = false)
        m.goOnWithout()
        assertNull(b.states.read().drive)
        assertTrue(items.all { b.listed(it) }, "the list says where they are")
        assertFalse(b.bundles.hasWanted())
    }

    @Test
    fun withAllOfItHereNothingIsAsked() {
        val (b, items) = withTwoOnlyThere()
        b.queue().everything(alsoDeleted = true)
        for (item in items) b.assertOpens(item, "what is in Recently deleted too: the set could not go without")
        val m = model(b)
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(m.cloudQuestion)
        assertNull(b.states.read().drive)
    }

    @Test
    fun aDeleteIsRefusedWhileTheyAreOnlyThere() {
        val (b, _) = withTwoOnlyThere()
        val m = model(b)
        m.turnDriveOff(deleteFromDrive = true)
        assertEquals(2, assertIs<CloudQuestion.Deleting>(m.cloudQuestion).items)
        m.goOnWithout()
        assertIs<CloudQuestion.Deleting>(m.cloudQuestion, "that is no answer to it")
        assertEquals(false, b.states.read().drive?.deleting)
        m.leaveQuestion()
        assertNull(m.cloudQuestion)
    }

    /** Job 3's finding: a phone that has not heard of an item whose sender was removed since could delete the only copy. */
    @Test
    fun beforeASetGoesThisPhoneHearsWhatIsInIt() {
        val (b, _) = withTwoOnlyThere()
        b.queue().everything(alsoDeleted = true)
        val late = a.add(BIG)
        a.full()
        var marked = false
        val answer = assertIs<DriveDeleteAnswer.No>(b.sync.beforeDelete(b.vault, emptySet()) { marked = true })
        assertEquals(1, assertIs<InTheWay.OwnItems>(answer.because.single()).items)
        assertTrue(b.listed(late) && !marked)
        assertTrue(SyncNames.blob(late.id) in drive.files)
        // Through the page: it asks, with the item that it just heard of.
        val later = a.add(BIG)
        a.full()
        b.queue().everything()
        val another = a.add(SMALL)
        a.full()
        val m = model(b)
        m.turnDriveOff(deleteFromDrive = true)
        assertNull(m.cloudQuestion, "nothing that this phone knows of: the PIN, and then Drive is asked")
        m.deleteAsk.ask!!.submitCurrent(com.cairnlabs.core.crypto.SecretBytes.of(TestVaultsV2.pin))
        assertEquals(2, assertIs<CloudQuestion.Deleting>(m.cloudQuestion).items)
        assertTrue(b.listed(another) && b.listed(later) && !b.listed(late))
        // Drive does not answer: nothing is marked.
        drive.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        assertEquals(DriveDeleteAnswer.Unreached, b.sync.beforeDelete(b.vault, emptySet()) { marked = true })
        assertFalse(marked)
    }

    @Test
    fun anotherAccountIsAskedAboutFirst() {
        val (b, items) = withTwoOnlyThere()
        val m = model(b)
        signsInAs = "b@example.com"
        m.signInAgain()
        val asked = assertIs<CloudQuestion.OtherAccount>(m.cloudQuestion)
        assertEquals(listOf<Any?>(2, ACCOUNT, false), listOf(asked.items, asked.old, asked.rejoins))
        assertEquals(ACCOUNT, b.states.read().drive?.account)
        m.downloadFirst()
        assertEquals(1, askedForAll)
        assertEquals(ACCOUNT, b.states.read().drive?.account)
        m.signInAgain()
        m.goOnWithout()
        assertEquals("b@example.com", b.states.read().drive?.account)
        assertFalse(b.bundles.hasWanted())
        assertTrue(items.all { b.listed(it) })

        // Off, and then on for the account that has them: nothing to ask. For another one there is.
        val (c, _) = withTwoOnlyThere()
        val n = model(c)
        n.turnDriveOff(deleteFromDrive = false)
        n.goOnWithout()
        signsInAs = "b@example.com"
        n.turnDriveOn()
        n.confirmDriveNotice()
        n.askingQuality?.let { n.chooseQuality(com.cairnlabs.core.quality.PhotoQuality.ORIGINAL) }
        assertEquals(ACCOUNT, assertIs<CloudQuestion.OtherAccount>(n.cloudQuestion).old)
        assertNull(c.states.read().drive)
        n.leaveQuestion()
        signsInAs = ACCOUNT
        n.turnDriveOn()
        n.confirmDriveNotice()
        n.askingQuality?.let { n.chooseQuality(com.cairnlabs.core.quality.PhotoQuality.ORIGINAL) }
        assertNull(n.cloudQuestion)
        assertEquals(ACCOUNT, c.states.read().drive?.account)
    }

    private companion object {
        const val ACCOUNT = "a@example.com"
        const val DAY = 24L * 60 * 60 * 1000

        /** Comes by itself: sealed it has 64 KB. */
        const val SMALL = 2_000

        /** More than 128 KB, so it goes through `vault/arriving/`. */
        const val BIG = 200_000

        /** More than one part. */
        const val HUGE = 5_000_000
        const val PART = 4L * 1024 * 1024
    }
}
