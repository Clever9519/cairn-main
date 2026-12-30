package com.cairnlabs.core.engine

import com.cairnlabs.core.format.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P4.4: the in-memory thumbnail cache, one thread. Races are in ThumbnailCacheConcurrencyTest. */
class ThumbnailCacheTest {

    /** A thumbnail that records how often it was wiped. */
    private class Thumb(size: Int, fill: Int) {
        val bytes = ByteArray(size) { (fill + 1).toByte() }
        var wipes = 0
        val isWiped get() = wipes > 0 && bytes.all { it == 0.toByte() }
    }

    private val made = mutableListOf<Thumb>()

    private fun cache(maxBytes: Long = 30) =
        ThumbnailCache<Thumb>(maxBytes, sizeOf = { it.bytes.size.toLong() }, wipe = { it.bytes.fill(0); it.wipes++ })

    private fun thumb(size: Int = 10) = Thumb(size, made.size).also { made += it }

    private fun id(n: Int) = ObjectId.of(ByteArray(ObjectId.BYTES) { n.toByte() })

    /** Uses [id], loading [value] on a miss, and returns what the block saw. */
    private fun ThumbnailCache<Thumb>.get(id: ObjectId, value: () -> Thumb? = { thumb() }): Thumb? =
        use(id, value) { it }

    private fun assertEveryValueWipedOnce() {
        for ((i, t) in made.withIndex()) assertEquals(1, t.wipes, "value $i wiped ${t.wipes} times")
    }

    @Test
    fun aHitDoesNotLoadAgain() {
        val cache = cache()
        var loads = 0
        val first = cache.get(id(1)) { loads++; thumb() }
        val second = cache.get(id(1)) { loads++; thumb() }
        assertSame(first, second)
        assertEquals(1, loads)
        assertEquals(1, cache.count)
        assertEquals(10, cache.sizeBytes)
        assertFalse(first!!.isWiped)
    }

    @Test
    fun aNullLoadCachesNothing() {
        val cache = cache()
        var ran = false
        assertNull(cache.use(id(1), { null }) { ran = true })
        assertFalse(ran)
        assertEquals(0, cache.count)
    }

    @Test
    fun leastRecentlyUsedIsEvictedAndWiped() {
        val cache = cache(maxBytes = 30)
        val a = cache.get(id(1))!!
        val b = cache.get(id(2))!!
        val c = cache.get(id(3))!!
        cache.get(id(1)) // a is now the most recent
        val d = cache.get(id(4))!!

        assertTrue(b.isWiped, "b was the least recently used")
        for (kept in listOf(a, c, d)) assertFalse(kept.isWiped)
        assertEquals(3, cache.count)
        assertEquals(30, cache.sizeBytes)
    }

    @Test
    fun anEntryBiggerThanTheBudgetIsUsedOnceAndWiped() {
        val cache = cache(maxBytes = 30)
        val small = cache.get(id(1))!!
        var seenIntact = false
        cache.use(id(2), { thumb(size = 31) }) { seenIntact = !it.isWiped }
        assertTrue(seenIntact)
        assertTrue(made.last().isWiped)
        assertEquals(1, cache.count)
        assertFalse(small.isWiped, "a refused entry evicts nothing")
    }

    @Test
    fun removeWipesTheEntry() {
        val cache = cache()
        val a = cache.get(id(1))!!
        val b = cache.get(id(2))!!
        cache.remove(id(1))
        cache.remove(id(9)) // absent: no-op
        assertTrue(a.isWiped)
        assertFalse(b.isWiped)
        assertEquals(1, cache.count)
        assertEquals(10, cache.sizeBytes)
    }

    @Test
    fun clearWipesEverythingAndStaysOpen() {
        val cache = cache()
        cache.get(id(1)); cache.get(id(2))
        cache.clear()
        assertTrue(made.all { it.isWiped })
        assertEquals(0, cache.count)
        assertEquals(0, cache.sizeBytes)
        assertFalse(cache.isClosed)
        assertFalse(cache.get(id(1))!!.isWiped, "usable again after clear")
    }

    @Test
    fun closeWipesEverythingAndRefusesLaterUse() {
        val cache = cache()
        cache.get(id(1)); cache.get(id(2))
        cache.close()
        cache.close() // idempotent
        assertTrue(cache.isClosed)
        assertEquals(0, cache.count)
        assertEquals(0, cache.sizeBytes)
        var loaded = false
        assertFailsWith<IllegalStateException> { cache.use(id(3), { loaded = true; thumb() }) { } }
        assertFalse(loaded, "a closed cache does not even load")
        assertEveryValueWipedOnce()
    }

