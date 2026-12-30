package com.cairnlabs.core.storage

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Private gallery 3a: the Similar photos page's state: nothing chosen first, a move with Undo, nothing kept after. */
class SimilarPhotosModelTest {
    private val fs = MemoryFileSystem()
    private val queue = ArrayDeque<() -> Unit>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun drain() { while (true) (queue.removeFirstOrNull() ?: return)() }

    /** A picture of 9 x 8 random blocks; the same seed is the same scene. */
    private fun scene(seed: Int): LumaPicture {
        val side = 72
        val r = Random(seed)
        val cells = IntArray(72) { 40 + r.nextInt(150) }
        return LumaPicture(side, side, ByteArray(side * side) { cells[(it / side) * 8 / side * 9 + (it % side) * 9 / side].toByte() })
    }

    private object NoThumbs : ThumbnailSource<String> {
        var closed = false
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() { closed = true }
    }

    private fun model(v: UnlockedVaultV2, seeds: Map<ObjectId, Int>) = SimilarPhotosModel(
        vault = v,
        luma = { item -> seeds[item.id]?.let(::scene) },
        thumbnails = NoThumbs,
        worker = { queue += it },
        main = { it() },
        now = { 9_000L },
    )

    private fun add(v: UnlockedVaultV2, at: Long): ItemV2 = v.addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at, width = 400, height = 300),
        AppVaults.source(AppVaults.content(50, at.toInt())), null,
    )

    @Test
    fun aRunFindsTheGroupAndChoosesNothing() {
        AppVaults.create(fs).use { v ->
            val a = add(v, 1_000); val b = add(v, 2_000); val c = add(v, 3_000)
            val m = model(v, mapOf(a.id to 1, b.id to 1, c.id to 2))
            m.find()
            assertTrue(m.running)
            drain()
            assertNull(m.progress)
            assertEquals(listOf(listOf(a.id, b.id)), m.groups!!.map { g -> g.map { it.id } })
            assertTrue(m.chosen.isEmpty(), "nothing chosen in advance")
        }
    }

    @Test
    fun movingTheChosenGoesToRecentlyDeletedAndUndoBringsItBack() {
        AppVaults.create(fs).use { v ->
            val a = add(v, 1_000); val b = add(v, 2_000); val c = add(v, 3_000)
            val m = model(v, mapOf(a.id to 1, b.id to 1, c.id to 1))
            m.find(); drain()
            m.toggle(b)
            assertEquals(0, m.wholeGroups)
            m.moveChosen(); drain()
            assertTrue(v.recentlyDeleted.any { it.id == b.id })
            assertEquals(listOf(listOf(a.id, c.id)), m.groups!!.map { g -> g.map { it.id } })
            assertEquals(listOf(b.id), m.moved)
            m.undo(); drain()
            assertTrue(v.items.any { it.id == b.id })
            assertEquals(3, m.groups!!.single().size)
        }
    }

    @Test
    fun choosingAWholeGroupIsSaid() {
        AppVaults.create(fs).use { v ->
            val a = add(v, 1_000); val b = add(v, 2_000)
            val m = model(v, mapOf(a.id to 1, b.id to 1))
            m.find(); drain()
            m.toggle(a); m.toggle(b)
            assertEquals(1, m.wholeGroups)
            assertEquals("This is every photo in 1 group.", SimilarPhotosModel.wholeGroupsNote(1))
        }
    }

    @Test
    fun stoppingOrLeavingKeepsNothing() {
        AppVaults.create(fs).use { v ->
            val a = add(v, 1_000); val b = add(v, 2_000)
            val m = model(v, mapOf(a.id to 1, b.id to 1))
            m.find()
            m.stop()
            drain()
            assertNull(m.groups, "a stopped run shows nothing")
            m.find(); drain()
            m.dispose()
            assertNull(m.groups)
            assertTrue(NoThumbs.closed)
        }
    }

    @Test
    fun photosThatCannotBeReadAreCounted() {
        AppVaults.create(fs).use { v ->
            val a = add(v, 1_000); add(v, 2_000)
            val m = model(v, mapOf(a.id to 1))
            m.find(); drain()
            assertEquals(1, m.unread)
            assertTrue(m.groups!!.isEmpty())
        }
    }
}
