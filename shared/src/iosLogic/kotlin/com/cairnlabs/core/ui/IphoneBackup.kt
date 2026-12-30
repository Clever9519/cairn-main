package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.FOLDER_AFTER_JOIN
import com.cairnlabs.core.backup.set.Problem

/*
 * P33.22 item 13: the top of the iPhone's Backup page and the Vault tab's card, from the shared ring ([backupRing]).
 * Both are made from one [IphoneBackupTop], so they can never say two things. On iPhone the only place is a folder: the
 * lines that name Google Drive or a row this page has not got are the iPhone's own. Read from the open area alone, so a
 * decoy, whose model is always "off", says what any vault with backup off says (THREAT_MODEL T5).
 */

/**
 * The page's one-off line as the iPhone says it, for the open vault alone (Owner 2026-12-29). A folder that was refused never says why, and "automatic backup is still
 * off" is said only when it is: a refused folder changes nothing, so [state] is still what was on before.
 *
 * Still today's words, until Owner has chosen others:
 * - where only Google Drive is on, which is no "off". [FOLDER_AFTER_JOIN] stays for good where the vault is surely the main one, since another folder never helps there;
 * - where the folder that is on can't be reached, is full or failed the last time: that nothing goes there now is what the page already says.
 */
fun iphoneBackupMessage(message: String, state: AutoBackupState, surelyMain: Boolean): String {
    if (message != AutoBackupModel.REFUSED_FOLDER && message != FOLDER_AFTER_JOIN) return message
    val folder = state.folder
    return when {
        folder != null && folder.lastProblem == null -> VaultWords.FOLDER_REFUSED_ON
        !state.canBackUp -> VaultWords.FOLDER_REFUSED_OFF
        message == FOLDER_AFTER_JOIN && surelyMain && folder == null -> message
        else -> VaultWords.backupMessage(AutoBackupModel.REFUSED_FOLDER)
    }
}

/** What a button of the page's top or of the card does. */
enum class IphoneBackupStep {
    /** No button. */
    NOTHING,

    /** Opens the recovery words page. */
    WORDS,

    /** Opens the Backup page (the card only). */
    PAGE,

    /** Asks for a folder in Files. */
    CHOOSE_FOLDER,

    /** Starts a backup. */
    BACK_UP,
}

/**
 * @property part how much of the ring is drawn, 0 to 1: 1 only when [whole], at most [RUNNING_MOST] while [running].
 * @property whole "Backed up": the words are saved, the folder is on and has everything.
 * @property problem the last backup went wrong.
 * @property mainStep what [mainButton] does; [mainReady] false: it is grey.
 * @property secondButton opens the recovery words page too; null when there is none.
 * @property switchesGrey the folder switch and How Often cannot be used now.
 */
class IphoneBackupTop internal constructor(
    val title: String,
    val line: String,
    val part: Float,
    val whole: Boolean,
    val running: Boolean,
    val problem: Boolean,
    val cat: CatMood,
    val mainButton: String?,
    val mainStep: IphoneBackupStep,
    val mainReady: Boolean,
    val secondButton: String?,
    val switchesGrey: Boolean,
    internal val kind: RingKind,
    /** Only the owner can put it right, on the page: the ring's own answer. */
    internal val ownerFixes: Boolean = false,
    /** The folder can't be reached: it has to be chosen again. */
    internal val folderGone: Boolean = false,
) {
    internal companion object {
        /** The vault locked: nothing is said. */
        val GONE = IphoneBackupTop("", "", 0f, false, false, false, CatMood.CAREFUL, null, IphoneBackupStep.NOTHING, false, null, true, RingKind.UNKNOWN)
    }
}

/** The Vault tab's card: [title], [line] and [cat] are the ring's own. */
class IphoneBackupCard internal constructor(
    val title: String,
    val line: String,
    val cat: CatMood,
    val whole: Boolean,
    val warns: Boolean,
    val button: String?,
    val step: IphoneBackupStep,
)

internal object IphoneBackupText {
    const val TURN_ON_FOLDER = "Turn on a folder, so losing this iPhone doesn't mean losing what's in here."
    const val FIRST_BY_HAND = "Tap Back Up Now to make the first one."
    const val FIRST_BY_ITSELF = "The first one starts by itself. Back Up Now starts it sooner."
    const val FIRST_COPY = "The folder has no copy yet."
    const val CHOOSE_AGAIN = "Nothing new is backed up until you choose it again."
    const val TAP_TRY_AGAIN = "Nothing new is backed up until you tap Try Again."
}

/** A folder is this app's only place: whatever else the shared state could hold is not shown and does not count. */
internal fun iphoneBackupView(view: BackupPageView): BackupPageView =
    view.copy(state = view.state.copy(drive = null), driveCopying = null, driveRequested = null, sync = null)

/**
 * @param ready the page may be used: the area's standing is known and nothing is being set up.
 * @param backingUp a run "Back Up Now" started has not ended.
 * @param firstJustFinished this visit saw the vault before its first backup ([beforeFirstBackup]).
 * @param lastFile when a backup was last saved by hand from this vault, or the backup it was restored from; 0: never.
 */
