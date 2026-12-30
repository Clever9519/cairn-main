package com.cairnlabs.core.ui

import com.cairnlabs.core.SmartPause

/**
 * What "Keep the screen on" on the Smart features page may hold, from what is really going on (reviews 9.8 and F3, 2026-12-25). Pure, so it is tested
 * without a screen.
 */
internal object ReadNow {
    /**
     * Whether the screen may be kept on and auto-lock off: only while a model of a feature that is on is downloading,
     * or [reading] (the loop's own word, [com.cairnlabs.core.AppHost.smartReading]: a run is asked for, planning or
     * reading), and nothing pauses it. So a download that failed, is missing or never started, results that could not be
     * saved, a model that would not load, and a run with nothing left to try all let go, and the vault locks as usual.
     * Asked again at every change, so it holds again when reading starts again.
     *
     * The counts ([FeatureProgress.progress]) are not asked. They come only after a run is planned, and end before the
     * next one is; letting go in that gap locks the vault at once when its last touch is long ago.
     */
    fun holds(features: List<FeatureProgress>, reading: Boolean, pause: SmartPause?): Boolean =
        pause == null && features.isNotEmpty() && (reading || features.any { it.download?.busy == true })
}
