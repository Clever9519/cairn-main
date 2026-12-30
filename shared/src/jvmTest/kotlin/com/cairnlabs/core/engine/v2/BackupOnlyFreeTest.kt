package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.InTheWay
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
import kotlin.test.assertTrue

private const val HOME = "a@example.com"
private const val OTHER = "b@example.com"
private const val PLACE = "content://tree/1"

/** docs/DESIGN_CLOUD_1.md, parts C, F and G: a file leaves the phone and comes back, and the last copy is never lost. */
class BackupOnlyFreeTest {

    private val drive = TestDrive()
    private val folder = TestFolder()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private val folderSet = ObjectId.of(ByteArray(16) { (it + 90).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val device = SyncDevice("A", SyncDevice.ANDROID, 0, 0)
    private var seeds = 1
    private val contents = HashMap<ObjectId, ByteArray>()
    private val copyBytes = TestVaultsV2.content(700, seed = 8)
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun UnlockedVaultV2.add(kind: Long = ItemV2.MEDIA_PHOTO, thumb: ByteArray? = TestVaultsV2.content(300)): ObjectId {
        val bytes = TestVaultsV2.content(2_000, seeds++)
        val new = NewItemV2(kind, if (kind == ItemV2.MEDIA_PHOTO) "image/jpeg" else "application/zip", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "a")
        return addItem(new, TestVaultsV2.source(bytes), thumb).id.also { contents[it] = bytes }
    }

    private fun UnlockedVaultV2.sync(copies: Boolean = false) {
        ms += 1000
        syncClock = now
        assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, device, now, if (copies) maker else null, place = HOME))
    }

    private fun attached(fs: VaultFileSystem = MemoryFileSystem(), items: Int = 0, quality: PhotoQuality? = null): UnlockedVaultV2 = TestVaultsV2.create(fs).also { v ->
        v.syncClock = now
        v.attachToSet(drive, setId, now)
        quality?.let { v.setDriveQuality(it, ms) }
        repeat(items) { v.add() }
        if (items > 0) v.sync(copies = quality != null)
    }

    private val UnlockedVaultV2.ids get() = manifest.items.map { it.id }
    private fun UnlockedVaultV2.isHere(id: ObjectId) = fsForSync.exists(paths.blob(id))
    private fun UnlockedVaultV2.copy(id: ObjectId) = manifest.sync?.meta?.item(id)?.driveCopy
    private fun UnlockedVaultV2.free(ids: Collection<ObjectId> = this.ids, folderIsOn: Boolean = false, stillOn: () -> Boolean = { true }) = freeToDrive(drive, device, HOME, ids, now, { folderIsOn }, stillOn)
    private fun UnlockedVaultV2.freeInFolder(ids: Collection<ObjectId> = this.ids, from: BackupDestination = folder, driveIsOn: Boolean = false, stillOn: () -> Boolean = { true }) =
        freeToFolder(from, folderSet, PLACE, ids, driveIsOn, stillOn)
    private fun UnlockedVaultV2.save(change: (com.cairnlabs.core.format.v2.ManifestV2) -> com.cairnlabs.core.format.v2.ManifestV2) =
        commitIndex(change(manifest).copy(generation = manifest.generation + 1), recordSync = false)

    /** What a folder run does: the files of this vault, then its head. */
    private fun UnlockedVaultV2.toFolder(generation: Long = 1, set: ObjectId = folderSet) {
        val m = manifestForBackup(manifest)
        for (item in m.items) for ((name, path) in listOf(SyncNames.blob(item.id) to paths.blob(item.id), SyncNames.thumb(item.thumbId) to paths.thumb(item.thumbId))) {
            if (fsForSync.exists(path)) folder.files[name] = fsForSync.readBytes(path)
        }
        folder.files["head"] = BackupSetV1.writeHead(m, area, keys.indexKey, keys.backupInfoKey, vaultId, set.toByteArray(), generation, ms)
    }

    private fun assertUntouched(v: UnlockedVaultV2, result: FreeResult, why: String) {
        assertEquals(emptySet(), result.freed, why)
        assertTrue(v.manifest.backupOnly.isEmpty() && v.ids.all { v.isHere(it) || v.copy(it) != null }, why)
    }

    // ---- May it at all ----------------------------------------------------------------------------

    @Test
    fun whatForbidsItWhateverTheItemIs() {
        attached(items = 3).use { v ->
            v.toFolder()
            fun refused(why: String, by: (FreeRefusal?) -> Boolean, block: () -> Unit = {}, undo: () -> Unit = {}, on: () -> Boolean = { true }) {
                block()
                for (r in listOf(v.free(stillOn = on), v.freeInFolder(stillOn = on))) {
                    assertTrue(by(r.refused), "$why: ${r.refused}")
                    assertEquals(3, r.left)
                    assertUntouched(v, r, why)
                }
                undo()
            }
            refused("the words", { it == FreeRefusal.WordsNotSaved }, { v.save { it.copy(wordsNotSaved = true) } }, { v.markWordsSaved() })
            refused("off", { it == FreeRefusal.BackupNotOn }, on = { false })
            // Turned off between the proof and the save: asked again under the change lock.
            var asked = 0
            refused("off in the middle", { it == FreeRefusal.BackupNotOn }, on = { ++asked % 2 == 1 })
            refused("an erase", { it == FreeRefusal.NotItsBackup }, { v.save { it.copy(erasePending = true) } }, { v.save { it.copy(erasePending = false) } })
            assertEquals(3, v.free().freed.size, "and then it may")
        }
    }

