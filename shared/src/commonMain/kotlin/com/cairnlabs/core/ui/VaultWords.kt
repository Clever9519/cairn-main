package com.cairnlabs.core.ui

import com.cairnlabs.core.history.HistoryText
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.protection.duressWording
import com.cairnlabs.core.unlock.AutoWipe
import com.cairnlabs.core.unlock.UnlockKind

/*
 * P33.13: the words of the iPhone's Vault tab and its pages. Android's own words wherever they fit, in Apple's capitals
 * (D13, [iphoneCase]); the iPhone's own only where Android's name something this phone has not got (its settings page, a
 * launcher, Google Play). Nothing here depends on whether another vault exists (THREAT_MODEL T5).
 */

/** An SF Symbol, a short title and the facts under it: one row of an explainer. */
class VaultPoint(val symbol: String, val title: String, val detail: String?)

/** A title and its value or detail: a row of About Security. */
class VaultFact(val title: String, val value: String?, val detail: String?)

object VaultWords {
    const val TITLE = "Vault"
    const val BACKUP = "Backup and Recovery"
    const val LOCK = "Unlock and Lock"
    const val PRIVACY = "Decoy and Duress"
    const val STORAGE = "Storage"
    const val DELETED = "Recently Deleted"
    const val HISTORY = "Unlock History"
    const val ABOUT = "About Security"
    val HELP = iphoneCase(VaultGroup.HELP.title)
    const val ON = "On"
    const val OFF = "Off"
    const val DONE = "Done"
    const val CANCEL = "Cancel"
    const val CONTINUE = "Continue"
    const val TRY_AGAIN = "Try Again"
    const val CHOOSE = "Choose"
    const val DELETE = "Delete"

    /** A change that could not be saved was put back (P12.3b 2.6). */
    const val NOT_SAVED_TITLE = "Your settings could not be saved"
    val NOT_SAVED_BODY: String get() = com.cairnlabs.core.settings.SettingsSaver.NOT_SAVED

    // ---- Backup and recovery ----
    const val WORDS_ROW = "Recovery Words"
    const val RESTORE_ROW = "Restore a Backup"
    const val RESTORE_BODY =
        "A backup is restored when the app starts fresh. On the welcome screen, tap \"I Already Have a Backup\", choose the " +
            "backup, and enter its 12 recovery words.\n\n" +
            "To get there on this iPhone, delete the app and install it again. That deletes everything in the app on this " +
            "iPhone for good, including anything that is not in the backup. Make a new backup first if you want to keep it.\n\n" +
            "The backup then becomes the vault, and it opens with a new pattern or PIN that you choose."

    const val BACK_UP_NOW = "Back Up Now"
    const val NOT_UP_TO_DATE = "Your backup is not up to date"
    const val CHOOSE_FOLDER_AGAIN = "Choose the Folder Again"
    const val BACKUP_NOTE = "Only what's new is copied. The copy is encrypted: it opens only with your 12 words."
    const val NO_FOLDER_YET = "Turn on a folder below. Cairn then copies what's new by itself."
    const val WORDS_FIRST = "Save your recovery words first. A backup opens only with them."
    const val AUTOMATIC = "Automatic Backup"
    const val FOLDER = "A Folder"
    const val HOW_OFTEN = "How Often"
    const val AUTOMATIC_NOTE =
        "A copy starts when you leave the app and goes on the next time you open it. iPhone may also run it in the " +
            "background, at a moment iPhone picks. Pick a folder in Files. One on this iPhone alone is lost with the iPhone."
    // Build 22 (P33.14b): Google Drive on iPhone, in Android's words where they fit.
    const val DRIVE = "Google Drive"
    const val DRIVE_NOT_SET_UP = "Not set up in this build yet"
    const val DRIVE_ASK_TITLE = "Back up to Google Drive?"
    const val DRIVE_ASK_BODY = DRIVE_NOTE
    const val DRIVE_ASK_SEALED = "Sealed here, stored there. The copy opens only with your 12 words."
    const val DRIVE_ASK_ONCE = "You sign in to Google once. After that it backs up by itself, with nothing to tap."
    const val DRIVE_RECONNECT = "Reconnect Google Drive"
    // Where automatic backup goes, once iCloud is set up (build 23, parked).
    const val BACKUP_WHERE_TITLE = "Back up to"
    const val BACKUP_WHERE_BODY = "Either way the backup is sealed on this iPhone first. Only your 12 recovery words open it."
    const val ICLOUD_DRIVE = "iCloud Drive"
    const val CHOOSE_A_FOLDER = "Choose a Folder"

