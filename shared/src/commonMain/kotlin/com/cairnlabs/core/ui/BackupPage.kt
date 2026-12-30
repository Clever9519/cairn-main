package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.CloudStanding
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DriveStanding
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.driveCountLine
import com.cairnlabs.core.backup.auto.driveStatusLine
import com.cairnlabs.core.backup.auto.folderStatusLine
import com.cairnlabs.core.backup.auto.lastSuccessLine
import com.cairnlabs.core.backup.auto.mayPass
import com.cairnlabs.core.backup.set.BundleBehind
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.engine.v2.DriveCount
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.sync.Hlc

/*
 * P36.8: what Ember's one Backup page shows, as plain values and plain functions, so that tests can hold them: the
 * ring's state ([backupRing]) and the list of parts ([backupParts]). Both read the same model as before the redesign
 * and nothing else, so a decoy, whose model is always "off" (P35.27), gives what any vault with backup off gives.
 */

/** Everything the page is drawn from. */
internal data class BackupPageView(
    /** False until the area's standing is known ([AutoBackupModel.visible]). */
    val known: Boolean,
    val state: AutoBackupState,
    val now: Long,
    val wordsSaved: Boolean,
    val folderCopying: Pair<Int, Int>? = null,
    val driveCopying: Pair<Int, Int>? = null,
    /** [AutoBackupModel.requestedLine]: what "Back up now" is doing for each place; null when nothing was asked. */
    val folderRequested: String? = null,
    val driveRequested: String? = null,
    /** What changed in this area since a backup, as far as the phone can tell. */
    val changes: BackupChanges = BackupChanges(),
    /** [AutoBackupModel.sealedGeneration]: a place that has not taken this head lacks what changed before the last lock. */
    val sealed: Long = 0,
    val sync: DriveSyncView? = null,
    val message: String? = null,
    val asksNotifications: Boolean = false,
    val waitingForGoogle: Boolean = false,
    val oldBackup: String? = null,
    val batteryLine: Boolean = false,
    /** The rows only some hosts or vaults have. */
    val wordsRow: Boolean = true,
    val qualityRow: Boolean = false,
    val driveListRow: Boolean = false,
    val reminderRow: Boolean = false,
    val reminderFailed: Boolean = false,
    /** P36.18: how much is on Drive, and what is being made ready for it. */
    val driveStanding: DriveStanding = DriveStanding(),
    /** Step 2: what is only in the backup, and when it was last looked at. Null while no screen shows it. */
    val cloud: CloudStanding? = null,
    /** Google Drive backup waits for the answer about a removed phone; null: it does not. */
    val paused: Paused? = null,
)

internal fun backupPageView(
    model: AutoBackupModel,
    now: Long,
    wordsSaved: Boolean,
    changes: BackupChanges = BackupChanges(),
    sync: DriveSyncView? = null,
    notificationAskDone: Boolean = false,
    wordsRow: Boolean = true,
    qualityRow: Boolean = false,
    driveListRow: Boolean = false,
    reminderRow: Boolean = false,
    reminderFailed: Boolean = false,
): BackupPageView = BackupPageView(
    known = model.visible,
    state = model.state,
    now = now,
    wordsSaved = wordsSaved,
    folderCopying = model.copying(DestinationKind.FOLDER),
    driveCopying = model.copying(DestinationKind.DRIVE),
    folderRequested = model.requestedLine(DestinationKind.FOLDER),
    driveRequested = model.requestedLine(DestinationKind.DRIVE),
    changes = changes,
    sealed = model.sealedGeneration,
    sync = sync,
    message = model.message,
    asksNotifications = !notificationAskDone && model.showsNotificationAsk(),
    waitingForGoogle = model.waitingForGoogle,
    oldBackup = model.oldBackupDetail,
    batteryLine = model.showsBatteryLine,
    wordsRow = wordsRow,
    qualityRow = qualityRow,
    driveListRow = driveListRow,
    reminderRow = reminderRow,
    reminderFailed = reminderFailed,
    driveStanding = model.driveStanding,
    cloud = model.cloudStanding(sync),
    paused = pausedOf(model),
)

/**
 * What this area changed, read from its own open index and nowhere else.
 *
 * @property at its newest item, or its newest change that the Drive set does not have yet; 0: none.
 * @property unsealed it has moved past the copy that is sealed for a backup, by any change at all, a sync's own notes
 *   included. A folder gets only what is sealed; so does a Drive set until the vault syncs with it.
 * @property syncs it syncs with a Drive set: for Drive, [at] then knows every change, and a background run that found
 *   nothing it may do without the keys is not a backup that was cut short.
 */
