package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.ChosenDownloads
import com.cairnlabs.core.backup.auto.CloudReason
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.LockedQueue
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.keepForDrive
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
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

/**
 * docs/PLAN_CLOUD_3.md, job 4: a chosen few come to this phone, and deleting one that is only in the backup. Phone A made the set; phone B joined it and has only the previews.
 * The phones are those of [NewPhoneTest], as far as they are needed here.
 */
class ChosenDownloadsTest {
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val drive = TestDrive()
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()
    private lateinit var a: Phone
    private val setId: ObjectId get() = a.vault.manifest.sync!!.setId

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String) {
        val all = MemoryFileSystem()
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

        fun full() {
            ms += 1000
            assertIs<VaultSyncOutcome.Synced>(sync.run(vault))
        }

        fun add(size: Int = SMALL, kind: Long = ItemV2.MEDIA_PHOTO): ItemV2 {
            ms += 1000
            val bytes = TestVaultsV2.content(size, seeds++)
            return vault.addItem(NewItemV2(kind, "image/jpeg", 0, ms, originalName = "$name$seeds"), TestVaultsV2.source(bytes), TestVaultsV2.content(300, seeds)).also { contents[it.id] = bytes }
        }

        /** As a new phone does, with nothing chosen but the previews, which then come. */
        fun joins(): Phone {
            ms += 1000
            vault = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                    VaultStoreV2(all).joinFromSet(
                        drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), false, now, asList = JoinAsList(ACCOUNT) {},
                    )
                }
            }.first
            states.write(AutoBackupState(drive = DriveDestinationState(ACCOUNT, itemsThere = vault.manifest.items.size, qualityAsked = true), sharesSet = true))
            isOpen()
            full()
            for (item in vault.manifest.items) all.writeDurably("vault/thumbs/${SyncNames.thumb(item.thumbId)}", drive.files.getValue(SyncNames.thumb(item.thumbId)))
            drive.parts.clear()
            return this
        }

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

        fun job() {
            ms += 1000
            BackupRun(
                DestinationKind.DRIVE, bundles, states, { _, _, _ -> ofTheCopier }, LocalPieces(all)::open, openSet = { _, _, _ -> drive }, vaultIsOpen = { false },
                lists = lists, cloudItems = true, queue = LockedQueue(bundles, arriving, all::usableSpace, all::totalSpace), now = now,
            ).run({ false }) { _, _ -> }
        }

        fun queue(): DownloadQueue = assertNotNull(DownloadQueue.of(vault, sync, bundles, arriving, states, worker = { it() }, main = { it() }, on = true))

        fun item(of: ItemV2) = vault.manifest.items.single { it.id == of.id }
        fun has(item: ItemV2) = all.exists("vault/files/${SyncNames.blob(item.id)}")
        fun listed(item: ItemV2) = item.id in vault.manifest.listedItems()
        fun wanted() = bundles.readWanted()?.names.orEmpty()

        fun assertOpens(item: ItemV2) {
            assertTrue(has(item) && !listed(item), "here, and off the list")
            assertContentEquals(contents.getValue(item.id), TestVaultsV2.readAll(vault, item(item)))
        }

        fun assertAway(vararg items: ItemV2) = items.forEach { assertTrue(listed(it) && !has(it)) }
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

    private fun blob(item: ItemV2) = SyncNames.blob(item.id)

    /** The files that were asked for, each as often as it was begun. */
    private fun begun(): List<String> = drive.parts.filter { it.second == 0L && SyncNames.PIECE.matches(it.first) }.map { it.first }
    private fun sealed(size: Int) = ContainerV2.containerSize(ItemKind.BLOB, size.toLong())

    private fun withFour(size: Int = SMALL, besides: Int = 0): Pair<Phone, List<ItemV2>> {
        a = Phone("A").begins()
        repeat(besides) { a.add(size) }
        val items = listOf(a.add(size), a.add(size, ItemV2.MEDIA_FILE), a.add(size), a.add(size))
        a.full()
        val b = Phone("B").joins()
        b.assertAway(*items.toTypedArray())
        assertEquals(emptyList(), b.wanted())
        return b to items
    }

    @Test
    fun aChosenFewComeDown() {
        val (b, items) = withFour()
        val (w, x, y, z) = items
        val q = b.queue()
        assertNull(q.chosen)
        q.these(listOf(w, y))
        assertEquals(ChosenDownloads(coming = 2, here = 0, notPossible = emptyList()), q.chosen)
        assertEquals(DownloadState.Done, q.state)
        b.assertOpens(w)
        b.assertOpens(y)
        b.assertAway(x, z)
        assertEquals(listOf(blob(w), blob(y)), begun(), "nothing else")
        // A large one, by the same way.
        val large = a.add(BIG)
        a.full()
        b.full()
        q.these(listOf(large, w))
        assertEquals(ChosenDownloads(1, 1, emptyList()), q.chosen)
        b.assertOpens(large)
        assertFalse(b.bundles.hasWanted() || b.all.exists("vault/arriving"))
    }

    @Test
    fun chosenTwiceComesOnce() {
        val (b, items) = withFour()
        val (w, x, y, z) = items
        val q = b.queue()
        b.wifi = false
        offline {
            q.these(listOf(w, w))
            assertEquals(1, q.chosen?.coming)
            q.these(listOf(x, w))
            assertEquals(2, q.chosen?.coming)
        }
        assertEquals(DownloadState.WaitsForWifi, q.state)
        assertEquals(listOf(blob(w), blob(x)), b.wanted(), "behind what is wanted already, each once")
        b.wifi = true
        q.wake()
        assertEquals(DownloadState.Done, q.state)
        assertEquals(listOf(blob(w), blob(x)), begun())
        offline { q.these(listOf(w, x)) }
        assertEquals(ChosenDownloads(0, 2, emptyList()), q.chosen)
        b.assertAway(y, z)
    }

    /** What is chosen goes behind what a restore still wants, and takes nothing of it away. */
    @Test
    fun theRestIsStillWanted() {
        val (b, items) = withFour()
        val (w, x, y, _) = items
        b.wifi = false
        val q = b.queue()
        q.everything()
        val all = b.wanted()
        assertEquals(4, all.size)
        q.these(listOf(w, x))
        assertEquals(all, b.wanted())
        q.stop()
        b.bundles.changeWanted(setId, ACCOUNT) { listOf(blob(y)) }
        q.these(listOf(w))
        assertEquals(listOf(blob(y), blob(w)), b.wanted())
        b.wifi = true
        q.wake()
        b.assertOpens(w)
        b.assertOpens(y)
    }

    /** docs/PLAN_CLOUD_3.md, job 5: chosen while the set had only its smaller copy. The original is there by the time it comes, so that one comes, and it is not forgotten. */
    @Test
    fun whatIsWantedFollowsTheFormThatTheSetHas() {
        val (b, items) = withFour(BIG)
        val (w, x) = items
        // As if the set had had a smaller copy of the first until now.
        val copy = DriveCopy(ObjectId.random(), PhotoQuality.SAVER.level, SMALL.toLong(), 20, 15)
        b.vault.commitIndex(
            b.vault.manifest.let { m -> m.copy(generation = m.generation + 1, backupOnly = m.backupOnly.map { h -> h.copy(items = h.items.map { if (it.id == w.id) HeldItem(w.id, copy) else it }) }) },
            recordSync = false,
        )
        b.wifi = false
        val q = b.queue()
        offline { q.these(listOf(x, w)) }
        assertEquals(listOf(blob(x), SyncNames.blob(copy.id)), b.wanted())
        b.wifi = true
        b.full()
        assertEquals(listOf(blob(x), blob(w)), b.wanted())
        q.wake()
        assertEquals(DownloadState.Done, q.state)
        b.assertOpens(w)
        b.assertOpens(x)
    }

    /** The same, and a job had brought the smaller copy already: whole, waiting to be taken in, and wanted no more. */
    @Test
    fun whatAJobBroughtInTheOldFormIsWantedInTheNewOne() {
        val (b, items) = withFour(BIG)
        val w = items[0]
        val copy = DriveCopy(ObjectId.random(), PhotoQuality.SAVER.level, SMALL.toLong(), 20, 15)
        b.vault.commitIndex(
            b.vault.manifest.let { m -> m.copy(generation = m.generation + 1, backupOnly = m.backupOnly.map { h -> h.copy(items = h.items.map { if (it.id == w.id) HeldItem(w.id, copy) else it }) }) },
            recordSync = false,
        )
        // One that opens: only the original on the set keeps it from being taken in.
        val whole = MemorySink().also { sink ->
            ContainerV2Writer(sink, ItemKind.BLOB, ContainerContext.Vault(b.vault.vaultId, b.vault.area), copy.id.toByteArray(), KeyRegionSealer.Wrapped(b.vault.keys.fileKey)).apply { write(TestVaultsV2.content(SMALL, 77)); finish() }
        }.toByteArray()
        assertEquals(sealed(SMALL), whole.size.toLong())
        assertTrue(ArrivingFiles(b.all).let { it.append(SyncNames.blob(copy.id), 0, whole, it.moment()) })
        assertEquals(emptyList(), b.wanted())
        b.full()
        assertEquals(listOf(blob(w)), b.wanted())
        val q = b.queue()
        q.wake()
        b.assertOpens(w)
        assertFalse(b.all.exists("vault/arriving/${SyncNames.blob(copy.id)}"))
    }

    /** The same, and the sync says it while the queue looks at the file that came: between its look at the index and the save. */
    @Test
    fun whatTheListSaysMeanwhileCounts() {
        val (b, items) = withFour(BIG)
        val w = items[0]
        val copy = DriveCopy(ObjectId.random(), PhotoQuality.SAVER.level, SMALL.toLong(), 20, 15)
        val name = SyncNames.blob(copy.id)
        fun names(form: DriveCopy?) = b.vault.change {
            b.vault.commitIndex(
                b.vault.manifest.let { m ->
                    val s = m.sync!!
                    m.copy(
                        generation = m.generation + 1,
                        backupOnly = m.backupOnly.map { h -> h.copy(items = h.items.map { if (it.id == w.id) HeldItem(w.id, form) else it }) },
                        sync = s.copy(meta = s.meta.copy(items = s.meta.items.map { if (it.id == w.id) it.copy(driveCopy = form) else it })),
                    )
                },
                recordSync = false,
            )
        }
        names(copy)
        val whole = MemorySink().also { sink ->
            ContainerV2Writer(sink, ItemKind.BLOB, ContainerContext.Vault(b.vault.vaultId, b.vault.area), copy.id.toByteArray(), KeyRegionSealer.Wrapped(b.vault.keys.fileKey)).apply { write(TestVaultsV2.content(SMALL, 77)); finish() }
        }.toByteArray()
        val arriving = ArrivingFiles(b.all)
        assertTrue(arriving.append(name, 0, whole, arriving.moment()))
        var asked = 0
        val took = b.vault.takeInArrived(arriving, setOf(name), ACCOUNT, ask = { if (++asked == 2) names(null) })
        assertTrue(asked >= 2)
        assertEquals(emptySet(), took.items)
        assertFalse(b.all.exists("vault/arriving/$name"))
        assertNull(b.vault.manifest.sync!!.meta.item(w.id)?.driveCopy)
        assertTrue(w.id in b.vault.manifest.listedItems())
        // While nothing else is said, it comes in.
        names(copy)
        assertTrue(arriving.append(name, 0, whole, arriving.moment()))
        assertEquals(setOf(w.id), b.vault.takeInArrived(arriving, setOf(name), ACCOUNT).items)
    }

    @Test
    fun noSpaceSaysSoBeforeItStarts() {
        val (b, items) = withFour(BIG)
        val (w, x, y, _) = items
        val q = b.queue()
        b.all.total = 1_000_000_000
        b.all.usable = 100_000_000 + 2 * sealed(BIG) - 1
        offline { q.these(listOf(w, x)) }
        val said = ChosenDownloads(0, 0, emptyList(), DownloadState.NoSpace(needed = 2 * sealed(BIG) + 100_000_000, free = b.all.usable))
        assertEquals(said, q.chosen)
        assertFalse(b.bundles.hasWanted())
        assertEquals(DownloadState.None, q.state)
        // What is on its way already needs its room too.
        b.wifi = false
        q.these(listOf(w))
        assertEquals(1, q.chosen?.coming)
        q.these(listOf(y))
        assertEquals(said, q.chosen)
        assertEquals(listOf(blob(w)), b.wanted(), "that one still comes")
        // To the byte.
        b.all.usable++
        q.these(listOf(y))
        assertNull(q.chosen?.noSpace)
        assertEquals(listOf(blob(w), blob(y)), b.wanted())
        // And the part of a file that is here takes none.
        q.stop()
        q.these(listOf(w))
        b.arriving.append(blob(w), 0, drive.files.getValue(blob(w)).copyOf(1_000), b.arriving.moment())
        b.all.usable -= 1_000
        q.these(listOf(y))
        assertEquals(1, q.chosen?.coming)
    }

    /** Never passed over in silence, and the others come all the same. */
    @Test
    fun anotherAccountsItemIsSaidBack() {
        val (b, items) = withFour()
        val (w, x, y, z) = items
        val v = b.vault
        v.change {
            val held = v.manifest.backupOnly.single().items.associateBy { it.id }
            fun hold(kind: Long, place: String?, item: ItemV2) = BackupHold(kind, if (item === w) setId else ObjectId.random(), place, listOf(held.getValue(item.id)))
            v.commitIndex(
                v.manifest.copy(
                    generation = v.manifest.generation + 1,
                    backupOnly = listOf(hold(BackupHold.DRIVE, ACCOUNT, w), hold(BackupHold.DRIVE, OTHER, x), hold(BackupHold.FOLDER, TREE, y)),
                ),
                recordSync = false,
            )
        }
        fun ItemV2.why(q: DownloadQueue) = q.chosen!!.notPossible.single { it.item.id == id }.why
        val q = b.queue()
        val gone = a.add()
        q.these(listOf(w, x, y, z, gone))
        assertEquals(1, q.chosen?.coming)
        assertEquals(listOf(x, y, z, gone).map { it.id }, q.chosen?.notPossible?.map { it.item.id })
        assertEquals(CloudReason.OtherAccount(OTHER), x.why(q))
        assertEquals(CloudReason.FolderNotReachable(null), y.why(q))
        assertEquals(CloudReason.NotHereYet, z.why(q), "heard of, and in no backup by the list")
        assertEquals(CloudReason.Nowhere, gone.why(q))
        b.assertOpens(w)
        assertFalse(b.bundles.hasWanted())
        // The folder that is on is named.
        b.states.update { it.copy(folder = FolderDestinationState(TREE, "USB")) }
        offline { q.these(listOf(y)) }
        assertEquals(CloudReason.FolderNotReachable("USB"), y.why(q))
        // Signed out of the account, and off.
        b.states.update { it.copy(drive = it.drive!!.copy(account = "")) }
        offline { q.these(listOf(x)) }
        assertEquals(CloudReason.SignIn(OTHER), x.why(q))
        b.states.update { it.copy(drive = null) }
        offline { q.these(listOf(x, w)) }
        assertEquals(CloudReason.DriveOff, x.why(q))
        assertEquals(1, q.chosen?.here)
        assertFalse(b.bundles.hasWanted())
    }

    @Test
    fun stopKeepsWhatCame() {
        val (b, items) = withFour(BIG)
        val (w, x, y, z) = items
        val q = b.queue()
        drive.before = { call, name -> if (call == "readRange" && name == blob(y)) q.stop() }
        q.these(listOf(w, x, y))
        drive.before = { _, _ -> }
        assertEquals(DownloadState.Done, q.state, "what had come is in the vault")
        assertNull(q.chosen)
        b.assertOpens(w)
        b.assertOpens(x)
        b.assertAway(y, z)
        assertFalse(b.bundles.hasWanted() || b.all.exists("vault/arriving"))
        offline { q.wake() }
        b.assertAway(y, z)
    }

    @Test
    fun itGoesOnAfterALock() {
        val (b, items) = withFour()
        val (w, x) = items
        b.wifi = false
        val q = b.queue()
        q.these(listOf(w, x))
        b.lock()
        assertNull(q.chosen)
        q.these(items)
        assertEquals(listOf(blob(w), blob(x)), b.wanted(), "nothing more once it is locked")
        b.wifi = true
        b.job()
        b.unlock()
        offline {
            assertNotNull(b.sync.openFromLists(b.vault) {})
            b.queue().opened()
        }
        b.assertOpens(w)
        b.assertOpens(x)
        b.assertAway(items[2], items[3])
    }

    /** Delete everywhere is the delete of today: without its file here, an item goes from every phone and from Drive, and can be put back until then. */
    @Test
    fun aDeletedCloudItemCanBeBroughtBack() {
        // With so many more that two are no big delete, which the other phone's owner would be asked about.
        val (b, items) = withFour(besides = 20)
        val (w, x) = items
        // Undo.
        b.vault.moveToRecentlyDeleted(listOf(w.id, x.id), ++ms)
        assertEquals(setOf(w.id, x.id), b.vault.recentlyDeleted.map { it.id }.toSet())
        b.vault.undoDelete(listOf(w.id, x.id), ++ms)
        b.assertAway(w, x)
        assertEquals(24, b.vault.items.size)
        // Recently deleted, heard of by the other phone, and put back from there.
        b.vault.moveToRecentlyDeleted(listOf(w.id, x.id), ++ms)
        b.full()
        a.full()
        assertEquals(setOf(w.id, x.id), a.vault.recentlyDeleted.map { it.id }.toSet())
        b.vault.restore(listOf(w.id))
        b.full()
        a.full()
        assertEquals(setOf(x.id), a.vault.recentlyDeleted.map { it.id }.toSet())
        b.assertAway(w)
        b.queue().these(listOf(b.item(w)))
        b.assertOpens(w)
        // For good.
        b.vault.deleteForGood(x.id)
        repeat(3) {
            b.full()
            a.full()
        }
        for (phone in listOf(a, b)) {
            assertTrue(phone.vault.manifest.items.none { it.id == x.id }, phone.name)
            assertFalse(phone.has(x) || phone.listed(x), phone.name)
        }
        assertFalse(blob(x) in drive.files || SyncNames.thumb(x.thumbId) in drive.files, "and from Drive")
        assertTrue(blob(w) in drive.files)
    }

    /** The wish could not be written down: said, not swallowed, and what was wanted before is wanted still. */
    @Test
    fun aWishThatCannotBeSavedIsSaidBack() {
        val (b, items) = withFour()
        b.wifi = false
        b.queue().these(listOf(items[0]))
        val broken = BackupSetStore(CrashingFileSystem(b.all, crashAtStep = 1))
        val q = assertNotNull(DownloadQueue.of(b.vault, b.sync, broken, b.arriving, b.states, worker = { it() }, main = { it() }, on = true))
        q.these(listOf(items[1]))
        assertEquals(ChosenDownloads(0, 0, emptyList(), failed = true), q.chosen)
        assertEquals(listOf(blob(items[0])), b.wanted())
    }

    @Test
    fun aDecoyHasNoQueueToChooseFor() {
        val (b, _) = withFour()
        TestVaultsV2.otherPhrase().use { p -> b.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        b.lock()
        TestVaultsV2.open(b.all, TestVaultsV2.otherPin).use { decoy ->
            b.sets.afterUnlock(decoy)
            assertNull(DownloadQueue.of(decoy, b.sync, b.bundles, b.arriving, b.states, worker = { it() }, main = { it() }, on = true))
        }
    }

    private companion object {
        const val ACCOUNT = "a@example.com"
        const val OTHER = "b@example.com"
        const val TREE = "content://tree/1"
        const val SMALL = 2_000
        const val BIG = 3_000_000
    }
}
