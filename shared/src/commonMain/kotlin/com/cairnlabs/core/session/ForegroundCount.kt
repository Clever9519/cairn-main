package com.cairnlabs.core.session

/**
 * Play Billing's own activities, which it starts in our process under Play's purchase screen (P11.1a found two, both
 * translucent). Counted, they would keep the app "on screen" behind Play's window with no limit, so the lock does not
 * count them: only the [GraceKind.PLAY_PURCHASE] grace covers a purchase. Check the names at every billing update.
 */
val PLAY_PROXY_ACTIVITIES: Set<String> = setOf(
    "com.android.billingclient.api.ProxyBillingActivity",
    "com.android.billingclient.api.ProxyBillingActivityV2",
)

/**
 * When the app is on screen, for the lock (P4.5): the activities started and not stopped, counted. An activity
 * **outside the vault** (P17.2: the locked camera, which shows nothing of the vault and holds no key) is not
 * counted, so with only it on screen the app is in the background and an open vault locks as on leaving the app.
 * A configuration change is never taken for leaving. Main thread.
 */
class ForegroundCount {
    private var started = 0

    /** An activity started. True when the app has just come to the foreground. */
    fun started(outsideTheVault: Boolean): Boolean {
        if (outsideTheVault) return false
        return started++ == 0
    }

    /** An activity stopped. True when the app has just gone to the background. */
    fun stopped(outsideTheVault: Boolean, changingConfigurations: Boolean): Boolean {
        if (outsideTheVault) return false
        started = (started - 1).coerceAtLeast(0)
        return started == 0 && !changingConfigurations
    }
}
