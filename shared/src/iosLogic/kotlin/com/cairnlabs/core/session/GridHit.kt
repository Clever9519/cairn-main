package com.cairnlabs.core.session

/*
 * The iPhone grid's drag to select: SwiftUI keeps where each tile's slot last lay, and after another order or a search
 * two slots can cover one point, one of them long gone.
 */
object GridHit {
    /** The first of [hits], the slots under the finger, that is in the grid now ([live]); null if none is. */
    fun liveSlot(hits: List<String>, live: List<String>): String? {
        val here = live.toHashSet()
        return hits.firstOrNull { it in here }
    }
}
