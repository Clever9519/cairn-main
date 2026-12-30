package com.cairnlabs.core.storage

import com.cairnlabs.core.format.ObjectId

/**
 * "Empty Recently Deleted" from Storage: what the question counted is what goes; what a sync or a timer put there since
 * stays. Main thread.
 */
class IphoneEmptying(private val model: StorageModel) {
    private var asked: List<ObjectId> = emptyList()

    /** How many the question is about to ask about. */
    fun ask(): Int {
        asked = model.inRecentlyDeleted()
        return asked.size
    }

    /** The answer was Empty; does nothing without [ask], and once only for each. */
    fun empty(onDone: () -> Unit = {}) {
        val about = asked
        asked = emptyList()
        if (!model.deleting && about.isNotEmpty()) model.emptyRecentlyDeleted(about, onDone)
    }
}
