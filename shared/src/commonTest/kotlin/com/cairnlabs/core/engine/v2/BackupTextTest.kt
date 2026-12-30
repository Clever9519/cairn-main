package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §27.7 (Owner 2026-12-24): a backup file and a folder backup set carry the words read from photos; a restore keeps them. */
class BackupTextTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val text = SmartShard.KIND_TEXT
    private val now = 1_800_000_000_000L
    private val newPin = "5555".encodeToByteArray()

    /** An owner with two photos; with [words], text reading on and both read (the second found nothing). */
    private fun owner(words: Boolean, both: Boolean = true): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addItem(photo(1), source(content(3_000, 1)), null)
            val b = v.addItem(photo(2), source(content(3_000, 2)), null)
            // Another kind is never carried.
            v.addSmartEntries(SmartShard.KIND_IMAGE_VECTORS, "v1", listOf(SmartEntry(a.id, byteArrayOf(1, 2))))
            if (words) {
                v.setTextReadingOn(true)
                val read = listOf(SmartEntry(a.id, "BOARDING PASS".encodeToByteArray()), SmartEntry(b.id, ByteArray(0)))
                v.addSmartEntries(text, "m1", if (both) read else read.take(1))
            }
        }
        return fs
    }

    private fun backupOf(fs: MemoryFileSystem): ByteArray = TestVaultsV2.open(fs).use { v -> MemorySink().also { v.exportBackup(it, 77) }.toByteArray() }

    @Test
    fun aBackupCarriesTheWordsAndARestoreKeepsThem() {
        val fs = owner(words = true)
        val ids = TestVaultsV2.open(fs).use { v -> v.manifest.items.map { it.id } }
        val backup = backupOf(fs)
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(backup), p).use { o ->
                assertTrue(o.textOn)
                assertEquals(listOf(text), o.manifest.smart!!.shards.map { it.kind }, "only text shards go")
                assertEquals(1, o.textShardCount)
                var entries = 0
                o.eachTextShard { entries += it.entries.size }
                assertEquals(2, entries)
            }
        }
        val into = MemoryFileSystem()
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(into).restoreFromBackup(MemorySource(backup), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertTrue(v.textReadingOn)
            assertContentEquals("BOARDING PASS".encodeToByteArray(), v.smartEntry(text, "m1", ids[0], now))
            assertEquals(ids.toSet(), v.smartIndexed(text, "m1"), "both are read, so neither is read again")
            assertEquals(0, v.sweepOrphans(), "the new shards are the vault's own")
        }
    }

    @Test
    fun withTextOffABackupHasNoSmartPartAsBefore() {
        val backup = backupOf(owner(words = false))
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(backup), p).use { o ->
                assertNull(o.manifest.smart)
                assertFalse(o.textOn)
                assertEquals(0, o.textShardCount)
            }
        }
    }

    @Test
    fun anOlderReaderSeesOnlyTheItems() {
        // An older app lists types 1 and 2 and skips any other by its length (§15.4); the words are a type 3 after them.
        val backup = backupOf(owner(words = true))
        val source = MemorySource(backup)
        val length = VaultCrypto.readU64(ByteArray(8).also { source.readFully(com.cairnlabs.core.format.v2.BackupV2.OFFSET_INDEX_LENGTH.toLong(), it, 0, 8) }, 0)
        val start = com.cairnlabs.core.format.v2.BackupV2.OFFSET_INDEX + length
        val part = com.cairnlabs.core.format.v2.DamagedV2Exception.Part.BACKUP
        val magic = com.cairnlabs.core.format.v2.BackupV2.TRAILER_MAGIC
        assertEquals(listOf(1, 2, 1, 2), com.cairnlabs.core.format.v2.Sections.scan(source, start, part, magic).map { it.type })
        val every = setOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9).toSet()
        assertEquals(listOf(1, 2, 1, 2, 3), com.cairnlabs.core.format.v2.Sections.scan(source, start, part, magic, keep = every).map { it.type })
    }

    /** The owner's set copied into a folder, leaving out the pieces [skip] names. */
    private fun folderOf(fs: MemoryFileSystem, bundle: com.cairnlabs.core.backup.set.SealedBundle, skip: Set<String> = emptySet()): Pair<MemoryFileSystem, String> {
        val sets = MemoryFileSystem()
        val folder = "sets/" + BackupSetV1.folderName(bundle.setId)
        sets.createDirectories(folder)
        sets.writeDurably("$folder/${BackupSetV1.HEAD}", bundle.head)
        for (piece in bundle.pieces) {
            if (piece.name in skip) continue
            val dir = if (piece.name.endsWith(".thumb")) "vault/thumbs" else "vault/files"
            sets.writeDurably("$folder/${piece.name}", fs.readBytes("$dir/${piece.name}"))
        }
        return sets to folder
    }

    private fun shardPiece(v: UnlockedVaultV2) = BackupSetV1.pieceName(v.manifest.smart!!.shards.single { it.kind == text }.id, com.cairnlabs.core.crypto.ItemKind.BLOB)

    @Test
    fun aFolderSetCarriesTheWordsAndARestoreKeepsThem() {
        val fs = owner(words = true)
        val (sets, folder, ids) = TestVaultsV2.open(fs).use { v ->
            val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            assertEquals(1, bundle.shardPieces)
            assertEquals(4, bundle.itemPieces.size)
            val shard = bundle.pieces.last()
            assertEquals(shardPiece(v), shard.name)
            assertEquals(fs.size("vault/files/${shard.name}"), shard.size, "the index's container_size is the file's")
            val bundleBack = com.cairnlabs.core.backup.set.SealedBundle.decode(bundle.encode())!!
            assertEquals(1, bundleBack.shardPieces)
            val (sets, folder) = folderOf(fs, bundle)
            Triple(sets, folder, v.manifest.items.map { it.id })
        }
        val r = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }
        r.vault.use { v ->
            assertEquals(2, r.restored)
            assertTrue(v.textReadingOn)
            assertContentEquals("BOARDING PASS".encodeToByteArray(), v.smartEntry(text, "m1", ids[0], now))
            assertEquals(ids.toSet(), v.smartIndexed(text, "m1"))
            assertTrue(v.manifest.smart!!.shards.none { it.kind == SmartShard.KIND_IMAGE_VECTORS })
        }
    }

    @Test
    fun aBackupOfTwoModelsResultsKeepsThemApartAndTheOldGoWhereTheFileIs() {
        // §27.3 (2026-12-25): b's words are an older model's. Restored, both photos' files are here, so b is read again.
        val fs = owner(words = true, both = false)
        val (a, b) = TestVaultsV2.open(fs).use { v ->
            val (a, b) = v.manifest.items.map { it.id }
            v.addSmartEntries(text, "m0", listOf(SmartEntry(b, "OLD".encodeToByteArray())))
            a to b
        }
        val backup = backupOf(fs)
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertEquals(setOf(a), v.smartIndexed(text, "m1"))
            assertEquals(setOf(b), v.smartIndexed(text, "m0"))
            assertEquals(setOf(a, b), v.smartEntries(text, "m1", now).keys, "both are found until then")
            v.dropStaleSmartShards(mapOf(text to "m1"))
            assertEquals(listOf("m1"), v.manifest.smart!!.shards.filter { it.kind == text }.map { it.modelId })
        }
    }

    @Test
    fun aFolderSetFollowsTheSwitchAndNewWords() {
        val fs = owner(words = true, both = false)
        TestVaultsV2.open(fs).use { v ->
            val sets = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 })
            val first = sets.startSet(v)
            assertNull(sets.sealNow(v), "nothing changed")
            // New words, no item change: a new head names the new shard.
            v.addSmartEntries(text, "m1", listOf(SmartEntry(v.manifest.items[1].id, "GATE 9".encodeToByteArray())))
            val second = sets.sealNow(v)!!
            assertEquals(first.headGeneration + 1, second.headGeneration)
            assertEquals(shardPiece(v), second.pieces.last().name)
            assertFalse(second.pieces.last().name in first.pieces.map { it.name })
            // Off: the next head names no shard, so the copier deletes the old pieces as strays.
            v.setTextReadingOn(false)
            val third = sets.sealNow(v)!!
            assertEquals(0, third.shardPieces)
            assertEquals(4, third.pieces.size)
            val atLock = sets.sealAtLock(v)
            assertNull(atLock, "the lock has nothing new to seal")
        }
    }

    @Test
    fun theLockSealsAHeadForNewWordsWithNoFileRead() {
        val fs = owner(words = true, both = false)
        TestVaultsV2.open(fs).use { v ->
            val sets = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 })
            sets.startSet(v)
            v.addSmartEntries(text, "m1", listOf(SmartEntry(v.manifest.items[1].id, "GATE 9".encodeToByteArray())))
            assertTrue(sets.sealAtLock(v) != null, "new words seal at the lock")
        }
    }

    @Test
    fun aMissingShardPieceLosesOnlyTheWords() {
        val fs = owner(words = true)
        val (sets, folder) = TestVaultsV2.open(fs).use { v ->
            val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            folderOf(fs, bundle, skip = setOf(shardPiece(v)))
        }
        val r = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }
        r.vault.use { v ->
            assertEquals(2, r.restored)
            assertEquals(0, r.leftOut)
            assertTrue(v.textReadingOn, "on, so the photos are read again")
            assertTrue(v.smartIndexed(text, "m1").isEmpty())
        }
    }

    @Test
    fun wordsKeptWhileOffAreInNoBackupAndNoSwitchTurnsOn() {
        val fs = owner(words = true, both = false)
        TestVaultsV2.open(fs).use { v -> v.setTextReadingOn(false) }
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(backupOf(fs)), p).use { o ->
                assertFalse(o.textOn)
                assertEquals(0, o.textShardCount)
            }
        }
        // On again: the next backup has them, though nothing was read again.
        TestVaultsV2.open(fs).use { v -> v.setTextReadingOn(true) }
        TestVaultsV2.phrase().use { p ->
            OpenedBackupV2.open(MemorySource(backupOf(fs)), p).use { o ->
                assertTrue(o.textOn)
                assertEquals(1, o.textShardCount)
            }
        }
    }

    @Test
    fun shardsFromBeforeTheirSizeWasRecordedGetItAtTheUnlock() {
        val fs = owner(words = true)
        TestVaultsV2.open(fs).use { v ->
            v.clearShardSizesForTest()
            val sets = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 })
            assertEquals(0, sets.startSet(v).shardPieces, "no size, so no piece")
            v.recordShardSizes()
            val shard = v.manifest.smart!!.shards.single { it.kind == text }
            assertEquals(fs.size("vault/files/" + shardPiece(v)), shard.containerSize)
            assertEquals(1, sets.sealNow(v)!!.shardPieces)
        }
    }

    @Test
    fun coloursAreOffByDefaultAndGoWithEveryBackup() {
        val colours = SmartShard.KIND_COLOURS
        val fs = MemoryFileSystem()
        val ids = TestVaultsV2.create(fs).use { v ->
            val a = v.addItem(photo(1), source(content(3_000, 1)), null)
            assertFalse(v.coloursOn)
            assertEquals(0, v.addSmartEntries(colours, "c1", listOf(SmartEntry(a.id, ByteArray(12) { 1 }))), "off: not kept")
            v.setColoursOn(true)
            assertEquals(1, v.addSmartEntries(colours, "c1", listOf(SmartEntry(a.id, ByteArray(12) { 1 }))))
            val back = com.cairnlabs.core.format.v2.ManifestV2Codec.decode(com.cairnlabs.core.format.v2.ManifestV2Codec.encode(v.manifest))
            assertTrue(back.smart!!.coloursOn, "field 5 round-trips")
            listOf(a.id)
        }
        // A backup file.
        val backup = backupOf(fs)
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertTrue(v.coloursOn)
            assertFalse(v.textReadingOn, "only what was on")
            assertEquals(ids.toSet(), v.smartIndexed(colours, "c1"))
        }
        // A folder set.
        val (sets, folder) = TestVaultsV2.open(fs).use { v ->
            folderOf(fs, BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v).also { assertEquals(1, it.shardPieces) })
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.vault.use { v -> assertEquals(ids.toSet(), v.smartIndexed(colours, "c1")) }
        // Off keeps them, unseen.
        TestVaultsV2.open(fs).use { v ->
            v.setColoursOn(false)
            assertEquals(1, v.smartSaved(colours))
            assertTrue(v.smartEntries(colours, "c1", 5).isEmpty())
        }
    }
    @Test
    fun transcriptsAreOffByDefaultAndGoWithEveryBackup() {
        // §27.2.4 (2026-12-25): speech to text's switch and transcripts, as colours.
        val kind = SmartShard.KIND_TRANSCRIPTS
        val fs = MemoryFileSystem()
        val ids = TestVaultsV2.create(fs).use { v ->
            val a = v.addItem(NewItemV2(com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), source(content(3_000, 1)), null)
            assertFalse(v.speechOn)
            assertEquals(0, v.addSmartEntries(kind, "w1", listOf(SmartEntry(a.id, "hello".encodeToByteArray()))), "off: not kept")
            v.setSpeechOn(true)
            assertEquals(1, v.addSmartEntries(kind, "w1", listOf(SmartEntry(a.id, "hello".encodeToByteArray()))))
            val back = com.cairnlabs.core.format.v2.ManifestV2Codec.decode(com.cairnlabs.core.format.v2.ManifestV2Codec.encode(v.manifest))
            assertTrue(back.smart!!.speechOn, "field 9 round-trips")
            listOf(a.id)
        }
        // A backup file.
        val backup = backupOf(fs)
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertTrue(v.speechOn)
            assertFalse(v.textReadingOn || v.coloursOn, "only what was on")
            assertEquals(ids.toSet(), v.smartIndexed(kind, "w1"))
        }
        // A folder set.
        val (sets, folder) = TestVaultsV2.open(fs).use { v ->
            folderOf(fs, BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v).also { assertEquals(1, it.shardPieces) })
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.vault.use { v ->
            assertTrue(v.speechOn)
            assertEquals(ids.toSet(), v.smartIndexed(kind, "w1"))
        }
        // Off keeps them, and the next backup carries none.
        TestVaultsV2.open(fs).use { v ->
            v.setSpeechOn(false)
            assertEquals(1, v.smartSaved(kind))
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backupOf(fs)), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertFalse(v.speechOn)
            assertTrue(v.smartIndexed(kind, "w1").isEmpty())
        }
    }

    @Test
    fun facesAndPeopleAreOffByDefaultAndGoWithEveryBackup() {
        // §27.2.5 and §27.9 (Owner 2026-12-25, "Yes, save in backups"): each photo's faces and the people named.
        val kind = SmartShard.KIND_FACES
        val fs = MemoryFileSystem()
        val ids = TestVaultsV2.create(fs).use { v ->
            val a = v.addItem(photo(1), source(content(3_000, 1)), null)
            val b = v.addItem(photo(2), source(content(3_000, 2)), null)
            assertFalse(v.facesOn)
            assertEquals(0, v.addSmartEntries(kind, "f1", listOf(SmartEntry(a.id, byteArrayOf(1)))), "off: not kept")
            v.setSmartPeople(listOf(com.cairnlabs.core.format.v2.SmartPerson("Ann", listOf(com.cairnlabs.core.format.v2.FaceAnchor(a.id, 0)))))
            assertTrue(v.smartPeople.isEmpty(), "off: no names kept")
            v.setFacesOn(true)
            assertEquals(2, v.addSmartEntries(kind, "f1", listOf(SmartEntry(a.id, byteArrayOf(1)), SmartEntry(b.id, ByteArray(0)))))
            v.setSmartPeople(listOf(com.cairnlabs.core.format.v2.SmartPerson("Ann", listOf(com.cairnlabs.core.format.v2.FaceAnchor(a.id, 0)))))
            val back = com.cairnlabs.core.format.v2.ManifestV2Codec.decode(com.cairnlabs.core.format.v2.ManifestV2Codec.encode(v.manifest))
            assertTrue(back.smart!!.facesOn, "field 10 round-trips")
            assertEquals(listOf("Ann"), back.smart!!.people.map { it.name }, "field 11 round-trips")
            listOf(a.id, b.id)
        }
        // A backup file.
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backupOf(fs)), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertTrue(v.facesOn)
            assertFalse(v.textReadingOn || v.coloursOn || v.speechOn, "only what was on")
            assertEquals(ids.toSet(), v.smartIndexed(kind, "f1"))
            assertEquals(listOf(com.cairnlabs.core.format.v2.SmartPerson("Ann", listOf(com.cairnlabs.core.format.v2.FaceAnchor(ids[0], 0)))), v.smartPeople)
        }
        // A folder set.
        val (sets, folder) = TestVaultsV2.open(fs).use { v ->
            folderOf(fs, BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v).also { assertEquals(1, it.shardPieces) })
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.vault.use { v ->
            assertTrue(v.facesOn)
            assertEquals(ids.toSet(), v.smartIndexed(kind, "f1"))
            assertEquals(listOf("Ann"), v.smartPeople.map { it.name })
        }
        // A photo deleted takes its faces and its anchors with it (§27.3, §27.9).
        TestVaultsV2.open(fs).use { v ->
            v.deleteForGood(ids[0])
            assertEquals(setOf(ids[1]), v.smartIndexed(kind, "f1"))
            assertTrue(v.smartPeople.isEmpty(), "Ann's only face is gone, so Ann is")
            v.setSmartPeople(listOf(com.cairnlabs.core.format.v2.SmartPerson("Bo", listOf(com.cairnlabs.core.format.v2.FaceAnchor(ids[1], 0)))))
        }
        // Off keeps the faces and the names, unseen, and the next backup carries none.
        TestVaultsV2.open(fs).use { v ->
            v.setFacesOn(false)
            assertEquals(1, v.smartSaved(kind))
            assertTrue(v.smartPeople.isEmpty(), "no name is shown")
            assertEquals(listOf("Bo"), v.manifest.smart!!.people.map { it.name })
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backupOf(fs)), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.use { v ->
            assertFalse(v.facesOn)
            assertTrue(v.smartIndexed(kind, "f1").isEmpty())
            assertTrue(v.smartPeople.isEmpty())
        }
        TestVaultsV2.open(fs).use { v ->
            v.setFacesOn(true)
            assertEquals(listOf("Bo"), v.smartPeople.map { it.name }, "on again: the names are back")
            v.setFacesOn(false)
            v.deleteSmartResults(kind)
            assertTrue(v.manifest.smart?.people.orEmpty().isEmpty() && v.smartSaved(kind) == 0, "deleted: the names go too")
        }
    }
}