    @Test
    fun aDecoyFreesNothingAlsoWhenItWasOpenedByItsOwnPin() {
        val fs = MemoryFileSystem()
        val duress = "4646".encodeToByteArray()
        TestVaultsV2.create(fs).use { v ->
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            v.setDuressSecret(duress, TestVaultsV2.hardware)
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v ->
            v.add()
            v.toFolder()
            assertFalse(v.isDecoyForBackup, "it does not know by itself")
            val r = v.freeInFolder()
            assertEquals(FreeRefusal.NotItsBackup, r.refused)
            assertUntouched(v, r, "by its own PIN")
        }
        TestVaultsV2.open(fs, duress).use { v ->
            assertEquals(FreeRefusal.NotItsBackup, v.freeInFolder().refused)
            assertTrue(v.isHere(v.ids.single()))
        }
    }

    @Test
    fun nothingLeavesWhileABigDeleteOfAnotherPhoneWaits(): Unit = attached(items = 5).use { v ->
        val other = TestVaultsV2.phrase().use { p ->
            JoinSource.fromKeys(drive, setId, p)!!.use { s ->
                VaultStoreV2(MemoryFileSystem()).joinFromSet(
                    drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                ).first
            }
        }
        other.use { b ->
            b.syncClock = now
            b.deleteForGood(b.ids.take(3))
            ms += 1000
            b.syncWithSet(drive, SyncDevice("B", SyncDevice.ANDROID, 0, 0), now, place = HOME)
        }
        v.sync()
        assertNotNull(v.manifest.sync!!.heldDeletes)
        for (one in listOf(v.free(listOf(v.ids[4])), v.also { it.toFolder() }.freeInFolder(listOf(v.ids[4])))) assertEquals(FreeRefusal.HeldDeletes, one.refused)
        assertTrue(v.isHere(v.ids[4]))
    }