    // Phones in the Drive backup (build 23), in Android's words (SyncDevicesUi).
    const val OK = "OK"
    const val PHONES_ROW = "Phones Using This Backup"
    const val PHONES_TITLE = "Phones"
    const val KEEP_THEM = "Keep Them"
    const val DELETE_HERE_TOO = "Delete Them Here Too"
    const val HELD_DELETE_TITLE = "Delete them on this iPhone too?"
    fun heldDeleteBody(count: Int): String =
        (if (count == 1) "1 item" else "$count items") + " will be deleted from this iPhone, as they were on the other phone. This can't be undone."
    fun removePhoneTitle(name: String): String = "Remove $name?"
    const val REMOVE_PHONE_BODY =
        "It stops backing up to this Google Drive at its next sync. Nothing is deleted from it or from Drive. " +
            "To use it again, restore it from Google Drive with the 12 recovery words."
    const val DRIVE_RECONNECT_NOTE = "Google stopped this iPhone's access, so backup to Google Drive is paused. Reconnect to go on."
    const val DRIVE_OFF_TITLE = "Turn off Google Drive backup?"
    const val DRIVE_OFF_BODY = "The backup already on Google Drive stays there unless you delete it. This iPhone forgets its Google sign-in."
    const val DRIVE_OFF_AND_DELETE = "Turn Off and Delete from Drive"
    /** Build 24: said under the question when another phone (or the other app on one Google account) shares this copy. */
    const val DRIVE_OFF_SHARED = "Another phone also backs up to this copy. Deleting it removes that phone's backup too."
    const val MOBILE_DATA = "Use Mobile Data"
    const val MOBILE_DATA_ON = "Google Drive backup also uses mobile data."
    const val MOBILE_DATA_OFF = "Google Drive backup waits for Wi-Fi."
    const val FOLDER_OFF_TITLE = "Turn off automatic backup?"
    const val FOLDER_OFF_BODY = "The copy already in the folder stays there."
    const val TURN_OFF = "Turn Off"
    // Build 24 (Owner: the options were scattered): short lines on the rows, the long ones on one page.
    const val AUTOMATIC_SHORT = "Starts when you leave the app, and in the background when iPhone allows."
    const val FOLDER_OFF_LINE = "Off. Pick a folder in Files, not one only on this iPhone."
    const val RECOVERY = "Recovery"
    const val HOW_BACKUPS_WORK = "How Backups Work"
    const val HOW_BACKUPS_WORK_LINE = "What is copied, when, and how to restore on a new iPhone"
    const val ABOUT_AUTOMATIC = "Automatic Backup"
    const val ABOUT_DRIVE = "Google Drive"
    const val ABOUT_FILE = "A Backup File"
    const val ABOUT_RESTORE = "Restoring"
    val ABOUT_DRIVE_TEXT: String get() = DRIVE_NOTE
    const val BY_HAND = "By Hand"
    const val SAVE_BACKUP_FILE = "Save a Backup File…"
    const val CHECK_FILE = "Check a Backup…"
    const val SAVING_FILE = "Saving the backup"
    const val CHECKING_FILE = "Checking the backup"
    const val CLOSE = "Close"
    const val BY_HAND_NOTE = "One file with everything in it, in a folder you pick. Checking reads a backup through and changes nothing."
    const val REMIND = "Remind Me"
    const val REMIND_NOTE = "A card on Photos when the last backup is older than this."
    const val NEVER_BACKED_UP = "This vault has no backup yet"
    const val WHY_BACK_UP = "A backup is the only way to get your photos back if this iPhone is lost or broken."

