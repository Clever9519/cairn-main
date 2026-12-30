package com.cairnlabs.core.gallery

/**
 * The rule for an item's note (P16.3; "caption" in the manifest, "note" on
 * screen). A note is plain text of at most [MAX_CHARS] characters. An empty
 * or blank note means no note.
 *
 * Two notes joined into one (extra copies moved away, two scans combined) can be longer. Such a note may stay as long as it is, so that nothing of it is
 * lost when it is edited, but not grow ([limitFor]).
 */
object ItemNotes {
    const val MAX_CHARS = 2_000

    /** How long a note that is [now] may become. */
    fun limitFor(now: String): Int = maxOf(MAX_CHARS, now.length)

    /** [raw] ready to store: line ends as `\n`, no control characters but `\n` and tab, trimmed, cut at [limit] without splitting an emoji. */
    fun clean(raw: String, limit: Int = MAX_CHARS): String {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val kept = buildString(text.length) {
            for (c in text) if (!c.isISOControl() || c == '\n' || c == '\t') append(c)
        }.trim()
        if (kept.length <= limit) return kept
        var end = limit
        if (kept[end - 1].isHighSurrogate()) end--
        return kept.substring(0, end).trim()
    }
}
