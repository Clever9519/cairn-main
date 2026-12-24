package com.cairnlabs.core

/**
 * P36.14 (review): what a vault still had to say when it locked: a note, a recording or a phone-camera shot the lock was
 * too fast for. It is said when that same area opens next, and never in another: the next unlock may be a decoy's, where
 * such a line would point at another vault. In memory only. Main thread.
 */
internal class LateNotices {
    private val held = mutableMapOf<Int, String>()

    /** [text] is from the area [from]. True when it may show now ([open] is that area); otherwise it is held for it. */
    fun showsNow(from: Int, open: Int?, text: String?): Boolean {
        if (open == from) return true
        if (text != null) held[from] = listOfNotNull(held[from], text).distinct().joinToString("\n")
        return false
    }

    /** What [area] has to say as it opens, once. */
    fun take(area: Int): String? = held.remove(area)

    /** The vault was erased: nothing of it is left to say. */
    fun clear() = held.clear()
}