internal data class BackupChanges(val at: Long = 0, val unsealed: Boolean = false, val syncs: Boolean = false)

internal fun backupChanges(vault: UnlockedVaultV2, now: Long): BackupChanges = try {
    val sync = vault.activeSync
    val waiting = sync?.pending?.ops.orEmpty().maxOfOrNull { Hlc.msOf(it.clock) } ?: 0L
    BackupChanges(
        at = maxOf(newestAdded(vault.items.map { it.addedAt }, now), waiting),
        unsealed = BundleBehind.now(),
        syncs = sync != null,
    )
} catch (e: Exception) {
    BackupChanges(unsealed = true) // It locked meanwhile, or cannot be read: never "Backed up" from that.
}

/** None later than [now]: an item dated by a clock that was wrong would look new for ever. */
internal fun newestAdded(addedAt: List<Long>, now: Long): Long = addedAt.filter { it <= now }.maxOrNull() ?: 0L

// ---- The ring ------------------------------------------------------------------------------------------------

internal enum class RingKind { UNKNOWN, OFF, NO_WORDS, DELETING, PAUSED, PROBLEM, RUNNING, WAITING, NEVER, BEHIND, SAFE }

/** The ring: [part] of it is drawn (all of it only when [RingKind.SAFE]), with [title] and [line] under it. */
internal data class BackupRing(
    val kind: RingKind,
    val title: String,
    val line: String,
    val part: Float = 0f,
    /** In the new look's menu, where no row is "below"; null: [line]. */
    val menuLine: String? = null,
    /** A backup that is on and that only the owner can put right: the menu's card has a button for it, and the settings button its dot. */
    val ownerFixes: Boolean = false,
    /** For [RingKind.PAUSED]. */
    val paused: Paused? = null,
)

/**
 * A backup that is on waits for the owner: the dot on the settings button. Never for one that is off (Owner 2026-12-27): the menu's
 * card says that alike in a decoy, which has no dot for a backup, so the dot would tell the two apart.
 */
internal fun backupNeedsOwner(ring: BackupRing?): Boolean = ring?.ownerFixes == true

/** Deletes from another phone wait for the owner (§26.8): the dot too, on the settings button and on the menu's Encrypted backup. */
internal fun deletesWait(sync: DriveSyncView?): Boolean = (sync?.heldDeletes ?: 0) > 0

internal const val BACKUP_OFF = "Backup is off"

/** Owner's sentence (2026-12-22), for a vault whose words are not saved. */
internal const val WORDS_FIRST = "Save your 12 recovery words first. Without them, a backup cannot be opened."

/** A run never draws a whole ring: a whole ring is a finished backup. */
internal const val RUNNING_MOST = 0.96f

/** One place's own state; the ring shows the worst of the two. */
private fun placeRing(
    drive: Boolean,
    copying: Pair<Int, Int>?,
    requested: String?,
    problem: Problem?,
    successAt: Long,
    attemptAt: Long,
    items: Int,
    copyingLine: String,
    behind: Boolean,
    view: BackupPageView,
): BackupRing = when {
    // Nothing goes to Drive or comes from it before the answer, whatever else holds.
    drive && view.paused != null ->
        BackupRing(RingKind.PAUSED, RemovedPhoneWords.title(view.paused), RemovedPhoneWords.NEEDS_ANSWER, menuLine = RemovedPhoneWords.line(view.paused), ownerFixes = true, paused = view.paused)
    drive && copying == null && view.driveStanding.ready != null -> BackupRing(RingKind.RUNNING, "Backing up", copyingLine, shareOf(view.driveStanding.count))
    copying != null -> {
        val part = if (copying.second > 0) copying.first.toFloat() / copying.second else 0f
        BackupRing(RingKind.RUNNING, "Backing up", copyingLine, part.coerceIn(0f, RUNNING_MOST))
    }
    requested != null ->
        if (requested.startsWith("Waiting")) BackupRing(RingKind.WAITING, "Backup is waiting", requested)
        else BackupRing(RingKind.RUNNING, "Backing up", requested)
    // P36.18: one that may pass is the reason under the Drive row; how much is there is worth more here.
    problem != null && !(drive && problem.mayPass && view.driveStanding.count.let { it.onDrive > 0 && it.left > 0 }) -> problemRing(drive, problem)
    // An older app on another phone writes the set: this phone uploads nothing (§26.11).
    drive && view.sync?.oldAppSeen == true ->
        BackupRing(RingKind.WAITING, "Backup is waiting", "Another phone has an older version of Cairn.")
    // P36.18: never "No backup yet" once something is there.
    drive && successAt == 0L && view.driveStanding.count.onDrive > 0 -> BackupRing(
        RingKind.BEHIND, "First backup isn't finished", driveCountLine(view.driveStanding.count, toGo = true, view.driveStanding.lost), shareOf(view.driveStanding.count),
    )
    successAt == 0L -> BackupRing(
        RingKind.NEVER,
        "No backup yet",
        if (view.state.interval == BackupInterval.NEVER) "Tap Back up now to make the first one." else "The first one starts by itself. Back up now starts it sooner.",
    )
    // Tried since and not everything went, something changed since, or the clock was set back: not safe to say safe.
    behind || (attemptAt > successAt && !(drive && view.changes.syncs)) ||
        view.changes.at > successAt || successAt > view.now + CLOCK_SLACK_MS ->
        BackupRing(
            RingKind.BEHIND, "Not everything is backed up yet",
            // P36.18: never "Backed up just now" under it while something is left.
            if (drive && view.driveStanding.count.left > 0) driveCountLine(view.driveStanding.count, toGo = true, view.driveStanding.lost) else lastSuccessLine(successAt, view.now, items),
            if (drive && view.driveStanding.count.left > 0) shareOf(view.driveStanding.count) else 0f,
        )
    else -> BackupRing(RingKind.SAFE, "Backed up", lastSuccessLine(successAt, view.now, items), part = 1f)
}

