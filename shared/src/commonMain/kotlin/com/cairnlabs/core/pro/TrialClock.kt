package com.cairnlabs.core.pro

object ProRules {
    /** The Pro trial: 7 days (Owner 2026-12-09; it was 3 days from 2026-12-02). */
    const val TRIAL_MS = 7L * 24 * 60 * 60 * 1000

    const val DAY_MS = 24L * 60 * 60 * 1000
}

/** The phone's three time sources (plan §3.2). Android plugs in its clocks; tests plug in numbers. */
interface ProClock {
    /** The wall clock, which the owner can set. */
    fun wallMs(): Long

    /** Ms since boot, including sleep (`SystemClock.elapsedRealtime`). */
    fun elapsedMs(): Long

    /** The phone's boot count; 0 when it cannot be read. */
    fun bootCount(): Long

    /**
     * The system's network time, or null when it has none. It may also throw (P11.1a: after a restart until the
     * network is back); [TrialClock] reads that as none.
     */
    fun networkMs(): Long?
}

/**
 * The trial's clock (plan §3.2): changing the phone's date does not extend it. Pure: it takes a [ProState] and
 * returns the next one, and writes nothing.
 *
 * Within one boot it counts [ProClock.elapsedMs]; across a restart the wall clock, only forward, and at least the
 * time since boot; and the network time, when there is one, can raise the count. A wrong or jumping clock can end the
 * trial early or late.
 */
class TrialClock(private val clock: ProClock) {

    /** Starts the trial if it has not started; otherwise [state] unchanged (plan §3.3). */
    fun start(state: ProState): ProState {
        if (state.trialStartWall != 0L) return state
        val wall = clock.wallMs().coerceAtLeast(1) // 0 means "not started"
        return state.copy(
            trialStartWall = wall,
            trialUsedMs = 0,
            lastWall = wall,
            lastElapsed = clock.elapsedMs().coerceAtLeast(0),
            lastBoot = boot(),
        )
    }

    /**
     * Like [start], for a restored vault (P28.1): the trial counts from [anchorWall], when the vault was first used,
     * not from the restore. An anchor in the future (a wrong clock) counts as now. Does nothing once a trial started.
     */
    fun startAt(state: ProState, anchorWall: Long): ProState {
        if (state.trialStartWall != 0L) return state
        val now = clock.wallMs().coerceAtLeast(1)
        val anchor = anchorWall.coerceIn(1, now)
        return state.copy(
            trialStartWall = anchor,
            trialUsedMs = (now - anchor).coerceIn(0, ProRules.TRIAL_MS),
            lastWall = now,
            lastElapsed = clock.elapsedMs().coerceAtLeast(0),
            lastBoot = boot(),
        )
    }

    /** Counts the time since the last checkpoint. Nothing happens before the trial starts. */
    fun checkpoint(state: ProState): ProState {
        if (state.trialStartWall == 0L) return state
        val wall = clock.wallMs().coerceAtLeast(0)
        val elapsed = clock.elapsedMs().coerceAtLeast(0)
        val boot = boot()
        val passed = if (boot != 0L && boot == state.lastBoot) {
            elapsed - state.lastElapsed
        } else {
            // All of this boot has passed since the last checkpoint, whatever the date says. It is added only when
            // this surely is a new boot: with an unknown count it would be added again at every checkpoint.
            val restarted = (boot != 0L && state.lastBoot != 0L) || elapsed < state.lastElapsed
            maxOf(wall - state.lastWall, if (restarted) elapsed else 0L)
        }
        var used = state.trialUsedMs + passed.coerceIn(0, Long.MAX_VALUE - state.trialUsedMs)
        val network = runCatching { clock.networkMs() }.getOrNull()
        if (network != null) used = maxOf(used, network - state.trialStartWall)
        return state.copy(
            trialUsedMs = used,
            lastWall = maxOf(state.lastWall, wall),
            lastElapsed = elapsed,
            lastBoot = boot,
        )
    }

    private fun boot(): Long = clock.bootCount().takeIf { it in 1..0xFFFF_FFFFL } ?: 0L

    companion object {
        /** Trial time left; 0 when the trial has not started or is over. */
        fun msLeft(state: ProState): Long =
            if (state.trialStartWall == 0L) 0 else (ProRules.TRIAL_MS - state.trialUsedMs).coerceAtLeast(0)
    }
}
