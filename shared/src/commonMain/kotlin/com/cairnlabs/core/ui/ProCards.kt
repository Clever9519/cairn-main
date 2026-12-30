package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.cairnlabs.core.pro.ProDowngrade

/**
 * P27.7 (S4): the two Pro moments that used to be lines joined into the unlock notice, now cards at the top of Photos,
 * in the slot of the "25 things" card: the trial's last day, and "N Pro features are now off".
 *
 * Memory only. [set] runs at an unlock; ✕ hides a card until the vault locks ([clear]). Nothing is stored for them: the
 * once-only bits are the ones [com.cairnlabs.core.pro.ProState] already holds (`lastDayNoticeSeen`, `turnedOffSeen`), set
 * when the unlock reads them, so a card never comes back at the next unlock.
 *
 * P36.11, the new look: the last day is a page ([TrialPage]) and what ended is one card ([FreePlanCard]) for the trial's
 * end and the features that turned off, in place of the end sheet and the "N Pro features" card. The end is marked as
 * seen (`trialEndSeen`) when it is answered, so until then it comes back at the next unlock, as the sheet did.
 */
class ProCards {
    var lastDay by mutableStateOf(false)
        private set
    private var lastDayHidden by mutableStateOf(false)

    /** The lines of what Pro's end turned off ([ProDowngrade.DECOY_KEPT] among them); empty: nothing to say. */
    var off by mutableStateOf<List<String>>(emptyList())
        private set
    private var offHidden by mutableStateOf(false)

    /** The trial is over and nobody has answered that yet. */
    var ended by mutableStateOf(false)
        private set
    private var freeHidden by mutableStateOf(false)

    val showLastDay: Boolean get() = lastDay && !lastDayHidden
    val showOff: Boolean get() = off.isNotEmpty() && !offHidden

    /** The new look's one card: the trial ended, or Pro did and turned something off. */
    val showFreePlan: Boolean get() = (ended || off.isNotEmpty()) && !freeHidden

    fun set(lastDay: Boolean, off: List<String>, ended: Boolean = false) {
        this.ended = ended
        freeHidden = false
        this.lastDay = lastDay
        this.off = off
        lastDayHidden = false
        offHidden = false
    }

    fun hideLastDay() {
        lastDayHidden = true
    }

    fun hideOff() {
        offHidden = true
    }

    fun hideFreePlan() {
        freeHidden = true
    }

    fun clear() = set(lastDay = false, off = emptyList())
}

/** Set once at the app's root; null (tests, previews): no cards. */
val LocalProCards = staticCompositionLocalOf<ProCards?> { null }

/** No price: only the paywall carries one (P26 D6, rule 3). */
internal const val LAST_DAY_CARD_TEXT = "Your trial ends tomorrow. Keep Pro: one payment, no subscription."

internal fun proOffCardText(features: Int): String =
    if (features == 1) "1 Pro feature is now off" else "$features Pro features are now off"

internal const val SEE_WHAT_CHANGED = "See what changed"
internal const val PRO_CHANGED_TITLE = "What changed"

/** How many features Pro's end turned off: the lines, without the closing "decoy and duress keep working" line. */
internal fun proOffFeatureCount(lines: List<String>): Int = lines.count { it != ProDowngrade.DECOY_KEPT }
