package com.cairnlabs.core.ui

import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GallerySort

/** What chose the grid's list: the album, the filter, the search words and the order. */
internal data class GridChoice(val album: Any?, val filter: GalleryFilter, val search: List<String>, val sort: GallerySort, val kind: com.cairnlabs.core.find.SearchKind = com.cairnlabs.core.find.SearchKind.ALL)

/**
 * P22 B2: whether tiles glide to their new places. They do when the same choice
 * has different items (a delete, an undo, an import). They do not when the
 * choice itself changed: another album, filter, search or order would send
 * photos flying across the grid.
 */
internal fun tilesGlide(before: GridChoice?, now: GridChoice): Boolean = before == null || before == now

/** [tilesGlide], decided once for each new list of items and held until the next. */
internal class TilePlacement {
    private var items: Any? = null
    private var choice: GridChoice? = null
    private var glide = true

    /** [list] is the grid's current list, compared by identity: a new object is a change of items. */
    fun glides(list: Any, now: GridChoice): Boolean {
        if (list !== items) {
            glide = tilesGlide(choice, now)
            items = list
        }
        // Also when the list is the same: the next change of items is compared with what was last chosen.
        choice = now
        return glide
    }
}
