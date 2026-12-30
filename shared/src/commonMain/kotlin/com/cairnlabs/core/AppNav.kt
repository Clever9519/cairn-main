package com.cairnlabs.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.unlock.RepairReason

/*
 * P33.7: the app's navigation as one plain shared model, out of `VaultApp.kt`, so Android's Compose screens and the
 * iPhone's SwiftUI screens (P33.9 on) open the same pages, clear the same things at a lock and do the same after an
 * unlock. Compose reads it as before (its fields are snapshot state); Swift watches it through
 * [com.cairnlabs.core.bridge.StateWatch]. Android behaves exactly as before P33.7: the code below is the same steps, moved.
 */

/** Which whole screen the app shows, in the order `VaultApp` has always chosen it. */
enum class AppScreen { UPGRADE, RESTORED, HOME, LOCKED_SHARE, REPAIR, UNLOCK, RESTORE, SETUP }

/**
 * The choice itself, kept apart so it can be tested: an upgrade in progress first; then, unlocked, the restore's
 * "Everything's back." page once, or home; locked with a vault, another app's share question, a repair, or the unlock
 * screen; with no vault, a restore that was asked for, or setup.
 */
fun appScreen(
    upgrading: Boolean,
    unlocked: Boolean,
    restoredShown: Boolean,
    vaultExists: Boolean,
    lockedShareShown: Boolean,
    repairing: Boolean,
    restoring: Boolean,
    hasFilePicker: Boolean,
): AppScreen = when {
    upgrading -> AppScreen.UPGRADE
    unlocked && restoredShown -> AppScreen.RESTORED
    unlocked -> AppScreen.HOME
    vaultExists && lockedShareShown -> AppScreen.LOCKED_SHARE
    vaultExists && repairing -> AppScreen.REPAIR
    vaultExists -> AppScreen.UNLOCK
    restoring && hasFilePicker -> AppScreen.RESTORE
    else -> AppScreen.SETUP
}

/**
 * What [AppNav] needs from the platform: a few of [AppHost]'s calls ([forHost] maps them), so the model can be tested
 * without a whole host and driven from Swift. **Main thread**, as the host.
 */
interface AppNavHost {
    fun vaultExists(): Boolean
    fun isUnlocked(): Boolean
    fun lockedShareShown(): Boolean

    /** The area of the vault that is open now, or null while locked. */
    fun openArea(): Int?
    val hasFilePicker: Boolean

    /** As [AppHost.addLockListener]: called on every lock; the answer removes it. */
    fun addLockListener(listener: () -> Unit): () -> Unit
    fun vaultReady(vault: UnlockedVaultV2)
    fun nowMillis(): Long
    fun unlockKind(): com.cairnlabs.core.unlock.UnlockKind?
    fun takePhoneCameraCutShort(): Boolean

    /** Phase 11 §6.1, as [AppHost.proDowngrade]: what Pro's end turned off, or null. */
    fun proDowngrade(): String?

    /** Phase 11 §6.3, the paywall's `atUnlock`, or null with no paywall. */
    fun proAtUnlock(): com.cairnlabs.core.pro.ProUnlock?
    fun proTrialEndSeen()
    fun takeProAfterUnlock(): Boolean
    fun takeScanAfterUnlock(): Boolean
    fun takeRecordAfterUnlock(): Boolean

    /** P15.3: the lockdown's "turn fingerprint unlock back on?" is due for this vault. */
    fun shouldAskFingerprintBack(vault: UnlockedVaultV2): Boolean
    fun resetGuide()

    /** P36.11: in the new look (Ember) the trial's end is a card on Photos, not a sheet over it. */
    val trialEndIsCard: Boolean get() = false

    /** The new look (Ember, Android): the Vault tab is a menu under the tabs' page ([HomeNav.menu]). Read once, as the app starts. */
    val leftMenu: Boolean get() = false

    /** As [AppHost.findsLostDecoy]: false on iPhone, where a repair offers nothing about a decoy and no page finds one. */
    val findsLostDecoy: Boolean get() = true

    /** P33.22, as [AppHost.startPagesElsewhere]: after the first camera only the proof, then Photos with no note. */
    val startPagesElsewhere: Boolean get() = false

    /** P9.2, P16.5: another app's share waiting to be saved, and its own notice. */
    fun incomingWaiting(): Boolean
    fun incomingCount(): Int
    fun incomingNotice(): String?
    fun dismissIncomingNotice()

    fun newUpgradeFlow(
        v1: com.cairnlabs.core.engine.UnlockedVault,
        secret: com.cairnlabs.core.crypto.SecretBytes,
        onDone: (UnlockedVaultV2) -> Unit,
        onStopped: () -> Unit,
    ): com.cairnlabs.core.upgrade.UpgradeFlow

