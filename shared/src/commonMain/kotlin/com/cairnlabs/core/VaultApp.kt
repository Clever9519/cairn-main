package com.cairnlabs.core

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.ui.AutoWipeRow
import com.cairnlabs.core.ui.CameraScreen
import com.cairnlabs.core.ui.DialogAction
import com.cairnlabs.core.ui.DialogStyle
import com.cairnlabs.core.ui.ScanScreen
import com.cairnlabs.core.ui.ChangeSecretScreen
import com.cairnlabs.core.ui.UpgradeScreen
import com.cairnlabs.core.ui.FingerprintRow
import com.cairnlabs.core.ui.GalleryScreen
import com.cairnlabs.core.ui.SettingsScreen
import com.cairnlabs.core.ui.RepairScreen
import com.cairnlabs.core.ui.SetupScreen
import com.cairnlabs.core.ui.UnlockScreen
import com.cairnlabs.core.ui.VaultDialog
import com.cairnlabs.core.ui.ViewerScreen
import com.cairnlabs.core.ui.BusyRing
import com.cairnlabs.core.ui.arriveZoom
import com.cairnlabs.core.ui.ember.emberBesideRail
import com.cairnlabs.core.ui.ember.emberDarkPanel
import com.cairnlabs.core.ui.ember.emberPageSide
import com.cairnlabs.core.ui.ember.emberRetractFrom
import com.cairnlabs.core.ui.ember.emberReveal
import com.cairnlabs.core.ui.ember.emberUnder
import com.cairnlabs.core.ui.theme.VaultTheme
import com.cairnlabs.core.unlock.RepairReason
import kotlinx.coroutines.launch

/**
 * The name shown to the user. Kept in commonMain so the Android app and a future
 * iOS app cannot drift apart on it.
 */
const val VAULT_APP_NAME: String = "Cairn"

/** The fingerprint prompt's title: no app name, so it holds under any disguise (P21 review, question 24). */
const val FINGERPRINT_PROMPT_TITLE: String = "Unlock"

/** P23.6: how long the open Get started shows its last tick before it goes for good. */
private const val GUIDE_LAST_TICK_MS = 700L

/**
 * Root composable. Lives in commonMain so the whole UI is shared from the start;
 * androidApp only hosts it.
 *
 * Picks the screen from the vault's state: no vault → first-run setup (P5.2);
 * unlocked → home; locked → the unlock screen, or the recovery-phrase reset
 * once it is asked for (P5.3).
 */
@Composable
fun VaultApp(
    host: AppHost,
    /** P33.9: the iPhone passes the navigation its SwiftUI screens share; Android passes none and gets its own. */
    nav: AppNav? = null,
    /** P33.9: the screens another layer draws (the iPhone's SwiftUI first-run screens): nothing is drawn for them here. */
    drawnElsewhere: Set<AppScreen> = emptySet(),
    /** P33.10: the iPhone draws the Photos tab in SwiftUI; the Compose gallery then draws nothing for that tab. */
    tabsElsewhere: Set<com.cairnlabs.core.ui.VaultTab> = emptySet(),
) {
    // P15.5: every PIN pad asks the install's settings, each time it is shown or must draw a new order.
    val shuffleKeypad = remember(host) { { host.settings().shuffleKeypad } }
    // P33.7: the navigation, what a lock clears and what follows an unlock, in one shared model (AppNav.kt).
    val app = remember(host, nav) { nav ?: AppNav(AppNavHost.forHost(host)) }
    val window = remember { com.cairnlabs.core.ui.ember.EmberWindow() }
    androidx.compose.runtime.CompositionLocalProvider(
        com.cairnlabs.core.ui.LocalShuffleKeypad provides shuffleKeypad,
        com.cairnlabs.core.ui.LocalPro provides host.proPaywall,
        // P27.7 (S4): the trial's last day and "Pro features are now off", as cards on Photos; memory only, cleared by a lock.
        com.cairnlabs.core.ui.LocalProCards provides app.proCards,
        com.cairnlabs.core.ui.ember.LocalEmberWindow provides window,
    ) {
        VaultAppContent(host, app, drawnElsewhere, tabsElsewhere)
    }
}

@Composable
private fun VaultAppContent(host: AppHost, app: AppNav, drawnElsewhere: Set<AppScreen> = emptySet(), tabsElsewhere: Set<com.cairnlabs.core.ui.VaultTab> = emptySet()) {
    // P21.3: the page, the home tab and the Vault group page, together, so a lock clears them in one frame.
    val nav = app.home
    var page by nav::page
    // P10.7g: one automatic-backup model per open vault, shared by the Vault tab's rows and its page. It is
    // made again whenever the lock state changes (version), so a locked vault leaves none behind.
    val autoBackup = remember(app.version) {
        if (host.isUnlocked()) host.openVault()?.let { host.newAutoBackup(it) } else null
    }
    // P36.4: every picture a moving page leaves behind (Ember). A lock takes them all inside the lock itself, before
    // anything is drawn again.
    val pictures = remember { com.cairnlabs.core.ui.ember.EmberPictures() }
    // P36.14: the Lock button beside an open note covers the app, saves the note, then locks.
    val lockScope = androidx.compose.runtime.rememberCoroutineScope()
    val lockBeside = remember(host) {
        com.cairnlabs.core.ui.LockBeside(host::lockNow) { ms, then -> lockScope.launch { kotlinx.coroutines.delay(ms); then() } }
    }
    // A lock clears the model's notice, cards, pages and questions (AppNav.locked), in the frame it is seen.
    DisposableEffect(app) {
        val remove = app.attach {
            pictures.locked()
            lockBeside.locked()
        }
        onDispose { remove() }
    }

    // Ember (Android only): the person's Light / Dark / System choice; null elsewhere, which follows the phone.
    val appearance = com.cairnlabs.core.ui.ember.rememberAppearance(host)

    // Bar icons follow the theme, except over the camera and viewer, which are always dark (P8.2).
    val dark = isSystemInDarkTheme().let { phone -> appearance?.dark(phone) ?: phone }
    var darkOverlay by remember { mutableStateOf(false) }
    // Phase 31: the welcome's Ember and cream grounds take dark bar icons in either theme.
    var welcomeUp by remember { mutableStateOf(false) }
    val lightBars = welcomeUp || (!dark && !darkOverlay)
    SideEffect { host.setLightSystemBars(lightBars) }

    com.cairnlabs.core.ui.ember.EmberRoot(appearance) {
    VaultTheme(dark = dark, font = host.brandFont) {
        // safeDrawingPadding: the app draws edge to edge, so keep clear of the bars and cutout.
        val window = com.cairnlabs.core.ui.ember.LocalEmberWindow.current
        Surface(modifier = Modifier.fillMaxSize().onSizeChanged { window?.width = it.width }) {
            val content = Modifier.safeDrawingPadding()
            val screen = app.screen // reads app.version, so a lock or an unlock re-runs the choice
            // P36.14: nothing else is drawn, the questions below included, from the tap on Lock until the vault has locked.
            if (lockBeside.up && host.isUnlocked()) {
                com.cairnlabs.core.ui.LockCover(host)
                return@Surface
            }
            // P33.9: a screen the iPhone draws in SwiftUI is not drawn here too (its flow would be made twice).
            if (screen !in drawnElsewhere) when (screen) {
                AppScreen.UPGRADE -> {
                    val upgrade = app.upgrading!!
                    UpgradeScreen(
                        upgrade, host.background, host::setKeepScreenOn,
                        onTurnOnFingerprint = if (upgrade.fingerprintWasOn) ({ nav.openGroup(com.cairnlabs.core.ui.VaultGroup.LOCK) }) else null,
                        modifier = content,
                    )
                }
                // P21.33: once, right after a restore (Onboarding v3 "Everything's back."); a lock clears it.
                AppScreen.RESTORED -> com.cairnlabs.core.ui.RestoredScreen(
                    summary = nav.restored!!,
                    onOpen = { app.leaveRestored() },
                    modifier = content,
                    // P27.6 (S15): after "Open my vault" these go to Unlock and lock and Automatic backup.
                    onTurnOnFingerprint = { app.leaveRestored(group = com.cairnlabs.core.ui.VaultGroup.LOCK) },
                    onSetUpBackups = if (autoBackup != null) ({ app.leaveRestored(then = Page.AUTO_BACKUP) }) else null,
                    unlockKind = host.unlockKind(),
                )
                // P22.5 (B5): the gallery arrives whole after an unlock, the first frame only; it waits for nothing.
                AppScreen.HOME -> com.cairnlabs.core.ui.UnlockArrival { com.cairnlabs.core.ui.ember.EmberPicturesScope(pictures, host.openVault()) { FingerprintScope(host) { TimerScope(host, onSwept = { n -> app.notice = com.cairnlabs.core.gallery.Timers.withSwept(app.homeNotice, n) }) { com.cairnlabs.core.ui.GlassScope { androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalLockBeside provides lockBeside) {
                // P31.9: right after setup made the vault, straight to the camera (not over a share waiting to be
                // saved); P23.3, P23.4: the Scan and Record shortcuts, refused while locked, open their tabs once unlocked.
                LaunchedEffect(Unit) { app.homeAppeared() }
                // P22.5 (B5): a Vault page slides 24 dp in, from the side [pageSlide] says; the old page is gone at once.
                val trail = remember { com.cairnlabs.core.ui.PageTrail() }
                val slide = remember(page) { com.cairnlabs.core.ui.pageSlide(trail.last, page) }
                SideEffect { trail.last = page }
                // Ember (Android): the stage pushes both pages together, the one that was left as a picture only.
                // P36.13: the same list also stands beside the pages it opens, in a wide window (listOnly).
                val vaultSettings: @Composable (tabs: (@Composable (Modifier) -> Unit)?, pagesHeld: Boolean, listOnly: Boolean) -> Unit = { tabsBar, pagesHeld, listOnly ->
                    Settings(
                        host, Modifier,
                        group = nav.group,
                        onGroup = { page = Page.HOME; nav.group = it },
                        tabs = tabsBar,
                        pagesHeld = pagesHeld,
                        onChangeSecret = { page = Page.CHANGE_SECRET },
                        onBackup = { page = Page.AUTO_BACKUP },
                        onStorage = app::openStorage,
                        autoBackup = autoBackup,
                        onAutoBackup = { page = Page.AUTO_BACKUP },
                        decoyMayBeLost = app.decoyMayBeLost,
                        onDecoy = app::openDecoy,
                        onDuress = app::openDuress,
                        onDisguise = { page = Page.DISGUISE },
                        onHistory = { page = Page.HISTORY },
                        onRecoveryWords = { app.openRecoveryWords(from = Page.HOME) },
                        // P26.4 (M15): the tab's scroll outlives the pages its rows open.
                        tabScrollState = nav.lists.vaultTab,
                        listOnly = listOnly,
                        openRow = if (listOnly) vaultRowOf(page) ?: nav.group else null,
                    )
                }
                // P36.10: after the first camera, the proof, the shortcut and the price stand where the tabs will be. Nothing
                // of them is ever a picture under a moving page, and a lock takes them in one frame (HomeNav.locked).
                val start = nav.start
                if (start != null) StartPagesHost(
                    host, start,
                    notice = app.homeNotice,
                    onDismissNotice = app::dismissHomeNotice,
                    onLightGround = { welcomeUp = it },
                    onDone = app::startPagesDone,
                ) else com.cairnlabs.core.ui.EmberPageStage(page) { androidx.compose.runtime.key(page) { com.cairnlabs.core.ui.PageSlide(slide) { BesideTheVault(nav, vaultSettings) { when (page) {
                    // The gallery draws edge to edge and keeps clear of the bars itself (P8.3).
                    Page.HOME -> Gallery(
                        // P16.5 final review: a share of only text is said here too, if it came while open.
                        host, Modifier, notice = app.homeNotice,
                        onDismissNotice = app::dismissHomeNotice,
                        tab = nav.tab,
                        onTab = nav::openTab,
                        groupOpen = nav.group != null,
                        onCloseGroup = { nav.group = null },
                        // P21.3 (plan D3): the Vault tab, where Settings were. It is drawn inside the gallery, so moving
                        // between tabs never ends an import; the pages its rows open replace the gallery, as before.
                        vaultTab = { tabsBar, pagesHeld -> vaultSettings(tabsBar, pagesHeld, false) },
                        onStorage = { app.notice = null; app.openStorage() },
                        onRecentlyDeleted = { app.notice = null; app.openRecentlyDeleted(from = Page.HOME) },
                        onBackUpNow = { app.notice = null; page = Page.AUTO_BACKUP },
                        onOpenAutoBackup = if (autoBackup != null) ({ app.notice = null; page = Page.AUTO_BACKUP }) else null,
                        onSaveWords = { app.notice = null; app.openRecoveryWords(from = Page.HOME) },
                        autoBackup = autoBackup,
                        onDarkOverlay = { darkOverlay = it },
                        onNotice = { from, text -> if (app.lateNotices.showsNow(from, host.openVault()?.area, text)) app.notice = text },
                        phoneCameraExplained = app.phoneCameraExplained,
                        onPhoneCameraExplained = { app.phoneCameraExplained = true },
                        phoneVideoExplained = app.phoneVideoExplained,
                        onPhoneVideoExplained = { app.phoneVideoExplained = true },
                        firstAction = nav.firstAction,
                        firstFolder = nav.firstFolder,
                        onFirstActionDone = { nav.firstAction = null; nav.firstFolder = null },
                        firstShotProof = nav.firstShotProof,
                        onFirstShotProofShown = { nav.firstShotProof = false },
                        firstCamera = nav.ready,
                        onFirstCameraDone = { end -> app.firstCameraDone(end) { startPagesAfter(host, end) } },
                        lists = nav.lists,
                        tabsElsewhere = tabsElsewhere,
                    )
                    // P21.3: every page opened from the Vault tab goes back to HOME, which is the tab and group page it came
                    // from ([nav] keeps them); one opened from Photos goes back to Photos the same way.
                    Page.DISGUISE -> AppIconPage(host, content, onBack = nav::leavePage)
                    Page.HISTORY -> UnlockHistoryPage(host, content, onBack = nav::leavePage)
                    Page.DECOY_SETUP -> DecoySetup(host, content, onDone = nav::leavePage)
                    Page.DECOY -> Decoy(host, content, onBack = nav::leavePage)
                    Page.DURESS_SETUP -> DuressSetup(host, content, onDone = app::leaveDuressSetup)
                    Page.DURESS -> Duress(host, content, onChange = app::changeDuress, onBack = nav::leavePage)
                    Page.DECOY_FIND -> DecoyFind(host, content, onDone = nav::leavePage)
                    Page.AUTO_BACKUP -> AutoBackup(
                        host, autoBackup, Modifier, onBack = nav::leavePage,
                        onWords = { app.openRecoveryWords(from = Page.AUTO_BACKUP) },
                        onDriveBackups = { page = Page.DRIVE_BACKUPS },
                    )
                    // P21.32: opened from the automatic backup page only; Back returns there.
                    Page.DRIVE_BACKUPS -> DriveBackups(host, autoBackup, Modifier, onBack = { page = Page.AUTO_BACKUP })
                    Page.STORAGE -> Storage(
                        host, Modifier, onBack = app::leaveStorage,
                        onRecentlyDeleted = { app.openRecentlyDeleted(from = Page.STORAGE) },
                    )
                    Page.RECENTLY_DELETED -> RecentlyDeletedPage(host, Modifier, onBack = app::leaveRecentlyDeleted, onDarkOverlay = { darkOverlay = it })
                    Page.CHANGE_SECRET -> ChangeSecret(host, content, onDone = nav::leavePage)
                    Page.RECOVERY_WORDS -> RecoveryWords(host, content, onDone = app::leaveRecoveryWords)
                } } } } } } } } } } }
                // P17.3: another app's share while locked asks first (Save to vault, Unlock first, Cancel), in place of the unlock screen.
                AppScreen.LOCKED_SHARE -> LockedShare(host, host.lockedShare!!, content)
                AppScreen.REPAIR -> {
                    val reason = app.repairReason!!
                    Repair(
                        host, reason, content,
                        onRepaired = { app.repaired(reason, it) },
                        onCancel = app::repairCancelled,
                        onUpgrade = app::upgrade,
                    )
                }
                AppScreen.UNLOCK -> Unlock(
                    host, content, showTrail = host.settings().showPatternTrail,
                    onUnlocked = app::unlocked,
                    onRepair = app::repair,
                    onErased = app::erased,
                    onUpgrade = app::upgrade,
                    onLightGround = { welcomeUp = it },
                )
                AppScreen.RESTORE -> Restore(
                    host, content,
                    onRestored = app::restored,
                    onCancel = app::restoreCancelled,
                    onAlreadyExists = app::restoreFoundVault,
                )
                AppScreen.SETUP -> Setup(
                    host, content,
                    onLightGround = { welcomeUp = it },
                    // P9.2: a share arrived before there was a vault to save it into.
                    notice = app.setupNotice,
                    onFinished = app::setupFinished,
                    onCreated = app::created,
                    onRestore = if (host.hasFilePicker) app::startRestore else null,
                )
            }
            // Phase 11 §6.3: once, after any other question, and not over a waiting share or the first-run pages.
            if (app.trialEndDue) {
                com.cairnlabs.core.ui.ProSheet(com.cairnlabs.core.ui.ProReason.TrialEnded, app::trialEndAnswered)
            }
            // P36.11: the day before the trial ends, one page, once (the unlock marked it as said). It waits as the sheet
            // above does; a lock takes it, and [ProCards.clear] forgets it.
            if (appearance != null && app.lastDayDue) {
                com.cairnlabs.core.ui.TrialPage(ended = false, onDone = app.proCards::hideLastDay)
            }
            // P24.5: after Open the app on a shortcut opened without Pro; as the trial-end sheet, after the other questions.
            if (app.captureProDue) {
                com.cairnlabs.core.ui.ProSheet(com.cairnlabs.core.ui.ProReason.Feature(com.cairnlabs.core.pro.ProFeature.CAPTURE_WHILE_LOCKED), app::captureProAnswered)
            }
            // Where the host draws the tabs itself (iPhone, P33.13), it asks this over them too.
            if (app.fingerprintBackDue && tabsElsewhere.isEmpty()) {
                host.openVault()?.let { vault ->
                    com.cairnlabs.core.ui.FingerprintBackDialog(vault, host.lockdownModel, app::fingerprintBackAnswered)
                }
            }
        }
    }
    }
}

/**
 * P18.8: one fingerprint model (Check and Copy) per open vault, for every Details sheet below. A lock ends the
 * unlocked screens, and this model with them (a check still running then stops: its vault is locked).
 */
@Composable
private fun FingerprintScope(host: AppHost, content: @Composable () -> Unit) {
    val vault = host.openVault()
    val model = remember(vault) { vault?.let { host.newFingerprintCheck(it) } }
    androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalFingerprintCheck provides model, content = content)
}

/**
 * P18.9: one [com.cairnlabs.core.gallery.TimerActions] per open vault, for every screen below: the ⋮ menus' "Delete
 * after…" and "Keep" (through [com.cairnlabs.core.ui.LocalTimerActions]) and their dialog. It also sweeps the open vault
 * once a minute, on every page (the sweep after an unlock is the gallery's, queued behind the fold-in). [onSwept]
 * says how many a sweep deleted, in the notice card. A lock ends this scope with the screens.
 */