private fun shareOf(count: DriveCount): Float = if (count.total > 0) (count.onDrive.toFloat() / count.total).coerceIn(0f, RUNNING_MOST) else 0f

private const val CLOCK_SLACK_MS = 60_000L

private fun problemRing(drive: Boolean, problem: Problem): BackupRing {
    val (title, line) = when (problem) {
        Problem.SIGNED_OUT ->
            if (drive) "Sign in to Google again" to "Nothing new is backed up until you do. Tap Back up to Google Drive below."
            else "The last backup didn't finish" to "It will try again."
        Problem.FULL -> (if (drive) "Your Google Drive is full" else "The backup folder is full") to "Nothing new is backed up until there is room."
        Problem.UNREACHABLE ->
            if (drive) "Google Drive can't be reached" to "It will try again."
            else "The backup folder can't be reached" to "Tap Back up to a folder below to choose it again."
        Problem.FAILED -> "The last backup didn't finish" to "It will try again."
    }
    val menuLine = when (problem) {
        Problem.SIGNED_OUT -> "Backup is paused until you do.".takeIf { drive }
        Problem.FULL -> "Free up space to resume backup."
        Problem.UNREACHABLE -> "Choose it again.".takeIf { !drive }
        Problem.FAILED -> null
    }
    return BackupRing(RingKind.PROBLEM, title, line, menuLine = menuLine, ownerFixes = menuLine != null)
}

/** The worst first. A tie goes to Google Drive, or for two finished backups to the older one. */
private val WORST_FIRST = listOf(RingKind.PAUSED, RingKind.PROBLEM, RingKind.RUNNING, RingKind.WAITING, RingKind.NEVER, RingKind.BEHIND, RingKind.SAFE)

/**
 * What the ring says. It says "Backed up", with a whole ring, only when all of this holds: the words are saved,
 * a place is on, and **every** place that is on has finished a backup, has no problem, was not tried again since
 * without finishing, is not waiting or running, and nothing in this vault is known to have changed since. Everything
 * else says what is missing.
 */
