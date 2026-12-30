package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RestoredFromSet
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P10.6, the whole engine at once: a vault's set started by [BackupSets],
 * copied by [BackupSetCopier] into a folder whose head goes in by
 * [FolderHeadSwap], read back by [FolderSetSource] and restored by
 * `restoreFromSet`.
 */
class BackupSetEndToEndTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bodies = listOf(content(150_000, 1), content(400, 2), content(9_000, 3))
    private val thumbs = listOf(content(2_000, 4), content(300, 5), content(700, 6))
    private val newPin = "5555".encodeToByteArray()

    /** A set's folder on [fs] as a destination: a piece is written under a temp name and renamed, the head by [FolderHeadSwap]. */
    private class FolderDestination(private val fs: MemoryFileSystem, private val dir: String) : BackupDestination {
        var puts = 0

        private fun path(name: String) = "$dir/$name"

        private val ops = object : FolderOps {
            override fun exists(name: String) = fs.exists(path(name))
            override fun open(name: String): FileSource = fs.openRead(path(name))
            override fun writeSynced(name: String, source: RandomAccessSource) = fs.writeDurably(path(name), bytesOf(source))
            override fun delete(name: String) = fs.delete(path(name))
            override fun rename(from: String, to: String) = fs.rename(path(from), path(to))
        }

        override fun list(): Set<String> {
            fs.createDirectories(dir)
            return fs.list(dir).toSet()
        }

        override fun put(name: String, piece: RandomAccessSource) {
            fs.writeDurably(path("$name.tmp"), bytesOf(piece))
            fs.rename(path("$name.tmp"), path(name))
            puts++
        }

        override fun putHead(head: RandomAccessSource) = FolderHeadSwap.replace(ops, head)

        override fun delete(name: String) = fs.delete(path(name))

        private fun bytesOf(source: RandomAccessSource) =
            ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
    }

    private class Started(val vaultFs: MemoryFileSystem, val bundle: SealedBundle, val ids: List<ObjectId>) {
        /** The copier's view of the phone: a piece from `files/` or `thumbs/`, or null if gone. */
        fun openLocal(name: String): FileSource? =
            listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
    }

    private fun started(): Started {
        val fs = MemoryFileSystem()
        return TestVaultsV2.create(fs).use { v ->
            for (i in bodies.indices) v.addItem(photo(1_700_000_000_000L + i), source(bodies[i]), thumbs[i])
            val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            Started(fs, bundle, v.manifest.items.map { it.id })
        }
    }

    private fun restore(sets: MemoryFileSystem, folder: String): RestoredFromSet =
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }

    /** The restored vault holds exactly items [expected] (indices into [bodies]), each whole. */
    private fun assertHolds(r: RestoredFromSet, s: Started, expected: List<Int>) {
        r.vault.use { v ->
            assertEquals(expected.size, r.restored)
            assertEquals(bodies.size - expected.size, r.leftOut)
            assertEquals(expected.map { s.ids[it] }, v.manifest.items.map { it.id })
            for ((n, item) in v.manifest.items.withIndex()) {
                assertContentEquals(bodies[expected[n]], TestVaultsV2.readAll(v, item), "item ${expected[n]}")
                assertContentEquals(thumbs[expected[n]], v.readThumbnail(item.id), "thumbnail ${expected[n]}")
            }
        }
    }

    @Test
    fun aSetCopiedToAFolderRestoresTheSameItems() {
        val s = started()
        val sets = MemoryFileSystem()
        val folder = "backups/" + BackupSetV1.folderName(s.bundle.setId)
        val dest = FolderDestination(sets, folder)

        val result = BackupSetCopier(s::openLocal).copy(dest, s.bundle, headGenerationThere = 0, stop = { false })

        assertEquals(CopyResult.Done(copied = 6, deleted = 0, skipped = 0, headGeneration = 1), result)
        assertEquals(setOf(BackupSetV1.HEAD) + s.bundle.pieces.map { it.name }, sets.list(folder).toSet())
        assertHolds(restore(sets, folder), s, listOf(0, 1, 2))
    }

    /**
     * Review F9 (2026-12-25): results read since the head was sealed do not hold the run. Held, it would leave the new
     * photo, already copied, in a folder whose head does not name it, for as long as reading goes on.
     */
    @Test
    fun resultsReplacedDuringACopyNeverKeepAPhotoOutOfTheBackup() {
        val fs = MemoryFileSystem()
        val local = { name: String -> listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(fs::exists)?.let(fs::openRead) }
        val sets = MemoryFileSystem()
        val text = SmartShard.KIND_TEXT
        TestVaultsV2.create(fs).use { v ->
            val backups = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 })
            fun add(i: Int) = v.addItem(photo(1_700_000_000_000L + i), source(bodies[i]), thumbs[i])
            fun read(item: ItemV2, s: String) = v.addSmartEntries(text, "m1", listOf(SmartEntry(item.id, s.encodeToByteArray())))
            v.setTextReadingOn(true)
            read(add(0), "ONE")
            val unread = add(2)
            val first = backups.startSet(v)
            val folder = "backups/" + BackupSetV1.folderName(first.setId)
            val dest = FolderDestination(sets, folder)
            fun run(b: SealedBundle, there: Long) =
                BackupSetCopier(local).copy(dest, b, headGenerationThere = there, stop = { false }, bundleIsBehind = backups::bundleIsBehind)
            assertEquals(CopyResult.Done(copied = 5, deleted = 0, skipped = 0, headGeneration = 1), run(first, 0))

            // A new photo; the run that takes it finds the results' file its head names already replaced by reading.
            read(add(1), "TWO")
            val bundle = backups.sealNow(v)!!
            read(unread, "THREE")
            assertFalse(backups.bundleIsBehind())
            assertEquals(CopyResult.Done(copied = 2, deleted = 1, skipped = 1, headGeneration = 2), run(bundle, 1))
            restore(sets, folder).let { r ->
                r.vault.use {
                    assertEquals(3, r.restored, "every photo is there, whatever became of the results")
                    assertEquals(0, r.leftOut)
                }
            }

            // The next seal is due for the results alone, and brings them.
            val third = backups.sealNow(v)!!
            assertEquals(3, (run(third, 2) as CopyResult.Done).headGeneration)
            restore(sets, folder).let { r -> r.vault.use { b -> assertEquals(3, b.smartIndexed(text, "m1").size) } }
        }
    }

    @Test
    fun aFirstCopyCutShortRestoresWhatItHolds() {
        val s = started()
        val sets = MemoryFileSystem()
        val folder = "backups/" + BackupSetV1.folderName(s.bundle.setId)
        val dest = FolderDestination(sets, folder)
        val copier = BackupSetCopier(s::openLocal)

        // Plan decision 4: the head goes first, then one piece (item 0's blob) before the stop.
        assertEquals(CopyResult.Stopped(1), copier.copy(dest, s.bundle, headGenerationThere = 0, stop = { dest.puts >= 1 }))
        assertTrue(sets.exists("$folder/${BackupSetV1.HEAD}"))
        assertHolds(restore(sets, folder), s, emptyList()) // its thumbnail is not there yet, so item 0 is left out too

        // The next run finds the head and adds one more piece (item 0's thumbnail): item 0 is whole.
        assertEquals(CopyResult.Stopped(1), copier.copy(dest, s.bundle, headGenerationThere = 1, stop = { dest.puts >= 2 }))
        assertHolds(restore(sets, folder), s, listOf(0))

        // And a run left to finish completes the set.
        val done = copier.copy(dest, s.bundle, headGenerationThere = 1, stop = { false })
        assertEquals(CopyResult.Done(copied = 4, deleted = 0, skipped = 0, headGeneration = 1), done)
        assertFalse(sets.list(folder).any { it.endsWith(".tmp") || it == BackupSetV1.HEAD_NEW })
        assertHolds(restore(sets, folder), s, listOf(0, 1, 2))
    }
}
