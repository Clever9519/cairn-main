package com.cairnlabs.core.ui

import com.cairnlabs.core.VAULT_APP_NAME
import com.cairnlabs.core.backup.RestoreError
import com.cairnlabs.core.engine.upgrade.RestoreResultV2
import com.cairnlabs.core.setup.SetupError
import com.cairnlabs.core.unlock.Assessment
import com.cairnlabs.core.unlock.LockoutPolicy
import com.cairnlabs.core.unlock.PatternRules
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.RepairError
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.StrengthWarning
import com.cairnlabs.core.unlock.UnlockKind

/*
 * P33.9: the words of the first-run screens (welcome, setup, unlock, restore, the recovery-words reset), in one place
 * for both apps (Phase 33 plan D13): Android's Compose screens and the iPhone's SwiftUI screens read them here. They
 * were moved out of `SetupScreens.kt`, `UnlockScreens.kt` and `BackupScreens.kt` unchanged, so Android says exactly
 * what it said; only `internal` went, so Swift can read them. Plain Kotlin: no Compose in this file.
 *
 * The iPhone's forms are at the end: Apple's title case for buttons and short titles ([iphoneCase]), and the few
 * sentences that name the iPhone's own parts (the Secure Enclave, Settings › Face ID & Passcode, Airplane Mode).
 */

// ---- Moved from the setup screens ----

/** The proof chip once the new secret is set (P27.8: says which one). */
fun keySetText(kind: UnlockKind): String = if (kind == UnlockKind.PIN) "Your PIN is set" else "Your pattern is set"

/** What "Creating your vault" ticks off (Onboarding v3, P21.33), in order. */
val CREATING_TASKS = listOf("Making your key", "Locking it in your phone's secure chip", "Sealing your vault")

/** A numbered row of How it works, in the website's order. */
class HowStep(val title: String, val line: String)

/** A getter: it names Face ID or Touch ID on iPhone, set at start ([com.cairnlabs.core.unlock.BiometricWords]). */
val HOW_STEPS: List<HowStep> get() = listOf(
    HowStep("Shoot or scan in Cairn.", "Photos, videos and documents, with its own camera."),
    HowStep("Into the vault, not your gallery.", "Encrypted on your phone as it's saved."),
    HowStep("Only you can open it.", "With your PIN, pattern or ${com.cairnlabs.core.unlock.BiometricWords.now.name}. Leave, and it locks."),
)

/** Page 1's badge. Approved for onboarding page 1 and the Vault settings row only (never the store, ads or website). */
const val OFFLINE_BADGE = "Offline Vault"

/** The flows that used to open on the two big kind cards (repair, restore, Change PIN): the PIN pad now, the timings behind an (i). */
fun SecretPurpose.choosesKindHere(): Boolean = this == SecretPurpose.CHANGE || this == SecretPurpose.REPAIR || this == SecretPurpose.RESTORE

/** The decoy's and the duress PIN's "why this kind": the unlock screen shows it first, so watching an unlock gives nothing away. */
fun fixedKindReason(purpose: SecretPurpose, pattern: Boolean): String? {
    val word = if (pattern) "pattern" else "PIN"
    val pad = if (pattern) "pattern pad" else "PIN pad"
    val thing = when (purpose) {
        SecretPurpose.DECOY -> "decoy"
        SecretPurpose.DURESS -> "duress $word"
        else -> return null
    }
    return "The unlock screen shows the $pad first, so the $thing is a $word too. Then nobody watching you unlock sees anything different."
}

/**
 * P24.3: whether the repeat is compared now: only once [typed] reaches the first PIN's length [continuesAt] (or passes
 * it, when two keys land in one frame). A shorter entry is never compared.
 */
fun repeatAutoSubmits(typed: Int, continuesAt: Int?): Boolean = continuesAt != null && typed >= continuesAt

/** P27.1 (S1): which flow a [EnterSecret] pad is in, so each says its own thing (the audit's S1: one text said "the only way in" everywhere). */
enum class SecretPurpose { SETUP, CHANGE, REPAIR, RESTORE, DECOY, DURESS }

/** The small label above the title; none for setup (P24.9). */
fun secretEyebrow(purpose: SecretPurpose, pattern: Boolean): String? = when (purpose) {
    SecretPurpose.SETUP -> null
    SecretPurpose.CHANGE, SecretPurpose.REPAIR -> if (pattern) "NEW PATTERN" else "NEW PIN"
    SecretPurpose.RESTORE -> "THIS PHONE"
    SecretPurpose.DECOY -> "DECOY VAULT"
    SecretPurpose.DURESS -> if (pattern) "DURESS PATTERN" else "DURESS PIN"
}

/** The entry page's title (P27.1 table); the repeat page says the same thing in every flow (S24). */
fun setupEntryTitle(purpose: SecretPurpose, confirming: Boolean, pattern: Boolean): String {
    if (confirming) return "Once more"
    val kind = if (pattern) "pattern" else "PIN"
    return when (purpose) {
        SecretPurpose.SETUP -> "Choose a $kind"
        SecretPurpose.CHANGE, SecretPurpose.REPAIR -> "Choose a new $kind"
        SecretPurpose.RESTORE -> "Choose a $kind for this phone"
        SecretPurpose.DECOY -> "Choose the decoy's $kind"
        SecretPurpose.DURESS -> "Choose the duress $kind"
    }
}

