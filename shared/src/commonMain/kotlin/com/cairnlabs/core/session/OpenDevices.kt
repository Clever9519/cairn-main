package com.cairnlabs.core.session

/**
 * The cameras and video players open now (P7.1), so that going to the
 * background, or a lock, can release every one at once: their screens would
 * release them too, but Compose does not redraw while the app is in the
 * background, so a screen ends only on return.
 *
 * A device its own screen has already released is dropped the next time one
 * is tracked (P8.8). Before, each stayed listed, and so in memory with its
 * player or camera objects, until the app was next left: every lens switch
 * and every video played added one. Main thread.
 */
class OpenDevices {

    private class Entry(val release: () -> Unit, val isReleased: () -> Boolean)

    private val entries = ArrayList<Entry>()

    /** P35.23: a camera or player is open. Any thread: as of the last change of the list, or a release since. */
    val anyOpen: Boolean get() = current.any { !it.isReleased() }

    @kotlin.concurrent.Volatile
    private var current: List<Entry> = emptyList()

    /** How many are listed. For tests. */
    val count: Int get() = entries.size

    /** Lists [device] and returns it. [release] must be idempotent. */
    fun <T> track(device: T, release: (T) -> Unit, isReleased: (T) -> Boolean): T {
        entries.removeAll { it.isReleased() }
        entries += Entry({ release(device) }, { isReleased(device) })
        current = entries.toList()
        return device
    }

    /** Releases every device listed and empties the list. One that throws does not stop the rest. */
    fun releaseAll() {
        val all = entries.toList()
        entries.clear()
        current = emptyList()
        for (entry in all) runCatching { entry.release() }
    }
}