    companion object {
        /** [AppHost]'s calls, one for one. */
        fun forHost(host: AppHost): AppNavHost = object : AppNavHost {
            override fun vaultExists() = host.vaultExists()
            override fun isUnlocked() = host.isUnlocked()
            override fun lockedShareShown() = host.lockedShare?.shown == true
            override fun openArea() = host.openVault()?.area
            override val hasFilePicker get() = host.hasFilePicker
            override fun addLockListener(listener: () -> Unit) = host.addLockListener(listener)
            override fun vaultReady(vault: UnlockedVaultV2) = host.vaultReady(vault)
            override fun nowMillis() = host.nowMillis()
            override fun unlockKind() = host.unlockKind()
            override fun takePhoneCameraCutShort() = host.takePhoneCameraCutShort()
            override fun proDowngrade() = host.proDowngrade()
            override fun proAtUnlock() = host.proPaywall?.atUnlock()
            override fun proTrialEndSeen() {
                host.proPaywall?.trialEndSeen()
            }
            override fun takeProAfterUnlock() = host.takeProAfterUnlock()
            override fun takeScanAfterUnlock() = host.takeScanAfterUnlock()
            override fun takeRecordAfterUnlock() = host.takeRecordAfterUnlock()
            override fun shouldAskFingerprintBack(vault: UnlockedVaultV2) = host.lockdownModel.shouldAsk(vault)
            override fun resetGuide() {
                host.guide?.reset()
            }
            override val trialEndIsCard get() = host.emberUi
            override val leftMenu get() = host.emberUi
            override val findsLostDecoy get() = host.findsLostDecoy
            override val startPagesElsewhere get() = host.startPagesElsewhere
            override fun incomingWaiting() = host.incoming.waiting
            override fun incomingCount() = host.incoming.items.size
            override fun incomingNotice() = host.incoming.notice
            override fun dismissIncomingNotice() = host.incoming.dismissNotice()
            override fun newUpgradeFlow(
                v1: com.cairnlabs.core.engine.UnlockedVault,
                secret: com.cairnlabs.core.crypto.SecretBytes,
                onDone: (UnlockedVaultV2) -> Unit,
                onStopped: () -> Unit,
            ) = host.newUpgradeFlow(v1, secret, onDone, onStopped)
        }
    }
}

/**
 * The app's navigation and what surrounds an unlock (P33.7): which [screen] is up, the [home] stack (page, tab, Vault
 * group), the notice card, the pages' Back targets, the questions due after an unlock, and what a lock clears. Memory
 * only: none of it is saved, and a lock ([locked]) clears it in the frame the lock is seen (DESIGN principle 3).
 * One per app run; [attach] hears the locks. **Main thread.**
 */
class AppNav(private val host: AppNavHost) {

    /** P21.3: the page, the home tab and the Vault group page, together, so a lock clears them in one frame. */
    val home = HomeNav(leftMenu = host.leftMenu)

    /** P27.7 (S4): the trial's last day and "Pro features are now off", as cards on Photos; cleared by a lock. */
    val proCards = com.cairnlabs.core.ui.ProCards()

    /** Bumped whenever [screen] may have changed: a lock, or a vault made, opened or erased. */
    var version by mutableIntStateOf(0)
        private set

    /** The notice card on Photos (or setup's line), until closed or a lock. */
    var notice by mutableStateOf<String?>(null)

    /** P36.14: what a vault says after its lock waits here for that vault, so a decoy never shows it. A lock keeps it. */
    internal val lateNotices = LateNotices()

    /** A repair or reset was asked for on the unlock screen. */
    var repairReason by mutableStateOf<RepairReason?>(null)
        private set

    /** P8.6, P8.7: the phone camera's notes are shown once in each run of the app (memory only: spec §1 fixes the settings file). */
    var phoneCameraExplained by mutableStateOf(false)
    var phoneVideoExplained by mutableStateOf(false)

    /** P10.2: "Restore from a backup" was chosen on the first-run screen. */
    var restoring by mutableStateOf(false)
        private set

    /** P14.7: a v1 vault opened and is being upgraded; it is not handed to the lock manager until done. */
    var upgrading by mutableStateOf<com.cairnlabs.core.upgrade.UpgradeFlow?>(null)
        private set

    /**
     * P15.1 (spec §10.4): this session began with a repair that rebuilt the index, so any decoy is no longer known and
     * Settings offers "Find my decoy" / "Start again". Until the lock.
     */
    var decoyMayBeLost by mutableStateOf(false)
        private set

    /**
     * P15.3 (plan D5): "Turn fingerprint unlock back on?" is due after this unlock. A lock before it is answered leaves
     * the lockdown waiting, and the question comes at the next unlock.
     */
    var askFingerprintBack by mutableStateOf(false)
        private set

    /** Phase 11 §6.3: the "your trial ended" sheet is due at this unlock; unanswered, it is due again. */
    var askTrialEnd by mutableStateOf(false)
        private set

    /** P24.5: a home-screen shortcut opened without Pro sent the owner here with Open the app: the Pro sheet for it. */
    var askCapturePro by mutableStateOf(false)
        private set

    /** Something is open over the tabs, or being written or searched: a question that comes by itself waits until it is closed. */
    var homeInUse by mutableStateOf(false)

    // Where Back goes from the pages that open from more than one place. HOME is the tab and group page under it.
    /** P16.6: Storage opens from Photos' ⋮ or the Vault tab. */
    var storageBack by mutableStateOf(Page.HOME)
        private set

    /** P19.4: Recovery words, from home (the Vault tab's group or the Photos card) or the backup page (P19.5). */
    var wordsBack by mutableStateOf(Page.HOME)
        private set