@Composable
private fun TimerScope(host: AppHost, onSwept: (Int) -> Unit, content: @Composable () -> Unit) {
    val vault = host.openVault()
    val timers = remember(vault) { vault?.let { host.newTimerActions(it) } }
    if (vault != null && timers != null) {
        SideEffect { timers.onSwept = onSwept }
        LaunchedEffect(vault) {
            // At most one waiting at a time: behind a long job they would only pile up (review M7).
            var waiting = false
            while (true) {
                kotlinx.coroutines.delay(com.cairnlabs.core.gallery.Timers.SWEEP_EVERY_MS)
                if (waiting || vault.isLocked) continue
                waiting = true
                host.sweepTimers(vault, timers, minute = true) {
                    waiting = false
                    timers.reportSwept(it)
                }
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalTimerActions provides timers, content = content)
    if (timers != null) com.cairnlabs.core.ui.TimerDialogs(timers)
}

/**
 * P36.13: the Vault's pages that open beside its list in a wide window. Those that take a PIN or the words, erase, or
 * hold Back while they work have the whole window, as on a phone.
 */
internal val BESIDE_THE_VAULT = setOf(Page.STORAGE, Page.AUTO_BACKUP, Page.DRIVE_BACKUPS, Page.HISTORY, Page.DISGUISE)

/** The row of the Vault's list that [page] was opened from; null: from a row inside a group. */
internal fun vaultRowOf(page: Page): com.cairnlabs.core.ui.VaultGroup? = when (page) {
    Page.STORAGE -> com.cairnlabs.core.ui.VaultGroup.STORAGE
    Page.AUTO_BACKUP, Page.DRIVE_BACKUPS -> com.cairnlabs.core.ui.VaultGroup.BACKUP
    else -> null
}

/**
 * Around the unlocked app's page. In a wide window a page opened from the Vault tab ([BESIDE_THE_VAULT]) has the rail
 * and the Vault's list ([vaultList], P36.13) beside it. The page keeps its one place in the composition either way, so
 * a fold or a turn only makes it wider or narrower.
 */
@Composable
private fun BesideTheVault(
    nav: HomeNav,
    vaultList: @Composable (tabs: (@Composable (Modifier) -> Unit)?, pagesHeld: Boolean, listOnly: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val panes = com.cairnlabs.core.ui.ember.emberPanes()
    val beside = panes.side && nav.tab == com.cairnlabs.core.ui.VaultTab.VAULT && nav.page in BESIDE_THE_VAULT
    Box(propagateMinConstraints = true) {
        if (beside) Box(Modifier.fillMaxSize()) {
            val tabs = remember { com.cairnlabs.core.ui.TabsState(com.cairnlabs.core.ui.VaultTab.VAULT) }
            com.cairnlabs.core.ui.EmberRail(nav.tab, onSelect = { nav.leavePage(); nav.openTab(it) }, state = tabs)
            Box(Modifier.emberBesideRail(panes, list = true)) { vaultList(null, false, true) }
        }
        Box(if (beside) Modifier.emberPageSide(panes) else Modifier, propagateMinConstraints = true) { content() }
        if (beside) Box(Modifier.emberBesideRail(panes, list = false)) { com.cairnlabs.core.ui.EmberSideLine(Modifier.padding(start = panes.list ?: 0.dp)) }
    }
}

/** Said once, in the parent's own Settings, after an unlock undid a decoy setup cut short (P15.1, spec §2). */
internal const val DECOY_NOT_SET_UP = "The decoy was not set up. Try again."

/** What Back does on Recently deleted (P16.2). */
internal enum class DeletedBack { CLOSE_VIEWER, CLEAR_SELECTION, LEAVE }

/** Back on Recently deleted: the viewer closes first, then a selection clears, then the screen goes. */
internal fun recentlyDeletedBack(viewerOpen: Boolean, selecting: Boolean): DeletedBack = when {
    viewerOpen -> DeletedBack.CLOSE_VIEWER
    selecting -> DeletedBack.CLEAR_SELECTION
    else -> DeletedBack.LEAVE
}

/** Where Back goes from a home-screen tab: Photos from any other (P18.1, P18.3, P16.5); null on Photos, which leaves the app. */
internal fun backFrom(tab: com.cairnlabs.core.ui.VaultTab): com.cairnlabs.core.ui.VaultTab? =
    if (tab == com.cairnlabs.core.ui.VaultTab.PHOTOS) null else com.cairnlabs.core.ui.VaultTab.PHOTOS

/**
 * The unlocked home: the five tabs and everything opened over them (viewer, camera, recorder, note editor, file reader,
 * scans, share questions). P25.0: what used to be one function is split into [GalleryParts] (one object per open vault)
 * and its parts below, called here in the order they were drawn in. Keep this function small: on Android one more local
 * in it once made the tab argument read as null at entry (P24.9 fix), and `GallerySizeTest` holds it to a size.
 */
@Composable
private fun Gallery(
    host: AppHost,
    modifier: Modifier,
    notice: String?,
    onDismissNotice: () -> Unit,
    /** P21.3: the home tab, kept by [HomeNav] so a page opened from a tab returns to it and a lock resets it. */
    tab: com.cairnlabs.core.ui.VaultTab,
    onTab: (com.cairnlabs.core.ui.VaultTab) -> Unit,
    /** A Vault group page is open over the Vault tab; Back closes it ([onCloseGroup]). */
    groupOpen: Boolean,
    onCloseGroup: () -> Unit,
    /** The Vault tab, given the bottom bar and whether an import holds its pages. */
    vaultTab: @Composable (tabs: @Composable (Modifier) -> Unit, pagesHeld: Boolean) -> Unit,
    onStorage: () -> Unit,
    onRecentlyDeleted: () -> Unit,
    onBackUpNow: () -> Unit,
    onOpenAutoBackup: (() -> Unit)?,
    onSaveWords: (() -> Unit)? = null,
    /** P23.6: for Get started's "Turn on automatic backup". */
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel? = null,
    onDarkOverlay: (Boolean) -> Unit,
    /** What to say, with the area it is from (P36.14): it can come after the lock, when another vault may be open. */
    onNotice: (from: Int, text: String?) -> Unit,
    phoneCameraExplained: Boolean,
    onPhoneCameraExplained: () -> Unit,
    phoneVideoExplained: Boolean,
    onPhoneVideoExplained: () -> Unit,
    /** P21.33: what the Ready screen's "Start here" row asked for, done once here, then [onFirstActionDone]. */
    firstAction: com.cairnlabs.core.ui.FirstAction? = null,
    /** P24.4: where a Ready scan is saved. */
    firstFolder: com.cairnlabs.core.files.StarterFolder? = null,
    onFirstActionDone: () -> Unit = {},
    /** P24.5: the camera's first capture after setup says where it went, once ([HomeNav.firstShotProof]). */
    firstShotProof: Boolean = false,
    onFirstShotProofShown: () -> Unit = {},
    /** P31.9: the camera is the first one after setup ([HomeNav.ready]); it ends once, in [onFirstCameraDone]. */
    firstCamera: Boolean = false,
    onFirstCameraDone: (FirstCameraEnd?) -> Unit = {},
    /** P22 B2: the tabs' scroll places, kept by [HomeNav]. */
    lists: com.cairnlabs.core.ui.ListPlaces,
    /** P33.10, P33.12: the tabs the iPhone's SwiftUI layer draws; nothing is drawn for them here. */
    tabsElsewhere: Set<com.cairnlabs.core.ui.VaultTab> = emptySet(),
) {
    val vault = host.openVault() ?: return
    // One set of models and screen state per open vault; a lock ends this screen and the vault wipes its thumbnails.
    val parts = remember(vault) { GalleryParts(host, vault) }
    val from = vault.area
    val say: (String?) -> Unit = { text -> onNotice(from, text) }
    parts.Lifecycle()
    parts.FirstActionEffects(firstAction, firstFolder, onFirstActionDone)
    val getStarted = parts.getStarted(tab, autoBackup, onSaveWords, onOpenAutoBackup)
    val panes = com.cairnlabs.core.ui.ember.emberPanes()
    // P36.13: beside an open note or file the other tabs can be tapped, so it is saved and closed first.
    val goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit = { to ->
        parts.besideFirst(panes.side) {
            onTab(to)
            parts.refreshTab(to)
        }
    }
    // P21.35: kept here because each tab draws its own bar; the marker slides from the last tab's place.
    val tabsState = remember { com.cairnlabs.core.ui.TabsState(tab) }
    val tabsBar: @Composable (Modifier) -> Unit = { barModifier ->
        if (!panes.rail) com.cairnlabs.core.ui.VaultTabs(selected = tab, onSelect = goTo, state = tabsState, modifier = barModifier)
    }
    val alsoIn = parts.alsoIn(tab, goTo)
    // P36.1: the first camera's note is about Photos, so the other tabs do not show it.
    val tabNotice = noticeOn(tab, notice)
    // P26.4 (H9): every tab's ⋮ ends with "Settings", which opens the Vault tab.
    val openSettings: (() -> Unit)? = if (tab == com.cairnlabs.core.ui.VaultTab.VAULT) null else ({ goTo(com.cairnlabs.core.ui.VaultTab.VAULT) })
    parts.HomeBackEffects(tab, groupOpen, onCloseGroup, onTab)
    parts.TimerHooks()
    val overlay = parts.overlay
    parts.OverlayEffects(tab, overlay, onDarkOverlay)
    // Ember (Android): a new tab's page comes in from the side of the tab that was picked (P36.4); the pages'
    // own arrivals hold still under it, as they do in a sliding page, so a tab change is one movement.
    val ember = com.cairnlabs.core.ui.ember.emberUi()
    androidx.compose.runtime.CompositionLocalProvider(
        com.cairnlabs.core.ui.LocalOpenSettings provides openSettings,
        // P36.7: every tab's ⋮ also has Recently deleted and Storage; left out while importing (P8.8), as on Photos.
        com.cairnlabs.core.ui.LocalTabPlaces provides com.cairnlabs.core.ui.TabPlaces(
            deletedCount = parts.model.deletedCount,
            // P36.14: these pages take the list's place, so what is open beside it is saved and closed first.
            recentlyDeleted = parts.leavingFor(panes.side, onRecentlyDeleted).takeIf { parts.canAdd() },
            storage = parts.leavingFor(panes.side, onStorage).takeIf { parts.canAdd() },
        ),
        com.cairnlabs.core.ui.ember.LocalEmberTabs provides com.cairnlabs.core.ui.ember.rememberEmberTabs(tab),
        com.cairnlabs.core.ui.LocalInSlidingPage provides (ember || com.cairnlabs.core.ui.LocalInSlidingPage.current),
    ) {
    val listed = tab == com.cairnlabs.core.ui.VaultTab.NOTES || tab == com.cairnlabs.core.ui.VaultTab.FILES
    Box(Modifier.emberUnder().emberBesideRail(panes, list = listed)) { if (tab in tabsElsewhere) {
        // Drawn by the host over this layer.
    } else if (tab == com.cairnlabs.core.ui.VaultTab.VAULT) {
        // P21.3: drawn here so a running import carries on; its pages wait until it is done (P8.8).
        vaultTab(tabsBar, !parts.canAdd())
    } else if (tab == com.cairnlabs.core.ui.VaultTab.NOTES) {
        parts.NotesTab(modifier, tabNotice, onDismissNotice, lists, tabsBar, alsoIn)
    } else if (tab == com.cairnlabs.core.ui.VaultTab.FILES) {
        parts.FilesTab(modifier, tabNotice, onDismissNotice, say, lists, tabsBar, alsoIn)
    } else if (tab == com.cairnlabs.core.ui.VaultTab.AUDIO) {
        parts.AudioTab(modifier, tabNotice, onDismissNotice, lists, tabsBar, alsoIn)
    } else {
        parts.PhotosTab(
            modifier, notice, onDismissNotice, lists, tabsBar, alsoIn, overlay, getStarted,
            onStorage, onRecentlyDeleted, onBackUpNow, onOpenAutoBackup,
        )
    } }
    parts.WideSides(panes, tab, tabsState, goTo)
    }
    parts.NoteEditorLayer(say, onDismissNotice)
    parts.FileReaderLayer(tabNotice, onDismissNotice, say)
    parts.FileDialogs()
    parts.RecorderLayer(say)
    parts.PhoneCameraLayer(say, firstCamera, onFirstCameraDone)
    parts.CameraLayer(
        goTo, firstShotProof, onFirstShotProofShown, firstCamera, onFirstCameraDone,
        phoneCameraExplained, onPhoneCameraExplained, phoneVideoExplained, onPhoneVideoExplained,
    )
    parts.ViewerLayer()
    parts.ViewerScanLayer(goTo)
    parts.ShareLayer()
    parts.IncomingShareDialog()
    parts.UndoBars()
    parts.GallerySheets()
}

/**
 * P25.0: [Gallery]'s models and the state of what is open over its tabs, for one open vault. Made once per open vault,
 * as each `remember(vault)` it replaces was, in the same order.
 */
private class GalleryParts(val host: AppHost, val vault: UnlockedVaultV2) {
    val model = host.newGallery(vault)

    // P16.3: the search text is shared by the tabs and lives with the open vault (see GalleryView.search).
    val search = model.search

    // Phase 11 §4: the area's free limits, which every add path below asks.
    val allowance = host.itemAllowance(vault)
    val import = host.newImport(vault, onAdded = model::added)

    // P16.5: the Files tab's list; both file imports add to it and to the grid.
    val files = host.newFilesLibrary(vault)
    val addedSomething: () -> Unit = {
        model.refresh()
        files.refresh()
    }

    // P16.5: what another app shared in. Photos and videos are added as the picker adds them, anything else becomes a file.
    val shareImport = host.newFileImport(vault, onAdded = addedSomething, source = com.cairnlabs.core.format.v2.ItemV2.SOURCE_SHARE_IN)

    // P16.5: the Files tab, its own import (+), opening in another app, and its dialogs.
    val filesTab = host.newFilesTab(vault, files, host.newFileImport(vault, onAdded = addedSomething))
    val fileImport = filesTab.import
    val openInApp = host.newOpenInApp(vault)
    val fileActions = com.cairnlabs.core.ui.FileActionsState()

    // P34.4: combine and split from a scan's menu in Files (the sheets are P34.5's). New PDFs show in Files and the grid.
    val scanTools = host.newScanTools(vault, allowance) { addedSomething(); filesTab.refresh() }

    // P9.1: sharing clean copies; the confirmation names what is removed first.
    val share = host.newShare(vault)
    var confirmShare by mutableStateOf<List<com.cairnlabs.core.format.v2.ItemV2>?>(null)

    // P9.3: the size and crop for the share being asked about, the picture to crop on, and the crop screen.
    var shareOptions by mutableStateOf(com.cairnlabs.core.share.ShareOptions())
    var sharePicture by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    var shareCrop by mutableStateOf<com.cairnlabs.core.edit.PhotoEditModel?>(null)

    // The viewer opens over the grid (P6.3 decision 1), so the grid keeps its place and its thumbnails.
    var viewing by mutableStateOf<Int?>(null)

    /** P36.6: the open viewer is on a video, whose seek bar the Undo bar must keep clear of. */
    var viewerOnVideo by mutableStateOf(false)
    var cameraOpen by mutableStateOf(false)

    // P18.6: the scan made from a photo in the viewer, edited over it. Owned here so Back is ours while it is open (review I3).
    var viewerScan by mutableStateOf<com.cairnlabs.core.scan.ScanModel?>(null)

    // F18: how a Save to device from the viewer ended, said over the viewer. Memory only; gone with the vault.
    var viewerSaveNotice by mutableStateOf<String?>(null)

    // P8.17: the phone's camera is opened from inside the vault camera, for the mode it is in.
    // The sheet explaining it (once per run for a photo, once for a video) shows over the camera.
    var cameraStartMode by mutableStateOf(com.cairnlabs.core.camera.CaptureMode.PHOTO)
    var explainPhone by mutableStateOf<com.cairnlabs.core.camera.CaptureMode?>(null)
    var openPhone by mutableStateOf<com.cairnlabs.core.camera.CaptureMode?>(null)
    var savingVideo by mutableStateOf<Float?>(null)

    // The phone's camera is out, or its shot is being saved: [phoneCameraCover] holds a dark screen over the grid.
    var phoneBusy by mutableStateOf(false)

    // The viewer is opening from the camera's corner photo: it arrives over black, not over the grid.
    var fromCamera by mutableStateOf(false)

    // P22.9: how the camera was when its corner photo was opened, so closing the viewer goes back to it as it was.
    var cameraReturn by mutableStateOf<Pair<com.cairnlabs.core.camera.CaptureMode, com.cairnlabs.core.camera.Lens>?>(null)

    // P22.12: what was taken since the camera was opened, for its corner. It outlives the camera while the owner is only
    // looking at a photo from it or is in the phone's camera; any other way out ends it, so the next camera starts empty.
    val cornerShots = arrayOfNulls<com.cairnlabs.core.camera.CornerShots>(1)

    // Every way the viewer is closed by its owner. Opened from the camera, it goes back there; the camera then
    // arrives over black, not over the grid.
    val closeViewer: () -> Unit = {
        if (fromCamera && cameraReturn != null) cameraOpen = true
        viewing = null
    }

    // P22.4: where the Photos grid's tiles are, for the viewer's flight, and the flight of the viewer that is open.
    val photoTiles = com.cairnlabs.core.ui.TileSpots()
    val viewerFlight = arrayOfNulls<com.cairnlabs.core.ui.ViewerFlight>(1)

    // The viewer's Back, from whichever of its overlays gives Back back to it: handler and preview together, so the
    // photo flies to its tile (instantly from the camera, which takes its place).
    val holdViewerBack: () -> Unit = {
        host.setBackHandler { viewerFlight[0]?.close() ?: closeViewer() }
        host.setBackPreview(viewerFlight[0])
    }

    // P18.1: the recorder over the Audio tab. The tab itself is Gallery's (P21.3: kept by HomeNav).
    var recording by mutableStateOf(false)
    val audio = host.newAudioLibrary(vault)

    // P18.9 fix round (I3): the Audio tab has a recording open (player, rename, note, details or delete), so the minute sweep waits.
    var audioInUse by mutableStateOf(false)

    // Sound files added from the phone (FEEDBACK 2026-11-17): they land in the Audio tab as recordings.
    val audioImport = host.newAudioImport(vault, onAdded = { audio.refresh() })

    // P18.3: the Notes tab, and the note open in the editor (null item: a new note of that kind).
    val notes = host.newNotesLibrary(vault)

    // P18.4: the Journal view of Notes (a switch, not a tab).
    val journal = host.newJournalLibrary(vault)
    var showJournal by mutableStateOf(false)
    var editing by mutableStateOf<Pair<com.cairnlabs.core.format.v2.ItemV2?, Long>?>(null)

    // P36.7: deleting what is chosen in Audio or Notes. Not while the recorder or the note editor is open over the list.
    val chosenDelete = com.cairnlabs.core.gallery.ChosenDelete(model, busy = { recording || editing != null }) {
        audio.refresh()
        notes.refresh()
        journal.refresh()
    }

    /** What is being chosen on [tab] (P36.7), or null: Back then ends the choosing first. Photos has its own ([GalleryModel.choosing]). */
    fun choosingOn(tab: com.cairnlabs.core.ui.VaultTab): com.cairnlabs.core.gallery.ItemChoice? = when (tab) {
        com.cairnlabs.core.ui.VaultTab.AUDIO -> audio.choice
        com.cairnlabs.core.ui.VaultTab.FILES -> files.choice
        com.cairnlabs.core.ui.VaultTab.NOTES -> notes.choice.takeIf { !showJournal }
        else -> null
    }?.takeIf { it.choosing }

    /** P36.7: inside the lock itself, every choice, order, filter, Undo offer and delete question goes. */
    fun locked() {
        model.locked()
        audio.locked()
        files.locked()
        notes.locked()
        chosenDelete.cancel()
        fileActions.deleting = null
    }

    /** One for each opening of the editor, so a new note after a new note is a new one. */
    var editingTurn by mutableIntStateOf(0)
        private set

    /** The open note's editor, for closing it from beside it. */
    var openEditor: com.cairnlabs.core.notes.NoteEditorModel? = null

    fun edit(item: com.cairnlabs.core.format.v2.ItemV2?, kind: Long) {
        editingTurn++
        editing = item to kind
    }

    /**
     * P36.13: in a wide window the list and the tabs can be used while a note or a file is open beside them. What is
     * open is closed first, a note through its own save, and only then [then] runs. A note that could not be saved
     * stays open and says so, and nothing else happens. [beside] false (a phone): [then] at once, as ever.
     */
    fun besideFirst(beside: Boolean = true, then: () -> Unit) {
        val editor = openEditor
        when {
            !beside -> then()
            editing != null && editor != null -> editor.closeFully(locked = { vault.isLocked }) {
                editing = null
                then()
            }
            else -> {
                editing = null
                if (filesTab.reader != null) filesTab.closeReader()
                then()
            }
        }
    }

    /** [besideFirst], for a button that is handed on: a page that takes the place of the list and of what is open beside it. */
    fun leavingFor(beside: Boolean, page: () -> Unit): () -> Unit = { besideFirst(beside, page) }

    // P18.10: what an open note is waiting for from the camera, the recorder, a scan or an import: the items there were
    // when "Attach" was tapped, and whether the source has started. Its camera may scan; the scan stays with the note.
    var attachBefore by mutableStateOf<Set<com.cairnlabs.core.format.ObjectId>?>(null)
    var attachStarted by mutableStateOf(false)

    // The import an "Attach" started, if it was one: what the free limit left out of it is said over the note.
    var attachImport by mutableStateOf<com.cairnlabs.core.imports.ImportModel?>(null)
    var cameraStartScan by mutableStateOf(false)

    // P33.12: this camera was opened from a note the host draws itself ([CameraAsk.forNote]).
    var cameraForNote by mutableStateOf(false)

    // P20.4: the folder open on the Files tab when its Scan button opened the camera; the scan goes into it.
    var scanIntoFolder by mutableStateOf<com.cairnlabs.core.format.ObjectId?>(null)

    // P26.6 (M6): the name a starter folder's example chip gave the scan; used once, with [scanIntoFolder].
    var scanPresetName by mutableStateOf<String?>(null)

    // P23.6: Camera or Import tapped inside an album: what they add goes into it, until both are done with.
    var fillingAlbum by mutableStateOf(false)

    // P23.6: Get started. The Camera shortcut is added from here, with no page in between.
    val pinFlow = host.cameraWhileLocked?.let { com.cairnlabs.core.protection.ShortcutPinFlow(it) }

    // P24.R: Get started can outlive the trial; its Add then asks for Pro, as Vault settings does.
    var guideNeedsPro by mutableStateOf(false)

    /** No import of any kind is running, so another may start. */
    fun canAdd(): Boolean = com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)

    /** A tab is read again when it is opened. */
    fun refreshTab(tab: com.cairnlabs.core.ui.VaultTab) {
        when (tab) {
            com.cairnlabs.core.ui.VaultTab.AUDIO -> audio.refresh()
            com.cairnlabs.core.ui.VaultTab.FILES -> filesTab.refresh()
            com.cairnlabs.core.ui.VaultTab.NOTES -> { notes.refresh(); journal.refresh() }
            com.cairnlabs.core.ui.VaultTab.PHOTOS -> model.refresh()
            // The Vault tab reads its own rows each time it is drawn.
            com.cairnlabs.core.ui.VaultTab.VAULT -> {}
        }
    }

    fun exportFile(item: com.cairnlabs.core.format.v2.ItemV2, onNotice: (String?) -> Unit) {
        host.exportFile(vault, item) { outcome -> com.cairnlabs.core.ui.exportNotice(outcome)?.let(onNotice) }
    }

    /** The phone's camera is out or its shot is being saved: a dark cover over the grid ([phoneCameraCover]). */
    val phoneCover: Boolean get() = phoneCameraCover(openPhone != null, phoneBusy, cameraOpen, savingVideo != null)

    /** The viewer, the camera or the phone camera's cover is over the tabs. */
    val overlay: Boolean get() = viewing != null || cameraOpen || phoneCover
}

@Composable
@NonSkippableComposable
private fun GalleryParts.Lifecycle() {
    // P15.2 (spec §13 step 3): a duress erase goes on only once the gallery's first frame is drawn,
    // never inside the unlock, so the gallery comes up exactly as fast as a plain decoy unlock's.
    LaunchedEffect(vault) {
        androidx.compose.runtime.withFrameNanos { }
        host.galleryShown(vault)
    }
    // P17.3 fix round (review I2, I3): what was shared while locked gets its added date, "Location removed" and a
    // PDF's page count, once, right after this unlock's fold-in.
    // P18.9 (plan F9): then, behind it on the vault's worker, what a timer has run out on is deleted for good. The
    // card says how many (with any other unlock message); the once-a-minute sweep is TimerScope's.
    val timers = com.cairnlabs.core.ui.LocalTimerActions.current
    LaunchedEffect(vault) {
        host.afterFoldIn(vault) { addedSomething() }
        host.sweepTimers(vault, timers, minute = false) { timers?.reportSwept(it) }
        // P34.6: then one sync with the Drive set, if this vault shares one with other phones.
        host.syncDrive(vault) { addedSomething() }
    }
    // P20.4: an import started in a folder is filed into it when it ends (the last item's refresh comes while it runs).
    LaunchedEffect(filesTab, fileImport.running) { if (!fileImport.running) filesTab.refresh() }
    DisposableEffect(model) {
        model.start()
        // P16.2: the 30-day purge, after the gallery is on screen.
        model.purgeExpired()
        onDispose {
            import.cancel()
            shareImport.cancel()
            // Stops its import too, and closes a PDF open in the reader.
            filesTab.dispose()
            scanTools.end()
            openInApp.dispose()
            share.dispose()
            model.dispose()
        }
    }
    DisposableEffect(audioImport) { onDispose { audioImport.cancel() } }
    DisposableEffect(vault) {
        val remove = host.addLockListener(::locked)
        onDispose { remove() }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.FirstActionEffects(
    firstAction: com.cairnlabs.core.ui.FirstAction?,
    firstFolder: com.cairnlabs.core.files.StarterFolder?,
    onFirstActionDone: () -> Unit,
) {
    // P21.33: the Ready screen's "Start here" row, once: the vault's camera, the photo picker, or the scanner.
    LaunchedEffect(firstAction) {
        if (host.firstActionElsewhere(firstAction ?: return@LaunchedEffect)) {
            onFirstActionDone()
            return@LaunchedEffect
        }
        when (firstAction) {
            com.cairnlabs.core.ui.FirstAction.CAMERA -> {
                cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
                cameraOpen = true
            }
            com.cairnlabs.core.ui.FirstAction.IMPORT -> host.pickMedia { result ->
                if (result is com.cairnlabs.core.imports.PickResult.Picked && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)) import.start(result.items)
            }
            com.cairnlabs.core.ui.FirstAction.SCAN -> {
                // P24.4: a pick's scan goes into its starter folder, found by name (a renamed one is just a folder).
                filesTab.refresh()
                scanIntoFolder = firstFolder?.let { starter ->
                    filesTab.library.folders.firstOrNull { com.cairnlabs.core.files.StarterFolders.of(it.folder) == starter }?.folder?.id
                }
                cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
                cameraStartScan = true
                cameraOpen = true
            }
            // P24.4: "Write your first private note" opens a new text note over the Notes tab.
            com.cairnlabs.core.ui.FirstAction.NOTE -> editing = null to com.cairnlabs.core.format.NoteKind.TEXT
            // P23.4: the refused Record shortcut, after the unlock.
            com.cairnlabs.core.ui.FirstAction.RECORD -> recording = true
            // P36.10: the scan whose Open was tapped on the Saved page. The vault is new, so it is the newest thing in it.
            com.cairnlabs.core.ui.FirstAction.OPEN_SCAN -> {
                filesTab.refresh()
                newestItem(vault)?.takeIf { it.mediaType != com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO && it.mediaType != com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO }
                    ?.let { filesTab.open(it) }
            }
        }
        onFirstActionDone()
    }
    // P23.6: Camera or Import tapped inside an album: what they add goes into it, until both are done with.
    val albumSourceBusy = cameraOpen || openPhone != null || phoneBusy || savingVideo != null || import.running ||
        (fromCamera && viewing != null)
    LaunchedEffect(fillingAlbum, albumSourceBusy) {
        if (fillingAlbum && !albumSourceBusy) {
            model.endAlbumFill()
            fillingAlbum = false
        }
    }
}

/** P23.6: the Get started card on Photos, or null when it is not shown. Not a part of its own: it returns a value. */
@Composable
private fun GalleryParts.getStarted(
    tab: com.cairnlabs.core.ui.VaultTab,
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?,
    onSaveWords: (() -> Unit)?,
    onOpenAutoBackup: (() -> Unit)?,
): com.cairnlabs.core.ui.GetStartedState? {
    val guide = host.guide
    val guideLive = guide != null && !guide.state.finished
    LaunchedEffect(autoBackup, guideLive) { if (guideLive) autoBackup?.refresh() }
    // Read from the phone again when the tab changes (Settings is a tab) and when the launcher's questions end.
    val shortcutPinned = remember(vault, tab, pinFlow?.added, guideLive) {
        // The Camera icon, or a Scan icon from before P23.9, which opens the same camera.
        guideLive && host.cameraWhileLocked?.pinned().orEmpty().any { it != com.cairnlabs.core.protection.LockedShortcut.RECORD }
    }
    val ember = com.cairnlabs.core.ui.ember.emberUi()
    val guideState: com.cairnlabs.core.ui.GetStartedState? = if (guide == null || !(guideLive || model.guideAllSet)) {
        null
    } else {
        val ticks = com.cairnlabs.core.guide.guideTicks(
            guide.state,
            model.guideHolds.copy(
                shortcutPinned = shortcutPinned,
                backupOn = autoBackup?.let { it.visible && it.state.anyOn } == true,
            ),
        )
        val all = ticks.size == com.cairnlabs.core.guide.GuideTask.entries.size
        // All five: gone for good. Open, it shows the last tick first. In the new look the card itself ends it (P36.11).
        if (all && !ember) {
            LaunchedEffect(Unit) {
                if (model.guideOpen) kotlinx.coroutines.delay(GUIDE_LAST_TICK_MS)
                guide.finish()
            }
        }
        com.cairnlabs.core.ui.GetStartedState(
            ticked = ticks,
            open = model.guideOpen,
            about = model.guideAbout,
            onToggle = {
                model.touchGuide()
                model.guideOpen = !model.guideOpen
            },
            onTask = { task ->
                model.touchGuide()
                model.guideAbout = task.takeIf { model.guideAbout != task }
                guide.tick(task)
            },
            onGo = { task ->
                val place: (() -> Unit)? = when (task) {
                    com.cairnlabs.core.guide.GuideTask.WORDS -> onSaveWords
                    com.cairnlabs.core.guide.GuideTask.PHOTO -> ({
                        cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
                        cameraOpen = true
                    })
                    com.cairnlabs.core.guide.GuideTask.SCAN -> ({
                        scanIntoFolder = null
                        cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
                        cameraStartScan = true
                        cameraOpen = true
                    })
                    com.cairnlabs.core.guide.GuideTask.SHORTCUTS -> pinFlow?.takeIf { host.cameraWhileLocked?.pinSupported() == true }?.let { flow ->
                        // P24.R (Owner 2026-12-04): free during the trial, Pro after. One already added stays and, opened
                        // without Pro, asks for it (NEEDS_PRO).
                        {
                            if (host.proAllows(com.cairnlabs.core.pro.ProFeature.CAPTURE_WHILE_LOCKED)) {
                                flow.start(listOf(com.cairnlabs.core.protection.LockedShortcut.CAPTURE))
                            } else {
                                guideNeedsPro = true
                            }
                        }
                    }
                    com.cairnlabs.core.guide.GuideTask.BACKUP -> onOpenAutoBackup
                }
                place?.let { open ->
                    {
                        guide.tick(task)
                        open()
                    }
                }
            },
            // P26.2 (D5): no Pro tag in Get started; the shortcut itself is still Pro.
            moments = if (!ember) null else com.cairnlabs.core.ui.GuideMoments(
                inFront = tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && !overlay && !guideNeedsPro && pinFlow?.asking == null && pinFlow?.added.isNullOrEmpty() &&
                    com.cairnlabs.core.ui.LocalProCards.current?.showLastDay != true,
                opensNow = !guide.state.openedOnce,
                onOpens = {
                    guide.openedOnce()
                    model.startGuidePeek()
                },
                onFolds = model::endGuidePeek,
                allSet = all || model.guideAllSet,
                onAllSetShown = {
                    model.guideAllSetShown()
                    guide.finish()
                },
                onAllSetOver = { model.guideAllSet = false },
            ),
        )
    }
    if (pinFlow != null) com.cairnlabs.core.ui.PinAnswerWatch(pinFlow)
    // All five and closed: not shown at all while it is being put away.
    return guideState?.takeIf { it.moments?.allSet == true || it.open || it.ticked.size < com.cairnlabs.core.guide.GuideTask.entries.size }
}

/**
 * P16.3: the "Also in" line under a search: how many items each tab finds for the search text. Read again when the
 * text, the tab or the grid changes, so an edit shows.
 */
@Composable
private fun GalleryParts.alsoIn(
    tab: com.cairnlabs.core.ui.VaultTab,
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
): @Composable () -> Unit {
    val searchCounts = remember(vault, search.query, tab, model.arranged) {
        if (vault.isLocked || !search.active) emptyMap() else com.cairnlabs.core.find.ItemSearch.counts(vault.items, search.terms, audio::label)
    }
    return {
        com.cairnlabs.core.ui.OtherTabMatches(searchCounts, tab, onGo = goTo)
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.HomeBackEffects(
    tab: com.cairnlabs.core.ui.VaultTab,
    groupOpen: Boolean,
    onCloseGroup: () -> Unit,
    onTab: (com.cairnlabs.core.ui.VaultTab) -> Unit,
) {
    // Back on the Audio, Files, Notes or Vault tab ([homeBack]); the recorder, the note editor, a file
    // reader and a list that is choosing take Back while open.
    val fileReader = filesTab.reader
    val choosing = choosingOn(tab)
    // P20.4: Back in an open folder goes to every file first.
    val inFolder = tab == com.cairnlabs.core.ui.VaultTab.FILES && filesTab.library.openFolderId != null
    // The Vault tab has no search, so one left open on another tab waits there (P21.3).
    val searchOpenHere = search.open && tab != com.cairnlabs.core.ui.VaultTab.PHOTOS && tab != com.cairnlabs.core.ui.VaultTab.VAULT
    val groupBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.GROUP)
    val folderBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.FOLDER)
    DisposableEffect(tab, recording, editing != null, fileReader != null, choosing != null, searchOpenHere, inFolder, groupOpen, cameraOpen) {
        // The camera takes Back while open; this sets the tab's again once it closes (P21.34: "Back to Files" lands here).
        val back = backFrom(tab).takeIf { !recording && editing == null && fileReader == null && choosing == null && !cameraOpen }
        // Back closes a group page, or an open search, or a folder, before it leaves the tab.
        if (back != null) {
            host.setBackHandler {
                when (homeBack(tab, groupOpen, searchOpenHere, inFolder, inAlbum = false)) {
                    HomeBack.CLOSE_GROUP -> onCloseGroup()
                    HomeBack.CLOSE_SEARCH -> search.close()
                    HomeBack.CLOSE_FOLDER -> filesTab.library.closeFolder()
                    HomeBack.TO_PHOTOS -> onTab(back)
                    // Only Photos has albums, and Back there is the next effect's.
                    HomeBack.CLOSE_ALBUM, HomeBack.CLEAR_SELECTION, HomeBack.LEAVE -> {}
                }
            }
            when (homeBack(tab, groupOpen, searchOpenHere, inFolder, inAlbum = false)) {
                HomeBack.CLOSE_GROUP -> host.setBackPreview(groupBack)
                HomeBack.CLOSE_FOLDER -> host.setBackPreview(folderBack)
                else -> {}
            }
        }
        onDispose { if (back != null) host.setBackHandler(null) }
    }
    // P36.13: choosing in the list beside an open page closes the page, so nothing open is among the chosen. Back is set
    // again after that page has given it back.
    LaunchedEffect(choosing != null, editing != null, fileReader != null) {
        if (choosing != null && (editing != null || fileReader != null)) besideFirst {}
    }
    DisposableEffect(choosing, editing != null, fileReader != null) {
        if (choosing != null) host.setBackHandler { choosing.clear() }
        onDispose { if (choosing != null) host.setBackHandler(null) }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.TimerHooks() {
    // P18.9: a timer's change re-reads every list; the once-a-minute sweep waits while something open could lose its item.
    val timers = com.cairnlabs.core.ui.LocalTimerActions.current
    val fileReader = filesTab.reader
    if (timers != null) {
        SideEffect {
            timers.onChanged = {
                model.refresh()
                filesTab.refresh()
                audio.refresh()
                notes.refresh()
                journal.refresh()
            }
            timers.holdSweep = {
                viewing != null || cameraOpen || recording || editing != null || fileReader != null || openPhone != null ||
                    phoneBusy || savingVideo != null || share.running || confirmShare != null || viewerScan != null ||
                    // Review I3 and M7: the Audio tab's open recording and its sheets, the file sheets.
                    audioInUse || chosenDelete.asking > 0 ||
                    fileActions.renaming != null || fileActions.details != null || fileActions.noting != null || fileActions.deleting != null
            }
        }
        DisposableEffect(timers) {
            onDispose {
                timers.onChanged = {}
                timers.holdSweep = { false }
            }
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.OverlayEffects(
    tab: com.cairnlabs.core.ui.VaultTab,
    overlay: Boolean,
    onDarkOverlay: (Boolean) -> Unit,
) {
    // The cover counts as an overlay, so the bar icons stay light from the vault camera to the phone's and back.
    // Ember (Android): the PDF reader sits on black in both themes, so its bar icons are light too.
    // P36.13: beside the list it is a panel clear of the bars, whose icons then stay the list's.
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val darkOverlay = overlay || (com.cairnlabs.core.ui.ember.emberUi() && filesTab.reader is com.cairnlabs.core.files.OpenFile.Pdf && !beside)
    DisposableEffect(darkOverlay) {
        onDarkOverlay(darkOverlay)
        onDispose { onDarkOverlay(false) }
    }
    // P16.1: inside an album, Back returns to the whole vault. The viewer and the camera
    // take Back while they are open; this effect sets it again once they close.
    val inAlbum = model.openAlbumId != null
    // P16.3: the search text filters each tab through its model. Back closes an open search before it leaves an album.
    LaunchedEffect(model, search.query) { model.setSearch(search.terms) }
    LaunchedEffect(audio, search.query) { audio.setSearch(search.terms) }
    LaunchedEffect(files, search.query) { files.setSearch(search.terms) }
    LaunchedEffect(notes, search.query) { notes.setSearch(search.terms) }
    LaunchedEffect(journal, search.query) { journal.setSearch(search.terms) }
    val searchOpen = search.open && tab == com.cairnlabs.core.ui.VaultTab.PHOTOS
    // On Photos only (P21.3): on another tab an album left open waits, and Back is the tab's ([homeBack]).
    val onPhotos = tab == com.cairnlabs.core.ui.VaultTab.PHOTOS
    val photosSelecting = onPhotos && model.choosing
    val albumBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.ALBUM)
    DisposableEffect(inAlbum, overlay, searchOpen, onPhotos, photosSelecting) {
        val back: (() -> Unit)? = if (overlay || !onPhotos) null else when (homeBack(tab, false, searchOpen, inFolder = false, inAlbum = inAlbum, selecting = photosSelecting)) {
            HomeBack.CLEAR_SELECTION -> model::clearSelection
            HomeBack.CLOSE_SEARCH -> search::close
            HomeBack.CLOSE_ALBUM -> model::closeAlbum
            // LEAVE: no handler, so the system's Back leaves the app.
            else -> null
        }
        if (back != null) host.setBackHandler(back)
        if (back != null && inAlbum && !photosSelecting && !searchOpen) host.setBackPreview(albumBack)
        onDispose { if (back != null) host.setBackHandler(null) }
    }
}

/** P36.13: a wide window's rail, and the page side of Notes and Files while nothing is open there. */
@Composable
@NonSkippableComposable
private fun GalleryParts.WideSides(
    panes: com.cairnlabs.core.ui.ember.EmberPanes,
    tab: com.cairnlabs.core.ui.VaultTab,
    tabsState: com.cairnlabs.core.ui.TabsState,
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
) {
    if (!panes.rail) return
    com.cairnlabs.core.ui.EmberRail(tab, state = tabsState, onSelect = { to ->
        if (to == tab) {
            refreshTab(to)
        } else {
            // The bar is away while choosing; the rail is not, so another tab ends the choosing.
            choosingOn(tab)?.clear()
            model.clearSelection()
            goTo(to)
        }
    })
    if (tab == com.cairnlabs.core.ui.VaultTab.NOTES || tab == com.cairnlabs.core.ui.VaultTab.FILES) {
        val nothing = if (tab == com.cairnlabs.core.ui.VaultTab.FILES) files.total == 0 else if (showJournal) journal.total == 0 else notes.total == 0
        com.cairnlabs.core.ui.EmberPageGround(tab, panes, nothing)
        panes.list?.let { list -> Box(Modifier.emberBesideRail(panes, list = false)) { com.cairnlabs.core.ui.EmberSideLine(Modifier.padding(start = list)) } }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.NotesTab(
    modifier: Modifier,
    notice: String?,
    onDismissNotice: () -> Unit,
    lists: com.cairnlabs.core.ui.ListPlaces,
    tabsBar: @Composable (Modifier) -> Unit,
    alsoIn: @Composable () -> Unit,
) {
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val lockBeside = com.cairnlabs.core.ui.LocalLockBeside.current
    androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.ember.LocalOpenItem provides editing?.first?.id.takeIf { beside }) { com.cairnlabs.core.ui.NotesScreen(
        library = notes,
        journal = journal,
        showJournal = showJournal,
        onShowJournal = { on -> besideFirst(beside) { showJournal = on; notes.choice.clear(); journal.refresh() } },
        undoShown = model.lastDeleted.isNotEmpty(),
        deleteFailures = model.deleteFailures,
        onDeleteChosen = { chosenDelete.request(notes.choice) },
        deleting = model.deleting,
        grid = lists.notes,
        journalList = lists.journal,
        // P36.7: while choosing a tap chooses, so the note that is open is never one of the chosen.
        onOpen = { item ->
            if (choosingOn(com.cairnlabs.core.ui.VaultTab.NOTES) != null) {
                notes.choice.toggle(item.id)
            } else if (!beside || editing?.first?.id != item.id) {
                onDismissNotice()
                besideFirst(beside) { edit(item, item.noteKind) }
            }
        },
        onNew = { kind -> onDismissNotice(); notes.choice.clear(); besideFirst(beside) { edit(null, kind) } },
        // P36.14: beside an open note the text is saved first, behind a cover. On a phone the note hides this button.
        onLock = { if (beside && lockBeside != null) lockBeside.tap(openEditor) else host.lockNow() },
        onLockdown = host::lockdown,
        tabs = tabsBar,
        search = search,
        searchExtras = alsoIn,
        modifier = if (editing != null && !beside) modifier.clearAndSetSemantics { } else modifier,
        notice = notice,
        onDismissNotice = onDismissNotice,
    ) }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.FilesTab(
    modifier: Modifier,
    notice: String?,
    onDismissNotice: () -> Unit,
    onNotice: (String?) -> Unit,
    lists: com.cairnlabs.core.ui.ListPlaces,
    tabsBar: @Composable (Modifier) -> Unit,
    alsoIn: @Composable () -> Unit,
) {
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val scanHere: (String?) -> Unit = { name ->
        onDismissNotice()
        // P36.13: the camera takes the whole window, and Back with it, so a file open beside the list is closed first.
        besideFirst(beside) {
            scanIntoFolder = filesTab.library.openFolderId
            if (name != null) scanPresetName = name
            cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
            cameraStartScan = true
            cameraOpen = true
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.ember.LocalOpenItem provides filesTab.reader?.item?.id.takeIf { beside }) { com.cairnlabs.core.ui.FilesScreen(
        tab = filesTab,
        onOpen = { item ->
            if (!beside) filesTab.open(item) else if (filesTab.reader?.item?.id != item.id) besideFirst { filesTab.open(item) }
        },
        allowance = allowance,
        files = lists.files,
        shownFolder = lists.filesFolder,
        actions = fileActions,
        scanTools = scanTools,
        folders = fileActions.folders,
        openInApp = openInApp,
        canAdd = com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport),
        onAdd = {
            onDismissNotice()
            // The file picker; a second tap while it is open is ignored by the host, and nothing waits on it here.
            host.pickFiles { result ->
                if (result is com.cairnlabs.core.imports.PickResult.Picked &&
                    com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)
                ) {
                    filesTab.add(result.items)
                }
                // Locked: the unlock screen is already showing; add again after unlocking.
            }
        },
        onLock = host::lockNow,
        onLockdown = host::lockdown,
        onShare = { items -> confirmShare = items },
        onExport = { item -> exportFile(item, onNotice) },
        deleteFailures = model.deleteFailures,
        tabs = tabsBar,
        search = search,
        searchExtras = alsoIn,
        // P23.6: the tip over the two starter folders, until it is closed.
        onCloseTip = host.guide?.takeIf { !it.state.filesTipClosed }?.let { it::closeFilesTip },
        // P20.4: the camera in scan mode, as the Photos camera's Scan mode; the scan lands here.
        onScan = { scanHere(null) },
        onScanNamed = { name -> scanHere(name) },
        modifier = if (filesTab.reader != null && !beside) modifier.clearAndSetSemantics { } else modifier,
        notice = notice,
        onDismissNotice = onDismissNotice,
    ) }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.AudioTab(
    modifier: Modifier,
    notice: String?,
    onDismissNotice: () -> Unit,
    lists: com.cairnlabs.core.ui.ListPlaces,
    tabsBar: @Composable (Modifier) -> Unit,
    alsoIn: @Composable () -> Unit,
) {
    com.cairnlabs.core.ui.AudioScreen(
        library = audio,
        list = lists.audio,
        gallery = model,
        newPlayer = { item -> host.newVideo(vault, item) },
        onInUse = { audioInUse = it },
        covered = recording || cameraOpen,
        onRecord = { onDismissNotice(); audio.choice.clear(); recording = true },
        onImport = if (host.hasFilePicker) ({
            onDismissNotice()
            // The system file picker, offering sound files; the vault's picker grace covers it (rule 5).
            host.pickAudioFiles { result ->
                if (result is com.cairnlabs.core.imports.PickResult.Picked &&
                    com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)
                ) {
                    audioImport.start(result.items)
                }
                // Locked: the unlock screen is already showing; add again after unlocking.
            }
        }) else null,
        import = audioImport,
        onLock = host::lockNow,
        onLockdown = host::lockdown,
        onShare = { item -> confirmShare = listOf(item) },
        onShareChosen = { items -> confirmShare = items },
        onDeleteChosen = { chosenDelete.request(audio.choice) },
        tabs = tabsBar,
        search = search,
        searchExtras = alsoIn,
        modifier = if (recording) modifier.clearAndSetSemantics { } else modifier,
        notice = notice,
        onDismissNotice = onDismissNotice,
    )
}

@Composable
@NonSkippableComposable
private fun GalleryParts.PhotosTab(
    modifier: Modifier,
    notice: String?,
    onDismissNotice: () -> Unit,
    lists: com.cairnlabs.core.ui.ListPlaces,
    tabsBar: @Composable (Modifier) -> Unit,
    alsoIn: @Composable () -> Unit,
    overlay: Boolean,
    getStarted: com.cairnlabs.core.ui.GetStartedState?,
    onStorage: () -> Unit,
    onRecentlyDeleted: () -> Unit,
    onBackUpNow: () -> Unit,
    onOpenAutoBackup: (() -> Unit)?,
) {
    GalleryScreen(
        model = model,
        allowance = allowance,
        grid = lists.photos,
        shownAlbum = lists.photosAlbum,
        onLock = host::lockNow,
        onLockdown = host::lockdown,
        onStorage = onStorage,
        onRecentlyDeleted = onRecentlyDeleted,
        // P21.31: the reminder's Back up now opens the automatic backup page, so only where that page opens.
        onBackUpNow = if (onOpenAutoBackup != null) onBackUpNow else null,
        onOpenAutoBackup = onOpenAutoBackup,
        getStarted = getStarted,
        // P26.3 (D9): the one-time value card; its "seen" bit is in the guide file, not the vault.
        // P26.8 review: counted over everything in the open area (photos, videos, files, audio, notes), not the grid shown.
        valueCard = host.guide?.takeIf { !it.state.valueCardSeen && !vault.isLocked && model.totalItems >=com.cairnlabs.core.ui.VALUE_CARD_AT }
            ?.let { guide -> { guide.valueCardAnswered() } },
        // Under the viewer or the camera, the grid is hidden from screen readers too.
        modifier = if (overlay) modifier.clearAndSetSemantics { } else modifier,
        notice = notice,
        onDismissNotice = onDismissNotice,
        // The Files tab's import shows here only while it runs (with its Stop, and no Import button);
        // its summary and the offer to delete the originals are the Files tab's.
        import = com.cairnlabs.core.imports.ImportActivity.shown(import, shareImport, fileImport)
            .let { if (it === fileImport && !it.running) com.cairnlabs.core.imports.ImportActivity.shown(import, shareImport) else it },
        onAdd = {
            // P23.6: inside an album, what is picked goes into it.
            val album = model.openAlbumId
            host.pickMedia { result ->
                if (result is com.cairnlabs.core.imports.PickResult.Picked && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)) {
                    if (album != null) {
                        model.startAlbumFill(album)
                        fillingAlbum = true
                    }
                    import.start(result.items)
                }
                // Locked: the unlock screen is already showing; pick again after unlocking.
            }
        },
        onOpen = { viewing = it },
        tiles = photoTiles,
        onCamera = {
            cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
            // P23.6: inside an album, what the camera takes goes into it.
            model.openAlbumId?.let {
                model.startAlbumFill(it)
                fillingAlbum = true
            }
            cameraOpen = true
        },
        savingVideo = savingVideo,
        onShare = { confirmShare = it },
        tabs = tabsBar,
        search = search,
        searchExtras = alsoIn,
    )
}

@Composable
@NonSkippableComposable
private fun GalleryParts.NoteEditorLayer(onNotice: (String?) -> Unit, onDismissNotice: () -> Unit) {
    // P18.3: the note editor opens over the Notes tab. It saves on close, Back and leaving the
    // app (the host waits for that before the lock); a lock ends this screen and drops the text.
    val retract = com.cairnlabs.core.ui.ember.rememberEmberRetract(com.cairnlabs.core.ui.ember.EmberPlace.EDITOR)
    val backPreview = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.EDITOR)
    val panes = com.cairnlabs.core.ui.ember.emberPanes()
    editing?.let { (item, kind) ->
        val editor = remember(vault, item?.id, kind, editingTurn) {
            host.newNoteEditor(
                vault, item, kind,
                onSaved = { notes.refresh(); journal.refresh() },
                onLost = { onNotice(com.cairnlabs.core.ui.noteProblemText(com.cairnlabs.core.notes.NoteProblem.LOCKED)) },
            ).also { e ->
                // A new journal entry is for the day chosen in the calendar, not only today (S25 check P18.4 #3, 2026-11-24).
                if (item == null && kind == com.cairnlabs.core.format.NoteKind.JOURNAL) e.moveToDay(journal.selected)
            }
        }
        DisposableEffect(editor) {
            openEditor = editor
            onDispose {
                if (openEditor === editor) openEditor = null
                // P36.14: covered while it is saved for a lock; the lock clears it ([LockBeside.locked]).
                if (!editor.savingForLock) editor.clear()
                notes.refresh()
                journal.refresh()
                attachBefore = null
                attachStarted = false
                cameraStartScan = false
            }
        }
        // Back saves and closes, unless the camera or the viewer is open over a record: they take Back while they are.
        val overRecord = cameraOpen || viewing != null || recording
        DisposableEffect(editor, overRecord) {
            if (!overRecord) host.setBackHandler { editor.close { editing = null } }
            if (!overRecord) host.setBackPreview(backPreview)
            onDispose { if (!overRecord) host.setBackHandler(null) }
        }
        // P18.10 (from P18.7's incidents): whatever a camera, a recorder, a scan or an import adds while a note is
        // open is attached to it once the source is done.
        val sourceBusy = cameraOpen || openPhone != null || phoneBusy || savingVideo != null ||
            import.running || fileImport.running || recording
        LaunchedEffect(attachBefore, attachStarted, sourceBusy) {
            val before = attachBefore ?: return@LaunchedEffect
            if (!attachStarted || sourceBusy) return@LaunchedEffect
            attachBefore = null
            attachStarted = false
            cameraStartScan = false
            editor.attach(com.cairnlabs.core.notes.Attachments.added(before, vault.items))
            attachImport?.overLimit?.keys?.firstOrNull()?.let(allowance::refuse)
            attachImport = null
        }
        // Ember (Android): the editor grows out of the tapped note or the New note button; else the old arrival.
        val spot = item?.let { com.cairnlabs.core.ui.ember.EmberKeys.note(it.id.toHex()) } ?: com.cairnlabs.core.ui.ember.EmberKeys.NEW_NOTE
        val emberNames = com.cairnlabs.core.ui.ember.emberUi()
        val is24 = com.cairnlabs.core.ui.uses24HourClock()
        // P36.13: beside the list in a wide window. Only the place changes, so a fold keeps the editor and its text.
        Box(Modifier.fillMaxSize().emberPageSide(panes).then(if (com.cairnlabs.core.ui.ember.emberUi()) Modifier.emberRetractFrom(retract, spot) else Modifier.arriveZoom())) {
            com.cairnlabs.core.ui.NoteEditorScreen(
                editor,
                onClose = { editing = null },
                onMoved = { id -> model.offerUndo(listOf(id)) },
                journal = journal,
                // P26.7 (M9): the keyboard hint shows once; its flag is in the guide file.
                onKeyboardHintClosed = host.guide?.takeIf { !it.state.keyboardHintSeen }?.let { guide -> { guide.keyboardHintClosed() } },
                attachments = com.cairnlabs.core.ui.NoteAttachmentHost(
                    gallery = model,
                    vaultItems = { if (vault.isLocked) emptyList() else vault.items },
                    nameOf = { it2 ->
                        if (it2.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO) {
                            if (emberNames) com.cairnlabs.core.ui.shownRecordingName(audio.label(it2), it2.originalName, is24) else audio.label(it2)
                        } else {
                            it2.originalName.trim().ifEmpty { com.cairnlabs.core.notes.Attachments.kindOf(it2)?.label ?: "Item" }
                        }
                    },
                    canAdd = attachBefore == null && !recording && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport),
                    onOpenMedia = { media ->
                        val index = model.items.indexOfFirst { it.id == media.id }
                        if (index >= 0) viewing = index
                    },
                    onAdd = { source ->
                        // What is typed so far is saved first: a camera's or a picker's grace can run out and lock the vault.
                        editor.saveNow {}
                        attachBefore = com.cairnlabs.core.notes.Attachments.ids(vault.items)
                        attachStarted = false
                        attachImport = null
                        cameraStartScan = false
                        val cancelAdd = { attachBefore = null }
                        when (source) {
                            com.cairnlabs.core.ui.NoteAddSource.CAMERA, com.cairnlabs.core.ui.NoteAddSource.SCAN -> {
                                cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
                                cameraStartScan = source == com.cairnlabs.core.ui.NoteAddSource.SCAN
                                cameraOpen = true
                                attachStarted = true
                            }
                            com.cairnlabs.core.ui.NoteAddSource.RECORD -> {
                                onDismissNotice()
                                recording = true
                                attachStarted = true
                            }
                            com.cairnlabs.core.ui.NoteAddSource.GALLERY -> host.pickMedia { result ->
                                if (result is com.cairnlabs.core.imports.PickResult.Picked && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)) {
                                    import.start(result.items)
                                    attachImport = import
                                    attachStarted = true
                                } else {
                                    cancelAdd()
                                }
                            }
                            com.cairnlabs.core.ui.NoteAddSource.FILE -> host.pickFiles { result ->
                                if (result is com.cairnlabs.core.imports.PickResult.Picked && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport)) {
                                    filesTab.add(result.items)
                                    attachImport = fileImport
                                    attachStarted = true
                                } else {
                                    cancelAdd()
                                }
                            }
                            // The list of what is already in the vault is the screen's own; nothing is started.
                            com.cairnlabs.core.ui.NoteAddSource.VAULT -> cancelAdd()
                        }
                    },
                ),
            )
        }
    }
    // Ember (Android): a closed editor goes back into the note or the button it came out of.
    com.cairnlabs.core.ui.ember.EmberRetractBack(retract, open = editing != null, modifier = Modifier.emberPageSide(panes))
}

@Composable
@NonSkippableComposable
private fun GalleryParts.FileReaderLayer(notice: String?, onDismissNotice: () -> Unit, onNotice: (String?) -> Unit) {
    // P16.5: a file reader opens over the Files tab; Back and its arrow close it (a PDF's memory with it).
    // A lock ends this screen, and the vault's lock closes the PDF too.
    val fileReader = filesTab.reader
    val retract = com.cairnlabs.core.ui.ember.rememberEmberRetract(com.cairnlabs.core.ui.ember.EmberPlace.READER)
    val backPreview = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.READER)
    val panes = com.cairnlabs.core.ui.ember.emberPanes()
    if (fileReader != null) {
        DisposableEffect(fileReader.item.id) {
            host.setBackHandler { filesTab.closeReader() }
            host.setBackPreview(backPreview)
            onDispose { host.setBackHandler(null) }
        }
        val readerMenu = fileActions.menu(fileReader.item, { item -> exportFile(item, onNotice) }, { filesTab.setFavourite(listOf(it.id), !it.favourite) }, timers = com.cairnlabs.core.ui.timerEntries(listOf(fileReader.item)), onMoveToFolder = { fileActions.folders.addTo = listOf(it.id) }, inFolder = filesTab.library.openFolderId != null, scanTools = scanTools)
        // Ember (Android): the reader grows out of the tapped file row; else the old arrival.
        val spot = com.cairnlabs.core.ui.ember.EmberKeys.file(fileReader.item.id.toHex())
        // P36.13: beside the list in a wide window; the black of a PDF is then a panel clear of the bars.
        val panel = if (panes.side && fileReader is com.cairnlabs.core.files.OpenFile.Pdf) Modifier.emberDarkPanel() else Modifier
        Box(Modifier.fillMaxSize().emberPageSide(panes).then(panel).then(if (com.cairnlabs.core.ui.ember.emberUi()) Modifier.emberRetractFrom(retract, spot) else Modifier.arriveZoom())) {
            when (fileReader) {
                is com.cairnlabs.core.files.OpenFile.Pdf -> com.cairnlabs.core.ui.PdfReaderScreen(
                    fileReader,
                    onClose = filesTab::closeReader,
                    onShare = { confirmShare = listOf(fileReader.item) },
                    menu = readerMenu,
                    notice = notice,
                    onDismissNotice = onDismissNotice,
                )
                is com.cairnlabs.core.files.OpenFile.Text -> com.cairnlabs.core.ui.TextReaderScreen(
                    fileReader,
                    onClose = filesTab::closeReader,
                    onShare = { confirmShare = listOf(fileReader.item) },
                    menu = readerMenu,
                    notice = notice,
                    onDismissNotice = onDismissNotice,
                )
            }
        }
    }
    // Ember (Android): a closed reader goes back into its file's row.
    com.cairnlabs.core.ui.ember.EmberRetractBack(retract, open = fileReader != null, modifier = Modifier.emberPageSide(panes))
}

@Composable
@NonSkippableComposable
private fun GalleryParts.FileDialogs() {
    com.cairnlabs.core.ui.FolderDialogs(fileActions.folders, filesTab)
    // P34.5: the combine and split sheets (spec S9, S10) and how they ended, in the app's own window.
    com.cairnlabs.core.ui.ScanToolsSheets(scanTools)
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
        com.cairnlabs.core.ui.Toast(scanTools.notice, onGone = scanTools::dismissNotice, modifier = Modifier.padding(bottom = 96.dp))
    }
    com.cairnlabs.core.ui.FileActionDialogs(
        fileActions,
        filesTab,
        onDelete = { items ->
            filesTab.clearSelection()
            model.delete(items.map { it.id }) { filesTab.refresh() }
        },
    )
}

@Composable
@NonSkippableComposable
private fun GalleryParts.RecorderLayer(onNotice: (String?) -> Unit) {
    // P18.1: the recorder opens over the Audio tab and starts at once. Leaving the app stops and
    // saves it (the host waits for that before the lock); a lock ends this screen.
    val retract = com.cairnlabs.core.ui.ember.rememberEmberRetract(com.cairnlabs.core.ui.ember.EmberPlace.RECORDER)
    if (recording) {
        val recorder = remember(vault) {
            host.newAudioRecorder(
                vault,
                onSaved = { audio.refresh() },
                onLost = { onNotice(com.cairnlabs.core.ui.recorderProblemText(com.cairnlabs.core.audio.RecorderProblem.LOCKED)) },
            )
        }
        // While it records, Back stops and saves first, so the screen does not follow the finger.
        val backPreview = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.RECORDER) { !recorder.active }
        DisposableEffect(recorder) {
            // Back stops and saves; it never throws a recording away.
            host.setBackHandler { if (recorder.active) recorder.stop() else recording = false }
            host.setBackPreview(backPreview)
            onDispose {
                host.setBackHandler(null)
                recorder.release()
                audio.refresh()
            }
        }
        // Ember (Android): the recorder grows out of the Record button; else the old arrival.
        Box(Modifier.fillMaxSize().then(if (com.cairnlabs.core.ui.ember.emberUi()) Modifier.emberRetractFrom(retract, com.cairnlabs.core.ui.ember.EmberKeys.RECORDER) else Modifier.arriveZoom())) {
            com.cairnlabs.core.ui.RecorderScreen(
                model = recorder,
                onClose = { recording = false },
                onOpenSettings = { recorder.microphone?.openSettings() },
            )
        }
    }
    // Ember (Android): a closed recorder goes back into the Record button.
    com.cairnlabs.core.ui.ember.EmberRetractBack(retract, open = recording)
}