internal fun iphoneBackupTop(
    view: BackupPageView,
    ready: Boolean,
    backingUp: Boolean = false,
    firstJustFinished: Boolean = false,
    lastFile: Long = 0,
): IphoneBackupTop {
    val here = iphoneBackupView(view)
    val folder = here.state.folder
    val ring = backupRing(here)
    val byHand = if (lastFile > 0L) "${BackupReminder.lastBackupText(lastFile, here.now)}. " else ""
    val byItself = here.state.interval != BackupInterval.NEVER
    val title = when {
        // A file saved by hand is a backup: "No backup yet" would be wrong.
        ring.kind == RingKind.NEVER && lastFile > 0L -> NOT_EVERYTHING
        else -> ring.title
    }
    val line = when (ring.kind) {
        RingKind.OFF -> byHand + IphoneBackupText.TURN_ON_FOLDER
        RingKind.NEVER -> when {
            lastFile > 0L -> byHand + IphoneBackupText.FIRST_COPY
            byItself -> IphoneBackupText.FIRST_BY_ITSELF
            else -> IphoneBackupText.FIRST_BY_HAND
        }
        RingKind.PROBLEM -> when (folder?.lastProblem) {
            Problem.UNREACHABLE -> IphoneBackupText.CHOOSE_AGAIN
            Problem.FULL -> ring.line
            else -> if (byItself) ring.line else IphoneBackupText.TAP_TRY_AGAIN
        }
        else -> ring.line
    }
    val gone = ring.kind == RingKind.PROBLEM && folder?.lastProblem == Problem.UNREACHABLE
    val (button, step) = when {
        !here.wordsSaved -> iphoneCase(RecoveryWordsText.NEEDED_WRITE) to IphoneBackupStep.WORDS
        !here.known -> null to IphoneBackupStep.NOTHING
        folder == null -> VaultWords.TURN_ON to IphoneBackupStep.CHOOSE_FOLDER
        backingUp -> iphoneCase(BACKING_UP) to IphoneBackupStep.BACK_UP
        gone -> VaultWords.CHOOSE_FOLDER_AGAIN to IphoneBackupStep.CHOOSE_FOLDER
        ring.kind == RingKind.PROBLEM -> VaultWords.TRY_AGAIN to IphoneBackupStep.BACK_UP
        else -> VaultWords.BACK_UP_NOW to IphoneBackupStep.BACK_UP
    }
    val whole = ring.kind == RingKind.SAFE
    return IphoneBackupTop(
        title = title,
        line = line,
        part = ring.part,
        whole = whole,
        running = ring.kind == RingKind.RUNNING,
        problem = ring.kind == RingKind.PROBLEM,
        cat = if (!whole) CatMood.CAREFUL else if (firstJustFinished) CatMood.SAVED else CatMood.ON_GUARD,
        mainButton = button,
        mainStep = step,
        mainReady = step == IphoneBackupStep.WORDS || (ready && !backingUp),
        secondButton = if (here.wordsSaved) null else VaultWords.SAVE_FILE,
        // P19.5: the folder can be turned off at any time, but on only once the words are saved.
        switchesGrey = !ready || !(here.wordsSaved || folder != null),
        kind = ring.kind,
        ownerFixes = ring.ownerFixes,
        folderGone = gone,
    )
}

/** The card's one button leads to the same step; what cannot be done from the card opens the page. */
internal fun iphoneBackupCard(top: IphoneBackupTop): IphoneBackupCard {
    // As Android's menu (Owner 2026-12-29): what only the owner can put right opens the page, "Open"; but a folder that can't be
    // reached says what to do there.
    val (button, step) = if (top.problem && top.ownerFixes) {
        (if (top.folderGone) VaultWords.CHOOSE_FOLDER_AGAIN else iphoneCase(OPEN_BACKUP)) to IphoneBackupStep.PAGE
    } else when (top.mainStep) {
        IphoneBackupStep.WORDS -> iphoneCase(SAVE_RECOVERY_WORDS) to IphoneBackupStep.WORDS
        IphoneBackupStep.CHOOSE_FOLDER -> (if (top.problem) top.mainButton else iphoneCase(SET_UP_BACKUPS)) to IphoneBackupStep.PAGE
        IphoneBackupStep.BACK_UP -> if (top.mainReady) top.mainButton to IphoneBackupStep.BACK_UP else null to IphoneBackupStep.NOTHING
        IphoneBackupStep.PAGE, IphoneBackupStep.NOTHING -> null to IphoneBackupStep.NOTHING
    }
    return IphoneBackupCard(
        title = top.title,
        line = top.line,
        cat = top.cat,
        whole = top.whole,
        warns = top.problem || top.kind == RingKind.NO_WORDS,
        button = button,
        step = step,
    )
}

private const val NOT_EVERYTHING = "Not everything is backed up yet"