    /** P16.2: Recently deleted opens from the gallery's ⋮ and from Storage. */
    var deletedBack by mutableStateOf(Page.HOME)
        private set

    /** P15.2: the duress setup returns home (the Vault tab's Privacy page), or to the duress page after a change from there. */
    var duressBack by mutableStateOf(Page.HOME)
        private set

    /** The whole screen to show now. Reads [version], so a lock or an unlock is seen. */
    val screen: AppScreen
        get() {
            version
            // As before P33.7, the host is asked only what the choice still needs: Android's vaultExists() reads the
            // disk, so it is not asked while unlocked, and the share question only when a vault exists.
            val upgradingNow = upgrading != null
            val unlocked = !upgradingNow && host.isUnlocked()
            val exists = !upgradingNow && !unlocked && host.vaultExists()
            return appScreen(
                upgrading = upgradingNow,
                unlocked = unlocked,
                restoredShown = home.restored != null,
                vaultExists = exists,
                lockedShareShown = exists && host.lockedShareShown(),
                repairing = repairReason != null,
                restoring = restoring,
                hasFilePicker = host.hasFilePicker,
            )
        }

    /** Hears every lock until the answer is called. [first] runs inside every lock too, before the model clears. */
    fun attach(first: () -> Unit = {}): () -> Unit = host.addLockListener {
        first()
        locked()
    }

    /** The vault locked: everything above goes, in one frame. */
    fun locked() {
        lateNotices.lockedOver(notice)
        notice = null
        proCards.clear()
        // "Don't erase your other phone yet", not read before the lock, is said at this area's next unlock.
        lateNotices.holdUnread(home.restored)
        // P21.3: back to Photos, with no page and no group page, in the same frame (DESIGN principle 3).
        home.locked()
        decoyMayBeLost = false
        askFingerprintBack = false
        askTrialEnd = false
        askCapturePro = false
        homeInUse = false
        version++
    }

    /** Something changed the vault's state (made, erased, a restore found one): [screen] is chosen again. */
    fun refresh() {
        version++
    }

    /**
     * Something of the area [from] was lost at a lock and is said after it: now only if that area is the one open,
     * otherwise when it next opens. Never in another vault, so a decoy cannot tell that there is a real one.
     */
    internal fun sayLate(from: Int, text: String?) {
        if (lateNotices.showsNow(from, host.openArea(), text)) notice = lateNotices.asShown(from, text, up = notice)
    }

    /** A vault was opened, by an unlock, a repair, an upgrade or a restore: the notice, the cards, then the hand-over. */
    fun opened(vault: UnlockedVaultV2, message: String?) {
        // A lock clears the notice, so one still here was set while locked: a phone-camera
        // photo deleted because the vault locked (P8.6). It is shown now.
        // P17.2, plan E7 (review M2): what came in while locked is said too, never instead of the other.
        // F7: Android closed the app while the phone's camera was open, so that shot never came back. Said once.
        val cutShort = if (host.takePhoneCameraCutShort()) PHONE_CAMERA_CUT_SHORT else null
        // Phase 11 §6.1: before the vault is handed over, so the history pass sees the switch already off.
        val proOff = runCatching { host.proDowngrade() }.getOrNull()
        // §6.3: the trial's last day is a line here; its end is a sheet over the vault.
        val trial = runCatching { host.proAtUnlock() }.getOrNull()
        // P27.7 (S4): neither goes into the unlock notice any more: they are cards on Photos. The once-only bits
        // (`lastDayNoticeSeen`, `turnedOffSeen`) were set by the two calls above, exactly once as before.
        proCards.set(lastDay = trial?.lastDay == true, off = proOff?.split("\n").orEmpty(), ended = trial?.trialEnded == true)
        // P36.11: in the new look the end is a card on Photos, not a sheet over it.
        askTrialEnd = trial?.trialEnded == true && !host.trialEndIsCard
        // P24.5: the trial-end sheet says it already; this one is for a shortcut opened after that.
        askCapturePro = host.takeProAfterUnlock() && !askTrialEnd
        notice = unlockNotice(
            message,
            listOfNotNull(notice, lateNotices.take(vault.area), cutShort).joinToString("\n").ifEmpty { null },
            addedWhileLocked(vault),
        )
        repairReason = null
        // P17.5 fix round C1: the unlock's time is taken here, once, at hand-over (the history pass records it once).
        runCatching { vault.armUnlockNote(host.nowMillis()) }
        host.vaultReady(vault)
        version++
    }

    /** P14.7: a v1 vault opened; it is upgraded before anything else. */
    fun upgrade(v1: com.cairnlabs.core.engine.UnlockedVault, secret: com.cairnlabs.core.crypto.SecretBytes) {
        upgrading = host.newUpgradeFlow(
            v1, secret,
            onDone = { vault -> upgrading = null; opened(vault, UPGRADED) },
            onStopped = { upgrading = null; repairReason = null; version++ },
        )
    }

    /** The unlock screen opened the vault. */
    fun unlocked(vault: UnlockedVaultV2, biometricOff: Boolean) {
        opened(vault, if (biometricOff) BIOMETRIC_OFF else null)
        // P15.3: only after a pattern or PIN unlock (this callback also serves the fingerprint, which
        // is off while a lockdown waits), and only in an area that still holds a fingerprint hash.
        askFingerprintBack = !biometricOff && host.shouldAskFingerprintBack(vault)
    }

