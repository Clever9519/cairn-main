package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus

/**
 * An automatic backup that has been failing for at least [TROUBLE_AFTER_MS]
 * (P10.9 decision 8): the card on Photos says so. Holds no key, no account and
 * no folder name, only which kind of destination and why.
 */
data class BackupTrouble(val kind: DestinationKind, val problem: Problem) {

    /** The card's title. Like every backup string, it never says "vault" or the app's name (disguise). */
    val title: String
        get() = when (kind) {
            DestinationKind.DRIVE -> when (problem) {
                Problem.SIGNED_OUT, Problem.FULL -> "Google Drive backup stopped"
                else -> "Google Drive backup isn't finishing"
            }
            DestinationKind.FOLDER -> when (problem) {
                Problem.UNREACHABLE, Problem.FULL -> "Folder backup stopped"
                else -> "Folder backup isn't finishing"
            }
        }

    /** The card's line under the title. */
    val detail: String
        get() = when (kind) {
            DestinationKind.DRIVE -> when (problem) {
                Problem.SIGNED_OUT -> "Sign in to Google again to keep backing up."
                Problem.FULL -> "Your Google Drive is full."
                else -> STILL_TRYING
            }
            DestinationKind.FOLDER -> when (problem) {
                Problem.UNREACHABLE -> "The backup folder can't be reached. Choose it again."
                Problem.FULL -> "The backup folder is full."
                else -> STILL_TRYING
            }
        }

    companion object {
        /** Three days: a backup failing for this long is trouble. */
        const val TROUBLE_AFTER_MS: Long = 3L * 86_400_000L

        private const val STILL_TRYING = "It hasn't finished for 3 days. It keeps trying."
    }
}

/**
 * The destination whose problem began longest ago, if that was at least
 * [BackupTrouble.TROUBLE_AFTER_MS] before [now]; null otherwise (P10.9
 * decision 8). A Drive copy being deleted does not count: the owner asked for
 * it to go. Nor does one that waits for the owner's answer about a removed phone: the card about the pause says so. Nor anything at interval Never: nothing runs by itself, so
 * nothing "keeps trying", and the page shows the last run's problem.
 */
fun autoBackupTrouble(state: AutoBackupState, now: Long): BackupTrouble? {
    if (state.interval == BackupInterval.NEVER) return null
    val candidates = buildList {
        state.folder?.let { f ->
            val p = f.lastProblem
            if (p != null && f.problemSince > 0) add(Triple(DestinationKind.FOLDER, p, f.problemSince))
        }
        state.drive?.let { d ->
            val p = d.lastProblem
            if (p != null && d.problemSince > 0 && !d.deleting && !state.asksAboutPhone) add(Triple(DestinationKind.DRIVE, p, d.problemSince))
        }
    }
    val oldest = candidates.filter { now - it.third >= BackupTrouble.TROUBLE_AFTER_MS }.minByOrNull { it.third } ?: return null
    return BackupTrouble(oldest.first, oldest.second)
}

/**
 * The card's answer for an area (P10.9, Review Focus 6): only the area that
 * owns the backup set sees it, so a decoy never does. [state] is read only
 * for the owner.
 */
fun autoBackupTroubleFor(standing: SetStatus?, state: () -> AutoBackupState, now: Long): BackupTrouble? =
    if (standing != SetStatus.OWNED) null else autoBackupTrouble(state(), now)
