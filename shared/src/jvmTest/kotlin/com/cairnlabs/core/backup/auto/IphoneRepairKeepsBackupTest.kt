package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.PathsV2
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.RepairStep
import com.cairnlabs.core.unlock.UnlockKind
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The iPhone's own wiring ([iphoneBackupSets], [iphoneRepairFlow]), driven as its screens drive it. A photo is damaged on the
 * phone and whole in the backup folder. After a repair, and after "Forgot PIN" with the recovery words, that copy is still
 * there, whatever is backed up next.
 */
class IphoneRepairKeepsBackupTest {

    private var ms = 1_765_000_000_000L
    private val newPin = "83920571".encodeToByteArray()
    private var seeds = 1

    private inner class Phone {
        val disk = MemoryFileSystem()
        private val noBackup = MemoryFileSystem()
        private val bundles = BackupSetStore(noBackup)
        private val states = AutoBackupStateStore(noBackup)
        val sets: BackupSets = iphoneBackupSets(bundles, states, clock = { ms }, beforeForget = {})

        /** Each set has its own folder in the place the owner chose, by its name there, as [IosBackups] opens it. */
        val folders = LinkedHashMap<String, TestFolder>()
        val folder: TestFolder get() = folders.values.first()

        fun add(v: UnlockedVaultV2): ItemV2 = v.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 40, height = 30),
            TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(90),
        )

        fun lock(v: UnlockedVaultV2) {
            val task = sets.sealAtLock(v)
            v.lock()
            task?.invoke()
            sets.locked(v)
        }

        fun backUp() = assertEquals(
            RunOutcome.DONE,
            BackupRun(DestinationKind.FOLDER, bundles, states, { _, setId, _ -> folders.getOrPut(BackupSetV1.folderName(setId)) { TestFolder() } }, LocalPieces(disk)::open, { sets.bundleIsBehind() }) { ms }.run({ false }) { _, _ -> },
        )

        fun threeInTheFolder(): List<ItemV2> {
            val v = TestVaultsV2.create(disk)
            sets.afterUnlock(v)
            val items = List(3) { add(v) }
            states.update { it.copy(folder = FolderDestinationState("bookmark", "Backups")) }
            sets.startSet(v)
            backUp()
            lock(v)
            return items
        }

        fun pathOf(id: ObjectId) = "vault/files/" + disk.list("vault/files").first { id.toHex() in it }

        fun damage(path: String) {
            val bytes = disk.readBytes(path)
            bytes[bytes.size - 40] = (bytes[bytes.size - 40].toInt() xor 1).toByte()
            disk.writeDurably(path, bytes)
        }

        /** The words, a new PIN twice, and yes to leaving out what cannot be read. */
        fun repair(reason: RepairReason): RepairResultV2 {
            val repaired = mutableListOf<RepairResultV2>()
            val flow = iphoneRepairFlow(
                disk, sets, FakeUnlockPlatform(), worker = { it() }, main = { it() },
                calibrate = { Argon2idCalibration(TestVaultsV2.PARAMETERS, 1, 1, false, false, true) },
                reason = reason, onRepaired = { repaired += it }, onUpgrade = { _, _ -> error("no old vault") },
            )
            flow.start()
            flow.phraseEntered(TestVaultsV2.phrase().use { it.words() })
            flow.choose(UnlockKind.PIN)
            flow.entered(SecretBytes.of(newPin))
            flow.confirmed(SecretBytes.of(newPin))
            if (flow.step == RepairStep.CONSENT) flow.agreeToLeaveOut()
            return repaired.single()
        }

        fun open() = TestVaultsV2.open(disk, newPin).also { sets.afterUnlock(it) }
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun theCopyStays(reason: RepairReason) {
        val phone = Phone()
        val bad = phone.threeInTheFolder()[1]
        val names = listOf(SyncNames.blob(bad.id), SyncNames.thumb(bad.thumbId))
        val good = names.map { phone.folder.files.getValue(it).copyOf() }
        phone.damage(phone.pathOf(bad.id))
        val result = phone.repair(reason)
        assertEquals(listOf(bad.id), result.droppedItems, "the test needs a photo that is left out")
        var v = result.vault
        phone.sets.afterUnlock(v)
        repeat(3) {
            phone.add(v)
            phone.lock(v)
            phone.backUp()
            for ((i, name) in names.withIndex()) assertContentEquals(good[i], phone.folder.files[name], "$reason, backup $it: the only good copy")
            v = phone.open()
        }
        assertTrue(v.manifest.items.all { SyncNames.blob(it.id) in phone.folder.files }, "the backup goes on")
    }

    @Test
    fun aRepairKeepsTheOnlyGoodCopy() = theCopyStays(RepairReason.DAMAGED)

    @Test
    fun forgotPinKeepsTheOnlyGoodCopy() = theCopyStays(RepairReason.FORGOT)

    /** The index is gone too, so the repair knows nothing of a photo whose file is missing: only the folder still has it. */
    @Test
    fun aPhotoTheRepairNeverHeardOfStaysInTheFolder() {
        for (reason in listOf(RepairReason.DAMAGED, RepairReason.FORGOT)) {
            val phone = Phone()
            val gone = phone.threeInTheFolder()[1]
            val name = SyncNames.blob(gone.id)
            val good = phone.folder.files.getValue(name).copyOf()
            phone.disk.delete(phone.pathOf(gone.id))
            phone.disk.delete(PathsV2("vault").index)
            var v = phone.repair(reason).vault
            phone.sets.afterUnlock(v)
            repeat(2) {
                phone.add(v)
                phone.lock(v)
                phone.backUp()
                assertContentEquals(good, phone.folder.files[name], "$reason, backup $it: the only copy")
                v = phone.open()
            }
            assertTrue(v.manifest.items.all { item -> phone.folders.values.any { SyncNames.blob(item.id) in it.files } }, "the backup goes on")
        }
    }

    /** The app makes both nowhere else. */
    @Test
    fun theAppUsesThisWiring() {
        val host = File("src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt").readText()
        val made = host.substringAfter("override fun newRepairFlow(").substringBefore("\n    /**")
        assertTrue("iphoneRepairFlow(" in made && "backups.sets," in made)
        assertEquals(0, Regex("(?<![\\w.])RepairFlow\\(").findAll(host.replace("newRepairFlow(", "")).count())
        val backups = File("src/iosMain/kotlin/com/cairnlabs/core/backup/auto/IosBackups.kt").readText()
        assertTrue("val sets: BackupSets = iphoneBackupSets(" in backups && "states = states," in backups)
        assertEquals(0, Regex("(?<!\\w)BackupSets\\(").findAll(backups).count())
    }
}
