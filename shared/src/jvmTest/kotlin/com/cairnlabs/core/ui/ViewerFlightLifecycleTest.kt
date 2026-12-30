package com.cairnlabs.core.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailRequests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P22.4 (plan B4 steps 4, 5 and 10): the flight's life, under a frame clock the test turns by hand. A lock removes
 * the viewer's composition, which cancels the flight's coroutine scope and forgets what it remembered (the
 * thumbnail lease); that is what [lock] does here. No Compose UI test library is in the project (adding one needs
 * Owner's yes), so this drives the flight itself, and `PhotosViewerSourceTest` checks the wiring.
 */
class ViewerFlightLifecycleTest {

    private class Clock : MonotonicFrameClock {
        private val waiting = mutableListOf<(Long) -> Unit>()
        private var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                val waiter: (Long) -> Unit = { t -> cont.resume(onFrame(t)) }
                waiting += waiter
                cont.invokeOnCancellation { waiting.remove(waiter) }
            }

        /** One frame, 16 ms on. */
        fun frame() {
            now += 16_000_000L
            val due = waiting.toList()
            waiting.clear()
            due.forEach { it(now) }
        }

        fun frames(n: Int) = repeat(n) { frame() }
    }

    private class Tiles(var tile: Rect?) : TilePlaces {
        override var hiddenId: ObjectId? = null
        var scrolled = 0
        override fun rectOf(id: ObjectId): Rect? = tile
        override val visibleArea: Rect = Rect(0f, 300f, 1000f, 1900f)
        override suspend fun bringIntoView(id: ObjectId) {
            scrolled++
        }
    }

    private class Lease : ThumbnailLease<String> {
        var closes = 0
        override val value = "thumbnail"
        override fun close() {
            closes++
        }
    }

    private val clock = Clock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
    private var closes = 0

    private fun id(n: Int) = ObjectId.of(ByteArray(16) { n.toByte() })

    private val photo = ItemV2(
        id = id(1), thumbId = id(2), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 2_048, createdAt = 100, addedAt = 200, width = 4000, height = 3000,
        durationMs = 0, albumIds = emptyList(), modifiedOnImport = false, caption = "", favourite = false,
    )

    private fun flight(tiles: Tiles?, openFrom: Rect? = null, instant: Boolean = false) =
        ViewerFlight(scope, tiles, openFrom, instant, Density(2f)) { closes++ }.apply {
            view = Rect(0f, 0f, 1000f, 2000f)
            showing(photo)
        }

    /** What a lock does to the viewer's composition: its scope is cancelled and what it remembered is forgotten. */
    private fun lock(thumbnail: TileThumbnail<String>?) {
        scope.cancel()
        thumbnail?.onForgotten()
    }

    @AfterTest
    fun end() = scope.cancel()

    @Test
    fun itOpensFromTheTileHidesItAndLands() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        assertTrue(f.fliesIn)
        assertEquals(ViewerFlight.Phase.OPENING, f.phase)
        assertEquals(photo.id, tiles.hiddenId, "the tile is not drawn while its photo flies")
        assertEquals(tiles.tile, f.currentRect(), "the first frame is at the tile")
        f.startOpening()
        clock.frames(120)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
        assertEquals(f.fitted(), f.currentRect())
        assertEquals(photo.id, tiles.hiddenId, "still hidden while the viewer shows that photo")
    }

    /** P22.15: the photo waits at its tile until its full picture is decoded, then a few frames for its upload. */
    @Test
    fun itWaitsAtTheTileForItsPictureThenFliesAndTheBarsComeAfterLanding() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        var ready = false
        f.pictureReady = { ready }
        f.startOpening()
        clock.frames(5)
        assertEquals(tiles.tile, f.currentRect(), "still at its tile while the picture decodes")
        ready = true
        clock.frames(1 + UPLOAD_FRAMES)
        assertEquals(tiles.tile, f.currentRect(), "still at its tile while the picture uploads")
        clock.frames(1)
        clock.frames(1)
        assertTrue(f.currentRect() != tiles.tile, "then it flies")
        clock.frames(120)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
        assertTrue(f.idle, "the bars come once it has landed")
    }

    @Test
    fun aSlowPictureIsNotWaitedForLongerThanTheLimit() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        f.pictureReady = { false }
        f.startOpening()
        // 16 ms frames: the limit is passed on the frame at or after OPEN_WAIT_MS.
        clock.frames((OPEN_WAIT_MS / 16).toInt() + 6)
        assertTrue(f.currentRect() != tiles.tile, "it flies with its thumbnail")
        clock.frames(120)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
    }

    @Test
    fun aBackWhileItWaitsAtItsTileClosesItOnce() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        assertFalse(f.idle, "no bars while opening")
        f.pictureReady = { false }
        f.startOpening()
        clock.frames(3)
        f.close()
        clock.frames(120)
        assertEquals(1, closes, "a Back while it waits at its tile closes it once")
    }

    @Test
    fun noTileOpensWithoutAFlight() {
        val f = flight(Tiles(null))
        assertFalse(f.fliesIn)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
    }

    @Test
    fun aCloseFliesToTheTileThenEndsTheViewerOnce() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles)
        f.close()
        assertEquals(ViewerFlight.Phase.CLOSING, f.phase)
        assertEquals(1, tiles.scrolled, "the grid is brought to the tile first")
        assertEquals(0, closes, "the photo stays until it lands")
        clock.frames(200)
        assertEquals(1, closes)
        assertNull(tiles.hiddenId, "the tile shows again in the frame the picture goes")
        f.close()
        f.closeNow()
        assertEquals(1, closes)
    }

    @Test
    fun aSecondBackClosesAtOnce() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.close()
        clock.frames(3)
        f.close()
        assertEquals(1, closes)
        clock.frames(200)
        assertEquals(1, closes)
    }

    @Test
    fun aLockMidFlightLeavesNoViewerAndGivesTheLeaseBack() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val lease = Lease()
        val requests = object : ThumbnailRequests<String> {
            override fun cachedThumbnail(id: ObjectId) = lease
            override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<String>?) -> Unit): () -> Unit = {}
        }
        val f = flight(tiles)
        // The flying picture leases its thumbnail as it is composed.
        val thumbnail = TileThumbnail(photo.id, requests).also { it.onRemembered() }
        f.close()
        clock.frames(5)
        assertEquals(0, closes)
        lock(thumbnail)
        // However the animation ends, `viewing = null` runs, exactly once.
        assertEquals(1, closes)
        assertEquals(1, lease.closes)
        assertNull(tiles.hiddenId)
        clock.frames(50)
        assertEquals(1, closes)
        assertEquals(1, lease.closes)
    }

    @Test
    fun aLockWhileOpeningOrShownStartsNothing() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        f.startOpening()
        clock.frames(3)
        lock(null)
        clock.frames(50)
        // The composition is gone with `viewing`; nothing waits on the flight, and it closes nothing itself.
        assertEquals(0, closes)
        assertEquals(ViewerFlight.Phase.OPENING, f.phase)
    }

    @Test
    fun aTouchWhileClosingCatchesItAndNothingCloses() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.close()
        clock.frames(6)
        f.catch()
        assertEquals(ViewerFlight.Phase.OPENING, f.phase)
        clock.frames(200)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
        assertEquals(0, closes)
        assertEquals(f.fitted(), f.currentRect())
    }

    @Test
    fun withNoTileItShrinksAndFadesThenCloses() {
        val f = flight(Tiles(null))
        val from = f.currentRect()
        f.close()
        clock.frames(200)
        assertEquals(1, closes)
        assertTrue(f.pictureAlpha < 0.01f)
        val end = f.currentRect()
        assertTrue(end.width < from.width * 0.91f && end.width > from.width * 0.89f, "${end.width} of ${from.width}")
    }

    @Test
    fun withAnimationsRemovedOrFromTheCameraItClosesAtOnce() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.animate = false
        f.close()
        assertEquals(1, closes)
        val g = flight(Tiles(Rect(10f, 400f, 330f, 720f)), instant = true)
        g.close()
        assertEquals(2, closes)
    }

    @Test
    fun aSlowShortSwipeGoesBackAndALongOneFliesAway() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        assertTrue(f.swipeStart())
        f.swipeBy(Offset(0f, 100f)) // 50 dp at density 2
        f.swipeEnd(Offset.Zero)
        clock.frames(200)
        assertEquals(0, closes)
        assertEquals(1f, f.pageScale)
        assertEquals(Offset.Zero, f.pageShift)
        assertTrue(f.swipeStart())
        f.swipeBy(Offset(0f, 400f)) // 200 dp
        f.swipeEnd(Offset.Zero)
        assertEquals(ViewerFlight.Phase.CLOSING, f.phase)
        clock.frames(200)
        assertEquals(1, closes)
    }

    @Test
    fun aSwipeReversedUpwardGoesBack() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.swipeStart()
        f.swipeBy(Offset(0f, 700f))
        f.swipeBy(Offset(0f, -50f))
        f.swipeEnd(Offset(0f, -400f)) // -200 dp/s
        clock.frames(200)
        assertEquals(0, closes)
        assertEquals(ViewerFlight.Phase.SHOWN, f.phase)
    }

    @Test
    fun theTickComesOncePerSwipe() {
        val f = flight(Tiles(null))
        var ticks = 0
        f.onTick = { ticks++ }
        f.swipeStart()
        f.swipeBy(Offset(0f, 250f)) // 125 dp
        f.swipeBy(Offset(0f, -100f))
        f.swipeBy(Offset(0f, 100f))
        assertEquals(1, ticks)
        f.swipeCancel()
        assertEquals(0, closes, "a gesture taken away never closes")
    }

    @Test
    fun theBackPreviewCancelledReturnsAndCommittedFliesFromWhereItIs() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.started(com.cairnlabs.core.BackEdge.LEFT)
        f.progress(1f)
        assertTrue(f.pageScale < 0.91f)
        assertTrue(f.pageShift.x > 0f)
        f.cancelled()
        clock.frames(200)
        assertEquals(1f, f.pageScale, 0.001f)
        f.started(com.cairnlabs.core.BackEdge.RIGHT)
        f.progress(0.5f)
        val previewed = f.currentRect()
        f.close()
        assertEquals(previewed, f.currentRect(), "the flight starts where the preview left the photo")
        clock.frames(200)
        assertEquals(1, closes)
    }

    /**
     * P22.R: Back changing hands mid-gesture (an overlay taking it) tells the old preview the gesture went
     * (`AndroidAppHost.setBackHandler`). Until then the flight stays mid-preview: no swipe, no bars.
     */
    @Test
    fun aPreviewLeftMidGestureGivesTheSwipeAndTheBarsBackOnceCancelled() {
        val f = flight(Tiles(Rect(10f, 400f, 330f, 720f)))
        f.started(com.cairnlabs.core.BackEdge.LEFT)
        f.progress(0.6f)
        assertFalse(f.idle)
        assertFalse(f.swipeStart(), "no swipe while a preview holds the page")
        f.cancelled()
        clock.frames(200)
        assertTrue(f.idle, "the bars may show again")
        assertEquals(1f, f.pageScale, 0.001f)
        assertTrue(f.swipeStart(), "the swipe down works again")
        f.swipeCancel()
        assertEquals(0, closes)
    }

    @Test
    fun noSwipeOrPreviewWhileFlying() {
        val tiles = Tiles(Rect(10f, 400f, 330f, 720f))
        val f = flight(tiles, openFrom = tiles.tile)
        f.startOpening()
        assertFalse(f.swipeStart())
        f.started(com.cairnlabs.core.BackEdge.LEFT)
        assertFalse(f.previewing)
    }
}
