package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SetSync
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * §27.3 (Owner 2026-12-25, "fix all five"): a delete on a phone with no space for the shard without the deleted photo's
 * entry. It always goes through, and nothing that cannot be made again is lost with it.
 */
class FullPhoneShardTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val text = SmartShard.KIND_TEXT
    private val now = 1_800_000_000_000L

    /** No container is written while [full]: until a file of [frees] is destroyed, or for good without one. */
    private class FullPhone(private val inner: VaultFileSystem, var frees: String? = null) : VaultFileSystem by inner {
        var full = false
        override fun openWrite(path: String): FileSink {
            if (frees?.let { !inner.exists(it) } == true) full = false
            if (full) throw IllegalArgumentException("no space left")
            return inner.openWrite(path)
        }
    }

    private fun words(id: ObjectId, s: String) = SmartEntry(id, s.encodeToByteArray())
    private val UnlockedVaultV2.shards get() = manifest.smart?.shards.orEmpty()
    private fun UnlockedVaultV2.found() = smartEntries(text, "m1", now).mapValues { it.value.decodeToString() }
    private fun fileOf(id: ObjectId) = "vault/files/${id.toHex()}.blob"

    /** What the shards really hold, whoever may see it. */
    private fun UnlockedVaultV2.held(): Set<ObjectId> = shards.flatMapTo(HashSet()) { smartShards.ids(it).orEmpty() }

    /** Photos a, b and c with words; with [away], the files of a and b are not on this phone. */
    private fun three(fs: MemoryFileSystem, away: Boolean = true): List<ObjectId> {
        val ids = TestVaultsV2.create(fs).use { v ->
            val items = List(3) { v.addItem(photo(it + 1L), source(content(900, it)), null).id }
            v.setTextReadingOn(true)
            v.addSmartEntries(text, "m1", listOf(words(items[0], "alpha"), words(items[1], "beta"), words(items[2], "gamma")))
            items
        }
        if (away) ids.take(2).forEach { fs.delete(fileOf(it)) }
        return ids
    }

    private fun assertTidy(fs: MemoryFileSystem, v: UnlockedVaultV2, away: Set<ObjectId>) {
        v.sweepOrphans()
        assertEquals((v.manifest.items.map { it.id }.filter { it !in away } + v.shards.map { it.id }).map { "${it.toHex()}.blob" }.sorted(), fs.list("vault/files"))
    }

    @Test
    fun theDeletedPhotosFileMakesTheSpaceAndItsEntryGoesAtOnce() {
        val disk = MemoryFileSystem()
        val (a, b, c) = three(disk)
        val fs = FullPhone(disk, frees = fileOf(c))
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.deleteForGood(c)
            assertEquals(mapOf(a to "alpha", b to "beta"), v.found())
            assertEquals(setOf(a, b), v.held(), "in the same call")
            assertTrue(v.shards.all { it.containerSize > 0 })
            assertTidy(disk, v, setOf(a, b))
        }
    }

    @Test
    fun withNoSpaceAtAllItStaysUnseenAndGoesAtTheNextCommitThatCan() {
        val disk = MemoryFileSystem()
        val (a, b, c) = three(disk)
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.deleteForGood(c)
            assertTrue(v.manifest.items.none { it.id == c } && !disk.exists(fileOf(c)), "the delete went through")
            assertEquals(mapOf(a to "alpha", b to "beta"), v.found())
            assertNull(v.smartEntry(text, "m1", c, now))
            assertEquals(setOf(a, b), v.smartIndexed(text, "m1"))
            assertEquals(setOf(a, b, c), v.held(), "still in the shard")
            // It does not travel: neither to Drive, nor in a folder's head, which name only shards with a size.
            assertTrue(SetSync.wordsOf(v.manifest).shards.isEmpty())
            v.recordShardSizes()
            assertTrue(v.shards.all { it.containerSize == 0L }, "no size while it holds that")
            // Any commit tries again, first in vain.
            v.setMemoriesOn(false)
            assertEquals(setOf(a, b, c), v.held())
            fs.full = false
            v.setMemoriesOn(true)
            assertEquals(setOf(a, b), v.held())
            assertEquals(mapOf(a to "alpha", b to "beta"), v.found())
            assertEquals(1, SetSync.wordsOf(v.manifest).shards.size)
            assertTidy(disk, v, setOf(a, b))
        }
    }

    @Test
    fun itGoesAtTheNextUnlockOrTheNextReading() {
        val disk = MemoryFileSystem()
        val (a, b, c) = three(disk)
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { fs.full = true; it.deleteForGood(c) }
        for (again in listOf<(UnlockedVaultV2) -> Unit>(
            { it.recordShardSizes() },
            { it.dropStaleSmartShards(mapOf(text to "m1")) },
            { it.dropStaleSmartShards(mapOf(text to "m2")) },
            { it.dropStaleSmartShards(emptyMap()) },
        )) {
            val d = disk.copy()
            TestVaultsV2.open(d).use { v ->
                assertEquals(setOf(a, b, c), v.held())
                again(v)
                assertEquals(setOf(a, b), v.held())
                assertEquals(setOf(a, b), v.found().keys)
                assertTrue(v.shards.all { it.containerSize > 0 })
                assertTidy(d, v, setOf(a, b))
            }
        }
    }

    @Test
    fun newResultsTakeTheLeftoverWithThem() {
        val disk = MemoryFileSystem()
        val (a, b, c) = three(disk)
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { v ->
            val d = v.addItem(photo(9), source(content(900, 9)), null).id
            fs.full = true
            v.deleteForGood(c)
            assertEquals(setOf(a, b, c), v.held())
            fs.full = false
            v.addSmartEntries(text, "m1", listOf(words(d, "delta")))
            assertEquals(setOf(a, b, d), v.held())
            assertEquals(mapOf(a to "alpha", b to "beta", d to "delta"), v.found())
        }
    }

    @Test
    fun aShardThatCanBeMadeAgainGoesWithTheDeletedPhoto() {
        val disk = MemoryFileSystem()
        val (a, _, c) = three(disk, away = false)
        val fs = FullPhone(disk)
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.deleteForGood(c)
            assertTrue(v.shards.isEmpty() && v.manifest.items.size == 2)
            fs.full = false
            v.addSmartEntries(text, "m1", listOf(words(a, "alpha again")))
            assertEquals(mapOf(a to "alpha again"), v.found())
        }
    }

    @Test
    fun aBackupFileNeverHoldsTheLeftover() {
        val disk = MemoryFileSystem()
        val (a, _, c) = three(disk, away = false)
        // a's file is away for the delete, and back for the export, which needs every file.
        val fs = FullPhone(disk)
        val file = disk.copy()
        TestVaultsV2.open(fs).use { v ->
            disk.delete(fileOf(a))
            fs.full = true
            v.deleteForGood(c)
            assertEquals(1, v.shards.size)
            disk.openWrite(fileOf(a)).use { out -> file.openRead(fileOf(a)).use { i -> ByteArray(i.size.toInt()).also { i.readFully(0, it, 0, it.size); out.write(it, 0, it.size) } } }
            val shard = v.shards.single()
            assertTrue(!v.holdsOnlyItems(shard))
            val sizes = ArrayList<Long>()
            for (space in listOf(false, true)) {
                var n = 0L
                fs.full = !space
                if (space) v.recordShardSizes()
                v.exportBackup({ _, _, length -> n += length }, now)
                sizes += n
            }
            assertTrue(sizes[1] > sizes[0], "the shard is in the backup only once the entry is out of it")
        }
    }

    @Test
    fun aCrashAtAnyStepLosesNothingAndTheNextUnlockEndsIt() {
        val before = MemoryFileSystem()
        val (a, b, c) = three(before)
        fun run(disk: VaultFileSystem) {
            val fs = FullPhone(disk, frees = fileOf(c))
            TestVaultsV2.open(fs).use { fs.full = true; it.deleteForGood(c) }
        }
        val counter = CrashingFileSystem(before.copy())
        run(counter)
        var stopped = 0
        for (step in 1..counter.steps) {
            val disk = before.copy()
            // The clean-up after a write that found no space takes any failure, so not every step stops the whole run.
            try { run(CrashingFileSystem(disk, step)) } catch (_: SimulatedCrash) { stopped++ }
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                assertTrue(v.found().let { it[a] == "alpha" && it[b] == "beta" }, "step $step")
                v.recordShardSizes()
                val items = v.manifest.items.mapTo(HashSet()) { it.id }
                assertEquals(items, v.held(), "step $step")
                assertTidy(disk, v, setOf(a, b))
            }
        }
        assertTrue(stopped > counter.steps / 2, "$stopped of ${counter.steps}")
    }

    @Test
    fun severalDeletedAtOnceAndADueTimerAreTheSame() {
        val disk = MemoryFileSystem()
        val (a, b, c) = three(disk)
        val fs = FullPhone(disk, frees = fileOf(c))
        TestVaultsV2.open(fs).use { v ->
            fs.full = true
            v.deleteForGood(listOf(b, c))
            assertEquals(setOf(a), v.held())
            assertEquals(mapOf(a to "alpha"), v.found())
        }
    }
}
