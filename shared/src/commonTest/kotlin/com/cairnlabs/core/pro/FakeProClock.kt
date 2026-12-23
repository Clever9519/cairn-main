package com.cairnlabs.core.pro

/** The three time sources as numbers. [pass] moves real time; setting [wall] alone is the owner changing the date. */
internal class FakeProClock(
    var wall: Long = 1_800_000_000_000L,
    var elapsed: Long = 5_000L,
    var boot: Long = 7L,
) : ProClock {
    var network: Long? = null
    var networkThrows = false

    override fun wallMs() = wall
    override fun elapsedMs() = elapsed
    override fun bootCount() = boot
    override fun networkMs(): Long? {
        if (networkThrows) throw IllegalStateException("no network time yet")
        return network
    }

    fun pass(ms: Long) {
        wall += ms
        elapsed += ms
    }

    /** [off] ms pass with the phone off, then [sinceBoot] ms of the new boot. */
    fun restart(off: Long, sinceBoot: Long = 60_000L) {
        wall += off + sinceBoot
        elapsed = sinceBoot
        boot++
    }
}
