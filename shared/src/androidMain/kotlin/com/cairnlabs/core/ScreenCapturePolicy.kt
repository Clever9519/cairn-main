package com.cairnlabs.core

/**
 * Whether the app's windows and previews may be captured (CLAUDE.md rule 4). Secure by default: nothing in `shared`
 * can turn this on. Only the debug build made with `-Pvault.allowScreenshots=true` does, from `App.onCreate`, through
 * [allowCapture] (P13.1); the release build never calls it (its `BuildConfig.ALLOW_SCREENSHOTS` is hard-coded false).
 */
object ScreenCapturePolicy {

    @Volatile
    var allowed: Boolean = false
        private set

    /** Debug screenshot build only. */
    fun allowCapture() {
        allowed = true
    }
}
