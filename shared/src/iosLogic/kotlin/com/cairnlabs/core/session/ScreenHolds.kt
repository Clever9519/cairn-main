package com.cairnlabs.core.session

/**
 * Who keeps the iPhone's screen on. A video, the slideshow and a memory's player can each ask, one over another, so one
 * of them ending must not end it for the rest. [changed] after every change. Main thread.
 */
class ScreenHolds(private val changed: () -> Unit) {
    private val held = HashSet<Any>()

    val any: Boolean get() = held.isNotEmpty()

    /** One asker's switch: on and off as often as it likes, only its own hold. */
    fun holder(): (Boolean) -> Unit {
        val own = Any()
        return { on ->
            if (if (on) held.add(own) else held.remove(own)) changed()
        }
    }

    /** A lock: every hold goes. A switch turned off afterwards changes nothing. */
    fun releaseAll() {
        if (held.isEmpty()) return
        held.clear()
        changed()
    }
}
