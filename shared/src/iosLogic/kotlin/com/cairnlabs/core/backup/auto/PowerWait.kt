package com.cairnlabs.core.backup.auto

/**
 * What waits for the battery on iPhone (Owner 2026-12-24, both phones): at 20% or less and not charging, or in Low Power
 * Mode, the backups and syncs the app starts by itself wait; one the owner starts still runs. Each waiting one is kept
 * under its own name (the folder's run, Drive's run, the open vault's sync), the latest ask kept, and all of them run once
 * the phone says the battery is fine again. iOS's notifications are watched only while something waits.
 *
 * **Main thread only**, as UIKit's battery readings.
 *
 * @param low reads the battery now.
 * @param watch starts (true) or stops (false) iOS's battery and power notifications, which call [changed].
 */
class PowerWait(private val low: () -> Boolean, private val watch: (Boolean) -> Unit) {
    private val waiting = LinkedHashMap<String, () -> Unit>()
    private var watching = false

    /** Something waits. */
    val isWaiting: Boolean get() = waiting.isNotEmpty()

    /** The battery is low now. A reading that fails counts as not low, so nothing waits for good on it. */
    fun isLow(): Boolean = runCatching(low).getOrDefault(false)

    /** [then] runs once the battery is fine again; it replaces what waited under [name]. */
    fun until(name: String, then: () -> Unit) {
        waiting[name] = then
        setWatching(true)
    }

    /** What waited under [name] no longer does (turned off, erased, the vault locked). */
    fun drop(name: String) {
        waiting.remove(name)
        if (waiting.isEmpty()) setWatching(false)
    }

    /** A battery or power notification: if the battery is fine now, everything that waited runs, in the order it came. */
    fun changed() {
        if (waiting.isEmpty() || isLow()) return
        val all = waiting.values.toList()
        waiting.clear()
        setWatching(false)
        for (then in all) runCatching(then)
    }

    private fun setWatching(on: Boolean) {
        if (on == watching) return
        watching = on
        runCatching { watch(on) }
    }
}