@Composable
@NonSkippableComposable
private fun GalleryParts.PhoneCameraLayer(
    onNotice: (String?) -> Unit,
    firstCamera: Boolean,
    onFirstCameraDone: (FirstCameraEnd?) -> Unit,
) {
    val first by rememberUpdatedState(firstCamera)
    // P8.17: the phone's camera opens only once the vault camera has closed and let go of the
    // camera (its dispose runs before this effect). Coming back lands in the vault camera again,
    // in the same mode, unless something must be said on the grid (or the viewer was opened meanwhile).
    LaunchedEffect(openPhone, cameraOpen) {
        val mode = openPhone ?: return@LaunchedEffect
        if (cameraOpen) return@LaunchedEffect
        openPhone = null
        // Asked again: after a saved photo the phone's camera comes straight back for the next one.
        // Checked and held in one step (review I1), so an import running meanwhile cannot take the same place.
        val held = allowance.take(phoneCameraKind(mode)) ?: run {
            cameraStartMode = mode
            cameraOpen = true
            return@LaunchedEffect
        }
        phoneBusy = true
        val back = { outcome: com.cairnlabs.core.camera.PhoneCameraOutcome ->
            held()
            phoneBusy = false
            // P31.9: the first camera ends with its first shot; a shot lost on the way ends it without a word.
            val after = afterPhoneCamera(mode, outcome).let {
                if (first && outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED) AfterPhoneCamera.GRID else it
            }
            if (first && after == AfterPhoneCamera.GRID) {
                onFirstCameraDone(FirstCameraEnd.SAVED_BY_PHONE_CAMERA.takeIf { outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED })
            }
            if (viewing == null && confirmShare == null) {
                when (after) {
                    AfterPhoneCamera.PHONE_CAMERA -> openPhone = mode
                    AfterPhoneCamera.VAULT_CAMERA -> {
                        cameraStartMode = mode
                        cameraOpen = true
                    }
                    AfterPhoneCamera.GRID -> cornerShots[0] = null
                }
            }
        }
        when (mode) {
            com.cairnlabs.core.camera.CaptureMode.PHOTO -> takePhoneCameraPhoto(host, model, onNotice, then = back)
            com.cairnlabs.core.camera.CaptureMode.VIDEO -> recordPhoneCameraVideo(host, model, onNotice, { savingVideo = it }, then = back)
        }
    }
    if (phoneCover) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = androidx.compose.ui.Alignment.Center) {
            BusyRing(color = androidx.compose.ui.graphics.Color.White)
        }
    }
}

