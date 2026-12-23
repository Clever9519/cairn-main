package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ThumbnailRequests

/**
 * The thumbnail a tile holds while it is on screen (P6.1 decision 1; P22 B2).
 *
 * One already in memory is leased **as this is made, during composition**, so the
 * tile's first frame has its picture: leased from an effect, it would be drawn
 * one frame late (seen on the PC render). Being a [RememberObserver], it gives
 * the lease back when the tile leaves, and also when its composition is thrown
 * away before it was ever shown. Only a miss goes to the worker, and only once
 * the composition is applied. Remember it; never keep one any other way.
 *
 * [wanted] false (an item with no picture to show) takes nothing. Main thread.
 */
@Stable
internal class TileThumbnail<I>(
    private val id: ObjectId,
    private val thumbnails: ThumbnailRequests<I>,
    private val wanted: Boolean = true,
) : RememberObserver {

    /**
     * The lease to give back. A plain field, because [onAbandoned] runs when the composition that made this was
     * thrown away: the snapshot state below may have gone with it, so releasing never reads or writes it there.
     */
    private var held: ThumbnailLease<I>? = if (wanted) thumbnails.cachedThumbnail(id) else null

    /** [held], as what the tile watches. */
    private var shown by mutableStateOf(held)
    private var released = false
    private var cancel: (() -> Unit)? = null

    val image: I? get() = shown?.value

    /** The load came back with nothing: the item has no picture, or it will not open. */
    var missing by mutableStateOf(false)
        private set

    override fun onRemembered() {
        if (!wanted || released || held != null) return
        cancel = thumbnails.requestThumbnail(id) {
            if (released) {
                it?.close()
            } else {
                held = it
                shown = it
                missing = it == null
            }
        }
    }

    override fun onForgotten() {
        release()
        shown = null
    }

    override fun onAbandoned() = release()

    /** Gives back what is held, once; a second call does nothing. */
    private fun release() {
        released = true
        cancel?.invoke()
        cancel = null
        held?.close()
        held = null
    }
}

/** [TileThumbnail] for item [id] and its thumbnail [thumbId]: a new thumbnail gives a fresh load. */
@Composable
internal fun <I> rememberTileThumbnail(id: ObjectId, thumbId: ObjectId, thumbnails: ThumbnailRequests<I>, wanted: Boolean = true): TileThumbnail<I> =
    // Keyed by [thumbnails] too: a tile never keeps a lease from an earlier screen's model.
    remember(id, thumbId, thumbnails, wanted) { TileThumbnail(id, thumbnails, wanted) }