    @Test
    fun aPinnedEntryIsNotWipedUntilItsBlockEnds() {
        val cache = cache(maxBytes = 20)
        cache.use(id(1), { thumb() }) { a ->
            cache.get(id(2))
            cache.get(id(3)) // pushes a out of the cache while its block runs
            assertEquals(2, cache.count)
            assertEquals(20, cache.sizeBytes, "an evicted pinned entry is no longer counted")
            assertFalse(a.isWiped, "never wiped under its reader")
        }
        assertTrue(made[0].isWiped, "wiped once its block returned")
    }

    @Test
    fun removeDuringItsOwnBlockWipesAfterTheBlock() {
        val cache = cache()
        cache.get(id(1))
        cache.use(id(1), { error("cached") }) { a ->
            cache.remove(id(1))
            assertFalse(a.isWiped)
        }
        assertTrue(made[0].isWiped)
    }

    @Test
    fun aLoadThatRacesARemoveIsShownOnceAndNotCached() {
        val cache = cache()
        var seenIntact = false
        cache.use(id(1), { thumb().also { cache.remove(id(1)) } }) { seenIntact = !it.isWiped }
        assertTrue(seenIntact)
        assertTrue(made[0].isWiped)
        assertEquals(0, cache.count)
    }

    @Test
    fun aLoadThatRacesAClearIsNotCached() {
        val cache = cache()
        cache.get(id(1), { thumb().also { cache.clear() } })
        assertEquals(0, cache.count)
        assertTrue(made[0].isWiped)
    }

    @Test
    fun aDuplicateLoadReplacesAndWipesTheEarlierValue() {
        val cache = cache()
        // While the outer load runs, an inner use of the same id loads and caches it.
        val outer = cache.get(id(1), {
            cache.get(id(1))
            thumb()
        })!!
        assertEquals(1, cache.count)
        assertTrue(made[0].isWiped, "the inner value was replaced")
        assertFalse(outer.isWiped)
        assertSame(outer, cache.get(id(1)))
    }

    @Test
    fun closeDuringALoadWipesTheLoadedValue() {
        val cache = cache()
        assertFailsWith<IllegalStateException> {
            cache.use(id(1), { thumb().also { cache.close() } }) { error("never runs") }
        }
        assertEveryValueWipedOnce()
    }

    @Test
    fun closeFromInsideABlockDoesNotDeadlockAndWipesAfterIt() {
        val cache = cache()
        cache.get(id(2))
        cache.use(id(1), { thumb() }) { a ->
            cache.close()
            assertFalse(a.isWiped, "still in use")
            assertTrue(made[0].isWiped, "an unpinned entry goes at once")
        }
        assertEveryValueWipedOnce()
    }

    @Test
    fun aThrowingBlockLeavesTheEntryCachedAndUnpinned() {
        val cache = cache(maxBytes = 10)
        assertFailsWith<RuntimeException> { cache.use(id(1), { thumb() }) { throw RuntimeException("boom") } }
        assertEquals(1, cache.count)
        assertFalse(made[0].isWiped)
        cache.get(id(2)) // evicts it; unpinned, so wiped now
        assertTrue(made[0].isWiped)
    }

    @Test
    fun aThrowingSizeOfStillWipesTheValue() {
        val wiped = mutableListOf<ByteArray>()
        val cache = ThumbnailCache<ByteArray>(30, sizeOf = { error("bad size") }, wipe = { it.fill(0); wiped += it })
        val value = ByteArray(4) { 5 }
        assertFailsWith<IllegalStateException> { cache.use(id(1), { value }) { } }
        assertEquals(1, wiped.size)
        assertTrue(value.all { it == 0.toByte() })
    }

    @Test
    fun everyValueIsWipedExactlyOnceOverAMixedRun() {
        val cache = cache(maxBytes = 25)
        for (round in 0 until 50) {
            val n = (round * 7) % 6
            when (round % 5) {
                0, 1, 2 -> cache.get(id(n), { thumb(size = 5 + round % 9) })
                3 -> cache.remove(id(n))
                4 -> if (round % 15 == 4) cache.clear() else cache.get(id(n), { thumb(size = 30) })
            }
            assertTrue(cache.sizeBytes <= 25)
        }
        cache.close()
        assertEveryValueWipedOnce()
    }

