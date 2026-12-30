package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.cairnlabs.core.VAULT_APP_NAME
import com.cairnlabs.core.protection.Disguise

/**
 * The name and mark that a screen shown *before* an unlock puts at its top: the unlock screen, and the
 * welcome screen that follows an erase (P21 review, question 24). With a disguise on, they wear the
 * disguise's launcher label and icon, never "Cairn" or the cat, so the screen agrees with the
 * home-screen icon that opened it. Nothing is stored: [Disguise] is read from the phone each time.
 */
data class AppLook(val disguise: Disguise, val name: String) {
    /** The cat (and its paws) only when the app wears its own look. */
    val showCat: Boolean get() = disguise == Disguise.DEFAULT

    companion object {
        /** The app's own look: also used where there is no disguise control (tests, previews). */
        val Own = AppLook(Disguise.DEFAULT, VAULT_APP_NAME)

        /** The look for [disguise], named with the phone's [label] for it; the app's own name when not disguised. */
        fun of(disguise: Disguise?, label: String?): AppLook =
            if (disguise == null || disguise == Disguise.DEFAULT) Own
            else AppLook(disguise, label?.takeIf { it.isNotBlank() } ?: disguise.fallbackLabel)
    }
}

/** The disguise's launcher icon in place of the cat; draws nothing for the app's own look (the caller draws the cat). */
@Composable
internal fun DisguisedMark(look: AppLook, size: Dp, modifier: Modifier = Modifier) {
    if (!look.showCat) DisguiseIcon(look.disguise, size, modifier)
}
