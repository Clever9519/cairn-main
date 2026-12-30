package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId

/**
 * §26.6: a hybrid logical clock, `(ms since the epoch << 16) | counter`.
 * A device's next clock is the larger of (its phone time, counter 0) and
 * (its highest clock seen + 1), so clocks only go up on one device even if
 * the phone's time goes back, and a change made after reading another
 * device's change always carries a larger clock.
 */
object Hlc {
    const val COUNTER_BITS = 16
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun of(ms: Long, counter: Int = 0): Long {
        require(ms >= 0 && counter in 0..0xFFFF) { "clock out of range" }
        return (ms shl COUNTER_BITS) or counter.toLong()
    }

    fun msOf(clock: Long): Long = clock ushr COUNTER_BITS

    /**
     * Below this no phone's time is in a clock: only counters. What is said there loses to every change that anybody made since sync began. For what a phone
     * says of an item that it knows nothing of ([isUnheard]).
     */
    const val UNHEARD_BELOW = 1L shl COUNTER_BITS

    /** The next clock on a device whose highest clock seen is [highest], at phone time [nowMs]. */
    fun next(highest: Long, nowMs: Long): Long = maxOf(of(nowMs), highest + 1)

    /** §26.6: more than 24 hours ahead of the phone's time is damage, and refused. */
    fun isTooFarAhead(clock: Long, nowMs: Long): Boolean = msOf(clock) > nowMs + DAY_MS

    /**
     * Whether (`a`, [aDevice]) wins over (`b`, [bDevice]): the larger clock,
     * then the larger `device_id` bytewise (unsigned). Equal clocks from the
     * same device do not win (nothing changes).
     */
    fun wins(a: Long, aDevice: ObjectId, b: Long, bDevice: ObjectId): Boolean = when {
        a != b -> a > b
        else -> compareIds(aDevice, bDevice) > 0
    }

    fun compareIds(a: ObjectId, b: ObjectId): Int {
        val x = a.toByteArray()
        val y = b.toByteArray()
        for (i in x.indices) {
            val c = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (c != 0) return c
        }
        return 0
    }
}
