package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P16.2a: Recently deleted in the v2 engine (spec v2 section 8.3 Item 13, section 12). */
class RecentlyDeletedEngineTest {

    private val day = 24L * 60 * 60 * 1000
    private val thirtyDays = 30 * day
    private val now = 1_800_000_000_000L

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun add(v: UnlockedVaultV2, seed: Int) = v.addItem(photo(), source(content(60, seed)), null)

    @Test
    fun movingTwoItemsIsOneCommitAndTheyStayReadable() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val b = add(v, 2)
            val c = add(v, 3)
            val generation = v.manifest.generation
            v.moveToRecentlyDeleted(listOf(a.id, b.id), now)
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(listOf(c.id), v.items.map { it.id })
            assertEquals(setOf(a.id, b.id), v.recentlyDeleted.map { it.id }.toSet())
            assertTrue(v.recentlyDeleted.all { it.deletedAt == now })
            assertContentEquals(content(60, 1), TestVaultsV2.readAll(v, v.recentlyDeleted.first { it.id == a.id }))
            assertContentEquals(content(60, 2), TestVaultsV2.readAll(v, v.recentlyDeleted.first { it.id == b.id }))
        }
    }

    @Test
    fun recentlyDeletedListsTheNewestDeletionFirst() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val b = add(v, 2)
            val c = add(v, 3)
            v.moveToRecentlyDeleted(listOf(b.id), now - 2 * day)
            v.moveToRecentlyDeleted(listOf(c.id), now)
            v.moveToRecentlyDeleted(listOf(a.id), now - day)
            assertEquals(listOf(c.id, a.id, b.id), v.recentlyDeleted.map { it.id })
        }
    }

    @Test
    fun anItemAlreadyInRecentlyDeletedKeepsItsFirstDate() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            v.moveToRecentlyDeleted(listOf(a.id), now)
            v.moveToRecentlyDeleted(listOf(a.id), now + 5 * day)
            assertEquals(now, v.recentlyDeleted.single().deletedAt)
        }
    }

    @Test
    fun restoreIsOneCommitAndKeepsTheAlbums() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val b = add(v, 2)
            val album = v.createAlbum("Trip", 1)
            v.addToAlbum(album.id, listOf(a.id))
            v.moveToRecentlyDeleted(listOf(a.id, b.id), now)
            val generation = v.manifest.generation
            v.restore(listOf(a.id))
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(listOf(a.id), v.items.map { it.id })
            assertEquals(listOf(album.id), v.items.single().albumIds)
            assertEquals(0L, v.items.single().deletedAt)
            assertEquals(listOf(b.id), v.recentlyDeleted.map { it.id })
        }
    }

    @Test
    fun deleteForGoodDestroysTheFilesAndDropsLinksAndCover() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = add(v, 1)
            val note = v.addItem(TestVaultsV2.note(), source(content(10, 9)), null)
            v.setLinks(note.id, listOf(a.id))
            val album = v.createAlbum("Trip", 1)
            v.addToAlbum(album.id, listOf(a.id))
            v.setAlbumCover(album.id, a.id)
            v.moveToRecentlyDeleted(listOf(a.id), now)
            assertEquals(listOf(a.id), v.manifest.items.single { it.id == note.id }.linkedIds, "links are kept while it is in Recently deleted")
            v.deleteForGood(a.id)
            assertTrue(v.manifest.items.none { it.id == a.id })
            assertEquals(emptyList(), v.manifest.items.single().linkedIds)
            assertEquals(null, v.manifest.albums.single().coverItemId)
            assertEquals(1, fs.list("vault/files").size)
        }
    }

    @Test
    fun purgeExpiredTakesOnlyTheOnesOlderThanThirtyDays() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val old = add(v, 1)
            val almost = add(v, 2)
            val future = add(v, 3)
            val live = add(v, 4)
            v.moveToRecentlyDeleted(listOf(old.id), now - thirtyDays - 1)
            v.moveToRecentlyDeleted(listOf(almost.id), now - thirtyDays + 1)
            v.moveToRecentlyDeleted(listOf(future.id), now + day)
            assertEquals(1, v.purgeExpired(now))
            assertEquals(setOf(almost.id, future.id), v.recentlyDeleted.map { it.id }.toSet())
            assertEquals(listOf(live.id), v.items.map { it.id })
            assertEquals(0, v.purgeExpired(now), "nothing more is due")
        }
    }

    @Test
    fun purgeExpiredTakesAnItemExactlyThirtyDaysOld() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            v.moveToRecentlyDeleted(listOf(a.id), now - thirtyDays)
            assertEquals(1, v.purgeExpired(now))
        }
    }

    @Test
    fun purgeExpiredNeverTouchesAnItemThatIsNotDeleted() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            add(v, 1)
            assertEquals(0, v.purgeExpired(now + 1000 * day))
            assertEquals(1, v.items.size)
        }
    }

    @Test
    fun aDateOfZeroIsRefusedBecauseZeroMeansNotDeleted() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val generation = v.manifest.generation
            assertFailsWith<IllegalArgumentException> { v.moveToRecentlyDeleted(listOf(a.id), 0L) }
            assertEquals(generation, v.manifest.generation)
        }
    }

    @Test
    fun anUnknownIdThrowsAndCommitsNothing() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val generation = v.manifest.generation
            assertFailsWith<ItemNotFoundException> { v.moveToRecentlyDeleted(listOf(a.id, ObjectId.random()), now) }
            assertFailsWith<ItemNotFoundException> { v.restore(listOf(a.id, ObjectId.random())) }
            assertEquals(generation, v.manifest.generation)
            assertEquals(0L, v.manifest.items.single().deletedAt)
        }
    }

    @Test
    fun aCrashBetweenTwoPurgesLeavesTheSecondForTheNextRun() {
        fun build(count: Int): MemoryFileSystem {
            val fs = MemoryFileSystem()
            TestVaultsV2.create(fs).use { v ->
                val ids = (1..count).map { add(v, it).id }
                v.moveToRecentlyDeleted(ids, now - thirtyDays - 1)
            }
            return fs
        }

        fun purge(fs: VaultFileSystem) = TestVaultsV2.open(fs).use { it.purgeExpired(now) }

        val one = CrashingFileSystem(build(1).copy())
        assertEquals(1, purge(one))
        val stepsForOne = one.steps

        val disk = build(2)
        assertFailsWith<SimulatedCrash> { purge(CrashingFileSystem(disk, stepsForOne + 1)) }
        TestVaultsV2.open(disk).use { v ->
            assertEquals(1, v.recentlyDeleted.size, "the first is gone, the second is still there")
            assertEquals(1, v.purgeExpired(now))
            assertEquals(0, v.manifest.items.size)
        }
    }
}
