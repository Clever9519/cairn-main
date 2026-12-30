package com.cairnlabs.core.find

import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.format.v2.ItemV2

/** What an item found by Search is called, and what a typed name makes of it: as on its own tab. */
object IphoneNaming {
    /** A recording without a name of its own goes by its automatic one. */
    fun shown(item: ItemV2, audioLabel: (ItemV2) -> String): String = when (item.mediaType) {
        ItemV2.MEDIA_AUDIO -> audioLabel(item)
        ItemV2.MEDIA_FILE -> displayName(item.originalName)
        else -> item.originalName
    }

    /**
     * The name to save for [typed]; null: nothing changes. Blank gives a recording its automatic name back and leaves a
     * photo without one; a file keeps its name.
     */
    fun renamed(item: ItemV2, typed: String): String? = when {
        item.mediaType == ItemV2.MEDIA_AUDIO -> AudioDays.cleanName(typed)
        typed.isNotBlank() -> displayName(typed)
        item.mediaType == ItemV2.MEDIA_FILE -> null
        else -> ""
    }
}
