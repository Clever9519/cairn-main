package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId

/**
 * §26.8: the items of this phone that wait for the owner's answer about another phone's deletes, by what "delete" would do to each here, now. Only what it would do
 * something to: not an item that is gone from this phone meanwhile, nor one that was restored or changed since, so that the delete no longer wins. Nor an entry of the
 * unlock history, which no screen shows. Two that are equal say the same of the same items. Only ids, no key.
 */
data class HeldDeletes(
    /** These go to Recently deleted, as on the other phone. */
    val toRecentlyDeleted: Set<ObjectId> = emptySet(),
    /** These are deleted for good. */
    val forGood: Set<ObjectId> = emptySet(),
    /** These are in Recently deleted here already, and are deleted for good. */
    val outOfRecentlyDeleted: Set<ObjectId> = emptySet(),
) {
    val isEmpty: Boolean get() = toRecentlyDeleted.isEmpty() && forGood.isEmpty() && outOfRecentlyDeleted.isEmpty()
    val counts: HeldCounts get() = HeldCounts(toRecentlyDeleted.size, forGood.size, outOfRecentlyDeleted.size)

    companion object {
        val NONE = HeldDeletes()
    }
}

/** How many items [HeldDeletes] has of each kind, for the card. */
data class HeldCounts(val toRecentlyDeleted: Int = 0, val forGood: Int = 0, val outOfRecentlyDeleted: Int = 0) {
    val all: Int get() = toRecentlyDeleted + forGood + outOfRecentlyDeleted
}
