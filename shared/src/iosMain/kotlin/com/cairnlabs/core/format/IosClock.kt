package com.cairnlabs.core.format

import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np

/** The iPhone's clocks. None of them moves when the date is changed. */
object IosClock {
    /** Milliseconds since the phone started, counting sleep (`mach_continuous_time`). */
    fun sinceBootMs(): Long = (clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.toUInt()) / NANOS_PER_MS).toLong()

    /** Milliseconds the phone has spent asleep since it started, for [com.cairnlabs.core.session.LockManager]. */
    fun asleepMs(): Long {
        val awake = (clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()) / NANOS_PER_MS).toLong()
        return (sinceBootMs() - awake).coerceAtLeast(0)
    }

    private const val NANOS_PER_MS = 1_000_000uL
}

/**
 * [LockoutClock] on iPhone (VAULT_FORMAT §25.4). iOS lets no app read a restart marker, so [bootCount] always answers
 * null, unknown, which V1 §8 allows (`boot_count` is written as 0). A restart shows only as a clock that went backwards,
 * and the wait then starts again in full; a later restart never shortens it, since a clock that began again at 0 needs
 * at least the whole wait to pass its end. `IosRestartLockoutTest` checks these rules with a clock like this one.
 */
class IosLockoutClock : LockoutClock {
    override fun sinceBootMs(): Long = IosClock.sinceBootMs()
    override fun bootCount(): Long? = null
}