/** The line under the title (P27.1 table). No flow says "the only way in": recovery words can reset it. */
fun setupEntryBody(purpose: SecretPurpose, confirming: Boolean, pattern: Boolean): String {
    if (confirming) return "So a typo can't lock you out."
    val dots = if (pattern) "Connect at least ${PatternRules.MIN_DOTS} dots. " else ""
    val line = when (purpose) {
        SecretPurpose.SETUP ->
            if (pattern) "Pick one you'll remember."
            else "Only you know it. We can't see it. If you forget it, your recovery words (next step) get you back in."
        SecretPurpose.CHANGE -> "Your recovery words can reset it if you forget."
        SecretPurpose.REPAIR -> "Your recovery words can reset it again."
        SecretPurpose.RESTORE -> "Your recovery words can reset it."
        SecretPurpose.DECOY -> "Not your real ${if (pattern) "pattern" else "PIN"}. Anyone who sees it opens only the decoy."
        SecretPurpose.DURESS -> "Typing it erases this vault. Pick one you won't ${if (pattern) "draw" else "type"} by habit."
    }
    return dots + line
}

/** Said (and read out) when setup's repeat of a PIN matched and went on by itself (P24.3). */
const val PIN_MATCHED = "PIN matched"

/** The line under the dots (P21.33), and for a guessable choice, why. */
class EntryHint(val line: String, val tone: Tone, val why: String? = null)

/** The button under a pattern that is easy to guess (P22.13). */
const val USE_ANYWAY = "Use this anyway"

const val EASY_TO_GUESS = "Easy to guess. Someone could try it first."

/**
 * What the entry page says under the dots (P21.33). [drawn] is a pattern's verdict once drawn with warnings; [typed]
 * is the PIN typed so far, judged at each key (lengths and warnings only). Null: nothing to say.
 */
fun entryHint(
    mismatch: Boolean,
    tooShort: Boolean,
    confirming: Boolean,
    pattern: Boolean,
    drawn: Assessment?,
    typed: Assessment?,
): EntryHint? {
    if (mismatch) return EntryHint("That didn't match. Try again.", Tone.ERROR)
    if (tooShort) return EntryHint("Connect at least ${PatternRules.MIN_DOTS} dots.", Tone.ERROR)
    if (confirming) return null
    if (pattern) {
        return if (drawn != null && drawn.warnings.isNotEmpty()) {
            EntryHint(EASY_TO_GUESS, Tone.WARN, warningText(mainWarning(drawn.warnings), UnlockKind.PATTERN))
        } else {
            EntryHint("${PatternRules.ENCOURAGED_DOTS} or more dots is safer.", Tone.NEUTRAL)
        }
    }
    // P32.13: nothing typed yet says the minimum too, in the room kept for the hint, so that room is not an empty gap
    // above the dots and the line does not pop in at the first key.
    val a = typed ?: return EntryHint("At least ${PinRules.MIN_DIGITS} digits.", Tone.NEUTRAL)
    return when {
        a.length < PinRules.MIN_DIGITS -> EntryHint("At least ${PinRules.MIN_DIGITS} digits.", Tone.NEUTRAL)
        // P36.1: length alone is not "easy to guess"; a short PIN with no other weakness is told what is safer.
        (a.warnings - StrengthWarning.SHORT).isNotEmpty() -> EntryHint(EASY_TO_GUESS, Tone.WARN, warningText(mainWarning(a.warnings), UnlockKind.PIN))
        StrengthWarning.SHORT in a.warnings -> EntryHint("${PinRules.ENCOURAGED_DIGITS} or more digits is safer.", Tone.NEUTRAL)
        a.length >= STRONG_DIGITS -> EntryHint("Strong.", Tone.OK)
        else -> EntryHint("Good.", Tone.OK)
    }
}

/** A PIN this long with no warnings is "Strong." (P21.33); shorter ones are "Good.". */
const val STRONG_DIGITS = 10

/** P27.10 (B2): the longest reason the hint can show for [kind], to keep its room. */
fun longestWarningText(kind: UnlockKind): String =
    StrengthWarning.entries.map { warningText(it, kind) }.maxByOrNull { it.length }.orEmpty()

/** The one reason shown: the most telling, "short" last since a longer PIN fixes it. */
fun mainWarning(warnings: Set<StrengthWarning>): StrengthWarning =
    WARNING_ORDER.firstOrNull { it in warnings } ?: warnings.first()

private val WARNING_ORDER = listOf(
    StrengthWarning.COMMON,
    StrengthWarning.ONE_DIGIT,
    StrengthWarning.SEQUENCE,
    StrengthWarning.DATE,
    StrengthWarning.REPEATED_BLOCK,
    StrengthWarning.COMMON_SHAPE,
    StrengthWarning.STRAIGHT_LINES,
    StrengthWarning.SHORT,
)

/** The words' text on setup's spare-key page (Onboarding v3, P21.33). */
object SpareKeyText {
    const val EYEBROW = "Recovery words"
    const val TITLE = "Your 12 recovery words"
    fun body(secretName: String) =
        "If you forget your $secretName or lose this phone, these 12 words bring everything back. Nobody else has them, not even us."
    const val LATER = "Later"