    @Test
    fun aNegativeBudgetIsRefused() {
        assertFailsWith<IllegalArgumentException> { cache(maxBytes = -1) }
    }

    // ---- Leases (P6.1): a pin held while a grid tile is on screen ----------------

    @Test
    fun aLeaseKeepsItsValueUntilClosedAndTrimmingSkipsIt() {
        val cache = cache(maxBytes = 20)
        val lease = cache.lease(id(1)) { thumb() }!!
        cache.get(id(2))
        cache.get(id(3)) // over budget: the oldest unleased one goes, never the leased one
        assertFalse(lease.value.isWiped)
        assertSame(lease.value, cache.get(id(1)) { error("must be a hit") })
        lease.close()
        lease.close() // idempotent
        assertFalse(made[0].isWiped, "still cached after the lease: closing a lease is not a wipe")
    }

    @Test
    fun closingTheCacheWipesLeasedValuesAtOnceAndOnlyOnce() {
        val cache = cache()
        val lease = cache.lease(id(1)) { thumb() }!!
        cache.close() // the lock: does not wait for the lease
        assertTrue(lease.value.isWiped, "wiped while the lease is still open")
        lease.close()
        assertEveryValueWipedOnce()
    }

    @Test
    fun aRemovedLeasedItemIsWipedWhenItsLeaseCloses() {
        val cache = cache()
        val lease = cache.lease(id(1)) { thumb() }!!
        cache.remove(id(1)) // the item was deleted while on screen
        assertFalse(lease.value.isWiped, "never wiped under a tile that is still drawing it")
        lease.close()
        assertEveryValueWipedOnce()
    }

    @Test
    fun noThumbnailMeansNoLease() {
        assertEquals(null, cache().lease(id(1)) { null })
    }

    @Test
    fun aClosedCacheRefusesLeases() {
        val cache = cache()
        cache.close()
        assertFailsWith<IllegalStateException> { cache.lease(id(1)) { thumb() } }
    }

    @Test
    fun aLeaseAndABlockOnTheSameEntryWipeItOnce() {
        val cache = cache()
        val lease = cache.lease(id(1)) { thumb() }!!
        cache.get(id(1))
        cache.clear() // memory pressure: the leased entry is evicted but kept for its tile
        assertFalse(lease.value.isWiped)
        lease.close()
        assertEveryValueWipedOnce()
    }

    // ---- leaseIfCached (P22 B2) -----------------------------------------------------

    @Test
    fun aCachedValueIsLeasedAtOnceAndAMissIsNullWithoutLoading() {
        val cache = cache()
        assertNull(cache.leaseIfCached(id(1)), "a miss")
        assertEquals(0, cache.count)
        val loaded = cache.get(id(1))
        val lease = cache.leaseIfCached(id(1))!!
        assertSame(loaded, lease.value)
        assertEquals(1, made.size, "nothing else was loaded")
        lease.close()
        cache.close()
        assertEveryValueWipedOnce()
    }

    @Test
    fun aClosedCacheHasNothingCachedAndDoesNotThrow() {
        val cache = cache()
        cache.get(id(1))
        cache.close()
        assertNull(cache.leaseIfCached(id(1)))
        assertEveryValueWipedOnce()
    }

    @Test
    fun closingWipesAValueLeasedFromTheCacheAtOnceAndOnlyOnce() {
        val cache = cache()
        cache.get(id(1))
        val first = cache.leaseIfCached(id(1))!!
        val second = cache.leaseIfCached(id(1))!!
        cache.close() // the lock: does not wait for the leases
        assertTrue(first.value.isWiped)
        first.close()
        second.close()
        second.close()
        assertEveryValueWipedOnce()
    }

    @Test
    fun everyCachedLeaseCountsUntilItIsClosed() {
        val cache = cache(maxBytes = 10)
        cache.get(id(1))
        val first = cache.leaseIfCached(id(1))!!
        val second = cache.leaseIfCached(id(1))!!
        first.close()
        cache.get(id(2)) // over the limit: a leased entry is not trimmed
        assertFalse(second.value.isWiped)
        second.close()
        cache.get(id(3)) // no lease left: the oldest goes
        assertTrue(second.value.isWiped)
        assertNull(cache.leaseIfCached(id(1)))
        cache.close()
        assertEveryValueWipedOnce()
    }
}