    /** "Forgot" or a damaged vault on the unlock screen: the repair screen. */
    fun repair(reason: RepairReason) {
        repairReason = reason
    }

    fun repairCancelled() {
        repairReason = null
    }

    /** The repair or reset for [reason] (the one the repair screen was shown for) worked. */
    fun repaired(reason: RepairReason, result: RepairResultV2) {
        opened(result.vault, repairNotice(reason, result, host.unlockKind(), findsLostDecoy = host.findsLostDecoy))
        decoyMayBeLost = result.rebuiltIndex && host.findsLostDecoy
    }

    /** The auto-wipe erased the vault after too many wrong tries (P9). */
    fun erased() {
        notice = ERASED
        lateNotices.clear()
        version++
    }

    /** The first-run screen's "Restore from a backup", and its way back. */
    fun startRestore() {
        notice = null
        restoring = true
    }

    fun restoreCancelled() {
        restoring = false
    }

    /** A vault appeared while the restore was being chosen. */
    fun restoreFoundVault() {
        restoring = false
        version++
    }

    /** §26.12: a restore could not remove the other phone, and the sync of this opening could not either ([stays]); said until one could. */
    fun otherPhone(stays: Boolean) {
        notice = withOtherPhone(notice, stays)
    }

    /** [filesComing]: what was chosen of what comes after the restore (docs/PLAN_CLOUD_3.md, 3.13); null: nothing was asked. */
    fun restored(result: com.cairnlabs.core.engine.upgrade.RestoreResultV2, filesComing: Boolean? = null) {
        restoring = false
        // P18.9 M1: timers already past in the backup were moved a day ahead by the restore itself, on
        // disk with the vault (P12.3c case 1.6); the notice says how many.
        // P21.33: the "Everything's back." page first; the notice only says what was left out.
        // docs/PLAN_CLOUD_3.md, 3.13: after a choice of what comes, the vault opens at once.
        home.restored = if (filesComing != null) null else com.cairnlabs.core.ui.restoredSummary(result.vault, result.skippedItems.size, result.backupCreatedAt, result.notAllRead)
            .also { it.otherPhoneStays = result.otherPhoneStays }
        home.downloads.restored = filesComing == true
        val leftOut = if (result.skippedItems.isEmpty() && !result.notAllRead) null else com.cairnlabs.core.ui.restoreNotice(result)
        opened(
            result.vault,
            if (result.postponedTimers > 0) com.cairnlabs.core.gallery.Timers.withPostponed(leftOut, result.postponedTimers) else leftOut,
        )
    }

    /** Setup's line: this notice, else a share waiting for a vault (P9.2), else the share's own notice. */
    val setupNotice: String?
        get() = notice
            ?: (if (host.incomingWaiting()) com.cairnlabs.core.imports.IncomingShare.setupNote(host.incomingCount()) else null)
            ?: host.incomingNotice()

    /** Photos' notice card: this notice, else a share of only text that came while open (P16.5 final review). */
    val homeNotice: String? get() = notice ?: host.incomingNotice()

    fun dismissHomeNotice() {
        notice = null
        host.dismissIncomingNotice()
    }

    /** Setup is finished (its pages are gone): the new vault is chosen. */
    fun setupFinished() {
        notice = null
        version++
    }

    /** Setup made the vault, before it is opened; [picks] is what "What will you keep here?" had ticked. */
    fun created(picks: Set<com.cairnlabs.core.setup.KeepPick>) {
        // P23.6: a new vault starts Get started afresh.
        host.resetGuide()
        // P24.2: memory only, gone with the first lock.
        home.picks = picks
        // P24.5: the first capture says once where it went (the camera's proof line).
        home.firstShotProof = true
        home.ready = true
    }

    /**
     * Once, as the unlocked home first appears: P31.9's camera straight after setup (not over a share waiting to be
     * saved), then the Scan (P23.3) and Record (P23.4) shortcuts refused while locked, in that order.
     */
    fun homeAppeared() {
        if (home.ready) {
            home.picks = emptySet()
            if (host.incomingWaiting()) {
                home.ready = false
            } else {
                home.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
                home.firstAction = com.cairnlabs.core.ui.FirstAction.CAMERA
            }
        }
        if (host.takeScanAfterUnlock()) {
            home.openTab(com.cairnlabs.core.ui.VaultTab.FILES)
            home.firstAction = com.cairnlabs.core.ui.FirstAction.SCAN
        }
        if (host.takeRecordAfterUnlock()) {
            home.openTab(com.cairnlabs.core.ui.VaultTab.AUDIO)
            home.firstAction = com.cairnlabs.core.ui.FirstAction.RECORD
        }
    }

    /** P31.9: the first camera after setup ended; its note, if any, goes on Photos. */
    fun firstCameraDone(end: FirstCameraEnd?) = firstCameraDone(end) { null }

    /** P36.10: the same, with the pages [startPages] says come first (Ember); null: none, and the note is said now. */
    internal fun firstCameraDone(end: FirstCameraEnd?, startPages: () -> com.cairnlabs.core.ui.StartPages?) {
        if (home.ready) {
            home.ready = false
            if (end?.saved == true) home.firstShotProof = false
            home.start = startPages()
            if (home.start == null && !host.startPagesElsewhere) end?.note?.let { notice = it }
        }
    }