    fun savedAs(name: String) = "It is called \"$name\"."

    /** The backup page's one-off line. Android's folder sentence names an SD card. */
    fun backupMessage(message: String): String =
        if (message == com.cairnlabs.core.backup.auto.AutoBackupModel.REFUSED_FOLDER) "This folder can't be used for backups. Choose another folder in Files." else message

    // The folder that was picked can't be used (Owner 2026-12-29). Which of them is true: [iphoneBackupMessage], in iosLogic.
    const val FOLDER_REFUSED_OFF = "This folder can't be used, so automatic backup is still off. Choose another folder in Files, or save a backup file by hand."
    const val FOLDER_REFUSED_ON = "This folder can't be used. Your backup still goes to the folder you chose before."

    fun checkText(result: com.cairnlabs.core.backup.CheckResult): String = when (result) {
        com.cairnlabs.core.backup.CheckResult.WHOLE -> "This backup is whole. It opens with the 12 words of the vault it was made from."
        com.cairnlabs.core.backup.CheckResult.NOT_WHOLE -> "This is not a whole backup. It is another kind of file, or it was cut short or changed."
        com.cairnlabs.core.backup.CheckResult.NOT_READ -> "This file could not be read to its end. If it is in a cloud folder, download it in Files and check again."
    }

    // ---- Unlock and lock ----
    const val UNLOCKING = "Unlocking"
    const val LOCKING = "Locking"
    const val GUESSES = "If Someone Guesses"
    fun changeRow(pattern: Boolean) = if (pattern) "Change Pattern" else "Change PIN"
    fun changeNote(pattern: Boolean) = if (pattern) SettingsWords.CHANGE_INFO_PATTERN else SettingsWords.CHANGE_INFO
    const val FACE_ID_DETAIL = SettingsWords.FINGERPRINT
    const val SHUFFLE = "Shuffle the Keypad"
    const val SHUFFLE_DETAIL = SettingsWords.SHUFFLE
    const val TRAIL = "Show Pattern Lines"
    const val TRAIL_DETAIL = SettingsWords.TRAIL
    const val LOCK_AFTER = "Lock After Inactivity"
    const val LOCK_AFTER_NOTE = LOCK_AFTER_SHEET_BODY
    fun minutes(n: Int) = idleLabel(n)
    const val SHAKE = "Lock by Shaking"
    const val SHAKE_DETAIL = "Shake the iPhone hard, or lay it face down. A recording or a note is saved first; a video being recorded is lost."
    const val LOCKDOWN_TIP = "Hold down the Lock button for Lockdown: it locks the vault and turns Face ID or Touch ID off."
    val ERASE = "Erase After ${AutoWipe.AFTER_FAILURES} Wrong Tries"
    val ERASE_DETAIL = "Erases this vault after ${AutoWipe.AFTER_FAILURES} wrong tries in a row."
    val ERASE_TITLE = "Erase after ${AutoWipe.AFTER_FAILURES} wrong tries in a row?"
    val ERASE_BODY = autoWipeConfirmText(AutoWipe.AFTER_FAILURES)
    const val TURN_ON = "Turn On"

    // ---- Changing the PIN ----
    const val CHANGE_SAVING = CHANGE_SEALING_TITLE
    const val CHANGE_SAVING_BODY = CHANGE_SEALING_BODY
    fun changedTitle(what: String) = iphoneCase(changeDoneTitle(what))
    fun changedBody(what: String) = changeDoneBody(what)
    const val CHANGE_FAILED = "Nothing Was Changed"