/** P33.11: the host's own Camera button ([AppHost.cameraAsk]): opens the camera as the Photos tab's does. */
@Composable
@NonSkippableComposable
private fun GalleryParts.CameraAskEffect() {
    val ask = host.cameraAsk ?: return
    LaunchedEffect(ask) {
        host.cameraAskTaken()
        if (cameraOpen || viewing != null || vault.isLocked) return@LaunchedEffect
        cameraStartMode = com.cairnlabs.core.camera.CaptureMode.PHOTO
        // P23.6: inside an album, what the camera takes goes into it.
        ask.album?.let {
            model.startAlbumFill(it)
            fillingAlbum = true
        }
        if (ask.scan) {
            scanIntoFolder = ask.folder
            scanPresetName = ask.scanName
            cameraStartScan = true
        }
        cameraForNote = ask.forNote
        cameraOpen = true
    }
}

/** P33.11: gives the open camera to a host that draws it itself, and takes it back when the camera goes. */
@Composable
@NonSkippableComposable
private fun GalleryParts.HandCameraOver(
    camera: com.cairnlabs.core.camera.CameraModel,
    scan: com.cairnlabs.core.scan.ScanModel,
    askElsewhere: Array<((() -> Unit) -> Unit)?>,
    onClose: () -> Unit,
    onFinish: (com.cairnlabs.core.format.v2.ItemV2?) -> Unit,
    onOpenPhoto: (com.cairnlabs.core.format.v2.ItemV2) -> Unit,
    firstShotProof: Boolean,
    onFirstShotProofShown: () -> Unit,
    firstCamera: Boolean,
) {
    // Read through the newest, so a handoff made once always does what this frame would.
    val close by androidx.compose.runtime.rememberUpdatedState(onClose)
    val finish by androidx.compose.runtime.rememberUpdatedState(onFinish)
    val open by androidx.compose.runtime.rememberUpdatedState(onOpenPhoto)
    val proofShown by androidx.compose.runtime.rememberUpdatedState(onFirstShotProofShown)
    DisposableEffect(camera, scan) {
        val handoff = com.cairnlabs.core.camera.CameraHandoff(
            camera = camera,
            scan = scan,
            cornerItem = { if (vault.isLocked) null else camera.corner.newest(vault.items) },
            onClose = { close() },
            onFinish = { finish(it) },
            onOpenPhoto = { open(it) },
            firstShotProof = firstShotProof,
            onFirstShotProofShown = { proofShown() },
            firstCamera = firstCamera,
        )
        askElsewhere[0] = handoff::askDiscard
        host.cameraShown(handoff)
        onDispose {
            askElsewhere[0] = null
            host.cameraShown(null)
        }
    }
}