    const val SKIP_TITLE = "Skip saving your recovery words?"
    fun skipBody(secretName: String) =
        "Without them, a forgotten $secretName means everything is gone for good. Nobody can bring it back. " +
            "You can save them later in ${SettingsPlaces.backup}."
    const val SKIP_SHOW = "Show my words"
    const val SKIP_CONFIRM = "Skip for now"

    const val KEEP_TITLE_PAPER = "Keep a copy in the app?"
    const val KEEP_TITLE_FILE = "Saved. Keep a copy in the app too?"
    fun keepBodyPaper(secretName: String) =
        "Now that they're on paper, you can remove your words from this phone, so nobody who learns your $secretName could ever read them here."
    fun keepBodyFile(secretName: String) =
        "Your words are in the file you chose. You can also remove them from this phone, so nobody who learns your $secretName could ever read them here."
    const val REMOVE = "Remove from this phone"
    const val REMOVE_DETAIL = "Most private. Your copy is the only one left, so keep it safe."
    const val KEEP = "Keep them in the app"
    fun keepDetail(secretName: String) = "View them again in ${SettingsPlaces.backup}, after your $secretName."
    fun decoyKeepDetail(secretName: String) = "View them again in the decoy's own ${SettingsPlaces.backup}, after the decoy's $secretName."
    const val CANT_UNDO = "Removing them can't be undone."
}

/**
 * P27.3: the notice for twelve words that are no valid phrase. The checksum cannot say which word is wrong, so the second
 * line points at the order too: the grid numbers down the left column first.
 */
const val INVALID_WORDS_TEXT =
    "These are not valid recovery words. One is probably copied wrong; check your paper.\n" +
        "Check the order too: the left column is 1–6."

/** "Word 3 doesn't match." / "Words 3, 7 don't match." */
fun wrongWordsText(wrong: Set<Int>): String {
    val list = wrong.sorted().map { it + 1 }
    return "${if (list.size == 1) "Word" else "Words"} ${list.joinToString(", ")} " +
        "${if (list.size == 1) "doesn't" else "don't"} match. Check your paper."
}

/** One sentence per warning, shown before "Use anyway". */
fun warningText(warning: StrengthWarning, kind: UnlockKind): String = when (warning) {
    StrengthWarning.SHORT -> if (kind == UnlockKind.PATTERN) {
        "Short patterns are quick to guess. Use ${PatternRules.ENCOURAGED_DOTS} dots or more."
    } else {
        "Use ${PinRules.ENCOURAGED_DIGITS} digits or more. Each extra digit makes guessing ten times slower."
    }
    StrengthWarning.STRAIGHT_LINES -> "One or two straight lines, like an L, is among the first shapes people try."
    StrengthWarning.COMMON_SHAPE -> "This is a letter or outline shape that people try early, in any direction."
    StrengthWarning.ONE_DIGIT -> "One digit repeated is among the first PINs anyone tries."
    StrengthWarning.SEQUENCE -> "Counting up or down is among the first PINs anyone tries."
    StrengthWarning.REPEATED_BLOCK -> "A repeated group of digits is easy to guess."
    StrengthWarning.DATE -> "This looks like a date. Birthdays and anniversaries are tried first."
    StrengthWarning.COMMON -> "This is one of the most often chosen PINs, usually a line or shape on the keypad."
}

// ---- Moved from the unlock screens ----

/** Under the countdown ring. Each wait is longer than the one before, up to an hour ([LockoutPolicy]). */
const val WAIT_TEXT = "You can try again when the timer ends. Each wrong try makes the next wait longer."

/** The unlock screen's one status line, whether it is an alarm, and the erase warning under it (P21.4). */
data class UnlockStatus(val line: String, val alarm: Boolean, val warning: String?)

/**
 * What the unlock screen says. It reads the pad's state and the counter only: the same in every area, so a real, a
 * decoy and a duress unlock look alike (plan rule 5). The erase warning shows from the 15th wrong try while the
 * auto-wipe is on, waiting or not.
 */
fun unlockStatus(
    pattern: Boolean,
    remainingMs: Long,
    checking: Boolean,
    tryAgain: Boolean,
    wrong: Boolean,
    failed: Long,
    wipeArmed: Boolean,
): UnlockStatus {
    val what = if (pattern) "pattern" else "PIN"
    val warning = wipeWarning(failed, wipeArmed)
    return when {
        remainingMs > 0 -> UnlockStatus("Too many wrong tries", alarm = true, warning)
        checking -> UnlockStatus("Checking…", alarm = false, warning)
        tryAgain -> UnlockStatus("The phone's secure hardware is busy. Try again.", alarm = true, warning)
        wrong -> UnlockStatus(wrongText(what, failed), alarm = true, warning)
        else -> UnlockStatus(if (pattern) "Draw your pattern" else "Enter your PIN", alarm = false, warning)
    }
}

/**
 * How much of the wait is left, 1 at its start, for the countdown ring. The whole wait is the one that follows
 * [failed] wrong tries, or the longest when the counter was damaged; a longer remainder (a clock change) shows full.
 */