    // ---- The 12 words ----
    val WORDS_TITLE = iphoneCase(RecoveryWordsText.TITLE)
    fun wordsBody(secretName: String) = RecoveryWordsText.body(secretName)
    const val SAVE_FILE = "Save as a File"
    const val SAVE_FILE_TITLE = "Save the words as a file?"
    const val SAVE_FILE_BODY =
        "Anyone who opens this file can open your vault's backups and set a new PIN. Choose a folder only you can open. " +
            "Cairn writes the file there and keeps no copy."
    const val CHOOSE_FOLDER = "Choose a Folder"
    const val SAVING = "Saving…"
    const val DONT_KEEP = "Don't Keep Them on This Phone"
    /** "Forgot PIN", where it asks for the words: they are wiped when the app is left (Owner, 2026-12-30). */
    const val WORDS_IN_FRONT = "Have your 12 words in front of you. Leaving Cairn clears what you've typed."
    const val REMOVE_1_CONTINUE = "Continue"
    const val REMOVE_2_CONFIRM = "Remove for Good"
    const val REMOVED_TITLE = "Removed From This Phone"
    const val SAVED_TITLE = "Your Words Are Saved"

    // ---- Decoy ----
    const val DECOY_TITLE = "A Decoy Vault"
    const val DECOY_BODY =
        "A second pattern or PIN that opens a separate, empty vault. If someone makes you unlock, open the decoy instead. " +
            "It looks and works like this one."
    val DECOY_POINTS: List<VaultPoint> by lazy {
        // Android's fifth is about photos saved while locked, which this app cannot take yet (P33.15 brings it back).
        decoyPoints().filter { it.detail != DECOY_INBOX_NOTE }.zip(listOf("eye", "photo.on.rectangle", "key", "trash")) { p, symbol -> VaultPoint(symbol, p.title, p.detail) }
    }
    const val DECOY_BEGIN = "Set Up a Decoy"
    const val DECOY_KIND_TITLE = "How Will the Decoy Unlock?"
    const val DURESS_KIND_TITLE = "How Will It Be Entered?"
    const val KIND_PIN = "PIN"
    const val KIND_PATTERN = "Pattern"
    const val CHECKING = "Checking"
    const val DECOY_CREATING = "Setting Up the Decoy"
    const val DECOY_WORDS_TITLE = "The Decoy's Recovery Words"
    const val DECOY_WORDS_BODY = "They open only the decoy, never this vault."
    /** A backup of either kind opens only with the 12 words, and none can be made before they are saved. */
    fun decoySkipBody(word: String) = decoySkipWordsText(word).replace("and the decoy's backups can't be turned on", "and no backup of it can be opened")
        .replace("under Encrypted backup.", "under $BACKUP.")
    const val DECOY_READY = "Your Decoy Is Ready"
    fun decoyReadyBody(word: String) =
        "To open it, lock the vault and enter the decoy's $word on the unlock screen. Add some ordinary photos to it, so it " +
            "looks used. It locks, and reminds you to back it up, like any vault."
    const val OPEN_DECOY = "Lock and Open the Decoy"
    const val DECOY_FAILED = "The Decoy Was Not Set Up"
    const val DECOY_ROW = "Decoy Vault"
    const val DECOY_IS_ON = "Decoy is on"
    const val DECOY_IS_ON_DETAIL = "Opens with its own pattern or PIN on the unlock screen."
    const val DECOY_LEAD = "Keep some ordinary photos in it, so it looks used. Nothing in it names this vault."
    const val DECOY_DELETE = "Delete the Decoy"
    fun decoyDeleteDetail(duressOn: Boolean, kind: UnlockKind?) =
        if (duressOn) duressWording("Everything in it is erased, and the duress PIN stops working", kind) else "Everything in it is erased"
    const val DECOY_DELETE_TITLE = "Delete the decoy?"
    fun decoyDeleteBody(duressOn: Boolean, kind: UnlockKind?) =
        // Not "if it backs up automatically": a decoy can't, and the main vault's text must not hint that another one might.
        decoyDeleteText(duressOn, kind)
            .replace("If it backs up automatically, that stops; copies already in a folder or on Google Drive stay there.", "Backup copies already in a folder stay there.")
    const val DECOY_DELETING = "Deleting the Decoy"
    const val DECOY_DELETE_FAILED = "The decoy could not be deleted. Try again."
    const val FOUND_TITLE = "Your Decoy Is Back"
    const val FOUND_BODY = "It opens as before, and you can delete it from Vault › Decoy and Duress again."

