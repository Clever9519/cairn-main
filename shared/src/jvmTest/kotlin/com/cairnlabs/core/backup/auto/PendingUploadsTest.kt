package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.driveCount
import com.cairnlabs.core.engine.v2.isBeforeFirstPush
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ACCOUNT = "a@example.com"
private const val TREE = "content://tree/1"

/** Cloud storage step 1c: which photos and videos of the grid are still to be backed up. */
class PendingUploadsTest {
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)
    private val sets = BackupSets(bundles, clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false })
    private val drive = TestDrive()
    private val folders = HashMap<String, TestFolder>()
    private fun folder(id: ByteArray) = folders.getOrPut(id.joinToString("") { "%02x".format(it) }) { TestFolder() }
    private val holds = FolderHolds(sets, states) { _, id -> folder(id) }
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(TestVaultsV2.content(500, 8), null, 2048, 1536) }
    private val sync = DeviceSync(sets, states, { _, _, goOn -> if (goOn()) drive else null }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now, copies = maker)
    private val disk = MemoryFileSystem()

    /** What asks about the folder, held until the test answers it when [hold] is set. */
    private var asks = 0
    private var hold = false
    private var held: (() -> Unit)? = null

    private val platform = object : AutoBackupPlatform {
        override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
        override fun probe(folder: PickedFolder) = true
        override fun release(treeUri: String) = Unit
        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
        override fun revokeDrive(account: String) = Unit
        override fun schedule(state: AutoBackupState) = Unit
        override fun runNow(kind: DestinationKind) = Unit
        override fun cancel(kind: DestinationKind) = Unit
        override fun cancelAll() = Unit
        override fun askNotifications() = Unit
        override fun now() = ms
        override fun filesInFolder(vault: UnlockedVaultV2, setId: ObjectId, then: (Set<ObjectId>?) -> Unit) {
            asks++
            val answer = { then(runCatching { holds.filesThere(vault, setId) }.getOrNull()) }
            if (hold) held = answer else answer()
        }
    }

    private var open: UnlockedVaultV2? = null
    private lateinit var uploads: PendingUploads
    private val vault get() = open!!

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun tearDown() { open?.lock() }

    private fun use(v: UnlockedVaultV2) {
        open = v
        v.syncClock = now
        sets.afterUnlock(v)
        uploads = PendingUploads(v, sets, states, platform, worker = { it() }, main = { it() })
    }

    private var seeds = 1

    /** How a JPEG begins: a repair tells a photo by it. */
    private val jpeg = byteArrayOf(-1, 0xD8.toByte(), -1, 0xE0.toByte())

    private fun add(type: Long = ItemV2.MEDIA_PHOTO, on: UnlockedVaultV2 = vault): ObjectId {
        ms += 1000
        val mime = if (type == ItemV2.MEDIA_VIDEO) "video/mp4" else "image/jpeg"
        return on.addItem(NewItemV2(type, mime, 1, ms, width = 4000, height = 3000), TestVaultsV2.source(jpeg + TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(90)).id
    }

    private fun lock() {
        ms += 1000
        val v = vault
        val task = sets.sealAtLock(v)
        val box = sets.outboxAtLock(v)
        v.lock()
        uploads.locked()
        task?.invoke()
        box?.invoke()
        sets.locked(v)
    }

    private fun unlock() { ms += 1000; use(TestVaultsV2.open(disk)) }

    /** What the grid shows: as many looks as it takes, as the seconds go by. */
    private fun shown(): Set<ObjectId> {
        repeat(3) { uploads.look() }
        return uploads.items
    }

    private fun folderRun(): RunOutcome {
        ms += 1000
        return BackupRun(DestinationKind.FOLDER, bundles, states, { s, id, _ -> s.folder?.let { folder(id) } }, LocalPieces(disk)::open, { sets.bundleIsBehind() }, now = now).run({ false }) { _, _ -> }
    }

    private fun driveJob(stop: () -> Boolean = { false }) = BackupRun(
        DestinationKind.DRIVE, bundles, states,
        { s, _, _ ->
            if (s.drive == null) null else object : com.cairnlabs.core.backup.set.BackupDestination {
                override fun list(): Set<String> = drive.list().keys
                override fun put(name: String, piece: com.cairnlabs.core.io.RandomAccessSource) = drive.upload(name, piece)
                override fun putHead(head: com.cairnlabs.core.io.RandomAccessSource) = drive.write(SyncNames.HEAD, ByteArray(head.size.toInt()).also { head.readFully(0, it, 0, it.size) })
                override fun delete(name: String) = drive.delete(name)
            }
        },
        LocalPieces(disk)::open, openSet = { _, _, _ -> drive }, vaultIsOpen = { false }, now = now,
    ).run(stop) { _, _ -> }

    private fun turnFolderOn() {
        if (sets.setIdHex() == null) sets.startSet(vault) else sets.sealNow(vault)
        states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
    }

    private fun turnDriveOn(quality: PhotoQuality = PhotoQuality.ORIGINAL) {
        if (sets.setIdHex() == null) sets.startSet(vault)
        states.update {
            it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true, qualityToApply = if (quality == PhotoQuality.ORIGINAL) 0 else quality.level, bySyncOnly = quality != PhotoQuality.ORIGINAL))
        }
        sync.applyChoice(vault)
    }

    private fun sync() { ms += 1000; sync.run(vault) }

    /** For vaults of photos and videos only, none of them deleted or lost. */
    private fun assertAgrees() = states.read().drive!!.let {
        assertEquals(vault.driveCount(it.itemsThere, it.originalsThere).left, shown().size, "the page and the grid say the same")
    }

    private fun save(change: (ManifestV2) -> ManifestV2) = vault.change { vault.commitIndex(change(vault.manifest).copy(generation = vault.manifest.generation + 1), recordSync = false) }

    // ---- Drive --------------------------------------------------------------------------------------

    @Test
    fun onDriveEachItemGoesWhenItsRecordIsThere() {
        for (quality in listOf(PhotoQuality.ORIGINAL, PhotoQuality.SAVER)) {
            open?.let { lock() }
            drive.files.clear(); states.delete(); sets.forget(); disk.deleteRecursively("vault")
            use(TestVaultsV2.create(disk))
            val a = add()
            val clip = add(ItemV2.MEDIA_VIDEO)
            assertEquals(emptySet(), shown(), "no backup is on")
            turnDriveOn(quality)
            assertEquals(setOf(a, clip), shown(), "$quality")
            assertAgrees()
            sync()
            assertEquals(emptySet(), shown(), "$quality")
            val c = add()
            add(ItemV2.MEDIA_AUDIO)
            assertEquals(setOf(c), shown(), "$quality: a recording has no tile")
            // The job sends it after the lock, and the record it wrote names it, though the index still waits to hear so.
            sync.prepareCopies(vault) { true }
            lock()
            assertEquals(RunOutcome.SENT, driveJob())
            unlock()
            assertTrue(vault.driveNamed.isNotEmpty())
            assertEquals(emptySet(), shown(), "$quality: named by the job")
            // Deleted before it went, and one whose file is gone: neither is in the grid's list.
            val deleted = add()
            val lost = add()
            val kept = add()
            vault.moveToRecentlyDeleted(listOf(deleted), ms)
            disk.delete("vault/files/${SyncNames.blob(lost)}")
            assertEquals(setOf(kept), shown())
            vault.restore(listOf(deleted))
            assertEquals(setOf(kept, deleted), shown())
        }
    }

    /** It goes on while the sync does, step by step, and no step shows less than is still to come. */
    @Test
    fun aLongUploadIsFollowed() {
        use(TestVaultsV2.create(disk))
        val all = List(60) { add(if (it % 7 == 0) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO) }
        turnDriveOn(PhotoQuality.SAVER)
        val sizes = LinkedHashSet<Int>()
        drive.before = { call, _ ->
            if (call == "upload") {
                assertAgrees()
                sizes += uploads.items.size
                if (drive.writes.size > 100) throw DestinationException(Problem.UNREACHABLE)
            }
        }
        sync()
        drive.before = { _, _ -> }
        assertTrue(sizes.size >= 2 && sizes.first() == 60 && sizes.toList() == sizes.sortedDescending(), "$sizes")
        assertAgrees()
        assertTrue(shown().size in 1..59 && all.containsAll(shown()))
        sync()
        assertEquals(emptySet(), shown())
    }

    /** The first backup of originals, which a job sends without keys, before the phone has a place in the set. */
    @Test
    fun theFirstBackupWithoutKeysIsFollowedInItsOrder() {
        use(TestVaultsV2.create(disk))
        val all = List(30) { add() }
        turnDriveOn()
        assertAgrees()
        lock()
        assertEquals(RunOutcome.STOPPED, driveJob(stop = { drive.writes.size >= 25 }))
        unlock()
        assertAgrees()
        val there = all.filter { SyncNames.blob(it) in drive.files && it !in shown() }
        assertEquals(states.read().drive!!.itemsThere, there.size, "every one that has no symbol is there")
        assertTrue(there.size in 1..29)
        lock()
        assertEquals(RunOutcome.DONE, driveJob())
        unlock()
        assertEquals(emptySet(), shown())
        val new = add()
        assertEquals(setOf(new), shown())
        assertAgrees()
        // An older one is gone for good meanwhile: the new one is not taken for it.
        vault.deleteForGood(all[3])
        assertEquals(setOf(new), shown())
    }

    /** Smaller copies chosen over a finished backup of originals: until the first step the index calls everything unsent. */
    @Test
    fun joinedOverOriginalsWhatWasThereStaysBackedUp() {
        use(TestVaultsV2.create(disk))
        repeat(5) { add() }
        turnDriveOn()
        lock()
        assertEquals(RunOutcome.DONE, driveJob())
        unlock()
        states.update { it.copy(drive = it.drive!!.copy(qualityToApply = PhotoQuality.SAVER.level)) }
        sync.applyChoice(vault)
        assertTrue(vault.isBeforeFirstPush() && states.read().drive!!.originalsThere)
        assertEquals(emptySet(), shown())
        val new = add()
        assertEquals(setOf(new), shown())
        assertAgrees()
    }

    @Test
    fun aCaptureStillInTheLockedInboxIsNotBackedUp() {
        use(TestVaultsV2.create(disk))
        val a = add()
        add()
        turnDriveOn()
        sync()
        assertEquals(emptySet(), shown())
        save { m -> m.copy(items = m.items.map { if (it.id == a) it.copy(pendingFold = SecretBytes.of(ByteArray(ItemV2.PENDING_FOLD_BYTES) { 3 })) else it }) }
        assertEquals(setOf(a), shown())
        assertAgrees()
    }

    /** Another account has nothing yet, whatever the index says was sent to the old one. */
    @Test
    fun onANewAccountEverythingIsStillToCome() {
        use(TestVaultsV2.create(disk))
        val all = List(3) { add() }.toSet()
        turnDriveOn()
        sync()
        assertEquals(emptySet(), shown())
        states.update { it.copy(drive = DriveDestinationState("other@example.com", qualityAsked = true)) }
        assertEquals(all, shown())
        assertAgrees()
    }

    // ---- The folder ---------------------------------------------------------------------------------

    @Test
    fun inAFolderOneCountsOnceAFinishedListNamesIt() {
        use(TestVaultsV2.create(disk))
        val old = List(3) { add() }.toSet()
        turnFolderOn()
        assertEquals(old, shown(), "no run has finished")
        assertEquals(RunOutcome.DONE, folderRun())
        assertEquals(emptySet(), shown())
        val new = add()
        assertEquals(setOf(new), shown())
        assertEquals(0, asks, "the phone's own list says it all")
        // Locked, and the next run has not come yet: the list on the phone is newer than the one in the folder.
        lock()
        unlock()
        assertEquals(setOf(new), shown())
        assertEquals(1, asks)
        repeat(5) { shown() }
        val newer = add(ItemV2.MEDIA_VIDEO)
        assertEquals(setOf(new, newer), shown())
        assertEquals(1, asks, "once for each finished run")
        // A favourite is no change to the photo.
        vault.setFavourite(old, true)
        assertEquals(setOf(new, newer), shown())
        sets.sealNow(vault)
        assertEquals(setOf(new, newer), shown())
        assertEquals(RunOutcome.DONE, folderRun())
        assertEquals(emptySet(), shown())
        assertEquals(1, asks)
    }

    /** Neither dates nor counts can fool it: an older one gone for good, and a new one that says it is older than the last run. */
    @Test
    fun aNewItemIsNeverTakenForOneThatWent() {
        use(TestVaultsV2.create(disk))
        val old = List(4) { add() }
        turnFolderOn()
        folderRun()
        vault.deleteForGood(old.take(2))
        val late = vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 5, width = 40, height = 30), TestVaultsV2.source(TestVaultsV2.content(900, 77)), null).id
        lock()
        unlock()
        assertEquals(setOf(late), shown())
    }

    @Test
    fun whenTheFolderCannotTellNothingCountsUntilItCan() {
        use(TestVaultsV2.create(disk))
        val old = List(3) { add() }.toSet()
        turnFolderOn()
        folderRun()
        val new = add()
        lock()
        val there = folders.values.single()
        there.before = { call, _ -> if (call == "readBack") throw DestinationException(Problem.UNREACHABLE) }
        unlock()
        hold = true
        assertEquals(setOf(new), shown(), "until it answers, what is surely not there: it came after the last run")
        held!!()
        assertEquals(old + new, shown(), "too long, never too short")
        hold = false
        repeat(5) { shown() }
        assertEquals(1, asks, "not asked again and again")
        there.before = { _, _ -> }
        states.update { it.copy(folder = it.folder!!.copy(lastAttemptAt = ++ms)) }
        assertEquals(setOf(new), shown(), "asked again after the next try")
        // Its list is half replaced: which of the two holds is not settled.
        there.files["head.new"] = there.files.getValue("head")
        states.update { it.copy(folder = it.folder!!.copy(lastAttemptAt = ++ms, lastSuccessAt = ms - 1)) }
        assertEquals(old + new, shown())
    }

    /** A list names what the folder no longer has: a file counts only if it is there. */
    @Test
    fun aFileGoneFromTheFolderIsNotThere() {
        use(TestVaultsV2.create(disk))
        val old = List(3) { add() }
        turnFolderOn()
        folderRun()
        val new = add()
        lock()
        folders.values.single().files.remove(SyncNames.blob(old[1]))
        unlock()
        assertEquals(setOf(old[1], new), shown())
    }

    /** The index was lost and Drive is on: the old list stands until a sync has said what is what. */
    @Test
    fun aRepairThatWaitsForASyncCountsAsNotBackedUp() {
        use(TestVaultsV2.create(disk))
        repeat(3) { add() }
        turnFolderOn()
        folderRun()
        turnDriveOn()
        sync()
        assertEquals(emptySet(), shown())
        val area = vault.area
        lock()
        val index = disk.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + area * record + i] = (index[16 + area * record + i].toInt() xor 0x55).toByte()
        disk.writeDurably("vault/index", index)
        val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = true) }
        assertTrue(r.rebuiltIndex)
        use(r.vault)
        assertNull(vault.activeSync)
        assertTrue(bundles.repaired(bundles.read()!!.setId)!!.waiting)
        assertEquals(3, vault.items.size)
        assertEquals(vault.items.map { it.id }.toSet(), shown())
        states.update { it.copy(drive = null) }
        assertEquals(vault.items.map { it.id }.toSet(), shown(), "for the folder alone too")
    }

    // ---- Both, neither, and whose -------------------------------------------------------------------

    @Test
    fun withBothOnItGoesOnceItIsInBoth() {
        use(TestVaultsV2.create(disk))
        val a = add()
        turnFolderOn()
        turnDriveOn()
        assertEquals(setOf(a), shown())
        sync()
        assertEquals(setOf(a), shown(), "not in the folder")
        folderRun()
        assertEquals(emptySet(), shown())
        val b = add()
        sets.sealNow(vault)
        folderRun()
        assertEquals(setOf(b), shown(), "not on Drive")
        sync()
        assertEquals(emptySet(), shown())
    }

    @Test
    fun offOrBeingDeletedShowsNothing() {
        use(TestVaultsV2.create(disk))
        val a = add()
        turnDriveOn()
        assertEquals(setOf(a), shown())
        states.update { it.copy(drive = it.drive!!.copy(deleting = true)) }
        assertEquals(emptySet(), shown())
        turnFolderOn()
        assertEquals(setOf(a), shown(), "the folder is on")
        states.update { it.copy(folder = null) }
        assertEquals(emptySet(), shown())
        states.update { it.copy(drive = it.drive!!.copy(deleting = false)) }
        assertEquals(setOf(a), shown())
        sets.forget()
        assertEquals(emptySet(), shown())
    }

    /** §8.4: its file left the phone, and only the folder has it: nothing here can go up, with a new Drive backup on too. */
    @Test
    fun oneThatIsOnlyInTheBackupHasNoSymbol() {
        use(TestVaultsV2.create(disk))
        val (a, b) = List(2) { add() }
        turnFolderOn()
        folderRun()
        assertEquals(setOf(a), holds.takeOffPhone(vault, listOf(a)).freed)
        assertEquals(emptySet(), shown())
        turnDriveOn()
        assertEquals(setOf(b), shown())
    }

    /** The owner's backup is on, with photos waiting: the decoy shows none, and does not look at the owner's set or folder. */
    @Test
    fun aDecoyShowsNothingAndReadsNothingOfTheOwners() {
        use(TestVaultsV2.create(disk))
        add()
        TestVaultsV2.otherPhrase().use { p -> vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        turnFolderOn()
        turnDriveOn()
        assertEquals(1, shown().size)
        lock()
        val read = mutableListOf<String>()
        val watched = object : VaultFileSystem by noBackup {
            override fun readBytes(path: String): ByteArray { read += path; return noBackup.readBytes(path) }
        }
        TestVaultsV2.open(disk, TestVaultsV2.otherPin).use { d ->
            use(d)
            repeat(3) { add(on = d) }
            var works = 0
            uploads = PendingUploads(d, sets, AutoBackupStateStore(watched), platform, worker = { works++; it() }, main = { it() })
            assertEquals(emptySet(), shown())
            add(on = d)
            states.update { it.copy(drive = it.drive!!.copy(itemsThere = 1)) }
            assertEquals(emptySet(), shown())
            assertEquals(emptyList(), read, "not even the state file")
            assertEquals(null, uploads.where, "Details says nothing of a backup here")
            assertEquals(0, asks)
            assertTrue(works > 0, "it looks as any vault does")
        }
        open = null
    }

    /** A vault that never had a backup, on a phone where another area has one. */
    @Test
    fun anAreaThatDoesNotOwnTheBackupShowsNothing() {
        use(TestVaultsV2.create(disk))
        add()
        turnFolderOn()
        assertEquals(1, shown().size)
        lock()
        val other = TestVaultsV2.create(MemoryFileSystem())
        use(other)
        add()
        assertFalse(sets.owns(other))
        assertEquals(emptySet(), shown())
    }

    // ---- Memory and work ----------------------------------------------------------------------------

    @Test
    fun aLockLeavesNothingBehind() {
        use(TestVaultsV2.create(disk))
        add()
        turnFolderOn()
        val queue = ArrayDeque<() -> Unit>()
        uploads = PendingUploads(vault, sets, states, platform, worker = { queue += it }, main = { it() })
        uploads.look()
        queue.removeFirst()()
        assertEquals(1, uploads.items.size)
        assertEquals(BackedUpTo.FOLDER, uploads.where)
        // Something changed, and the lock comes before the worker gets to it.
        add()
        uploads.look()
        val u = uploads
        lock()
        assertEquals(emptySet(), u.items)
        while (queue.isNotEmpty()) queue.removeFirst()()
        u.look()
        assertEquals(emptySet(), u.items)
        assertNull(u.where)
        for (f in u.javaClass.declaredFields) {
            f.isAccessible = true
            if (f.name in listOf("sealedList", "inFolder", "asked", "seen")) assertNull(f.get(u), f.name)
        }
        open = null
    }

    /** Ten thousand items: the main thread only compares numbers, and the worker finds the answer once for each change. */
    @Test
    fun tenThousandItemsKeepTheMainThreadFree() {
        use(TestVaultsV2.create(disk))
        val first = add()
        turnDriveOn()
        val one = vault.manifest.items.single()
        val bytes = byteArrayOf(1)
        save { m ->
            m.copy(
                items = m.items + List(10_000) { i ->
                    val id = ObjectId.of(ByteArray(16) { b -> if (b < 4) (i shr (8 * b)).toByte() else 7 })
                    disk.writeDurably("vault/files/${SyncNames.blob(id)}", bytes)
                    ItemV2(id, one.thumbId, ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 1, 1, 40, 30)
                },
            )
        }
        val queue = ArrayDeque<() -> Unit>()
        uploads = PendingUploads(vault, sets, states, platform, worker = { queue += it }, main = { it() })
        repeat(1_000) { uploads.look() }
        assertEquals(1, queue.size, "one piece of work, and the main thread did none of it")
        assertEquals(emptySet(), uploads.items)
        val start = System.nanoTime()
        queue.removeFirst()()
        val took = (System.nanoTime() - start) / 1_000_000
        assertEquals(10_001, uploads.items.size)
        assertTrue(took < 3_000, "$took ms on the worker")
        val before = uploads.items
        repeat(1_000) { uploads.look() }
        assertTrue(queue.isEmpty(), "nothing changed")
        // A change that is none for the grid keeps the very same set, so no tile looks again.
        vault.setFavourite(listOf(first), true)
        uploads.look()
        queue.removeFirst()()
        assertTrue(before === uploads.items)
    }
}
