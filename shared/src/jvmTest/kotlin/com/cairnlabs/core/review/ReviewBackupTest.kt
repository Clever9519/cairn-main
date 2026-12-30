package com.cairnlabs.core.review

import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.v2.JoinSource
import com.cairnlabs.core.engine.v2.JoinedSet
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.joinFromSet
import com.cairnlabs.core.engine.v2.makeDriveCopies
import com.cairnlabs.core.engine.v2.moveExtrasTo
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.setDriveQuality
import com.cairnlabs.core.engine.v2.syncWithSet
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReviewBackupTest {
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1
    private val DAY = 24L * 60 * 60 * 1000

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** Fails, as a killed app or a full phone, at the [failAt]th write, and at every one after it. */
    private class Cut(val base: MemoryFileSystem) : VaultFileSystem by base {
        var failAt = Int.MAX_VALUE
        var calls = 0
        private fun step() { if (++calls >= failAt) throw IOException("cut") }
        override fun writeDurably(path: String, bytes: ByteArray) { step(); base.writeDurably(path, bytes) }
        override fun rename(from: String, to: String) { step(); base.rename(from, to) }
        override fun delete(path: String) { step(); base.delete(path) }
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) { step(); base.overwriteDurably(path, position, bytes) }
    }

    /** One phone with the folder backup on. */
    private inner class Phone {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        val cutDisk = Cut(disk)
        val cutNoBackup = Cut(noBackup)
        val bundles = BackupSetStore(cutNoBackup)
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(bundles, clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { false })
        val folder = TestFolder()
        fun run() = BackupRun(DestinationKind.FOLDER, bundles, states, { _, _, _ -> folder }, LocalPieces(disk)::open, { sets.bundleIsBehind() }) { ms }.run({ false }) { _, _ -> }
        fun lock(v: UnlockedVaultV2) { val task = sets.sealAtLock(v); v.lock(); task?.invoke(); sets.locked(v) }
        fun open() = TestVaultsV2.open(disk).also { it.syncClock = now; sets.afterUnlock(it) }
        fun start(v: UnlockedVaultV2) {
            sets.afterUnlock(v)
            states.update { it.copy(folder = FolderDestinationState("content://tree/1", "Backups")) }
            sets.startSet(v)
        }
        fun damage(id: ObjectId) {
            val path = "vault/files/" + SyncNames.blob(id)
            val bytes = disk.readBytes(path)
            bytes[bytes.size - 40] = (bytes[bytes.size - 40].toInt() xor 1).toByte()
            disk.writeDurably(path, bytes)
        }
        fun repair(on: VaultFileSystem = disk) = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(on).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = true, beforeLeavingOut = sets::keepInFolder)
        }
    }

    private fun UnlockedVaultV2.add(name: String = "", size: Int = 9_000): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/heic", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(size, seeds++)), TestVaultsV2.content(300),
    )

    /**
     * Fix 2 (e1bc9b77): a photo whose original is damaged while its smaller Drive copy still waits on the phone is not "left out", so its names are not
     * written down, and the folder's good original goes with the next run.
     */
    @Test
    fun theFolderKeepsTheGoodOriginalOfAPhotoThatARepairKeptAsItsSmallCopy() {
        val phone = Phone()
        val drive = TestDrive()
        val v = TestVaultsV2.create(phone.disk).also { it.syncClock = now }
        phone.start(v)
        val setId = phone.sets.setIdHex()!!.let { hex -> ObjectId.of(ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }
        v.attachToSet(drive, setId, now)
        ms += 1000
        assertTrue(v.setDriveQuality(PhotoQuality.HIGH, ms))
        ms += 1000
        val photo = v.add("IMG.heic")
        v.add("other.heic")
        phone.lock(v)
        assertEquals(RunOutcome.DONE, phone.run())
        val original = SyncNames.blob(photo.id)
        val good = phone.folder.files.getValue(original).copyOf()

        // The smaller copies are made ahead and wait for Wi-Fi.
        val u = phone.open()
        ms += 1000
        val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(TestVaultsV2.content(700, seed = 8), null, 2048, 1536) }
        assertEquals(2, u.makeDriveCopies(maker, now).changed)
        phone.lock(u)
        assertEquals(RunOutcome.DONE, phone.run())
        assertTrue(original in phone.folder.files)

        phone.damage(photo.id)
        ms += 1000
        val r = phone.repair()
        assertEquals(emptyList(), r.droppedItems)
        phone.sets.afterUnlock(r.vault)
        phone.lock(r.vault)
        assertEquals(RunOutcome.DONE, phone.run())
        assertContentEquals(good, phone.folder.files[original], "the only good full-size original was deleted from the folder; what is left is 700 bytes instead of 9,000")

        // It is kept for a photo that is in the vault. Once the owner deletes that for good, the original leaves the folder with it.
        val w = phone.open()
        assertTrue(original in phone.bundles.repaired(phone.bundles.read()!!.setId)!!.names)
        w.deleteForGood(photo.id)
        phone.lock(w)
        assertEquals(RunOutcome.DONE, phone.run())
        assertFalse(phone.folder.files.keys.any { it == original || it == SyncNames.thumb(photo.thumbId) }, "deleted for good, but still in the folder")
        assertEquals(null, phone.bundles.repaired(phone.bundles.read()!!.setId))
    }

    /** What a repair left out is not in the vault, and on no list: with a set on Drive too it stays in the folder, however often the vault is opened and locked. */
    @Test
    fun whatARepairLeftOutStaysInTheFolderAlsoInASet() {
        val phone = Phone()
        val drive = TestDrive()
        val v = TestVaultsV2.create(phone.disk).also { it.syncClock = now }
        phone.start(v)
        v.attachToSet(drive, phone.sets.setIdHex()!!.let { hex -> ObjectId.of(ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }, now)
        val bad = v.add(); val other = v.add()
        phone.lock(v)
        assertEquals(RunOutcome.DONE, phone.run())
        val good = phone.folder.files.getValue(SyncNames.blob(bad.id)).copyOf()
        phone.damage(bad.id)
        val r = phone.repair().vault.also { it.syncClock = now }
        assertFalse(r.manifest.items.any { it.id == bad.id })
        phone.sets.afterUnlock(r)
        phone.lock(r)
        repeat(3) {
            val u = phone.open()
            ms += 1000
            u.add()
            if (it == 1) u.deleteForGood(other.id)
            phone.lock(u)
            assertEquals(RunOutcome.DONE, phone.run())
            assertContentEquals(good, phone.folder.files[SyncNames.blob(bad.id)], "the only good copy, time $it")
        }
        assertFalse(SyncNames.blob(other.id) in phone.folder.files)
    }

    /** A photo written down by [BackupSets.keepInFolder] is kept there for ever, also once the owner deletes it for good. */
    @Test
    fun aPhotoDeletedForGoodLeavesTheFolderAlsoAfterARepairThatWasCutOff() {
        val phone = Phone()
        val v = TestVaultsV2.create(phone.disk)
        phone.start(v)
        val bad = v.add(); v.add()
        phone.lock(v)
        assertEquals(RunOutcome.DONE, phone.run())
        phone.damage(bad.id)
        // Written down, then the app is stopped before the repair wrote its index.
        phone.sets.keepInFolder(setOf(bad.id))
        val u = phone.open()
        u.deleteForGood(bad.id)
        phone.lock(u)
        assertEquals(RunOutcome.DONE, phone.run())
        assertFalse(SyncNames.blob(bad.id) in phone.folder.files, "deleted for good, but its sealed file stays in the backup folder")
    }

    /** Fix 2, cut off or out of room at every single write of the repair, on the vault's side and on the backup's. */
    @Test
    fun aRepairCutAnywhereNeverCostsTheFoldersGoodCopy() {
        for (side in 0..1) {
            var at = 1
            while (true) {
                val phone = Phone()
                val v = TestVaultsV2.create(phone.disk)
                phone.start(v)
                val bad = v.add(); v.add(); v.add()
                phone.lock(v)
                phone.run()
                val name = SyncNames.blob(bad.id)
                val good = phone.folder.files.getValue(name).copyOf()
                phone.damage(bad.id)
                val cut = if (side == 0) phone.cutDisk else phone.cutNoBackup
                cut.calls = 0; cut.failAt = at
                val r = runCatching { phone.repair(phone.cutDisk) }
                cut.failAt = Int.MAX_VALUE
                r.getOrNull()?.vault?.lock()
                // The next start: a repair that did not end is done again, as the app offers it.
                val u = runCatching { phone.open() }.getOrElse { phone.repair().vault.also { x -> phone.sets.afterUnlock(x) } }
                phone.lock(u)
                assertEquals(RunOutcome.DONE, phone.run())
                val w = phone.open()
                w.add()
                phone.lock(w)
                assertEquals(RunOutcome.DONE, phone.run())
                assertContentEquals(good, phone.folder.files[name], "side $side, cut at write $at")
                if (r.isSuccess) break
                at++
            }
            println("SIDE $side: ${at - 1} cuts")
            assertTrue(at > 2)
        }
    }

    /** Fix 5 (73cc70ee), cut off at every write: either all of it, or nothing. */
    @Test
    fun movingExtraCopiesCutAnywhereNeverLeavesOnlyACopyWithATimer() {
        var at = 1
        while (true) {
            val disk = MemoryFileSystem()
            val cut = Cut(disk)
            val v = TestVaultsV2.create(cut)
            seeds = 5; val kept = v.add(); seeds = 5; val extra = v.add()
            v.setDeleteAfter(listOf(kept.id), ms + DAY)
            cut.calls = 0; cut.failAt = at
            val r = runCatching { v.moveExtrasTo(kept.id, listOf(extra.id), ms) }
            cut.failAt = Int.MAX_VALUE
            runCatching { v.lock() }
            TestVaultsV2.open(disk).use { u ->
                u.deleteDue(ms + DAY + 1)
                u.purgeExpired(ms + 31 * DAY)
                assertEquals(1, u.manifest.items.size, "cut at $at")
            }
            if (r.isSuccess) break
            at++
        }
        println("EXTRAS ${at - 1} cuts")
    }

    // ---- Fix 1 (e43329d8) ----------------------------------------------------------------------------------

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var drive = TestDrive()
    private fun UnlockedVaultV2.sync(name: String) { ms += 1000; assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, device(name), now)) }
    private fun attached() = TestVaultsV2.create(MemoryFileSystem()).also { it.syncClock = now; it.attachToSet(drive, setId, now) }
    private fun join(name: String, replace: Boolean): Pair<UnlockedVaultV2, JoinedSet> = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { s ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = replace, now = now)
                .also { it.first.syncClock = now }
        }
    }

    /** Nothing is damaged and every date was right: the second phone starred a photo that was deleted later, and the delete is forgotten after 180 days (§26.8). */
    @Test
    fun aRestoreOfAHealthySetReadsAllOfIt() = restoreAfter(200)

    /** The same while the delete is still remembered: passes, so it is the 180 days that do it. */
    @Test
    fun aRestoreOfAHealthySetReadsAllOfItWithinTheHalfYear() = restoreAfter(100)

    private fun restoreAfter(days: Long): Unit = attached().use { a ->
        a.add("0.jpg"); a.add("1.jpg"); a.add("2.jpg"); a.add("3.jpg"); a.add("4.jpg"); a.add("5.jpg")
        a.sync("A")
        join("B", replace = false).first.use { b ->
            b.sync("B")
            val gone = a.add("gone.jpg")
            a.sync("A"); b.sync("B")
            b.setFavourite(gone.id, true)
            b.sync("B"); a.sync("A")
            a.deleteForGood(gone.id)
            a.sync("A"); b.sync("B"); a.sync("A")
            ms += days * DAY
            var n = 0
            repeat(70) { a.setCaption(a.manifest.items.first().id, "${n++}"); a.sync("A") }
            b.sync("B"); a.sync("A")
            val (c, joined) = join("C", replace = true)
            c.use {
                assertEquals(6, c.manifest.items.size, "every photo there is, is here")
                assertTrue(joined.allRead, "the owner is told that photos may be missing, and the old phones stay connected although \"No, use only this phone\" was chosen")
                assertEquals(2, joined.revoked.size)
            }
        }
    }

    /** Not from this branch, passes: it only shows the order. With everything read, the other phone is removed before the new vault is in its place. */
    @Test
    fun orderOfARestoreThatIsStoppedAtItsEnd() {
        val removedWithNoVault = (1..40).filter { at ->
            drive = TestDrive()
            attached().use { a ->
                a.add("1.jpg"); a.sync("A")
                val cut = Cut(MemoryFileSystem())
                cut.failAt = at
                val stopped = runCatching {
                    TestVaultsV2.phrase().use { p ->
                        assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { s ->
                            VaultStoreV2(cut).joinFromSet(drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = true, now = now).first.lock()
                        }
                    }
                }.isFailure
                stopped && !cut.base.exists("vault/index") && SyncNames.revoked(a.me()) in drive.files
            }
        }
        println("REMOVED WITH NO VAULT, stopped at write: $removedWithNoVault")
    }

    /** Suspected 4: the other phone is removed from the set only once the new vault is in its place. */
    @Test
    fun aRestoreThatIsStoppedNeverLeavesTheOldPhoneCutOffWithNoNewVault() {
        val removedWithNoVault = (1..40).filter { at ->
            drive = TestDrive()
            attached().use { a ->
                a.add("1.jpg"); a.sync("A")
                val cut = Cut(MemoryFileSystem()).also { it.failAt = at }
                runCatching {
                    TestVaultsV2.phrase().use { p ->
                        assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { s ->
                            VaultStoreV2(cut).joinFromSet(drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = true, now = now).first.lock()
                        }
                    }
                }
                !cut.base.exists("vault/index") && SyncNames.revoked(a.me()) in drive.files
            }
        }
        assertEquals(emptyList(), removedWithNoVault, "stopped at these writes: no new vault, and the old phone does not back up any more")
    }

    /** Suspected 2: after a reset the changes that could not be read are this very phone's, from before. There is no other phone to keep. */
    @Test
    fun theWarningAlsoFitsAPhoneThatWasReset(): Unit = attached().use { before ->
        val first = before.add("1.jpg"); before.sync("B")
        val today = ms
        ms += 40 * DAY; before.add("2.jpg"); before.sync("B")
        ms = today; before.setFavourite(first.id, true); before.sync("B")
        val (b, joined) = join("B", replace = true)
        b.use {
            assertFalse(joined.allRead, "the warning is shown")
            assertEquals(listOf("B"), joined.devices.filter { !it.isThisPhone }.map { it.info?.name }, "the same phone, by its name")
            val said = com.cairnlabs.core.ui.RESTORED_NOT_ALL_READ
            assertFalse("Changes from another phone" in said, "it was this phone, before it was reset")
        }
    }

    private fun UnlockedVaultV2.me() = manifest.sync!!.deviceId

    /** What was not read stays on Drive for as long as it takes, also when the other phone never comes back. */
    @Test
    fun whatWasNotReadIsThereForALaterRestore(): Unit = attached().use { a ->
        a.add("1.jpg"); a.sync("A")
        val today = ms
        ms += 40 * DAY; a.add("2.jpg"); a.sync("A")
        ms = today; a.add("3.jpg"); a.sync("A")
        val (b, joined) = join("B", replace = true)
        b.use {
            assertFalse(joined.allRead)
            repeat(80) { n -> ms += 3 * DAY; b.setCaption(b.manifest.items.first().id, "$n"); b.sync("B") }
            val (c, again) = join("C", replace = true)
            c.use {
                assertTrue(again.allRead)
                assertEquals(setOf("1.jpg", "2.jpg", "3.jpg"), c.manifest.items.map { it.originalName }.toSet())
            }
        }
    }

    /** Fix 5 on two phones: the other one is offline, and the timer runs out there. */
    @Test
    fun theTimerOfAKeptCopyThatRunsOutOnAnotherPhoneDoesNotTakeThePhoto(): Unit = attached().use { a ->
        seeds = 30; val kept = a.add("k.jpg"); seeds = 30; val extra = a.add("e.jpg")
        repeat(8) { a.add("$it.jpg") }
        a.setDeleteAfter(listOf(kept.id), ms + DAY)
        a.sync("A")
        join("B", replace = false).first.use { b ->
            b.sync("B"); a.sync("A")
            b.moveExtrasTo(kept.id, listOf(extra.id), ms)
            b.sync("B")
            ms += 2 * DAY
            a.deleteDue(ms)
            for ((v, n) in listOf(a to "A", b to "B", a to "A", b to "B")) v.sync(n)
            for (v in listOf(a, b)) assertTrue(v.items.any { it.id == kept.id && it.deleteAfter == 0L })
        }
    }
}
