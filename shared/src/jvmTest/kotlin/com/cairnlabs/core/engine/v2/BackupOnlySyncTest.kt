package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.InTheWay
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.NoteAnswer
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.reflect.KClass
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** §8.4, §26.9, §26.14: what a sync does with items that are only in the backup, and the note it keeps on Drive for the other phones. */
class BackupOnlySyncTest {

    private val drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private val folderSet = ObjectId.of(ByteArray(16) { (it + 90).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1
    private val copyBytes = TestVaultsV2.content(700, seed = 8)
    private var made = 0
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> made++; EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId

    private fun UnlockedVaultV2.sync(name: String = "A", on: TestDrive = drive, account: String = HOME, copies: Boolean = false): VaultSyncOutcome.Synced {
        ms += 1000
        syncClock = now
        return assertIs<VaultSyncOutcome.Synced>(syncWithSet(on, device(name), now, if (copies) maker else null, place = account))
    }

    private fun attached(fs: MemoryFileSystem = MemoryFileSystem()): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(drive, setId, now)
    }

    private fun UnlockedVaultV2.add(name: String = "IMG.jpg"): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    )

    private fun join(fs: MemoryFileSystem = MemoryFileSystem(), name: String = "B", on: TestDrive = drive): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(on, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                on, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    private fun UnlockedVaultV2.free(vararg ids: ObjectId, name: String = "A"): Set<ObjectId> = freed(drive, HOME, ids.toList(), device(name), now)
    private fun UnlockedVaultV2.isHere(id: ObjectId) = fsForSync.exists(paths.blob(id))
    private fun UnlockedVaultV2.info(on: TestDrive = drive) = DeviceRecordV1.openInfo(on.files.getValue(SyncNames.info(me)), keys.syncKey, vaultId, area, me).second
    private fun UnlockedVaultV2.seenVersion(on: TestDrive = drive) = DeviceRecordV1.readHead(on.files.getValue(SyncNames.seen(me))).version
    private fun UnlockedVaultV2.list(vararg holds: BackupHold) = commitIndex(manifest.copy(generation = manifest.generation + 1, backupOnly = holds.toList()), recordSync = false)
    private fun hold(vararg ids: ObjectId, place: String = HOME) = BackupHold(BackupHold.DRIVE, setId, place, ids.map { HeldItem(it) })

    // ---- The pull (part B) ---------------------------------------------------------------------

    @Test
    fun aFreedItemStaysAwayAndItsPreviewStillComes() = attached().use { a ->
        val ids = List(6) { a.add().id }
        a.sync()
        assertEquals(setOf(ids[0]), a.free(ids[0]))
        assertFalse(a.isHere(ids[0]))
        val thumb = a.paths.thumb(a.manifest.items.single { it.id == ids[0] }.thumbId)
        a.fsForSync.delete(thumb)
        repeat(2) { a.sync() }
        assertFalse(a.isHere(ids[0]), "it came back")
        assertTrue(a.fsForSync.exists(thumb))
        assertEquals(listOf(hold(ids[0])), a.manifest.backupOnly)
        assertTrue(a.isBack(drive, ids[0]))
        a.sync()
        assertTrue(a.isHere(ids[0]) && a.manifest.backupOnly.isEmpty())
    }

    @Test
    fun aPieceThatIsGoneIsCountedAndAnotherPhoneSendsItAgain() = attached().use { a ->
        val ids = List(3) { a.add().id }
        a.sync()
        join().use { b ->
            a.free(ids[0])
            drive.files.remove(SyncNames.blob(ids[0]))
            val r = a.sync()
            assertEquals(1, r.missingFromBackup)
            assertEquals(listOf(hold(ids[0])), a.manifest.backupOnly, "it stays listed")
            assertEquals(3, a.manifest.items.size)
            assertEquals(1L, a.info().reliesOn, "and the note stands")
            b.sync("B")
            assertEquals(0, a.sync().missingFromBackup)
            assertTrue(a.isBack(drive, ids[0]))
        }
    }

    @Test
    fun aPieceOfTheWrongLengthIsNoHold() = attached().use { a ->
        val id = a.add().id
        a.add()
        a.sync()
        a.free(id)
        drive.files[SyncNames.blob(id)] = drive.files.getValue(SyncNames.blob(id)).copyOf(500)
        assertEquals(1, a.sync().missingFromBackup)
    }

    /** §8.4: the set id is the same on another account; only the email tells them apart. */
    @Test
    fun anotherAccountIsAnotherPlace() = attached().use { a ->
        val ids = List(4) { a.add().id }
        a.sync()
        a.free(ids[0])
        val other = TestDrive()
        a.forgetWhatDriveHolds()
        val r = a.sync(on = other, account = OTHER)
        assertEquals(listOf(0, 1), listOf(r.lost, r.elsewhere))
        assertEquals(0, a.itemsLost())
        assertEquals(0, r.missingFromBackup, "it was never said to be here")
        assertEquals(0L, a.info(other).reliesOn, "nothing is only here")
        assertEquals(listOf(hold(ids[0])), a.manifest.backupOnly)
        assertEquals(ids.drop(1).toSet(), told(a, other).toSet(), "no record names what this account lacks")
        assertFalse(a.hasMoreForDrive(), "and nothing waits for it")

        // The owner copied the file over, so this set has it too: a second hold, for free.
        other.files[SyncNames.blob(ids[0])] = drive.files.getValue(SyncNames.blob(ids[0]))
        assertEquals(0, a.sync(on = other, account = OTHER.uppercase()).elsewhere)
        assertEquals(2, a.manifest.backupOnly.size)
        assertEquals(setOf(ids[0]), a.manifest.backupOnly[1].items.map { it.id }.toSet())
        assertEquals(1L, a.info(other).reliesOn)
        assertEquals(ids.toSet(), told(a, other).toSet())
        a.sync(on = other, account = OTHER)
        assertEquals(2, a.manifest.backupOnly.size, "one hold for a place, however it is spelled")

        // Back at the old one nothing had to be repaired.
        a.forgetWhatDriveHolds()
        assertEquals(0, a.sync().elsewhere)
        assertEquals(ids.toSet(), told(a, drive).toSet())
        assertTrue(a.isBack(drive, ids[0]))
    }

    /** An item held as its smaller copy is in `content_absent` too, which was asked first: the new account's records named it. */
    @Test
    fun anItemHeldAsItsCopyIsNotNamedOnAnotherAccountEither() = attached().use { a ->
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val ids = List(3) { a.add().id }
        a.sync(copies = true)
        assertEquals(setOf(ids[0]), a.free(ids[0]))
        assertTrue(ids[0] in a.manifest.sync!!.contentAbsent)
        val other = TestDrive()
        a.forgetWhatDriveHolds()
        val r = a.sync(on = other, account = OTHER, copies = true)
        assertEquals(listOf(0, 1, 0), listOf(r.lost, r.elsewhere, r.waiting))
        assertEquals(ids.drop(1).toSet(), told(a, other).toSet())
    }

    /**
     * A job sent a record that no sync counted before the account changed. Its number, used again on the other account for more,
     * would hide on coming back that this one lacks the rest: a photo freed then would be in no record there.
     */
    @Test
    fun whatWentToAnotherAccountIsMissedOnComingBack() = attached().use { a ->
        a.add()
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            a.setFavourite(a.manifest.items[0].id, true)
            a.goesOnFrom(null)
            val box = assertNotNull(a.sealOutbox(null, VaultCrypto::randomBytes))
            drive.files[SyncNames.log(a.me, box.n)] = box.record
            val late = a.add().id
            val other = TestDrive()
            a.forgetWhatDriveHolds()
            a.sync(on = other, account = OTHER)
            a.forgetWhatDriveHolds()
            a.sync()
            assertEquals(setOf(late), a.free(late))
            assertTrue(late in told(a, drive))
            b.sync("B")
            assertEquals(a.manifest.items.map { it.id }.toSet(), b.manifest.items.map { it.id }.toSet())
        }
    }

    /**
     * B knows A from the other account alone, by numbers above all that A wrote here. What A has only here no record there names, so
     * B hears of it here or never.
     */
    @Test
    fun whatWasReadOnOneAccountDoesNotCountOnAnother() = attached().use { a ->
        val ids = List(4) { a.add().id }
        a.sync()
        assertEquals(setOf(ids[0]), a.free(ids[0]))
        val other = TestDrive()
        a.forgetWhatDriveHolds()
        a.sync(on = other, account = OTHER)
        join(on = other).use { b ->
            b.sync("B", on = other, account = OTHER)
            assertEquals(ids.drop(1).toSet(), b.manifest.items.map { it.id }.toSet())
            assertTrue(b.manifest.sync!!.seenFrom(a.me) > 0)
            b.forgetWhatDriveHolds()
            assertTrue(b.manifest.sync!!.seen.isEmpty())
            b.sync("B")
            assertEquals(ids.toSet(), b.manifest.items.map { it.id }.toSet())
            assertTrue(b.isHere(ids[0]))
        }
    }

