package com.cairnlabs.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P17.2 (review I2): the locked camera holds at most three decoded previews of a kind, and erases the rest. */
class PreviewBitmapsTest {

    private class Image(val n: Int) {
        var erased = false
    }

    private var decodes = 0
    private val made = mutableListOf<Image>()
    private val cache = PreviewBitmaps<Image>(
        capacity = 3,
        decode = { _, _ -> Image(++decodes).also { made += it } },
        erase = { it.erased = true },
    )
    private val bytes = ByteArray(10)

    @Test
    fun swipingBackAndForthHoldsAtMostThreeAndErasesWhatLeaves() {
        // 20 photos, swiped through three times: each page holds its picture while it shows, and lets go as it leaves.
        repeat(3) {
            var previous: PreviewBitmaps<Image>.Lease? = null
            for (serial in 1..20) {
                val lease = cache.acquire("full-$serial", bytes, 2048)
                assertTrue(cache.held <= 3)
                previous?.close()
                previous = lease
            }
            previous?.close()
        }
        assertEquals(0, cache.held)
        assertEquals(60, decodes)
        assertTrue(made.all { it.erased }, "every picture that left the screen was erased")
    }

    @Test
    fun theCapHoldsEvenWhenNothingLetsGo() {
        val leases = (0 until 10).map { cache.acquire("full-$it", bytes, 2048)!! }
        assertEquals(3, cache.held)
        assertEquals(7, made.count { it.erased }, "the least recently asked for were erased")
        assertTrue(made.takeLast(3).none { it.erased })
        leases.forEach { it.close() }
        assertEquals(0, cache.held)
        assertTrue(made.all { it.erased })
    }

    @Test
    fun oneImageIsSharedAndErasedWhenTheLastLeaseCloses() {
        val a = cache.acquire("thumb-1", bytes, 256)!!
        val b = cache.acquire("thumb-1", bytes, 256)!!
        assertSame(a.image, b.image)
        assertEquals(1, decodes, "decoded once")
        a.close()
        a.close() // twice is once
        assertFalse(b.image.erased, "still shown elsewhere")
        b.close()
        assertTrue(b.image.erased)
        assertEquals(0, cache.held)
    }

    @Test
    fun closeErasesEverythingAndNothingIsDecodedAfter() {
        val lease = cache.acquire("full-1", bytes, 2048)!!
        cache.acquire("thumb-1", bytes, 256)
        cache.close()
        assertTrue(made.all { it.erased })
        assertNull(cache.acquire("full-2", bytes, 2048))
        lease.close()
        assertEquals(0, cache.held)
    }
}
