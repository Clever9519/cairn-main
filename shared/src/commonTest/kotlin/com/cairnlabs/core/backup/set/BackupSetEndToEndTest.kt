package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RestoredFromSet
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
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
