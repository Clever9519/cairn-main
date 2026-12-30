package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.RepairNeedsConsentException
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.PathsV2
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/SAFETY_REVIEW_CLOUD_3.md: a photo that is damaged on the phone and left out by a repair may have its only good copy in the backup folder. */
class LeftOutByRepairTest {

    private var ms = 1_765_000_000_000L
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val states = AutoBackupStateStore(noBackup)
    private val sets = BackupSets(bundles, clock = { ms }, folderNow = { states.read().folder?.treeUri }, driveNow = { false })
    private val folder = TestFolder()
    private val disk = MemoryFileSystem()
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun UnlockedVaultV2.add(): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 40, height = 30), TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(90),
    )

    private fun run() = BackupRun(DestinationKind.FOLDER, bundles, states, { _, _, _ -> folder }, LocalPieces(disk)::open, { sets.bundleIsBehind() }) { ms }.run({ false }) { _, _ -> }

    private fun lock(v: UnlockedVaultV2) {
        val task = sets.sealAtLock(v)
        v.lock()
        task?.invoke()
        sets.locked(v)
    }

    /** Three photos, all in the folder, and the vault locked. */
    private fun threeInTheFolder(): List<ItemV2> {
        val v = TestVaultsV2.create(disk)
        sets.afterUnlock(v)
        val items = List(3) { v.add() }
        states.update { it.copy(folder = FolderDestinationState("content://tree/1", "Backups")) }
        sets.startSet(v)
        assertEquals(RunOutcome.DONE, run())
        lock(v)
        return items
    }

    private fun pathOf(id: ObjectId) = "vault/files/" + disk.list("vault/files").first { id.toHex() in it }

    private fun damage(id: ObjectId) {
        val path = pathOf(id)
        val bytes = disk.readBytes(path)
        bytes[bytes.size - 40] = (bytes[bytes.size - 40].toInt() xor 1).toByte()
        disk.writeDurably(path, bytes)
    }

    private fun repair() = TestVaultsV2.phrase().use { p ->
        VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = true, beforeLeavingOut = sets::keepInFolder)
    }

    @Test
    fun theGoodCopyOfAPhotoThatARepairLeftOutStaysInTheFolder() {
        for (killed in listOf(false, true)) {
            disk.deleteRecursively("vault"); folder.files.clear(); states.delete(); sets.forget()
            val (a, bad, c) = threeInTheFolder()
            val names = listOf(SyncNames.blob(bad.id), SyncNames.thumb(bad.thumbId))
            val good = names.map { folder.files.getValue(it).copyOf() }
            damage(bad.id)
            val r = repair()
            assertEquals(listOf(bad.id), r.droppedItems)
            var v = r.vault
            // Stopped before anything else ran.
            if (killed) { v.lock(); v = TestVaultsV2.open(disk) }
            sets.afterUnlock(v)
            repeat(3) {
                v.add()
                lock(v)
                assertEquals(RunOutcome.DONE, run())
                for ((i, name) in names.withIndex()) assertContentEquals(good[i], folder.files[name], "killed: $killed, run $it: the only good copy")
                v = TestVaultsV2.open(disk).also { o -> sets.afterUnlock(o) }
            }
            // The folder goes on as ever: what is new is there, and what the owner deletes leaves it.
            assertTrue(v.manifest.items.all { SyncNames.blob(it.id) in folder.files })
            v.deleteForGood(a.id)
            lock(v)
            assertEquals(RunOutcome.DONE, run())
            assertFalse(SyncNames.blob(a.id) in folder.files)
            assertTrue(SyncNames.blob(c.id) in folder.files && names.all { it in folder.files })
        }
    }

    /** What stays is written down before the repair writes anything, and a repair that cannot write it changes nothing: it can be tried again. */
    @Test
    fun itIsWrittenDownBeforeTheRepair() {
        val (_, bad) = threeInTheFolder()
        damage(bad.id)
        val paths = PathsV2("vault")
        val files = listOf(paths.index, paths.header, paths.state, paths.attempts)
        val before = files.map { disk.readBytes(it).copyOf() }
        assertFailsWith<IllegalStateException> {
            TestVaultsV2.phrase().use { p ->
                VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.otherPin, TestVaultsV2.hardware, now = ms, dropUnreadable = true, beforeLeavingOut = { error("full") })
            }
        }
        for ((i, file) in files.withIndex()) assertContentEquals(before[i], disk.readBytes(file), file)
        TestVaultsV2.open(disk).use { assertEquals(3, it.manifest.items.size) }
        // Asked first, and nothing is noted before the owner says yes.
        assertFailsWith<RepairNeedsConsentException> {
            TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, beforeLeavingOut = sets::keepInFolder) }
        }
        assertNull(bundles.repaired(bundles.read()!!.setId))
    }

    /** A file that is not there at all counts too. */
    @Test
    fun aMissingFileCountsToo() {
        val (_, bad) = threeInTheFolder()
        disk.delete(pathOf(bad.id))
        repair().vault.lock()
        assertEquals(setOf(SyncNames.blob(bad.id), SyncNames.thumb(bad.thumbId)), bundles.repaired(bundles.read()!!.setId)!!.names)
        assertFalse(bundles.repaired(bundles.read()!!.setId)!!.waiting)
    }

    /** What is not on the list there, as another area's items never are, leaves no trace. What was noted before stays noted. */
    @Test
    fun onlyWhatTheListNamesIsNoted() {
        val (a, b) = threeInTheFolder()
        val set = bundles.read()!!.setId
        sets.keepInFolder(setOf(ObjectId.of(ByteArray(16) { 9 })))
        assertFalse(noBackup.exists("backupset/repaired"))
        sets.keepInFolder(setOf(a.id))
        sets.keepInFolder(setOf(b.id))
        assertEquals(listOf(a, b).flatMap { listOf(SyncNames.blob(it.id), SyncNames.thumb(it.thumbId)) }.toSet(), bundles.repaired(set)!!.names)
        bundles.writeRepaired(set, BackupSetStore.Repaired(waiting = true, emptySet()))
        sets.keepInFolder(setOf(a.id))
        assertTrue(bundles.repaired(set)!!.waiting, "a wait goes on")
        // No backup, nothing to note.
        sets.forget()
        sets.keepInFolder(setOf(a.id))
        assertFalse(noBackup.exists("backupset/repaired"))
    }

    /** The app's own repair says so. */
    @Test
    fun theAppsRepairIsWiredToIt() {
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("beforeLeavingOut = backupSets::keepInFolder" in host.substringAfter("override fun newRepairFlow(").substringBefore("override val fingerprint"))
        val flow = File("src/commonMain/kotlin/com/cairnlabs/core/unlock/RepairFlow.kt").readText()
        assertTrue("dropUnreadable, beforeLeavingOut = beforeLeavingOut)" in flow)
    }
}
