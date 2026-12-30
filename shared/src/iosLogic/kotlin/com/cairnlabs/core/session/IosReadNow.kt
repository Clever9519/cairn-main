package com.cairnlabs.core.session

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.ui.FeatureProgress
import com.cairnlabs.core.ui.IphoneSmartWords
import com.cairnlabs.core.ui.SmartText

/**
 * What the iPhone's Read Now page says, from what is really going on (reviews 9.8 and F3, 2026-12-25). Android's page is
 * now a switch on its Smart search page (2026-12-26), so these rules are the iPhone's own; what may hold the screen on is
 * still the shared [com.cairnlabs.core.ui.ReadNow.holds].
 */
internal object IosReadNow {
    private fun downloading(f: FeatureProgress) = f.download?.ready == false

    /** Some photos are still to be read by a feature that is on, and can be in this unlock: not those that failed or are not here. */
    fun pending(features: List<FeatureProgress>): Boolean =
        features.any { f -> f.progress?.let { it.left > 0 && !it.noModel } == true }

    /**
     * Whether everything is read: every feature that is on has its model and has said how far it is, and every item has
     * results. False while photos could not be read, are not on this phone, or could not be saved.
     */
    fun allRead(features: List<FeatureProgress>): Boolean =
        features.isNotEmpty() && features.all { f -> !downloading(f) && f.progress.let { it != null && it.done >= it.total } }

    /** [f]'s model is here and would not load: its own line says so. */
    fun notStarted(f: FeatureProgress): Boolean = !downloading(f) && f.progress?.noModel == true

    /**
     * The line under the features: all is read, why it waits, why it stopped, or that it is finished although some could
     * not be read. Null while it reads, before the first counts, and while a model is not here (its feature's row says that).
     */
    fun line(features: List<FeatureProgress>, reading: Boolean, pause: SmartPause?): String? = when {
        allRead(features) -> IphoneSmartWords.READ_DONE
        pause != null -> IphoneSmartWords.pauseLine(pause)
        reading -> null
        features.any { it.progress?.notSaved == true } -> SmartText.NOT_SAVED
        features.isNotEmpty() && features.all { f -> !downloading(f) && f.progress.let { it != null && (it.noModel || it.left == 0) } } ->
            IphoneSmartWords.READ_ENDED
        else -> null
    }
}