fun waitFraction(remainingMs: Long, failed: Long, counterDamaged: Boolean): Float {
    if (remainingMs <= 0) return 0f
    val total = if (counterDamaged) LockoutPolicy.LONGEST_MS else LockoutPolicy.delayAfter(failed.coerceAtLeast(0))
    if (total <= 0) return 1f
    return (remainingMs.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * The auto-wipe's warning as it nears (P5.4c), or null. From the 15th failure
 * every wrong guess also starts an hour's wait, so this is shown with the
 * countdown too, not only after a guess.
 */
fun wipeWarning(failed: Long, wipeArmed: Boolean): String? {
    if (!wipeArmed || failed < com.cairnlabs.core.unlock.AutoWipe.WARN_FROM) return null
    val toWipe = com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES - failed
    return when {
        toWipe == 1L -> "One more wrong try erases the vault."
        toWipe > 1 -> "$toWipe more wrong tries erase the vault."
        else -> null
    }
}

fun lockedText(remainingMs: Long, failed: Long, wipeArmed: Boolean): String {
    val wait = "Too many wrong attempts. Try again in ${countdown(remainingMs)}."
    return wipeWarning(failed, wipeArmed)?.let { "$wait $it" } ?: wait
}

fun wrongText(what: String, failed: Long, wipeArmed: Boolean = false): String {
    // Every try left before a wait, the one that starts it included: after the 1st wrong guess, 4 more (the 5th
    // wrong one starts the 30 s). It said one fewer (FEEDBACK 2026-11-25).
    val left = LockoutPolicy.FREE_ATTEMPTS + 1 - failed
    wipeWarning(failed, wipeArmed)?.let { return "Wrong $what. $it" }
    return when {
        left > 1 -> "Wrong $what. $left more tries before a wait."
        left == 1L -> "Wrong $what. 1 more try before a wait."
        else -> "Wrong $what."
    }
}

/** "4:59", "59:30", "1:00:00". */
fun countdown(ms: Long): String {
    val total = (ms + 999) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
}

// ---- Moved from the backup screens ----

/** The restore ring's label: whole percent, and never 100 before the last item. */
fun restorePercent(done: Int, total: Int): String {
    if (total <= 0) return "0%"
    val pct = (done.toLong() * 100 / total).toInt().coerceIn(0, 100)
    return "${if (pct == 100 && done < total) 99 else pct}%"
}

/** Restore's first screen (Onboarding v3's "Welcome back"). A backup opens with the 12 words only (spec §15.2). */
const val RESTORE_START_TEXT =
    "Pick up where you left off. You need your backup and the 12 recovery words of the vault it was made from. " +
        "Then you choose a pattern or PIN for this phone."

const val RESTORE_COPY_OFFER =
    "Where this file is kept, it can only be read from start to finish (some cloud apps work this way), and a restore " +
        "has to move around in it. The vault can copy it onto this phone first, restore from the copy, and delete the " +
        "copy afterwards. The copy is the encrypted backup and nothing else."

fun restoreErrorText(error: RestoreError, neededBytes: Long, availableBytes: Long): String = when (error) {
    RestoreError.NOT_A_BACKUP -> "That file is not a vault backup, or its beginning is damaged. Choose the file whose name ends in .vault."
    RestoreError.NEWER_FORMAT -> "That backup was made by a newer version of $VAULT_APP_NAME. Update the app, then restore it."
    RestoreError.CANNOT_READ -> "That file could not be opened. If it is in a cloud app, download it to this phone first, then choose it again."
    RestoreError.NO_SPACE_FOR_COPY ->
        "There is not enough free space on this phone to copy the backup and restore it. It needs about twice the backup's size."
    RestoreError.COPY_FAILED -> "The backup could not be copied onto this phone. Check the connection it is read over, then choose it again."
    RestoreError.NO_BACKUP_IN_FOLDER -> "No backup was found in this folder."
    RestoreError.INVALID_PHRASE -> INVALID_WORDS_TEXT
    RestoreError.WRONG_PHRASE ->
        "These words do not open this backup. Check each one against your paper, and that they are the words of the vault this backup came from."
    RestoreError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
    RestoreError.NOT_ENOUGH_MEMORY -> "The phone does not have enough free memory right now. Close other apps and try again."
    RestoreError.NO_SPACE ->
        "There is not enough free space to restore this backup: it needs about ${sizeText(neededBytes)} and ${sizeText(availableBytes)} is free. " +
            "Free some space and try again."
    RestoreError.DAMAGED -> "This backup is too damaged to restore from. If you have another copy of it, try that one."
    RestoreError.FAILED -> "Something went wrong. Nothing was written, and trying again is safe."
    RestoreError.NO_BACKUP_ON_DRIVE -> "No backup was found on this Google account."
    RestoreError.DRIVE_UNREACHABLE -> "Google Drive can't be reached. Check the connection and try again."
    RestoreError.DRIVE_SIGN_IN -> "Couldn't connect to your Google account. Try again."
}

/** What is asked before a partial restore (decision 7): what is missing, in plain numbers. */
fun restoreConsentText(unreadableItems: Int, missingThumbnails: Int, fileVerified: Boolean): String = buildString {
    if (!fileVerified) append("The file failed its check: it was cut off, or some of it changed after it was made. ")
    if (unreadableItems > 0) {
        append(if (unreadableItems == 1) "1 photo or video in it cannot be restored. " else "$unreadableItems photos or videos in it cannot be restored. ")
    }
    if (missingThumbnails > 0) {
        append(
            if (missingThumbnails == 1) {
                "1 more would come back without its small preview picture, which the vault makes again. "
            } else {
                "$missingThumbnails more would come back without their small preview pictures, which the vault makes again. "
            },
        )
    }
    if (unreadableItems == 0 && missingThumbnails == 0) append("Everything that can be read from it will be restored. ")
    append("Nothing has been written yet. You can restore the rest now, or cancel and look for a better copy of the backup.")
}

/** What a restore did, said once on the home screen. */
fun restoreNotice(result: RestoreResultV2): String = buildString {
    append("Your vault was restored. The pattern or PIN you just chose opens it on this phone.")
    val skipped = result.skippedItems.size
    if (skipped > 0) {
        append(if (skipped == 1) " 1 item could not be restored and was left out." else " $skipped items could not be restored and were left out.")
    }
    if (result.notAllRead) append(" ").append(RESTORED_NOT_ALL_READ)
}

/**
 * After a restore from Drive that could not read all of another phone's changes: some of its photos may not be here, and it was not cut off, also with
 * "No, use only this phone". On "Everything's back." and in the notice after it.
 */
const val RESTORED_NOT_ALL_READ =
    "Some changes in this backup could not be read, so some photos may be missing here. " +
        "No phone was removed from this backup. If you have another phone with Cairn, don't erase it yet."

/**
 * After "No, use only this phone": the vault is here, and Drive could not be told to stop the other phone. On "Everything's back.", and at a later opening for as
 * long as it is so (approved by Owner 2026-12-28). The app goes on trying by itself.
 */
const val OTHER_PHONE_STAYS =
    "The other phone could not be removed from this backup. You can remove it under Phones using this backup."

const val RESTORED_TITLE = "Everything's back."

/** P27.6 (S2): said under the counts after every restore, so it never reveals whether a decoy or duress PIN existed. */
val RESTORED_NOT_IN_BACKUPS
    get() = "Not in backups: a decoy vault and a duress PIN. Set them up again in ${SettingsPlaces.disguise}."

const val RESTORED_EMPTY = "The vault is empty."

val RESTORED_TURN_ON_FINGERPRINT get() = "Turn on ${com.cairnlabs.core.unlock.BiometricWords.now.name}"

const val RESTORED_SET_UP_BACKUPS = "Set up backups"

val RESTORED_FINGERPRINT get() = "${com.cairnlabs.core.unlock.BiometricWords.now.capital} is off after a restore. Turn it on in ${SettingsPlaces.lock}."

/** The same fact with a button beside it (P27.6). */
val RESTORED_FINGERPRINT_OFF get() = "${com.cairnlabs.core.unlock.BiometricWords.now.capital} is off after a restore."

/** P12.3b K8: the backup's date, said first on "Everything's back." ([date] is the phone's own style). */
fun restoredFrom(date: String): String = "Backup from $date."

/** [restoredBody], without its "Every item was checked." where [RESTORED_NOT_ALL_READ] stands on the same page: not all of them could be. */
fun restoredChecked(skipped: Int, notAllRead: Boolean): String? {
    val body = restoredBody(skipped)
    return if (notAllRead) body.removePrefix(restoredBody(0)).trim().ifEmpty { null } else body
}

fun restoredBody(skipped: Int): String = when (skipped) {
    0 -> "Every item was checked."
    1 -> "Every item was checked. 1 could not be restored and was left out."
    else -> "Every item was checked. $skipped could not be restored and were left out."
}

/** The rows of "Everything's back.": a kind and how many came back. A kind with none is not listed (P27.6, S15). */
fun restoredRows(s: RestoredSummary): List<Pair<String, Int>> = listOf(
    "Photos and videos" to s.photosAndVideos,
    "Files and doc scans" to s.files,
    "Audio" to s.audio,
    "Notes" to s.notes,
).filter { it.second > 0 }

// ---- Text that was inline in the Compose screens (P33.9: named here, the same words) ----

/** Unlock: the problem pages, each with "Use recovery words" (Android: `UnlockScreen`). */
const val KEY_GONE_TITLE = "Use your recovery words"
const val KEY_GONE_BODY =
    "This phone's secure key for the vault is gone, which happens after a factory reset or when " +
        "the phone's secure storage is cleared. Your pattern cannot open the vault any more; your " +
        "recovery words can, and you will choose a new pattern or PIN."
const val DAMAGED_TITLE = "The vault's files are damaged"
const val DAMAGED_BODY =
    "Part of the vault could not be read. Your recovery words can repair it in place, and " +
        "you will choose a new pattern or PIN. This did not count as a wrong attempt."
const val ROLLBACK_TITLE = "The vault's files have changed"
const val ROLLBACK_BODY =
    "They do not match the vault's last saved state, so an older copy may have been put back. " +
        "The vault was not opened. Your recovery words can repair it and keep every photo it finds. " +
        "This did not count as a wrong attempt."
const val USE_RECOVERY_WORDS = "Use recovery words"

/** Unlock: the record of wrong tries could not be read (spec §8). */
const val COUNTER_DAMAGED =
    "The record of wrong attempts was damaged, so the longest wait applies. Your photos are not affected."

/** The recovery-words reset and repair (Android: `RepairScreen`). */
fun repairTitle(reason: RepairReason): String = when (reason) {
    RepairReason.FORGOT -> "Reset with your recovery words"
    RepairReason.KEY_GONE -> "Open with your recovery words"
    RepairReason.DAMAGED, RepairReason.ROLLBACK -> "Repair with your recovery words"
}

const val REPAIR_WRONG_WORDS = "These words do not open this vault. Check each one against your paper."
const val REPAIR_WORDS_BODY =
    "Type the twelve words you wrote down or saved as a file when you set up the vault, in order. Then you " +
        "will choose a new pattern or PIN."

fun repairWorkingTitle(reason: RepairReason): String =
    if (reason == RepairReason.FORGOT) "Re-sealing your key" else "Repairing your vault"

/** Long work: the line under its title. */
const val TAKES_A_FEW_SECONDS = "This takes a few seconds."

fun repairConsentTitle(n: Int): String = if (n == 1) "1 item cannot be opened" else "$n items cannot be opened"

fun repairConsentBody(n: Int): String =
    "The repair can continue without ${if (n == 1) "it" else "them"}. If an older copy of the vault was put " +
        "back, items you deleted since look like this, because deleting destroys their keys. Nothing has " +
        "been changed yet."

fun repairConsentButton(n: Int): String = "Leave ${if (n == 1) "it" else "them"} out and continue"

const val REPAIR_FAILED_TITLE = "The vault was not changed"

fun repairFailedText(error: RepairError?, headerTooDamaged: Boolean): String = when (error) {
    RepairError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
    RepairError.NOT_ENOUGH_MEMORY -> "The phone does not have enough free memory right now. Close other apps and try again."
    RepairError.UNREPAIRABLE -> if (headerTooDamaged) {
        "These words do not open the vault, and the vault's key file is damaged, so either a word " +
            "is wrong or the damage reached the part the words open. If the words are right, only a " +
            "backup can bring the photos back."
    } else {
        "The vault's key file is too damaged to repair. Only a backup can bring the photos back."
    }
    else -> "Something went wrong. Nothing was changed, and trying again is safe."
}

/** Setup (Android: `SetupScreen`). */
const val CREATING_TITLE = "Creating your vault"
const val SETUP_FAILED_TITLE = "The vault was not created"

fun setupFailedText(error: SetupError?): String = when (error) {
    SetupError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
    SetupError.NOT_ENOUGH_MEMORY -> "The phone does not have enough free memory right now. Close other apps and try again."
    else -> "Something went wrong. Nothing was saved, and trying again is safe."
}

const val PHRASE_DISCARDED =
    "Setup started again because you left the app. The recovery words you saw are no longer valid: " +
        "cross them out, or delete the file if you saved one. You will get new ones."

/** Setup's welcome pages (Android: `VALUE_PAGES`; the website's words, fitted to a phone). */
const val WELCOME_1_TITLE = "The camera that never touches your gallery."
const val WELCOME_1_BODY =
    "A private camera and document scanner. What you shoot or scan goes straight into a vault only you can open."
val WELCOME_1_CHIPS = listOf("Encrypted on your phone", "No account", "Works offline")
const val WELCOME_2_EYEBROW = "How it works"
const val WELCOME_2_TITLE = "Private from the moment you press the shutter."
const val WELCOME_2_BODY = "Your gallery is the least private place on your phone. So Cairn skips it."
const val WELCOME_3_EYEBROW = "Your spare key"
const val WELCOME_3_TITLE = "Lose your phone, not your photos."
const val WELCOME_3_BODY =
    "Back up offline to a folder, or to your Google Drive. It's encrypted on your phone before it leaves. " +
        "Your 12 words bring it all back."
const val WELCOME_3_PROOF = "Works in flight mode · No internet needed"
const val WELCOME_NEXT = "Next"
const val WELCOME_LAST = "Create my vault"
const val WELCOME_SKIP = "Skip"
const val HAVE_A_BACKUP = "I already have a backup"

/** Restore (Android: `RestoreScreen`). */
const val RESTORE_TITLE = "Restore"
const val RESTORE_WELCOME = "Welcome back."
const val RESTORE_WHERE = "WHERE'S YOUR BACKUP?"
const val RESTORE_OTHER = "OTHER"
const val RESTORE_FOLDER = "A backup folder"
const val RESTORE_FOLDER_DETAIL = "The newest backup in it is used"
const val RESTORE_FILE = "A single .vault file"

// Restoring from Google Drive, in Android's words (BackupScreens), for the iPhone's SwiftUI pages (build 22).
const val RESTORE_DRIVE = "Google Drive"
const val RESTORE_DRIVE_DETAIL = "The account it was backed up to"
const val RESTORE_CHOOSE_BACKUP = "Choose a backup"
const val RESTORE_CHOOSE_BACKUP_BODY = "This Google account has more than one backup. The newest is first."
const val RESTORE_LATEST = "Latest"
const val RESTORE_OTHER_PHONES = "Are you still using another phone with this backup?"
const val RESTORE_KEEP_BOTH = "Yes, keep both in step"
const val RESTORE_KEEP_BOTH_DETAIL = "This phone joins the backup. Photos and changes show up on both phones."
const val RESTORE_ONLY_THIS = "No, use only this phone"
const val RESTORE_ONLY_THIS_DETAIL = "Any other phone stops backing up and keeps what it has."
const val RESTORE_OPENING = "Opening the backup"
const val RESTORE_COPY_TITLE = "Copy the backup onto this phone first?"
const val RESTORE_COPY = "Copy and continue"
const val RESTORE_CHOOSE_ANOTHER = "Choose another file"
const val RESTORE_COPYING = "Copying the backup"
const val RESTORE_COPYING_BODY = "Keep the app open. The copy is deleted when the restore ends."
const val RESTORE_WORDS_TITLE = "Type the recovery words"
const val RESTORE_NEWEST = "Restoring the newest backup in this folder."
const val RESTORE_WORDS_BODY = "The twelve words written down when the vault this backup came from was set up."
const val RESTORING_TITLE = "Bringing everything back"
fun restoringCount(done: Int, total: Int): String = "$done of $total items, each one checked."
const val RESTORING_BODY = "A large vault takes a while. Keep the app open."
const val RESTORE_CONSENT_TITLE = "This backup is not complete"
const val RESTORE_THE_REST = "Restore the rest"
const val RESTORE_FAILED_TITLE = "Nothing was restored"
const val RESTORED_OPEN = "Open my vault"

/** Buttons used on many pages. */
const val CONTINUE = "Continue"
const val CANCEL = "Cancel"
const val BACK = "Back"
const val START_OVER = "Start over"
const val CHECKING = "Checking…"
const val TYPE_THE_WORD = "Type the word"

// ---- The iPhone's forms (P33.9) ----

/**
 * Words that stay small inside an iPhone title or button (Apple's title case): articles, short conjunctions and
 * prepositions. Not "on", "up", "off" or "out", which our buttons use as part of the verb ("Turn On", "Set Up").
 */
private val SMALL_WORDS = setOf("a", "an", "the", "and", "but", "or", "nor", "for", "so", "yet", "as", "at", "by", "in", "of", "to", "via")

/**
 * A button's words or a short title as the iPhone writes them (D13, Apple's title case): "Create my vault" becomes
 * "Create My Vault", "Keep them in the app" becomes "Keep Them in the App". A sentence (ending in . ? or !) and any
 * word already capitalised (PIN, Face ID, iCloud) are left as they are.
 */
fun iphoneCase(words: String): String {
    val t = words.trimEnd()
    if (t.isEmpty() || t.last() == '.' || t.last() == '!' || (t.last() == '?' && t.count { it == ' ' } > 2)) return words
    val parts = words.split(' ')
    return parts.mapIndexed { i, w ->
        when {
            w.isEmpty() -> w
            w.first().isUpperCase() || w.any { it.isUpperCase() } -> w
            !w.first().isLetter() -> w
            i != 0 && i != parts.lastIndex && w.lowercase() in SMALL_WORDS -> w
            else -> w.split('-').joinToString("-") { p -> p.replaceFirstChar { it.uppercaseChar() } }
        }
    }.joinToString(" ")
}

/** One row of an iPhone onboarding page; [symbol] is its SF Symbol. */
class IphoneOnboardingRow(val symbol: String, val title: String, val line: String)

/** One iPhone onboarding page. Its picture is drawn by its place. */
class IphoneOnboardingPage(val title: String, val body: String? = null, val rows: List<IphoneOnboardingRow> = emptyList())

/** The iPhone reads words in photos itself. False until its model is on the model host and was checked (Owner 2026-12-29). */
internal const val IPHONE_READS_PHOTOS = false

/** The iPhone's own sentences, where Android's name the phone's parts. */
object IphoneFirstRunWords {
    /** What "Creating your vault" ticks off: the key goes into the Secure Enclave (VAULT_FORMAT §25). */
    val CREATING_TASKS = listOf("Making your key", "Locking it in the Secure Enclave", "Sealing your vault")

    /** No passcode on the iPhone: iOS lets an app open only its own page in Settings, so the page says where to go. */
    const val NO_PASSCODE_TITLE = "First, Set a Passcode"
    const val NO_PASSCODE_BODY =
        "Your vault's key is kept in this iPhone's Secure Enclave, which needs the iPhone's own passcode. " +
            "Open Settings › Face ID & Passcode, turn on a passcode, then come back."
    const val CHECK_AGAIN = "Check Again"

    /*
     * P33.22: onboarding's pages (`SetupView.swift`), Android's six since 2026-12-29. A line that says the same on both phones is taken from
     * Android's (OnboardingEmber.kt); only what names the phone's parts differs. No Pro label until P33.16, and a
     * backup names only a folder until P33.14.
     */
    private fun onThisPhone(words: String) =
        words.replace("Android Keystore", "Secure Enclave").replace("this phone", "this iPhone").replace("your phone", "your iPhone")

    private fun shared(page: Int, row: Int, symbol: String): IphoneOnboardingRow =
        ONBOARDING_PAGES[page].rows[row].let { IphoneOnboardingRow(symbol, onThisPhone(it.title), onThisPhone(it.line)) }

    val ONBOARDING: List<IphoneOnboardingPage> = listOf(
        IphoneOnboardingPage(
            ONBOARDING_PAGES[0].title,
            onThisPhone(ONBOARDING_PAGES[0].body.orEmpty()).replace("your gallery", "Photos"),
        ),
        IphoneOnboardingPage(
            ONBOARDING_PAGES[1].title,
            rows = listOf(shared(1, 0, "lock"), shared(1, 1, "cpu"), shared(1, 2, "chevron.left.forwardslash.chevron.right")),
        ),
        IphoneOnboardingPage(
            ONBOARDING_PAGES[2].title,
            rows = listOf(
                shared(2, 0, "person.slash"),
                shared(2, 1, "externaldrive.badge.xmark"),
                shared(2, 2, "eye.slash"),
                // True for this build only: P33.14b (cloud backup), the Smart features' one-time model downloads (2026-12-25)
                // and P33.16 (purchases) change it with the policy.
                IphoneOnboardingRow("airplane", "Works in Airplane Mode", "Online only for cloud backup and Smart Search downloads, if you turn them on"),
            ),
        ),
        // Decoy and duress only (D5): no disguise and no intruder photo on iPhone.
        IphoneOnboardingPage(
            ONBOARDING_PAGES[3].title,
            rows = listOf(shared(3, 0, "square.on.square"), shared(3, 1, "bolt")),
        ),
        // Words in photos are named once the iPhone reads them itself ([IPHONE_READS_PHOTOS]).
        IphoneOnboardingPage(
            ONBOARDING_PAGES[SMART_ONBOARDING_PAGE].title,
            onThisPhone(ONBOARDING_PAGES[SMART_ONBOARDING_PAGE].body.orEmpty()),
            rows = listOfNotNull(
                shared(SMART_ONBOARDING_PAGE, 0, "photo"),
                if (IPHONE_READS_PHOTOS) shared(SMART_ONBOARDING_PAGE, 1, "text.viewfinder") else null,
                shared(SMART_ONBOARDING_PAGE, 2, "waveform"),
            ),
        ),
        IphoneOnboardingPage(
            ONBOARDING_PAGES[BACKUP_ONBOARDING_PAGE].title,
            "Turn on backup, to a folder you choose. It is encrypted before it leaves your iPhone.",
            rows = listOf(shared(BACKUP_ONBOARDING_PAGE, 0, "key")),
        ),
    )

    val HOW_ROWS: List<IphoneOnboardingRow> = HOW_DETAILS.mapIndexed { i, row ->
        IphoneOnboardingRow(listOf("lock", "cpu", "chevron.left.forwardslash.chevron.right")[i], onThisPhone(row.title), onThisPhone(row.line))
    }

    val CONTINUE = OnboardingText.CONTINUE
    val CREATE = iphoneCase(OnboardingText.CREATE)
    val SKIP = OnboardingText.SKIP
    val RESTORE = iphoneCase(OnboardingText.RESTORE)
    val HOW = iphoneCase(OnboardingText.HOW)
    val HOW_CLOSE = OnboardingText.HOW_CLOSE
    val LOSE_BOTH = OnboardingText.LOSE_BOTH
    val KINDS = OnboardingText.KINDS.map(::iphoneCase)
    /** The Smart Search page: what its picture searches for, and the line under its rows. */
    val SEARCHED = OnboardingText.SEARCHED
    val SMART_CHOICE = OnboardingText.SMART_CHOICE
    val SMART_PAGE = SMART_ONBOARDING_PAGE
    val BACKUP_PAGE = BACKUP_ONBOARDING_PAGE
    val YOU_SEE = OnboardingText.YOU_SEE
    val IS_STORED = OnboardingText.IS_STORED
    val STORED = STORED_BYTES
    val YOUR_PIN = OnboardingText.YOUR_PIN
    val DECOY_PIN = OnboardingText.DECOY_PIN
    /** Under page 5's picture: this iPhone, the backup, a new one. */
    val BACKUP_PATH = listOf(OnboardingText.BACKUP_PATH[0], "Your folder", "New iPhone")

    /*
     * P33.22: the words pages (setup, the Vault tab, a new decoy). One button at the bottom shows the words and then says
     * they were written down; it takes no tap for [WORDS_WAIT_MS] after the page comes up and after it changes, as Android's.
     */
    fun wordsBody(secretName: String): String = onThisPhone(OnboardingText.wordsBody(secretName))
    val SHOW_WORDS = iphoneCase(RecoveryWordsText.SHOW)
    const val WROTE_DOWN = "I Wrote Them Down"
    val WORDS_HIDDEN = RecoveryWordsText.HIDDEN.replace(RecoveryWordsText.SHOW, SHOW_WORDS)
    val KEEP_NOTE = RecoveryWordsText.KEEP_NOTE.replace("your gallery", "Photos")
    const val WORDS_WAIT_MS = WROTE_DOWN_WAIT_MS.toInt()

    /** P33.22: the message in the first camera's picture, and the proof after its first shot. */
    const val CAMERA_TITLE = FIRST_CAMERA_TITLE
    val CAMERA_LINE = FIRST_CAMERA_LINE.replace("Doc scan", "Doc Scan")
    const val IN_PHOTOS = "Copies in Photos"

    /** The unlock board's links (approved 2026-12-21). */
    fun useOther(pattern: Boolean): String = if (pattern) "Use PIN" else "Use Pattern"
    fun forgot(pattern: Boolean): String = if (pattern) "Forgot Pattern?" else "Forgot PIN?"
    fun useFaceId(name: String): String = "Use $name"
    fun useOtherInstead(pattern: Boolean): String = if (pattern) "Use a PIN Instead" else "Use a Pattern Instead"

}