    /** P36.10: the start pages are done: Photos, or the scan whose Open was tapped, and the note about moving photos in. */
    fun startPagesDone() {
        val start = home.start ?: return
        home.start = null
        if (start.openAfter) home.firstAction = com.cairnlabs.core.ui.FirstAction.OPEN_SCAN
        if (host.startPagesElsewhere) {
            // A scan's Files tab came up behind the page: Continue goes to Photos, unless its Open was tapped.
            if (!start.openAfter) home.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
            return
        }
        notice = notice ?: FirstCameraEnd.NOTHING.note
    }

    // The pages. Each records where its Back goes, then opens.

    fun openPage(page: Page) {
        home.page = page
    }

    /** From Photos' ⋮ or the Vault tab ([Page.HOME]), or from Recently deleted's way in. */
    fun openStorage(from: Page = Page.HOME) {
        storageBack = from.takeIf { it != Page.STORAGE } ?: Page.HOME
        home.page = Page.STORAGE
    }

    fun leaveStorage() {
        home.page = storageBack
    }

    fun openRecentlyDeleted(from: Page) {
        deletedBack = from
        home.page = Page.RECENTLY_DELETED
    }

    fun leaveRecentlyDeleted() {
        home.page = deletedBack
    }

    fun openRecoveryWords(from: Page) {
        wordsBack = from
        home.page = Page.RECOVERY_WORDS
    }

    fun leaveRecoveryWords() {
        home.page = wordsBack
    }

    /** The "Decoy vault" row; a decoy's decoy goes nowhere (its row says so). */
    fun openDecoy(status: com.cairnlabs.core.protection.DecoyStatus) {
        decoyPage(status)?.takeIf { it != Page.DECOY_FIND || host.findsLostDecoy }?.let { home.page = it }
    }

    /** The "Duress PIN" row; with no decoy it goes nowhere (its row says so). */
    fun openDuress(status: com.cairnlabs.core.protection.DuressStatus) {
        duressPage(status)?.let {
            duressBack = Page.HOME
            home.page = it
        }
    }

    /** "Change" on the duress page: its setup, which then returns there. */
    fun changeDuress() {
        duressBack = Page.DURESS
        home.page = Page.DURESS_SETUP
    }

    fun leaveDuressSetup() {
        home.page = duressBack
    }

    /** P27.6 (S15): "Open my vault" on the restore's page, then one of its two offers, or neither. */
    fun leaveRestored(then: Page? = null, group: com.cairnlabs.core.ui.VaultGroup? = null) {
        home.restored = null
        if (group != null) home.openGroup(group)
        if (then != null) home.page = then
    }

    // The questions after an unlock, each once, after any other, and never over a waiting share or the first-run pages.

    private val sheetMayShow: Boolean
        get() = !askFingerprintBack && host.isUnlocked() && !host.incomingWaiting() && !home.ready && home.start == null && home.restored == null

    /** Step 4, §26.7: the question about a removed phone may come by itself: after every question above, answered or not yet due. */
    val backupQuestionMayShow: Boolean get() = sheetMayShow && !askTrialEnd && !askCapturePro && !proCards.showLastDay

    /** Phase 11 §6.3: the trial-end sheet. */
    val trialEndDue: Boolean get() = askTrialEnd && sheetMayShow

    fun trialEndAnswered() {
        askTrialEnd = false
        host.proTrialEndSeen()
    }

    /**
     * P36.11 (Ember): the day before the trial ends, one page, once (the unlock marked it as said). It waits as the sheet
     * above does; a lock takes it, and [proCards] forgets it.
     */
    val lastDayDue: Boolean get() = proCards.showLastDay && !askCapturePro && sheetMayShow

    /** P24.5: after Open the app on a shortcut opened without Pro. */
    val captureProDue: Boolean get() = askCapturePro && sheetMayShow

    fun captureProAnswered() {
        askCapturePro = false
    }

    /** P15.3: the lockdown's question. */
    val fingerprintBackDue: Boolean get() = askFingerprintBack && host.isUnlocked()

    fun fingerprintBackAnswered(result: com.cairnlabs.core.unlock.FingerprintSetup?) {
        askFingerprintBack = false
        // Not after a lock: the notice would wait for the next unlock, which may be a decoy's (review M3).
        if (result == com.cairnlabs.core.unlock.FingerprintSetup.FAILED && host.isUnlocked()) notice = FINGERPRINT_NOT_ON
    }
}

/** The unlocked app's pages. HOME is the tabs ([HomeNav.tab]); Settings became the Vault tab in P21.3. */
enum class Page { HOME, CHANGE_SECRET, STORAGE, RECENTLY_DELETED, AUTO_BACKUP, DRIVE_BACKUPS, DECOY_SETUP, DECOY, DECOY_FIND, DURESS_SETUP, DURESS, DISGUISE, HISTORY, RECOVERY_WORDS, SMART_INTRO, CATEGORIES, PEOPLE, SMART_DOWNLOADS }

/**
 * P21.3: where the unlocked app is, as one stack: a [page] over the home tabs, the home [tab], and the Vault tab's
 * open [group] page. A page keeps the tab and group under it, so leaving it returns to where it was opened. A lock
 * ([locked]) clears all three together, in the frame the lock is seen (DESIGN principle 3).
 */
