package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.format.v2.SyncWire
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §8.4 in the engine: `backup_only` is kept tidy by every commit, and nothing that leaves the phone, nor a decoy, has it. */
class BackupOnlyIndexTest {

    private class Store(val files: LinkedHashMap<String, ByteArray> = LinkedHashMap()) : SyncStore {
        override fun list(): Map<String, Long> = files.mapValues { it.value.size.toLong() }
        override fun read(name: String): ByteArray = files.getValue(name).copyOf()
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) { files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) } }
        override fun delete(name: String) { files.remove(name) }
    }

    private val store = Store()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private val folderSet = ObjectId.of(ByteArray(16) { (it + 90).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms += 1000; ms }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun UnlockedVaultV2.add(seed: Int): ItemV2 =
        addItem(TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(2_000, seed)), TestVaultsV2.content(300, seed))

    private fun UnlockedVaultV2.list(vararg holds: BackupHold) =
        commitIndex(manifest.copy(generation = manifest.generation + 1, backupOnly = holds.toList()))

    private fun drive(vararg ids: ObjectId) = BackupHold(BackupHold.DRIVE, setId, "a@example.com", ids.map { HeldItem(it) })
    private fun folder(vararg ids: ObjectId) = BackupHold(BackupHold.FOLDER, folderSet, "content://tree/1", ids.map { HeldItem(it) })

    /** This area's index as it is on the disk. */
    private fun onDisk(fs: MemoryFileSystem, v: UnlockedVaultV2): ManifestV2 =
        IndexFileV2.openRecord(IndexFileV2.parse(fs.readBytes("vault/index")).record(v.area), v.area, v.keys.indexKey, v.vaultId).manifest

    /** Step 2, part C: a whole list is gone through once, and says of each item what asking for that one says. */
    @Test
    fun theFormsOfAllItemsAreThoseOfEach() {
        val ids = List(6) { i -> ObjectId.of(ByteArray(16) { (it + i * 20).toByte() }) }
        fun copy(n: Int) = DriveCopy(ObjectId.of(ByteArray(16) { (it + 200 + n).toByte() }), 2, 1000L + n, 100, 100)
        val state = SyncState(ids[5], setId, meta = SyncMeta(items = listOf(ItemMeta(ids[0], driveCopy = copy(0)), ItemMeta(ids[1], driveCopy = copy(1)), ItemMeta(ids[2]))))
        val holds = listOf(
            BackupHold(BackupHold.DRIVE, setId, "a@example.com", listOf(HeldItem(ids[0], copy(7)), HeldItem(ids[1], copy(1)), HeldItem(ids[3]))),
            BackupHold(BackupHold.FOLDER, folderSet, "content://tree/1", listOf(HeldItem(ids[0], copy(8)), HeldItem(ids[2], copy(9)))),
        )
        for (sync in listOf(state, null)) {
            val index = ManifestV2(generation = 1, items = emptyList(), sync = sync, backupOnly = holds)
            val all = index.formsOfAll()
            for (id in ids) assertEquals(index.formsOf(id), all(id))
        }
        assertEquals(listOf(null, copy(0), copy(7), copy(8)), ManifestV2(generation = 1, items = emptyList(), sync = state, backupOnly = holds).formsOfAll()(ids[0]))
        assertNull(state.meta.item(ids[4]))
    }

    @Test
    fun theListIsThereAfterALockAndEveryCommitKeepsIt() {
        val fs = MemoryFileSystem()
        val (a, b) = TestVaultsV2.create(fs).use { v ->
            val a = v.add(1).id
            val b = v.add(2).id
            v.list(drive(a, b), folder(a))
            // As it is meant: a file that is still here would win at the unlock (BackupOnlyFreeTest).
            for (id in listOf(a, b)) v.destroy(v.paths.blob(id))
            a to b
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(listOf(drive(a, b), folder(a)), v.manifest.backupOnly)
            v.setFavourite(a, true)
            v.moveToRecentlyDeleted(listOf(b), now())
            assertEquals(listOf(drive(a, b), folder(a)), onDisk(fs, v).use { it.backupOnly }, "in Recently deleted is still in the index")
        }
    }

    @Test
    fun anEntryGoesInTheSameSaveAsItsItemHoweverItIsDeleted() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val ids = (1..6).map { v.add(it).id }
            v.list(drive(*ids.toTypedArray()), folder(ids[0], ids[1]))
            v.deleteForGood(ids[0])
            assertEquals(listOf(drive(*ids.drop(1).toTypedArray()), folder(ids[1])), onDisk(fs, v).use { it.backupOnly })
            v.deleteForGood(listOf(ids[1], ids[2]))
            assertEquals(listOf(drive(*ids.drop(3).toTypedArray())), onDisk(fs, v).use { it.backupOnly }, "an empty hold goes too")
            v.moveToRecentlyDeleted(listOf(ids[3]), 1)
            v.purgeExpired(Long.MAX_VALUE / 2)
            assertEquals(listOf(drive(ids[4], ids[5])), v.manifest.backupOnly)
            v.replaceItem(ids[4], TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(500, 9)), null)
            assertEquals(listOf(drive(ids[5])), v.manifest.backupOnly)
            v.deleteForGood(ids[5])
            assertTrue(onDisk(fs, v).use { it.backupOnly.isEmpty() })
            assertEquals(7, ManifestV2Codec.encode(v.manifest)[1].toInt(), "and the schema is 7 again")
        }
    }

    @Test
    fun aVaultWithNoListCommitsTheIndexItWasGiven() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.add(1)
            val next = v.manifest.copy(generation = v.manifest.generation + 1, lastBackupAt = 5)
            v.commitIndex(next)
            onDisk(fs, v).use { assertContentEquals(ManifestV2Codec.encode(next), ManifestV2Codec.encode(it)) }
        }
    }

    @Test
    fun noSnapshotOrHeadOnDriveHasTheListAndAJoiningPhoneStartsWithNone() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.syncClock = now
            v.attachToSet(store, setId, now)
            store.files[SyncNames.KEYS] = TestVaultsV2.oldKeys(v, setId, ms)
            val a = v.add(1).id
            v.list(drive(a), folder(a))
            v.setCaption(a, "Lake")
            val device = SyncDevice("A", SyncDevice.ANDROID, 0, 0)
            assertIs<VaultSyncOutcome.Synced>(v.syncWithSet(store, device, now))
            assertEquals(listOf(drive(a), folder(a)), v.manifest.backupOnly, "a sync's own commits keep it")
            // The next one writes a whole snapshot as well.
            store.files.remove(SyncNames.snap(v.manifest.sync!!.deviceId))
            v.setCaption(a, "Lake at dawn")
            v.syncWithSet(store, device, now)

            val snaps = store.files.keys.filter { it.endsWith("/snap") }
            assertTrue(snaps.isNotEmpty())
            for (name in snaps) {
                val record = store.read(name)
                val me = v.manifest.sync!!.deviceId
                DeviceRecordV1.openSnapshot(record, v.keys.syncKey, v.vaultId, v.area, me).second.close() // refused if it had the list
                val message = DeviceRecordV1.open(record, DeviceRecordV1.SNAP, me, v.keys.syncKey, v.vaultId, v.area).message
                val schema = SyncWire.decode(SyncWire.Snapshot.serializer(), message) { it.manifest!![1].toInt() }
                assertTrue(schema == 7 || schema == 8, "the number as written: $schema")
            }
            TestVaultsV2.phrase().use { p ->
                OpenedBackupSet.open(MemorySource(store.read(SyncNames.HEAD)), p).use { assertTrue(it.manifest.backupOnly.isEmpty() && it.manifest.items.size == 1) }
            }
        }
        val joined = TestVaultsV2.phrase().use { p ->
            JoinSource.fromKeys(store, setId, p)!!.use { source ->
                VaultStoreV2(MemoryFileSystem()).joinFromSet(
                    store, source, p, TestVaultsV2.pin, hardware, TestVaultsV2.PARAMETERS, SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                ).first
            }
        }
        joined.use { assertTrue(it.manifest.backupOnly.isEmpty() && it.manifest.items.size == 1) }
    }

    @Test
    fun noBackupFileOrFolderHeadHasTheList() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.add(1)
            v.list(drive(a.id), folder(a.id))
            assertTrue(v.manifestForBackup().backupOnly.isEmpty())
            val copy = DriveCopy(folderSet, SyncMeta.QUALITY_HIGH, 700, 2048, 1536)
            assertTrue(v.manifest.withCopies(mapOf(a.id to copy)).backupOnly.isEmpty(), "with a copy too")
            val file = MemorySink().also { v.exportBackup(it, createdAt = 77) }.toByteArray()
            // Straight from the index, by a caller that forgot.
            val head = BackupSetV1.writeHead(v.manifest, v.area, v.keys.indexKey, v.keys.backupInfoKey, v.vaultId, folderSet.toByteArray(), 3, 77)
            TestVaultsV2.phrase().use { p ->
                OpenedBackupV2.open(MemorySource(file), p).use { assertTrue(it.manifest.backupOnly.isEmpty() && it.manifest.items.size == 1) }
                OpenedBackupSet.open(MemorySource(head), p).use { assertTrue(it.manifest.backupOnly.isEmpty() && it.manifest.items.size == 1) }
            }
            assertEquals(listOf(drive(a.id), folder(a.id)), v.manifest.backupOnly)
        }
    }

    @Test
    fun aDecoysIndexNeverHasTheList() {
        val fs = MemoryFileSystem()
        val duress = "4646".encodeToByteArray()
        TestVaultsV2.create(fs).use { v ->
            val a = v.add(1).id
            v.list(drive(a))
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
            v.setDuressSecret(duress, hardware)
            assertEquals(listOf(drive(a)), v.manifest.backupOnly)
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v ->
            assertTrue(v.manifest.backupOnly.isEmpty())
            v.add(2)
            assertTrue(onDisk(fs, v).use { it.backupOnly.isEmpty() })
        }
        // An area known to be a decoy does not get one even if it is given one.
        TestVaultsV2.open(fs, duress).use { v ->
            assertTrue(v.isDecoyForBackup)
            v.list(drive(v.manifest.items.single().id))
            assertTrue(v.manifest.backupOnly.isEmpty())
            assertTrue(onDisk(fs, v).use { it.backupOnly.isEmpty() })
        }
    }
}
