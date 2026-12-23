package com.cairnlabs.core.protection

import com.cairnlabs.core.format.v2.ChildArea
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.unlock.UnlockKind

/** The "Decoy vault" row (P15.1), from the open area's index (spec §2). */
enum class DecoyStatus {
    /** This area may set one up: its `free_areas` is not empty. */
    NONE,

    /** This area has its decoy (in use, or being deleted: the delete can be finished). */
    ON,

    /** No free area and no decoy: a decoy's decoy (spec V-3, §2 "says so"). */
    CANT,

    /**
     * Only in the session of a repair that lost the index (§10.4, W-12): any decoy
     * is no longer known, so Settings offers "Find my decoy" (not "Start again": fix round, review I2).
     */
    MAY_BE_LOST,
}

/** The "Duress PIN" row (P15.2), from the open area's index: its decoy's `duress_set`. */
enum class DuressStatus {
    /** No decoy (in use) here: the row says to set one up first, and opens nothing. */
    NEEDS_DECOY,
    OFF,
    ON,
}

/**
 * What Settings' "Protection" section shows (P15.1, plan D1), in **every** area
 * alike: a first vault, a decoy and a parent differ only in what their own index
 * says (THREAT_MODEL T5). Pure; built from the open vault's manifest each time
 * Settings is drawn.
 */
class ProtectionModel(
    val decoy: DecoyStatus,
    val duress: DuressStatus,
    /** The unlock screen's kind, for the duress row's own words; null reads as a PIN. */
    private val kind: UnlockKind? = null,
) {

    /** The duress row's title, and its page's (P21.11: "Duress pattern" on a pattern vault). */
    val duressTitle: String get() = duressWording(DURESS_ROW_TITLE, kind)

    /** The row's first words: "Not set up", "On", … */
    val decoyStatusText: String
        get() = when (decoy) {
            DecoyStatus.NONE -> "Not set up"
            DecoyStatus.ON -> "On"
            DecoyStatus.CANT -> "Can't set up here"
            DecoyStatus.MAY_BE_LOST -> "Find it"
        }

    /** The row's detail line. */
    val decoyDetail: String
        get() = when (decoy) {
            DecoyStatus.NONE, DecoyStatus.ON ->
                "$decoyStatusText. A second pattern or PIN that opens a different vault."
            DecoyStatus.CANT -> "$decoyStatusText. This vault has no room for a decoy of its own."
            DecoyStatus.MAY_BE_LOST ->
                "$decoyStatusText. The repair could not read which decoy this vault had, if it had one."
        }

    /** A tap on the row does something (CANT is only said). */
    val decoyRowOpens: Boolean get() = decoy != DecoyStatus.CANT

    /** The "Duress PIN" row's first words (P15.2). */
    val duressStatusText: String
        get() = when (duress) {
            DuressStatus.NEEDS_DECOY -> "Needs a decoy vault first"
            DuressStatus.OFF -> "Not set up"
            DuressStatus.ON -> "On"
        }

    /** The "Duress PIN" row's detail line, the same words in every area (THREAT_MODEL T5). */
    val duressDetail: String
        get() = if (duress == DuressStatus.NEEDS_DECOY) duressStatusText
        else "$duressStatusText. A pattern or PIN that opens the decoy and silently erases this vault."

    /** A tap on the duress row does something: set up (OFF) or the page with Change and Remove (ON). */
    val duressRowOpens: Boolean get() = duress != DuressStatus.NEEDS_DECOY

    companion object {
        const val SECTION_TITLE = "Protection"
        const val DECOY_ROW_TITLE = "Decoy vault"
        const val DURESS_ROW_TITLE = "Duress PIN"

        /** The Settings switch (P15.5, plan D6; settings flag bit 4), in every area alike. */
        const val SHUFFLE_KEYPAD_TITLE = "Shuffle the PIN keypad"
        const val SHUFFLE_KEYPAD_DETAIL =
            "The digits take new places each time the keypad is shown and after each wrong PIN, so a glance at your thumb tells nothing."

        /** The Settings switch (P15.6, plan D6; settings flag bit 5), in every area alike, off by default. */
        const val PANIC_LOCK_TITLE = "Lock by turning over"
        const val PANIC_LOCK_DETAIL =
            "Laying the phone screen down, or a hard shake, locks the open vault at once. A sound recording is saved first; a video being recorded is lost."

        /** The line under the switch that points at the invisible pattern (a line, not a link: the setting is on the same Vault tab page). */
        const val INVISIBLE_PATTERN_HELP =
            "For a pattern, turn off \"Show pattern lines\" above: the lines are then not drawn."

        /**
         * [childrenMayBeLost]: this session began with a repair whose index was
         * rebuilt ([com.cairnlabs.core.engine.v2.RepairResultV2.rebuiltIndex]); it is
         * kept in memory only, until the vault locks.
         */
        fun of(manifest: ManifestV2, childrenMayBeLost: Boolean = false, kind: UnlockKind? = null): ProtectionModel {
            // A child still "setting up" is undone by the flow that failed, or at the next unlock (§2):
            // it is not a decoy yet, and the setup may be tried again.
            val child = manifest.children.firstOrNull { it.state != ChildArea.STATE_SETTING_UP }
            val decoy = when {
                child != null -> DecoyStatus.ON
                manifest.children.isNotEmpty() || manifest.freeAreas.isNotEmpty() -> DecoyStatus.NONE
                childrenMayBeLost -> DecoyStatus.MAY_BE_LOST
                else -> DecoyStatus.CANT
            }
            val duress = when {
                child == null -> DuressStatus.NEEDS_DECOY
                child.duressSet -> DuressStatus.ON
                else -> DuressStatus.OFF
            }
            return ProtectionModel(decoy, duress, kind)
        }
    }
}