class HomeNav internal constructor(
    /**
     * The new look (Owner 2026-12-27): the Vault tab is a menu under the tabs' page ([menu]) instead of a tab. [VaultTab.VAULT]
     * is then only where an open [group] page stands, so it is never shown without one.
     */
    private val leftMenu: Boolean = false,
) {
    var page by mutableStateOf(Page.HOME)

    /** docs/PLAN_CLOUD_3.md, 3.14: what the screens remember of the downloads, until the lock. */
    internal val downloads = com.cairnlabs.core.ui.DownloadNotes()

    /**
     * The left menu is open over [tab]; it stays so under a page or a [group] page its rows open, and Back returns to it.
     * Always false in the old look.
     */
    var menu by mutableStateOf(false)
        private set
    var tab by mutableStateOf(com.cairnlabs.core.ui.VaultTab.PHOTOS)
        private set
    private var shownGroup by mutableStateOf<com.cairnlabs.core.ui.VaultGroup?>(null)

    // The tab the open group page was opened from when that was not the Vault tab ([openSmart], or any with the left menu);
    // [leaveGroup] returns there.
    private var groupFrom: com.cairnlabs.core.ui.VaultTab? = null

    /** The Vault tab's open group page. Another one, or none, forgets where the last was opened from. */
    var group: com.cairnlabs.core.ui.VaultGroup?
        get() = shownGroup
        set(value) {
            // Another page chosen: Back does not lead to that photo any more.
            lists.photoLeft = null
            if (leftMenu) {
                // None: the list itself, as before one of its rows opens a page beside it.
                if (value == null) { closeGroup(); menu = true } else openGroup(value)
                return
            }
            if (value != shownGroup) groupFrom = null
            shownGroup = value
        }

    /** P33.22: Get Started asked for the recovery words page of a Vault tab the host draws itself, until it has opened. */
    var wordsAsked by mutableStateOf(false)

    /** P31.9: setup just made the vault and its first camera is due or open, until it ends or a lock. */
    var ready by mutableStateOf(false)

    /** P36.10 (Ember): the pages between the first camera and Photos, while they are up. A lock ends them for good. */
    internal var start by mutableStateOf<com.cairnlabs.core.ui.StartPages?>(null)

    /**
     * P24.5 (plan F3.7): the vault camera's first capture after setup says "Not in your gallery. Not in your cloud."
     * once. Memory only; shown, or a lock, clears it. (The post-setup shortcuts page of P23.5 is gone: the shortcut
     * is offered before the vault exists, on setup's sheet.)
     */
    var firstShotProof by mutableStateOf(false)

    /**
     * P24.2: what setup's "What will you keep here?" had ticked, for the Ready screen; empty otherwise. Memory only (not
     * saved state, not a file), cleared by a lock.
     */
    var picks by mutableStateOf<Set<com.cairnlabs.core.setup.KeepPick>>(emptySet())

    /** P21.33: "Everything's back." after a restore, until "Open my vault" or a lock. */
    var restored by mutableStateOf<com.cairnlabs.core.ui.RestoredSummary?>(null)

    /** P21.33: a "Start here" row of the Ready screen, done once the gallery is up. */
    var firstAction by mutableStateOf<com.cairnlabs.core.ui.FirstAction?>(null)

    /** P24.4: the starter folder a Ready scan goes into (memory only, cleared by a lock and once used). */
    var firstFolder by mutableStateOf<com.cairnlabs.core.files.StarterFolder?>(null)

    /** Counts the syncs that changed something, so that a page beside the gallery reads the vault again too (Recently deleted). */
    var synced by mutableIntStateOf(0)

    /** P22 B2: where each tab's list is scrolled to, until a lock. */
    var lists = com.cairnlabs.core.ui.ListPlaces()
        private set

    /** Set and shown by nothing since 2026-12-28 (Owner: a half-made decoy says nothing). Left for [LeftMenuTest], until Owner says that both may go. */
    var decoyNotice by mutableStateOf<String?>(null)

    /** A tab in the bottom bar. Leaving the Vault tab closes its group page. With the left menu, [VaultTab.VAULT] opens that. */
    fun openTab(tab: com.cairnlabs.core.ui.VaultTab) {
        decoyNotice = null
        lists.photoLeft = null
        if (leftMenu) {
            closeGroup()
            menu = tab == com.cairnlabs.core.ui.VaultTab.VAULT
            if (!menu) this.tab = tab
            return
        }
        this.tab = tab
        if (tab != com.cairnlabs.core.ui.VaultTab.VAULT) group = null
        wordsAsked = false
    }

    /** The recovery words page inside the Vault tab, where the host draws that tab itself (iPhone). */
    fun askForWords() {
        page = Page.HOME
        openTab(com.cairnlabs.core.ui.VaultTab.VAULT)
        group = null
        wordsAsked = true
    }

    /** A tap on the page beside the left menu, a finger to the left, or Back: the tab it lies over again. */
    fun closeMenu() {
        decoyNotice = null
        lists.photoLeft = null
        closeGroup()
        menu = false
    }

    /** With the left menu: no group page, and the tab that one was opened over. */
    private fun closeGroup() {
        if (!leftMenu) return
        if (tab == com.cairnlabs.core.ui.VaultTab.VAULT) tab = groupFrom ?: com.cairnlabs.core.ui.VaultTab.PHOTOS
        groupFrom = null
        shownGroup = null
    }

    /**
     * A Vault group page, from anywhere (the upgrade's "turn fingerprint back on" opens Unlock and lock). With the left menu,
     * Back from it is the menu, over the tab it was opened from; the page that is open already goes back as it did.
     */
    fun openGroup(group: com.cairnlabs.core.ui.VaultGroup) {
        page = Page.HOME
        if (leftMenu) {
            if (tab != com.cairnlabs.core.ui.VaultTab.VAULT) groupFrom = tab
            tab = com.cairnlabs.core.ui.VaultTab.VAULT
            if (group != shownGroup) menu = true
            shownGroup = group
            return
        }
        tab = com.cairnlabs.core.ui.VaultTab.VAULT
        this.group = group
    }

    /**
     * Smart features from a search, or from its first page: Back returns to the tab the search is on, not the Vault tab. Opened
     * from the left menu (its first page too), Back is the menu.
     */
    fun openSmart() {
        val from = tab.takeIf { it != com.cairnlabs.core.ui.VaultTab.VAULT }
        val overMenu = menu
        openGroup(com.cairnlabs.core.ui.VaultGroup.SMART)
        if (leftMenu) menu = overMenu
        if (from != null) groupFrom = from
    }

    /** Back or the arrow on a group page: the Vault tab or the left menu, or the tab it was opened from ([openSmart]). */
    fun leaveGroup() {
        if (leftMenu) {
            closeGroup()
            return
        }
        val to = groupFrom
        group = null
        if (to != null) openTab(to)
    }

    /** Back or the arrow on a page: the tab and group page it was opened from. */
    fun leavePage() {
        page = Page.HOME
    }

    // Where People was opened from, and the page and group whose photos are shown in Photos ([showFound]).
    private var peopleFrom = Page.HOME
    private var foundFrom: Found? = null

    private class Found(val page: Page, val group: com.cairnlabs.core.ui.VaultGroup?, val groupFrom: com.cairnlabs.core.ui.VaultTab?, val menu: Boolean)

    /** People, from Smart features ([from] HOME) or from Categories; its Back returns there. */
    fun openPeople(from: Page) {
        peopleFrom = from
        page = Page.PEOPLE
    }

    fun leavePeople() {
        page = peopleFrom
    }

    /** A category's or a person's photos, in Photos; [backToFound] returns to the page they were opened from. */
    fun showFound() {
        foundFrom = Found(page, group, groupFrom, menu)
        page = Page.HOME
        openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
    }

    /**
     * Back from those photos (Owner 2026-12-26: Back from a category must not lose Smart features): Categories or People
     * again, over the group it was opened from. Nothing after a lock, or a second time.
     */
    fun backToFound() {
        val from = foundFrom ?: return
        foundFrom = null
        if (from.group != null) {
            openGroup(from.group)
            groupFrom = from.groupFrom
        }
        menu = from.menu
        page = from.page
    }

    /** The vault locked: Photos, nothing over it. */
    fun locked() {
        page = Page.HOME
        peopleFrom = Page.HOME
        foundFrom = null
        tab = com.cairnlabs.core.ui.VaultTab.PHOTOS
        group = null
        // After it: no group is the menu's list.
        menu = false
        decoyNotice = null
        wordsAsked = false
        ready = false
        start = null
        firstShotProof = false
        picks = emptySet()
        restored = null
        downloads.clear()
        firstFolder = null
        firstAction = null
        lists = com.cairnlabs.core.ui.ListPlaces()
    }
}

