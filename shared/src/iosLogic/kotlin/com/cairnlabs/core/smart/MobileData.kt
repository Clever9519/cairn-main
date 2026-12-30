package com.cairnlabs.core.smart

/**
 * The owner's yes to a model download over mobile data (Owner, 2026-12-30). A download goes over it only if its question
 * said so and was answered with Download; every other one is refused it by the connection itself (`IosModelHttp`), so one
 * begun on Wi-Fi stops when Wi-Fi goes, and Try Again asks. The yes is for that one start alone: it is gone as soon as the
 * start was asked for, and nothing keeps it. Main thread.
 */
internal class MobileData(
    /** The phone is on mobile data now, or on another phone's hotspot. */
    private val now: () -> Boolean = { false },
) {
    private var yes: Set<SmartFeature> = emptySet()

    fun isOn(): Boolean = now()

    /** For the downloader, as it starts [feature]. */
    fun allows(feature: SmartFeature): Boolean = feature in yes

    /** [start] asks for the downloads of [features]; [said]: their question named mobile data and was answered with yes. */
    fun <T> starting(features: List<SmartFeature>, said: Boolean, start: () -> T): T {
        val before = yes
        yes = if (said) features.toSet() else emptySet()
        try {
            return start()
        } finally {
            yes = before
        }
    }

    /**
     * A button that starts downloads at once, its size on it: on mobile data it asks first. [ask] gets the question and
     * what its yes does.
     */
    fun <Q> pressed(features: List<SmartFeature>, question: () -> Q, ask: (Q, () -> Unit) -> Unit, start: () -> Unit) {
        if (features.isEmpty()) return
        if (isOn()) ask(question()) { starting(features, said = true, start) } else starting(features, said = false, start)
    }
}