    @Test
    fun whatNeverLeaves(): Unit = attached(items = 2).use { v ->
        val note = v.addItem(TestVaultsV2.note(), TestVaultsV2.source(TestVaultsV2.content(50)), TestVaultsV2.content(40)).id
        val history = v.addItem(NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, 1, 1, source = ItemV2.SOURCE_INBOX), TestVaultsV2.source(TestVaultsV2.content(60)), TestVaultsV2.content(40)).id
        val binned = v.add()
        v.moveToRecentlyDeleted(listOf(binned), ms)
        v.sync()
        val unsent = v.add()
        v.toFolder()
        val all = listOf(note, history, binned, unsent)
        for (r in listOf(v.free(all), v.freeInFolder(all, driveIsOn = true))) {
            assertNull(r.refused)
            assertEquals(4, r.left)
            assertUntouched(v, r, "never")
        }
        // With no Drive backup nothing waits for Drive.
        assertEquals(setOf(unsent), v.freeInFolder(all).freed)
        for (id in listOf(note, history, binned)) assertTrue(v.isHere(id))
        // A caption that was not told yet changes nothing of the file, and goes up later.
        v.setCaption(v.ids[0], "not told yet")
        assertEquals(1, v.free(listOf(v.ids[0])).freed.size)
        v.sync()
        assertEquals(listOf(unsent), v.manifest.sync!!.pending!!.ops.map { it.targetItem }, "only that of the file that is not to be had for Drive")
    }

    @Test
    fun aPictureNeedsARealPreviewAndAFileOneThatOpens(): Unit = attached(items = 1).use { v ->
        val bare = v.add(thumb = null)
        val file = v.add(ItemV2.MEDIA_FILE, thumb = null)
        val broken = v.ids[0]
        v.sync()
        v.toFolder()
        val thumb = v.paths.thumb(v.manifest.items.first { it.id == broken }.thumbId)
        v.fsForSync.overwriteDurably(thumb, v.fsForSync.size(thumb) - 40, ByteArray(20) { 7 })
        val r = v.free()
        assertEquals(setOf(file), r.freed)
        assertEquals(2, r.left)
        assertEquals(emptySet(), v.freeInFolder(listOf(bare, broken)).freed)
        assertTrue(v.isHere(bare) && v.isHere(broken))
    }

    // ---- The proof -----------------------------------------------------------------------------------

    @Test
    fun driveIsProvenItemByItem() {
        for (sha in listOf(true, false)) {
            drive.files.clear()
            drive.givesSha = sha
            attached(items = 5).use { v ->
                val (whole, changed, short, gone) = v.ids
                val leaving = v.ids[4]
                drive.files.getValue(SyncNames.blob(changed)).let { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
                drive.files[SyncNames.blob(short)] = drive.files.getValue(SyncNames.blob(short)).copyOf(500)
                drive.files.remove(SyncNames.blob(gone))
                v.save { m -> m.copy(sync = m.sync!!.copy(removals = listOf(com.cairnlabs.core.format.v2.Removal(99, leaving, thumb = false)))) }
                val r = v.free()
                assertEquals(setOf(whole), r.freed, "fingerprint: $sha")
                assertEquals(4, r.left)
                assertNull(r.refused)
                assertEquals(listOf(BackupHold(BackupHold.DRIVE, setId, HOME, listOf(HeldItem(whole)))), v.manifest.backupOnly)
                assertTrue(listOf(changed, short, gone, leaving).all { v.isHere(it) })
            }
        }
    }

    /** Its preview too: without it a restore leaves the item out. */
    @Test
    fun anItemWithoutItsPreviewOnDriveStays(): Unit = attached(items = 4).use { v ->
        val (gone, short, leaving, whole) = v.ids
        fun thumb(id: ObjectId) = v.manifest.items.first { it.id == id }.thumbId
        drive.files.remove(SyncNames.thumb(thumb(gone)))
        SyncNames.thumb(thumb(short)).let { drive.files[it] = drive.files.getValue(it).copyOf(100) }
        v.save { m -> m.copy(sync = m.sync!!.copy(removals = listOf(com.cairnlabs.core.format.v2.Removal(99, thumb(leaving), thumb = true)))) }
        assertEquals(setOf(whole), v.free().freed)
        assertTrue(listOf(gone, short, leaving).all { v.isHere(it) })
    }

    /** "Sent" can mean sent to another account: a sync with this set and this account comes first, in every unlock. */
    @Test
    fun nothingLeavesBeforeASyncWithThisSetAndAccount() {
        val disk = MemoryFileSystem()
        attached(disk, items = 2).lock()
        TestVaultsV2.open(disk).use { v ->
            fun refused(why: String) {
                val r = v.free()
                assertIs<InTheWay.NotInSet>(assertIs<FreeRefusal.Drive>(r.refused, why).because.single(), why)
                assertUntouched(v, r, why)
            }
            refused("just unlocked")
            v.sync()
            assertEquals(FreeRefusal.Drive::class, v.freeToDrive(drive, device, OTHER, v.ids, now, { false }) { true }.refused!!::class, "another account")
            v.forgetWhatDriveHolds()
            refused("Drive was turned on anew")
            v.sync()
            assertEquals(2, v.free().freed.size)
        }
    }

    /** What a sync saw on one account says nothing of the hold on another. */
    @Test
    fun anotherAccountsHoldDoesNotLetTheFolderGo(): Unit = attached(items = 1).use { v ->
        val id = v.ids.single()
        v.toFolder()
        assertEquals(setOf(id), v.freeInFolder().freed)
        v.sync()
        v.save { m -> m.copy(backupOnly = m.backupOnly + BackupHold(BackupHold.DRIVE, setId, OTHER, listOf(HeldItem(id)))) }
        assertEquals(emptySet(), v.heldOnlyInFolder(PLACE, HOME, setOf(id)))
        assertEquals(setOf(id), v.heldOnlyInFolder(PLACE, OTHER, setOf(id)))
        assertEquals(setOf(id), v.heldOnlyInFolder(PLACE, HOME, emptySet()), "found by its length alone")
    }

    /** The folder may have only that copy of it, and its next head names the copy only while it is here. */
    @Test
    fun aPhotoThatIsHereAsItsSmallerCopyStaysWhileAFolderIsOn(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        val (small, whole) = v.ids
        v.free(listOf(small))
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, small))
        assertNotNull(v.standIn(small))
        assertEquals(setOf(whole), v.free(folderIsOn = true).freed)
        assertTrue(v.fsForSync.exists(v.paths.blob(v.copy(small)!!.id)))
        assertEquals(setOf(small), v.free(folderIsOn = false).freed)
    }

    /** Until Drive's was compared with it, the smaller copy that is here is the only one known to be whole. */
    @Test
    fun aPhotoWhoseSmallerCopyIsStillHereDoesNotLeaveForTheFolder(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        v.toFolder()
        val (both, one) = v.ids
        v.fsForSync.writeDurably(v.paths.blob(v.copy(both)!!.id), drive.files.getValue(SyncNames.blob(v.copy(both)!!.id)))
        // As a phone that keeps originals wrote the folder.
        folder.files["head"] = BackupSetV1.writeHead(v.manifest, v.area, v.keys.indexKey, v.keys.backupInfoKey, v.vaultId, folderSet.toByteArray(), 2, ms)
        for (id in v.ids) folder.files[SyncNames.blob(id)] = v.fsForSync.readBytes(v.paths.blob(id))
        assertEquals(setOf(one), v.freeInFolder().freed)
        assertTrue(v.isHere(both))
    }

    /** What the other phones need is asked first, and a phone that cannot be read may need anything. */
    @Test
    fun nothingLeavesUnlessTheSetSaysThatItMay(): Unit = attached(items = 2).use { v ->
        val other = "d/${"ab".repeat(16)}/info"
        drive.files[other] = byteArrayOf(1, 2, 3)
        val r = v.free()
        assertIs<InTheWay.PhonesUnreadable>(assertIs<FreeRefusal.Drive>(r.refused).because.single())
        assertUntouched(v, r, "a phone that cannot be read")
        drive.files.remove(other)
        assertEquals(2, v.free().freed.size)
    }

    /** It was compared when it left the phone, and is not read again: that it is there, at its length, is asked every time. */
    @Test
    fun aCheckedCopyMustStillBeThere(): Unit = attached(items = 3, quality = PhotoQuality.SAVER).use { v ->
        val (short, gone, whole) = v.ids
        val name = SyncNames.blob(v.copy(short)!!.id)
        drive.files[name] = drive.files.getValue(name).copyOf(500)
        drive.files.remove(SyncNames.blob(v.copy(gone)!!.id))
        assertEquals(setOf(whole), v.free().freed)
        assertTrue(v.isHere(short) && v.isHere(gone))
    }

    @Test
    fun aCopyThatWasNeverCheckedIsReadOnceAndOpenedWhole(): Unit = attached(items = 3, quality = PhotoQuality.SAVER).use { v ->
        val (good, bad, checked) = v.ids
        assertTrue(v.ids.all { v.copy(it) != null && !v.isHere(v.copy(it)!!.id) }, "their copies left the phone")
        val read = mutableListOf<String>()
        drive.before = { call, name -> if (call.startsWith("read") && name.endsWith(".blob")) read += name }
        assertEquals(setOf(checked), v.free(listOf(checked)).freed)
        assertEquals(emptyList(), read, "it was compared when it left")
        // As after an update from a version that did not compare.
        v.save { m -> m.copy(sync = m.sync!!.copy(copiesCheckedFrom = 0)) }
        val piece = SyncNames.blob(v.copy(bad)!!.id)
        drive.files.getValue(piece).let { it[it.size - 100] = (it[it.size - 100] + 1).toByte() }
        assertEquals(setOf(good), v.free(listOf(good, bad)).freed)
        assertEquals(setOf(SyncNames.blob(v.copy(good)!!.id), piece), read.toSet())
        assertTrue(v.isHere(bad))
        assertEquals(setOf(good, checked), v.manifest.sync!!.contentAbsent.toSet(), "only a copy is left of them")
        assertEquals(v.copy(good), v.manifest.backupOnly.single().items.single { it.id == good }.copy)
        // It comes back as that copy.
        drive.before = { _, _ -> }
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, good))
        assertEquals(v.copy(good), v.standIn(good))
        assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.first { it.id == good }))
        assertTrue(good in v.manifest.sync!!.contentAbsent)
    }

    @Test
    fun aFolderIsReadBackWhole(): Unit = attached(items = 5).use { v ->
        v.toFolder()
        val (whole, changed, short, bare) = v.ids
        val gone = v.ids[4]
        folder.files.getValue(SyncNames.blob(changed)).let { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        folder.files[SyncNames.blob(short)] = folder.files.getValue(SyncNames.blob(short)).copyOf(500)
        folder.files.remove(SyncNames.thumb(v.manifest.items.first { it.id == bare }.thumbId))
        folder.files.remove(SyncNames.blob(gone))
        val unnamed = v.add()
        folder.files[SyncNames.blob(unnamed)] = v.fsForSync.readBytes(v.paths.blob(unnamed))
        folder.files[SyncNames.thumb(v.manifest.items.first { it.id == unnamed }.thumbId)] = byteArrayOf(1)
        val r = v.freeInFolder()
        assertEquals(setOf(whole), r.freed)
        assertEquals(5, r.left)
        assertEquals(listOf(BackupHold(BackupHold.FOLDER, folderSet, PLACE, listOf(HeldItem(whole)))), v.manifest.backupOnly)
        assertTrue(listOf(changed, short, bare, gone, unnamed).all { v.isHere(it) })
    }

    /** The file is there, and a restore would look for another: the folder still names the photo by the smaller copy it had once. */
    @Test
    fun aFileThatTheFoldersHeadDoesNotNameIsNotInTheBackup(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        v.toFolder()
        val (named, other) = v.ids
        val old = v.manifest.withCopies(v.manifest.driveCopies().filterKeys { it == other })
        folder.files["head"] = BackupSetV1.writeHead(old, v.area, v.keys.indexKey, v.keys.backupInfoKey, v.vaultId, folderSet.toByteArray(), 2, ms)
        assertEquals(setOf(named), v.freeInFolder().freed)
        assertTrue(v.isHere(other))
    }

    @Test
    fun aFolderWithoutThisVaultsOwnWholeHeadGetsNothing(): Unit = attached(items = 1).use { v ->
        v.toFolder()
        val head = folder.files.getValue("head")
        fun refused(why: String, spoil: () -> Unit) {
            spoil()
            assertEquals(FreeRefusal.FolderNotReady, v.freeInFolder().refused, why)
            assertTrue(v.isHere(v.ids[0]), why)
            folder.files["head"] = head
            folder.files.remove("head.new")
        }
        refused("no head") { folder.files.remove("head") }
        refused("half replaced") { folder.files["head.new"] = head.copyOf() }
        refused("damaged") { folder.files["head"] = head.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() } }
        refused("of another set") { v.toFolder(set = setId) }
        val none = object : BackupDestination by folder { override fun readBack() = null }
        assertEquals(FreeRefusal.FolderNotReady, v.freeInFolder(from = none).refused, "no folder of this set there")
        assertEquals(1, v.freeInFolder().freed.size)
    }

    @Test
    fun whatChangesBetweenTheProofAndTheSaveStays(): Unit = attached(items = 3).use { v ->
        val (binned, gone, stays) = v.ids
        // The last thing the proof asks of Drive; what is done then is not in the proof.
        var asked = false
        val r = v.free { if (asked) { v.moveToRecentlyDeleted(listOf(binned), ms); v.deleteForGood(gone) }; asked = !asked; true }
        assertEquals(setOf(stays), r.freed)
        assertEquals(setOf(binned, stays), v.ids.toSet())
        assertTrue(v.isHere(binned))
        assertEquals(setOf(stays), v.manifest.listedItems())
    }

    /** The proof was for the smaller copy; by the save the record names the original, which Drive does not have. */
    @Test
    fun aPhotoWhoseRecordNamesAnotherFormByTheSaveStays(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        val (other, stays) = v.ids
        var asked = false
        val r = v.free {
            if (asked) v.save { m -> m.copy(sync = m.sync!!.let { s -> s.copy(meta = s.meta.copy(items = s.meta.items.map { if (it.id == other) it.copy(driveCopy = null) else it })) }) }
            asked = !asked
            true
        }
        assertEquals(setOf(stays), r.freed)
        assertTrue(v.isHere(other))
    }

    // ---- The save, and the files -----------------------------------------------------------------------

    @Test
    fun theyGoInBatchesAndWhatWentStaysGone(): Unit = attached(items = 30).use { v ->
        var generation = v.manifest.generation
        var lists = 0
        drive.before = { call, _ -> if (call == "list" && v.manifest.backupOnly.isNotEmpty()) { lists++; throw DestinationException(Problem.UNREACHABLE) } }
        val r = v.free()
        assertEquals(FREE_AT_ONCE, r.freed.size)
        assertEquals(5, r.left)
        assertEquals(Problem.UNREACHABLE, assertIs<FreeRefusal.Unreached>(r.refused).problem)
        assertEquals(generation + 1, v.manifest.generation, "one save for a batch")
        assertEquals(r.freed, v.manifest.listedItems())
        assertTrue(v.ids.all { v.isHere(it) != (it in r.freed) })
        drive.before = { _, _ -> }
        generation = v.manifest.generation
        assertEquals(5, v.free().freed.size)
        assertEquals(1, v.manifest.backupOnly.size, "one hold for a set at a place")
    }

    /** A phone whose disk refuses the save: nothing may be destroyed. */
    @Test
    fun aSaveThatFailsDestroysNothing() {
        val disk = MemoryFileSystem()
        var full = false
        val fs = object : VaultFileSystem by disk {
            override fun writeDurably(path: String, bytes: ByteArray) = if (full) error("full") else disk.writeDurably(path, bytes)
            override fun rename(from: String, to: String) = if (full && to == "vault/index") error("full") else disk.rename(from, to)
        }
        attached(fs, items = 2).use { v ->
            v.toFolder()
            full = true
            assertFailsWith<IllegalStateException> { v.freeInFolder() }
            assertTrue(v.ids.all { v.isHere(it) })
            assertTrue(v.manifest.backupOnly.isEmpty())
        }
    }

    @Test
    fun aFileThatAnotherItemUsesStays(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        val (a, b) = v.ids
        val shared = v.copy(a)!!
        // P35.17: b's copy is the very same piece, and here.
        v.save { m -> LocalRecord.setCopies(m, mapOf(b to ItemMeta(b, driveCopy = shared)), ms) }
        v.sync(copies = true)
        v.fsForSync.writeDurably(v.paths.blob(shared.id), drive.files.getValue(SyncNames.blob(shared.id)))
        assertEquals(emptySet(), v.free(listOf(a)).freed)
        assertTrue(v.isHere(a) && v.isHere(shared.id), "b still names it")
        assertTrue(v.manifest.backupOnly.isEmpty())
    }

    /** Both are on the list, and their file is one: with it both are back. */
    @Test
    fun aFileThatTwoItemsShareBringsBothBack(): Unit = attached(items = 2).use { v ->
        val (a, b) = v.ids
        val size = v.manifest.items.first { it.id == a }.plaintextSize
        v.save { m -> LocalRecord.setCopies(m, mapOf(b to ItemMeta(b, driveCopy = DriveCopy(a, SyncMeta.QUALITY_SAVER, size, 40, 30))), ms) }
        v.sync()
        v.fsForSync.delete(v.paths.blob(b))
        assertEquals(setOf(a, b), v.free().freed)
        assertFalse(v.isHere(a) || v.isHere(b))
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, a))
        assertTrue(v.manifest.backupOnly.isEmpty())
    }

    /** A repair took the photo in as a file, and its copy went with a delete that the owner took back: the original goes up instead. */
    @Test
    fun aFileWhoseCopyIsNowhereGoesUpAsItIs(): Unit = attached(items = 1, quality = PhotoQuality.SAVER).use { v ->
        val id = v.ids.single()
        val copy = v.copy(id)!!
        v.save { m -> m.copy(items = m.items.map { i -> ItemV2(i.id, i.thumbId, ItemV2.MEDIA_FILE, "image/jpeg", i.plaintextSize, createdAt = 1, addedAt = ms) }) }
        drive.files.remove(SyncNames.blob(copy.id))
        v.setCaption(id, "kept")
        v.sync(copies = true)
        assertEquals(null, v.copy(id))
        assertTrue(SyncNames.blob(id) in drive.files)
        assertEquals(setOf(id), v.free().freed)
    }

    /** The same when the item is replaced instead of deleted: its file is the smaller copy of another, and may be the last. */
    @Test
    fun aReplacedItemLeavesTheFileOfAnother(): Unit = attached(items = 2, quality = PhotoQuality.SAVER).use { v ->
        val (a, b) = v.ids
        fun share(piece: ObjectId) = v.save { m -> LocalRecord.setCopies(m, mapOf(b to ItemMeta(b, driveCopy = v.copy(b)!!.copy(id = piece))), ms) }
        val new = NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 40, height = 30)
        share(a)
        val next = v.replaceItem(a, new, TestVaultsV2.source(TestVaultsV2.content(500)), TestVaultsV2.content(90)).id
        assertTrue(v.isHere(a))
        share(next)
        v.replaceItemDeleting(next, new, TestVaultsV2.source(TestVaultsV2.content(600)), TestVaultsV2.content(90), emptyList())
        assertTrue(v.isHere(next))
    }

    // ---- Stops ----------------------------------------------------------------------------------------------

    /** Every item opens: from the phone, or by bringing it back. */
    private fun assertAllThere(disk: MemoryFileSystem, where: String, back: UnlockedVaultV2.(ObjectId) -> BroughtBack) {
        VaultStoreV2(disk).launchSweep()
        assertEquals(emptyList(), disk.list("vault/tmp"), where)
        TestVaultsV2.open(disk).use { v ->
            v.syncClock = now
            for (item in v.manifest.items) {
                val listed = item.id in v.manifest.listedItems()
                assertEquals(!listed, v.hasContainer(item.id), "$where: a file that is here wins, and one that is not is on the list")
                if (listed) {
                    assertFailsWith<ItemOnlyInBackupException>(where) { v.openItem(item.id) }
                    assertEquals(BroughtBack.HERE, v.back(item.id), where)
                }
                val here = TestVaultsV2.readAll(v, item)
                assertTrue(here.contentEquals(contents.getValue(item.id)) || (v.copy(item.id) != null && here.contentEquals(copyBytes)), where)
                assertEquals(v.standIn(item.id) != null, item.id in v.manifest.sync?.contentAbsent.orEmpty(), "$where: content_absent says which it is")
            }
            assertTrue(v.manifest.backupOnly.isEmpty(), where)
            v.sweepOrphans()
        }
    }

    private fun dieAtEveryStep(before: MemoryFileSystem, act: (UnlockedVaultV2) -> Unit, back: UnlockedVaultV2.(ObjectId) -> BroughtBack): Int {
        fun once(disk: MemoryFileSystem, at: Int?): Int {
            var frozen: MemoryFileSystem? = null
            val fs = CrashingFileSystem(disk) { frozen = disk.copy(); throw SimulatedCrash() }
            val v = TestVaultsV2.open(fs).also { it.syncClock = now }
            val from = fs.steps
            fs.crashAtStep = at?.plus(from)
            // Something may catch the crash and go on, as nothing can after a real one.
            runCatching { act(v) }.exceptionOrNull()?.let { if (it !is SimulatedCrash) throw it }
            runCatching { v.lock() }
            if (at != null) assertNotNull(frozen, "step $at")
            assertAllThere(frozen ?: disk, "step ${at ?: "none"}", back)
            return fs.steps - from
        }
        val steps = once(before.copy(), null)
        for (at in 1..steps) {
            val there = LinkedHashMap(drive.files)
            once(before.copy(), at)
            drive.files.clear()
            drive.files.putAll(there)
        }
        return steps
    }

    @Test
    fun aFreeToDriveThatStopsAnywhereLosesNothing() {
        for (quality in listOf(null, PhotoQuality.SAVER)) {
            drive.files.clear()
            val disk = MemoryFileSystem()
            attached(disk, items = 2, quality = quality).use { v ->
                // One copy that is still here as well, as after an older app's phone was seen.
                v.copy(v.ids[0])?.let { v.fsForSync.writeDurably(v.paths.blob(it.id), drive.files.getValue(SyncNames.blob(it.id))) }
            }
            // As after its first sync.
            assertTrue(dieAtEveryStep(disk, { it.syncedWith = setId to HOME; it.free() }) { bringBackFromDrive(drive, it) } > 10)
        }
    }

    @Test
    fun aFreeToAFolderThatStopsAnywhereLosesNothing() {
        val disk = MemoryFileSystem()
        TestVaultsV2.create(disk).use { v -> repeat(2) { v.add() }; v.toFolder() }
        assertTrue(dieAtEveryStep(disk, { it.freeInFolder() }) { bringBackFromFolder(folder, it) } > 10)
    }

    @Test
    fun bringingBackThatStopsAnywhereLosesNothing() {
        for (quality in listOf(null, PhotoQuality.SAVER)) {
            drive.files.clear()
            val disk = MemoryFileSystem()
            attached(disk, items = 2, quality = quality).use { v -> assertEquals(2, v.free().freed.size) }
            assertTrue(dieAtEveryStep(disk, { v -> v.ids.forEach { v.bringBackFromDrive(drive, it) } }) { bringBackFromDrive(drive, it) } > 10)
        }
    }

    @Test
    fun aNetworkThatFailsAtAnyCallFreesOrKeepsButNeverLoses() {
        var at = 0
        while (true) {
            at++
            drive.files.clear()
            val disk = MemoryFileSystem()
            attached(disk, items = 2).use { v ->
                v.toFolder()
                var calls = 0
                val cut: (String, String) -> Unit = { _, _ -> if (++calls == at) throw DestinationException(Problem.UNREACHABLE) }
                drive.before = cut
                folder.before = cut
                val r = v.free(listOf(v.ids[0]))
                val f = v.freeInFolder(listOf(v.ids[1]))
                drive.before = { _, _ -> }
                folder.before = { _, _ -> }
                if (calls >= at) assertTrue(r.refused is FreeRefusal.Unreached || f.refused is FreeRefusal.Unreached, "call $at")
                for (id in v.ids) assertTrue(v.isHere(id) != (id in v.manifest.listedItems()), "call $at")
                if (calls < at) {
                    assertEquals(2, r.freed.size + f.freed.size)
                    return
                }
            }
        }
    }

    // ---- Bringing back ------------------------------------------------------------------------------------------

    @Test
    fun onlyAWholeFileOfThisItemComesBack(): Unit = attached(items = 2).use { v ->
        val (a, b) = v.ids
        v.free()
        val name = SyncNames.blob(a)
        val good = drive.files.getValue(name)
        fun not(why: String, end: BroughtBack, bytes: ByteArray?) {
            if (bytes == null) drive.files.remove(name) else drive.files[name] = bytes
            assertEquals(end, v.bringBackFromDrive(drive, a), why)
            assertFalse(v.isHere(a), why)
            assertEquals(emptyList(), v.fsForSync.list(v.paths.tmp), why)
            assertTrue(a in v.manifest.listedItems(), why)
        }
        not("gone", BroughtBack.NOT_THERE, null)
        not("one byte", BroughtBack.DAMAGED, good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        not("another length", BroughtBack.DAMAGED, good.copyOf(good.size - 1))
        not("another item's", BroughtBack.DAMAGED, drive.files.getValue(SyncNames.blob(b)))
        drive.files[name] = good
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, a))
        assertContentEquals(contents.getValue(a), TestVaultsV2.readAll(v, v.manifest.items.first { it.id == a }))
        assertEquals(setOf(b), v.manifest.listedItems())
        assertEquals(BroughtBack.NOT_LISTED, v.bringBackFromDrive(drive, a))
        // Deleted by the owner while it was on its way: nothing is left behind.
        drive.before = { call, _ -> if (call == "readRange") v.deleteForGood(b) }
        v.bringBackFromDrive(drive, b)
        assertFalse(b in v.ids)
        v.sweepOrphans()
        assertFalse(v.isHere(b))
    }

    /** Seed 514040544 of [BackupOnlyRandomTest]: a new phone that brought photos back before their previews came, then went to another account. */
    @Test
    fun aPreviewThatIsStillToComeComesWithItsItem(): Unit = attached(items = 3).use { v ->
        val (a, b, c) = v.ids
        assertEquals(3, v.free().freed.size)
        fun preview(id: ObjectId) = v.manifest.items.single { it.id == id }.thumbId
        for (id in v.ids) v.fsForSync.delete(v.paths.thumb(preview(id)))

        // No network by then, and one that does not open: the photo is back all the same.
        drive.before = { call, name -> if (call == "readRange" && name.endsWith(".thumb")) throw DestinationException(Problem.UNREACHABLE) }
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, a))
        drive.before = { _, _ -> }
        val name = SyncNames.thumb(preview(b))
        val good = drive.files.getValue(name)
        drive.files[name] = good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, b))
        drive.files[name] = good
        assertTrue(listOf(a, b).all { v.isHere(it) && !v.fsForSync.exists(v.paths.thumb(preview(it))) })
        assertEquals(emptyList(), v.fsForSync.list(v.paths.tmp))

        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, c))
        assertContentEquals(drive.files.getValue(SyncNames.thumb(preview(c))), v.fsForSync.readBytes(v.paths.thumb(preview(c))))
        val other = TestDrive()
        v.forgetWhatDriveHolds()
        ms += 1000
        assertIs<VaultSyncOutcome.Synced>(v.syncWithSet(other, device, now, null, place = "b@example.com"))
        assertTrue(SyncNames.blob(c) in other.files && SyncNames.thumb(preview(c)) in other.files)
    }

    @Test
    fun theOriginalComesBackWhereItIsThere(): Unit = attached(items = 1, quality = PhotoQuality.SAVER).use { v ->
        val id = v.ids.single()
        val original = v.fsForSync.readBytes(v.paths.blob(id))
        v.free()
        assertEquals(listOf(id), v.manifest.sync!!.contentAbsent)
        drive.files[SyncNames.blob(id)] = original
        assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, id))
        assertContentEquals(contents.getValue(id), TestVaultsV2.readAll(v, v.manifest.items.single()))
        assertEquals(emptyList(), v.manifest.sync!!.contentAbsent)
    }

    /** The record names another form by now, which is nowhere: what the list says comes back, and the same save names it. */
    @Test
    fun theFormThatTheListNamesComesBackUnderItsOwnName() {
        val disk = MemoryFileSystem()
        attached(disk, items = 2, quality = PhotoQuality.SAVER).use { v ->
            v.free()
            val (told, waiting) = v.ids
            val old = v.ids.associateWith { v.copy(it)!! }
            val newer = DriveCopy(ObjectId.of(ByteArray(16) { 0x55 }), SyncMeta.QUALITY_SAVER, 900, 20, 15)
            v.save { m -> LocalRecord.setCopies(m, mapOf(told to ItemMeta(told, driveCopy = newer), waiting to ItemMeta(waiting)), ms) }
        }
        val listed = disk.copy()
        TestVaultsV2.open(disk).use { v ->
            v.syncClock = now
            val (told, waiting) = v.ids
            val held = v.manifest.backupOnly.single().items.associate { it.id to it.copy }
            v.save { m -> m.copy(sync = m.sync!!.copy(pending = null, heldDeletes = SyncChange(listOf(SyncOp.purge(waiting, m.sync!!.clock))))) }
            for (id in listOf(told, waiting)) {
                val generation = v.manifest.generation
                assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, id))
                assertEquals(generation + 1, v.manifest.generation, "off the list and named in one save")
                assertEquals(held.getValue(id), v.copy(id))
                assertContentEquals(copyBytes, TestVaultsV2.readAll(v, v.manifest.items.first { it.id == id }))
                assertTrue(id in v.manifest.sync!!.contentAbsent)
            }
            assertEquals(listOf(told), v.manifest.sync!!.pending!!.ops.map { it.targetItem }, "nothing is said of one whose delete waits for the owner")
            v.sweepOrphans()
            assertTrue(v.ids.all { v.hasContainer(it) })
        }
        assertTrue(dieAtEveryStep(listed, { v -> v.ids.forEach { v.bringBackFromDrive(drive, it) } }) { bringBackFromDrive(drive, it) } > 10)
    }

    // ---- The unlock ------------------------------------------------------------------------------------------------

    @Test
    fun aFullDiskAtTheUnlockDoesNotKeepTheOwnerOut() {
        val disk = MemoryFileSystem()
        val id = TestVaultsV2.create(disk).use { v ->
            val id = v.add()
            v.save { it.copy(backupOnly = listOf(BackupHold(BackupHold.FOLDER, folderSet, PLACE, listOf(HeldItem(id))))) }
            id
        }
        val full = object : VaultFileSystem by disk {
            override fun writeDurably(path: String, bytes: ByteArray) = if (path.endsWith("index")) error("full") else disk.writeDurably(path, bytes)
            override fun rename(from: String, to: String) = if (to == "vault/index") error("full") else disk.rename(from, to)
        }
        TestVaultsV2.open(full).use { v -> assertContentEquals(contents.getValue(id), TestVaultsV2.readAll(v, v.manifest.items.single())) }
        val before = TestVaultsV2.open(disk).use { v -> assertTrue(v.manifest.backupOnly.isEmpty()); v.manifest.generation }
        TestVaultsV2.open(disk).use { assertEquals(before, it.manifest.generation, "and only one save") }
    }

    // ---- Repair, the .vault file, the erase -----------------------------------------------------------------------------

    private fun repaired(fs: VaultFileSystem) = TestVaultsV2.phrase().use { p ->
        VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false)
    }

    @Test
    fun aRepairKeepsWhatIsInTheBackupWithoutAsking() {
        for (quality in listOf(null, PhotoQuality.SAVER)) {
            drive.files.clear()
            val disk = MemoryFileSystem()
            val (list, broken) = attached(disk, items = 3, quality = quality).use { v ->
                assertEquals(2, v.free(v.ids.take(2)).freed.size)
                v.manifest.backupOnly to v.ids[0]
            }
            // What is here of it is damaged: it must not be taken for the file.
            disk.writeDurably("vault/files/${broken.toHex()}.blob", ByteArray(6_000) { 5 })
            val r = repaired(disk)
            assertFalse(r.rebuiltIndex)
            assertEquals(emptyList(), r.droppedItems)
            r.vault.use { v ->
                assertEquals(3, v.manifest.items.size)
                assertEquals(list, v.manifest.backupOnly)
                assertFalse(v.isHere(broken))
                assertFalse(v.indexWasLost)
                for (id in v.ids.take(2)) assertEquals(BroughtBack.HERE, v.bringBackFromDrive(drive, id))
            }
        }
    }

    /** A file with no item becomes one: Drive hears of it like of any new item, and before that it may not leave. */
    @Test
    fun whatARepairTakesInGoesToDriveBeforeItMayLeave() {
        val disk = MemoryFileSystem()
        val (kept, stray) = attached(disk, items = 1).use { v ->
            val kept = v.ids.single()
            val before = v.manifest
            val stray = v.add()
            // As a stop between the file and the index leaves it: nobody was told.
            v.save { m -> m.copy(items = before.items, sync = before.sync) }
            kept to stray
        }
        val r = repaired(disk)
        assertEquals(listOf(stray), r.adoptedItems)
        r.vault.use { v ->
            drive.files[SyncNames.blob(stray)] = disk.readBytes(v.paths.blob(stray))
            v.manifest.items.first { it.id == stray }.thumbId.let { drive.files[SyncNames.thumb(it)] = disk.readBytes(v.paths.thumb(it)) }
            v.syncedWith = setId to HOME
            assertEquals(setOf(kept), v.free().freed, "its file is on Drive, and no record names it")
            assertEquals(listOf(stray), v.manifest.sync!!.pending?.ops?.map { it.targetItem })
            v.sync()
            assertTrue(told().any { it == stray }, "the set knows of it")
            assertTrue(v.isHere(stray))
        }
    }

    /** What a phone that joins now would be told of. */
    private fun told(): List<ObjectId> = TestVaultsV2.phrase().use { p ->
        JoinSource.fromKeys(drive, setId, p)!!.use { s ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device, replace = false, now = now).first
        }.use { v -> v.ids }
    }

    /** Items from before the vault synced are at clock 0. They are in the set's records like any other. */
    @Test
    fun itemsFromBeforeTheSetMayLeaveToo() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            repeat(2) { v.add() }
            v.syncClock = now
            v.attachToSet(drive, setId, now)
            v.sync()
            assertEquals(2, v.free().freed.size)
        }
    }

    @Test
    fun aRepairThatStopsAnywhereKeepsTheList() {
        val before = MemoryFileSystem()
        TestVaultsV2.create(before).use { v -> repeat(2) { v.add() }; v.toFolder(); v.freeInFolder(listOf(v.ids[0])) }
        val counter = CrashingFileSystem(before.copy()).also { repaired(it).vault.close() }
        for (at in 1..counter.steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash> { repaired(CrashingFileSystem(disk, at)) }
            VaultStoreV2(disk).launchSweep()
            val v = runCatching { TestVaultsV2.open(disk) }.getOrElse { repaired(disk).vault }
            v.use {
                assertEquals(1, it.manifest.listedItems().size, "step $at")
                for (id in it.ids) if (id in it.manifest.listedItems()) assertEquals(BroughtBack.HERE, it.bringBackFromFolder(folder, id)) else assertTrue(it.isHere(id))
            }
        }
    }

    @Test
    fun aBackupFileLeavesOutWhatIsOnlyInAnotherBackupAndSaysHowMany(): Unit = attached(items = 3).use { v ->
        val (cover, linked, last) = v.ids
        val album = v.createAlbum("Lake", ms)
        v.addToAlbum(album.id, listOf(cover, last))
        v.save { m -> m.copy(albums = m.albums.map { it.copy(coverItemId = cover) }, items = m.items.map { if (it.id == last) it.copy(linkedIds = listOf(cover, linked)) else it }) }
        v.sync()
        assertEquals(setOf(cover), v.free(listOf(cover)).freed)
        val sink = MemorySink()
        val made = v.makeBackupFile(sink, createdAt = 7)
        assertEquals(1, made.leftOut)
        assertEquals(sink.toByteArray().size.toLong(), made.bytes)
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(sink.toByteArray()), p).use { b ->
                assertEquals(setOf(linked, last), b.manifest.items.map { it.id }.toSet())
                assertEquals(listOf(linked), b.manifest.items.first { it.id == last }.linkedIds)
                assertNull(b.manifest.albums.single().coverItemId)
                assertTrue(b.manifest.backupOnly.isEmpty())
            }
        }
        assertEquals(setOf(cover), v.manifest.listedItems(), "the vault itself keeps it")
        assertEquals(3, v.manifest.items.size)
        // One that is not on the list and not here is damage, as ever.
        v.fsForSync.delete(v.paths.blob(linked))
        assertFailsWith<com.cairnlabs.core.format.v2.DamagedV2Exception> { v.makeBackupFile(MemorySink(), createdAt = 7) }
    }

    /** Part G: `tmp/` may hold a file on its way in or out, and the erase must not leave it. */
    @Test
    fun theDuressEraseTakesTmpToo() {
        val fs = MemoryFileSystem()
        val duress = "4646".encodeToByteArray()
        val half = TestVaultsV2.create(fs).use { v ->
            val id = v.add()
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            v.setDuressSecret(duress, TestVaultsV2.hardware)
            "vault/tmp/${id.toHex()}.blob".also { fs.rename("vault/files/${id.toHex()}.blob", it) }
        }
        TestVaultsV2.open(fs, duress).use { v ->
            v.continueDuressErase()
            // What this area is adding at that moment is its own, though nothing can tell yet.
            val mine = v.beginItem().also { it.write(TestVaultsV2.content(3_000_000)) }
            val list = v.eraseList()
            assertTrue(half in list.paths && list.paths.none { it.startsWith("vault/tmp") && it != half }, "${list.paths}")
            list.run(fs)
            assertFalse(fs.exists(half))
            val item = mine.commit(TestVaultsV2.photo(), null)
            assertContentEquals(TestVaultsV2.content(3_000_000), TestVaultsV2.readAll(v, item))
        }
    }

    @Test
    fun deletingADecoyTakesItsFileFromTmp() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) } }
        val name = TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v -> v.add().toHex() + ".blob" }
        fs.rename("vault/files/$name", "vault/tmp/$name")
        TestVaultsV2.open(fs).use { v -> v.deleteDecoy() }
        assertFalse(fs.exists("vault/tmp/$name"))
    }
}