    private fun UnlockedVaultV2.syncAs(name: String, cloud: Boolean, copies: Boolean = false): VaultSyncOutcome.Synced {
        ms += 1000
        return assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, device(name), now, if (copies) maker else null, place = HOME, cloudItems = cloud, smallFiles = 0L))
    }

    private fun UnlockedVaultV2.asked() = manifest.sync!!.heldDeletes?.ops.orEmpty()

    /**
     * A deletes 4 of 16 photos, so B's owner is asked. Before the answer B adds 6 more, of which 4 are no longer many, and reads A's delete once
     * more: everything again after Drive was off and on, or, with [snapshot], a newer snapshot of A. With the switch on and off; [then] gets the four.
     */
    private fun askedAndReadAgain(also: Int = 0, snapshot: Boolean = false, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, four: List<ObjectId>, cloud: Boolean) -> Unit) {
        for (cloud in listOf(false, true)) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(16) { a.add().id }
                a.sync()
                join().use { b ->
                    b.syncAs("B", cloud); a.sync()
                    val four = ids.take(4)
                    a.deleteForGood(four)
                    a.sync(); b.syncAs("B", cloud)
                    val asked = b.asked()
                    assertEquals(four.toSet(), asked.mapNotNull { it.targetItem }.toSet())
                    repeat(6) { b.add() }
                    if (also > 0) a.deleteForGood(ids.takeLast(also))
                    if (snapshot) a.forgetWhatDriveHolds() else b.forgetWhatDriveHolds()
                    a.sync()
                    repeat(2) { b.syncAs("B", cloud) }
                    assertTrue(four.all { id -> b.manifest.items.any { it.id == id } && b.isHere(id) }, "deleted without an answer, cloud items $cloud")
                    assertEquals(asked, b.asked(), "asked once")
                    assertEquals(22 - also, b.manifest.items.size, "a later small delete goes through, cloud items $cloud")
                    then(a, b, four, cloud)
                }
            }
        }
    }

    @Test
    fun aBigDeleteReadAgainAfterDriveWasOffStillWaitsAndKeepBringsAllBack() = askedAndReadAgain { a, b, four, cloud ->
        b.decideHeldDeletes(keep = true, nowMs = ms)
        repeat(2) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(22, v.manifest.items.size)
            assertTrue(four.all { v.isHere(it) }, "cloud items $cloud")
        }
    }

    /** "Delete them here too" was about the number on the page; a sync that held more meanwhile must not have those deleted as well. */
    @Test
    fun aYesToFewerHeldDeletesThanThereAreDeletesNothingAndIsAskedAgain() = askedAndReadAgain { _, b, four, cloud ->
        val held = b.asked().mapNotNull { it.targetItem }.distinct().size
        b.decideHeldDeletes(keep = false, nowMs = ms, count = held - 1)
        assertTrue(four.all { id -> b.manifest.items.any { it.id == id } && b.isHere(id) }, "deleted without being asked about, cloud items $cloud")
        assertTrue(b.asked().isNotEmpty(), "still asked")
        b.decideHeldDeletes(keep = false, nowMs = ms, count = held)
        assertTrue(b.asked().isEmpty())
        assertTrue(four.none { b.isHere(it) }, "cloud items $cloud")
    }

    @Test
    fun aBigDeleteReadAgainStillDeletesAllOnceTheOwnerSaysSo() = askedAndReadAgain(also = 1) { a, b, four, cloud ->
        b.decideHeldDeletes(keep = false, nowMs = ms)
        repeat(3) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(17, v.manifest.items.size)
            assertTrue(four.none { v.isHere(it) }, "cloud items $cloud")
        }
        assertTrue(four.none { SyncNames.blob(it) in drive.files })
    }

    /** The older way in, with nothing off or changed: another phone's next snapshot says the same deletes once more. */
    @Test
    fun aBigDeleteReadAgainInANewerSnapshotStillWaits() = askedAndReadAgain(snapshot = true) { a, b, four, cloud ->
        b.decideHeldDeletes(keep = true, nowMs = ms)
        repeat(2) { b.syncAs("B", cloud); a.sync() }
        assertEquals(22, a.manifest.items.size)
        assertTrue(four.all { a.isHere(it) && b.isHere(it) }, "cloud items $cloud")
    }

    /**
     * §26.7: B's owner is asked about 4 of 16 photos when A removes B from the backup. B adds 6 more, of which 4 are no longer many, reads the
     * notice or not, and joins again as a new phone. It reads A's deletes from the start then. [then] gets the four.
     */
    private fun askedRemovedAndBack(cloud: Boolean, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, four: List<ObjectId>, how: String) -> Unit) {
        for (readsTheNotice in listOf(false, true)) {
            val how = "cloud items $cloud, notice read $readsTheNotice"
            drive.files.clear()
            attached().use { a ->
                val ids = List(16) { a.add().id }
                a.sync()
                join().use { b ->
                    b.syncAs("B", cloud); a.sync()
                    val four = ids.take(4)
                    a.deleteForGood(four)
                    a.sync(); b.syncAs("B", cloud)
                    assertEquals(four.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), how)
                    a.removeSyncDevice(drive, b.me, a.manifest.sync!!.seenFrom(b.me), now)
                    assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(drive, device("B"), now, null, place = HOME, cloudItems = cloud, smallFiles = 0L))
                    if (readsTheNotice) b.markTakenOverRead()
                    repeat(6) { b.add() }
                    a.sync()
                    assertEquals(0, b.askedAbout(), "nobody is asked while it is removed, $how")
                    for (keep in listOf(true, false)) b.decideHeldDeletes(keep, nowMs = ms)
                    assertEquals(22, b.manifest.items.size, how)
                    assertEquals(four.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), "the question waits, $how")

                    b.attachToSet(drive, setId, now)
                    assertEquals(4, b.askedAbout(), "asked before the first sync too, $how")
                    repeat(2) { b.syncAs("B", cloud); a.sync() }
                    assertTrue(four.all { id -> b.manifest.items.any { it.id == id } && b.isHere(id) }, "deleted without an answer, $how")
                    assertEquals(four.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), "asked again, $how")
                    then(a, b, four, how)
                }
            }
        }
    }

    private fun keptAfterJoiningAgain(cloud: Boolean) = askedRemovedAndBack(cloud) { a, b, four, how ->
        b.decideHeldDeletes(keep = true, nowMs = ms)
        repeat(2) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(22, v.manifest.items.size, how)
            assertTrue(four.all { v.isHere(it) }, how)
        }
    }

    private fun deletedAfterJoiningAgain(cloud: Boolean) = askedRemovedAndBack(cloud) { a, b, four, how ->
        b.decideHeldDeletes(keep = false, nowMs = ms)
        repeat(3) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(18, v.manifest.items.size, how)
            assertTrue(four.none { v.isHere(it) }, how)
        }
        assertTrue(four.none { SyncNames.blob(it) in drive.files }, how)
    }

    /**
     * §10.4, §26.8: B's owner is asked about 4 of 16 photos, and B's index is lost before the answer. The repair finds the files and nothing else, so nobody knows of the
     * question any more. B adds 6 photos, and joins the set again as a new phone. [then] gets the four.
     */
    private fun askedAndIndexLost(cloud: Boolean, forGood: Boolean, many: Int = 4, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, gone: List<ObjectId>, how: String) -> Unit) {
        val how = "cloud items $cloud, for good $forGood, $many"
        drive.files.clear()
        attached().use { a ->
            val ids = List(16) { a.add().id }
            a.sync()
            val disk = MemoryFileSystem()
            val gone = ids.take(many)
            join(disk).use { b ->
                b.syncAs("B", cloud); a.sync()
                if (forGood) a.deleteForGood(gone) else a.moveToRecentlyDeleted(gone, ms)
                a.sync()
                if (many == 4) {
                    b.syncAs("B", cloud)
                    assertEquals(gone.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), how)
                }
            }
            indexLost(disk, cloud).use { b ->
                repeat(6) { b.add() }
                b.attachToSet(drive, setId, now)
                repeat(2) { b.syncAs("B", cloud); a.sync() }
                assertTrue(gone.all { id -> b.manifest.items.any { it.id == id && it.deletedAt == 0L } && b.isHere(id) }, "deleted without an answer, $how")
                assertEquals(gone.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), "asked again, $how")
                assertEquals(22, b.manifest.items.size, how)
                then(a, b, gone, how)
            }
        }
    }

    private fun lostIndexInAllWays(then: (a: UnlockedVaultV2, b: UnlockedVaultV2, gone: List<ObjectId>, how: String, cloud: Boolean, forGood: Boolean) -> Unit) {
        for (cloud in listOf(false, true)) for (forGood in listOf(false, true)) for (many in listOf(4, 1)) {
            askedAndIndexLost(cloud, forGood, many) { a, b, gone, how -> then(a, b, gone, how, cloud, forGood) }
        }
    }

    @Test
    fun aPhoneThatLostItsIndexAsksAboutEveryDeleteAndKeepBringsAllBack() = lostIndexInAllWays { a, b, gone, how, cloud, _ ->
        b.decideHeldDeletes(keep = true, nowMs = ms)
        repeat(2) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(22, v.manifest.items.count { it.deletedAt == 0L }, how)
            assertTrue(gone.all { v.isHere(it) }, how)
        }
    }

    @Test
    fun aPhoneThatLostItsIndexDeletesOnceTheOwnerSaysSoAndThenGoesOnAsEver() = lostIndexInAllWays { a, b, gone, how, cloud, forGood ->
        b.decideHeldDeletes(keep = false, nowMs = ms)
        repeat(3) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(if (forGood) emptySet() else gone.toSet(), v.manifest.items.filter { it.id in gone && it.deletedAt != 0L }.map { it.id }.toSet(), how)
            assertEquals(22 - gone.size, v.manifest.items.count { it.deletedAt == 0L }, how)
            if (forGood) assertTrue(gone.none { v.isHere(it) }, how)
        }
        if (forGood) {
            // B's old place in the set never read the deletes, so the files wait for it until it is removed.
            a.removeSyncDevice(drive, a.manifest.sync!!.seen.single { it.deviceId != b.me }.deviceId, Long.MAX_VALUE, now)
            repeat(3) { a.sync(); b.syncAs("B", cloud) }
            assertTrue(gone.none { SyncNames.blob(it) in drive.files }, how)
        }
        // From now on a small delete goes through without a question.
        val next = a.manifest.items.first { it.deletedAt == 0L }.id
        a.deleteForGood(listOf(next))
        a.sync(); b.syncAs("B", cloud)
        assertTrue(b.manifest.items.none { it.id == next } && b.asked().isEmpty(), how)
    }

    /** [disk]'s vault with its index lost, as the 12 words bring it back: the files are there, and no name, date or question. */
    private fun indexLost(disk: MemoryFileSystem, cloud: Boolean = false): UnlockedVaultV2 {
        disk.writeDurably("vault/index", ByteArray(disk.size("vault/index").toInt()))
        val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, cloudItems = cloud) }
        assertTrue(r.rebuiltIndex)
        return r.vault.also { it.syncClock = now }
    }

    /** Photos from before Drive was on have no clock. "Keep" of one that was deleted for good on the other phone brings it back as it was there, not as the repair made it. */
    @Test
    fun keepAfterALostIndexBringsThePhotoBackWithItsNameAndDate() {
        for (cloud in listOf(false, true)) for (forGood in listOf(false, true)) {
            val how = "cloud items $cloud, for good $forGood"
            drive.files.clear()
            TestVaultsV2.create(MemoryFileSystem()).use { a ->
                a.syncClock = now
                val all = List(8) { a.add("IMG_$it.jpg") }
                a.attachToSet(drive, setId, now)
                a.sync()
                val disk = MemoryFileSystem()
                join(disk).use { it.syncAs("B", cloud); a.sync() }
                val gone = all.take(3)
                if (forGood) a.deleteForGood(gone.map { it.id }) else a.moveToRecentlyDeleted(gone.map { it.id }, ms)
                a.sync()
                ms += 60_000
                indexLost(disk, cloud).use { b ->
                    b.attachToSet(drive, setId, now)
                    repeat(2) { b.syncAs("B", cloud); a.sync() }
                    assertEquals(3, b.askedAbout(), how)
                    b.decideHeldDeletes(keep = true, nowMs = ms)
                    repeat(2) { b.syncAs("B", cloud); a.sync() }
                    for (v in listOf(a, b)) for (was in all) {
                        val item = v.manifest.items.single { it.id == was.id }
                        assertEquals(listOf<Any?>(was.originalName, was.addedAt, was.createdAt, was.thumbId, 0L), listOf<Any?>(item.originalName, item.addedAt, item.createdAt, item.thumbId, item.deletedAt), how)
                        assertTrue(v.isHere(was.id), how)
                    }
                }
            }
        }
    }

    /** It begins as a JPEG does, so a repair takes it for a photo, which waits for a smaller copy at High and Saver. */
    private fun UnlockedVaultV2.jpeg(name: String): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }), TestVaultsV2.content(300),
    )

    /**
     * Drive is off when the index is lost, and is turned on again at High or Saver: before the first sync the phone knows no name, date or preview of what the
     * repair found, so it says nothing of them to the others. What the owner did to such a photo meanwhile counts. [dated]: photos the set has a clock of; else from before Drive was on.
     */
    private fun joinedAtAQualityAfterALostIndex(gone: Int = 0, before: (b: UnlockedVaultV2, ids: List<ObjectId>) -> Unit = { _, _ -> }, meanwhile: (a: UnlockedVaultV2, ids: List<ObjectId>) -> Unit = { _, _ -> },
        then: (a: UnlockedVaultV2, b: UnlockedVaultV2, all: List<ItemV2>, how: String, sync: () -> Unit) -> Unit) {
        for (cloud in listOf(false, true)) for (quality in PhotoQuality.entries) for (copies in listOf(false, true)) for (dated in listOf(false, true)) {
            val how = "cloud items $cloud, $quality, copies $copies, dated $dated"
            drive.files.clear()
            TestVaultsV2.create(MemoryFileSystem()).use { a ->
                a.syncClock = now
                if (dated) a.attachToSet(drive, setId, now)
                val ids = List(8) { a.jpeg("IMG_$it.jpg").id }
                a.setCaption(ids[0], "the sea")
                val album = a.createAlbum("Holiday", ms)
                a.addToAlbum(album.id, ids.take(2))
                if (!dated) a.attachToSet(drive, setId, now)
                a.sync()
                val disk = MemoryFileSystem()
                join(disk).use { it.syncAs("B", cloud); a.sync() }
                if (gone > 0) { a.moveToRecentlyDeleted(ids.take(gone), ms); a.sync() }
                ms += 60_000
                indexLost(disk, cloud).use { b ->
                    assertTrue(b.manifest.items.all { it.mediaType == ItemV2.MEDIA_PHOTO }, how)
                    before(b, ids)
                    meanwhile(a, ids)
                    b.attachToSet(drive, setId, now, quality)
                    before(b, ids)
                    then(a, b, ids.map { id -> a.manifest.items.single { it.id == id } }, how) { repeat(2) { b.syncAs("B", cloud, copies); a.sync() } }
                }
            }
        }
    }

    private fun told(i: ItemV2) = listOf<Any?>(i.originalName, i.addedAt, i.createdAt, i.width, i.height, i.thumbId, i.albumIds, i.deletedAt)

    @Test
    fun aQualityChosenAfterALostIndexOverwritesNothing() = joinedAtAQualityAfterALostIndex { a, b, all, how, sync ->
        sync()
        for (v in listOf(a, b)) for (was in all) {
            val item = v.manifest.items.single { it.id == was.id }
            assertEquals(told(was) + was.caption, told(item) + item.caption, how)
            assertTrue(v.isHere(was.id), how)
        }
        assertEquals(b.manifest.sync!!.meta.quality, a.manifest.sync!!.meta.quality, how)
        assertTrue(all.all { SyncNames.blob(it.id) in drive.files }, how)
    }

    /** What the owner did to a found photo before Drive was on again, or before the first sync, counts on every phone, and nothing else of that photo changes. */
    @Test
    fun whatTheOwnerDidAfterALostIndexIsAllThatIsSaid() = joinedAtAQualityAfterALostIndex(before = { b, ids ->
        if (b.manifest.sync == null) {
            b.setCaption(ids[0], "the lake")
            b.renameItem(ids[1], "lake.jpg")
            b.addToAlbum(b.createAlbum("Lakes", ms).id, listOf(ids[2]))
        } else {
            b.setFavourite(ids[3], true)
            b.setThumbnail(ids[4], TestVaultsV2.content(320))
        }
    }) { a, b, all, how, sync ->
        // At Original what was done before Drive was on has no clock, as in every version.
        val original = b.manifest.sync!!.meta.quality == PhotoQuality.ORIGINAL.level
        sync()
        for (v in listOf(a, b)) {
            val items = all.map { was -> v.manifest.items.single { it.id == was.id } }
            if (!original) {
                assertEquals("the lake", items[0].caption, how)
                assertEquals("lake.jpg", items[1].originalName, how)
                assertEquals(listOf("Lakes"), items[2].albumIds.map { id -> v.manifest.albums.single { it.id == id }.name }, how)
            }
            assertTrue(items[3].favourite, how)
            for ((was, item) in all.zip(items)) {
                assertEquals(listOf(was.addedAt, was.createdAt, was.width, was.height, 0L), listOf(item.addedAt, item.createdAt, item.width, item.height, item.deletedAt), how)
                if (!original || was !== all[1]) assertTrue(item.originalName == was.originalName || was === all[1], how)
                assertEquals(was.thumbId, item.thumbId, how)
                assertTrue(v.fsForSync.exists(v.paths.thumb(item.thumbId)), how)
            }
        }
    }

    /** Photos that were deleted before the index was lost: the owner is asked, at every quality, and nothing is undone meanwhile. */
    @Test
    fun aQualityChosenAfterALostIndexUndoesNoDelete() = joinedAtAQualityAfterALostIndex(gone = 3) { a, b, all, how, sync ->
        sync()
        assertEquals(3, b.askedAbout(), how)
        assertEquals(5, a.manifest.items.count { it.deletedAt == 0L }, how)
        b.decideHeldDeletes(keep = false, nowMs = ms)
        sync()
        for (v in listOf(a, b)) assertEquals(all.drop(3).map { it.id }.toSet(), v.manifest.items.filter { it.deletedAt == 0L }.map { it.id }.toSet(), how)
    }

    /**
     * Drive is turned on at a quality for another account first, which has none of these photos, and the phone says there all it knows of them. Back on the first
     * account nothing of that wins over what the set has: no name, no date, no delete.
     */
    @Test
    fun aQualityOnAnotherAccountFirstOverwritesNothing() {
        for (cloud in listOf(false, true)) for (quality in PhotoQuality.entries) for (dated in listOf(false, true)) for (sent in listOf(false, true)) {
            val how = "cloud items $cloud, $quality, dated $dated, sent there $sent"
            drive.files.clear()
            TestVaultsV2.create(MemoryFileSystem()).use { a ->
                a.syncClock = now
                if (dated) a.attachToSet(drive, setId, now)
                val ids = List(8) { a.jpeg("IMG_$it.jpg").id }
                if (!dated) a.attachToSet(drive, setId, now)
                a.sync()
                val disk = MemoryFileSystem()
                join(disk).use { it.syncAs("B", cloud); a.sync() }
                a.moveToRecentlyDeleted(ids.take(1), ms); a.sync()
                ms += 60_000
                indexLost(disk, cloud).use { b ->
                    val other = TestDrive()
                    b.attachToSet(other, setId, now, quality)
                    // Without a maker no photo is ready at High or Saver, so all of them wait to be said.
                    b.setThumbnail(ids[4], TestVaultsV2.content(320))
                    repeat(2) { b.sync("B", on = other, account = OTHER, copies = sent) }
                    b.setCaption(ids[5], "the lake")
                    b.forgetWhatDriveHolds()
                    repeat(2) { b.sync("B", copies = true); a.sync() }
                    assertEquals(1, b.askedAbout(), how)
                    b.decideHeldDeletes(keep = false, nowMs = ms)
                    repeat(2) { b.sync("B", copies = true); a.sync() }
                    for (v in listOf(a, b)) for ((n, id) in ids.withIndex()) {
                        val item = v.manifest.items.single { it.id == id }
                        assertEquals(listOf<Any>("IMG_$n.jpg", 1L, 4000L, n == 0), listOf<Any>(item.originalName, item.createdAt, item.width, item.deletedAt != 0L), how)
                        assertEquals(if (n == 5) "the lake" else "", item.caption, how)
                        assertTrue(v.isHere(id), how)
                    }
                }
            }
        }
    }

    /** Two phones lost their index, and each said on another account what little it knows before it heard the other. They end with the same entries, on that account and with a third phone's. */
    @Test
    fun twoPhonesThatLostTheirIndexEndWithTheSameEntries() {
        for (quality in PhotoQuality.entries) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(4) { a.jpeg("IMG_$it.jpg").id }
                a.sync()
                val disks = List(2) { MemoryFileSystem() }
                for (d in disks) join(d).use { it.sync("B") }
                val b = indexLost(disks[0])
                ms += 60_000
                val c = indexLost(disks[1])
                b.use { c.use {
                    val one = TestDrive()
                    val two = TestDrive()
                    b.attachToSet(one, setId, now, quality)
                    b.sync("B", on = one, account = OTHER, copies = true)
                    c.attachToSet(two, setId, now, quality)
                    c.sync("C", on = two, account = OTHER, copies = true)
                    for ((n, f) in two.files) one.files.getOrPut(n) { f } // as if neither had seen the other's
                    repeat(3) { b.sync("B", on = one, account = OTHER, copies = true); c.sync("C", on = one, account = OTHER, copies = true) }
                    fun of(v: UnlockedVaultV2) = ids.map { id -> told(v.manifest.items.single { it.id == id }) }
                    assertEquals(of(b), of(c), "$quality")
                    a.forgetWhatDriveHolds()
                    repeat(3) { for ((v, n) in listOf(a to "A", b to "B", c to "C")) v.sync(n, on = one, account = OTHER, copies = true) }
                    for (v in listOf(a, b, c)) {
                        assertEquals(of(a), of(v), "$quality")
                        assertEquals(List(4) { "IMG_$it.jpg" }, ids.map { id -> v.manifest.items.single { it.id == id }.originalName }, "$quality")
                    }
                } }
            }
        }
    }

    /** The grid makes the previews of found photos anew by itself. That is no change of the owner's, and does not win over a delete they have not heard of. */
    @Test
    fun aPreviewMadeAnewAfterALostIndexUndoesNoDelete() {
        for (quality in PhotoQuality.entries) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(8) { a.jpeg("IMG_$it.jpg").id }
                a.sync()
                val disk = MemoryFileSystem()
                join(disk).use { it.sync("B"); a.sync() }
                a.deleteForGood(ids.take(1))
                // So many changes that only the snapshot is left, which has no more than the mark of the delete.
                repeat(70) { a.setCaption(ids[7], "$it"); a.sync() }
                indexLost(disk).use { b ->
                    b.attachToSet(drive, setId, now, quality)
                    b.setThumbnail(ids[0], TestVaultsV2.content(320))
                    b.setThumbnail(ids[1], TestVaultsV2.content(320))
                    b.sync("B"); a.sync()
                    assertEquals(setOf(ids[0]), b.asked().mapNotNull { it.targetItem }.toSet(), "$quality")
                    assertEquals(7, a.manifest.items.size, "$quality")
                    for (v in listOf(a, b)) assertEquals("IMG_1.jpg", v.manifest.items.single { it.id == ids[1] }.originalName, "$quality")
                }
            }
        }
    }

    /** The owner deleted a found photo here while Drive was off. It counts as of then: what the others did later wins, as a restore. */
    @Test
    fun aDeleteFromBeforeDriveWasOnAgainCountsAsOfThen() = joinedAtAQualityAfterALostIndex(before = { b, ids ->
        if (b.manifest.sync == null) b.moveToRecentlyDeleted(ids.take(2), ms).also { ms += 60_000 }
    }, meanwhile = { a, ids ->
        a.moveToRecentlyDeleted(ids.take(1), ms); ms += 1000
        a.restore(ids.take(1)); a.sync()
    }) { a, b, all, how, sync ->
        val original = b.manifest.sync!!.meta.quality == PhotoQuality.ORIGINAL.level
        sync()
        for (v in listOf(a, b)) {
            assertEquals(0L, v.manifest.items.single { it.id == all[0].id }.deletedAt, how)
            if (!original) assertTrue(v.manifest.items.single { it.id == all[1].id }.let { it.deletedAt != 0L && it.originalName == "IMG_1.jpg" }, how)
        }
    }

    /** Drive is on for another account first. The deletes are read only once the phone is back on the first one, and wait there all the same. */
    @Test
    fun aLostIndexIsRememberedOnAnotherAccountToo() = attached().use { a ->
        val ids = List(16) { a.add().id }
        a.sync()
        val disk = MemoryFileSystem()
        join(disk).use { it.sync("B"); a.sync() }
        a.deleteForGood(ids.take(1))
        a.sync()
        indexLost(disk).use { b ->
            val other = TestDrive()
            b.attachToSet(other, setId, now)
            b.sync("B", on = other, account = OTHER)
            b.forgetWhatDriveHolds()
            b.sync("B")
            assertEquals(listOf(ids[0]), b.asked().map { it.targetItem })
            assertTrue(b.isHere(ids[0]))
        }
    }

    /**
     * Nobody is asked about a small delete whose index knows what it asked: a phone that was removed joins again, with photos from before Drive was on, which have no clock.
     * One of them has no time either, like a cropped screenshot.
     */
    @Test
    fun aPhoneThatJoinsAgainWithItsIndexIsNotAskedAboutASmallDelete() {
        for (cloud in listOf(false, true)) {
            drive.files.clear()
            TestVaultsV2.create(MemoryFileSystem()).use { a ->
                a.syncClock = now
                val undated = a.addItem(
                    NewItemV2(ItemV2.MEDIA_PHOTO, "image/png", createdAt = 0, addedAt = ms, width = 400, height = 300),
                    TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
                ).id
                val ids = listOf(undated) + List(15) { a.add().id }
                a.attachToSet(drive, setId, now)
                a.sync()
                join().use { b ->
                    b.syncAs("B", cloud); a.sync()
                    a.removeSyncDevice(drive, b.me, a.manifest.sync!!.seenFrom(b.me), now)
                    assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(drive, device("B"), now, null, place = HOME, cloudItems = cloud, smallFiles = 0L))
                    a.deleteForGood(ids.take(1))
                    a.sync()
                    b.attachToSet(drive, setId, now)
                    b.syncAs("B", cloud)
                    assertEquals(0, b.askedAbout(), "cloud items $cloud")
                    assertEquals(15, b.manifest.items.size)
                }
            }
        }
    }

    /**
     * The same where photos go up as smaller copies, with a video. Nobody waited for the removed phone, so the files are
     * gone from Drive, and it makes their copies anew and sends them: that must not be taken for the owner's "Keep".
     */
    private fun askedRemovedAndBackWithCopies(cloud: Boolean, keep: Boolean) {
        drive.files.clear()
        attached().use { a ->
            a.setDriveQuality(PhotoQuality.SAVER, ms)
            val ids = List(16) { a.add().id }
            val video = a.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", createdAt = 1, addedAt = ms), TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300)).id
            a.sync(copies = true)
            join().use { b ->
                // Two of B's own, whose originals are here, so that it can make their copies again.
                val own = List(2) { b.add().id }
                b.syncAs("B", cloud, copies = true); a.sync(copies = true)
                val gone = ids.take(2) + own + video
                a.deleteForGood(gone)
                a.sync(copies = true); b.syncAs("B", cloud, copies = true)
                assertEquals(gone.toSet(), b.asked().mapNotNull { it.targetItem }.toSet())
                a.removeSyncDevice(drive, b.me, a.manifest.sync!!.seenFrom(b.me), now)
                assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(drive, device("B"), now, maker, place = HOME, cloudItems = cloud, smallFiles = 0L))
                repeat(10) { b.add() }
                repeat(2) { a.sync(copies = true) }

                b.attachToSet(drive, setId, now)
                repeat(3) { b.syncAs("B", cloud, copies = true); a.sync(copies = true) }
                assertEquals(gone.toSet(), b.asked().mapNotNull { it.targetItem }.toSet(), "asked again")
                assertTrue(a.manifest.items.none { it.id in gone }, "answered by itself")
                assertEquals(29, b.manifest.items.size)

                b.decideHeldDeletes(keep, nowMs = ms)
                repeat(3) { b.syncAs("B", cloud, copies = true); a.sync(copies = true) }
                for (v in listOf(a, b)) assertEquals(if (keep) gone.toSet() else emptySet(), v.manifest.items.map { it.id }.filter { it in gone }.toSet(), "keep $keep")
                for (id in gone) {
                    val form = b.manifest.sync!!.meta.item(id)?.driveCopy?.id ?: id
                    if (keep) assertTrue(a.isHere(id) || a.isHere(form), "A has a file of it again")
                    assertEquals(keep, SyncNames.blob(form) in drive.files || SyncNames.blob(id) in drive.files, "on Drive")
                }
            }
        }
    }

    @Test
    fun theQuestionIsNotAnsweredByTheCopiesMadeAfterJoiningAgain() {
        for (cloud in listOf(false, true)) for (keep in listOf(true, false)) askedRemovedAndBackWithCopies(cloud, keep)
    }

    /**
     * The four are in Recently deleted on A. While B asks again it sends the copy of one of them, which then is gone from Drive, and photos are to go as they are by then:
     * two names for one photo, both below the delete. After "Keep" every phone has to name the file that is there.
     */
    @Test
    fun afterKeepEveryPhoneNamesTheFileThatIsThere() {
        for (cloud in listOf(false, true)) for (again in listOf(false, true)) {
            drive.files.clear()
            attached().use { a ->
                a.setDriveQuality(PhotoQuality.SAVER, ms)
                val ids = List(12) { a.add().id }
                a.sync(copies = true)
                join().use { b ->
                    val own = List(2) { b.add().id }
                    b.syncAs("B", cloud, copies = true); a.sync(copies = true)
                    val gone = ids.take(2) + own
                    a.moveToRecentlyDeleted(gone, ms)
                    a.sync(copies = true); b.syncAs("B", cloud, copies = true)
                    assertEquals(gone.toSet(), b.asked().mapNotNull { it.targetItem }.toSet())
                    if (again) {
                        a.removeSyncDevice(drive, b.me, a.manifest.sync!!.seenFrom(b.me), now)
                        assertIs<VaultSyncOutcome.Revoked>(b.syncWithSet(drive, device("B"), now, maker, place = HOME, cloudItems = cloud, smallFiles = 0L))
                        for (id in own) drive.files.remove(SyncNames.blob(b.manifest.sync!!.meta.item(id)!!.driveCopy!!.id))
                        b.attachToSet(drive, setId, now)
                        b.syncAs("B", cloud, copies = true); a.sync(copies = true)
                    }
                    // The first of B's own loses its copy on Drive, and photos go as they are from now on.
                    drive.files.remove(SyncNames.blob(b.manifest.sync!!.meta.item(own[0])!!.driveCopy!!.id))
                    b.setDriveQuality(PhotoQuality.ORIGINAL, ms)
                    repeat(2) { b.syncAs("B", cloud, copies = true) }
                    a.sync(copies = true)
                    assertTrue(a.manifest.items.filter { it.id in gone }.all { it.deletedAt != 0L }, "still the owner's to answer")
                    assertEquals(4, b.asked().size)

                    b.decideHeldDeletes(keep = true, nowMs = ms)
                    repeat(3) { b.syncAs("B", cloud, copies = true); a.sync(copies = true) }
                    for (id in gone) {
                        val forms = listOf(a, b).map { v ->
                            assertEquals(0L, v.manifest.items.single { it.id == id }.deletedAt)
                            v.manifest.sync!!.meta.item(id)?.driveCopy?.id
                        }
                        assertEquals(forms[0], forms[1], "one name, cloud items $cloud, joined again $again")
                        assertTrue(SyncNames.blob(forms[0] ?: id) in drive.files, "and its file is there, cloud items $cloud, joined again $again")
                    }
                }
            }
        }
    }

    /** Photos that went up as they are, before the quality was changed: "Keep" says no more of them than that they stay, and no copy is made to take their place on Drive. */
    @Test
    fun keepLeavesTheOriginalsOnDriveAsTheyAre() = attached().use { a ->
        val ids = List(12) { a.add().id }
        a.sync(copies = true)
        join().use { b ->
            b.sync("B", copies = true); a.sync(copies = true)
            a.setDriveQuality(PhotoQuality.SAVER, ms)
            a.moveToRecentlyDeleted(ids.take(4), ms)
            a.sync(copies = true); b.sync("B", copies = true)
            assertEquals(4, b.asked().size)
            // As after an unlock without a sync: nobody knows what Drive has.
            b.driveHolds = emptySet()
            b.decideHeldDeletes(keep = true, nowMs = ms)
            assertEquals(4, b.manifest.sync!!.pending!!.ops.size, "only that they are kept")
            assertEquals(0, b.makeDriveCopies(maker, now).changed)
            b.sync("B", copies = true); a.sync(copies = true)
            assertTrue(ids.all { SyncNames.blob(it) in drive.files && a.manifest.sync!!.meta.item(it)?.driveCopy == null })
        }
    }

    @Test
    fun aPhoneRemovedWhileItAsksAsksAgainOnceItJoinsAndKeepBringsAllBack() = keptAfterJoiningAgain(cloud = false)

    @Test
    fun aPhoneRemovedWhileItAsksAsksAgainOnceItJoinsAndKeepBringsAllBackWithCloudItems() = keptAfterJoiningAgain(cloud = true)

    @Test
    fun aPhoneRemovedWhileItAsksDeletesOnceTheOwnerSaysSo() = deletedAfterJoiningAgain(cloud = false)

    @Test
    fun aPhoneRemovedWhileItAsksDeletesOnceTheOwnerSaysSoWithCloudItems() = deletedAfterJoiningAgain(cloud = true)

    /** How many photos the notice speaks of, as the app counts them when it opens. */
    private fun UnlockedVaultV2.askedAbout(): Int = MemoryFileSystem().let { fs ->
        DeviceSync(BackupSets(BackupSetStore(fs), now, VaultCrypto::randomBytes), AutoBackupStateStore(fs), { _, _, _ -> drive }, { device("B") }, now).viewAtUnlock(this)?.heldDeletes ?: 0
    }

    /**
     * A moves 4 of 16 photos to Recently deleted, so B's owner is asked. Before the answer B adds 6 more, and A deletes the four for good, all at once
     * or in two rounds, of which each alone is no longer much; with the last also one that B is not asked about, which goes. Then B reads it all
     * once more: from the start of the set, and with [snapshot] in a newer snapshot of A too. With the switch on and off; [then] gets the four.
     */
    private fun askedAndThenEmptied(snapshot: Boolean = false, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, four: List<ObjectId>, how: String) -> Unit) {
        for (cloud in listOf(false, true)) for (rounds in 1..2) {
            val how = "cloud items $cloud, $rounds rounds"
            drive.files.clear()
            attached().use { a ->
                val ids = List(16) { a.add().id }
                a.sync()
                join().use { b ->
                    b.syncAs("B", cloud); a.sync()
                    val four = ids.take(4)
                    ms += 1000
                    a.moveToRecentlyDeleted(four, ms)
                    a.sync(); b.syncAs("B", cloud)
                    val dates = b.asked()
                    assertEquals(four.map { SyncOp.SET_FIELDS to it }.toSet(), dates.map { it.kind to it.targetItem }.toSet(), how)
                    repeat(6) { b.add() }

                    fun allWait() {
                        assertTrue(four.all { id -> b.manifest.items.single { it.id == id }.deletedAt == 0L && b.isHere(id) }, "deleted without an answer, $how")
                        assertTrue(four.all { SyncNames.blob(it) in drive.files }, "its owner may still keep them, $how")
                        assertEquals(4, b.askedAbout(), "each photo once, $how")
                    }
                    for ((i, some) in four.chunked(4 / rounds).withIndex()) {
                        ms += 1000
                        a.deleteForGood(if (i == rounds - 1) some + ids.last() else some)
                        a.sync(); b.syncAs("B", cloud)
                        allWait()
                        assertEquals(4 + (i + 1) * some.size, b.asked().size, how)
                    }
                    assertEquals(21, b.manifest.items.size, "a small delete of another one goes through, $how")
                    val asked = b.asked()
                    assertEquals(dates, asked.take(4))
                    assertEquals(four.map { SyncOp.PURGE to it }.toSet(), asked.drop(4).map { it.kind to it.targetItem }.toSet(), how)

                    repeat(2) { a.sync(); b.syncAs("B", cloud) }
                    b.forgetWhatDriveHolds()
                    repeat(2) { b.syncAs("B", cloud) }
                    if (snapshot) {
                        a.forgetWhatDriveHolds()
                        a.sync()
                        repeat(2) { b.syncAs("B", cloud) }
                    }
                    allWait()
                    assertEquals(asked, b.asked(), "asked once, $how")
                    assertEquals(21, b.manifest.items.size, how)
                    then(a, b, four, how)
                }
            }
        }
    }

    private fun keepsAll(a: UnlockedVaultV2, b: UnlockedVaultV2, four: List<ObjectId>, how: String) {
        val cloud = "cloud items true" in how
        b.decideHeldDeletes(keep = true, nowMs = ms)
        assertEquals(0, b.askedAbout())
        repeat(3) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(21, v.manifest.items.size, how)
            assertTrue(v.manifest.items.all { it.deletedAt == 0L }, how)
            assertTrue(four.all { v.isHere(it) }, how)
        }
        assertTrue(four.all { SyncNames.blob(it) in drive.files }, how)
    }

    @Test
    fun recentlyDeletedEmptiedBeforeTheAnswerWaitsTooAndKeepBringsAllBack() = askedAndThenEmptied(then = ::keepsAll)

    @Test
    fun recentlyDeletedEmptiedBeforeTheAnswerWaitsInANewerSnapshotToo() = askedAndThenEmptied(snapshot = true, then = ::keepsAll)

    @Test
    fun recentlyDeletedEmptiedBeforeTheAnswerGoesOnceTheOwnerSaysSo() = askedAndThenEmptied { a, b, four, how ->
        val cloud = "cloud items true" in how
        b.decideHeldDeletes(keep = false, nowMs = ms)
        assertEquals(0, b.askedAbout())
        val removals = b.manifest.sync!!.removals.map { it.name }
        assertEquals(8, removals.size, "a file and a preview each, $how")
        assertEquals(8, removals.toSet().size, "each once, $how")
        repeat(3) { b.syncAs("B", cloud); a.sync() }
        for (v in listOf(a, b)) {
            assertEquals(17, v.manifest.items.size, how)
            assertTrue(four.none { id -> v.isHere(id) || v.manifest.items.any { it.id == id } }, how)
        }
        assertTrue(four.none { SyncNames.blob(it) in drive.files }, how)
    }

    /** The same with a photo that is only in the backup here: its one file must stay there until the answer, and after "Keep". */
    @Test
    fun aFreedItemThatIsDeletedForGoodBeforeTheAnswerWaitsToo() {
        for (keep in listOf(true, false)) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(5) { a.add().id }
                a.sync()
                join().use { b ->
                    b.sync("B"); a.sync()
                    assertEquals(setOf(ids[0]), a.free(ids[0]))
                    ms += 1000
                    b.moveToRecentlyDeleted(ids.take(2), ms)
                    b.sync("B"); a.sync()
                    assertEquals(2, a.asked().size)
                    repeat(6) { a.add() }
                    ms += 1000
                    b.deleteForGood(ids[0])
                    repeat(3) { b.sync("B"); a.sync() }
                    assertEquals(3, a.asked().size)
                    assertEquals(11, a.manifest.items.size)
                    assertTrue(!a.isHere(ids[0]) && SyncNames.blob(ids[0]) in drive.files)
                    assertEquals(listOf(hold(ids[0])), a.manifest.backupOnly)

                    a.decideHeldDeletes(keep, nowMs = ms)
                    repeat(3) { a.sync(); b.sync("B") }
                    for (v in listOf(a, b)) {
                        assertEquals(if (keep) 11 else 10, v.manifest.items.size, "keep $keep")
                        assertEquals(if (keep) emptyList() else listOf(ids[1]), v.manifest.items.filter { it.deletedAt != 0L }.map { it.id }, "keep $keep")
                    }
                    assertEquals(keep, SyncNames.blob(ids[0]) in drive.files)
                    if (keep) assertTrue(a.isBack(drive, ids[0])) else assertTrue(a.manifest.backupOnly.all { it.items.isEmpty() })
                }
            }
        }
    }

    /** A hears of B's big delete on the other account and answers after it came back here, where B never was since: only A can tell C. */
    @Test
    fun aBigDeleteHeardOnAnotherAccountIsToldHere() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        join().use { b ->
            join(name = "C").use { c ->
                b.sync("B"); c.sync("C"); a.sync()
                val other = TestDrive()
                a.forgetWhatDriveHolds()
                b.forgetWhatDriveHolds()
                a.sync(on = other, account = OTHER)
                b.sync("B", on = other, account = OTHER)
                b.deleteForGood(ids.take(2))
                b.sync("B", on = other, account = OTHER)
                a.sync(on = other, account = OTHER)
                assertNotNull(a.manifest.sync!!.heldDeletes)
                a.forgetWhatDriveHolds()
                a.sync()
                a.decideHeldDeletes(keep = false, nowMs = ms)
                a.sync()
                c.sync("C")
                assertEquals(ids.take(2).toSet(), c.manifest.sync!!.heldDeletes?.ops.orEmpty().mapNotNull { it.targetItem }.toSet(), "C's owner is asked too")
                c.decideHeldDeletes(keep = false, nowMs = ms)
                c.sync("C"); a.sync()
                for (v in listOf(a, c)) assertEquals(ids.drop(2).toSet(), v.manifest.items.map { it.id }.toSet())
                // B, which made the delete, does not come back to this account, and is removed there: those who passed it on remove the files.
                val gone = ids.take(2).map(SyncNames::blob)
                assertTrue(gone.all { it in drive.files }, "B may still need them")
                a.removeSyncDevice(drive, b.me, a.manifest.sync!!.seenFrom(b.me), now)
                repeat(2) { c.sync("C"); a.sync() }
                assertTrue(gone.none { it in drive.files })
                assertTrue(ids.drop(2).all { SyncNames.blob(it) in drive.files })
                for (v in listOf(a, c)) assertEquals(emptyList(), v.manifest.sync!!.removals)
            }
        }
    }

    /**
     * A phone stopped between its record and its save, another one read the record, and then the set was deleted. Its number, used
     * again in the set made anew for another record, would be passed over by whoever read the first.
     */
    @Test
    fun aNumberIsNotUsedAgainWhenTheSetWasDeleted() = attached().use { a ->
        val id = a.add().id
        a.sync()
        val first = a.manifest.sync!!.nextN
        join().use { b ->
            b.sync("B")
            a.setCaption(id, "one")
            drive.after = { _, name -> if (name == SyncNames.log(a.me, first)) throw DestinationException(Problem.UNREACHABLE) }
            assertFailsWith<DestinationException> { a.sync() }
            drive.after = { _, _ -> }
            assertEquals(first, a.manifest.sync!!.nextN, "its index does not know")
            b.sync("B")
            assertEquals("one", b.manifest.items.single().caption)
            drive.files.clear()
            a.setCaption(id, "two")
            a.sync()
            b.sync("B")
            assertEquals("two", b.manifest.items.single().caption)
            // Not every time: only while nothing of this phone is there.
            val next = a.manifest.sync!!.nextN
            a.sync()
            assertEquals(next, a.manifest.sync!!.nextN)
        }
    }

    /** What a phone that joins [on] would be told of, each with its files there. */
    private fun told(p: UnlockedVaultV2, on: TestDrive, gone: Set<ObjectId> = emptySet()): List<ObjectId> {
        val nothing = object : com.cairnlabs.core.sync.LocalPieces {
            override fun has(name: String) = false
            override fun open(name: String): com.cairnlabs.core.io.FileSource? = null
            override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) = Unit
        }
        val sync = SetSync(on, SyncKeys(p.keys.syncKey, p.keys.backupInfoKey, p.vaultId, p.area), nothing, now)
        val r = assertIs<PullResult.Merged>(sync.joinPull(sync.newDevice(setId)))
        assertEquals(gone, r.missing.toSet(), "a record names a file that is not there")
        return r.shared.items.map { it.id }
    }

    // ---- Quality, the folder's list, the job without keys (part F) -------------------------------

    @Test
    fun aChangeOfQualityWantsNothingOfAFreedPhoto() = attached().use { a ->
        val ids = List(4) { a.add().id }
        a.sync(copies = true)
        a.free(ids[0])
        drive.files.remove(SyncNames.blob(ids[0]))
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val more = a.add().id
        val r = a.sync(copies = true)
        assertEquals(0, r.waiting)
        assertEquals(0, a.photosForDrive().waiting)
        assertEquals(1, made, "only the new photo's")
        assertTrue(a.manifest.sync!!.pending?.ops.orEmpty().all { it.targetItem == ids[0] })
        assertTrue(more in told(a, drive, gone = setOf(ids[0])))
    }

    /** Nor ahead of a sync, when nobody knows what Drive has: the photo is on another account, and its change waits for good. */
    @Test
    fun noCopyIsTriedAheadOfASyncForAListedPhoto() = attached().use { a ->
        val ids = List(3) { a.add().id }
        a.sync()
        a.free(ids[0])
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        a.forgetWhatDriveHolds()
        a.sync(on = TestDrive(), account = OTHER, copies = true)
        assertTrue(a.manifest.sync!!.pending!!.ops.any { it.targetItem == ids[0] })
        var asked = 0
        val made = a.makeDriveCopies(maker, now, goOn = { asked++; true })
        assertEquals(listOf(0, 0, 0), listOf(asked, made.changed, made.asTheyAre))
    }

    @Test
    fun theFolderKeepsTheCopyOfAPhotoThatIsNotHereAnyMore() = attached().use { a ->
        val ids = List(2) { a.add().id }
        val copy = DriveCopy(ObjectId.of(ByteArray(16) { 0x44 }), PhotoQuality.SAVER.level, 700, 2048, 1536)
        a.list(BackupHold(BackupHold.FOLDER, folderSet, "content://tree/1", listOf(HeldItem(ids[0], copy))))
        a.destroy(a.paths.blob(ids[0]))
        val named = a.manifestForBackup().items
        assertEquals(listOf(copy.id, ids[1]), named.map { it.id })
        assertEquals(700L, named[0].plaintextSize)
        // One the folder has as its original keeps its own name, and so does one that is here.
        a.list(BackupHold(BackupHold.FOLDER, folderSet, "content://tree/1", listOf(HeldItem(ids[0]), HeldItem(ids[1], copy))))
        assertEquals(ids, a.manifestForBackup().items.map { it.id })
    }

    /** After a lost index the file of a photo's smaller copy is an item of its own, and the photo comes back from the set beside it. */
    @Test
    fun aBackupNamesAnIdOnce() = attached().use { a ->
        val found = a.add(name = "")
        a.add()
        val photo = a.add(name = "beach.jpg")
        val copy = DriveCopy(found.id, PhotoQuality.SAVER.level, found.plaintextSize, 2048, 1536)
        val named = LocalRecord.setCopies(a.manifest, mapOf(photo.id to ItemMeta(photo.id, driveCopy = copy)), ms)
        a.commitIndex(named.copy(generation = a.manifest.generation + 1, sync = named.sync!!.copy(contentAbsent = listOf(photo.id))), recordSync = false)
        a.destroy(a.paths.blob(photo.id))
        fun file(): List<ItemV2> {
            val sink = MemorySink()
            assertEquals(0, a.makeBackupFile(sink, ms).leftOut)
            return TestVaultsV2.phrase().use { words -> OpenedBackupV2.open(MemorySource(sink.toByteArray()), words).use { it.manifest.items } }
        }
        fun drives() = a.manifest.withCopies(a.manifest.driveCopies()).items
        for (items in listOf(a.manifestForBackup().items, drives(), file())) {
            assertEquals(2, items.size)
            val one = items.single { it.id == found.id }
            assertEquals(listOf("beach.jpg", photo.thumbId), listOf<Any>(one.originalName, one.thumbId))
        }
        // The picture shows in the gallery as long as one of the two does, so a restore must not put it into Recently deleted.
        a.moveToRecentlyDeleted(listOf(photo.id), ms)
        assertEquals(0L, a.manifestForBackup().items.single { it.id == found.id }.deletedAt)
        a.moveToRecentlyDeleted(listOf(found.id), ms)
        assertTrue(file().single { it.id == found.id }.deletedAt != 0L)
        assertEquals(3, a.manifest.items.size, "the vault itself keeps both")
    }

    @Test
    fun aFileInAnotherBackupHoldsUpNothingOfTheLockedUpload() = attached().use { a ->
        val gone = a.add().id
        a.list(BackupHold(BackupHold.DRIVE, setId, OTHER, listOf(HeldItem(gone))))
        a.destroy(a.paths.blob(gone))
        val rest = List(3) { a.add().id }
        a.goesOnFrom(null)
        // What a look finds missing stands last from then on; at a lock before anyone looked the list alone says it.
        for (looked in listOf(true, false)) {
            if (looked) a.lookForFiles() else a.driveFiles = null
            val box = assertNotNull(a.sealOutbox(null, VaultCrypto::randomBytes), "looked: $looked")
            assertEquals(rest.map(SyncNames::blob).toSet(), box.pieces.filter { it.endsWith(".blob") }.toSet(), "looked: $looked")
        }
        assertEquals(setOf(gone), a.lookForFiles().elsewhere)
        assertTrue(a.driveFiles!!.lost.isEmpty())
    }

    // ---- The note (§26.14) -----------------------------------------------------------------------

    @Test
    fun theNoteFollowsTheListAndSeenItsVersion() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        assertEquals(listOf<Any>(true, 0L, 0L), a.info().let { listOf(it.knowsBackupOnly, it.reliesOn, it.deletingAt) })
        assertEquals(1, a.seenVersion())
        a.free(ids[0], ids[1])
        assertEquals(2L, a.info().reliesOn, "before the files went")
        assertEquals(V2.SYNC_SEEN_RELYING_VERSION, a.seenVersion())
        a.sync()
        drive.writes.clear()
        repeat(2) { a.sync() }
        assertEquals(emptyList(), drive.writes, "nothing new, nothing written")
        a.isBack(drive, ids[0])
        a.sync()
        assertEquals(1L, a.info().reliesOn)
        assertEquals(V2.SYNC_SEEN_RELYING_VERSION, a.seenVersion())
        a.deleteForGood(ids[1])
        a.sync()
        assertEquals(0L, a.info().reliesOn)
        assertEquals(1, a.seenVersion(), "back again, though no mark moved")
    }

    /** An older app's `seen` reader takes version 1 alone; its `info` reader still counts the phone. */
    @Test
    fun anInfoOfAnOlderVersionIsWrittenOnceMore() = attached().use { a ->
        a.add()
        a.sync()
        val old = a.info().copy(knowsBackupOnly = false)
        drive.files[SyncNames.info(a.me)] = DeviceRecordV1.sealInfo(old, a.keys.syncKey, a.vaultId, a.area, a.me, 7)
        drive.writes.clear()
        a.sync()
        assertEquals(listOf(SyncNames.info(a.me)), drive.writes)
        assertTrue(a.info().knowsBackupOnly)
        a.sync()
        assertEquals(1, drive.writes.size)
    }

    private fun NoteAnswer.reasons(): Set<KClass<out InTheWay>> = assertIs<NoteAnswer.No>(this).because.map { it::class }.toSet()

    private fun UnlockedVaultV2.rely(vararg ids: ObjectId, name: String = "A") = relyOnSet(drive, device(name), HOME, ids.toList(), now)
    private fun UnlockedVaultV2.mayDelete(name: String = "A", also: Set<ObjectId> = emptySet()) = announceSetDelete(drive, device(name), HOME, now, also)

    @Test
    fun whatKeepsAPhoneFromRelyingOnTheSet() = attached().use { a ->
        val ids = List(8) { a.add().id }
        assertEquals(setOf<KClass<*>>(InTheWay.NotInSet::class, InTheWay.OldKeys::class), a.rely(ids[0]).reasons(), "before the first sync")
        a.sync()
        assertEquals(NoteAnswer.May, a.rely(ids[0]))
        assertEquals(1L, a.info().reliesOn)
        a.sync()
        assertEquals(0L, a.info().reliesOn, "a note too many is put right")
        join().use { b ->
            b.sync("B"); a.sync()
            fun spoil(name: String, bytes: ByteArray?, block: () -> Unit) {
                val was = drive.files[name]
                if (bytes == null) drive.files.remove(name) else drive.files[name] = bytes
                drive.writes.clear()
                block()
                assertEquals(emptyList(), drive.writes, "$name: nothing is written once the answer is no")
                if (was == null) drive.files.remove(name) else drive.files[name] = was
            }
            fun info(d: SyncDevice) = DeviceRecordV1.sealInfo(d, b.keys.syncKey, b.vaultId, b.area, b.me, 99)
            spoil(SyncNames.info(b.me), info(b.info().copy(knowsBackupOnly = false))) {
                val no = assertIs<InTheWay.PhonesToUpdate>(assertIs<NoteAnswer.No>(a.rely(ids[0])).because.single())
                assertEquals(listOf("B"), no.devices.map { it.info!!.name })
            }
            spoil(SyncNames.info(b.me), info(b.info().copy(deletingAt = ms))) { assertEquals(setOf<KClass<*>>(InTheWay.BeingDeleted::class), a.rely(ids[0]).reasons()) }
            spoil(SyncNames.info(b.me), ByteArray(4200)) { assertEquals(setOf<KClass<*>>(InTheWay.PhonesUnreadable::class), a.rely(ids[0]).reasons()) }
            spoil(SyncNames.HEAD, ByteArray(900)) { assertEquals(setOf<KClass<*>>(InTheWay.OldAppHead::class), a.rely(ids[0]).reasons()) }
            spoil(SyncNames.KEYS, TestVaultsV2.oldKeys(a, setId, ms)) { assertEquals(setOf<KClass<*>>(InTheWay.OldKeys::class), a.rely(ids[0]).reasons()) }
            spoil(SyncNames.revoked(a.me), DeviceRecordV1.revokedHint(b.me)) { assertEquals(setOf<KClass<*>>(InTheWay.Removed::class), a.rely(ids[0]).reasons()) }

            // A phone that was removed is not asked any more, whatever its app was.
            drive.files[SyncNames.info(b.me)] = info(b.info().copy(knowsBackupOnly = false))
            a.removeSyncDevice(drive, b.me, 0, now)
            assertEquals(NoteAnswer.May, a.rely(ids[0]))
            // But one that was about to delete the set when it was removed does so all the same: its job asks nobody.
            drive.files[SyncNames.info(b.me)] = info(b.info().copy(deletingAt = ms))
            assertEquals(setOf<KClass<*>>(InTheWay.BeingDeleted::class), a.rely(ids[0]).reasons())
        }
    }

    @Test
    fun nothingLeavesWhileABigDeleteWaitsForTheOwner() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        join().use { b ->
            b.deleteForGood(ids.take(3))
            b.sync("B"); a.sync()
            assertNotNull(a.manifest.sync!!.heldDeletes)
            assertEquals(setOf<KClass<*>>(InTheWay.HeldDeletes::class), a.rely(ids[4]).reasons())
        }
    }

    @Test
    fun aSetThatAPhoneNeedsIsNotDeleted() = attached().use { a ->
        val ids = List(4) { a.add().id }
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            a.free(ids[0])
            val no = assertIs<InTheWay.ReliedOn>(assertIs<NoteAnswer.No>(b.mayDelete("B")).because.single())
            assertEquals(listOf("A"), no.by.map { it.info!!.name })
            assertEquals(0L, b.info().deletingAt)
            assertEquals(1, assertIs<InTheWay.OwnItems>(assertIs<NoteAnswer.No>(a.mayDelete()).because.single()).items)
            assertEquals(NoteAnswer.May, a.mayDelete(also = setOf(ids[0])), "the folder has it too, and nobody else needs the set")
            assertTrue(a.info().deletingAt > 0)
            assertEquals(setOf<KClass<*>>(InTheWay.BeingDeleted::class), b.rely(ids[1], name = "B").reasons())
            a.sync()
            assertEquals(0L, a.info().deletingAt, "it did not come to it: the next sync takes that back")
            drive.files[SyncNames.info(a.me)] = ByteArray(4200)
            assertEquals(setOf<KClass<*>>(InTheWay.PhonesUnreadable::class), b.mayDelete("B").reasons())
        }
    }

    /** One of two phones that ask at the same time always sees the other, whichever call of the one the other gets in at. */
    @Test
    fun aDeleteAndAFreeingNeverMissEachOther() {
        for (at in 1..12) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(4) { a.add().id }
                a.sync()
                join().use { b ->
                    b.sync("B"); a.sync()
                    var calls = 0
                    var frees: NoteAnswer? = null
                    drive.before = { _, _ -> if (++calls == at) { drive.before = { _, _ -> }; frees = b.rely(ids[0], name = "B") } }
                    val deletes = a.mayDelete()
                    drive.before = { _, _ -> }
                    if (frees == null) frees = b.rely(ids[0], name = "B")
                    assertFalse(deletes is NoteAnswer.May && frees is NoteAnswer.May, "at call $at both may")
                    assertTrue(at > 1 || frees is NoteAnswer.May)
                }
            }
        }
    }

    /** The other way round: the owner deletes the set on A while B is on its way to rely on it. */
    @Test
    fun aFreeingAndADeleteNeverMissEachOther() {
        var got = 0
        for (at in 1..24) {
            drive.files.clear()
            attached().use { a ->
                val ids = List(4) { a.add().id }
                a.sync()
                join().use { b ->
                    b.sync("B"); a.sync()
                    var calls = 0
                    var deletes: NoteAnswer? = null
                    drive.before = { _, _ -> if (++calls == at) { drive.before = { _, _ -> }; deletes = a.mayDelete() } }
                    val frees = b.rely(ids[0], name = "B")
                    drive.before = { _, _ -> }
                    if (deletes != null) got++
                    if (deletes == null) deletes = a.mayDelete()
                    assertFalse(deletes is NoteAnswer.May && frees is NoteAnswer.May, "at call $at both may")
                    assertTrue(at > 1 || deletes is NoteAnswer.May)
                }
            }
        }
        assertTrue(got in 8..23, "every call was tried, and more: $got")
    }

    // ---- Smaller copies (part C) -------------------------------------------------------------------

    private fun copyFile(v: UnlockedVaultV2, id: ObjectId) = v.paths.blob(v.manifest.sync!!.meta.item(id)!!.driveCopy!!.id)

    @Test
    fun aCopyLeavesOnlyWhenDrivesFileIsTheSame() {
        for (sha in listOf(true, false)) {
            drive.files.clear()
            drive.givesSha = sha
            attached().use { a ->
                a.setDriveQuality(PhotoQuality.SAVER, ms)
                val ids = List(3) { a.add().id }
                // The same length, one byte wrong, for the second.
                drive.arrives = { name, bytes ->
                    if (name == a.manifest.sync!!.meta.item(ids[1])?.driveCopy?.let { SyncNames.blob(it.id) }) bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
                }
                a.sync(copies = true)
                drive.arrives = { _, _ -> }
                a.sync(copies = true)
                assertEquals(listOf(false, true, false), ids.map { a.fsForSync.exists(copyFile(a, it)) }, "fingerprint: $sha")
                assertEquals(3, made)
                made = 0
            }
        }
    }

    @Test
    fun copiesAreCheckedFromTheFirstSyncOfThisVersion() = attached().use { a ->
        assertEquals(0L, a.manifest.sync!!.copiesCheckedFrom)
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val id = a.add().id
        a.sync(copies = true)
        val from = a.manifest.sync!!.copiesCheckedFrom
        assertTrue(from > 0 && !Hlc.isTooFarAhead(from, ms))
        assertTrue(a.manifest.sync!!.meta.item(id)!!.clockOf(1) >= from, "its copy was made after")
        a.sync(copies = true)
        assertEquals(from, a.manifest.sync!!.copiesCheckedFrom)
        join().use { b ->
            assertEquals(0L, b.manifest.sync!!.copiesCheckedFrom, "a phone that joins has checked none")
            // While a phone with an older app is there, its copies leave it unchecked at any time.
            drive.files[SyncNames.info(b.me)] = DeviceRecordV1.sealInfo(b.info().copy(knowsBackupOnly = false), b.keys.syncKey, b.vaultId, b.area, b.me, 99)
            a.sync(copies = true)
            assertEquals(0L, a.manifest.sync!!.copiesCheckedFrom)
            b.sync("B"); a.sync(copies = true)
            assertTrue(a.manifest.sync!!.copiesCheckedFrom > from)
        }
    }

    // ---- A held delete, and the removal of pieces (part E) -------------------------------------------

    @Test
    fun aFreedItemKeptFromABigDeleteIsStillThere() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            a.free(ids[0])
            b.deleteForGood(ids)
            b.sync("B"); a.sync()
            assertNotNull(a.manifest.sync!!.heldDeletes)
            repeat(3) { b.sync("B"); a.sync() }
            assertTrue(ids.all { SyncNames.blob(it) in drive.files }, "the owner is still being asked")
            a.decideHeldDeletes(keep = true, nowMs = ms)
            drive.writes.clear()
            a.sync()
            val log = drive.writes.indexOfFirst { "/log/" in it }
            assertTrue(log >= 0 && log < drive.writes.indexOf(SyncNames.seen(a.me)), "${drive.writes}")
            repeat(2) { b.sync("B"); a.sync() }
            assertTrue(ids.all { SyncNames.blob(it) in drive.files })
            assertEquals(ids.toSet(), b.manifest.items.map { it.id }.toSet())
            assertTrue(a.isBack(drive, ids[0]))
        }
    }

    /**
     * The record names a smaller copy that went to another account; here is the original. With the copy in the record nothing of the
     * photo could be sent here, the change that keeps it neither, while `seen` went on, and the deleting phone took the file.
     */
    @Test
    fun aKeptItemWhoseCopyIsOnAnotherAccountKeepsItsFileHere() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            a.free(ids[0])
            val copy = DriveCopy(ObjectId.random(), PhotoQuality.SAVER.level, 700, 2048, 1536)
            a.commitIndex(LocalRecord.setCopies(a.manifest, mapOf(ids[0] to ItemMeta(ids[0], driveCopy = copy)), ms).let { it.copy(generation = it.generation + 1) }, recordSync = false)
            b.deleteForGood(ids)
            b.sync("B"); a.sync()
            a.decideHeldDeletes(keep = true, nowMs = ms)
            repeat(3) { a.sync(); b.sync("B") }
            assertTrue(SyncNames.blob(ids[0]) in drive.files)
            assertEquals(null, a.manifest.sync!!.meta.item(ids[0])!!.driveCopy, "the record names what is here")
            assertEquals(null, a.manifest.sync!!.pending)
            assertEquals(ids.toSet(), b.manifest.items.map { it.id }.toSet())
            assertTrue(a.isBack(drive, ids[0]))
        }
    }

    /**
     * B holds a photo as its smaller copy, and nobody has its original. A's record names another copy, which is on another account, and A
     * deletes it with others. B's file must not be forgotten while the owner is asked, nor when the owner keeps the photo.
     */
    @Test
    fun aCopyThatIsHereIsNotGivenUpForOneThatIsNowhere() = attached().use { a ->
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val ids = List(5) { a.add().id }
        a.sync(copies = true)
        val disk = MemoryFileSystem()
        join(disk).use { b ->
            b.sync("B"); a.sync(copies = true)
            val mine = b.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!
            assertTrue(b.isHere(mine.id) && !b.isHere(ids[0]))
            fun other(of: UnlockedVaultV2) = LocalRecord.setCopies(of.manifest, mapOf(ids[0] to ItemMeta(ids[0], driveCopy = mine.copy(id = ObjectId.random()))), ms)
            a.commitIndex(other(a).let { it.copy(generation = it.generation + 1) }, recordSync = false)
            a.deleteForGood(ids)
            a.sync(copies = true)
            drive.files.remove(SyncNames.blob(mine.id))
            b.sync("B")
            assertNotNull(b.manifest.sync!!.heldDeletes)
            b.sweepOrphans()
            assertTrue(b.isHere(mine.id), "swept while the owner was asked")
            b.decideHeldDeletes(keep = true, nowMs = ms)
            repeat(2) { b.sync("B"); a.sync(copies = true) }
            b.sweepOrphans()
            assertEquals(mine.id, b.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!.id)
            assertTrue(b.isHere(mine.id) && SyncNames.blob(mine.id) in drive.files)
            assertTrue(a.manifest.items.any { it.id == ids[0] })
        }
    }

    /**
     * Seed 1618822107 of [BackupOnlyRandomTest]: the same with photos put into Recently deleted, which "Keep" takes out and "Delete" leaves in there. Either way
     * the records have to name the file that there is, or a new phone gets no photo.
     */
    @Test
    fun aCopyKeptWhileTheOwnerWasAskedIsToldOnceTheAnswerIsThere() {
        for (keep in listOf(true, false)) {
            drive.files.clear()
            attached().use { a ->
                a.setDriveQuality(PhotoQuality.SAVER, ms)
                val ids = List(5) { a.add().id }
                a.sync(copies = true)
                join().use { b ->
                    b.sync("B"); a.sync(copies = true)
                    val mine = b.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!
                    assertTrue(b.isHere(mine.id) && !b.isHere(ids[0]))
                    // Of two names at one clock the larger one counts: the one that is nowhere.
                    val other = mine.copy(id = ObjectId.of(ByteArray(16) { -1 }))
                    ms += 1000
                    a.commitIndex(LocalRecord.setCopies(a.manifest, mapOf(ids[0] to ItemMeta(ids[0], driveCopy = other)), ms).let { it.copy(generation = it.generation + 1) }, recordSync = false)
                    a.moveToRecentlyDeleted(ids, ms)
                    a.sync()
                    drive.files.remove(SyncNames.blob(mine.id))
                    b.sync("B")
                    assertNotNull(b.manifest.sync!!.heldDeletes)
                    assertEquals(mine.id, b.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!.id)
                    assertEquals(null, b.manifest.sync!!.pending, "nothing is said while the owner is asked")
                    b.decideHeldDeletes(keep, nowMs = ms)
                    repeat(2) { b.sync("B"); a.sync() }
                    assertTrue(SyncNames.blob(mine.id) in drive.files)
                    join(name = "C").use { c ->
                        for (v in listOf(a, b, c)) {
                            assertEquals(ids.toSet(), v.manifest.items.map { it.id }.toSet(), "keep $keep")
                            assertEquals(mine.id, v.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!.id, "keep $keep")
                            assertTrue(v.manifest.items.all { (it.deletedAt == 0L) == keep }, "keep $keep")
                        }
                        assertContentEquals(copyBytes, TestVaultsV2.readAll(c, c.manifest.items.single { it.id == ids[0] }))
                    }
                }
            }
        }
    }

    /** The same, and the photo is deleted for good before the answer. "Keep" has it on every phone, by the copy that there is; "Delete" nowhere. */
    @Test
    fun aCopyKeptWhileTheOwnerWasAskedIsToldAlsoWhenThePhotoWasDeletedForGoodMeanwhile() {
        for (keep in listOf(true, false)) {
            drive.files.clear()
            attached().use { a ->
                a.setDriveQuality(PhotoQuality.SAVER, ms)
                val ids = List(5) { a.add().id }
                a.sync(copies = true)
                join().use { b ->
                    b.sync("B"); a.sync(copies = true)
                    val mine = b.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!
                    val other = mine.copy(id = ObjectId.of(ByteArray(16) { -1 }))
                    ms += 1000
                    a.commitIndex(LocalRecord.setCopies(a.manifest, mapOf(ids[0] to ItemMeta(ids[0], driveCopy = other)), ms).let { it.copy(generation = it.generation + 1) }, recordSync = false)
                    a.moveToRecentlyDeleted(ids, ms)
                    a.sync()
                    drive.files.remove(SyncNames.blob(mine.id))
                    b.sync("B")
                    ms += 1000
                    a.deleteForGood(ids[0])
                    a.sync(); b.sync("B")
                    assertEquals(6, b.asked().size)
                    b.sweepOrphans()
                    assertTrue(b.isHere(mine.id), "swept while the owner was asked")
                    assertEquals(null, b.manifest.sync!!.pending, "nothing is said while the owner is asked")

                    b.decideHeldDeletes(keep, nowMs = ms)
                    val said = b.manifest.sync!!.pending!!.ops
                    if (keep) assertEquals(listOf(mine.id), said.filter { it.targetItem == ids[0] }.map { it.meta!!.driveCopy!!.id }, "said once")
                    repeat(3) { b.sync("B"); a.sync() }
                    join(name = "C").use { c ->
                        for (v in listOf(a, b, c)) {
                            assertEquals(if (keep) ids.toSet() else ids.drop(1).toSet(), v.manifest.items.map { it.id }.toSet(), "keep $keep")
                            assertTrue(v.manifest.items.all { (it.deletedAt == 0L) == keep }, "keep $keep")
                            if (keep) assertEquals(mine.id, v.manifest.sync!!.meta.item(ids[0])!!.driveCopy!!.id)
                        }
                        if (keep) assertContentEquals(copyBytes, TestVaultsV2.readAll(c, c.manifest.items.single { it.id == ids[0] }))
                    }
                    assertEquals(keep, SyncNames.blob(mine.id) in drive.files)
                }
            }
        }
    }

    /** Telling the name of the copy says nothing else: a photo that another phone deleted for good before the answer, unheard of here, does not come back. */
    @Test
    fun tellingOfACopyAfterTheAnswerBringsNothingBack() = attached().use { a ->
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val ids = List(12) { a.add().id }
        a.sync(copies = true)
        join().use { b ->
            b.sync("B"); a.sync(copies = true)
            ms += 1000
            a.moveToRecentlyDeleted(ids.take(5), ms)
            a.sync()
            b.sync("B")
            assertNotNull(b.manifest.sync!!.heldDeletes)
            ms += 1000
            a.deleteForGood(ids[0])
            a.sync()
            ms += 1000
            b.decideHeldDeletes(keep = false, nowMs = ms)
            repeat(2) { b.sync("B"); a.sync() }
            for (v in listOf(a, b)) {
                assertEquals(ids.drop(1).toSet(), v.manifest.items.map { it.id }.toSet())
                assertEquals(ids.subList(1, 5).toSet(), v.manifest.items.filter { it.deletedAt != 0L }.map { it.id }.toSet())
            }
        }
    }

    /** §26.10: `content_absent` says that only the copy is here. Left standing, a photo with its original here went on being told of as a copy that is nowhere. */
    @Test
    fun aPhotoWhoseOriginalCameIsNotAbsentAnyMore() = attached().use { a ->
        a.setDriveQuality(PhotoQuality.SAVER, ms)
        val id = a.add().id
        a.sync(copies = true)
        join().use { b ->
            b.sync("B")
            assertEquals(listOf(id), b.manifest.sync!!.contentAbsent)
            a.commitIndex(LocalRecord.setCopies(a.manifest, mapOf(id to ItemMeta(id)), ms).let { it.copy(generation = it.generation + 1) }, recordSync = false)
            drive.files[SyncNames.blob(id)] = a.fsForSync.readBytes(a.paths.blob(id))
            a.sync()
            b.sync("B")
            assertTrue(b.isHere(id))
            assertEquals(emptyList(), b.manifest.sync!!.contentAbsent)
        }
    }

    /** §26.7: what A merged of B on another account, C may never have heard of, and B will not say it again. So A's snapshot says all it knows. */
    @Test
    fun whoRemovesAPhoneTellsTheOthersAllItKnowsOnce() = attached().use { a ->
        a.add()
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            fun told() = drive.writes.count { it == SyncNames.snap(a.me) }
            val before = told()
            a.sync()
            assertEquals(before, told())
            a.removeSyncDevice(drive, b.me, 0, now)
            repeat(3) { a.sync() }
            assertEquals(before + 1, told())
        }
    }

    /** §26.7: B does not know yet that A removed it. C's deletes may have left Drive since without waiting for B, so B may not cut them off. */
    @Test
    fun aRemovedPhoneRemovesNobodyElse(): Unit = attached().use { a ->
        a.add()
        a.sync()
        join().use { b ->
            join(name = "C").use { c ->
                a.sync(); b.sync("B"); c.sync("C")
                a.removeSyncDevice(drive, b.me, 0, now)
                b.removeSyncDevice(drive, c.me, 0, now)
                assertFalse(SyncNames.revoke(b.me, c.me) in drive.files || SyncNames.revoked(c.me) in drive.files)
                assertTrue(b.manifest.sync!!.revoked.isEmpty())
                c.sync("C")
                assertTrue(b.syncWithSet(drive, device("B"), now, place = HOME) is VaultSyncOutcome.Revoked)
            }
        }
    }

    @Test
    fun aBigDeleteTheOwnerLetsThroughLeavesDriveToo() = attached().use { a ->
        val ids = List(5) { a.add().id }
        a.sync()
        join().use { b ->
            b.sync("B"); a.sync()
            a.free(ids[0])
            b.deleteForGood(ids.take(3))
            b.sync("B"); a.sync()
            a.decideHeldDeletes(keep = false, nowMs = ms)
            assertTrue(a.manifest.backupOnly.isEmpty())
            a.sync()
            assertTrue(DeviceRecordV1.openSeen(drive.files.getValue(SyncNames.seen(a.me)), a.keys.syncKey, a.vaultId, a.area, a.me).second.single().upto > 0)
            b.sync("B")
            assertEquals(ids.drop(3).toSet(), ids.filter { SyncNames.blob(it) in drive.files }.toSet())
        }
    }

    /** §26.9: a `seen` that says too little is written again, though this phone's index says that nothing moved. */
    @Test
    fun aSeenThatIsBehindOnDriveIsWrittenAgain() = attached().use { a ->
        a.add()
        a.sync()
        join().use { b ->
            b.sync("B")
            b.setFavourite(b.manifest.items.single().id, true)
            b.sync("B")
            a.sync()
            val good = a.manifest.sync!!.seen
            drive.files[SyncNames.seen(a.me)] = DeviceRecordV1.sealSeen(emptyList(), a.keys.syncKey, a.vaultId, a.area, a.me, 3)
            a.sync()
            assertEquals(good, DeviceRecordV1.openSeen(drive.files.getValue(SyncNames.seen(a.me)), a.keys.syncKey, a.vaultId, a.area, a.me).second)
        }
    }

    /**
     * §26.7 gives a snapshot a number of its own and the change record the next. A phone that dies before its save must not use
     * either again: another phone that read them would pass over what the second record under that number says.
     */
    @Test
    fun aNumberUsedBeforeAStopIsNotUsedAgain() = attached().use { a ->
        a.add()
        a.sync()
        join().use { b ->
            b.sync("B")
            val before = a.add()
            val n = a.manifest.sync!!.nextN
            // As a run that died before its save left it: the files, the snapshot n, the change record n + 1.
            drive.files[SyncNames.blob(before.id)] = a.fsForSync.readBytes(a.paths.blob(before.id))
            drive.files[SyncNames.thumb(before.thumbId)] = a.fsForSync.readBytes(a.paths.thumb(before.thumbId))
            val change = a.manifest.sync!!.pending!!
            drive.files[SyncNames.snap(a.me)] = DeviceRecordV1.sealSnapshot(a.manifest, a.manifest.sync!!.meta, a.keys.syncKey, a.vaultId, a.area, a.me, n)
            drive.files[SyncNames.log(a.me, n + 1)] = DeviceRecordV1.sealChange(change, a.keys.syncKey, a.vaultId, a.area, a.me, n + 1)
            b.sync("B")
            val after = a.add()
            a.sync()
            b.sync("B")
            assertEquals(a.manifest.items.map { it.id }.toSet(), b.manifest.items.map { it.id }.toSet())
            assertTrue(b.hasContainer(before.id) && b.hasContainer(after.id))
            assertEquals(null, a.manifest.sync!!.pending)
        }
    }

    @Test
    fun theBytesAreTheSameAfterAWayThroughTheBackup() = attached().use { a ->
        val item = a.add()
        a.add()
        a.sync()
        val bytes = TestVaultsV2.readAll(a, item)
        a.free(item.id)
        assertFalse(a.hasContainer(item.id))
        a.sync()
        assertTrue(a.isBack(drive, item.id))
        assertContentEquals(bytes, TestVaultsV2.readAll(a, item))
    }

    // ---- Deleted on another phone, and its file is nowhere (§26.8) --------------------------------------

    private fun UnlockedVaultV2.cloudSync(on: SyncStore, name: String = "B", cloud: Boolean = true, waits: (String) -> Boolean = { false }): VaultSyncOutcome.Synced {
        ms += 1000
        return assertIs<VaultSyncOutcome.Synced>(syncWithSet(on, device(name), now, null, place = OTHER, cloudItems = cloud, smallFiles = 0L, waits = waits))
    }

    private fun UnlockedVaultV2.has(id: ObjectId) = manifest.items.any { it.id == id }
    private fun UnlockedVaultV2.waitsOf(id: ObjectId) = manifest.sync!!.pending?.ops.orEmpty().filter { it.targetItem == id }

    /**
     * Two phones of one set, or three after [before], and B goes to the account where A is. Right after B's first look there, A saves an edited photo in place of the old one, and since B has
     * no place there yet the old file goes at once. [then] gets the old one, which B heard of and never had: it is on B's list, and has a change waiting.
     */
    private fun replacedDuringTheFirstSync(on: TestDrive, before: () -> Unit = {}, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, old: ObjectId, file: ByteArray) -> Unit) = attached().use { a ->
        repeat(9) { a.add() }
        a.sync()
        join().use { b ->
            b.sync("B")
            a.forgetWhatDriveHolds()
            a.sync(on = on, account = OTHER)
            val old = a.add().id
            a.sync(on = on, account = OTHER)
            val file = on.files.getValue(SyncNames.blob(old))
            before()
            b.forgetWhatDriveHolds()
            var lists = 0
            on.before = { call, _ ->
                if (call == "list" && ++lists == 2) {
                    on.before = { _, _ -> }
                    ms += 1000
                    a.replaceItem(
                        old, NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "edited"),
                        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
                    )
                    a.sync(on = on, account = OTHER)
                    on.files -= SyncNames.blob(old) // with a third phone there A would wait for it
                    ms += 1000
                }
            }
            b.cloudSync(on)
            assertTrue(lists == 2 && !a.has(old) && SyncNames.blob(old) !in on.files, "deleted in between, and its file gone")
            assertTrue(b.has(old) && old in b.manifest.listedItems() && !b.hasContainer(old) && b.waitsOf(old).isNotEmpty())
            then(a, b, old, file)
        }
    }

    private fun assertWentAfterAll(a: UnlockedVaultV2, b: UnlockedVaultV2, old: ObjectId, on: TestDrive) {
        assertFalse(b.has(old), "an entry that never opens")
        assertTrue(old !in b.manifest.listedItems() && b.waitsOf(old).isEmpty())
        assertNotNull(b.manifest.sync!!.meta.tombstone(old), "the delete is remembered")
        repeat(2) { a.sync(on = on, account = OTHER); b.cloudSync(on) }
        assertFalse(a.has(old) || b.has(old), "it came back")
        assertEquals(a.manifest.items.map { it.id }.toSet(), b.manifest.items.map { it.id }.toSet())
        assertEquals(null, b.manifest.sync!!.pending)
    }

    /** Seed 502012495 of [BackupOnlyRandomTest]. */
    @Test
    fun anItemReplacedElsewhereWithNoFileAnywhereGoesThoughItWasBinnedHere() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, _ ->
            val preview = b.paths.thumb(b.manifest.items.single { it.id == old }.thumbId)
            assertTrue(b.fsForSync.exists(preview))
            b.moveToRecentlyDeleted(listOf(old), ms)
            val n = b.manifest.sync!!.nextN
            b.cloudSync(on)
            assertTrue(b.manifest.sync!!.nextN > n, "a sealed record may count the changes that went")
            assertFalse(b.fsForSync.exists(preview))
            assertWentAfterAll(a, b, old, on)
        }
    }

    @Test
    fun anItemReplacedElsewhereWithNoFileAnywhereGoesUntouched() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, _ ->
            b.cloudSync(on)
            assertWentAfterAll(a, b, old, on)
        }
    }

    /** The same move with no change of the owner's: the app's own does not keep the photo (§26.8), so it goes from every phone, and leaves no entry without a file. */
    @Test
    fun theSameMoveWithNoChangeOfTheOwnersGoesFromEveryPhone() {
        val on = TestDrive()
        var third: UnlockedVaultV2? = null
        replacedDuringTheFirstSync(on, before = { third = join(name = "C", on = on) }) { a, b, old, _ ->
            third!!.use { c ->
                assertTrue(c.has(old))
                b.cloudSync(on)
                assertFalse(b.has(old), "at once")
                repeat(3) { a.sync(on = on, account = OTHER); b.cloudSync(on); c.sync("C", on = on, account = OTHER) }
                for ((name, v) in listOf("A" to a, "B" to b, "C" to c)) {
                    assertTrue(!v.has(old) && old !in v.manifest.listedItems() && v.waitsOf(old).isEmpty(), name)
                    assertNotNull(v.manifest.sync!!.meta.tombstone(old), name)
                    for (i in v.manifest.items) {
                        assertTrue(v.hasContainer(i.id) || i.id in v.manifest.listedItems() && SyncNames.blob(i.id) in on.files, "$name has an entry without a file")
                    }
                }
                assertTrue(SyncNames.blob(old) !in on.files)
            }
        }
    }

    @Test
    fun aLaterChangeWinsWhileTheFileIsOnTheSet() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, file ->
            b.setCaption(old, "mine")
            on.files[SyncNames.blob(old)] = file
            b.cloudSync(on)
            assertTrue(b.has(old))
            a.sync(on = on, account = OTHER)
            assertEquals("mine", a.manifest.items.single { it.id == old }.caption)
            assertTrue(a.hasContainer(old) && b.isBack(on, old))
        }
    }

    @Test
    fun anItemThatAnotherBackupHasStays() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { _, b, old, _ ->
            b.setFavourite(old, true) // the owner's own change: without one the delete wins at once
            b.list(*(b.manifest.backupOnly + hold(old, place = HOME)).toTypedArray())
            repeat(2) { b.cloudSync(on) }
            assertTrue(b.has(old) && old in b.manifest.listedItems())
        }
    }

    /** B's own change is the latest of all by then, so only C's record says that somebody else keeps the photo. */
    @Test
    fun anItemThatAThirdPhoneChangedSinceStays() {
        val on = TestDrive()
        var third: UnlockedVaultV2? = null
        replacedDuringTheFirstSync(on, before = { third = join(name = "C", on = on) }) { _, b, old, _ ->
            third!!.use { c ->
                c.setCaption(old, "kept")
                c.sync("C", on = on, account = OTHER)
                assertTrue(c.has(old))
                on.files -= SyncNames.blob(old)
                repeat(2) { b.cloudSync(on) }
                assertTrue(b.has(old) && old in b.manifest.listedItems())
                c.sync("C", on = on, account = OTHER)
                b.cloudSync(on)
                assertEquals("kept", b.manifest.items.single { it.id == old }.caption)
                assertTrue(b.isBack(on, old))
            }
        }
    }

    @Test
    fun aFileThatTheListingMissesIsAskedForByName() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, file ->
            b.setFavourite(old, true) // the owner's own change: without one the delete wins at once
            val name = SyncNames.blob(old)
            on.files[name] = file
            val asked = mutableListOf<String>()
            val blind = object : SyncStore by on {
                override fun list() = on.list() - name
                override fun isThere(name: String) = false // an empty first page
                override fun find(name: String) = on.find(name).also { asked += name }
            }
            b.cloudSync(blind)
            assertTrue(name in asked && b.has(old) && old in b.manifest.listedItems())
            on.files -= name
            b.cloudSync(on)
            assertWentAfterAll(a, b, old, on)
        }
    }

    @Test
    fun anItemStaysWhenTheSetCannotBeAsked() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, _ ->
            b.setFavourite(old, true) // the owner's own change: without one the delete wins at once
            val name = SyncNames.blob(old)
            val silent = object : SyncStore by on {
                override fun isThere(name: String) = if (name.endsWith(".blob")) throw DestinationException(Problem.UNREACHABLE) else on.isThere(name)
                override fun find(name: String) = if (name.endsWith(".blob")) throw DestinationException(Problem.UNREACHABLE) else on.find(name)
            }
            repeat(2) { b.cloudSync(silent) }
            assertTrue(b.has(old) && old in b.manifest.listedItems() && b.waitsOf(old).isNotEmpty(), name)
            b.cloudSync(on)
            assertWentAfterAll(a, b, old, on)
        }
    }

    @Test
    fun nothingGoesThatWayWithTheSwitchOff() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { _, b, old, _ ->
            val asked = mutableListOf<String>()
            on.before = { call, name -> if (call == "isThere" || call == "find") asked += name }
            b.moveToRecentlyDeleted(listOf(old), ms)
            repeat(2) { b.cloudSync(on, cloud = false) }
            assertTrue(b.has(old) && old in b.manifest.listedItems() && b.waitsOf(old).isNotEmpty())
            assertFalse(SyncNames.blob(old) in asked)
        }
    }

    @Test
    fun nothingGoesThatWayWhileABigDeleteWaits() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, _ ->
            a.deleteForGood(a.manifest.items.take(5).map { it.id })
            a.sync(on = on, account = OTHER)
            repeat(2) { b.cloudSync(on) }
            assertTrue(b.manifest.sync!!.heldDeletes != null && b.has(old) && b.waitsOf(old).isNotEmpty())
            b.decideHeldDeletes(keep = false, nowMs = ms)
            b.cloudSync(on)
            assertWentAfterAll(a, b, old, on)
        }
    }

    @Test
    fun anItemStaysWhileItsFileIsOnItsWayIntoTheVault() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { a, b, old, file ->
            b.setFavourite(old, true) // the owner's own change: without one the delete wins at once
            val name = SyncNames.blob(old)
            val arriving = ArrivingFiles(b.fsForSync)
            assertTrue(arriving.append(name, 0, file.copyOf(100), arriving.moment()))
            b.cloudSync(on)
            assertTrue(b.has(old), "a part of it is here")
            arriving.drop(name)
            b.cloudSync(on, waits = { it == name })
            assertTrue(b.has(old), "a job left it for the next opening")
            b.cloudSync(on)
            assertWentAfterAll(a, b, old, on)
        }
    }

    /** The job sent a record that this phone's index has not heard of: another phone may know the change, also once the index knows of the record. */
    @Test
    fun anItemStaysWhenAJobToldOfItsChange() {
        val on = TestDrive()
        replacedDuringTheFirstSync(on) { _, b, old, _ ->
            b.moveToRecentlyDeleted(listOf(old), ms)
            val n = b.manifest.sync!!.nextN
            val bin = b.waitsOf(old).single { it.kind == SyncOp.SET_FIELDS }
            on.files[SyncNames.log(b.me, n)] = DeviceRecordV1.sealChange(SyncChange(listOf(bin)), b.keys.syncKey, b.vaultId, b.area, b.me, n)
            repeat(2) {
                b.cloudSync(on)
                assertTrue(b.has(old) && old in b.manifest.listedItems())
            }
        }
    }

    private companion object {
        const val HOME = "a@example.com"
        const val OTHER = "b@example.com"
    }
}