/** P33.11: the photo opened from the camera's corner, for a host that draws it itself; closing it goes back to the camera. */
@Composable
@NonSkippableComposable
private fun GalleryParts.HandCameraPhotoOver(index: Int) {
    val item = model.items.getOrNull(index)
    DisposableEffect(index) {
        if (item == null) {
            closeViewer()
            fromCamera = false
        } else {
            host.cameraPhotoShown(
                com.cairnlabs.core.camera.CameraPhoto(item) {
                    model.refresh()
                    closeViewer()
                    fromCamera = false
                },
            )
        }
        onDispose { host.cameraPhotoShown(null) }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.CameraLayer(
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
    firstShotProof: Boolean,
    onFirstShotProofShown: () -> Unit,
    firstCamera: Boolean,
    onFirstCameraDone: (FirstCameraEnd?) -> Unit,
    phoneCameraExplained: Boolean,
    onPhoneCameraExplained: () -> Unit,
    phoneVideoExplained: Boolean,
    onPhoneVideoExplained: () -> Unit,
) {
    // The camera opens over the grid too (P7.1); a lock ends this screen, which closes it.
    // Leaving the app ends the camera screen: the camera is released at once, and a
    // recording is saved without it (P7.3). Seen on return, if the vault is still open.
    DisposableEffect(host) {
        val remove = host.background {
            // P31.9: leaving the app ends the first camera for good (not the trip to the phone's camera, which is closed already).
            if (cameraOpen) onFirstCameraDone(null)
            cameraOpen = false
        }
        onDispose { remove() }
    }
    CameraAskEffect()
    // Ember (Android): the camera opens out of its button and goes back into it; with no picture, as the preview is a
    // surface of its own.
    val retract = com.cairnlabs.core.ui.ember.rememberEmberRetract(com.cairnlabs.core.ui.ember.EmberPlace.CAMERA, picture = false)
    if (cameraOpen) {
        // P36.13: the camera and the scanner are laid out, and turn their pictures, for an upright screen only.
        DisposableEffect(host) {
            host.setKeepUpright(true)
            onDispose { host.setKeepUpright(false) }
        }
        // P36.4 (A1): nor may the page under it have the camera or the scanner in its own picture.
        com.cairnlabs.core.ui.ember.EmberNoPictures()
        // P18.6: the pages of a scan in progress, in memory only. They are wiped when the camera screen ends, for any
        // reason (Close, Back, leaving the app, a lock), by the disposal below.
        // A note waiting for an attachment (P18.10) links whatever is new when its camera closes, so its camera may scan;
        // the scan then stays with the note and the screen stays on the Notes tab.
        // (P18.7 did this for incidents.)
        val forNote = attachBefore != null || cameraForNote
        // P31.9: a scan was saved by this camera, for how the first camera ends.
        val scanned = remember(vault) { booleanArrayOf(false) }
        val scan = remember(vault) {
            lateinit var made: com.cairnlabs.core.scan.ScanModel
            made = host.newScan(vault) { saved ->
                // The folder chosen on the Save page (the one open when the scanner was, unless changed). P21.34: the
                // Saved page stays up; where to go next is its choice.
                scanned[0] = true
                filesTab.scanned(saved, made.destination)
                addedSomething()
            }
            // P36.9: the new look's editor is one window. Set before the first page. The iPhone's scan has it already
            // ([AppHost.newScan]), without the new look.
            if (host.emberUi) made.oneWindow = true
            // P20.4: a scan started from an open folder is offered that folder.
            made.setDestination(scanIntoFolder, forNote)
            scanPresetName?.let { made.presetName(it) }
            made
        }
        // What waits for the answer to "discard the scan?": leaving the camera, for any of its ways out.
        var afterDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }
        // Read once: this camera is one that was left for its corner photo.
        val backFromViewer = remember(vault) { cameraReturn }
        val camera = remember(vault) {
            host.newCamera(vault, onSaved = model::added, scan = scan).also {
                if (backFromViewer?.second == com.cairnlabs.core.camera.Lens.FRONT) it.switchLens()
                it.selectMode(backFromViewer?.first ?: cameraStartMode)
                if (cameraStartScan) it.selectScan()
                it.corner = cornerShots[0] ?: it.corner.also { shots -> cornerShots[0] = shots }
            }
        }
        // P22.9: what Back closes before it leaves the camera.
        val panels = remember(camera) { com.cairnlabs.core.ui.CameraPanels() }
        // P33.11: on iPhone the host asks the question ([CameraHandoff.askDiscard]).
        val askElsewhere = remember(vault) { arrayOfNulls<(() -> Unit) -> Unit>(1) }
        // Closing the camera ends its scan, so pages still held are asked about first (P18.6).
        val keepingScan: (leave: () -> Unit) -> Unit = { leave ->
            val ask = askElsewhere[0]
            if (scan != null && scan.pageCount > 0) { if (ask != null) ask(leave) else afterDiscard = leave } else leave()
        }
        val endFirstCamera = { open: Boolean ->
            if (firstCamera) {
                onFirstCameraDone(if (open) FirstCameraEnd.SAVED_TO_OPEN else if (camera.lastSaved != null || scanned[0]) FirstCameraEnd.SAVED else FirstCameraEnd.NOTHING)
            }
        }
        val leaveCamera = { keepingScan {
            camera.close {
                cameraOpen = false
                endFirstCamera(false)
            }
        } }
        if (firstCamera) {
            val end = firstCameraEnds(
                saved = camera.lastSaved != null,
                busy = camera.recording || camera.videoSaving != null || camera.saving > 0 || camera.taking,
                status = camera.status,
                scanning = scan.step != com.cairnlabs.core.scan.ScanStep.CAMERA || scan.pageCount > 0,
            )
            LaunchedEffect(camera, end) {
                if (end != null) {
                    camera.close {
                        cameraOpen = false
                        onFirstCameraDone(end)
                    }
                }
            }
        }
        // P21.34: the Saved page's ways out. A note's scan goes back to the note, which attaches it as the camera closes.
        val finishScan: (com.cairnlabs.core.format.v2.ItemV2?) -> Unit = { open ->
            val folder = scan.destination
            // P23.2: a scan saved as photos leads to Photos, not Files.
            val photos = scan.saved?.photos == true
            camera.close {
                cameraOpen = false
                endFirstCamera(open != null && !photos && !forNote)
                if (!forNote) {
                    search.close()
                    if (photos) {
                        goTo(com.cairnlabs.core.ui.VaultTab.PHOTOS)
                    } else {
                        goTo(com.cairnlabs.core.ui.VaultTab.FILES)
                        if (!host.scanFinished(folder, open)) {
                            filesTab.showSaved(folder)
                            if (open != null) filesTab.open(open)
                        }
                    }
                }
            }
        }
        DisposableEffect(camera, scan) {
            cameraReturn = null
            // Close and Back wait for a photo being taken (P8.8); a lock or leaving the app does not.
            // On the scanner's pages Back goes one step back; from the camera with pages held, leaving asks first (P18.6).
            host.setBackHandler {
                when {
                    panels.closeQuick() -> Unit
                    scan != null && scan.step == com.cairnlabs.core.scan.ScanStep.SAVED -> finishScan(null)
                    scan == null || !scan.back() -> leaveCamera()
                }
            }
            onDispose {
                host.setBackHandler(null)
                camera.release()
                scan?.end()
                if (cameraReturn == null && openPhone == null) cornerShots[0] = null
                // P20.4: the Files tab's Scan opens the next camera in scan mode only when tapped again.
                if (attachBefore == null) cameraStartScan = false
                scanIntoFolder = null
                scanPresetName = null
                cameraForNote = false
                // The phone camera sheet belongs to this camera; it does not come back with the next one.
                explainPhone = null
            }
        }
        // Read again after a save or a delete: one deleted in the viewer is not offered, the one before it is.
        val corner = remember(camera, model.arranged, camera.corner.count) {
            if (vault.isLocked) null else camera.corner.newest(vault.items)
        }
        val openPhoto: (com.cairnlabs.core.format.v2.ItemV2) -> Unit = { item ->
            keepingScan {
                val index = model.items.indexOfFirst { it.id == item.id }
                if (index >= 0) {
                    cameraReturn = camera.mode to camera.lens
                    fromCamera = true
                    viewing = index
                }
                cameraOpen = false
            }
        }
        if (host.cameraElsewhere) {
            // P33.11: the iPhone's SwiftUI camera draws it all; the models and every rule above stay here.
            HandCameraOver(camera, scan, askElsewhere, leaveCamera, finishScan, openPhoto, firstShotProof && !firstCamera, onFirstShotProofShown, firstCamera)
            return
        }
        // Black at once and never scaled or faded, because the preview is a surface of its own (P22.11): only the
        // controls arrive. It leaves in the same frame (docs/DESIGN.md principle 3). Ember (Android): it is only cut
        // to a rect that grows out of the camera button, and a black one goes back into the button when it closes.
        Box(Modifier.emberRetractFrom(retract, com.cairnlabs.core.ui.ember.EmberKeys.CAMERA).emberReveal(com.cairnlabs.core.ui.ember.EmberKeys.CAMERA).fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
            CameraScreen(
                model = camera,
                arrives = true,
                firstShotProof = firstShotProof && !firstCamera,
                onFirstShotProofShown = onFirstShotProofShown,
                firstCamera = firstCamera,
                corner = corner,
                gallery = model,
                preview = { cameraModel, previewModifier -> host.CameraPreview(cameraModel, previewModifier) },
                onClose = leaveCamera,
                scan = scan,
                panels = panels,
                onOpenPhoto = openPhoto,
                onPhoneCamera = { mode ->
                    // Before the phone's camera opens, so no shot is taken and then thrown away (Phase 11 §4.2).
                    if (phoneCameraMayOpen(allowance, mode)) keepingScan {
                        val explained = if (mode == com.cairnlabs.core.camera.CaptureMode.VIDEO) phoneVideoExplained else phoneCameraExplained
                        // "Don't show this again" (install setting) skips the note for photos and videos alike.
                        if (explained || host.settings().hidePhoneCameraNote) {
                            camera.close {
                                openPhone = mode
                                cameraOpen = false
                            }
                        } else {
                            explainPhone = mode
                        }
                    }
                },
            )
        }
        // P18.6: the scanner's pages over the camera; the camera stays open under them for "Add a page" and "Retake".
        if (scan != null && scan.reviewing) {
            Box(Modifier.fillMaxSize()) {
                ScanScreen(scan, onClose = leaveCamera, onOpen = { finishScan(it) }, onDone = { finishScan(null) })
            }
        }
        val leaving = afterDiscard
        if (leaving != null && scan != null) {
            com.cairnlabs.core.ui.DiscardScanSheet(
                pages = scan.pageCount,
                onDiscard = {
                    afterDiscard = null
                    leaving()
                },
                onKeep = { afterDiscard = null },
            )
        }
        explainPhone?.let { mode ->
            com.cairnlabs.core.ui.PhoneCameraSheet(
                mode = mode,
                onOpen = { dontShowAgain ->
                    explainPhone = null
                    if (dontShowAgain) host.updateSettings(host.settings().copy(hidePhoneCameraNote = true))
                    if (mode == com.cairnlabs.core.camera.CaptureMode.VIDEO) onPhoneVideoExplained() else onPhoneCameraExplained()
                    camera.close {
                        openPhone = mode
                        cameraOpen = false
                    }
                },
                onStay = { explainPhone = null },
            )
        }
    }
    com.cairnlabs.core.ui.ember.EmberRetractBack(retract, open = cameraOpen, container = androidx.compose.ui.graphics.Color.Black)
}

@Composable
@NonSkippableComposable
private fun GalleryParts.ViewerLayer() {
    viewing?.let { start ->
        // P33.11: over the iPhone's SwiftUI camera, the photo from its corner is SwiftUI's too.
        if (fromCamera && host.cameraElsewhere) {
            HandCameraPhotoOver(start)
            return
        }
        val viewer = remember(vault, start) { host.newViewer(vault, { model.items }, start) }
        // P22.4: flies in from the tile and back to it; from the camera it opens and closes as before.
        val flight = com.cairnlabs.core.ui.rememberViewerFlight(
            key = viewer,
            tiles = photoTiles.takeIf { !fromCamera },
            openOn = model.items.getOrNull(start)?.id,
            instant = fromCamera,
            onClosed = closeViewer,
        )
        DisposableEffect(viewer) {
            viewerFlight[0] = flight
            holdViewerBack()
            onDispose {
                if (viewerFlight[0] === flight) viewerFlight[0] = null
                host.setBackHandler(null)
                viewer.dispose()
                fromCamera = false
            }
        }
        // P22.9: from the camera's corner the viewer waits, on black, for its photo, so that it arrives in one
        // movement with the picture in it. Not for long: a slow photo gets the viewer's own stand-in.
        val opened = remember(viewer) { model.items.getOrNull(start) }
        var waitedEnough by remember(viewer) { mutableStateOf(false) }
        LaunchedEffect(viewer) {
            kotlinx.coroutines.delay(VIEWER_WAIT_MS)
            waitedEnough = true
        }
        // P22.15: from the camera, its photo goes to the graphics chip while the screen is still black, so the zoom in
        // does not start with a pause (about 50 ms for a 4096 px photo).
        val first = opened?.let { viewer.state(it) }
        var uploaded by remember(viewer) { mutableStateOf(false) }
        LaunchedEffect(viewer, first is com.cairnlabs.core.viewer.PageState.Shown) {
            val shown = first as? com.cairnlabs.core.viewer.PageState.Shown ?: return@LaunchedEffect
            if (!fromCamera) return@LaunchedEffect
            shown.image.prepareToDraw()
            repeat(com.cairnlabs.core.ui.UPLOAD_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            uploaded = true
        }
        val ready = viewerMayArrive(fromCamera, waitedEnough, first, uploaded)
        // Flown in from its tile, it does not zoom in as well.
        val arrival = if (flight.fliesIn) Modifier else Modifier.arriveZoom(backdrop = androidx.compose.ui.graphics.Color.Black, covered = fromCamera, ready = ready)
        Box(Modifier.fillMaxSize().then(arrival)) {
            ViewerScreen(
                model = viewer,
                gallery = model,
                flight = flight,
                onClose = closeViewer,
                onVideoShown = { viewerOnVideo = it },
                onImmersive = host::setSystemBarsHidden,
                newVideo = { item -> host.newVideo(vault, item) },
                videoSurface = { video, surfaceModifier -> host.VideoSurface(video, surfaceModifier) },
                onShare = { confirmShare = it },
                // P21.22: a photo or video saved where the owner chooses, exactly as stored (an MKV too).
                onSaveToDevice = { item ->
                    host.exportFile(vault, item) { outcome -> viewerSaveNotice = com.cairnlabs.core.ui.exportNotice(outcome) }
                },
                saveNotice = viewerSaveNotice,
                onDismissSaveNotice = { viewerSaveNotice = null },
                // P16.7: after a save the grid is re-read; a replaced original drops out of it.
                newEdit = { item, w, h -> host.newPhotoEdit(vault, item, w, h) { model.refresh() } },
                onShareWithPicture = { item, picture ->
                    sharePicture = picture
                    confirmShare = listOf(item)
                },
                keepScreenOn = host::setKeepScreenOn,
                // P21.5: while the editor is open, Back asks before dropping its changes.
                holdBack = { onBack ->
                    val current by rememberUpdatedState(onBack)
                    DisposableEffect(Unit) {
                        host.setBackHandler { current() }
                        // Back to the viewer's own Back, if the viewer is still there.
                        onDispose { if (viewing != null) holdViewerBack() else host.setBackHandler(null) }
                    }
                },
                // P34.6: a photo seen at the three Drive qualities, with their sizes; the choice is for the whole set.
                newQualityCompare = { item ->
                    val now = vault.activeSync?.let { com.cairnlabs.core.quality.PhotoQuality.of(it.meta.quality) }
                        ?: com.cairnlabs.core.quality.PhotoQuality.ORIGINAL
                    host.newQualityCompare(vault, item, now)
                },
                onChooseQuality = if (vault.activeSync != null) ({ q -> host.setDriveQuality(vault, q) {} }) else null,
                // P18.6: "Make a scan" on a photo: one page, edited over the viewer (below).
                onMakeScan = { item ->
                    lateinit var made: com.cairnlabs.core.scan.ScanModel
                    made = host.newScan(vault) { saved ->
                        filesTab.scanned(saved, made.destination)
                        addedSomething()
                    }
                    made.oneWindow = host.emberUi
                    made.addPhoto(item)
                    viewerScan = made
                },
            )
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.ViewerScanLayer(goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit) {
    // P18.6: the pages of a scan made from a photo, over the viewer. Back goes one step back, and from the first step
    // closes the scan and leaves the viewer open; it does nothing while the PDF is being made. Ending the scan wipes
    // its page; so does the viewer going.
    if (viewing != null) {
        viewerScan?.let { scan ->
            // The Saved page's ways out: Files, in the folder chosen, with the new scan open if asked for.
            val finishScan: (com.cairnlabs.core.format.v2.ItemV2?) -> Unit = { open ->
                val folder = scan.destination
                val photos = scan.saved?.photos == true
                viewerScan = null
                // To the new file, not back to a camera the viewer came from.
                cameraReturn = null
                cornerShots[0] = null
                viewing = null
                search.close()
                if (photos) {
                    goTo(com.cairnlabs.core.ui.VaultTab.PHOTOS)
                } else {
                    goTo(com.cairnlabs.core.ui.VaultTab.FILES)
                    filesTab.showSaved(folder)
                    if (open != null) filesTab.open(open)
                }
            }
            // P36.9: a changed scan of a photo is in memory only: every way of closing it asks first.
            var asking by remember(scan) { mutableStateOf(false) }
            val close = { if (scan.wouldLoseChanges) asking = true else viewerScan = null }
            DisposableEffect(scan) {
                host.setBackHandler {
                    when {
                        scan.step == com.cairnlabs.core.scan.ScanStep.SAVED -> finishScan(null)
                        !scan.back() -> close()
                    }
                }
                onDispose {
                    scan.end()
                    if (viewerScan === scan) viewerScan = null
                    // Back to the viewer's own Back, if the viewer is still there.
                    if (viewing != null) holdViewerBack() else host.setBackHandler(null)
                }
            }
            // P36.4 (A1): the scanner is never in a picture of the page under it.
            com.cairnlabs.core.ui.ember.EmberNoPictures()
            Box(Modifier.fillMaxSize()) {
                ScanScreen(scan, onClose = close, onOpen = { finishScan(it) }, onDone = { finishScan(null) })
            }
            if (asking) {
                com.cairnlabs.core.ui.DiscardScanSheet(pages = scan.pageCount, onDiscard = { viewerScan = null }, onKeep = { asking = false })
            }
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.ShareLayer() {
    // P9.1's dialogs, over the grid or the viewer.
    val endShareQuestion = {
        confirmShare = null
        sharePicture = null
        shareOptions = com.cairnlabs.core.share.ShareOptions()
    }
    confirmShare?.takeIf { shareCrop == null }?.let { items ->
        val picture = sharePicture
        val one = items.singleOrNull()?.takeIf { it.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO }
        com.cairnlabs.core.ui.ConfirmShareDialog(
            items,
            onShare = {
                val chosen = shareOptions
                endShareQuestion()
                model.clearSelection()
                audio.choice.clear()
                share.start(items, chosen)
            },
            onDismiss = endShareQuestion,
            options = shareOptions,
            onOptions = { shareOptions = it },
            // Cropping needs the picture on screen, so it is offered from the viewer for one photo.
            onCrop = if (one != null && picture != null) {
                { shareCrop = host.newPhotoEdit(vault, one, picture.width.toFloat(), picture.height.toFloat()) {} }
            } else {
                null
            },
        )
    }
    shareCrop?.let { cropModel ->
        val picture = sharePicture
        if (picture == null) {
            shareCrop = null
        } else {
            DisposableEffect(cropModel) {
                host.setBackHandler { shareCrop = null }
                // Back to the viewer's own Back, if the crop was opened from it.
                onDispose { if (viewing != null) holdViewerBack() else host.setBackHandler(null) }
            }
            Box(Modifier.fillMaxSize()) {
                com.cairnlabs.core.ui.PhotoEditScreen(
                    cropModel,
                    picture,
                    onClose = { shareCrop = null },
                    onUseCrop = { crop, turn ->
                        shareOptions = shareOptions.copy(crop = crop, rotation = turn)
                        shareCrop = null
                    },
                )
            }
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.IncomingShareDialog() {
    // P9.2: items shared from another app, after the unlock: asked once, then the file import (photos and videos as the picker adds them).
    val incoming = host.incoming
    if (incoming.waiting && com.cairnlabs.core.imports.ImportActivity.canStart(import, shareImport, fileImport, audioImport) && viewing == null && !cameraOpen) {
        val count = incoming.items.size
        VaultDialog(
            title = com.cairnlabs.core.imports.IncomingShare.question(count),
            onDismiss = incoming::drop,
            confirm = DialogAction(
                "Save",
                {
                    model.closeAlbum()
                    shareImport.start(incoming.take())
                },
                DialogStyle.FILLED,
            ),
            dismiss = DialogAction("Cancel", incoming::drop),
            text = listOfNotNull(
                com.cairnlabs.core.imports.IncomingShare.capNote(incoming.sent),
                com.cairnlabs.core.imports.IncomingShare.promise(count),
            ).joinToString("\n\n"),
            icon = com.cairnlabs.core.ui.theme.VaultIcons.AddPhotoAlternate,
        )
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.UndoBars() {
    // P16.2: "Moved to Recently deleted · Undo" for 5 s after a delete, on whichever screen it happened
    // (grid, viewer, Audio, Files, Notes). A lock ends this screen and the bar with it. Opening the
    // camera ends the offer too, so the bar does not come back, with a fresh 5 s, when it closes.
    LaunchedEffect(cameraOpen) { if (cameraOpen) { model.clearUndo(); model.clearMoveUndo() } }
    if (!cameraOpen) {
        // P36.3: never over a button (undoSpot). A scan made from a photo counts as the scan flow.
        val spot = com.cairnlabs.core.ui.undoSpot(
            cameraOrScan = viewing != null && viewerScan != null,
            overViewer = viewing != null,
            overVideo = viewing != null && viewerOnVideo,
            tabsRoom = com.cairnlabs.core.ui.tabsHeight(),
        )
        val barAlignment = if (spot.top) androidx.compose.ui.Alignment.TopCenter else androidx.compose.ui.Alignment.BottomCenter
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = barAlignment) {
            val barPadding = if (spot.top) Modifier.padding(top = spot.gap) else Modifier.padding(bottom = spot.gap)
            com.cairnlabs.core.ui.UndoBar(
                shown = model.lastDeleted,
                onUndo = { model.undoLastDelete { files.refresh(); audio.refresh(); notes.refresh(); journal.refresh() } },
                onTimeout = model::clearUndo,
                modifier = barPadding,
                text = com.cairnlabs.core.ui.movedToDeletedText(model.lastDeleted.size),
            )
            // Albums rework: "Moved to <album> · Undo" after a move from the main grid. The model keeps
            // it and the delete bar from showing together (the newer action wins).
            val moved = model.lastMoved
            com.cairnlabs.core.ui.UndoBar(
                shown = moved?.ids ?: emptyList(),
                onUndo = { model.undoLastMove() },
                onTimeout = model::clearMoveUndo,
                modifier = barPadding,
                text = "Moved to ${moved?.albumName ?: ""}",
            )
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.GallerySheets() {
    // P36.7: five or more chosen in Audio or Notes ask first, as on Photos and Files.
    if (chosenDelete.asking > 0) {
        com.cairnlabs.core.ui.DeleteItemsDialog(chosenDelete.asking, onConfirm = chosenDelete::confirm, onDismiss = chosenDelete::cancel)
    }
    if (share.running) com.cairnlabs.core.ui.ShareProgressDialog(share)
    share.summary?.let { com.cairnlabs.core.ui.ShareSummaryDialog(it, onDismiss = share::dismissSummary) }
    // P23.5, P23.6: what the launcher added for Get started.
    pinFlow?.added?.takeIf { it.isNotEmpty() }?.let { com.cairnlabs.core.ui.ShortcutsAddedSheet(it, onDone = pinFlow::dismiss) }
    if (guideNeedsPro) {
        com.cairnlabs.core.ui.ProSheet(com.cairnlabs.core.ui.ProReason.Feature(com.cairnlabs.core.pro.ProFeature.CAPTURE_WHILE_LOCKED)) { guideNeedsPro = false }
    }
    // Phase 11 §4.2: an add the free limit refused, over the camera, the editor, the scanner or the note that asked.
    allowance.refused?.let { com.cairnlabs.core.ui.ProSheet(com.cairnlabs.core.ui.ProReason.Limit(it), onDismiss = allowance::dismiss) }
}

/** Which limit a phone-camera shot counts against. */
internal fun phoneCameraKind(mode: com.cairnlabs.core.camera.CaptureMode): com.cairnlabs.core.limits.LimitKind =
    if (mode == com.cairnlabs.core.camera.CaptureMode.VIDEO) com.cairnlabs.core.limits.LimitKind.VIDEOS else com.cairnlabs.core.limits.LimitKind.PHOTOS

/** Whether the phone's camera may be opened for [mode]; if not, [allowance] says why. */
internal fun phoneCameraMayOpen(allowance: com.cairnlabs.core.limits.ItemAllowance, mode: com.cairnlabs.core.camera.CaptureMode): Boolean =
    allowance.check(phoneCameraKind(mode))

/**
 * P8.6: the phone's own camera app takes one photo into the vault. The grid
 * refreshes after a saved one; a lost or refused one is said once on the home
 * screen (after the next unlock, if the vault locked meanwhile).
 */
private fun takePhoneCameraPhoto(
    host: AppHost,
    gallery: com.cairnlabs.core.gallery.GalleryModel<*>,
    onNotice: (String?) -> Unit,
    then: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit = {},
) {
    host.takePhoneCameraPhoto { outcome ->
        then(outcome)
        when (outcome) {
            com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED -> gallery.added()
            com.cairnlabs.core.camera.PhoneCameraOutcome.CANCELLED,
            com.cairnlabs.core.camera.PhoneCameraOutcome.BUSY -> {}
            else -> onNotice(phoneCameraNotice(outcome))
        }
    }
}

/**
 * P8.7: the phone's own camera app records one video into the vault.
 * [onSaving] gets 0..1 while it is encrypted after the camera comes back, and
 * null when that ends. A lost or refused one is said once on the home screen
 * (after the next unlock, if the vault locked meanwhile).
 */
private fun recordPhoneCameraVideo(
    host: AppHost,
    gallery: com.cairnlabs.core.gallery.GalleryModel<*>,
    onNotice: (String?) -> Unit,
    onSaving: (Float?) -> Unit,
    then: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit = {},
) {
    host.recordPhoneCameraVideo(onProgress = { onSaving(it) }) { outcome ->
        onSaving(null)
        then(outcome)
        when (outcome) {
            com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED -> gallery.added()
            com.cairnlabs.core.camera.PhoneCameraOutcome.CANCELLED,
            com.cairnlabs.core.camera.PhoneCameraOutcome.BUSY -> {}
            else -> onNotice(phoneCameraNotice(outcome, video = true))
        }
    }
}

/**
 * What to say about a phone-camera photo, or a [video] (P8.7), that was not
 * saved; null when nothing needs saying.
 */
internal fun phoneCameraNotice(outcome: com.cairnlabs.core.camera.PhoneCameraOutcome, video: Boolean = false): String? = when (outcome) {
    com.cairnlabs.core.camera.PhoneCameraOutcome.LOCKED ->
        if (video) {
            "The vault locked before that video was saved, so it was deleted. That happens when the screen turns off " +
                "while the phone's camera is open, or when you leave the vault while the video is being saved."
        } else {
            "The vault locked while the phone's camera was open, so that photo was deleted, not saved."
        }
    com.cairnlabs.core.camera.PhoneCameraOutcome.NO_PERMISSION ->
        "The phone's camera needs camera access. You can allow it in the phone's settings for $VAULT_APP_NAME."
    com.cairnlabs.core.camera.PhoneCameraOutcome.NO_CAMERA_APP ->
        if (video) "No camera app on this phone can record a video for the vault." else "No camera app on this phone can take a photo for the vault."
    com.cairnlabs.core.camera.PhoneCameraOutcome.FAILED ->
        if (video) "That video could not be saved, so it was deleted." else "That photo could not be saved, so it was deleted."
    com.cairnlabs.core.camera.PhoneCameraOutcome.NO_SPACE ->
        "There is too little free space on this phone to record a video for the vault."
    com.cairnlabs.core.camera.PhoneCameraOutcome.MISSING ->
        "The phone's camera did not put the video where the vault asked, so nothing was saved. " +
            "If it kept a copy in your gallery, the vault cannot see it or delete it."
    else -> null
}

/**
 * P8.17: after the phone's camera, back into the vault camera when nothing
 * needs saying; a loss or a refusal stays on the grid, where its notice shows.
 */
internal fun backToCameraAfter(outcome: com.cairnlabs.core.camera.PhoneCameraOutcome): Boolean =
    phoneCameraNotice(outcome) == null && phoneCameraNotice(outcome, video = true) == null

/** Where the phone camera hands back to. */
internal enum class AfterPhoneCamera { PHONE_CAMERA, VAULT_CAMERA, GRID }

/** P31.9: how the first camera after setup ended, and the note it leaves. */
enum class FirstCameraEnd(val note: String, val saved: Boolean = true) {
    SAVED("Saved straight to your vault. Not in your gallery, not anywhere else on your phone. Next: move photos in from your gallery."),

    /** P36.10: Open was tapped on the scan's Saved page: it opens after the start pages. */
    SAVED_TO_OPEN(SAVED.note),

    /** P36.10: by the phone's own camera app, which may keep a copy of its own (THREAT_MODEL T1). */
    SAVED_BY_PHONE_CAMERA("Saved to your vault. Some camera apps keep their own copy, so check your gallery. Next: move photos in from your gallery."),
    NOTHING("Move photos in from your gallery.", saved = false),
}

/** The newest thing in a vault that was just made: what its first camera saved. */
internal fun newestItem(vault: UnlockedVaultV2): com.cairnlabs.core.format.v2.ItemV2? =
    if (vault.isLocked) null else vault.items.maxByOrNull { it.addedAt }

/**
 * P36.10: the pages after the first camera, [end], or null for none: the old look, a share waiting to be saved, or
 * nothing to say. The shortcut is Pro's after the trial (P24.R), so it is not offered then; the price is for whoever
 * has not paid.
 */
internal fun startPagesAfter(host: AppHost, end: FirstCameraEnd?): com.cairnlabs.core.ui.StartPages? {
    if (host.startPagesElsewhere) return if (host.incoming.waiting) null else host.openVault()?.let { proofAlone(firstShot(it, end), end) }
    if (!host.emberUi || host.incoming.waiting) return null
    val vault = host.openVault() ?: return null
    val shot = firstShot(vault, end)
    val status = host.proPaywall?.view?.value?.status
    return com.cairnlabs.core.ui.StartPages(
        shot,
        shortcut = host.cameraWhileLocked != null && host.proAllows(com.cairnlabs.core.pro.ProFeature.CAPTURE_WHILE_LOCKED),
        price = status is com.cairnlabs.core.pro.ProStatus.Trial || status is com.cairnlabs.core.pro.ProStatus.Free,
        openAfter = end == FirstCameraEnd.SAVED_TO_OPEN,
    ).takeIf { it.steps.isNotEmpty() }
}

/** What the first camera left in [vault], or null if it saved nothing. */
internal fun firstShot(vault: UnlockedVaultV2, end: FirstCameraEnd?): com.cairnlabs.core.ui.FirstShot? =
    if (end?.saved == true) newestItem(vault)?.let { newest ->
        com.cairnlabs.core.ui.FirstShot(newest, byPhoneCamera = end == FirstCameraEnd.SAVED_BY_PHONE_CAMERA, count = vault.items.count { it.mediaType == newest.mediaType })
    } else null

/** P33.22 (iPhone): the proof and nothing else, null with no shot. The shortcut (P33.15) and the price (P33.16) come later. */
internal fun proofAlone(shot: com.cairnlabs.core.ui.FirstShot?, end: FirstCameraEnd?): com.cairnlabs.core.ui.StartPages? =
    shot?.let { com.cairnlabs.core.ui.StartPages(it, shortcut = false, price = false, openAfter = end == FirstCameraEnd.SAVED_TO_OPEN) }

/** P36.1: the note [tab] shows: the first camera's ([FirstCameraEnd]) is shown on Photos only. */
internal fun noticeOn(tab: com.cairnlabs.core.ui.VaultTab, notice: String?): String? =
    notice?.takeUnless { tab != com.cairnlabs.core.ui.VaultTab.PHOTOS && FirstCameraEnd.entries.any { end -> end.note == notice } }

/**
 * P31.9: whether the first camera closes by itself: once its first photo or video is in the vault, or when there is no
 * camera to use (not allowed, none, failed). Never while it is [busy] or a scan is in hand ([scanning]), whose own
 * Saved page leads out.
 */
internal fun firstCameraEnds(saved: Boolean, busy: Boolean, status: com.cairnlabs.core.camera.CameraStatus, scanning: Boolean): FirstCameraEnd? = when {
    busy || scanning -> null
    saved -> FirstCameraEnd.SAVED
    status == com.cairnlabs.core.camera.CameraStatus.DENIED || status == com.cairnlabs.core.camera.CameraStatus.NO_CAMERA ||
        status == com.cairnlabs.core.camera.CameraStatus.ERROR -> FirstCameraEnd.NOTHING
    else -> null
}

/**
 * Where to go after the phone's camera (2026-11-16, asked for on the S25):
 * a saved photo goes straight back to the phone camera for the next one, so
 * several can be taken in a row; Back there (a cancel) ends the run in the
 * vault camera. A video goes back to the vault camera. A loss or refusal
 * stays on the grid ([backToCameraAfter]).
 */
internal fun afterPhoneCamera(mode: com.cairnlabs.core.camera.CaptureMode, outcome: com.cairnlabs.core.camera.PhoneCameraOutcome): AfterPhoneCamera = when {
    mode == com.cairnlabs.core.camera.CaptureMode.PHOTO && outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED -> AfterPhoneCamera.PHONE_CAMERA
    backToCameraAfter(outcome) -> AfterPhoneCamera.VAULT_CAMERA
    else -> AfterPhoneCamera.GRID
}

/**
 * Whether the dark screen covers the grid while the phone's own camera is
 * [opening] or [busy] (open, or its shot being saved). Not under the vault
 * camera, and not while a video's saving progress is shown.
 */
internal fun phoneCameraCover(opening: Boolean, busy: Boolean, cameraOpen: Boolean, savingVideo: Boolean): Boolean =
    (opening || busy) && !cameraOpen && !savingVideo

/** The longest a viewer opened from the camera stays black waiting for its photo. */
internal const val VIEWER_WAIT_MS = 1_500L

/**
 * Whether the viewer may start arriving: at once, except from the camera, where it waits until its [first] page has
 * something to show (a photo, a video's page, or the word that there will be none) or it has [waitedEnough]. A photo
 * also waits until it is [uploaded] to the graphics chip (P22.15), so the zoom in does not start with a pause.
 */
internal fun viewerMayArrive(
    fromCamera: Boolean,
    waitedEnough: Boolean,
    first: com.cairnlabs.core.viewer.PageState<*>?,
    uploaded: Boolean = true,
): Boolean =
    !fromCamera || waitedEnough ||
        (first != com.cairnlabs.core.viewer.PageState.Loading && (first !is com.cairnlabs.core.viewer.PageState.Shown<*> || uploaded))

/**
 * P36.4: what a Back gesture on [place] moves while the finger is down; null off Ember. Set it right after the handler.
 * [leaves]: whether Back would leave the page just then. The pads and the recovery words never get one: they stand
 * still (DESIGN principles 3 and 4).
 */
@Composable
private fun pageBack(
    place: com.cairnlabs.core.ui.ember.EmberPlace = com.cairnlabs.core.ui.ember.EmberPlace.PAGE,
    leaves: () -> Boolean = { true },
): BackPreview? {
    val pictures = com.cairnlabs.core.ui.ember.LocalEmberPictures.current ?: return null
    val ask by rememberUpdatedState(leaves)
    return remember(pictures, place) { pictures.preview(place) { ask() } }
}

/** P10.7g: the Automatic backup page, opened from Settings. Back and the arrow return to Settings. */
@Composable
private fun AutoBackup(
    host: AppHost,
    model: com.cairnlabs.core.backup.auto.AutoBackupModel?,
    modifier: Modifier,
    onBack: () -> Unit,
    onWords: () -> Unit = {},
    onDriveBackups: () -> Unit = {},
) {
    if (model == null) {
        // Nothing to show: back to Settings rather than a blank page.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val backPreview = pageBack()
    DisposableEffect(onBack) {
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        onDispose { host.setBackHandler(null) }
    }
    // P19.5: read each time the page is shown; Recovery words returns here.
    val open = host.openVault()?.takeIf { !it.isLocked }
    val wordsSaved = open?.wordsSaved ?: true
    // P34.6: shown only while this vault syncs with a Drive set (a decoy never does).
    var quality by remember(open) {
        mutableStateOf(open?.activeSync?.let { com.cairnlabs.core.quality.PhotoQuality.of(it.meta.quality) })
    }
    // P36.8: Ember's one Backup page also has the words, how to restore, and the reminder, as Backup and recovery has.
    var reminderDays by remember(open) { mutableStateOf(open?.manifest?.areaSettings?.backupReminderDays ?: 0L) }
    var reminderFailed by remember(open) { mutableStateOf(false) }
    val more = com.cairnlabs.core.ui.BackupPageMore(
        wordsState = open?.let { com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(it.wordsKept, it.wordsSaved) },
        reminderDays = reminderDays,
        onReminderDays = open?.let { v ->
            { days ->
                reminderFailed = false
                host.setBackupReminderDays(v, days) { ok -> if (ok) reminderDays = days else reminderFailed = true }
            }
        },
        reminderFailed = reminderFailed,
        onDismissReminderFailed = { reminderFailed = false },
        changes = { open?.let { com.cairnlabs.core.ui.backupChanges(it, host.nowMillis()) } ?: com.cairnlabs.core.ui.BackupChanges(unsealed = true) },
    )
    com.cairnlabs.core.ui.AutoBackupScreen(
        model, host::nowMillis, onBack, modifier, wordsSaved = wordsSaved, onWords = onWords, onDriveBackups = onDriveBackups,
        driveQuality = quality,
        onDriveQuality = { q -> open?.let { v -> host.setDriveQuality(v, q) { ok -> if (ok) quality = q } } },
        syncView = host.driveSyncView,
        onRemoveDevice = { d -> open?.let { v -> host.removeSyncDevice(v, d) { model.refresh() } } },
        onHeldDeletes = { keep -> open?.let { v -> host.decideHeldDeletes(v, keep) { model.refresh() } } },
        onDismissRevoked = { open?.let { v -> host.dismissRevokedNotice(v) } },
        more = more,
    )
}

/** P21.32: Backups on Google Drive, from the automatic backup page. Back and the arrow return there; the list is read on opening. */
@Composable
private fun DriveBackups(host: AppHost, autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?, modifier: Modifier, onBack: () -> Unit) {
    val model = remember(autoBackup) { autoBackup?.driveBackups() }
    if (model == null) {
        // Drive backup is off here (or turned off meanwhile): nothing to list.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val backPreview = pageBack()
    DisposableEffect(model) {
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        model.load()
        onDispose {
            host.setBackHandler(null)
            model.dispose()
        }
    }
    com.cairnlabs.core.ui.DriveBackupsScreen(model, host::nowMillis, onBack, modifier)
}

@Composable
private fun Storage(host: AppHost, modifier: Modifier, onBack: () -> Unit, onRecentlyDeleted: () -> Unit) {
    val vault = host.openVault() ?: return
    val model = remember(vault) { host.newStorage(vault) }
    val backPreview = pageBack()
    DisposableEffect(model) {
        model.load()
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        onDispose {
            host.setBackHandler(null)
            model.dispose()
        }
    }
    // Redrawn when Pro or the trial starts or ends while the page is open.
    com.cairnlabs.core.ui.proView()
    com.cairnlabs.core.ui.StorageScreen(
        model, onBack, onRecentlyDeleted, modifier,
        limited = !host.itemAllowance(vault).unlimited,
        asksAboutOriginals = host.asksAboutOriginals(),
        onAsksAboutOriginals = host::changeAsksAboutOriginals,
    )
}

/**
 * P16.2: Recently deleted. Opens from the gallery's ⋮ and from Storage; Back and the arrow go
 * back to whichever opened it. A photo or video opens in the viewer, read only, over the grid.
 * Opening the screen also runs the 30-day purge.
 */
@Composable
private fun RecentlyDeletedPage(host: AppHost, modifier: Modifier, onBack: () -> Unit, onDarkOverlay: (Boolean) -> Unit) {
    val vault = host.openVault() ?: return
    val model = remember(vault) { host.newRecentlyDeleted(vault) }
    var viewing by remember(vault) { mutableStateOf<Int?>(null) }
    // P22.4: the grid's tiles and the open viewer's flight, as on Photos.
    val tiles = remember(vault) { com.cairnlabs.core.ui.TileSpots() }
    val viewerFlight = remember(vault) { arrayOfNulls<com.cairnlabs.core.ui.ViewerFlight>(1) }
    DisposableEffect(model) {
        model.start()
        onDispose { model.dispose() }
    }
    // The viewer is always dark, like the gallery's (P8.2).
    DisposableEffect(viewing != null) {
        onDarkOverlay(viewing != null)
        onDispose { onDarkOverlay(false) }
    }
    // Back closes the viewer first, then clears a selection, then leaves the screen
    // (not the app: P16.2, see FEEDBACK on Back from Settings).
    val backPreview = pageBack { model.selection.isEmpty() }
    DisposableEffect(viewing != null) {
        val viewerOpen = viewing != null
        host.setBackHandler {
            when (recentlyDeletedBack(viewerOpen, selecting = model.selection.isNotEmpty())) {
                DeletedBack.CLOSE_VIEWER -> viewerFlight[0]?.close() ?: run { viewing = null }
                DeletedBack.CLEAR_SELECTION -> model.clearSelection()
                DeletedBack.LEAVE -> onBack()
            }
        }
        if (!viewerOpen) host.setBackPreview(backPreview)
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.RecentlyDeletedScreen(
        model = model,
        onBack = onBack,
        onOpen = { viewing = it },
        tiles = tiles,
        modifier = if (viewing != null) modifier.clearAndSetSemantics { } else modifier,
    )
    viewing?.let { start ->
        val viewer = remember(vault, start) { host.newViewer(vault, { model.viewable }, start) }
        val flight = com.cairnlabs.core.ui.rememberViewerFlight(
            key = viewer,
            tiles = tiles,
            openOn = model.viewable.getOrNull(start)?.id,
            instant = false,
            onClosed = { viewing = null },
        )
        DisposableEffect(viewer) {
            viewerFlight[0] = flight
            // After the Back handler above (set when the viewer opened), which clears any preview.
            host.setBackPreview(flight)
            onDispose {
                if (viewerFlight[0] === flight) viewerFlight[0] = null
                viewer.dispose()
            }
        }
        val arrival = if (flight.fliesIn) Modifier else Modifier.arriveZoom(backdrop = androidx.compose.ui.graphics.Color.Black)
        Box(Modifier.fillMaxSize().then(arrival)) {
            com.cairnlabs.core.ui.ViewerScreen(
                model = viewer,
                gallery = null,
                deleted = model,
                flight = flight,
                onClose = { viewing = null },
                onImmersive = host::setSystemBarsHidden,
                newVideo = { item -> host.newVideo(vault, item) },
                videoSurface = { video, surfaceModifier -> host.VideoSurface(video, surfaceModifier) },
            )
        }
    }
}

@Composable
private fun Settings(
    host: AppHost, modifier: Modifier, onChangeSecret: () -> Unit, onBackup: () -> Unit, onStorage: () -> Unit,
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?, onAutoBackup: () -> Unit,
    /** P21.3: the Vault tab's open group page, or null for the tab itself. */
    group: com.cairnlabs.core.ui.VaultGroup? = null,
    onGroup: (com.cairnlabs.core.ui.VaultGroup?) -> Unit = {},
    tabs: (@Composable (Modifier) -> Unit)? = null,
    pagesHeld: Boolean = false,
    decoyMayBeLost: Boolean = false,
    onDecoy: (com.cairnlabs.core.protection.DecoyStatus) -> Unit = {},
    onDuress: (com.cairnlabs.core.protection.DuressStatus) -> Unit = {},
    onDisguise: () -> Unit = {},
    onHistory: () -> Unit = {},
    onRecoveryWords: () -> Unit = {},
    tabScrollState: androidx.compose.foundation.ScrollState? = null,
    /** P36.13: only the tab's list, beside the page its row [openRow] opened. */
    listOnly: Boolean = false,
    openRow: com.cairnlabs.core.ui.VaultGroup? = null,
) {
    var settings by remember { mutableStateOf(host.settings()) }
    // P12.3b 2.6: a change the host could not save was put back; said once here.
    var settingsNotSaved by remember { mutableStateOf(false) }
    val notSaved: (com.cairnlabs.core.settings.AppSettings) -> Unit = { restored -> settings = restored; settingsNotSaved = true }
    if (settingsNotSaved) SettingsNotSavedDialog { settingsNotSaved = false }
    var protection by remember { mutableStateOf<ProtectionInfo?>(null) }
    // P10.4: the last backup and the reminder choice, read when the page opens; a change updates what is shown.
    val reminderVault = host.openVault()
    // Keyed on the automatic backup's state too: the standing (owner or not) is known only after its refresh.
    val lastBackupAt = remember(reminderVault, autoBackup?.state) {
        if (reminderVault == null) 0L else maxOf(reminderVault.manifest.lastBackupAt, host.lastAutoBackupAt(reminderVault))
    }
    var reminderDays by remember { mutableStateOf(reminderVault?.manifest?.areaSettings?.backupReminderDays ?: 0L) }
    var reminderError by remember { mutableStateOf(false) }
    DisposableEffect(host) {
        host.protectionInfo { protection = it }
        onDispose { }
    }
    // Back is the gallery's now (P21.3, [homeBack]): a group page goes to the tab, the tab to Photos. It never
    // closes the app from here (FEEDBACK, 2026-11-17).
    // The row shows the current state once on entry.
    LaunchedEffect(autoBackup) { autoBackup?.refresh() }
    // P15.1: read from the index each time the page is drawn; the decoy pages change it, then return here.
    // P21.11: the duress row says pattern or PIN as the unlock screen is.
    val unlockKind = remember(reminderVault) { host.unlockKind() }
    val coercion = reminderVault?.let { com.cairnlabs.core.protection.ProtectionModel.of(it.manifest, decoyMayBeLost, unlockKind) }
    // P15.1: a setup cut short was undone at this unlock; said here once, on this visit only. Only a
    // parent can find one, so only a parent ever shows it.
    var decoyNotice by remember(reminderVault) { mutableStateOf(if (reminderVault?.decoySetupUndone == true) DECOY_NOT_SET_UP else null) }
    LaunchedEffect(reminderVault) { reminderVault?.decoyNoticeShown() }
    // P15.4: the launcher look now, from the phone; read when the page opens (the page that changes it returns here afresh).
    val disguiseNow = remember { host.disguiseControl?.let { it.current().let { now -> now to it.label(now) } } }
    // P17.2: "Camera while locked", read from the phone when the page opens; a change reads it back.
    var lockedCameraOn by remember { mutableStateOf(host.cameraWhileLocked?.isOn()) }
    // P20.1: read with it, and again after any change.
    var canPinCamera by remember { mutableStateOf(host.cameraWhileLocked?.canPinToHome() == true) }
    SettingsScreen(
        settings = settings,
        onChange = {
            settings = it
            host.updateSettings(it, notSaved)
        },
        protection = protection,
        onChangeSecret = onChangeSecret,
        // P19.4: read when the page opens; the row says whether the words are kept here and saved.
        recoveryWordsDetail = reminderVault?.takeIf { !it.isLocked }?.let { com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(it.wordsKept, it.wordsSaved) },
        onRecoveryWords = onRecoveryWords,
        modifier = modifier,
        group = group,
        onGroup = onGroup,
        onLock = host::lockNow,
        onLockdown = host::lockdown,
        tabs = tabs,
        pagesHeld = pagesHeld,
        // P21.3 (plan rule 5): the header reads only the open area: its items, its last backup, its automatic
        // backup and its own words. A decoy shows its own, in the same rows.
        header = reminderVault?.takeIf { !it.isLocked }?.let { area ->
            com.cairnlabs.core.ui.VaultHeader(
                items = area.items.size,
                lastBackup = com.cairnlabs.core.backup.BackupReminder.lastBackupText(lastBackupAt, host.nowMillis()),
                autoBackup = autoBackup?.takeIf { it.visible && it.state.anyOn }?.let {
                    com.cairnlabs.core.backup.auto.autoBackupRowDetail(it.state, host.nowMillis(), it::copying)
                },
                wordsSaved = area.wordsSaved,
                backedUp = lastBackupAt > 0L,
                // P36.8: the card's rule is the Backup page's, from the same model and the same open area.
                ring = autoBackup?.let {
                    val now = host.nowMillis()
                    com.cairnlabs.core.ui.backupRing(
                        com.cairnlabs.core.ui.backupPageView(
                            it, now, area.wordsSaved,
                            changes = com.cairnlabs.core.ui.backupChanges(area, now),
                            sync = host.driveSyncView,
                        ),
                    )
                },
            )
        },
        onBackup = if (host.hasFilePicker) onBackup else null,
        onStorage = onStorage,
        autoBackupDetail = autoBackup?.takeIf { it.visible }?.let {
            com.cairnlabs.core.backup.auto.autoBackupRowDetail(it.state, host.nowMillis(), it::copying)
        },
        onAutoBackup = onAutoBackup,
        lastBackupLine = com.cairnlabs.core.backup.BackupReminder.lastBackupText(lastBackupAt, host.nowMillis()),
        reminderDays = reminderDays,
        onReminderDays = if (reminderVault != null) ({ days ->
            reminderError = false
            host.setBackupReminderDays(reminderVault, days) { ok -> if (ok) reminderDays = days else reminderError = true }
        }) else null,
        reminderError = reminderError,
        onDismissReminderError = { reminderError = false },
        fingerprint = {
            host.openVault()?.let { v ->
                FingerprintRow(
                    host.fingerprint, v,
                    onTurnedOn = host.lockdownModel::fingerprintTurnedOn,
                    fingerprintOpens = { done -> host.fingerprintOpens(v, done) },
                )
            }
        },
        autoWipe = {
            AutoWipeRow(settings) {
                settings = it
                host.updateSettings(it, notSaved)
            }
        },
        // P15.1: from this area's own index only, so every area draws it alike.
        coercion = coercion,
        onDecoy = { coercion?.let { onDecoy(it.decoy) } },
        onDuress = { coercion?.let { onDuress(it.duress) } },
        restartRuleAvailable = host.lockdownModel.restartRuleAvailable(),
        onEmailUs = host::emailUs,
        appVersion = host.appVersion,
        decoyNotice = decoyNotice,
        onDismissDecoyNotice = { decoyNotice = null },
        // P15.4: the install's choice, read from the phone each time the page is drawn; the page changes it, then returns here.
        disguiseDetail = disguiseNow?.let { (now, label) -> com.cairnlabs.core.protection.Disguise.rowDetail(now, label) },
        onDisguise = onDisguise,
        // P17.5: the install's switch, in every area alike; its page lists this area's own history.
        unlockHistoryDetail = com.cairnlabs.core.history.HistoryText.rowDetail(settings.unlockHistory),
        onUnlockHistory = onHistory,
        // P17.4: the Camera permission, asked here (never on the unlock screen).
        cameraAllowed = host::cameraAllowed,
        onAllowCamera = host::askCameraPermission,
        cameraWhileLocked = lockedCameraOn,
        onCameraWhileLocked = { on ->
            host.cameraWhileLocked?.let { control ->
                control.set(on)
                lockedCameraOn = control.isOn()
                canPinCamera = control.canPinToHome()
            }
        },
        onPinLockedCamera = if (canPinCamera) ({ kind -> host.cameraWhileLocked?.pinToHome(kind) }) else null,
        onAddCaptureTile = if (host.cameraWhileLocked?.canAddTile() == true) ({ host.cameraWhileLocked?.addTile() }) else null,
        proAllows = host::proAllows,
        // P26.4: the Unlock and lock rows fit the unlock kind, which is the same in every area (SCREEN_MAP §15).
        unlockKind = unlockKind,
        tabScrollState = tabScrollState,
        listOnly = listOnly,
        openRow = openRow,
    )
}

/** The "Unlock history" page (P17.5): the switch and this area's entries. Back leaves. */
@Composable
private fun UnlockHistoryPage(host: AppHost, modifier: Modifier, onBack: () -> Unit) {
    val vault = host.openVault() ?: return
    val model = remember(vault) { host.newUnlockHistory(vault) }
    var settings by remember { mutableStateOf(host.settings()) }
    // P12.3b 2.6: a change the host could not save was put back; said once here.
    var settingsNotSaved by remember { mutableStateOf(false) }
    val notSaved: (com.cairnlabs.core.settings.AppSettings) -> Unit = { restored -> settings = restored; settingsNotSaved = true }
    if (settingsNotSaved) SettingsNotSavedDialog { settingsNotSaved = false }
    var needsPro by remember { mutableStateOf(false) }
    if (needsPro) {
        com.cairnlabs.core.ui.ProSheet(com.cairnlabs.core.ui.ProReason.Feature(com.cairnlabs.core.pro.ProFeature.UNLOCK_HISTORY)) { needsPro = false }
    }
    val backPreview = pageBack()
    DisposableEffect(model, onBack) {
        model.load()
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        onDispose {
            host.setBackHandler(null)
            model.dispose()
        }
    }
    com.cairnlabs.core.ui.UnlockHistoryPage(
        model = model,
        nowMs = host::nowMillis,
        on = settings.unlockHistory,
        // Phase 11 §1.3: turning it on needs Pro; turning it off, and the entries already noted, never do.
        onChange = {
            if (it && !host.proAllows(com.cairnlabs.core.pro.ProFeature.UNLOCK_HISTORY)) {
                needsPro = true
            } else {
                settings = settings.copy(unlockHistory = it)
                host.updateSettings(settings, notSaved)
            }
        },
        onBack = onBack,
        modifier = modifier,
    )
}

/** The "App icon and name" page (P15.4). Back leaves. */
@Composable
private fun AppIconPage(host: AppHost, modifier: Modifier, onBack: () -> Unit) {
    val control = host.disguiseControl
    if (control == null) {
        // No launcher to change here: the row is not shown, so this is not reached; leave at once.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val backPreview = pageBack()
    DisposableEffect(onBack) {
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.DisguisePage(control, onBack, modifier, allowsDisguise = { host.proAllows(com.cairnlabs.core.pro.ProFeature.DISGUISE) })
}

/** The parent's decoy page (P15.1). Back leaves, except while the delete runs. */
@Composable
private fun Decoy(host: AppHost, modifier: Modifier, onBack: () -> Unit) {
    val vault = host.openVault() ?: return
    var deleting by remember { mutableStateOf(false) }
    val backPreview = pageBack { !deleting }
    DisposableEffect(onBack) {
        host.setBackHandler { if (!deleting) onBack() }
        host.setBackPreview(backPreview)
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.DecoyPage(
        onDelete = { done ->
            deleting = true
            host.deleteDecoy(vault) { ok ->
                deleting = false
                done(ok)
            }
        },
        onBack = onBack,
        modifier = modifier,
        duressOn = vault.manifest.children.singleOrNull()?.duressSet == true,
        kind = remember { host.unlockKind() },
        fingerprintNote = rememberFingerprintDecoyNote(host, vault, ready = true),
    )
}

/**
 * P12.1b part 2: whether [vault]'s pages say "Fingerprint unlock opens this vault, not the decoy". Asked once [ready],
 * on the vault's worker ([AppHost.fingerprintOpens]); false until the answer comes.
 */
@Composable
private fun rememberFingerprintDecoyNote(host: AppHost, vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2, ready: Boolean): Boolean {
    var opens by remember(vault) { mutableStateOf(false) }
    LaunchedEffect(vault, ready) { if (ready) host.fingerprintOpens(vault) { opens = it } }
    return ready && com.cairnlabs.core.protection.FingerprintDecoyNote.shows(
        fingerprintOn = remember(vault, opens) { host.fingerprint.isOn() },
        opensThisArea = opens,
        hasDecoy = com.cairnlabs.core.protection.FingerprintDecoyNote.hasDecoy(vault),
    )
}

/** The parent's duress PIN page (P15.2): Change or Remove. Back leaves, except while the remove runs. */
@Composable
private fun Duress(host: AppHost, modifier: Modifier, onChange: () -> Unit, onBack: () -> Unit) {
    val vault = host.openVault() ?: return
    var removing by remember { mutableStateOf(false) }
    val backPreview = pageBack { !removing }
    DisposableEffect(onBack) {
        host.setBackHandler { if (!removing) onBack() }
        host.setBackPreview(backPreview)
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.DuressPage(
        onChange = onChange,
        onRemove = { done ->
            removing = true
            host.removeDuress(vault) { ok ->
                removing = false
                done(ok)
            }
        },
        onBack = onBack,
        modifier = modifier,
        kind = remember { host.unlockKind() },
        allowsChange = { host.proAllows(com.cairnlabs.core.pro.ProFeature.DURESS_PIN) },
    )
}

/** Setting up or changing the duress PIN (P15.2). Back leaves, except while it is being saved. */
@Composable
private fun DuressSetup(host: AppHost, modifier: Modifier, onDone: () -> Unit) {
    val vault = host.openVault() ?: return
    val flow = remember(vault) { host.newDuressSetup(vault) }
    DisposableEffect(flow) {
        flow.start()
        host.setBackHandler {
            // P22.13: from the warning, Back clears the drawing and stays on its page.
            if (flow.warned) flow.tryAnother() else if (flow.step != com.cairnlabs.core.protection.DuressStep.SAVING) onDone()
        }
        onDispose {
            host.setBackHandler(null)
            flow.dispose()
        }
    }
    com.cairnlabs.core.ui.DuressSetupScreen(
        flow, host.background, onDone, modifier,
        allowsSetup = { host.proAllows(com.cairnlabs.core.pro.ProFeature.DURESS_PIN) },
    )
}

/** "Find my decoy" / "Start again" (P15.1, spec §10.4). Back leaves, except while it is checking or writing. */
@Composable
private fun DecoyFind(host: AppHost, modifier: Modifier, onDone: () -> Unit) {
    val vault = host.openVault() ?: return
    val flow = remember(vault) { host.newDecoyFind(vault) }
    DisposableEffect(flow) {
        flow.start()
        host.setBackHandler {
            if (flow.step == com.cairnlabs.core.protection.FindStep.ENTER || flow.step == com.cairnlabs.core.protection.FindStep.FOUND) onDone()
        }
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.DecoyFindScreen(flow, host.background, host.settings().showPatternTrail, onDone, modifier)
}

/** Setting up a decoy (P15.1). Back leaves, except while it is being made, which cannot be left half-way. */
@Composable
private fun DecoySetup(host: AppHost, modifier: Modifier, onDone: () -> Unit) {
    val vault = host.openVault() ?: return
    val flow = remember(vault) { host.newDecoySetup(vault) }
    DisposableEffect(flow) {
        flow.start()
        host.setBackHandler {
            // P22.13: from the warning, Back clears the drawing and stays on its page.
            if (flow.warned) {
                flow.tryAnother()
            } else if (flow.step != com.cairnlabs.core.protection.DecoyStep.CREATING && flow.step != com.cairnlabs.core.protection.DecoyStep.CHECKING) {
                onDone()
            }
        }
        onDispose {
            host.setBackHandler(null)
            flow.dispose()
        }
    }
    com.cairnlabs.core.ui.DecoySetupScreen(
        flow, host.background, onDone, modifier,
        allowsSetup = { host.proAllows(com.cairnlabs.core.pro.ProFeature.DECOY) },
        onOpenDecoy = host::lockNow,
        // Asked once the decoy is ready: before, the vault has none.
        fingerprintNote = rememberFingerprintDecoyNote(host, vault, ready = flow.step == com.cairnlabs.core.protection.DecoyStep.DONE),
    )
}

/** Settings > Recovery words (P19.4); also from the Photos card and a backup page (P19.5). */
@Composable
private fun RecoveryWords(host: AppHost, modifier: Modifier, onDone: () -> Unit) {
    val vault = host.openVault() ?: return
    val flow = remember(vault) { host.newRecoveryWordsFlow(vault) } ?: return
    DisposableEffect(flow) {
        flow.start()
        // Back leaves, except while the secret is checked or the file is being saved.
        host.setBackHandler {
            if (flow.step != com.cairnlabs.core.recovery.WordsStep.CHECKING && flow.step != com.cairnlabs.core.recovery.WordsStep.SAVING_FILE) onDone()
        }
        onDispose {
            host.setBackHandler(null)
            flow.dispose()
        }
    }
    com.cairnlabs.core.ui.RecoveryWordsScreen(flow, host.background, host.settings().showPatternTrail, onDone, modifier)
}

@Composable
private fun ChangeSecret(host: AppHost, modifier: Modifier, onDone: () -> Unit) {
    val vault = host.openVault() ?: return
    val flow = remember(vault) { host.newChangeSecretFlow(vault) }
    DisposableEffect(flow) {
        flow.start()
        // Back leaves to Settings (nothing is saved until the last step, so a half-made change is
        // simply dropped and its secrets wiped by dispose), except while a guess is being checked or
        // the new one saved: Back then does nothing, so it cannot be left half-way (FEEDBACK 2026-11-17).
        host.setBackHandler {
            // P22.13: from the warning, Back clears the drawing and stays on its page.
            if (flow.warned) {
                flow.tryAnother()
            } else if (flow.step != com.cairnlabs.core.unlock.ChangeStep.CHECKING && flow.step != com.cairnlabs.core.unlock.ChangeStep.SAVING) {
                onDone()
            }
        }
        onDispose {
            host.setBackHandler(null)
            flow.dispose()
        }
    }
    ChangeSecretScreen(flow, host.background, host.settings().showPatternTrail, onDone, modifier)
}

@Composable
private fun Restore(
    host: AppHost,
    modifier: Modifier,
    onRestored: (com.cairnlabs.core.engine.upgrade.RestoreResultV2) -> Unit,
    onCancel: () -> Unit,
    onAlreadyExists: () -> Unit,
) {
    val flow = remember(host) { host.newRestoreFlow(onRestored, onAlreadyExists) }
    if (flow == null) {
        DisposableEffect(Unit) {
            onCancel()
            onDispose { }
        }
        return
    }
    DisposableEffect(flow) {
        flow.start()
        val remove = host.background { flow.onBackground() }
        onDispose {
            remove()
            flow.dispose()
        }
    }
    // F22: Back goes back a step; where the screen offers Back or Cancel to leave, it leaves the restore.
    DisposableEffect(flow) {
        host.setBackHandler { if (!flow.back()) onCancel() }
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.RestoreScreen(flow, host.background, onCancel, modifier, now = host::nowMillis)
}

@Composable
private fun Setup(
    host: AppHost,
    modifier: Modifier,
    notice: String?,
    onFinished: () -> Unit,
    /** P24.2: what was picked on "What will you keep here?", for the Ready screen (memory only). */
    onCreated: (Set<com.cairnlabs.core.setup.KeepPick>) -> Unit = {},
    onRestore: (() -> Unit)? = null,
    onLightGround: (Boolean) -> Unit = {},
) {
    val flow = remember(host) {
        // The flow's picks are read as the vault is handed over, before the flow is disposed (P24.2).
        var made: com.cairnlabs.core.setup.SetupFlow? = null
        host.newSetupFlow(
            onCreated = { vault ->
                host.vaultReady(vault)
                onCreated(made?.picks ?: com.cairnlabs.core.setup.KeepPicks.DEFAULT)
                onFinished()
            },
            onAlreadyExists = onFinished,
        ).also { made = it }
    }
    DisposableEffect(flow) {
        flow.start()
        val remove = host.background { flow.onBackground() }
        onDispose {
            remove()
            flow.dispose()
        }
    }
    // F22: Back goes back inside setup; only on the first value screen does it leave the app.
    val handlesBack = flow.handlesBack
    DisposableEffect(flow, handlesBack) {
        if (handlesBack) host.setBackHandler(flow::back)
        onDispose { host.setBackHandler(null) }
    }
    SetupScreen(
        flow, host.background, modifier, notice, onRestore,
        look = remember(host) { appLookOf(host) },
        newImages = host::newOnboardingImages,
        onLightGround = onLightGround,
    )
}

/** P36.10: the pages after the first camera. Back goes a page back, and from the first one on to Photos. */
@Composable
private fun StartPagesHost(
    host: AppHost,
    pages: com.cairnlabs.core.ui.StartPages,
    notice: String?,
    onDismissNotice: () -> Unit,
    onLightGround: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val vault = host.openVault() ?: return
    DisposableEffect(pages) {
        host.setBackHandler { if (!pages.back()) onDone() }
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.StartPagesScreen(
        pages,
        look = remember(host) { appLookOf(host) },
        notice = notice,
        onDismissNotice = onDismissNotice,
        shortcut = host.cameraWhileLocked,
        pictureOf = { item, onLoaded -> host.pictureOf(vault, item, onLoaded) },
        onLightGround = onLightGround,
        onDone = onDone,
    )
}

/** P17.3: the locked share screen; Back is Cancel, leaving or Done by its state (review I1). */
@Composable
private fun LockedShare(host: AppHost, model: com.cairnlabs.core.imports.LockedShareModel, modifier: Modifier) {
    DisposableEffect(model) {
        host.setBackHandler { model.back() }
        onDispose { host.setBackHandler(null) }
    }
    com.cairnlabs.core.ui.LockedShareScreen(model, host.incoming, modifier)
}

@Composable
private fun Unlock(
    host: AppHost,
    modifier: Modifier,
    showTrail: Boolean,
    onUnlocked: (UnlockedVaultV2, Boolean) -> Unit,
    onRepair: (RepairReason) -> Unit,
    onErased: () -> Unit,
    onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    onLightGround: (Boolean) -> Unit = {},
) {
    // A new flow every time the screen appears, so it rereads the counter and unlock.kind.
    val flow = remember(host) { host.newUnlockFlow(onUnlocked, onErased, onUpgrade) }
    DisposableEffect(flow) {
        flow.start()
        onDispose { }
    }
    val incoming = host.incoming
    // P21 review, question 24: the launcher look, read from the phone, so a disguise holds on this screen too.
    val look = remember(host) { appLookOf(host) }
    UnlockScreen(
        flow, host.background, onRepair, modifier, showTrail,
        // P16.5 final review: or, for a share of only text, that only files can be saved.
        note = if (incoming.waiting) com.cairnlabs.core.imports.IncomingShare.unlockNote(incoming.items.size) else incoming.notice,
        look = look,
        onLightGround = onLightGround,
    )
}

@Composable
private fun Repair(
    host: AppHost,
    reason: RepairReason,
    modifier: Modifier,
    onRepaired: (RepairResultV2) -> Unit,
    onCancel: () -> Unit,
    onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
) {
    val flow = remember(host, reason) { host.newRepairFlow(reason, onRepaired, onUpgrade) }
    DisposableEffect(flow) {
        flow.start()
        val remove = host.background { flow.onBackground() }
        onDispose {
            remove()
            flow.dispose()
        }
    }
    // F22: Back goes back a step; where the screen offers Cancel, it is Cancel.
    DisposableEffect(flow) {
        host.setBackHandler { if (!flow.back()) onCancel() }
        onDispose { host.setBackHandler(null) }
    }
    RepairScreen(flow, host.background, onCancel, modifier)
}

/** The launcher look now (P21 review, question 24); the app's own where the host has no disguise control. */
internal fun appLookOf(host: AppHost): com.cairnlabs.core.ui.AppLook =
    host.disguiseControl?.let { control -> control.current().let { now -> com.cairnlabs.core.ui.AppLook.of(now, control.label(now)) } }
        ?: com.cairnlabs.core.ui.AppLook.Own

/** P12.3b 2.6: a settings change the host could not save was put back (the switch shows it as it was). */
@Composable
private fun SettingsNotSavedDialog(onDismiss: () -> Unit) {
    VaultDialog(
        title = "Not saved",
        onDismiss = onDismiss,
        confirm = DialogAction("OK", onDismiss),
        dismiss = null,
        text = com.cairnlabs.core.settings.SettingsSaver.NOT_SAVED,
    )
}