/** What Back does on the home tabs (P21.3; SCREEN_MAP §4). */
internal enum class HomeBack { CLOSE_GROUP, CLOSE_MENU, CLOSE_SEARCH, CLOSE_FOLDER, CLOSE_ALBUM, CLEAR_SELECTION, TO_PHOTOS, LEAVE }

/**
 * Back on the home tabs, nothing open over them: a Vault group page goes to the Vault tab (or the left menu), and the
 * Vault tab to Photos. The left menu closes first. Elsewhere an open search closes first, then a folder (Files) or an album (Photos), then any tab but
 * Photos goes to Photos, and Photos leaves the app.
 */
internal fun homeBack(
    tab: com.cairnlabs.core.ui.VaultTab,
    groupOpen: Boolean,
    searchOpen: Boolean,
    inFolder: Boolean,
    inAlbum: Boolean,
    selecting: Boolean = false,
    menuOpen: Boolean = false,
): HomeBack = when {
    tab == com.cairnlabs.core.ui.VaultTab.VAULT -> if (groupOpen) HomeBack.CLOSE_GROUP else HomeBack.TO_PHOTOS
    menuOpen -> HomeBack.CLOSE_MENU
    // P22.14: a Photos selection clears before anything else (Files has its own handler).
    tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && selecting -> HomeBack.CLEAR_SELECTION
    searchOpen -> HomeBack.CLOSE_SEARCH
    tab == com.cairnlabs.core.ui.VaultTab.FILES && inFolder -> HomeBack.CLOSE_FOLDER
    tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && inAlbum -> HomeBack.CLOSE_ALBUM
    tab == com.cairnlabs.core.ui.VaultTab.PHOTOS -> HomeBack.LEAVE
    else -> HomeBack.TO_PHOTOS
}

