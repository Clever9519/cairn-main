package com.cairnlabs.core.gallery

/**
 * The rule for an item's note (P16.3; "caption" in the manifest, "note" on
 * screen). A note is plain text of at most [MAX_CHARS] characters. An empty
 * or blank note means no note.
 */
object ItemNotes {
    const val MAX_CHARS = 2_000

    /** [raw] ready to store: line ends as `\n`, no control characters but `\n` and tab, trimmed, cut at [MAX_CHARS] without splitting an emoji. */
    fun clean(raw: String): String {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val kept = buildString(text.length) {
            for (c in text) if (!c.isISOControl() || c == '\n' || c == '\t') append(c)
        }.trim()
        if (kept.length <= MAX_CHARS) return kept
        var end = MAX_CHARS
        if (kept[end - 1].isHighSurrogate()) end--
        return kept.substring(0, end).trim()
    }
}
