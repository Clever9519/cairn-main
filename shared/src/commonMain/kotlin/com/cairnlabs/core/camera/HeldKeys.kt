package com.cairnlabs.core.camera

/**
 * Tells a key's first press from the repeats the phone sends while it is held
 * (P8.8). Android repeats a held key's "down" about every 50 ms once it has
 * been held for the long-press time, and the volume keys are the camera's
 * shutter: without this, holding one for a second started and stopped several
 * recordings, or fired a burst of photos.
 *
 * A key counts as held from its first down until its up. If the up never
 * arrives (the window lost focus while the key was down), the key is let go
 * once no down has been seen for [staleMs], so one missed event cannot leave
 * the shutter key dead. Main thread.
 *
 * @param staleMs longer than the longest long-press time a phone allows
 *   (1.5 s with Android's accessibility setting), so a held key's first repeat
 *   is never taken for a new press.
 */
class HeldKeys<K>(private val staleMs: Long = 2_000) {

    private val lastDownAt = HashMap<K, Long>()

    /** A down event for [key] at [nowMs] (any monotonic clock). True if it is a new press, false for a repeat. */
    fun down(key: K, nowMs: Long): Boolean {
        val last = lastDownAt.put(key, nowMs)
        return last == null || nowMs - last > staleMs
    }

    /** [key] was released. */
    fun up(key: K) {
        lastDownAt.remove(key)
    }
}