/** Where the "Decoy vault" row leads (P15.1); null: nowhere (a decoy's decoy, which only says so). */
internal fun decoyPage(status: com.cairnlabs.core.protection.DecoyStatus): Page? = when (status) {
    com.cairnlabs.core.protection.DecoyStatus.NONE -> Page.DECOY_SETUP
    com.cairnlabs.core.protection.DecoyStatus.ON -> Page.DECOY
    com.cairnlabs.core.protection.DecoyStatus.MAY_BE_LOST -> Page.DECOY_FIND
    com.cairnlabs.core.protection.DecoyStatus.CANT -> null
}

/** Where the "Duress PIN" row leads (P15.2); null: nowhere (no decoy here, which the row says). */
internal fun duressPage(status: com.cairnlabs.core.protection.DuressStatus): Page? = when (status) {
    com.cairnlabs.core.protection.DuressStatus.OFF -> Page.DURESS_SETUP
    com.cairnlabs.core.protection.DuressStatus.ON -> Page.DURESS
    com.cairnlabs.core.protection.DuressStatus.NEEDS_DECOY -> null
}

/**
 * P17.2, plan E7: after an unlock whose fold-in took captures in, Photos says so once, with its close button and no
 * other action. Null when nothing came in. Marks the count as shown.
 */
internal fun addedWhileLocked(vault: UnlockedVaultV2): String? {
    val n = vault.foldedIn
    if (n <= 0) return null
    vault.foldedInNoticeShown()
    return addedWhileLockedText(n)
}

/**
 * The notice after an unlock (review M2): a notice set while locked (P8.6: a phone-camera photo lost to the lock),
 * the unlock's own message, then E7's count, as one card, one under the other. Nothing is dropped. Null when there is nothing to say.
 */
internal fun unlockNotice(message: String?, earlier: String?, added: String?): String? =
    listOfNotNull(earlier, message, added).distinct().joinToString("\n").ifEmpty { null }

/**
 * F7 (P21 phone check): the app was closed while the phone's camera was open, so nothing taken there was saved. With
 * camera access allowed "Only this time", Android does this after about a minute away. "Any", since the owner may
 * have taken nothing (P21.16).
 */
internal const val PHONE_CAMERA_CUT_SHORT: String =
    "Android closed $VAULT_APP_NAME while the phone's camera was open, so any photo or video taken there was deleted, not saved. " +
        "If camera access is allowed only this time, choose \"While using the app\" in the phone's settings."

internal fun addedWhileLockedText(n: Int): String =
    if (n == 1) "1 item was added while the vault was locked." else "$n items were added while the vault was locked."

internal const val UPGRADED =
    "Your vault was upgraded. Everything is here, and your pattern or PIN is the same."

internal const val ERASED =
    "The vault on this phone was erased after ${com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES} wrong attempts in a row, " +
        "as its settings asked. Only a backup can bring its photos back."

/** After "Yes" to the lockdown question, when the prompt could not turn it on (P15.3). */
internal val FINGERPRINT_NOT_ON get() = "${com.cairnlabs.core.unlock.BiometricWords.now.unlock} could not be turned on. You can try again in ${com.cairnlabs.core.ui.SettingsPlaces.lock}."

internal val BIOMETRIC_OFF get() =
    "${com.cairnlabs.core.unlock.BiometricWords.now.unlock} was turned off because ${com.cairnlabs.core.unlock.BiometricWords.now.whatChanged} changed. " +
        "You can turn it on again in ${com.cairnlabs.core.ui.SettingsPlaces.lock}."

/** What a reset or repair did, said once on the home screen. */
internal fun repairNotice(
    reason: RepairReason, result: RepairResultV2, kind: com.cairnlabs.core.unlock.UnlockKind? = null, findsLostDecoy: Boolean = true,
): String = buildString {
    // P27.4 (S14): says which one was set, when the flow knows.
    val what = when (kind) {
        com.cairnlabs.core.unlock.UnlockKind.PIN -> "PIN"
        com.cairnlabs.core.unlock.UnlockKind.PATTERN -> "pattern"
        null -> "pattern or PIN"
    }
    append(if (reason == RepairReason.FORGOT || reason == RepairReason.KEY_GONE) "Your new $what is set." else "The vault was repaired.")
    val adopted = result.adoptedItems.size
    val dropped = result.droppedItems.size
    if (result.rebuiltIndex) {
        append(" Its index was rebuilt from the photo files.")
        // P15.1, spec §10.4: the offer lasts until the vault locks. Said in every area alike.
        if (findsLostDecoy) append(" If it had a decoy vault, take it back in ${com.cairnlabs.core.ui.SettingsPlaces.disguise} before the vault locks.")
    }
    if (adopted > 0) {
        append(" $adopted ${if (adopted == 1) "item was" else "items were"} taken back in without albums, dates or thumbnails.")
    }
    if (dropped > 0) {
        append(" $dropped ${if (dropped == 1) "item that could not be opened was" else "items that could not be opened were"} left out.")
    }
}
