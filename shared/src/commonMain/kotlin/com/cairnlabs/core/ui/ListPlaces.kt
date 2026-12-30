package com.cairnlabs.core.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState

/**
 * Where each list of the home tabs is scrolled to (P22 B2), kept above the
 * screens so leaving one and coming back finds it where it was. It lives beside
 * `HomeNav` and **a lock drops it** for a new one; it is in memory only, never
 * saved state (it holds item ids).
 */
class ListPlaces {
    val photos = LazyGridState()
    val photosAlbum = ShownScope()
    val audio = LazyListState()
    val files = LazyListState()
    val filesFolder = ShownScope()
    val notes = LazyStaggeredGridState()
    val journal = LazyListState()

    /** P26.3 (#8): the free limit's card was closed with its ✕; it stays away until the vault locks, also after a search or on another tab. */
    val photosCounterClosed = androidx.compose.runtime.mutableStateOf(false)
    val filesCounterClosed = androidx.compose.runtime.mutableStateOf(false)

    /** The Vault tab's scroll (P26.4, M15): Back from Storage, a group page or a sheet finds the tab where it was. */
    val vaultTab = androidx.compose.foundation.ScrollState(0)

    /** The menu's Storage line as it was last worked out: without it the list comes back a line short, and loses its place at the end. */
    var storageLine: String? = null

    /** The photo that was left for Smart search; Back opens it again. */
    var photoLeft: PhotoLeft? = null
}

/** Whether a photo that was left opens again now: on Photos with nothing over it, once its list is there. */
internal fun photoComesBack(onPhotos: Boolean, menu: Boolean, viewing: Boolean, listed: Boolean, locked: Boolean): Boolean =
    onPhotos && !menu && !viewing && listed && !locked

/** [item] on the screen, in the owner's album [album] or in none. */
class PhotoLeft(val item: com.cairnlabs.core.format.ObjectId, val album: com.cairnlabs.core.format.ObjectId?)

/**
 * Which album or folder one list last showed; null is all of them. It outlives
 * the screen, so a change made while the screen was away is seen too.
 */
class ShownScope {
    private var shown: Any? = null

    /** The list now shows [now]; true if its place belongs to something else, so it starts at the top. */
    fun startsAtTop(now: Any?): Boolean {
        val changed = scopeStartsAtTop(shown, now)
        shown = now
        return changed
    }
}

/**
 * P21.18 F11: one list shows everything and each album (or folder), and a lazy
 * list keeps its first visible row in place across the change, which would leave
 * the rows above it off the screen. So a place is kept only for what was shown:
 * another album or folder, or one that is gone, starts at the top.
 */
internal fun scopeStartsAtTop(shown: Any?, now: Any?): Boolean = shown != now