    // ---- Duress ----
    fun duressRow(kind: UnlockKind?) = iphoneCase(duressWording(ProtectionModel.DURESS_ROW_TITLE, kind))
    fun duressIntro(kind: UnlockKind?) = iphoneCase(duressWording(DURESS_INTRO_TITLE, kind))
    val DURESS_POINTS: List<VaultPoint> by lazy {
        DURESS_INTRO_POINTS.zip(listOf("eye.slash", "trash", "externaldrive")) { p, symbol -> VaultPoint(symbol, p.second, null) }
    }
    const val HOW_IT_WORKS = "How It Works"
    fun duressFacts(kind: UnlockKind?): List<VaultPoint> =
        duressSheetPoints(kind).zip(listOf("eye.slash", "key", "externaldrive")) { p, symbol -> VaultPoint(symbol, p.title, iphoneReach(p.detail)) }
    fun duressLaw(kind: UnlockKind?) = duressWording(DuressSetupFlow.Help.LAW, kind)
    const val UNDERSTAND = DURESS_UNDERSTAND
    fun duressChoose(kind: UnlockKind?) = iphoneCase(duressWording("Choose a duress PIN", kind))
    fun duressSaving(kind: UnlockKind?) = iphoneCase(duressWording("Saving the duress PIN", kind))
    fun duressDone(changing: Boolean, kind: UnlockKind?) =
        iphoneCase(duressWording(if (changing) "The duress PIN is changed" else "The duress PIN is on", kind))
    const val DURESS_DONE_BODY = "Entered on the unlock screen, it opens the decoy and erases this vault. Keep it in your head, not on paper."
    const val DONT_TRY = DuressSetupFlow.Help.DONT_TRY
    fun duressFailed(kind: UnlockKind?) = iphoneCase(duressWording("The duress PIN was not saved", kind))
    fun duressIsOn(kind: UnlockKind?) = duressWording("Duress PIN is on", kind)
    const val DURESS_IS_ON_DETAIL = "Opens the decoy and erases this vault."
    const val DURESS_LEAD =
        "Entered on the unlock screen, it opens the decoy and silently erases this vault and every other vault in the app except the decoy."
    fun duressChange(kind: UnlockKind?) = iphoneCase(duressWording("Change the duress PIN", kind))
    fun duressRemove(kind: UnlockKind?) = iphoneCase(duressWording("Remove the duress PIN", kind))
    const val DURESS_REMOVE_DETAIL = "The decoy stays."
    fun duressRemoveTitle(kind: UnlockKind?) = duressWording("Remove the duress PIN?", kind)
    const val DURESS_REMOVE_BODY =
        "It then opens nothing: on the unlock screen it counts as a wrong try. The decoy, its own pattern or PIN, and this vault don't change."
    const val REMOVE = "Remove"
    fun duressRemoving(kind: UnlockKind?) = iphoneCase(duressWording("Removing the duress PIN", kind))
    fun duressRemoveFailed(kind: UnlockKind?) = duressWording("The duress PIN could not be removed. Try again.", kind)

    // ---- Storage ----
    const val IN_YOUR_VAULT = "in your vault"
    const val FREE = "Free on This iPhone"
    const val SIZES_NOTE = STORAGE_SIZES_NOTE
    const val EMPTY = "Empty"
    const val EMPTY_ROW = "Empty Recently Deleted"
    const val EMPTY_TITLE = "Empty Recently Deleted?"
    fun emptyBody(count: Int) = emptyRecentlyDeletedText(count)
    const val DUPLICATES = "Duplicates"
    const val DUPLICATES_NOTE =
        "Finds items that are the same file, byte for byte, by opening them side by side. Nothing is deleted unless you choose."
    const val FIND_DUPLICATES = "Find Duplicates"
    const val CHECK_AGAIN = "Check Again"
    const val STOP = "Stop"
    const val NO_DUPLICATES = "No duplicates."
    const val NO_DUPLICATES_LINE = "Every item in your vault is one of a kind."
    const val KEEP_NOTE = "The copy marked Keep stays. Tap another to keep that one instead."
    const val KEEP = "Keep"
    fun moveCopies(count: Int) = "Move ${countOf(count, "Extra Copy", "Extra Copies")}"
    fun moveTitle(count: Int) =
        if (count == 1) "Move 1 extra copy to Recently Deleted?" else "Move $count extra copies to Recently Deleted?"
    const val MOVE_BODY =
        "The copy marked Keep stays in each group, and joins any album the others were in. The others move to Recently " +
            "Deleted, where they are kept for 30 days and then deleted for good."
    const val MOVE = "Move"
    const val ORIGINALS = "Offer to Delete Originals"
    const val ORIGINALS_NOTE = "Asks after you add files from the Files app. Off keeps the originals without asking."
    const val ADDING = "Adding Files"

