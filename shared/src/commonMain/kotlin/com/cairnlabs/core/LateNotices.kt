package com.cairnlabs.core

/**
 * P36.14 (review): what a vault still had to say when it locked: a note, a recording or a phone-camera shot the lock was
 * too fast for. It is said when that same area opens next, and never in another: the next unlock may be a decoy's, where
 * such a line would point at another vault. In memory only. Main thread.
 */
internal class LateNotices {
    private val held = mutableMapOf<Int, List<String>>()

    /** The line of lost videos that is up now ([asShown]): the area it is from, and how many it tells of. */
    private var videosUp: Pair<Int, Int>? = null

    /** [text] is from the area [from]. True when it may show now ([open] is that area); otherwise it is held for it. */
    fun showsNow(from: Int, open: Int?, text: String?): Boolean {
        if (open == from) return true
        if (text != null) held[from] = held[from].orEmpty() + text
        return false
    }

    /** What to show for [text], from the area [from], in place of [up]: a second lost video while the line of the first is still up says how many. */
    fun asShown(from: Int, text: String?, up: String?): String? {
        val before = videosUp?.takeIf { (area, n) -> area == from && up == videosLost(VIDEO_NOT_SAVED, n) }?.second ?: 0
        videosUp = if (text == VIDEO_NOT_SAVED) from to before + 1 else null
        return videosUp?.let { (_, n) -> videosLost(VIDEO_NOT_SAVED, n) } ?: text
    }

    /** A lock takes "Everything's back." while it is up: what it warned of was not read, so it waits for the same area. */
    fun holdUnread(restored: com.cairnlabs.core.ui.RestoredSummary?) {
        if (restored?.notAllRead == true) showsNow(restored.area, null, com.cairnlabs.core.ui.RESTORED_NOT_ALL_READ)
    }

    /** A video that failed while the app was away: the vault locks right behind it, and nobody has read the line ([notice]) that was up for a moment. */
    fun lockedOver(notice: String?) {
        videosUp?.let { (from, n) -> if (notice == videosLost(VIDEO_NOT_SAVED, n)) repeat(n) { showsNow(from, null, VIDEO_NOT_SAVED) } }
        videosUp = null
    }

    /** What [area] has to say as it opens, once. */
    fun take(area: Int): String? = held.remove(area)?.let { said ->
        said.distinct().joinToString("\n") { text -> if (text == VIDEO_LOST_BY_LOCK || text == VIDEO_NOT_SAVED) videosLost(text, said.count { it == text }) else text }
    }

    /** The vault was erased: nothing of it is left to say. */
    fun clear() {
        held.clear()
        videosUp = null
    }
}

/** [notice] with the line of a phone that a restore could not remove, while it [stays], beside whatever else is up; without it once it is gone. */
internal fun withOtherPhone(notice: String?, stays: Boolean): String? {
    val rest = notice?.lines()?.filter { it != com.cairnlabs.core.ui.OTHER_PHONE_STAYS }?.joinToString("\n")?.ifEmpty { null }
    return if (stays) listOfNotNull(rest, com.cairnlabs.core.ui.OTHER_PHONE_STAYS).joinToString("\n") else rest
}
