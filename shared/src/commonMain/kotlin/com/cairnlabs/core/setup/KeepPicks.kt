package com.cairnlabs.core.setup

import com.cairnlabs.core.files.StarterFolder
import com.cairnlabs.core.files.StarterFolders

/**
 * "What will you keep here?" (P24.2, plan F2 screen 4): the tiles ticked before choosing a PIN, in the page's order.
 *
 * **Memory only.** A pick is not key material, but it says what someone keeps, so it is never written outside the
 * vault: the only trace it leaves is the starter folder a paper kind becomes, inside the new vault's encrypted index.
 * [SetupFlow] holds the picks; a restart of setup and the end of it drop them, and the app's own copy for the Ready
 * screen goes with the first lock.
 */
enum class KeepPick(
    val title: String,
    val detail: String,
    /** The starter folder a paper kind becomes; null for photos and notes, which have their own tabs. */
    val folder: StarterFolder?,
) {
    PHOTOS("Private photos & videos", "Moments for nobody else", null),
    IDS("IDs & cards", "Aadhaar, PAN, passport, licence", StarterFolder.IDS),
    HEALTH("Health records", "Prescriptions, reports, insurance", StarterFolder.HEALTH),
    MONEY("Money & tax", "Bank papers, ITR, policies", StarterFolder.MONEY),
    WORK("Work & study", "Certificates, payslips, offer letters", StarterFolder.WORK),
    NOTES("Notes & voice", "A diary, passwords, voice memos", null),
}

object KeepPicks {
    /** "Private photos & videos" starts ticked (plan F2). */
    val DEFAULT: Set<KeepPick> = setOf(KeepPick.PHOTOS)

    /** The folders the new vault starts with: one for each paper kind picked, in tile order, or the usual pair when none is. */
    fun folders(picks: Set<KeepPick>): List<StarterFolder> =
        KeepPick.entries.filter { it in picks }.mapNotNull { it.folder }.ifEmpty { StarterFolders.DEFAULT }

    /** The pick the Ready screen's first card follows (plan F3.2): the first ticked, in tile order; photos when none is. */
    fun first(picks: Set<KeepPick>): KeepPick = KeepPick.entries.firstOrNull { it in picks } ?: KeepPick.PHOTOS
}