    // ---- Unlock history ----
    const val HISTORY_SWITCH = "Record Unlocks and Wrong Tries"
    const val HISTORY_NOTE = HistoryText.SWITCH_DETAIL
    val HISTORY_LIMITS: List<String> get() = HistoryText.LIMITS
    const val HISTORY_EMPTY = "Nothing noted yet."
    const val HISTORY_EMPTY_LINE = "New unlocks and wrong tries will show here."
    const val HISTORY_OFF_KEPT = HistoryText.OFF_BUT_KEPT
    const val HISTORY_CLEAR = "Clear History"
    const val HISTORY_CLEAR_TITLE = HistoryText.CLEAR_TITLE
    const val HISTORY_CLEAR_BODY = HistoryText.CLEAR_BODY

    // ---- About security ----
    const val OFFLINE = "Offline Vault"
    /** With Google Drive in the app; without it [OFFLINE_DETAIL_NO_DRIVE] (Owner, 2026-12-30). */
    const val OFFLINE_DETAIL = "Cairn works without the internet. It connects only to your Google Drive, and only while Drive backup is on, " +
        "and to GitHub, to download the models for the parts of Smart Search you turn on. No account of ours, no ads, no analytics."
    const val OFFLINE_DETAIL_NO_DRIVE = "Cairn works without the internet. It connects only to GitHub, to download the models for the parts of " +
        "Smart Search you turn on. No account of ours, no ads, no analytics."

    // ---- Help and privacy (P33.22) ----
    val EMAIL_US = iphoneCase(HelpText.EMAIL)
    const val EMAIL_US_DETAIL = HelpText.EMAIL_DETAIL
    const val PRIVACY_POLICY = IphonePrivacyPolicyText.TITLE
    const val LICENCES = IphoneLicencesText.TITLE
    const val VERSION = HelpText.VERSION
    const val POLICY_NOTE = "The policy opens inside the app. No web page is opened."

    /** "1.0 (18)": the version and the build number. */
    internal fun versionLine(version: String, build: String): String =
        if (build.isEmpty()) version else "$version ($build)".trim()

    // ---- After a lockdown ----
    val FACE_ID_BACK_TITLE: String get() = FINGERPRINT_BACK_TITLE
    val FACE_ID_BACK_BODY: String get() = FINGERPRINT_BACK_TEXT
    const val FACE_ID_BACK_YES = "Yes"
    const val FACE_ID_BACK_NO = "No"

    /** The erase's limits, without the copy Android can have on Google Drive: this app has none yet. */
    private fun iphoneReach(text: String): String =
        text.replace("a backup file, the backup folder, or the copy on Google Drive, which", "a backup file or the backup folder, which")
}

/** About Security's rows on iPhone: Android's, with the key where this phone keeps it. */
fun iphoneAboutFacts(protection: com.cairnlabs.core.settings.ProtectionInfo?): List<VaultFact> = aboutRows(protection).map { (title, value, detail) ->
    when (title) {
        "Key storage" -> VaultFact(iphoneCase(title), "Secure Enclave", "The device key is made in this iPhone's Secure Enclave and cannot leave it.")
        else -> VaultFact(iphoneCase(title), value, detail)
    }
}
