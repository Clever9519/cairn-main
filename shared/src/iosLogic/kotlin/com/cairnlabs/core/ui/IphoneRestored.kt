package com.cairnlabs.core.ui

/**
 * The page after a restore (Owner, 2026-12-30): "Everything's back." is said only where nothing is missing. [whole] picks its sign too.
 */
object IphoneRestored {
    const val NOT_WHOLE = "Not everything came back."

    /** Nothing was left out, and everything in the backup could be read. */
    fun whole(summary: RestoredSummary): Boolean = summary.skipped == 0 && !summary.notAllRead

    fun title(summary: RestoredSummary): String = if (whole(summary)) RESTORED_TITLE else NOT_WHOLE
}
