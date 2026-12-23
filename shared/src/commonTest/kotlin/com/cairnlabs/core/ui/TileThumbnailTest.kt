package com.cairnlabs.core.ui

import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ThumbnailRequests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P22 B2: when a tile takes its thumbnail, asks the worker for it, and gives it back. */
class TileThumbnailTest {

    private val id = ObjectId.of(ByteArray(ObjectId.BYTES) { 1 })

    private class Lease(override val value: String) : ThumbnailLease<String> {
        var closes = 0
        override fun close() {
            closes++
        }
    }

    private class Requests(var cached: Lease? = null) : ThumbnailRequests<String> {
        var asked = 0
        var cancels = 0
        var deliver: ((ThumbnailLease<String>?) -> Unit)? = null
        override fun cachedThumbnail(id: ObjectId) = cached
        override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<String>?) -> Unit): () -> Unit {
            asked++
            deliver = onReady
            return { cancels++ }
        }
    }

    @Test
    fun aCachedPictureIsThereBeforeTheTileIsShownAndNothingIsAsked() {
        val lease = Lease("picture")
        val requests = Requests(lease)
        val tile = TileThumbnail(id, requests)
        assertEquals("picture", tile.image, "in the first composition")
        tile.onRemembered()
        assertEquals(0, requests.asked)
        tile.onForgotten()
        assertEquals(1, lease.closes)
        assertNull(tile.image)
    }

    @Test
    fun aCompositionThrownAwayGivesItsLeaseBack() {
        val lease = Lease("picture")
        val requests = Requests(lease)
        TileThumbnail(id, requests).onAbandoned()
        assertEquals(1, lease.closes)
        assertEquals(0, requests.asked)
    }

    @Test
    fun aMissAsksOnlyOnceTheTileIsShown() {
        val requests = Requests()
        val tile = TileThumbnail(id, requests)
        assertEquals(0, requests.asked, "an abandoned composition must not start a load")
        tile.onRemembered()
        assertEquals(1, requests.asked)
        assertNull(tile.image)
        val lease = Lease("loaded")
        requests.deliver!!(lease)
        assertEquals("loaded", tile.image)
        tile.onForgotten()
        assertEquals(1, requests.cancels)
        assertEquals(1, lease.closes)
    }

    @Test
    fun aLoadWithNothingMarksTheTile() {
        val requests = Requests()
        val tile = TileThumbnail(id, requests)
        tile.onRemembered()
        assertEquals(false, tile.missing)
        requests.deliver!!(null)
        assertTrue(tile.missing)
    }

    @Test
    fun releasingTwiceGivesTheLeaseBackOnce() {
        val lease = Lease("picture")
        val tile = TileThumbnail(id, Requests(lease))
        tile.onRemembered()
        tile.onForgotten()
        tile.onForgotten()
        tile.onAbandoned()
        assertEquals(1, lease.closes)

        val requests = Requests()
        val loading = TileThumbnail(id, requests)
        loading.onRemembered()
        loading.onForgotten()
        loading.onForgotten()
        assertEquals(1, requests.cancels)
    }

    @Test
    fun aLeaseThatArrivesAfterTheReleaseIsClosedAtOnce() {
        val requests = Requests()
        val tile = TileThumbnail(id, requests)
        tile.onRemembered()
        tile.onForgotten()
        val late = Lease("late")
        requests.deliver!!(late)
        assertEquals(1, late.closes)
        assertNull(tile.image)
        assertEquals(false, tile.missing)
    }

    @Test
    fun aReleasedTileAsksForNothingMore() {
        val requests = Requests()
        val tile = TileThumbnail(id, requests)
        tile.onAbandoned()
        tile.onRemembered()
        assertEquals(0, requests.asked)
    }

    @Test
    fun anItemWithNoPictureTakesNothing() {
        val lease = Lease("picture")
        val requests = Requests(lease)
        val tile = TileThumbnail(id, requests, wanted = false)
        tile.onRemembered()
        assertNull(tile.image)
        assertEquals(0, requests.asked)
        tile.onForgotten()
        assertEquals(0, lease.closes)
    }
}
