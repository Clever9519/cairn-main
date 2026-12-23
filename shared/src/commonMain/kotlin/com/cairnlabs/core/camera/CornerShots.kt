package com.cairnlabs.core.camera

import androidx.compose.runtime.mutableStateListOf
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2

/**
 * What was taken into the open vault since the camera was opened, for its corner (P22.12). A save that finishes after
 * the camera was left for a moment still lands here. Ids only, no pictures. Main thread.
 */
class CornerShots {
    private val taken = mutableStateListOf<ObjectId>()

    val count: Int get() = taken.size

    fun add(item: ItemV2) {
        taken += item.id
    }

    /** The newest one still in the vault ([items]), as it is now, or null. */
    fun newest(items: List<ItemV2>): ItemV2? {
        if (taken.isEmpty()) return null
        val there = items.associateBy { it.id }
        return taken.asReversed().firstNotNullOfOrNull { there[it] }
    }
}
