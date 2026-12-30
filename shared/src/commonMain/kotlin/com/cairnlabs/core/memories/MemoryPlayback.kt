package com.cairnlabs.core.memories

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where an open memory's player is: which highlight, and how much of its time has run. Memory only; main thread. */
class MemoryPlayback {
    var index by mutableIntStateOf(0)
        private set

    /** 0 to 1, of the highlight on screen. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** Paused from a screen reader or the button, until it is played again. */
    var paused by mutableStateOf(false)

    /** Time on screen, in ms, with nothing holding it. True when the last highlight's time is over. */
    fun run(ms: Long, count: Int): Boolean {
        if (paused) return false
        progress = (progress + ms.toFloat() / SHOW_MS).coerceAtMost(1f)
        return progress >= 1f && next(count)
    }

    /** True: that was the last one, so the player closes. */
    fun next(count: Int): Boolean {
        if (index + 1 >= count) return true
        index++
        progress = 0f
        return false
    }

    /** The one before; on the first, that one again from its start. */
    fun back() {
        if (index > 0) index--
        progress = 0f
    }

    /** How full highlight [n]'s mark is. */
    fun mark(n: Int): Float = if (n < index) 1f else if (n == index) progress else 0f

    /** Highlights went (another phone deleted them): stay on one that is there. */
    fun keepWithin(count: Int) {
        if (count > 0 && index >= count) {
            index = count - 1
            progress = 0f
        }
    }

    companion object {
        const val SHOW_MS = 4_000L
    }
}