internal fun backupRing(view: BackupPageView): BackupRing {
    val folder = view.state.folder
    val drive = view.state.drive
    if (!view.known) return BackupRing(RingKind.UNKNOWN, "Checking your backup…", "")
    if (!view.wordsSaved) return BackupRing(RingKind.NO_WORDS, if (view.state.anyOn) "Save your recovery words" else BACKUP_OFF, WORDS_FIRST, ownerFixes = view.state.anyOn)
    if (!view.state.anyOn) {
        return BackupRing(RingKind.OFF, BACKUP_OFF, "Turn on Google Drive or a folder, so losing this phone doesn't mean losing what's in here.")
    }
    val places = buildList {
        // A copy being deleted is no backup any more; alone, it is what the page is doing.
        if (drive != null && !drive.deleting) {
            add(
                drive.lastSuccessAt to placeRing(
                    true, view.driveCopying, view.driveRequested, drive.lastProblem, drive.lastSuccessAt, drive.lastAttemptAt,
                    drive.itemsThere, driveStatusLine(drive, view.now, view.driveCopying, view.driveStanding),
                    // Before the first sync nothing records which head Drive took: only the very first one is sure.
                    behind = view.driveStanding.count.left > 0 || (!view.changes.syncs && (view.changes.unsealed || view.sealed > 1)), view,
                ),
            )
        }
        if (folder != null) {
            add(
                folder.lastSuccessAt to placeRing(
                    false, view.folderCopying, view.folderRequested, folder.lastProblem, folder.lastSuccessAt, folder.lastAttemptAt,
                    folder.itemsThere, folderStatusLine(folder, view.now, view.folderCopying),
                    behind = view.changes.unsealed || view.sealed > folder.headGenerationThere, view,
                ),
            )
        }
    }
    if (places.isEmpty()) return BackupRing(RingKind.DELETING, "Turning backup off", driveStatusLine(drive!!, view.now, null))
    val worst = places.minOf { WORST_FIRST.indexOf(it.second.kind) }
    val same = places.filter { WORST_FIRST.indexOf(it.second.kind) == worst }
    return if (WORST_FIRST[worst] == RingKind.SAFE || WORST_FIRST[worst] == RingKind.BEHIND) same.minBy { it.first }.second else same.first().second
}

/** Backup is on and none has finished yet: the page that saw this shows the happy cat when the first one does. */
internal fun beforeFirstBackup(view: BackupPageView): Boolean =
    view.known && view.wordsSaved && view.state.anyOn && view.state.lastSuccessAt == 0L

/** The card about the pause, above every other notice of the page ([backupParts]). */
internal fun pauseToShow(view: BackupPageView): Paused? = view.paused?.takeIf { view.state.drive != null }

/** How full Google's storage is ([GoogleStorage]), at the top of "On Google Drive". Not while the backup is paused: nothing of Drive is looked at then. */
internal fun showsGoogleStorage(view: BackupPageView): Boolean = view.paused == null && view.state.drive?.deleting == false

// ---- The parts -----------------------------------------------------------------------------------------------

/** The page's parts, top to bottom. */
internal enum class BackupPart {
    SAVE_WORDS, BACK_UP_NOW, PHOTOS_ON_DRIVE, MESSAGE, NOTIFICATION_ASK, SYNC_NOTICES, GOOGLE_WAIT,
    DRIVE, FOLDER, BATTERY,
    HOW_OFTEN, MOBILE_DATA,
    PHONES, QUALITY, DRIVE_LIST, OLD_BACKUP,
    WORDS, RESTORE, REMINDER, REMINDER_ERROR,
}

/** What the page draws for [view]. The page draws exactly these, so every area in the same state looks the same. */
internal fun backupParts(view: BackupPageView): List<BackupPart> = buildList {
    val drive = view.state.drive
    if (!view.wordsSaved) add(BackupPart.SAVE_WORDS)
    if (view.state.canBackUp) add(BackupPart.BACK_UP_NOW)
    if (drive != null && view.qualityRow) add(BackupPart.PHOTOS_ON_DRIVE)
    if (view.message != null) add(BackupPart.MESSAGE)
    if (view.asksNotifications) add(BackupPart.NOTIFICATION_ASK)
    if (view.sync != null && (view.sync.revoked || view.sync.heldDeletes > 0 || view.sync.oldAppSeen)) add(BackupPart.SYNC_NOTICES)
    if (view.waitingForGoogle) add(BackupPart.GOOGLE_WAIT)
    add(BackupPart.DRIVE)
    add(BackupPart.FOLDER)
    if (view.batteryLine) add(BackupPart.BATTERY)
    if (view.state.anyOn) add(BackupPart.HOW_OFTEN)
    if (drive != null) {
        add(BackupPart.MOBILE_DATA)
        if (view.paused == null && view.sync != null && !view.sync.revoked && view.sync.devices.any { !it.revoked }) add(BackupPart.PHONES)
        if (view.qualityRow) add(BackupPart.QUALITY)
        if (view.driveListRow && !drive.deleting) add(BackupPart.DRIVE_LIST)
    }
    if (view.oldBackup != null) add(BackupPart.OLD_BACKUP)
    if (view.wordsRow) add(BackupPart.WORDS)
    add(BackupPart.RESTORE)
    if (view.reminderRow) add(BackupPart.REMINDER)
    if (view.reminderFailed) add(BackupPart.REMINDER_ERROR)
}
