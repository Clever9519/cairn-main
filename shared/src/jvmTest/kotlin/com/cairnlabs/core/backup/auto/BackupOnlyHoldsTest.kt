package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.isSetFile
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.BroughtBack
import com.cairnlabs.core.engine.v2.FreeRefusal
import com.cairnlabs.core.engine.v2.JoinSource
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.joinFromSet
import com.cairnlabs.core.engine.v2.listedItems
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.InTheWay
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
private const val TREE = "content://tree/1"
private const val OTHER_TREE = "content://tree/2"

/** docs/DESIGN_CLOUD_1.md, part F: the app's own parts of the backups, once files are only there. */
class BackupOnlyHoldsTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)
    private val sets = BackupSets(bundles, clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false })
    private val drive = TestDrive()

    /** The sets' folders in each folder that an owner may choose, by the set's id. */
    private val trees = HashMap<String, MutableMap<String, TestFolder>>()
    private fun set(hex: String, tree: String = TREE) = trees.getOrPut(tree) { HashMap() }.getOrPut(hex) { TestFolder() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private val holds = FolderHolds(sets, states) { tree, id -> set(id.hex(), tree) }
    private val sync = DeviceSync(sets, states, { _, _, goOn -> if (goOn()) drive else null }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, now)
    private var seeds = 1
    private val disk = MemoryFileSystem()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun UnlockedVaultV2.add(): ObjectId = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 40, height = 30), TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(90),
    ).id
    private val UnlockedVaultV2.ids get() = manifest.items.map { it.id }
    private fun UnlockedVaultV2.isHere(id: ObjectId) = fsForSync.exists(paths.blob(id))
    private fun UnlockedVaultV2.save(change: (ManifestV2) -> ManifestV2) = commitIndex(change(manifest).copy(generation = manifest.generation + 1), recordSync = false)

    private fun folderRun() = BackupRun(DestinationKind.FOLDER, bundles, states, { s, id, _ -> s.folder?.let { set(id.hex(), it.treeUri) } }, LocalPieces(disk)::open, { sets.bundleIsBehind() }) { ms }
        .run({ false }) { _, _ -> }

    /** A vault with [items], and the folder on with them in it. */
    private fun withFolder(items: Int = 3): UnlockedVaultV2 = TestVaultsV2.create(disk).also { v ->
        sets.afterUnlock(v)
        repeat(items) { v.add() }
        states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
        sets.startSet(v)
        assertEquals(RunOutcome.DONE, folderRun())
    }

    private fun lock(v: UnlockedVaultV2) {
        val task = sets.sealAtLock(v)
        v.lock()
        task?.invoke()
        sets.locked(v)
    }

    private fun unlock(): UnlockedVaultV2 = TestVaultsV2.open(disk).also { sets.afterUnlock(it) }

    private class Platform : AutoBackupPlatform {
        var pick: PickedFolder? = null
        val released = mutableListOf<String>()
        var before: (UnlockedVaultV2, () -> Unit) -> DriveDeleteAnswer = { _, mark -> mark(); DriveDeleteAnswer.Marked }
        override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(pick)
        override fun probe(folder: PickedFolder) = true
        override fun release(treeUri: String) { released += treeUri }
        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
        override fun revokeDrive(account: String) = Unit
        override fun schedule(state: AutoBackupState) = Unit
        override fun runNow(kind: DestinationKind) = Unit
        override fun cancel(kind: DestinationKind) = Unit
        override fun cancelAll() = Unit
        override fun askNotifications() = Unit
        override fun now() = 5L
        override fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) = then(before(vault, mark))
        var also: (UnlockedVaultV2) -> Set<ObjectId> = { emptySet() }
        override fun alsoOnDrive(vault: UnlockedVaultV2) = also(vault)
    }

    private val platform = Platform().apply { also = holds::alsoOnDrive }
    private fun model(v: UnlockedVaultV2) = AutoBackupModel(v, sets, states, platform, worker = { it() }, main = { it() })

    // ---- The folder ---------------------------------------------------------------------------------

    @Test
    fun freedFilesStayInTheFolderHoweverOftenItRuns() {
        var v = withFolder()
        val (a, b) = v.ids
        assertEquals(setOf(a, b), holds.takeOffPhone(v, listOf(a, b)).freed)
        repeat(5) {
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            v = unlock()
            v.add()
        }
        val hex = sets.setIdHex()!!
        assertTrue(listOf(a, b).all { SyncNames.blob(it) in set(hex).files })
        for (id in listOf(a, b)) assertEquals(BroughtBack.HERE, holds.bringBack(v, id))
        assertTrue(v.isHere(a) && v.isHere(b) && v.manifest.backupOnly.isEmpty())
        v.lock()
    }

    @Test
    fun aFolderAddedAfterFreeingSaysHowManyItReallyHas() {
        var v = withFolder()
        holds.takeOffPhone(v, listOf(v.ids[0]))
        lock(v)
        // Another folder, though it is refused now: it never gets the file.
        states.update { it.copy(folder = FolderDestinationState(OTHER_TREE, "New")) }
        assertEquals(RunOutcome.DONE, folderRun())
        v = unlock()
        assertEquals(2, states.read().folder!!.itemsThere)
        assertEquals(BroughtBack.NOT_THERE, holds.bringBack(v, v.ids[0]), "it is in the other one")
        v.lock()
    }

    @Test
    fun nothingIsFreedWhileARunCopiesOrTheFolderIsNotThisVaults() {
        val v = withFolder()
        assertEquals(FreeRefusal.Busy, BackupRun.besidesNoFolderRun { holds.takeOffPhone(v, v.ids).refused!! })
        assertNull(BackupRun.besidesNoFolderRun { holds.bringBack(v, v.ids[0]) ?: "busy" }.takeIf { it != "busy" })
        states.update { it.copy(folder = null) }
        assertEquals(FreeRefusal.BackupNotOn, holds.takeOffPhone(v, v.ids).refused)
        states.update { it.copy(folder = FolderDestinationState(TREE, "Backups")) }
        sets.forget()
        assertEquals(FreeRefusal.BackupNotOn, holds.takeOffPhone(v, v.ids).refused)
        TestVaultsV2.create(MemoryFileSystem()).use { other -> BackupSets(bundles, clock = now).startSet(other) }
        assertEquals(FreeRefusal.NotItsBackup, holds.takeOffPhone(v, v.ids).refused)
        assertTrue(v.ids.all { v.isHere(it) })
        v.lock()
    }

    // ---- Another set, or the same --------------------------------------------------------------------

    @Test
    fun aDamagedBundleGoesOnWithTheSetTheItemsAreIn() {
        var v = withFolder()
        val hex = sets.setIdHex()!!
        val freed = v.ids[0]
        holds.takeOffPhone(v, listOf(freed))
        lock(v)
        noBackup.writeDurably("backupset/sealed", byteArrayOf(1, 2, 3))
        v = unlock()
        sets.startSet(v)
        assertEquals(hex, sets.setIdHex())
        assertEquals(RunOutcome.DONE, folderRun())
        assertTrue(SyncNames.blob(freed) in set(hex).files)
        // Not for another folder, where that set is not.
        sets.forget()
        assertFalse(sets.startSet(v, OTHER_TREE).setId.hex() == hex)
        v.lock()
    }

    private fun loseTheIndex(area: Int) {
        val index = disk.readBytes("vault/index")
        val record = IndexFileV2.parse(index).recordLength
        for (i in 0 until 200) index[16 + area * record + i] = (index[16 + area * record + i].toInt() xor 0x55).toByte()
        disk.writeDurably("vault/index", index)
    }

    private fun wipe() { disk.deleteRecursively("vault"); trees.clear(); states.delete(); sets.forget(); drive.files.clear() }

    private fun repaired() = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = true) }

    @Test
    fun aLostIndexLeavesTheOldSetWholeAndStartsAnother() {
        for (killed in listOf(false, true)) {
            disk.deleteRecursively("vault")
            trees.clear()
            states.delete()
            sets.forget()
            var v = withFolder()
            val old = sets.setIdHex()!!
            val area = v.area
            val freed = v.ids[0]
            assertEquals(setOf(freed), holds.takeOffPhone(v, listOf(freed)).freed)
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            val before = set(old).files.mapValues { it.value.copyOf() }
            loseTheIndex(area)
            val r = repaired()
            assertTrue(r.rebuiltIndex)
            v = r.vault
            // Killed before anything else ran: what the session knew is gone.
            if (killed) { v.lock(); v = TestVaultsV2.open(disk) }
            sets.afterUnlock(v)
            val new = sets.setIdHex()!!
            assertFalse(new == old, "killed: $killed")
            v.add()
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            assertEquals(new, sets.setIdHex())
            assertEquals(3, set(new).files.keys.count { it.endsWith(".blob") })
            assertEquals(before.keys, set(old).files.keys)
            for ((name, bytes) in before) assertContentEquals(bytes, set(old).files[name], name)
            TestVaultsV2.phrase().use { p ->
                OpenedBackupSet.open(MemorySource(set(old).files.getValue("head")), p).use { o -> assertTrue(o.manifest.items.any { it.id == freed }) }
            }
            // From then on it is a set like any other.
            v = unlock()
            assertEquals(new, sets.setIdHex())
            v.lock()
        }
    }

    private fun folderOf(hex: String) = set(hex).files.mapValues { it.value.copyOf() }
    private fun assertSame(was: Map<String, ByteArray>, now: Map<String, ByteArray>, why: String) {
        assertEquals(was.keys, now.keys, why)
        for ((name, bytes) in was) assertContentEquals(bytes, now[name], "$why: $name")
    }

    /**
     * P35.17: with Drive on the same set goes on, so names, dates and favourites come back. Until that sync a run to the folder changes
     * nothing there; after it, what only the folder's old list knows of stays there.
     */
    @Test
    fun aLostIndexWithDriveOnGoesOnWithItsSet() {
        for (killed in listOf(false, true)) {
            wipe()
            var v = withDrive()
            val (caption, freed, onDrive) = v.ids
            v.syncClock = now
            v.setCaption(caption, "beach")
            v.setFavourite(freed, true)
            ms += 1000
            sync.run(v)
            assertEquals(setOf(onDrive), sync.takeOffPhone(v, listOf(onDrive)).freed)
            assertEquals(setOf(freed), holds.takeOffPhone(v, listOf(freed)).freed)
            // Added and freed with Drive off: no record on Drive names it.
            val drive = states.read().drive
            states.update { it.copy(drive = null) }
            val unknown = v.add()
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            v = unlock()
            assertEquals(setOf(unknown), holds.takeOffPhone(v, listOf(unknown)).freed)
            val preview = SyncNames.thumb(v.manifest.items.first { it.id == unknown }.thumbId)
            states.update { it.copy(drive = drive) }
            val area = v.area
            val hex = sets.setIdHex()!!
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            val before = folderOf(hex)
            loseTheIndex(area)
            v = repaired().also { assertTrue(it.rebuiltIndex) }.vault
            if (killed) { v.lock(); v = TestVaultsV2.open(disk) }
            sets.afterUnlock(v)
            assertEquals(hex, sets.setIdHex(), "killed: $killed")
            // Changed, locked and run before any sync, more than once.
            repeat(2) {
                v.add()
                assertNull(sets.sealNow(v))
                assertWaits(v)
                lock(v)
                assertEquals(RunOutcome.FAILED, folderRun())
                assertSame(before, folderOf(hex), "before a sync")
                v = unlock()
            }
            ms += 1000
            assertIs<com.cairnlabs.core.engine.v2.VaultSyncOutcome.Synced>(sync.run(v))
            assertEquals(hex, v.activeSync!!.setId.toHex())
            assertEquals("beach", v.manifest.items.first { it.id == caption }.caption)
            assertTrue(v.manifest.items.first { it.id == freed }.favourite)
            assertEquals(5, v.ids.size)
            assertFalse(bundles.repaired(hex.bytes())!!.waiting)
            assertEquals(setOf(SyncNames.blob(unknown), preview), bundles.repaired(hex.bytes())!!.names)
            assertTrue(sets.bundleIsBehind(), "until the lock seals")
            repeat(2) { round ->
                // The first has something new, so the app queues a run for it.
                assertEquals(round == 0, sets.sealAtLock(v) != null)
                lock(v)
                assertEquals(RunOutcome.DONE, folderRun())
                assertNull(states.read().folder!!.lastProblem)
                v = unlock()
                assertEquals(hex, sets.setIdHex())
                val now = folderOf(hex)
                assertTrue(v.ids.all { SyncNames.blob(it) in now }, "the folder goes on")
                for (name in listOf(SyncNames.blob(unknown), preview)) assertContentEquals(before[name], now[name], "only the old list knew of it")
            }
            // What is deleted from now on leaves the folder as ever.
            v.deleteForGood(caption)
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            assertFalse(SyncNames.blob(caption) in set(hex).files)
            assertTrue(SyncNames.blob(unknown) in set(hex).files)
        }
    }

    private fun String.bytes() = ByteArray(16) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** New photos are not in the folder, and neither the state nor the page says that they are; after 3 days the card on Photos comes. */
    private fun assertWaits(v: UnlockedVaultV2) {
        val was = states.read().folder!!
        assertEquals(RunOutcome.FAILED, folderRun())
        val folder = states.read().folder!!
        assertEquals(was.lastSuccessAt, folder.lastSuccessAt)
        assertEquals(Problem.FAILED, folder.lastProblem)
        assertTrue(sets.bundleIsBehind())
        assertEquals("The last backup didn't finish. It will try again.", folderStatusLine(folder, ms, null))
        assertNotNull(autoBackupTroubleFor(sets.status(v), states::read, folder.problemSince + BackupTrouble.TROUBLE_AFTER_MS))
    }

    /** Drive out of reach for weeks: it goes on saying so. An older app in the set stops what this phone sends, not the wait. */
    @Test
    fun aLostIndexWaitsForDriveAndNotForAnOlderAppToGo() {
        var v = withDrive()
        val area = v.area
        val hex = sets.setIdHex()!!
        lock(v)
        assertEquals(RunOutcome.DONE, folderRun())
        loseTheIndex(area)
        v = repaired().vault
        sets.afterUnlock(v)
        assertWaits(v)
        val since = states.read().folder!!.problemSince
        drive.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        repeat(3) {
            ms += 7L * 24 * 60 * 60 * 1000
            sync.run(v)
            v.add()
            assertWaits(v)
            lock(v)
            v = unlock()
        }
        assertEquals(since, states.read().folder!!.problemSince)
        drive.before = { _, _ -> }
        drive.files[SyncNames.HEAD] = with(v) { BackupSetV1.writeHead(manifest, area, keys.indexKey, keys.backupInfoKey, vaultId, hex.bytes(), 1_000_000, ms) }
        assertTrue(assertIs<com.cairnlabs.core.engine.v2.VaultSyncOutcome.Synced>(sync.run(v)).oldAppSeen)
        lock(v)
        assertEquals(RunOutcome.DONE, folderRun())
        assertEquals(ms, states.read().folder!!.lastSuccessAt)
        v = unlock()
        assertEquals(6, v.ids.size)
        assertTrue(v.ids.all { SyncNames.blob(it) in set(hex).files })
        v.lock()
    }

    /** `backupset/repaired` goes with every forget (a duress unlock, an auto-wipe, a wipe finished at a launch), and with the last backup turned off. */
    @Test
    fun whatARepairLeavesInTheClearGoesWithTheBackup() {
        fun waiting(): UnlockedVaultV2 {
            wipe()
            var v = withDrive()
            val area = v.area
            lock(v)
            loseTheIndex(area)
            v = repaired().vault
            sets.afterUnlock(v)
            assertTrue(noBackup.exists("backupset/repaired"))
            return v
        }
        // Drive and the folder off, one after the other.
        var v = waiting()
        states.update { it.copy(drive = null) }
        model(v).turnFolderOff()
        assertFalse(noBackup.isDirectory("backupset"), "all off")
        v.lock()
        // Every forget.
        v = waiting()
        noBackup.writeDurably("backupset/repaired.tmp", byteArrayOf(1))
        sets.forget()
        assertFalse(noBackup.isDirectory("backupset"))
        v.lock()
        v = waiting()
        noBackup.writeDurably("backupset/repaired.tmp", byteArrayOf(1))
        bundles.forgetBundle()
        assertFalse(noBackup.exists("backupset/repaired") || noBackup.exists("backupset/repaired.tmp"))
        v.lock()
    }

    /** It is written only once an area's own keys opened the list, so no decoy ever makes one or changes it. */
    @Test
    fun onlyTheAreaWhoseBackupItIsWritesWhatARepairLeaves() {
        var v = withDrive()
        val area = v.area
        lock(v)
        // Another area, whose index is new too.
        TestVaultsV2.create(MemoryFileSystem()).use { other ->
            sets.afterUnlock(other)
            other.add()
            lock(other)
            assertFalse(noBackup.exists("backupset/repaired"))
        }
        loseTheIndex(area)
        v = repaired().vault
        sets.afterUnlock(v)
        val was = noBackup.readBytes("backupset/repaired")
        assertEquals("${sets.setIdHex()} waiting", was.decodeToString().trim())
        TestVaultsV2.create(MemoryFileSystem()).use { other -> BackupSets(bundles, clock = now, folderNow = { TREE }, driveNow = { true }).afterUnlock(other) }
        assertContentEquals(was, noBackup.readBytes("backupset/repaired"))
        sync.run(v)
        // Nothing was left over, so the file is gone.
        assertFalse(noBackup.exists("backupset/repaired"))
        v.lock()
    }

    /** Drive turned off before that sync, or its set being deleted: nothing to go back to, so a new set, and the old one stays whole. */
    @Test
    fun aLostIndexWhoseDriveBackupEndsStartsAnotherSet() {
        for (deleting in listOf(false, true)) {
            wipe()
            var v = withDrive()
            assertEquals(1, holds.takeOffPhone(v, listOf(v.ids[0])).freed.size)
            val area = v.area
            val hex = sets.setIdHex()!!
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            val before = folderOf(hex)
            loseTheIndex(area)
            v = repaired().vault
            if (deleting) states.update { it.copy(drive = it.drive!!.copy(deleting = true)) }
            sets.afterUnlock(v)
            if (!deleting) {
                assertEquals(hex, sets.setIdHex())
                lock(v)
                states.update { it.copy(drive = null) }
                v = unlock()
            }
            assertFalse(sets.setIdHex() == hex, "deleting: $deleting")
            lock(v)
            assertEquals(RunOutcome.DONE, folderRun())
            assertSame(before, folderOf(hex), "deleting: $deleting")
        }
    }

    private fun UnlockedVaultV2.readText(): String {
        setTextReadingOn(true)
        addSmartEntries(SmartShard.KIND_TEXT, "m1", listOf(SmartEntry(ids[0], "one".encodeToByteArray())))
        return SyncNames.blob(manifest.smart!!.shards.single().id)
    }

    /** §27.7: what was read from photos goes to the folder with the set, and is no item there, nor a missing one. */
    @Test
    fun aTextShardIsNoItemOfTheFolder() {
        var v = withFolder(items = 3)
        val hex = sets.setIdHex()!!
        val shard = v.readText()
        lock(v)
        assertEquals(RunOutcome.DONE, folderRun())
        assertTrue(shard in set(hex).files)
        assertEquals(3, states.read().folder!!.itemsThere)
        v = unlock()
        // Its file is lost here before it is copied: the three photos are there all the same.
        v.addSmartEntries(SmartShard.KIND_TEXT, "m1", listOf(SmartEntry(v.ids[1], "two".encodeToByteArray())))
        val next = v.manifest.smart!!.shards.map { SyncNames.blob(it.id) }.single { it != shard }
        lock(v)
        disk.delete("vault/files/$next")
        assertEquals(RunOutcome.DONE, folderRun())
        assertFalse(next in set(hex).files)
        assertEquals(3, states.read().folder!!.itemsThere)
    }

    /** After a repair the old list's text shards are not kept for ever as files that only the folder has: they are read again. */
    @Test
    fun aLostIndexKeepsNoOldTextShardAsAnItem() {
        var v = withDrive()
        val shard = v.readText()
        ms += 1000
        sync.run(v)
        val area = v.area
        val hex = sets.setIdHex()!!
        lock(v)
        assertEquals(RunOutcome.DONE, folderRun())
        assertTrue(shard in set(hex).files)
        loseTheIndex(area)
        v = repaired().vault
        sets.afterUnlock(v)
        assertTrue(bundles.repaired(hex.bytes())!!.waiting)
        ms += 1000
        assertIs<com.cairnlabs.core.engine.v2.VaultSyncOutcome.Synced>(sync.run(v))
        assertNull(bundles.repaired(hex.bytes()), "it waits no more, and nothing is only in the old list")
        lock(v)
        assertEquals(RunOutcome.DONE, folderRun())
        assertEquals(3, states.read().folder!!.itemsThere)
    }

    /** Whether Drive is on cannot be told: it waits, which the next unlock can still take back. */
    @Test
    fun aLostIndexWaitsWhenDriveCannotBeAsked() {
        val v = withFolder()
        val area = v.area
        val hex = sets.setIdHex()!!
        lock(v)
        loseTheIndex(area)
        val unsure = BackupSets(bundles, clock = now, folderNow = { TREE }, driveNow = { error("unreadable") })
        repaired().vault.use { r ->
            unsure.afterUnlock(r)
            assertEquals(hex, unsure.setIdHex())
            assertNull(unsure.sealNow(r))
        }
        noBackup.writeDurably("backupset/repaired", byteArrayOf(1))
        assertTrue(bundles.repaired(ByteArray(16))!!.waiting, "unreadable: everything stays")
        sets.forget()
        assertNull(bundles.repaired(ByteArray(16)))
    }

    @Test
    fun aRepairThatKeptTheIndexKeepsTheSet() {
        val v = withFolder()
        val hex = sets.setIdHex()!!
        holds.takeOffPhone(v, listOf(v.ids[0]))
        lock(v)
        val r = repaired().vault
        sets.afterUnlock(r)
        assertEquals(hex, sets.setIdHex())
        assertEquals(1, r.manifest.listedItems().size)
        r.lock()
    }

    // ---- Letting go of the folder ------------------------------------------------------------------------

    @Test
    fun theFolderStaysWhileItemsAreOnlyThere() {
        val v = withFolder()
        holds.takeOffPhone(v, listOf(v.ids[0], v.ids[1]))
        val m = model(v)
        m.turnFolderOff()
        assertEquals("The backup could not be turned off. Try again.", m.message)
        assertEquals(2, assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded).items)
        assertEquals(TREE, states.read().folder?.treeUri)
        assertNotNull(sets.setIdHex())
        platform.pick = PickedFolder(OTHER_TREE, "New")
        m.turnFolderOn()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded)
        assertEquals(TREE, states.read().folder?.treeUri)
        assertEquals(listOf(OTHER_TREE), platform.released, "the new one's permission is given back")
        // The same one again is no change.
        platform.pick = PickedFolder(TREE, "Backups")
        m.turnFolderOn()
        assertNull(m.backupNeeded)
        assertNull(m.message)
        for (id in v.ids.take(2)) holds.bringBack(v, id)
        m.turnFolderOff()
        assertNull(states.read().folder)
        assertNull(m.message)
        v.lock()
    }

    /** Another phone of the set, whose record says what [says] makes of it. */
    private fun anotherPhone(v: UnlockedVaultV2, says: (SyncDevice) -> SyncDevice) = TestVaultsV2.phrase().use { p ->
        JoinSource.fromKeys(drive, v.activeSync!!.setId, p)!!.use { s ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(
                drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
            ).first
        }
    }.use { b ->
        val me = b.activeSync!!.deviceId
        val info = SyncNames.info(me)
        val (n, said) = DeviceRecordV1.openInfo(drive.files.getValue(info), b.keys.syncKey, b.vaultId, b.area, me)
        drive.files[info] = DeviceRecordV1.sealInfo(says(said), b.keys.syncKey, b.vaultId, b.area, me, n + 1)
    }

    /** The other phone asked first who needs the set, and its job has not deleted it yet: Drive has the files, and not for long. */
    @Test
    fun theFolderStaysWhileAnotherPhoneIsAboutToDeleteTheSet() {
        val v = withFolder()
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sync.run(v)
        assertEquals(setOf(v.ids[0]), holds.takeOffPhone(v, listOf(v.ids[0])).freed)
        anotherPhone(v) { it.copy(knowsBackupOnly = true, deletingAt = ms) }
        sync.run(v)
        assertEquals(2, v.manifest.backupOnly.size, "the sync sees the file there")
        val m = model(v)
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded)
        assertEquals(TREE, states.read().folder?.treeUri)
        v.lock()
    }

    /** Drive counts only when a sync has just seen the files there. */
    @Test
    fun theFolderMayGoWhenDriveHasThemToo() {
        val v = withFolder()
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sync.run(v)
        assertNotNull(v.activeSync)
        assertEquals(setOf(v.ids[0]), holds.takeOffPhone(v, listOf(v.ids[0])).freed)
        val m = model(v)
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded, "nobody looked yet")
        sync.run(v)
        assertEquals(2, v.manifest.backupOnly.size)
        // It is gone from there by now, and the sync says so.
        val name = SyncNames.blob(v.ids[0])
        val piece = drive.files.remove(name)!!
        sync.run(v)
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded)
        drive.files[name] = piece
        // Another account is not that one.
        states.update { it.copy(drive = it.drive!!.copy(account = "b@example.com")) }
        sync.run(v)
        states.update { it.copy(drive = it.drive!!.copy(account = "b@example.com")) }
        drive.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        sync.run(v)
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded, "the last sync did not end")
        drive.before = { _, _ -> }
        states.update { it.copy(drive = it.drive!!.copy(account = ACCOUNT)) }
        sync.run(v)
        m.turnFolderOff()
        assertNull(m.backupNeeded)
        assertNull(states.read().folder)
        v.lock()
    }

    /** The sync finds Drive's file by its length. The folder has the good one, so the two are compared before the folder may go. */
    @Test
    fun theFolderStaysWhenDrivesFileIsNotTheSame() {
        for (sha in listOf(true, false)) {
            val v = withDrive()
            drive.givesSha = sha
            val id = v.ids[0]
            assertEquals(setOf(id), holds.takeOffPhone(v, listOf(id)).freed)
            val bytes = drive.files.getValue(SyncNames.blob(id))
            val at = bytes.size / 2
            bytes[at] = (bytes[at] + 1).toByte()
            sync.run(v)
            assertEquals(2, v.manifest.backupOnly.size, "found by its length")
            val m = model(v)
            m.turnFolderOff()
            assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded, "one byte is wrong")
            bytes[at] = (bytes[at] - 1).toByte()
            sync.run(v)
            m.turnFolderOff()
            // Where Google gives no fingerprint nothing proves it: the photo has to come back first.
            if (sha) assertNull(m.backupNeeded) else assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded)
            assertEquals(if (sha) null else TREE, states.read().folder?.treeUri)
            v.lock()
            wipe()
        }
    }

    /** A smaller copy of [id] in its record and on Drive, instead of the original there; [here] too, or not. */
    private fun giveCopy(v: UnlockedVaultV2, id: ObjectId, here: Boolean): com.cairnlabs.core.format.v2.DriveCopy {
        val item = v.manifest.items.first { it.id == id }
        val copy = com.cairnlabs.core.format.v2.DriveCopy(ObjectId.of(ByteArray(16) { (seeds + 40).toByte() }), PhotoQuality.SAVER.level, item.plaintextSize, 20, 15)
        seeds++
        val bytes = v.fsForSync.readBytes(v.paths.blob(id))
        drive.files.remove(SyncNames.blob(id))
        drive.files[SyncNames.blob(copy.id)] = bytes
        if (here) v.fsForSync.writeDurably(v.paths.blob(copy.id), bytes)
        ms += 1000
        v.save { m -> com.cairnlabs.core.sync.LocalRecord.setCopies(m, mapOf(id to com.cairnlabs.core.format.v2.ItemMeta(id, driveCopy = copy)), ms) }
        sync.run(v)
        return copy
    }

    /** The folder has the original and Drive a smaller copy: that one counts if it was compared when it left a phone. */
    @Test
    fun aComparedCopyOnDriveLetsTheFolderGo() {
        val v = withDrive()
        val id = v.ids[0]
        val copy = giveCopy(v, id, here = false)
        assertEquals(setOf(id), holds.takeOffPhone(v, listOf(id)).freed)
        sync.run(v)
        assertEquals(copy, v.manifest.backupOnly.single { it.kind == BackupHold.DRIVE }.items.single().copy)
        val from = v.manifest.sync!!.copiesCheckedFrom
        v.save { m -> m.copy(sync = m.sync!!.copy(copiesCheckedFrom = 0)) }
        val m = model(v)
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded, "from before copies were compared")
        v.save { x -> x.copy(sync = x.sync!!.copy(copiesCheckedFrom = from)) }
        m.turnFolderOff()
        assertNull(m.backupNeeded)
        v.lock()
    }

    /** The app's own way to Drive says whether a folder is on. */
    @Test
    fun aPhotoHereAsItsSmallerCopyLeavesOnlyWithoutAFolder() {
        val v = withDrive()
        val id = v.ids[0]
        giveCopy(v, id, here = true)
        v.fsForSync.delete(v.paths.blob(id))
        assertEquals(emptySet(), sync.takeOffPhone(v, listOf(id)).freed)
        states.update { it.copy(folder = null) }
        assertEquals(setOf(id), sync.takeOffPhone(v, listOf(id)).freed)
        v.lock()
    }

    // ---- Drive off with delete ---------------------------------------------------------------------------------

    private fun withDrive(): UnlockedVaultV2 = withFolder().also { v ->
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) }
        sync.run(v)
        platform.before = { vault, mark -> sync.beforeDelete(vault, holds.stillThere(vault), mark) }
    }

    @Test
    fun theSetOnDriveStaysWhileThisPhoneNeedsIt() {
        val v = withDrive()
        assertEquals(setOf(v.ids[0]), sync.takeOffPhone(v, listOf(v.ids[0])).freed)
        val m = model(v)
        m.turnDriveOff(deleteFromDrive = true)
        assertEquals(1, assertIs<InTheWay.OwnItems>(assertIs<BackupNeeded.OnDrive>(m.backupNeeded).because.single()).items)
        assertEquals("The backup could not be turned off. Try again.", m.message)
        assertFalse(states.read().drive!!.deleting)
        assertFalse(m.busy)
        // Kept on Drive, nothing is lost: never refused.
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(states.read().drive)
        assertNull(m.backupNeeded)
        assertEquals(setOf(v.ids[0]), v.manifest.listedItems())
        v.lock()
    }

    @Test
    fun theSetOnDriveMayGoWhenTheFolderReallyHasThemToo() {
        val v = withDrive()
        val id = v.ids[0]
        holds.takeOffPhone(v, listOf(id))
        sync.run(v)
        assertEquals(setOf(BackupHold.FOLDER, BackupHold.DRIVE), v.manifest.backupOnly.map { it.kind }.toSet())
        val m = model(v)
        // The list says that the folder has it, and somebody deleted it there.
        val files = set(sets.setIdHex()!!).files
        val piece = files.remove(SyncNames.blob(id))!!
        m.turnDriveOff(deleteFromDrive = true)
        assertIs<BackupNeeded.OnDrive>(m.backupNeeded)
        files[SyncNames.blob(id)] = piece.copyOf(piece.size - 1)
        m.turnDriveOff(deleteFromDrive = true)
        assertIs<BackupNeeded.OnDrive>(m.backupNeeded)
        assertFalse(states.read().drive!!.deleting)
        files[SyncNames.blob(id)] = piece
        m.turnDriveOff(deleteFromDrive = true)
        assertNull(m.backupNeeded)
        assertTrue(states.read().drive!!.deleting)
        assertEquals(listOf(BackupHold.FOLDER), v.manifest.backupOnly.map { it.kind }, "no item says any more that it is on Drive")
        m.turnFolderOff()
        assertIs<BackupNeeded.ByFolderItems>(m.backupNeeded, "and the folder is all there is now")
        v.lock()
    }

    @Test
    fun theSetOnDriveStaysWhileAnotherPhoneNeedsItOrDriveDoesNotAnswer() {
        val v = withDrive()
        val m = model(v)
        anotherPhone(v) { it.copy(knowsBackupOnly = true, reliesOn = 4) }
        m.turnDriveOff(deleteFromDrive = true)
        assertIs<InTheWay.ReliedOn>(assertIs<BackupNeeded.OnDrive>(m.backupNeeded).because.single())
        drive.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.turnDriveOff(deleteFromDrive = true)
        assertEquals(BackupNeeded.NotKnown, m.backupNeeded)
        assertFalse(states.read().drive!!.deleting)
        v.lock()
    }

    /** A photo that this phone knows and never got: the phone that sent it may have let go of it. */
    @Test
    fun theSetOnDriveStaysWhileAFileIsStillOnItsWay() {
        val v = withDrive()
        v.fsForSync.delete(v.paths.blob(v.ids[2]))
        val m = model(v)
        m.turnDriveOff(deleteFromDrive = true)
        assertEquals(1, assertIs<InTheWay.OwnItems>(assertIs<BackupNeeded.OnDrive>(m.backupNeeded).because.single()).items)
        sync.run(v)
        assertTrue(v.isHere(v.ids[2]))
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(states.read().drive!!.deleting)
        v.lock()
    }

    /** A set that no phone is in yet needs nobody's yes; one with phones in it, and this one not among them, does. */
    @Test
    fun aPhoneWithoutAPlaceInTheSetAsksWhoHasOne() {
        val v = withFolder()
        states.update { it.copy(drive = DriveDestinationState(ACCOUNT)) }
        var marked = 0
        drive.files["d/${"ab".repeat(16)}/info"] = byteArrayOf(1)
        assertEquals(InTheWay.NotInSet, assertIs<DriveDeleteAnswer.No>(sync.beforeDelete(v, emptySet()) { marked++ }).because.single())
        drive.files.clear()
        drive.files["head"] = byteArrayOf(1)
        assertEquals(0, marked)
        assertEquals(DriveDeleteAnswer.Marked, sync.beforeDelete(v, emptySet()) { marked++ })
        assertEquals(1, marked)
        v.lock()
    }

    @Test
    fun driveFreesAndBringsBackThroughTheAppsOwnWay() {
        val v = withDrive()
        val id = v.ids[0]
        assertEquals(setOf(id), sync.takeOffPhone(v, listOf(id)).freed)
        assertEquals(BroughtBack.HERE, sync.bringBack(v, id))
        states.update { it.copy(drive = it.drive!!.copy(deleting = true)) }
        assertEquals(FreeRefusal.BackupNotOn, sync.takeOffPhone(v, listOf(id)).refused)
        states.update { it.copy(drive = null) }
        assertEquals(FreeRefusal.BackupNotOn, sync.takeOffPhone(v, listOf(id)).refused)
        assertEquals(BroughtBack.NOT_THERE, sync.bringBack(v, id))
        assertTrue(v.isHere(id))
        v.lock()
    }

    @Test
    fun theBackupsPageNeverDeletesASetThatThisPhoneNeeds() {
        val v = withDrive()
        val other = ObjectId.of(ByteArray(16) { 9 })
        v.save { m -> m.copy(backupOnly = listOf(BackupHold(BackupHold.DRIVE, other, ACCOUNT, listOf(com.cairnlabs.core.format.v2.HeldItem(v.ids[0]))))) }
        assertTrue(other.toHex() in com.cairnlabs.core.backup.drive.OwnDriveSets(null, null, held = setOf(other.toHex())).all)
        val deleted = mutableListOf<String>()
        val page = object : AutoBackupPlatform by platform {
            override fun driveBackups(account: String) = object : com.cairnlabs.core.backup.drive.DriveBackupsAccess {
                override fun list() = listOf(other.toHex(), "0f".repeat(16)).map { com.cairnlabs.core.backup.drive.DriveSetSummary(it, "id", 1, 1) }
                override fun delete(hex: String) { deleted += hex }
            }
        }.let { p -> assertNotNull(AutoBackupModel(v, sets, states, p, worker = { it() }, main = { it() }).driveBackups()) }
        page.load()
        page.deleteAllOthers()
        assertEquals(listOf("0f".repeat(16)), deleted)
        v.lock()
    }

    // ---- What may be read ----------------------------------------------------------------------------------------

    @Test
    fun onlyFilesOfASetAreReadBack() {
        val hex = "0123456789abcdef".repeat(2)
        for (name in listOf("head", "head.new", "$hex.blob", "$hex.thumb")) assertTrue(isSetFile(name), name)
        for (name in listOf("../head", "$hex/head", "$hex.blob.part", "a/$hex.blob", "${hex}0.blob", "photo.jpg", "", "..", "head ", "HEAD")) assertFalse(isSetFile(name), name)
    }
}
