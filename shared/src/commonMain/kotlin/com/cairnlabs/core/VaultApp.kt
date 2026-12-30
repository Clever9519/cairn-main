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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.memoriesOn
import com.cairnlabs.core.engine.v2.smartPlaces
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.smartPeople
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
    // "Lock after no touch": what the owner does in the app's other windows, and on the keyboard, restarts it too.
    val used = remember(host) { host::ownerUsed }
    androidx.compose.runtime.CompositionLocalProvider(
        com.cairnlabs.core.ui.LocalShuffleKeypad provides shuffleKeypad,
        com.cairnlabs.core.ui.LocalPro provides host.proPaywall,
        // P27.7 (S4): the trial's last day and "Pro features are now off", as cards on Photos; memory only, cleared by a lock.
        com.cairnlabs.core.ui.LocalProCards provides app.proCards,
        com.cairnlabs.core.ui.ember.LocalEmberWindow provides window,
        com.cairnlabs.core.ui.LocalOwnerUse provides used,
    ) {
        com.cairnlabs.core.ui.TypingCountsAsUse { VaultAppContent(host, app, drawnElsewhere, tabsElsewhere) }
    }
}

@Composable
private fun VaultAppContent(host: AppHost, app: AppNav, drawnElsewhere: Set<AppScreen> = emptySet(), tabsElsewhere: Set<com.cairnlabs.core.ui.VaultTab> = emptySet()) {
    // P21.3: the page, the home tab and the Vault group page, together, so a lock clears them in one frame.
    val nav = app.home
    var page by nav::page
    // Smart features: the category or person that its page asked Photos to open as an album (memory only).
    var smartAlbumToOpen by remember(host.openVault()) { mutableStateOf<com.cairnlabs.core.gallery.OpenAlbum.Smart?>(null) }
    // Smart features' People card: how many the People page last showed in this unlock (memory only); null until it has.
    var smartPeopleCount by remember(host.openVault()) { mutableStateOf<Int?>(null) }
    // P10.7g: one automatic-backup model per open vault, shared by the Vault tab's rows and its page. It is
    // made again whenever the lock state changes (version), so a locked vault leaves none behind.
    val autoBackup = remember(app.version) {
        if (host.isUnlocked()) host.openVault()?.let { host.newAutoBackup(it) } else null
    }
    val backupNow by rememberUpdatedState(autoBackup)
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
            // Step 1c: what is still to be backed up goes inside the lock itself, whatever page is open. Step 3: so does where the items are.
            backupNow?.locked()
        }
        onDispose { remove() }
    }

    com.cairnlabs.core.ui.RememberPhotoGrid(host)
    val appearance = com.cairnlabs.core.ui.ember.rememberAppearance(host)

    // §26.12: said once the sync of this opening could not remove it either; gone again as soon as one could.
    LaunchedEffect(host.otherPhoneStays) { app.otherPhone(host.otherPhoneStays) }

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
                // Downloads turned a feature off: Smart search behind it reads its switches again, also when it was opened before that was saved.
                val smartChanged = remember { mutableStateOf(0) }
                // Ember (Android): the stage pushes both pages together, the one that was left as a picture only.
                // P36.13: the same list also stands beside the pages it opens, in a wide window (listOnly).
                val vaultSettings: @Composable (tabs: (@Composable (Modifier) -> Unit)?, pagesHeld: Boolean, listOnly: Boolean) -> Unit = { tabsBar, pagesHeld, listOnly ->
                    Settings(
                        host, Modifier,
                        smartChanged = smartChanged,
                        group = nav.group,
                        onGroup = { page = Page.HOME; nav.group = it },
                        onLeaveGroup = { page = Page.HOME; nav.leaveGroup() },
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
                        onCategories = { page = Page.CATEGORIES },
                        onPeople = { nav.openPeople(Page.HOME) },
                        peopleCount = smartPeopleCount,
                        onPeopleForgotten = { smartPeopleCount = null },
                        // P26.4 (M15): the tab's scroll outlives the pages its rows open.
                        places = nav.lists,
                        listOnly = listOnly,
                        openRow = if (listOnly) vaultRowOf(page) ?: nav.group else null,
                        onDownloads = { page = Page.SMART_DOWNLOADS },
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
                    Page.HOME -> com.cairnlabs.core.ui.ProvideSmartSearch(smartSearchUi(host) {
                        val v = host.openVault()
                        if (v != null && !anySmartOn(host, v)) page = Page.SMART_INTRO else nav.openSmart()
                    }) { androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalSmartFolders provides smartFolders(host, { nav.openPeople(Page.HOME) }) { page = Page.CATEGORIES }, com.cairnlabs.core.ui.LocalCloudPages provides remember { com.cairnlabs.core.ui.CloudPages() }, com.cairnlabs.core.ui.LocalPhotosDownloadCard provides photosDownloadCard(host, autoBackup, nav.downloads) { app.openStorage() }) { Gallery(
                        // P16.5 final review: a share of only text is said here too, if it came while open.
                        host, Modifier, notice = app.homeNotice,
                        onDismissNotice = app::dismissHomeNotice,
                        tab = nav.tab,
                        onTab = nav::openTab,
                        over = OverTheTab(group = nav.group != null, onCloseGroup = nav::leaveGroup, menu = nav.menu, onCloseMenu = nav::closeMenu),
                        // P21.3 (plan D3): the Vault tab, where Settings were. It is drawn inside the gallery, so moving
                        // between tabs never ends an import; the pages its rows open replace the gallery, as before.
                        vaultTab = { tabsBar, pagesHeld -> vaultSettings(tabsBar, pagesHeld, tabsBar == null) },
                        onStorage = { app.notice = null; app.openStorage() },
                        onRecentlyDeleted = { app.notice = null; app.openRecentlyDeleted(from = Page.HOME) },
                        onBackUpNow = { app.notice = null; page = Page.AUTO_BACKUP },
                        onOpenAutoBackup = if (autoBackup != null) ({ app.notice = null; page = Page.AUTO_BACKUP }) else null,
                        onSaveWords = { app.notice = null; app.openRecoveryWords(from = Page.HOME) },
                        autoBackup = autoBackup,
                        onDarkOverlay = { darkOverlay = it },
                        onInUse = { app.homeInUse = it },
                        onNotice = app::sayLate,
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
                        smartAlbum = smartAlbumToOpen?.let { AlbumToOpen(it, back = nav::backToFound) { smartAlbumToOpen = null } },
                        onSynced = { nav.synced++ },
                    ) } }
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
                        onDarkPage = { darkOverlay = it },
                        notes = nav.downloads,
                        onStorage = { app.openStorage(from = Page.AUTO_BACKUP) },
                    )
                    // P21.32: opened from the automatic backup page only; Back returns there.
                    Page.DRIVE_BACKUPS -> DriveBackups(host, autoBackup, Modifier, onBack = { page = Page.AUTO_BACKUP })
                    Page.STORAGE -> Storage(
                        host, Modifier, onBack = app::leaveStorage,
                        onRecentlyDeleted = { app.openRecentlyDeleted(from = Page.STORAGE) },
                        onLargest = {
                            nav.firstAction = com.cairnlabs.core.ui.FirstAction.LARGEST
                            // The grid keeps its place while the vault is open: start at the largest, not where Photos was left.
                            nav.lists.photos.requestScrollToItem(0)
                            nav.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
                            page = Page.HOME
                        },
                    )
                    Page.RECENTLY_DELETED -> RecentlyDeletedPage(host, Modifier, onBack = app::leaveRecentlyDeleted, onDarkOverlay = { darkOverlay = it }, synced = nav.synced)
                    Page.CHANGE_SECRET -> ChangeSecret(host, content, onDone = nav::leavePage)
                    Page.RECOVERY_WORDS -> RecoveryWords(host, content, onDone = app::leaveRecoveryWords)
                    Page.SMART_INTRO -> {
                        SmartSeen(host)
                        com.cairnlabs.core.ui.SmartIntroPage(
                            downloads = smartDownloadsNeeded(host),
                            onTurnOnAll = {
                                host.openVault()?.let { v -> turnOnSmart(host, v) }
                                nav.openSmart()
                            },
                            onChoose = nav::openSmart,
                            onBack = nav::leavePage,
                            host = host,
                        )
                    }
                    // Smart search's own page: the settings' switches and downloads, drawn as Downloads.
                    Page.SMART_DOWNLOADS -> {
                        DisposableEffect(Unit) {
                            host.setBackHandler(nav::leavePage)
                            onDispose { host.setBackHandler(null) }
                        }
                        Settings(
                            host, Modifier, onChangeSecret = {}, onBackup = {}, onStorage = {}, autoBackup = autoBackup, onAutoBackup = {},
                            group = com.cairnlabs.core.ui.VaultGroup.SMART,
                            downloads = true,
                            smartChanged = smartChanged,
                            onDownloadsBack = nav::leavePage,
                        )
                    }
                    Page.CATEGORIES -> CategoriesHost(host, onOpen = { name, ids ->
                        smartAlbumToOpen = com.cairnlabs.core.gallery.OpenAlbum.Category(name, ids)
                        nav.showFound()
                    }, onTurnOnPhotoSearch = { nav.openGroup(com.cairnlabs.core.ui.VaultGroup.SMART) }, onBack = nav::leavePage,
                        onPeople = if (host.facesAvailable) ({ nav.openPeople(Page.CATEGORIES) }) else null)
                    // Faces (2026-12-25): from Smart features and from the Categories album; a person opens in Photos as a category does.
                    Page.PEOPLE -> PeopleHost(host, onOpen = { person ->
                        smartAlbumToOpen = com.cairnlabs.core.gallery.OpenAlbum.Person(person)
                        nav.showFound()
                    }, onTurnOn = { nav.openGroup(com.cairnlabs.core.ui.VaultGroup.SMART) }, onBack = nav::leavePeople, onCounted = { smartPeopleCount = it })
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
            // docs/PLAN_CLOUD_3.md, 3.15: whatever page is open. Null and off with the switch for cloud items off, and in a decoy.
            // Where the host draws the tabs itself (iPhone), it asks there too.
            if (autoBackup != null && host.isUnlocked()) {
                val asksHere = tabsElsewhere.isEmpty()
                val homeInUse = app.homeInUse
                if (asksHere) CloudAsks(host, autoBackup, nav.downloads) { app.openStorage(from = page) }
                // Step 4, §26.7: a sync has just looked, so who is to be asked about may have changed.
                LaunchedEffect(autoBackup, host.driveSyncView) { autoBackup.refresh() }
                val free = when (page) {
                    Page.HOME -> !homeInUse && !darkOverlay && (nav.group == null || autoBackup.wantsToAnswer)
                    Page.AUTO_BACKUP -> !darkOverlay
                    // In a wide window the menu's card, with "Answer", stands beside these.
                    in BESIDE_THE_VAULT -> !darkOverlay && autoBackup.wantsToAnswer
                    else -> false
                }
                com.cairnlabs.core.ui.RemovedPhoneAsks(
                    autoBackup,
                    // After the other questions of an unlock, as the sheets above.
                    mayAsk = asksHere && free && app.backupQuestionMayShow &&
                        autoBackup.cloudQuestion == null && autoBackup.deleteAsk.ask == null,
                )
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
    // With the left menu, a page its rows opened: the menu's list stays beside it here.
    val beside = panes.side && (nav.tab == com.cairnlabs.core.ui.VaultTab.VAULT || nav.menu) && nav.page in BESIDE_THE_VAULT
    Box(propagateMinConstraints = true) {
        if (beside) Box(Modifier.fillMaxSize()) {
            val tabs = remember { com.cairnlabs.core.ui.TabsState(com.cairnlabs.core.ui.VaultTab.VAULT) }
            com.cairnlabs.core.ui.EmberRail(
                com.cairnlabs.core.ui.VaultTab.VAULT,
                onSelect = { nav.leavePage(); nav.openTab(it) },
                onSearch = { nav.leavePage(); nav.closeMenu(); nav.firstAction = com.cairnlabs.core.ui.FirstAction.SEARCH },
                state = tabs,
            )
            Box(Modifier.emberBesideRail(panes, list = true)) { vaultList(null, false, true) }
        }
        Box(if (beside) Modifier.emberPageSide(panes) else Modifier, propagateMinConstraints = true) { content() }
        if (beside) Box(Modifier.emberBesideRail(panes, list = false)) { com.cairnlabs.core.ui.EmberSideLine(Modifier.padding(start = panes.list ?: 0.dp)) }
    }
}

/** A Vault group page ([group]) or the left menu ([menu], [HomeNav.menu]) open over the tab, and how Back closes each. */
private data class OverTheTab(val group: Boolean, val onCloseGroup: () -> Unit, val menu: Boolean, val onCloseMenu: () -> Unit)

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
    /** The Vault group page or the left menu that is open over the tab. */
    over: OverTheTab,
    /** The Vault tab, given the bottom bar and whether an import holds its pages. Without the bar: the left menu's own list. */
    vaultTab: @Composable (tabs: (@Composable (Modifier) -> Unit)?, pagesHeld: Boolean) -> Unit,
    onStorage: () -> Unit,
    onRecentlyDeleted: () -> Unit,
    onBackUpNow: () -> Unit,
    onOpenAutoBackup: (() -> Unit)?,
    onSaveWords: (() -> Unit)? = null,
    /** P23.6: for Get started's "Turn on automatic backup". */
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel? = null,
    onDarkOverlay: (Boolean) -> Unit,
    /** Something is open over the tabs, or being written or searched ([InUse]). */
    onInUse: (Boolean) -> Unit,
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
    /** Smart features: a category or a person to open in Photos, as an album. */
    smartAlbum: AlbumToOpen? = null,
    /** A sync with Drive changed something; also called while another page is in the gallery's place. */
    onSynced: () -> Unit = {},
) {
    val vault = host.openVault() ?: return
    // One set of models and screen state per open vault; a lock ends this screen and the vault wipes its thumbnails.
    val whereabouts = autoBackup?.whereabouts
    val parts = remember(vault) { GalleryParts(host, vault, whereabouts?.places, smartAlbum) }
    val from = vault.area
    val say: (String?) -> Unit = { text -> onNotice(from, text) }
    parts.Lifecycle(onSynced)
    parts.PlacesEffects(autoBackup, tab, onStorage, onOpenAutoBackup)
    parts.SmartSearchEffects(smartAlbum)
    parts.FirstActionEffects(firstAction, firstFolder, onFirstActionDone)
    val getStarted = parts.getStarted(tab, autoBackup, onSaveWords, onOpenAutoBackup)
    val panes = com.cairnlabs.core.ui.ember.emberPanes()
    // P36.13: beside an open note or file the other tabs can be tapped, so it is saved and closed first.
    val goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit = { to ->
        parts.besideFirst(panes.side) {
            parts.corrections.close()
            onTab(to)
            parts.refreshTab(to)
        }
    }
    // P21.35: kept here because each tab draws its own bar; the marker slides from the last tab's place.
    val tabsState = remember { com.cairnlabs.core.ui.TabsState(tab) }
    val tabsBar: @Composable (Modifier) -> Unit = { barModifier ->
        if (!panes.rail) com.cairnlabs.core.ui.VaultTabs(selected = tab, onSelect = { parts.pickTab(it, goTo) }, state = tabsState, modifier = barModifier, onSearch = { parts.openBarSearch(tab) })
    }
    val alsoIn = parts.alsoIn(tab, goTo)
    // P36.1: the first camera's note is about Photos, so the other tabs do not show it.
    val tabNotice = noticeOn(tab, notice)
    // P26.4 (H9): every tab's ⋮ ends with "Settings", which opens the Vault tab. The new look has a button for it instead,
    // which opens the left menu.
    val openSettings: (() -> Unit)? = if (tab == com.cairnlabs.core.ui.VaultTab.VAULT) null else ({ goTo(com.cairnlabs.core.ui.VaultTab.VAULT) })
    parts.HomeBackEffects(tab, over, onTab)
    SideEffect { parts.search.backTo = goTo }
    // Another tab is another screen: a correction's notice does not follow, nor a sheet still being worked out.
    LaunchedEffect(tab) {
        parts.corrections.close()
        parts.corrections.dismiss()
    }
    parts.TimerHooks()
    val overlay = parts.overlay
    parts.OverlayEffects(tab, overlay, over, onDarkOverlay)
    val inUse = parts.inUse(tab).let { it.busy || it.note != null } || parts.search.open
    DisposableEffect(inUse) {
        onInUse(inUse)
        onDispose { onInUse(false) }
    }
    AroundTheTabs(parts, tab, panes, openSettings, autoBackup, onRecentlyDeleted, onStorage) {
    // The new look: a group page is pushed over the tabs and the left menu, which are as they were on Back.
    parts.OverTheMenu(tab, over, vaultTab) {
    val listed = tab == com.cairnlabs.core.ui.VaultTab.NOTES || tab == com.cairnlabs.core.ui.VaultTab.FILES
    Box(Modifier.emberUnder().emberBesideRail(panes, list = listed)) { com.cairnlabs.core.ui.EmberSearchStage(parts.search.open, parts.searchButton(tab)) { if (tab in tabsElsewhere) {
        // Drawn by the host over this layer.
    } else if (parts.searchPageShown(tab)) {
        parts.SearchPage(modifier, tab, goTo, autoBackup?.uploads)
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
        val paused = autoBackup?.let { com.cairnlabs.core.ui.pausedOf(it) }
        val pausedClosed = parts.model.pausedBackupClosed
        val pausedCard = remember(autoBackup, paused, pausedClosed) { com.cairnlabs.core.ui.pausedOnPhotos(paused, pausedClosed, { autoBackup?.answer() }, parts.model::closePausedBackup) }
        androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalPausedOnPhotos provides pausedCard) { parts.PhotosTab(
            modifier, notice, onDismissNotice, lists, tabsBar, alsoIn, overlay, getStarted,
            onStorage, onRecentlyDeleted, onBackUpNow, onOpenAutoBackup, autoBackup?.uploads,
        ) }
    } } }
    parts.WideSides(panes, tab, tabsState, goTo, over.onCloseMenu)
    }
    }
    parts.NoteEditorLayer(say, onDismissNotice)
    parts.FileReaderLayer(tabNotice, onDismissNotice, say)
    parts.FileDialogs()
    parts.RecorderLayer(say)
    parts.PhoneCameraLayer(say, tab, goTo, firstCamera, onFirstCameraDone)
    parts.CameraLayer(
        say, goTo, firstShotProof, onFirstShotProofShown, firstCamera, onFirstCameraDone,
        phoneCameraExplained, onPhoneCameraExplained, phoneVideoExplained, onPhoneVideoExplained,
    )
    parts.MemoryLayer()
    parts.PhotoLeftEffect(tab, over.menu, lists)
    parts.ViewerLayer(autoBackup?.uploads, lists)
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
private class GalleryParts(val host: AppHost, val vault: UnlockedVaultV2, places: com.cairnlabs.core.backup.auto.Places?, toOpen: AlbumToOpen?) {
    // A category or a person is open from the first frame, so Photos never shows before it.
    var opened: com.cairnlabs.core.gallery.OpenAlbum.Smart? = toOpen?.album
    // A PDF's Text view is over the reader: it is in the theme's own colours, so the bar icons follow the theme.
    var pdfTextUp by mutableStateOf(false)
    // Step 3: told before anything is drawn, so no item of the cloud shows for a moment as one of this phone. Null while the switch is off.
    val model = host.newGallery(vault).also { m ->
        m.cloud.tell(places)
        m.grouped = host.emberUi
        toOpen?.let { m.openAlbum(it.album, it.back) }
    }

    // P16.3: the search text is shared by the tabs and lives with the open vault (see GalleryView.search).
    val search = model.search

    // Correcting a category or a person; the notice and sheets go with this screen.
    val corrections: com.cairnlabs.core.gallery.Corrections = com.cairnlabs.core.gallery.Corrections(correctionCalls())

    private fun correctionCalls() = object : com.cairnlabs.core.gallery.CorrectionCalls {
        override val open: com.cairnlabs.core.gallery.OpenAlbum? get() = model.open
        override fun show(open: com.cairnlabs.core.gallery.OpenAlbum.Smart) = model.showCorrected(open)
        override val photoSearchOn: Boolean get() = !vault.isLocked && vault.photoSearchOn
        override val facesOn: Boolean get() = !vault.isLocked && host.facesAvailable && vault.facesOn
        override val categories: List<String> get() = vault.smartCategories.map { it.name }
        override fun categoriesOf(photo: com.cairnlabs.core.format.ObjectId): List<String> = model.categoriesOf(photo)
        override val peopleKept: Int get() = vault.smartPeople.size
        override fun removeFromCategory(category: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.removeFromCategory(vault, category, photos, onDone)
        override fun addToCategory(category: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.addToCategory(vault, category, photos, onDone)
        override fun notThisPerson(person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.notThisPerson(vault, person, photos, onDone)
        override fun addToPerson(person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.addToPerson(vault, person, photos, onDone)
        override fun addToNewPerson(name: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.addToNewPerson(vault, name, photos, onDone)
        override fun addToNewCategory(name: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.addToNewCategory(vault, name, photos, onDone)
        override fun nameFace(who: com.cairnlabs.core.smart.face.FaceInPhoto, name: String, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.nameFace(vault, who, name, onDone)
        override fun renamePerson(person: com.cairnlabs.core.smart.face.PersonShown, name: String, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.renamePerson(vault, person, name, onDone)
        override fun choosePersonThumb(person: com.cairnlabs.core.smart.face.PersonShown, item: com.cairnlabs.core.format.ObjectId?, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.choosePersonThumb(vault, person, item, onDone)
        override fun chooseCategoryThumb(category: String, item: com.cairnlabs.core.format.ObjectId?, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) =
            host.chooseCategoryThumb(vault, category, item, onDone)
        override fun people(onDone: (List<com.cairnlabs.core.smart.face.PersonShown>?) -> Unit) = host.people(vault, fresh = false, onDone = onDone)
        override fun facesIn(photo: com.cairnlabs.core.format.ObjectId, onDone: (List<com.cairnlabs.core.smart.face.FaceInPhoto>?) -> Unit) =
            host.facesIn(vault, photo, onDone)
        override fun undo(undo: com.cairnlabs.core.engine.v2.CorrectionUndo, onDone: (Boolean) -> Unit) = host.undoCorrection(vault, undo, onDone)
        override fun agree(ask: com.cairnlabs.core.engine.v2.HiddenJoin, onDone: (com.cairnlabs.core.engine.v2.Corrected) -> Unit) = host.agreeToJoin(vault, ask, onDone)
        override fun changed() {
            model.clearSelection()
            model.clearUndo()
            model.clearMoveUndo()
            model.refresh()
        }
    }

    // Phase 11 §4: the area's free limits, which every add path below asks.
    val allowance = host.itemAllowance(vault)
    val import = host.newImport(vault, onAdded = model::added)

    // P16.5: the Files tab's list; both file imports add to it and to the grid.
    val files = host.newFilesLibrary(vault)
    val addedSomething: () -> Unit = { refreshAdded() }

    // A sound file added in Files or shared in lands in the Audio tab.
    private fun refreshAdded() {
        model.refresh()
        files.refresh()
        audio.refresh()
    }

    // P16.5: what another app shared in. Photos and videos are added as the picker adds them, anything else becomes a file.
    val shareImport = host.newFileImport(vault, onAdded = addedSomething, source = com.cairnlabs.core.format.v2.ItemV2.SOURCE_SHARE_IN)

    // P16.5: the Files tab, its own import (+), opening in another app, and its dialogs.
    val filesTab = host.newFilesTab(vault, files, host.newFileImport(vault, onAdded = addedSomething))
    val fileImport = filesTab.import
    val openInApp = host.newOpenInApp(vault)
    val fileActions = com.cairnlabs.core.ui.FileActionsState()

    // P34.4: combine and split from a scan's menu in Files (the sheets are P34.5's). New PDFs show in Files and the grid.
    val scanTools = host.newScanTools(vault, allowance) { addedSomething(); filesTab.refresh() }.also { it.isAway = { item -> model.cloud.isInCloud(item.id) } }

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

    /** P36.20: set while the phone's camera is to open again after a saved shot: what was in use when it opened before. */
    var phoneAgain: InUse? = null

    /** P36.21: what the phone's camera just saved, said on the black cover before it opens again. Gone once it is in front. */
    var phoneSaved by mutableStateOf<com.cairnlabs.core.camera.CaptureMode?>(null)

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

    // Where the search page is scrolled to, while its results are looked at.
    val searchPlace = com.cairnlabs.core.ui.SearchPlace()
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

    /** docs/PLAN_CLOUD_3.md: items that are only in the backup, for every page here. Null: nothing of this, and all of it as ever. */
    var cloud by mutableStateOf<com.cairnlabs.core.ui.CloudParts?>(null)
        private set

    /** The photo or video that the viewer is on. */
    var viewerItem by mutableStateOf<com.cairnlabs.core.format.v2.ItemV2?>(null)

    /** The open viewer's, for a photo that has come. */
    var viewerAgain: ((com.cairnlabs.core.format.ObjectId) -> Unit)? = null
    private val players = HashMap<com.cairnlabs.core.format.ObjectId, com.cairnlabs.core.viewer.VideoModel>()
    private var gone = false

    fun cloudReady(made: com.cairnlabs.core.ui.CloudParts?) {
        if (made == null || gone || vault.isLocked) {
            made?.close()
            return
        }
        made.listed = model.cloud::isInCloud
        made.onHere = { item ->
            viewerAgain?.invoke(item.id)
            filesTab.arrived(item.id)
            players[item.id]?.arrived()
        }
        filesTab.isAway = made::isAway
        cloud = made
    }

    /** At a lock, and when this screen goes: no fetch goes on, and nothing that waited for one happens. */
    fun endCloud() {
        cloud?.close()
        cloud = null
        players.clear()
    }

    fun leaveCloud() {
        gone = true
        endCloud()
    }

    /** The item whose page is on the screen, over whatever else is open: only that one is fetched. */
    fun onScreen(tab: com.cairnlabs.core.ui.VaultTab): com.cairnlabs.core.format.v2.ItemV2? = when {
        viewing != null -> viewerItem
        filesTab.page != null -> filesTab.page
        filesTab.elsewhere != null -> filesTab.elsewhere?.item
        noteSound != null -> noteSound
        tab == com.cairnlabs.core.ui.VaultTab.AUDIO -> audio.open
        else -> null
    }

    /** A player that waits for its file: [com.cairnlabs.core.viewer.VideoModel.arrived]. */
    fun newPlayer(item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.viewer.VideoModel = host.newVideo(vault, item).also { player ->
        if (cloud == null) return@also
        player.waits = { cloud?.waits(item.id) == true }
        players[item.id] = player
    }

    /** [then] with those of [items] whose files can be read, once they are here ([com.cairnlabs.core.ui.CloudParts.use]); at once where nothing is in a backup alone. */
    fun withFiles(items: List<com.cairnlabs.core.format.v2.ItemV2>, then: (ready: List<com.cairnlabs.core.format.v2.ItemV2>, done: () -> Unit) -> Unit) {
        cloud?.use(items, then) ?: then(items) {}
    }

    /** "Delete" of an item that no backup has: to Recently deleted as any other, with Undo; its page closes. */
    fun deleteFromBar(item: com.cairnlabs.core.format.v2.ItemV2) {
        if (filesTab.page?.id == item.id) filesTab.closeReader()
        if (audio.open?.id == item.id) audio.closeOpen()
        if (noteSound?.id == item.id) noteSound = null
        model.delete(listOf(item.id)) {
            filesTab.refresh()
            audio.refresh()
        }
    }

    /** P36.7: inside the lock itself, every choice, order, filter, Undo offer and delete question goes. */
    fun locked() {
        model.locked()
        audio.locked()
        files.locked()
        notes.locked()
        chosenDelete.cancel()
        fileActions.deleting = null
        endCloud()
    }

    /** P36.18: the recording playing over the open note. */
    var noteSound by mutableStateOf<com.cairnlabs.core.format.v2.ItemV2?>(null)

    /**
     * P36.18: a tap on a note's attachment. What is typed is saved first, the keyboard's field is let go, and only one
     * thing is opened at a time.
     */
    fun openFromNote(editor: com.cairnlabs.core.notes.NoteEditorModel, item: com.cairnlabs.core.format.v2.ItemV2, letGo: () -> Unit) {
        if (vault.isLocked || viewing != null || noteSound != null) return
        if (filesTab.page != null || filesTab.opening != null || filesTab.elsewhere != null) return
        val opens = com.cairnlabs.core.notes.Attachments.opens(item) ?: return
        editor.saveNow {}
        letGo()
        when (opens) {
            com.cairnlabs.core.notes.NoteOpens.VIEWER -> {
                // The other shelf has it.
                if (model.items.none { it.id == item.id }) model.setShelf(com.cairnlabs.core.gallery.Shelf.ALL)
                model.items.indexOfFirst { it.id == item.id }.let { if (it >= 0) viewing = it }
            }
            com.cairnlabs.core.notes.NoteOpens.SOUND -> noteSound = item
            com.cairnlabs.core.notes.NoteOpens.FILE -> filesTab.open(item)
        }
    }

    /** The note that opened something is gone: what it opened goes too (P36.18). */
    fun leaveNote() {
        noteSound = null
        filesTab.leave()
        openInApp.dismiss()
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
                if (filesTab.page != null) filesTab.closeReader()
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
        withFiles(listOf(item)) { _, done ->
            host.exportFile(vault, item) { outcome ->
                done()
                com.cairnlabs.core.ui.exportNotice(outcome)?.let(onNotice)
            }
        }
    }

    /** What is in use now, for the phone's camera to not open over it ([InUse]). */
    fun inUse(tab: com.cairnlabs.core.ui.VaultTab) = InUse(
        tab = tab,
        note = editing,
        imports = listOf(import.running, fileImport.running, shareImport.running, audioImport.running),
        busy = viewing != null || confirmShare != null || share.running || share.sheetOpen || cameraOpen || recording ||
            filesTab.page != null || viewerScan != null || host.systemScreenOpen,
    )

    /** The phone's camera is out or its shot is being saved: a dark cover over the grid ([phoneCameraCover]). */
    val phoneCover: Boolean get() = phoneCameraCover(openPhone != null, phoneBusy, cameraOpen, savingVideo != null)

    /** The viewer, a memory, the camera or the phone camera's cover is over the tabs. */
    val overlay: Boolean get() = viewing != null || cameraOpen || phoneCover || model.openMemory != null
}

/**
 * Smart search (Owner 2026-12-24): photos found by what is in them join each search. And a category or person asked for
 * while this screen was already there opens now ([GalleryParts] opens one it is made with).
 */
@Composable
private fun GalleryParts.SmartSearchEffects(smartAlbum: AlbumToOpen?) {
    LaunchedEffect(smartAlbum?.album) {
        val ask = smartAlbum ?: return@LaunchedEffect
        if (opened !== ask.album) {
            opened = ask.album
            model.openAlbum(ask.album, ask.back)
        }
        ask.shown()
    }
    LaunchedEffect(search.query, vault.photoSearchOn, model.smartChanges) {
        val terms = search.terms
        // An answer still to come is for older words. One is asked for again below, so waiting always ends.
        com.cairnlabs.core.find.ItemSearch.forgetAsked()
        if (terms.isEmpty()) com.cairnlabs.core.find.ItemSearch.meaning = null
        if (terms.isEmpty() || com.cairnlabs.core.find.ItemSearch.meaning?.terms == terms) return@LaunchedEffect
        kotlinx.coroutines.delay(SMART_SEARCH_PAUSE_MS) // the words settle while typing, so one encoding per search
        host.searchByMeaning(vault, terms) { _ -> if (search.terms == terms) model.meaningAnswered(terms) }
    }
    // "See all" was left, or its last photo went.
    LaunchedEffect(search.all, model.arranged) {
        val key = search.all
        // Under a category or a person there are no results; the group is there again after it.
        if (model.openSmart != null) return@LaunchedEffect
        if (key == null || photoGroup(key) && model.arranged.runs.none { it.key == key }) model.showGroup(null)
    }
    LaunchedEffect(search.query) {
        val terms = search.terms
        if (terms.isEmpty() || com.cairnlabs.core.find.ItemSearch.noteText?.terms == terms) return@LaunchedEffect
        kotlinx.coroutines.delay(SMART_SEARCH_PAUSE_MS)
        host.searchNoteText(vault, terms) { hits ->
            if (search.terms != terms) return@searchNoteText
            if (hits != null) {
                com.cairnlabs.core.find.ItemSearch.noteText = hits
                notes.refresh()
                journal.refresh()
            }
            search.notesAnswered = terms
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.Lifecycle(onSynced: () -> Unit) {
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
        host.syncDrive(vault) { addedSomething(); onSynced() }
    }
    // §27.3: what the models have not looked at yet. The loop starts itself again when the vault's items change; the host
    // stops it at the lock.
    LaunchedEffect(vault) { host.startSmartIndex(vault) }
    // P20.4: an import started in a folder is filed into it when it ends (the last item's refresh comes while it runs).
    LaunchedEffect(filesTab, fileImport.running) { if (!fileImport.running) filesTab.refresh() }
    DisposableEffect(model) {
        model.start()
        // P16.2: the 30-day purge, after the gallery is on screen. Step 2: then the opening does it, once the locked lists are merged.
        if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) model.purgeExpired()
        onDispose {
            import.cancel()
            shareImport.cancel()
            // Stops its import too, and closes a PDF open in the reader.
            filesTab.dispose()
            scanTools.end()
            openInApp.dispose()
            share.dispose()
            leaveCloud()
            files.dispose()
            audio.dispose()
            model.dispose()
        }
    }
    DisposableEffect(audioImport) { onDispose { audioImport.cancel() } }
    DisposableEffect(vault) {
        val remove = host.addLockListener(::locked)
        onDispose { remove() }
    }
}

/**
 * docs/PLAN_CLOUD_3.md: the lists of all tabs hear where the items are, and the item on the screen is fetched if only the backup has it ([GalleryParts.cloud]). Nothing
 * runs while the switch is off.
 */
@Composable
@NonSkippableComposable
private fun GalleryParts.PlacesEffects(
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?,
    tab: com.cairnlabs.core.ui.VaultTab,
    onStorage: () -> Unit,
    onOpenAutoBackup: (() -> Unit)?,
) {
    val whereabouts = autoBackup?.whereabouts
    if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS || whereabouts == null) return
    LaunchedEffect(whereabouts) {
        while (true) {
            whereabouts.look()
            kotlinx.coroutines.delay(com.cairnlabs.core.backup.auto.Whereabouts.LOOK_EVERY_MS)
        }
    }
    val places = whereabouts.places
    // An item that was just downloaded leaves the list of the cloud only once its page is closed, or the page would be another's.
    val held = cloud?.page != null && model.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD
    LaunchedEffect(places, held) { if (!vault.isLocked && !held) model.cloud.tell(places) }
    com.cairnlabs.core.ui.LocalCloudPages.current?.let { pages ->
        SideEffect {
            pages.parts = cloud
            pages.folder = autoBackup.state.let { it.folder != null && it.drive == null }
        }
        // The first visit to Cloud is over once another shelf is chosen.
        val there = model.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD
        DisposableEffect(pages, there) { onDispose { if (there) pages.introSeen = true } }
    }

    LaunchedEffect(vault) { host.openCloud(vault, ::cloudReady) }
    val parts = cloud ?: return
    val item = onScreen(tab)
    LaunchedEffect(parts, item) { parts.show(item) }
    LaunchedEffect(parts, parts.state, parts.several, parts.downloads?.chosen) { parts.changed() }
    // Also when what a button began is over: signing in to the same account may leave the state as it was.
    LaunchedEffect(parts, autoBackup.state, autoBackup.busy) { if (!autoBackup.busy) parts.backupChanged() }
    SideEffect {
        parts.actions = com.cairnlabs.core.ui.CloudActions(
            useMobileData = { autoBackup.setDriveOnMobileData(true) },
            signIn = autoBackup::signInAgain,
            // Its notice and questions are the Backup page's.
            turnOn = {
                autoBackup.turnDriveOn()
                onOpenAutoBackup?.invoke()
            },
            chooseFolder = autoBackup::chooseFolderAgain,
            seeStorage = onStorage,
            delete = ::deleteFromBar,
        )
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
            // The rail's Search, from beside one of the left menu's pages.
            com.cairnlabs.core.ui.FirstAction.SEARCH -> openBarSearch(com.cairnlabs.core.ui.VaultTab.PHOTOS.takeIf { model.openSmart != null })
            // Private gallery: Storage's "Largest photos and videos" (that page may have replaced this screen).
            com.cairnlabs.core.ui.FirstAction.LARGEST -> model.showLargest()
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
    val tasks = com.cairnlabs.core.guide.GuideTask.shown(host.smartSearchAvailable)
    val smartSearch = com.cairnlabs.core.ui.LocalSmartSearch.current
    val guideState: com.cairnlabs.core.ui.GetStartedState? = if (guide == null || !(guideLive || model.guideAllSet)) {
        null
    } else {
        val ticks = com.cairnlabs.core.guide.guideTicks(
            guide.state,
            model.guideHolds.copy(
                shortcutPinned = shortcutPinned,
                backupOn = autoBackup?.let { it.visible && it.state.anyOn } == true,
            ),
            tasks,
        )
        val all = ticks.size == tasks.size
        // All of them: gone for good. Open, it shows the last tick first. In the new look the card itself ends it (P36.11).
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
                    // Its introduction, or its page once something is on.
                    com.cairnlabs.core.guide.GuideTask.SMART -> smartSearch?.onOpen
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
            tasks = tasks,
        )
    }
    if (pinFlow != null) com.cairnlabs.core.ui.PinAnswerWatch(pinFlow)
    // All of them and closed: not shown at all while it is being put away.
    return guideState?.takeIf { it.moments?.allSet == true || it.open || it.ticked.size < tasks.size }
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

/**
 * Whether the new look's search page stands in place of [tab]. "See all" of photos is the Photos grid with that group alone,
 * a person or a category is its album, and a recording is played on its own tab; the search waits under all three.
 */
private fun GalleryParts.searchPageShown(tab: com.cairnlabs.core.ui.VaultTab): Boolean = host.emberUi && search.open && when (tab) {
    com.cairnlabs.core.ui.VaultTab.VAULT -> false
    com.cairnlabs.core.ui.VaultTab.PHOTOS -> model.openSmart == null && !photoGroup(search.all)
    com.cairnlabs.core.ui.VaultTab.AUDIO -> audio.open == null
    else -> true
}

/** Whether [key] is a group of photos: "See all" of any other is on the search page itself. */
internal fun photoGroup(key: String?): Boolean = com.cairnlabs.core.find.SearchGroup.ofPhotos(key)

/** The search page of all four tabs (Owner 2026-12-27). What is tapped opens on its own tab, and leaving the search comes back to [tab]. */
@Composable
@NonSkippableComposable
private fun GalleryParts.SearchPage(
    modifier: Modifier,
    tab: com.cairnlabs.core.ui.VaultTab,
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
    uploads: com.cairnlabs.core.backup.auto.PendingUploads?,
) {
    WatchUploads(uploads)
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val on: (com.cairnlabs.core.ui.VaultTab, () -> Unit) -> Unit = { to, open ->
        besideFirst(beside) {
            search.goingFrom(tab)
            if (to != tab) goTo(to)
            open()
        }
    }
    val arranged = model.arranged
    val terms = search.terms
    // A note written, a file or a recording renamed, or notes searched through: their tabs' lists say it to the screen, and the index has a new number.
    val lists = listOf<Any?>(model.cloud.showing, model.cloud.places, notes.notes, files.rows, audio.groups, search.notesAnswered, if (vault.isLocked) 0L else vault.manifest.generation)
    val others = remember(vault, search.query, arranged, lists) {
        if (vault.isLocked) emptyMap() else com.cairnlabs.core.find.OtherResults.of(model.cloud.shown(vault.items), terms, audio::label)
    }
    // A search is for the whole vault: with "Cloud" chosen it goes on in "All"; from "On this phone" the page says how many more are in the backup.
    if (search.active && model.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) LaunchedEffect(Unit) { model.setShelf(com.cairnlabs.core.gallery.Shelf.ALL) }
    val othersInCloud = remember(vault, search.query, arranged, lists) {
        if (vault.isLocked || terms.isEmpty() || model.cloud.showing != com.cairnlabs.core.gallery.Shelf.PHONE) 0
        else com.cairnlabs.core.find.OtherResults.of(model.cloud.inCloud(vault.items), terms, audio::label).values.sumOf { it.size }
    }
    val fitting = remember(vault, search.query, arranged) { if (vault.isLocked) emptyList() else model.fitting(terms) }
    val toTap = remember(vault, arranged) { model.toTap() }
    val features = searchFeatures(host)
    com.cairnlabs.core.ui.EmberSearchPage(
        search = search,
        place = searchPlace,
        features = features,
        photos = model,
        toTap = toTap,
        categories = fitting.filterIsInstance<com.cairnlabs.core.gallery.OpenAlbum.Category>(),
        // From before the last letter, the photos are not these words' yet.
        runs = if (model.searchTerms == terms) arranged.runs else emptyList(),
        lessLikely = arranged.lessHidden,
        pending = terms.isNotEmpty() && (model.searchTerms != terms || search.notesAnswered != terms || arranged.meaningPending && com.cairnlabs.core.find.SearchKind.THINGS in features),
        others = others,
        audioLabel = audio::label,
        crop = { face, loaded -> host.faceCrop(vault, face, loaded) },
        tiles = photoTiles,
        onSmart = { of -> on(com.cairnlabs.core.ui.VaultTab.PHOTOS) { model.openAlbum(of) } },
        onPhoto = { item -> on(com.cairnlabs.core.ui.VaultTab.PHOTOS) { model.items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }?.let { viewing = it } } },
        onOther = { item ->
            when (item.mediaType) {
                com.cairnlabs.core.format.v2.ItemV2.MEDIA_NOTE -> on(com.cairnlabs.core.ui.VaultTab.NOTES) { edit(item, item.noteKind) }
                com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO -> on(com.cairnlabs.core.ui.VaultTab.AUDIO) { audio.choice.clear(); audio.tap(item) }
                else -> on(com.cairnlabs.core.ui.VaultTab.FILES) { filesTab.open(item) }
            }
        },
        onSeeAll = { key, less -> if (photoGroup(key)) on(com.cairnlabs.core.ui.VaultTab.PHOTOS) { model.showGroup(key, less) } else search.all = key },
        modifier = if (overlay || editing != null && !beside || filesTab.page != null && !beside) modifier.clearAndSetSemantics { } else modifier,
        notBackedUp = { uploads?.items.orEmpty() },
        inCloud = if (model.searchTerms == terms) model.shelfPage.more + othersInCloud else 0,
        onCloud = { model.setShelf(com.cairnlabs.core.gallery.Shelf.ALL) },
    )
}

@Composable
@NonSkippableComposable
private fun GalleryParts.HomeBackEffects(
    tab: com.cairnlabs.core.ui.VaultTab,
    over: OverTheTab,
    onTab: (com.cairnlabs.core.ui.VaultTab) -> Unit,
) {
    // Back on the Audio, Files, Notes or Vault tab ([homeBack]); the recorder, the note editor, a file
    // reader and a list that is choosing take Back while open.
    val fileReader = filesTab.page
    val choosing = choosingOn(tab)
    // P20.4: Back in an open folder goes to every file first.
    val inFolder = tab == com.cairnlabs.core.ui.VaultTab.FILES && filesTab.library.openFolderId != null
    // The Vault tab has no search, so one left open on another tab waits there (P21.3).
    val searchOpenHere = search.open && tab != com.cairnlabs.core.ui.VaultTab.PHOTOS && tab != com.cairnlabs.core.ui.VaultTab.VAULT
    // In the new look the group page lies over the left menu ([EmberOverTheMenu]).
    val groupBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.OVER_MENU)
    val folderBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.FOLDER)
    // A recording's page takes Back while open.
    val recordingOpen = tab == com.cairnlabs.core.ui.VaultTab.AUDIO && audio.open != null
    DisposableEffect(tab, recording, editing != null, fileReader != null, choosing != null, searchOpenHere, inFolder, over.group, over.menu, cameraOpen || phoneCover, recordingOpen) {
        // The camera takes Back while open; this sets the tab's again once it closes (P21.34: "Back to Files" lands here).
        val back = backFrom(tab).takeIf { !recording && editing == null && fileReader == null && choosing == null && !cameraOpen && !phoneCover && !recordingOpen }
        // Back closes a group page, or an open search, or a folder, before it leaves the tab.
        if (back != null) {
            host.setBackHandler {
                when (homeBack(tab, over.group, searchOpenHere, inFolder, inAlbum = false, menuOpen = over.menu)) {
                    HomeBack.CLOSE_GROUP -> over.onCloseGroup()
                    HomeBack.CLOSE_MENU -> over.onCloseMenu()
                    HomeBack.CLOSE_SEARCH -> search.leave()
                    HomeBack.CLOSE_FOLDER -> filesTab.library.closeFolder()
                    HomeBack.TO_PHOTOS -> onTab(back)
                    // Only Photos has albums, and Back there is the next effect's.
                    HomeBack.CLOSE_ALBUM, HomeBack.CLEAR_SELECTION, HomeBack.LEAVE -> {}
                }
            }
            when (homeBack(tab, over.group, searchOpenHere, inFolder, inAlbum = false, menuOpen = over.menu)) {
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
    DisposableEffect(recordingOpen) {
        if (recordingOpen) host.setBackHandler { audio.closeOpen() }
        onDispose { if (recordingOpen) host.setBackHandler(null) }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.TimerHooks() {
    // P18.9: a timer's change re-reads every list; the once-a-minute sweep waits while something open could lose its item.
    val timers = com.cairnlabs.core.ui.LocalTimerActions.current
    val fileReader = filesTab.page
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
                viewing != null || model.openMemory != null || cameraOpen || recording || editing != null || fileReader != null || openPhone != null ||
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
    over: OverTheTab,
    onDarkOverlay: (Boolean) -> Unit,
) {
    // The cover counts as an overlay, so the bar icons stay light from the vault camera to the phone's and back.
    // Ember (Android): the PDF reader sits on black in both themes, so its bar icons are light too.
    // P36.13: beside the list it is a panel clear of the bars, whose icons then stay the list's.
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val darkOverlay = overlay || (com.cairnlabs.core.ui.ember.emberUi() && filesTab.reader is com.cairnlabs.core.files.OpenFile.Pdf && !beside && !pdfTextUp)
    DisposableEffect(darkOverlay) {
        onDarkOverlay(darkOverlay)
        onDispose { onDarkOverlay(false) }
    }
    // A result opened over the search: the keyboard does not stay up over it, nor come back with the search.
    val covered = overlay || filesTab.page != null || audio.open != null
    val keyboardAway = com.cairnlabs.core.ui.rememberKeyboardAway()
    LaunchedEffect(covered) { if (covered && search.open) keyboardAway() }
    // P16.1: inside an album, Back returns to the whole vault, or to the page a category or a person was opened from. The
    // viewer and the camera take Back while they are open; this effect sets it again once they close.
    val inAlbum = model.open != null
    // P16.3: the search text filters each tab through its model. Back closes an open search before it leaves an album.
    LaunchedEffect(model, search.query) { model.setSearch(search.terms) }
    LaunchedEffect(audio, search.query) { audio.setSearch(search.terms) }
    LaunchedEffect(files, search.query) { files.setSearch(search.terms) }
    LaunchedEffect(notes, search.query) { notes.setSearch(search.terms) }
    LaunchedEffect(journal, search.query) { journal.setSearch(search.terms) }
    val searchOpen = search.open && tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && model.openSmart == null
    // On Photos only (P21.3): on another tab an album left open waits, and Back is the tab's ([homeBack]).
    val onPhotos = tab == com.cairnlabs.core.ui.VaultTab.PHOTOS
    val photosSelecting = onPhotos && model.choosing
    val albumBack = pageBack(com.cairnlabs.core.ui.ember.EmberPlace.ALBUM)
    DisposableEffect(inAlbum, overlay, searchOpen, onPhotos, photosSelecting, over.menu) {
        val back: (() -> Unit)? = if (overlay || !onPhotos) null else when (homeBack(tab, false, searchOpen, inFolder = false, inAlbum = inAlbum, selecting = photosSelecting, menuOpen = over.menu)) {
            HomeBack.CLOSE_MENU -> over.onCloseMenu
            HomeBack.CLEAR_SELECTION -> model::clearSelection
            HomeBack.CLOSE_SEARCH -> search::leave
            HomeBack.CLOSE_ALBUM -> model::leaveAlbum
            // LEAVE: no handler, so the system's Back leaves the app.
            else -> null
        }
        if (back != null) host.setBackHandler(back)
        // No picture of Photos under the finger when Back leads to another page.
        if (back != null && inAlbum && !over.menu && !photosSelecting && !searchOpen && !model.leavesToPage) host.setBackPreview(albumBack)
        onDispose { if (back != null) host.setBackHandler(null) }
    }
}

/** What every tab's top row and movement go by. */
@Composable
@NonSkippableComposable
private fun AroundTheTabs(
    parts: GalleryParts,
    tab: com.cairnlabs.core.ui.VaultTab,
    panes: com.cairnlabs.core.ui.ember.EmberPanes,
    openSettings: (() -> Unit)?,
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?,
    onRecentlyDeleted: () -> Unit,
    onStorage: () -> Unit,
    content: @Composable () -> Unit,
) {
    // Ember (Android): a new tab's page comes in from the side of the tab that was picked (P36.4); the pages'
    // own arrivals hold still under it, as they do in a sliding page, so a tab change is one movement.
    val ember = com.cairnlabs.core.ui.ember.emberUi()
    androidx.compose.runtime.CompositionLocalProvider(
        com.cairnlabs.core.ui.LocalOpenSettings provides openSettings,
        com.cairnlabs.core.ui.LocalSettingsWait provides { settingsWait(parts.host, parts.vault, autoBackup) },
        // P36.7: every tab's ⋮ also has Recently deleted and Storage; left out while importing (P8.8), as on Photos.
        com.cairnlabs.core.ui.LocalTabPlaces provides com.cairnlabs.core.ui.TabPlaces(
            deletedCount = parts.model.deletedCount,
            // P36.14: these pages take the list's place, so what is open beside it is saved and closed first.
            recentlyDeleted = parts.leavingFor(panes.side, onRecentlyDeleted).takeIf { parts.canAdd() },
            storage = parts.leavingFor(panes.side, onStorage).takeIf { parts.canAdd() },
        ),
        com.cairnlabs.core.ui.ember.LocalEmberTabs provides com.cairnlabs.core.ui.ember.rememberEmberTabs(tab),
        com.cairnlabs.core.ui.LocalInSlidingPage provides (ember || com.cairnlabs.core.ui.LocalInSlidingPage.current),
        content = content,
    )
}

/** The tabs ([content]) with the left menu under them, and a page of the menu over both. */
@Composable
@NonSkippableComposable
private fun GalleryParts.OverTheMenu(
    tab: com.cairnlabs.core.ui.VaultTab,
    over: OverTheTab,
    vaultTab: @Composable (tabs: (@Composable (Modifier) -> Unit)?, pagesHeld: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    com.cairnlabs.core.ui.EmberOverTheMenu(tab == com.cairnlabs.core.ui.VaultTab.VAULT) {
        com.cairnlabs.core.ui.EmberLeftMenu(open = over.menu && !over.group, onClose = over.onCloseMenu, menu = { vaultTab(null, !canAdd()) }, content = content)
    }
}

/** Search in the bar or the rail. A category's or a person's photos have no search of their own, so it is the tab's. */
private fun GalleryParts.openBarSearch(tab: com.cairnlabs.core.ui.VaultTab?) {
    if (tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && model.openSmart != null) model.closeAlbum()
    search.openSearch()
}

/** A tab picked in the bar or the rail. The new look's search page would stand in its place, so the search ends. */
private fun GalleryParts.pickTab(to: com.cairnlabs.core.ui.VaultTab, goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit) {
    if (host.emberUi) search.close()
    goTo(to)
}

/** The button the open search came out of, and goes back into: the bar's, or an open album's or folder's own. */
private fun GalleryParts.searchButton(tab: com.cairnlabs.core.ui.VaultTab): String = when {
    tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && (model.open != null || model.aside != null) -> com.cairnlabs.core.ui.ember.EmberKeys.search("photos")
    tab == com.cairnlabs.core.ui.VaultTab.FILES && filesTab.library.openFolderId != null -> com.cairnlabs.core.ui.ember.EmberKeys.search(tab)
    else -> com.cairnlabs.core.ui.ember.EmberKeys.SEARCH
}

/** P36.13: a wide window's rail, and the page side of Notes and Files while nothing is open there. */
@Composable
@NonSkippableComposable
private fun GalleryParts.WideSides(
    panes: com.cairnlabs.core.ui.ember.EmberPanes,
    tab: com.cairnlabs.core.ui.VaultTab,
    tabsState: com.cairnlabs.core.ui.TabsState,
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
    onCloseMenu: () -> Unit,
) {
    if (!panes.rail) return
    // Beside a group page, Search is the tab's it was opened over. A search that is open keeps its words, also under a category or a person.
    val onSearch = {
        choosingOn(tab)?.clear()
        model.clearSelection()
        onCloseMenu()
        if (!search.open) openBarSearch(tab) else if (tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && model.openSmart != null) model.closeAlbum()
    }
    com.cairnlabs.core.ui.EmberRail(tab, state = tabsState, onSearch = { besideFirst(panes.side, onSearch) }, onSelect = { to ->
        if (to == tab && !(host.emberUi && search.open)) {
            refreshTab(to)
        } else {
            // The bar is away while choosing; the rail is not, so another tab ends the choosing.
            choosingOn(tab)?.clear()
            model.clearSelection()
            pickTab(to, goTo)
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
    androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.ember.LocalOpenItem provides filesTab.page?.id.takeIf { beside }) { com.cairnlabs.core.ui.FilesScreen(
        tab = filesTab,
        onOpen = { item ->
            if (!beside) filesTab.open(item) else if (filesTab.page?.id != item.id) besideFirst { filesTab.open(item) }
        },
        allowance = allowance,
        files = lists.files,
        shownFolder = lists.filesFolder,
        counterClosed = lists.filesCounterClosed,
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
        modifier = if (filesTab.page != null && !beside) modifier.clearAndSetSemantics { } else modifier,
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
        newPlayer = ::newPlayer,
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
        transcripts = if (!host.speechAvailable) null else com.cairnlabs.core.ui.TranscriptActions(
            load = { item, done -> host.transcript(vault, item, done) },
            copy = host::copyText,
            speechOn = vault.speechOn,
        ),
    )
}

@Composable
private fun WatchUploads(uploads: com.cairnlabs.core.backup.auto.PendingUploads?) {
    LaunchedEffect(uploads) {
        while (uploads != null) {
            uploads.look()
            kotlinx.coroutines.delay(com.cairnlabs.core.backup.auto.PendingUploads.LOOK_EVERY_MS)
        }
    }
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
    uploads: com.cairnlabs.core.backup.auto.PendingUploads?,
) {
    // Step 1c: a new photo, a run or a sync that got on or ended, a backup turned on or off: all are seen here.
    WatchUploads(uploads)
    val notBackedUp: () -> Set<com.cairnlabs.core.format.ObjectId> = remember(uploads) { { uploads?.items.orEmpty() } }
    GalleryScreen(
        model = model,
        notBackedUp = notBackedUp,
        allowance = allowance,
        grid = lists.photos,
        shownAlbum = lists.photosAlbum,
        counterClosed = lists.photosCounterClosed,
        onLock = host::lockNow,
        onLockdown = host::lockdown,
        onStorage = onStorage,
        onRecentlyDeleted = onRecentlyDeleted,
        // P21.31: the reminder's Back up now opens the automatic backup page, so only where that page opens.
        onBackUpNow = if (onOpenAutoBackup != null) onBackUpNow else null,
        searchFeatures = searchFeatures(host),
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
        onMemory = model::openMemory,
        tabs = tabsBar,
        search = search,
        searchExtras = alsoIn,
        corrections = corrections,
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
                leaveNote()
                // P36.14: covered while it is saved for a lock; the lock clears it ([LockBeside.locked]).
                if (!editor.savingForLock) editor.clear()
                notes.refresh()
                journal.refresh()
                attachBefore = null
                attachStarted = false
                cameraStartScan = false
            }
        }
        // Back saves and closes, unless the camera, the viewer or a file's reader is open over a record: they take Back while they are.
        val overRecord = cameraOpen || phoneCover || viewing != null || recording || filesTab.page != null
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
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        // P36.18: under a file's reader the note is not read out.
        val underReader = if (filesTab.page != null) Modifier.clearAndSetSemantics { } else Modifier
        // P36.13: beside the list in a wide window. Only the place changes, so a fold keeps the editor and its text.
        Box(Modifier.fillMaxSize().emberPageSide(panes).then(if (com.cairnlabs.core.ui.ember.emberUi()) Modifier.emberRetractFrom(retract, spot) else Modifier.arriveZoom()).then(underReader)) {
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
                    onOpen = { attached -> openFromNote(editor, attached) { focus.clearFocus() } },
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
            com.cairnlabs.core.ui.NoteFileStatus(filesTab, openInApp, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
        noteSound?.let { sound ->
            com.cairnlabs.core.ui.RecordingSheet(
                sound,
                name = if (emberNames) com.cairnlabs.core.ui.shownRecordingName(audio.label(sound), sound.originalName, is24) else audio.label(sound),
                gallery = model,
                newPlayer = ::newPlayer,
                onClose = { noteSound = null },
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
    // The page of a file that is still on its way from the backup has the same Back.
    filesTab.away?.let { coming ->
        DisposableEffect(coming.id) {
            host.setBackHandler { filesTab.closeReader() }
            host.setBackPreview(backPreview)
            onDispose { host.setBackHandler(null) }
        }
        Box(Modifier.fillMaxSize().emberPageSide(panes)) {
            com.cairnlabs.core.ui.CloudFilePage(
                coming,
                fileActions.menu(coming, { item -> exportFile(item, onNotice) }, { filesTab.setFavourite(listOf(it.id), !it.favourite) }, timers = com.cairnlabs.core.ui.timerEntries(listOf(coming))),
                onClose = filesTab::closeReader,
            )
        }
    }
    if (fileReader != null) {
        // The Text view of a PDF, over the reader; Back goes to Pages first. It keeps its place while Pages shows.
        val pdfText = remember(fileReader.item.id) { com.cairnlabs.core.ui.PdfTextState() }
        DisposableEffect(fileReader.item.id) {
            host.setBackHandler { if (pdfText.open) pdfText.close() else filesTab.closeReader() }
            host.setBackPreview(backPreview)
            onDispose { host.setBackHandler(null) }
        }
        // P36.18: a reader opened from a note has no file row under it.
        val fromNote = editing != null
        val readerMenu = fileActions.menu(fileReader.item, { item -> exportFile(item, onNotice) }, { filesTab.setFavourite(listOf(it.id), !it.favourite) }, timers = com.cairnlabs.core.ui.timerEntries(listOf(fileReader.item)), onMoveToFolder = { fileActions.folders.addTo = listOf(it.id) }, inFolder = !fromNote && filesTab.library.openFolderId != null, scanTools = scanTools)
        val pageMenu = com.cairnlabs.core.ui.withDownload(fileReader.item.id, readerMenu)
        // Ember (Android): the reader grows out of the tapped file row; else the old arrival. From a note it is pushed in.
        val spot = if (fromNote) null else com.cairnlabs.core.ui.ember.EmberKeys.file(fileReader.item.id.toHex())
        // P36.13: beside the list in a wide window; the black of a PDF is then a panel clear of the bars.
        val panel = if (panes.side && fileReader is com.cairnlabs.core.files.OpenFile.Pdf) Modifier.emberDarkPanel() else Modifier
        // Beside the list a PDF is a panel with margins: they must not show the note under it, or pass taps to it.
        val coversNote = fromNote && panes.side
        if (coversNote) Box(Modifier.fillMaxSize().emberPageSide(panes).background(androidx.compose.material3.MaterialTheme.colorScheme.surface).pointerInput(Unit) { })
        Box(Modifier.fillMaxSize().emberPageSide(panes).then(panel).then(if (com.cairnlabs.core.ui.ember.emberUi()) Modifier.emberRetractFrom(retract, spot) else Modifier.arriveZoom())) {
            when (fileReader) {
                is com.cairnlabs.core.files.OpenFile.Pdf -> {
                    val name = com.cairnlabs.core.files.displayName(fileReader.item.originalName)
                    val textOn = host.textReadingAvailable && vault.textReadingOn
                    val modeSwitch: (@Composable () -> Unit)? = if (!textOn) null else {
                        {
                            com.cairnlabs.core.ui.ReaderModeSwitch(
                                text = pdfText.open,
                                onPages = pdfText::close,
                                onText = { pdfText.show { done -> host.pdfText(vault, fileReader.item, done) } },
                            )
                        }
                    }
                    com.cairnlabs.core.ui.PdfReaderScreen(
                        fileReader,
                        onClose = filesTab::closeReader,
                        onShare = { confirmShare = listOf(fileReader.item) },
                        menu = pageMenu,
                        notice = notice,
                        onDismissNotice = onDismissNotice,
                        modeSwitch = modeSwitch,
                    )
                    val textUp = pdfText.open && modeSwitch != null
                    DisposableEffect(textUp) {
                        pdfTextUp = textUp
                        onDispose { pdfTextUp = false }
                    }
                    if (textUp && modeSwitch != null) com.cairnlabs.core.ui.PdfTextScreen(
                        pdfText,
                        name,
                        pageCount = fileReader.pages.pageCount,
                        terms = search.terms,
                        onClose = filesTab::closeReader,
                        onShare = { confirmShare = listOf(fileReader.item) },
                        menu = pageMenu,
                        modeSwitch = modeSwitch,
                        onCopy = { text, cut ->
                            host.copyText(text) { said ->
                                pdfText.notice = if (cut && said != COPY_PDF_TEXT_FAILED) com.cairnlabs.core.ui.PDF_TEXT_COPIED_PART else said
                            }
                        },
                    )
                }
                is com.cairnlabs.core.files.OpenFile.Text -> com.cairnlabs.core.ui.TextReaderScreen(
                    fileReader,
                    onClose = filesTab::closeReader,
                    onShare = { confirmShare = listOf(fileReader.item) },
                    menu = pageMenu,
                    notice = notice,
                    onDismissNotice = onDismissNotice,
                )
            }
            com.cairnlabs.core.ui.CloudOpeningBar(fileReader.item.id, photo = false, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).safeDrawingPadding().padding(16.dp))
        }
    }
    // Ember (Android): a closed reader goes back into its file's row.
    com.cairnlabs.core.ui.ember.EmberRetractBack(retract, open = fileReader != null, modifier = Modifier.emberPageSide(panes))
}

@Composable
@NonSkippableComposable
private fun GalleryParts.FileDialogs() {
    com.cairnlabs.core.ui.FolderDialogs(fileActions.folders, filesTab)
    // P36.18: "Open in another app?" over the Files tab or a note, from this one place.
    com.cairnlabs.core.ui.OpenElsewhereOffer(filesTab, openInApp)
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
private fun GalleryParts.PhoneCameraLayer(
    onNotice: (String?) -> Unit,
    tab: com.cairnlabs.core.ui.VaultTab,
    goTo: (com.cairnlabs.core.ui.VaultTab) -> Unit,
    firstCamera: Boolean,
    onFirstCameraDone: (FirstCameraEnd?) -> Unit,
) {
    val first by rememberUpdatedState(firstCamera)
    val tabNow by rememberUpdatedState(tab)
    val go by rememberUpdatedState(goTo)
    // The run is over: the gallery, or the note the camera was opened from. Whatever was opened meanwhile stays.
    val end = { toPhotos: Boolean ->
        phoneSaved = null // said of this run's last shot only, never when the camera is opened anew
        if (!cameraOpen && viewing == null) cornerShots[0] = null
        if (toPhotos && editing == null && tabNow != com.cairnlabs.core.ui.VaultTab.PHOTOS) go(com.cairnlabs.core.ui.VaultTab.PHOTOS)
    }
    // P8.17: the phone's camera opens only once the vault camera has closed and let go of the
    // camera (its dispose runs before this effect). Where it goes from there: [afterPhoneCamera].
    LaunchedEffect(openPhone, cameraOpen) {
        val mode = openPhone ?: return@LaunchedEffect
        if (cameraOpen) return@LaunchedEffect
        // Long enough to read that the last one is saved. Before the next line, which starts this effect again.
        if (phoneSaved != null) kotlinx.coroutines.delay(SAVED_SEEN_MS)
        openPhone = null
        val again = phoneAgain
        phoneAgain = null
        // Looked at again: this can run well after the shot was saved, with something opened since.
        if (again != null && inUse(tabNow).movedOnFrom(again)) {
            end(false)
            return@LaunchedEffect
        }
        // After a saved shot the phone's camera comes straight back for the next one.
        // Checked and held in one step (review I1), so an import running meanwhile cannot take the same place.
        val held = allowance.take(phoneCameraKind(mode)) ?: run {
            // The free limit says so over the gallery when the run ends at it, else over the camera it was asked from.
            if (again != null) end(true) else {
                cameraStartMode = mode
                cameraOpen = true
            }
            return@LaunchedEffect
        }
        phoneBusy = true
        val then = inUse(tabNow)
        val back = { outcome: com.cairnlabs.core.camera.PhoneCameraOutcome ->
            held()
            phoneBusy = false
            // P31.9: the first camera ends with its first shot; a shot lost on the way ends it without a word.
            val after = afterPhoneCamera(outcome).let {
                if (first && outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED) AfterPhoneCamera.GRID else it
            }
            if (first && after == AfterPhoneCamera.GRID) {
                onFirstCameraDone(
                    when (outcome) {
                        com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED -> FirstCameraEnd.SAVED_BY_PHONE_CAMERA
                        com.cairnlabs.core.camera.PhoneCameraOutcome.CANCELLED -> FirstCameraEnd.NOTHING
                        else -> null
                    },
                )
            }
            // The app can be used while a video is being saved: then the phone's camera does not open over what is open now.
            val moved = inUse(tabNow).movedOnFrom(then)
            if (after == AfterPhoneCamera.PHONE_CAMERA && !moved) {
                phoneAgain = then
                phoneSaved = mode
                openPhone = mode
            } else {
                end(!moved && outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.CANCELLED)
            }
        }
        when (mode) {
            com.cairnlabs.core.camera.CaptureMode.PHOTO -> takePhoneCameraPhoto(host, model, onNotice, then = back)
            com.cairnlabs.core.camera.CaptureMode.VIDEO -> recordPhoneCameraVideo(host, model, onNotice, { savingVideo = it }, then = back)
        }
    }
    // Said once: it is not there again when the phone's camera comes back.
    DisposableEffect(host) {
        val remove = host.background { phoneSaved = null }
        onDispose { remove() }
    }
    // Back while it is said ends the run, as Back in the phone's camera does.
    val saying = phoneSaved != null && openPhone != null && !cameraOpen
    DisposableEffect(saying) {
        if (saying) host.setBackHandler {
            openPhone = null
            phoneAgain = null
            phoneSaved = null
            end(true)
        }
        onDispose { if (saying) host.setBackHandler(null) }
    }
    if (phoneCover) {
        // P36.20: plain black on the way there and back, so no ring flashes between the two cameras; a ring only for a
        // wait that is seen. No frames run while the phone's camera is in front, so a gap starts the wait again.
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            var start = withFrameNanos { it }
            var last = start
            while (true) {
                val now = withFrameNanos { it }
                if (now - last > COVER_GAP_NS) start = now
                last = now
                slow = now - start >= COVER_RING_NS
            }
        }
        Box(
            Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)
                // Nothing under it can be tapped by mistake.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            val saved = phoneSaved
            if (saved != null) com.cairnlabs.core.ui.PhoneShotSaved(saved)
            else if (slow) BusyRing(color = androidx.compose.ui.graphics.Color.White)
        }
    }
}

/** A memory's player over Photos. The viewer opens over it for a video, and closing that comes back to it. */
@Composable
@NonSkippableComposable
private fun GalleryParts.MemoryLayer() {
    val open = model.openMemory ?: return
    val key = open.kind to open.year
    val viewer = remember(vault, key) { host.newViewer(vault, { model.openMemory?.highlights.orEmpty() }, 0) }
    val playback = remember(vault, key) { com.cairnlabs.core.memories.MemoryPlayback() }
    DisposableEffect(viewer) { onDispose { viewer.dispose() } }
    // The viewer clears Back when it closes, so it is set again then.
    val covered = viewing != null
    DisposableEffect(viewer, covered) {
        if (!covered) host.setBackHandler(model::closeMemory)
        onDispose { if (!covered) host.setBackHandler(null) }
    }
    val arrival = Modifier.fillMaxSize().arriveZoom(backdrop = androidx.compose.ui.graphics.Color.Black)
    Box(if (covered) arrival.clearAndSetSemantics { } else arrival) {
        com.cairnlabs.core.ui.MemoryPlayer(
            memory = open,
            playback = playback,
            viewer = viewer,
            thumbnails = model,
            covered = covered,
            onOpenVideo = { viewing = it },
            onClose = model::closeMemory,
            keepScreenOn = host::setKeepScreenOn,
        )
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.CameraLayer(
    onNotice: (String?) -> Unit,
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
                // Said after the next unlock, as a recording's or a note's. While the vault is open the camera says it itself.
                it.onVideoLost = { if (vault.isLocked) onNotice(VIDEO_LOST_BY_LOCK) }
                // Not when another camera is open by then: that one knows nothing of this video.
                it.onVideoNotSaved = { if (!vault.isLocked && (!cameraOpen || it.gone)) onNotice(VIDEO_NOT_SAVED) }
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
                // Not while a phone-camera video is still being saved: it takes one at a time.
                onPhoneCamera = if (phoneBusy || savingVideo != null) null else ({ mode ->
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
                }),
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
private fun GalleryParts.PhotoLeftEffect(tab: com.cairnlabs.core.ui.VaultTab, menu: Boolean, lists: com.cairnlabs.core.ui.ListPlaces) {
    // Back from Smart search, opened from a photo's Details: that photo again. A page in between made these lists anew.
    LaunchedEffect(tab, menu, model.items.isEmpty()) {
        val left = lists.photoLeft ?: return@LaunchedEffect
        val onPhotos = tab == com.cairnlabs.core.ui.VaultTab.PHOTOS
        if (!com.cairnlabs.core.ui.photoComesBack(onPhotos, menu, viewing != null, model.items.isNotEmpty(), vault.isLocked)) return@LaunchedEffect
        lists.photoLeft = null
        if (left.album != null && model.open == null) model.openAlbum(left.album)
        model.items.indexOfFirst { it.id == left.item }.let { if (it >= 0) viewing = it }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.ViewerLayer(uploads: com.cairnlabs.core.backup.auto.PendingUploads?, lists: com.cairnlabs.core.ui.ListPlaces) {
    viewing?.let { start ->
        // P33.11: over the iPhone's SwiftUI camera, the photo from its corner is SwiftUI's too.
        if (fromCamera && host.cameraElsewhere) {
            HandCameraPhotoOver(start)
            return
        }
        // From a memory, its own highlights are paged through, and there is no tile of the grid to fly from.
        val fromMemory = remember(start) { model.openMemory != null }
        val listed: () -> List<com.cairnlabs.core.format.v2.ItemV2> = { if (fromMemory) model.openMemory?.highlights.orEmpty() else model.items }
        val viewer = remember(vault, start) { host.newViewer(vault, listed, start).also { v -> v.away = { item -> cloud?.cannotBeRead(item) == true } } }
        val onPage = viewer.current
        LaunchedEffect(viewer, onPage) { viewerItem = onPage }
        WatchUploads(uploads)
        // P22.4: flies in from the tile and back to it; from the camera it opens and closes as before.
        val flight = com.cairnlabs.core.ui.rememberViewerFlight(
            key = viewer,
            tiles = photoTiles.takeIf { !fromCamera && !fromMemory },
            openOn = listed().getOrNull(start)?.id,
            instant = fromCamera,
            onClosed = closeViewer,
        )
        DisposableEffect(viewer) {
            viewerFlight[0] = flight
            viewerAgain = viewer::again
            holdViewerBack()
            onDispose {
                viewerAgain = null
                viewerItem = null
                if (viewerFlight[0] === flight) viewerFlight[0] = null
                host.setBackHandler(null)
                viewer.dispose()
                fromCamera = false
            }
        }
        // P22.9: from the camera's corner the viewer waits, on black, for its photo, so that it arrives in one
        // movement with the picture in it. Not for long: a slow photo gets the viewer's own stand-in.
        val opened = remember(viewer) { listed().getOrNull(start) }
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
        val smart = com.cairnlabs.core.ui.LocalSmartSearch.current
        // Not for a photo in an open note: the note would lie over the page.
        val fromPhoto = smart?.takeIf { editing == null }?.let {
            com.cairnlabs.core.ui.SmartSearchUi(it.on, it.status) {
                // The page would open under the photo, so the photo makes way.
                lists.photoLeft = viewer.current?.let { on -> com.cairnlabs.core.ui.PhotoLeft(on.id, (model.open as? com.cairnlabs.core.gallery.OpenAlbum.Own)?.id) }
                cameraReturn = null
                model.closeMemory()
                viewing = null
                it.onOpen()
            }
        }
        Box(Modifier.fillMaxSize().then(arrival)) { androidx.compose.runtime.CompositionLocalProvider(com.cairnlabs.core.ui.LocalSmartSearch provides fromPhoto) {
            ViewerScreen(
                model = viewer,
                gallery = model,
                from = if (fromMemory) listed() else null,
                corrections = corrections.takeIf { !fromMemory },
                onSeePerson = { person ->
                    closeViewer()
                    model.openAlbum(com.cairnlabs.core.gallery.OpenAlbum.Person(person))
                },
                crop = { face, loaded -> host.faceCrop(vault, face, loaded) },
                kept = { item ->
                    val smaller = (cloud?.state as? com.cairnlabs.core.backup.auto.CloudState.Shown)?.takeIf { it.smallerCopy && it.item.id == item.id }
                    if (smaller != null) com.cairnlabs.core.ui.CloudListText.smallerCopy(cloud?.inFolder == true)
                    else com.cairnlabs.core.ui.keptLine(uploads?.where, waiting = item.id in uploads?.items.orEmpty(), away = model.cloud.isInCloud(item.id))
                },
                photoText = { item, done -> host.photoText(vault, item, done) },
                copyText = host::copyText,
                hasText = { item -> host.textReadingAvailable && vault.textReadingOn && com.cairnlabs.core.find.ItemSearch.pictureWords?.hasText(item.id) == true },
                flight = flight,
                onClose = closeViewer,
                onVideoShown = { viewerOnVideo = it },
                onImmersive = host::setSystemBarsHidden,
                newVideo = ::newPlayer,
                videoSurface = { video, surfaceModifier -> host.VideoSurface(video, surfaceModifier) },
                onShare = { confirmShare = it },
                // P21.22: a photo or video saved where the owner chooses, exactly as stored (an MKV too).
                onSaveToDevice = { item ->
                    withFiles(listOf(item)) { _, done ->
                        host.exportFile(vault, item) { outcome ->
                            done()
                            viewerSaveNotice = com.cairnlabs.core.ui.exportNotice(outcome)
                        }
                    }
                },
                saveNotice = viewerSaveNotice,
                onDismissSaveNotice = { viewerSaveNotice = null },
                // P16.7: after a save the grid is re-read; a replaced original drops out of it.
                newEdit = { item, w, h -> host.newPhotoEdit(vault, item, w, h) { model.refresh() } },
                waits = { item -> cloud?.waits(item.id) == true },
                beforeEdit = { item, begin -> cloud?.edit(item, begin) ?: begin() },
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
        } }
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
                // Nor to a memory it was opened from.
                model.closeMemory()
                search.close()
                if (photos) {
                    // The new pages are not a category's or a person's.
                    if (model.openSmart != null) model.closeAlbum()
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
                // A share holds what it needs from its start.
                withFiles(items) { ready, done ->
                    share.start(ready, chosen)
                    done()
                }
            },
            onDismiss = endShareQuestion,
            options = shareOptions,
            onOptions = { shareOptions = it },
            // Cropping needs the picture on screen, so it is offered from the viewer for one photo.
            // Private gallery: and only where a fresh copy can be made, since covers are drawn into that copy.
            onCrop = if (one != null && picture != null &&
                com.cairnlabs.core.media.ShareCleaner.methodFor(one.mimeType) != com.cairnlabs.core.media.ShareCleaner.Method.REFUSED
            ) {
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
                    onUseCovers = { boxes -> shareOptions = shareOptions.copy(covers = boxes) },
                )
            }
        }
    }
    cloud?.let { com.cairnlabs.core.ui.CloudSeveralLine(it) }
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
    LaunchedEffect(cameraOpen) { if (cameraOpen) { model.clearUndo(); model.clearMoveUndo(); corrections.close(); corrections.dismiss() } }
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
            // A correction's notice, in the same place; one notice at a time, so a delete or a move ends it.
            LaunchedEffect(model.lastDeleted, model.lastMoved) {
                if (model.lastDeleted.isNotEmpty() || model.lastMoved != null) corrections.dismiss()
            }
            // While an open photo's Details are up, they show it themselves.
            corrections.notice?.takeIf { !corrections.inDetails }?.let { said ->
                com.cairnlabs.core.ui.UndoPill(
                    said,
                    said.text,
                    detail = null,
                    onUndo = if (said.undo != null) corrections::undo else null,
                    onTimeout = { corrections.dismiss(said) },
                    modifier = barPadding,
                )
            }
        }
    }
}

@Composable
@NonSkippableComposable
private fun GalleryParts.GallerySheets() {
    com.cairnlabs.core.ui.CorrectionSheets(corrections, crop = { face, loaded -> host.faceCrop(vault, face, loaded) })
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

/** The vault's own camera: a video still being saved when the vault locked. A lock deletes what is not saved (CLAUDE.md rule 5). */
internal const val VIDEO_LOST_BY_LOCK =
    "The vault locked before your last video was saved, so it was deleted. A long video takes a while to save. Stay in the vault until it is done."

/** The same when it could not be saved with the vault still open (a full phone), and its camera is gone. The camera itself says so while it is open. */
internal const val VIDEO_NOT_SAVED = "Your last video could not be saved, so it was deleted."

/** The two above, for [n] videos of one lock. */
internal fun videosLost(text: String, n: Int): String = when {
    n < 2 -> text
    text == VIDEO_LOST_BY_LOCK -> "The vault locked before your last $n videos were saved, so they were deleted. A long video takes a while to save. Stay in the vault until they are done."
    else -> "Your last $n videos could not be saved, so they were deleted."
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
 * What the owner has in use beside the phone's camera (P36.20): the [tab], the open [note], which [imports] run, and
 * whether anything is [busy] over the tabs: the viewer, a share, the vault camera, a recording, a picker.
 */
internal class InUse(val tab: com.cairnlabs.core.ui.VaultTab, val note: Any?, val imports: List<Boolean>, val busy: Boolean) {
    /** Whether the owner went on to something else since [then]. An import that ran already does not count. */
    fun movedOnFrom(then: InUse): Boolean =
        busy || tab != then.tab || note != then.note || imports.zip(then.imports).any { (now, before) -> now && !before }
}

/** Where the phone camera hands back to. */
internal enum class AfterPhoneCamera { PHONE_CAMERA, GRID }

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
 * Where to go after the phone's camera: a saved photo (2026-11-16) or video (P36.20, Owner 2026-12-24) goes straight
 * back to the phone camera for the next one, so several can be taken in a row. Back there (a cancel) ends the run in
 * the gallery, not in the vault camera. A loss or refusal stays on the grid, where its notice shows.
 */
internal fun afterPhoneCamera(outcome: com.cairnlabs.core.camera.PhoneCameraOutcome): AfterPhoneCamera =
    if (outcome == com.cairnlabs.core.camera.PhoneCameraOutcome.SAVED) AfterPhoneCamera.PHONE_CAMERA else AfterPhoneCamera.GRID

/**
 * Whether the dark screen covers the grid while the phone's own camera is
 * [opening] or [busy] (open, or its shot being saved). Not under the vault
 * camera, and not while a video's saving progress is shown.
 */
internal fun phoneCameraCover(opening: Boolean, busy: Boolean, cameraOpen: Boolean, savingVideo: Boolean): Boolean =
    (opening || busy) && !cameraOpen && !savingVideo

/** How long the phone camera's black cover is seen before it shows a ring, and the gap between frames that means it was not seen. */
private const val COVER_RING_NS = 700_000_000L
private const val COVER_GAP_NS = 300_000_000L

/** How long "saved to your vault" is on the cover before the phone's camera opens over it; opening it takes a little longer still. */
private const val SAVED_SEEN_MS = 800L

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
    onDarkPage: (Boolean) -> Unit = {},
    notes: com.cairnlabs.core.ui.DownloadNotes,
    onStorage: () -> Unit,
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
    // P36.8: Ember's one Backup page also has the words, how to restore, and the reminder, as Backup and recovery has.
    var reminderDays by remember(open) { mutableStateOf(open?.manifest?.areaSettings?.backupReminderDays ?: 0L) }
    var reminderFailed by remember(open) { mutableStateOf(false) }
    val queue = open?.let { host.downloads(it) }
    val downloadCard = com.cairnlabs.core.ui.downloadCardPiece(
        queue.takeIf { model.state.drive?.deleting == false }, notes, goesOn = model.state.interval != com.cairnlabs.core.backup.auto.BackupInterval.NEVER,
        onPhotos = false, onSignIn = model::signInAgain, onSeeStorage = onStorage,
    )
    val downloadRow = com.cairnlabs.core.ui.downloadRowPiece(queue, open, notes)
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
        downloadCard = downloadCard,
        downloadRow = downloadRow,
    )
    // The owner may have deleted or restored one of them since the last sync: the card says what is true now.
    LaunchedEffect(open) { if (open != null && (host.driveSyncView?.heldDeletes ?: 0) > 0) host.countHeldDeletes(open) {} }
    com.cairnlabs.core.ui.AutoBackupScreen(
        model, host::nowMillis, onBack, modifier, wordsSaved = wordsSaved, onWords = onWords, onDriveBackups = onDriveBackups,
        // P36.18: only while Drive backup is on here (in a decoy it never is).
        driveQuality = model.driveQuality.takeIf { model.state.drive?.deleting == false },
        onDriveQuality = model::changeQuality,
        qualitySource = open?.let { remember(it) { driveQualitySource(host, it) } },
        holdBack = { back ->
            val current by rememberUpdatedState(back)
            DisposableEffect(Unit) {
                host.setBackHandler { current() }
                host.setBackPreview(null)
                // Back to the page's own Back; leaving the page altogether clears it just after.
                onDispose {
                    host.setBackHandler(onBack)
                    host.setBackPreview(backPreview)
                }
            }
        },
        onDarkPage = onDarkPage,
        syncView = host.driveSyncView,
        onRemoveDevice = { d -> open?.let { v -> host.removeSyncDevice(v, d) { model.refresh() } } },
        onHeldDeletes = open?.let { v ->
            com.cairnlabs.core.ui.HeldDeletesActions(
                count = { onDone -> host.countHeldDeletes(v, onDone) },
                keep = { host.decideHeldDeletes(v, keep = true, asked = host.driveSyncView?.heldDeletes ?: 0) { model.refresh() } },
                delete = { seen, onDone -> host.deleteHeld(v, seen) { now -> onDone(now); model.refresh() } },
            )
        } ?: com.cairnlabs.core.ui.HeldDeletesActions(),
        onDismissRevoked = { open?.let { v -> host.dismissRevokedNotice(v) } },
        more = more,
    )
}

/** docs/PLAN_CLOUD_3.md, 3.14: the downloading card on Photos after a restore; null for none. */
@Composable
private fun photosDownloadCard(
    host: AppHost,
    autoBackup: com.cairnlabs.core.backup.auto.AutoBackupModel?,
    notes: com.cairnlabs.core.ui.DownloadNotes,
    onStorage: () -> Unit,
): (@Composable () -> Unit)? {
    if (autoBackup == null || !notes.restored) return null
    val queue = host.openVault()?.takeIf { !it.isLocked }?.let { host.downloads(it) }
    return com.cairnlabs.core.ui.downloadCardPiece(
        queue, notes, goesOn = autoBackup.state.interval != com.cairnlabs.core.backup.auto.BackupInterval.NEVER,
        onPhotos = true, onSignIn = autoBackup::signInAgain, onSeeStorage = onStorage,
    )
}

/** docs/PLAN_CLOUD_3.md, 3.15: the question that waits for the owner, and the pattern or PIN before a delete. */
@Composable
private fun CloudAsks(host: AppHost, model: com.cairnlabs.core.backup.auto.AutoBackupModel, notes: com.cairnlabs.core.ui.DownloadNotes, onStorage: () -> Unit) {
    if (!host.emberUi) return
    model.cloudQuestion?.let { question ->
        val room = remember(question) { host.openVault()?.let { com.cairnlabs.core.ui.roomOn(it) } ?: 0L }
        com.cairnlabs.core.ui.CloudQuestionSheet(
            com.cairnlabs.core.ui.cloudAsk(question, room),
            onAnswer = { answer ->
                when (answer) {
                    com.cairnlabs.core.ui.CloudAnswer.DOWNLOAD_FIRST -> {
                        notes.then = when (question) {
                            is com.cairnlabs.core.backup.auto.CloudQuestion.TurningOff -> com.cairnlabs.core.ui.AfterDownload.TURN_OFF
                            is com.cairnlabs.core.backup.auto.CloudQuestion.Deleting -> com.cairnlabs.core.ui.AfterDownload.DELETE
                            is com.cairnlabs.core.backup.auto.CloudQuestion.OtherAccount -> null
                        }
                        notes.seen = false
                        model.downloadFirst()
                    }
                    com.cairnlabs.core.ui.CloudAnswer.GO_ON -> model.goOnWithout()
                    com.cairnlabs.core.ui.CloudAnswer.SEE_STORAGE -> {
                        model.leaveQuestion()
                        onStorage()
                    }
                }
            },
            onCancel = model::leaveQuestion,
        )
    }
    com.cairnlabs.core.ui.DeleteSecretPage(model.deleteAsk, host.background, host.settings().showPatternTrail)
}

/** P36.18: what "Photo quality on Drive" reads from [vault]. Every area alike. */
internal fun driveQualitySource(host: AppHost, vault: UnlockedVaultV2) = com.cairnlabs.core.ui.DriveQualitySource(
    photos = { com.cairnlabs.core.quality.qualityPhotos(vault) },
    albums = { vault.manifest.albums },
    openOriginal = { item ->
        // The viewer's own decoding: bounded in size, and wiped when let go or locked.
        val viewer = host.newViewer(vault, { listOf(item) }, 0)
        viewer.show(0)
        object : com.cairnlabs.core.quality.OriginalPicture<androidx.compose.ui.graphics.ImageBitmap> {
            override val state get() = viewer.state(item)
            override fun close() = viewer.dispose()
        }
    },
    atQuality = { item, quality, onDone -> host.photoAtQuality(vault, item, quality, onDone) },
    decode = { jpeg, onDone -> host.showJpeg(vault, jpeg, onDone) },
    locked = { vault.isLocked },
    openThumbnails = {
        val gallery = host.newThumbnails(vault)
        val release: () -> Unit = { gallery.dispose() }
        gallery to release
    },
)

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
    com.cairnlabs.core.ui.DeleteSecretPage(model.deleteAsk, host.background, host.settings().showPatternTrail)
}

@Composable
private fun Storage(host: AppHost, modifier: Modifier, onBack: () -> Unit, onRecentlyDeleted: () -> Unit, onLargest: () -> Unit) {
    val vault = host.openVault() ?: return
    val model = remember(vault) { host.newStorage(vault) }
    val similar = remember(vault) { host.newSimilarPhotos(vault) }
    val backPreview = pageBack()
    DisposableEffect(model) {
        model.load()
        host.setBackHandler(onBack)
        host.setBackPreview(backPreview)
        onDispose {
            host.setBackHandler(null)
            model.dispose()
            similar?.dispose()
        }
    }
    // Redrawn when Pro or the trial starts or ends while the page is open.
    com.cairnlabs.core.ui.proView()
    com.cairnlabs.core.ui.StorageScreen(
        model, onBack, onRecentlyDeleted, onLargest, modifier, limited = !host.itemAllowance(vault).unlimited,
        similar = similar, pictureOf = { item, onLoaded -> host.pictureOf(vault, item, onLoaded) },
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
private fun RecentlyDeletedPage(host: AppHost, modifier: Modifier, onBack: () -> Unit, onDarkOverlay: (Boolean) -> Unit, synced: Int) {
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
    // Another phone may have brought something back since the page was opened.
    LaunchedEffect(model, synced) { model.refresh() }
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
                // Details over the photo: Back closes them first, then the viewer again.
                holdBack = { onBack ->
                    val current by rememberUpdatedState(onBack)
                    DisposableEffect(Unit) {
                        host.setBackHandler { current() }
                        onDispose {
                            host.setBackHandler { flight.close() }
                            host.setBackPreview(flight)
                        }
                    }
                },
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
    /** The arrow on a group page, as Back ([HomeNav.leaveGroup]). */
    onLeaveGroup: () -> Unit = { onGroup(null) },
    tabs: (@Composable (Modifier) -> Unit)? = null,
    pagesHeld: Boolean = false,
    decoyMayBeLost: Boolean = false,
    onDecoy: (com.cairnlabs.core.protection.DecoyStatus) -> Unit = {},
    onDuress: (com.cairnlabs.core.protection.DuressStatus) -> Unit = {},
    onDisguise: () -> Unit = {},
    onHistory: () -> Unit = {},
    onRecoveryWords: () -> Unit = {},
    /** Smart features: the Categories album. */
    onCategories: () -> Unit = {},
    /** Faces: the People page. */
    onPeople: () -> Unit = {},
    peopleCount: Int? = null,
    /** The faces and names were deleted: the card's number is not true any more. */
    onPeopleForgotten: () -> Unit = {},
    /** Where the list is scrolled to, and its Storage line, kept until a lock. */
    places: com.cairnlabs.core.ui.ListPlaces? = null,
    /** P36.13: only the tab's list, beside the page its row [openRow] opened. */
    listOnly: Boolean = false,
    openRow: com.cairnlabs.core.ui.VaultGroup? = null,
    /** Smart search's Downloads page: what opens it, and whether this is it. */
    onDownloads: () -> Unit = {},
    downloads: Boolean = false,
    onDownloadsBack: () -> Unit = {},
    smartChanged: androidx.compose.runtime.MutableState<Int> = remember { mutableStateOf(0) },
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
    // The Smart features page: this area's own switch. A change shows in Photos at once.
    var memories by remember { mutableStateOf(reminderVault?.takeIf { !it.isLocked }?.memoriesOn) }
    var memoriesError by remember { mutableStateOf(false) }
    var smartPlacesError by remember { mutableStateOf(false) }
    var smartPlaces by remember { mutableStateOf(reminderVault?.takeIf { !it.isLocked }?.smartPlaces) }
    var textReading by remember(smartChanged.value) { mutableStateOf(reminderVault?.takeIf { !it.isLocked && host.textReadingAvailable }?.textReadingOn) }
    var textReadingError by remember { mutableStateOf(false) }
    var colours by remember { mutableStateOf(reminderVault?.takeIf { !it.isLocked && host.coloursAvailable }?.coloursOn) }
    var coloursError by remember { mutableStateOf(false) }
    var photoSearch by remember(smartChanged.value) { mutableStateOf(reminderVault?.takeIf { !it.isLocked && host.photoSearchAvailable }?.photoSearchOn) }
    var photoSearchError by remember { mutableStateOf(false) }
    var speech by remember(smartChanged.value) { mutableStateOf(reminderVault?.takeIf { !it.isLocked && host.speechAvailable }?.speechOn) }
    var speechError by remember { mutableStateOf(false) }
    var faces by remember(smartChanged.value) { mutableStateOf(reminderVault?.takeIf { !it.isLocked && host.facesAvailable }?.facesOn) }
    var facesError by remember { mutableStateOf(false) }
    var smartStopped by remember { mutableStateOf(host.smartStoppedAfterCrashes()) }
    // Owner 2026-12-25: a feature whose model is not on this phone asks once, with its size, before it turns on.
    var downloadAsk by remember { mutableStateOf<Pair<List<com.cairnlabs.core.smart.SmartFeature>, () -> Unit>?>(null) }
    fun withModel(feature: com.cairnlabs.core.smart.SmartFeature, on: Boolean, turn: () -> Unit) {
        if (!on) host.cancelModelDownload(feature)
        if (!on || host.modelDownload(feature).ready) turn() else downloadAsk = listOf(feature) to turn
    }
    downloadAsk?.let { (features, turn) ->
        com.cairnlabs.core.ui.ModelDownloadDialog(features, onConfirm = { downloadAsk = null; turn() }, onDismiss = { downloadAsk = null })
    }
    /** [feature] off in the open vault as its own switch would (what it found is kept, §27.3), then [then], also when that failed. */
    fun turnOff(feature: com.cairnlabs.core.smart.SmartFeature, then: () -> Unit = {}) {
        val v = reminderVault ?: return then()
        val after = {
            smartChanged.value++
            then()
        }
        when (feature) {
            com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH -> if (photoSearch == true) host.setPhotoSearch(v, false) { ok -> if (ok) photoSearch = false else photoSearchError = true; after() } else after()
            com.cairnlabs.core.smart.SmartFeature.FACES -> if (faces == true) host.setFaces(v, false) { ok -> if (ok) faces = false else facesError = true; after() } else after()
            com.cairnlabs.core.smart.SmartFeature.TEXT_READING -> if (textReading == true) host.setTextReading(v, false) { ok -> if (ok) textReading = false else textReadingError = true; after() } else after()
            com.cairnlabs.core.smart.SmartFeature.SPEECH -> if (speech == true) host.setSpeech(v, false) { ok -> if (ok) speech = false else speechError = true; after() } else after()
        }
    }
    val listsChanged = com.cairnlabs.core.ui.LocalTimerActions.current
    // Smart features' saved results, counted when the page opens and again after a switch, a delete or the end of reading.
    var smartSaved by remember(reminderVault) { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var smartDeleted by remember { mutableStateOf(0) }
    var smartDeleteError by remember { mutableStateOf(false) }
    val smartShowing = group == com.cairnlabs.core.ui.VaultGroup.SMART
    if (smartShowing) SmartSeen(host)
    val freeBytes = remember(smartShowing, host.modelBytesOnPhone) { if (smartShowing) host.freeBytes else null }
    LaunchedEffect(reminderVault, smartShowing, textReading, colours, photoSearch, speech, faces, host.smartReading, smartDeleted) {
        val v = reminderVault?.takeIf { smartShowing && !it.isLocked } ?: return@LaunchedEffect
        host.smartSaved(v) { smartSaved = it }
    }
    DisposableEffect(host) {
        host.protectionInfo { protection = it }
        onDispose { }
    }
    // Back is the gallery's now (P21.3, [homeBack]): a group page goes to the tab, the tab to Photos. It never
    // closes the app from here (FEEDBACK, 2026-11-17).
    // The row shows the current state once on entry.
    LaunchedEffect(autoBackup) { autoBackup?.refresh() }
    // The dot on Encrypted backup says what is true now: the owner may have deleted or restored one of them since the last sync.
    LaunchedEffect(reminderVault, group) { reminderVault?.takeIf { group == null && !it.isLocked && com.cairnlabs.core.ui.deletesWait(host.driveSyncView) }?.let { host.countHeldDeletes(it) {} } }
    // P15.1: read from the index each time the page is drawn; the decoy pages change it, then return here.
    // P21.11: the duress row says pattern or PIN as the unlock screen is.
    val unlockKind = remember(reminderVault) { host.unlockKind() }
    val coercion = reminderVault?.let { com.cairnlabs.core.protection.ProtectionModel.of(it.manifest, decoyMayBeLost, unlockKind) }
    // P15.4: the launcher look now, from the phone; read when the page opens (the page that changes it returns here afresh).
    val disguiseNow = remember { host.disguiseControl?.let { it.current().let { now -> now to it.label(now) } } }
    // P17.2: "Camera while locked", read from the phone when the page opens; a change reads it back.
    var lockedCameraOn by remember { mutableStateOf(host.cameraWhileLocked?.isOn()) }
    // P20.1: read with it, and again after any change.
    var canPinCamera by remember { mutableStateOf(host.cameraWhileLocked?.canPinToHome() == true) }
    // The new look's menu says how much room the vault takes, the number on the Storage page; read each time the list comes up.
    val inMenu = com.cairnlabs.core.ui.ember.emberUi() && (listOnly || group == null || com.cairnlabs.core.ui.ember.emberPanes().side)
    val storageModel = remember(reminderVault, inMenu) { reminderVault?.takeIf { inMenu && !it.isLocked }?.let(host::newStorage) }
    DisposableEffect(storageModel) {
        storageModel?.load()
        onDispose { storageModel?.dispose() }
    }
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
        onLeaveGroup = onLeaveGroup,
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
                    it.rowDetail(host.nowMillis())
                },
                wordsSaved = area.wordsSaved,
                backedUp = lastBackupAt > 0L,
                driveLeft = autoBackup?.takeIf { it.state.drive != null }?.driveCount?.left ?: 0,
                ring = autoBackup?.let { ringOf(host, area, it) },
                deletesWait = autoBackup?.closed == false && com.cairnlabs.core.ui.deletesWait(host.driveSyncView),
                onAnswer = autoBackup?.let { it::answer },
            )
        },
        smartValue = if (inMenu) com.cairnlabs.core.ui.smartMenuValue(smartFeatures(host), smartStopped, host.smartReading) else null,
        storageValue = storageModel?.report?.let { com.cairnlabs.core.ui.fileSize(it.onDisk) }?.also { places?.storageLine = it } ?: places?.storageLine,
        onBackup = if (host.hasFilePicker) onBackup else null,
        onStorage = onStorage,
        autoBackupDetail = autoBackup?.takeIf { it.visible }?.let {
            it.rowDetail(host.nowMillis())
        },
        onAutoBackup = onAutoBackup,
        lastBackupLine = com.cairnlabs.core.backup.BackupReminder.lastBackupText(lastBackupAt, host.nowMillis()),
        reminderDays = reminderDays,
        memories = memories,
        onMemories = { on ->
            memoriesError = false
            reminderVault?.let { v ->
                host.setMemories(v, on) { ok ->
                    if (ok) {
                        memories = on
                        listsChanged?.onChanged?.invoke()
                    } else {
                        memoriesError = true
                    }
                }
            }
        },
        memoriesError = memoriesError,
        onDismissMemoriesError = { memoriesError = false },
        textReading = textReading,
        onTextReading = { on ->
            withModel(com.cairnlabs.core.smart.SmartFeature.TEXT_READING, on) {
                textReadingError = false
                reminderVault?.let { v ->
                    host.setTextReading(v, on) { ok ->
                        if (ok) textReading = on else textReadingError = true
                        if (ok && on) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.TEXT_READING)
                    }
                }
            }
        },
        textProgress = host.textReadingProgress,
        textReadingError = textReadingError,
        onDismissTextReadingError = { textReadingError = false },
        colours = colours,
        onColours = { on ->
            coloursError = false
            reminderVault?.let { v ->
                host.setColours(v, on) { ok -> if (ok) colours = on else coloursError = true }
            }
        },
        coloursProgress = host.coloursProgress,
        coloursError = coloursError,
        onDismissColoursError = { coloursError = false },
        photoSearch = photoSearch,
        onPhotoSearch = { on ->
            withModel(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH, on) {
                photoSearchError = false
                reminderVault?.let { v ->
                    host.setPhotoSearch(v, on) { ok ->
                        if (ok) photoSearch = on else photoSearchError = true
                        if (ok && on) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)
                    }
                }
            }
        },
        photoProgress = host.photoSearchProgress,
        photoSearchError = photoSearchError,
        onDismissPhotoSearchError = { photoSearchError = false },
        onCategories = if (reminderVault != null && host.photoSearchAvailable) onCategories else null,
        speech = speech,
        onSpeech = { on ->
            withModel(com.cairnlabs.core.smart.SmartFeature.SPEECH, on) {
                speechError = false
                reminderVault?.let { v ->
                    host.setSpeech(v, on) { ok ->
                        if (ok) speech = on else speechError = true
                        if (ok && on) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.SPEECH)
                    }
                }
            }
        },
        speechProgress = host.speechProgress,
        speechError = speechError,
        onDismissSpeechError = { speechError = false },
        faces = faces,
        onFaces = { on ->
            withModel(com.cairnlabs.core.smart.SmartFeature.FACES, on) {
                facesError = false
                reminderVault?.let { v ->
                    host.setFaces(v, on) { ok ->
                        if (ok) faces = on else facesError = true
                        if (ok && on) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.FACES)
                    }
                }
            }
        },
        facesProgress = host.facesProgress,
        facesError = facesError,
        onDismissFacesError = { facesError = false },
        onPeople = if (reminderVault != null && host.facesAvailable) onPeople else null,
        modelDownloads = com.cairnlabs.core.smart.SmartFeature.entries.associateWith(host::modelDownload),
        onDownloadModels = { features -> features.forEach(host::downloadModels) },
        modelBytes = host.modelBytesOnPhone,
        onRemoveModels = reminderVault?.let { v ->
            {
                // Each feature that uses a model turns off, then the files go.
                com.cairnlabs.core.smart.SmartFeature.entries.forEach(host::cancelModelDownload)
                com.cairnlabs.core.smart.SmartFeature.entries.forEach { turnOff(it) }
                host.removeModels {}
            }
        },
        onRemoveModel = { feature ->
            host.cancelModelDownload(feature)
            turnOff(feature) { host.removeModel(feature) {} }
        },
        onStopDownload = { feature ->
            host.cancelModelDownload(feature)
            turnOff(feature)
        },
        smartPlaces = smartPlaces,
        smartPlacesError = smartPlacesError,
        onDismissSmartPlacesError = { smartPlacesError = false },
        onSmartPlace = { place, shown ->
            smartPlacesError = false
            reminderVault?.let { v ->
                host.setSmartPlace(v, place, shown) { ok ->
                    if (ok) {
                        smartPlaces = smartPlaces?.let { if (shown) it + place else it - place }
                        listsChanged?.onChanged?.invoke()
                    } else {
                        smartPlacesError = true
                    }
                }
            }
        },
        freeBytes = freeBytes,
        smartPause = host.smartPause,
        smartReading = host.smartReading,
        smartSaved = smartSaved,
        onDeleteSmart = { kind ->
            smartDeleteError = false
            reminderVault?.let { v ->
                host.deleteSmartResults(v, kind) { ok ->
                    if (!ok) {
                        smartDeleteError = true
                    } else {
                        fun off(feature: com.cairnlabs.core.smart.SmartFeature) = host.cancelModelDownload(feature)
                        when (kind) {
                            com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT -> { textReading = false; off(com.cairnlabs.core.smart.SmartFeature.TEXT_READING) }
                            com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> { photoSearch = false; off(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH) }
                            com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colours = false
                            com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> { speech = false; off(com.cairnlabs.core.smart.SmartFeature.SPEECH) }
                            com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> { faces = false; off(com.cairnlabs.core.smart.SmartFeature.FACES); onPeopleForgotten() }
                        }
                        smartDeleted++
                    }
                }
            }
        },
        smartDeleteError = smartDeleteError,
        onDismissSmartDeleteError = { smartDeleteError = false },
        onKeepScreenOn = host::setReadNow,
        peopleCount = peopleCount,
        categoryCount = reminderVault?.takeIf { !it.isLocked }?.smartCategories?.size,
        smartStopped = smartStopped,
        onSmartRestart = {
            host.restartSmartFeatures()
            smartStopped = false
            reminderVault?.let(host::startSmartIndex)
        },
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
        tabScrollState = places?.vaultTab,
        listOnly = listOnly,
        openRow = openRow,
        onDownloads = onDownloads,
        downloads = downloads,
        onDownloadsBack = onDownloadsBack,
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
    if (flow == null) {
        LaunchedEffect(vault) { onDone() }
        return
    }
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
        // Inside the lock itself: a page that is off the screen is not left until the app comes back, and it has the words.
        val remove = host.addLockListener(flow::dispose)
        onDispose {
            remove()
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
        // Inside the lock itself: a page that is off the screen is not left until the app comes back, and it has the words.
        val remove = host.addLockListener(flow::dispose)
        onDispose {
            remove()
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
    /** The second: null where nothing was chosen at [com.cairnlabs.core.backup.RestoreStep.CHOOSE_WHAT]; else whether files are to come. */
    onRestored: (com.cairnlabs.core.engine.upgrade.RestoreResultV2, Boolean?) -> Unit,
    onCancel: () -> Unit,
    onAlreadyExists: () -> Unit,
) {
    val chose = remember(host) { arrayOfNulls<Boolean>(1) }
    val flow = remember(host) { host.newRestoreFlow({ onRestored(it, chose[0]) }, onAlreadyExists) }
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
    com.cairnlabs.core.ui.RestoreScreen(flow, host.background, onCancel, modifier, now = host::nowMillis, onChose = { chose[0] = it })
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


/** How long Smart search waits after the last key before it encodes the words. */
private const val SMART_SEARCH_PAUSE_MS = 350L

/** A smart feature that reads photos is on in [vault]'s area. */
internal fun anySmartOn(host: AppHost, vault: UnlockedVaultV2): Boolean =
    vault.photoSearchOn || vault.coloursOn || (host.textReadingAvailable && vault.textReadingOn) || (host.speechAvailable && vault.speechOn) ||
        (host.facesAvailable && vault.facesOn)

/**
 * Turns on every smart feature this build has (the introduction's "Turn on Smart features", after its question with the
 * total size); each model that is not here downloads once its switch is kept.
 */
internal fun turnOnSmart(host: AppHost, vault: UnlockedVaultV2) {
    if (host.photoSearchAvailable) host.setPhotoSearch(vault, true) { ok -> if (ok) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH) }
    if (host.textReadingAvailable) host.setTextReading(vault, true) { ok -> if (ok) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.TEXT_READING) }
    if (host.coloursAvailable) host.setColours(vault, true) {}
    if (host.speechAvailable) host.setSpeech(vault, true) { ok -> if (ok) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.SPEECH) }
    if (host.facesAvailable) host.setFaces(vault, true) { ok -> if (ok) host.downloadModels(com.cairnlabs.core.smart.SmartFeature.FACES) }
}

/** What the Backup page's ring says for [area] now; the menu's card and the settings button's dot go by it too (P36.8). */
private fun ringOf(host: AppHost, area: UnlockedVaultV2, backup: com.cairnlabs.core.backup.auto.AutoBackupModel): com.cairnlabs.core.ui.BackupRing {
    val now = host.nowMillis()
    return com.cairnlabs.core.ui.backupRing(
        com.cairnlabs.core.ui.backupPageView(backup, now, area.wordsSaved, changes = com.cairnlabs.core.ui.backupChanges(area, now), sync = host.driveSyncView),
    )
}

/**
 * Something needs the owner, so the settings button has its dot: a backup that is on and only they can put right, or a Smart
 * search download that stopped. Never for a backup in a decoy, nor for one that is off, in any vault (Owner 2026-12-27).
 */
private fun settingsWait(host: AppHost, vault: UnlockedVaultV2, backup: com.cairnlabs.core.backup.auto.AutoBackupModel?): Boolean {
    if (vault.isLocked) return false
    if (com.cairnlabs.core.ui.smartDownloadStopped(smartFeatures(host))) return true
    return backup != null && !backup.closed && (com.cairnlabs.core.ui.deletesWait(host.driveSyncView) || com.cairnlabs.core.ui.backupNeedsOwner(ringOf(host, vault, backup)))
}

/** The features [turnOnSmart] would turn on whose model is not on this phone yet: the introduction asks for their size. */
internal fun smartDownloadsNeeded(host: AppHost): List<com.cairnlabs.core.smart.SmartFeature> = listOfNotNull(
    com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH.takeIf { host.photoSearchAvailable },
    com.cairnlabs.core.smart.SmartFeature.FACES.takeIf { host.facesAvailable },
    com.cairnlabs.core.smart.SmartFeature.TEXT_READING.takeIf { host.textReadingAvailable },
    com.cairnlabs.core.smart.SmartFeature.SPEECH.takeIf { host.speechAvailable },
).filter { !host.modelDownload(it).ready }

/** Each feature that is on and how far it is, in the order they read: for the search hint. */
internal fun smartFeatures(host: AppHost): List<com.cairnlabs.core.ui.FeatureProgress> {
    val v = host.openVault() ?: return emptyList()
    return buildList {
        if (host.coloursAvailable && v.coloursOn) add(com.cairnlabs.core.ui.FeatureProgress(com.cairnlabs.core.ui.COLOURS_TITLE, host.coloursProgress))
        if (host.photoSearchAvailable && v.photoSearchOn) add(com.cairnlabs.core.ui.FeatureProgress(com.cairnlabs.core.ui.PHOTO_SEARCH_TITLE, host.photoSearchProgress, download = host.modelDownload(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)))
        if (host.facesAvailable && v.facesOn) add(com.cairnlabs.core.ui.FeatureProgress(com.cairnlabs.core.ui.FACES_TITLE, host.facesProgress, download = host.modelDownload(com.cairnlabs.core.smart.SmartFeature.FACES)))
        if (host.textReadingAvailable && v.textReadingOn) add(com.cairnlabs.core.ui.FeatureProgress(com.cairnlabs.core.ui.TEXT_READING_TITLE, host.textReadingProgress, download = host.modelDownload(com.cairnlabs.core.smart.SmartFeature.TEXT_READING)))
        if (host.speechAvailable && v.speechOn) add(com.cairnlabs.core.ui.FeatureProgress(com.cairnlabs.core.ui.SPEECH_TITLE, host.speechProgress, download = host.modelDownload(com.cairnlabs.core.smart.SmartFeature.SPEECH)))
    }
}

/** What a search on Photos can look in here besides names and notes: each feature that is on, with its photos still to read. */
internal fun searchFeatures(host: AppHost): Map<com.cairnlabs.core.find.SearchKind, Int> {
    val v = host.openVault() ?: return emptyMap()
    return buildMap {
        if (host.textReadingAvailable && v.textReadingOn) put(com.cairnlabs.core.find.SearchKind.TEXT, host.textReadingProgress?.left ?: 0)
        if (host.photoSearchAvailable && v.photoSearchOn) put(com.cairnlabs.core.find.SearchKind.THINGS, host.photoSearchProgress?.left ?: 0)
        if (host.facesAvailable && v.facesOn) put(com.cairnlabs.core.find.SearchKind.PEOPLE, host.facesProgress?.left ?: 0)
        if (host.coloursAvailable && v.coloursOn) put(com.cairnlabs.core.find.SearchKind.COLOURS, host.coloursProgress?.left ?: 0)
    }
}

/** Smart search's introduction or its page is open: Get started's step is done, from wherever it was opened. */
@Composable
private fun SmartSeen(host: AppHost) {
    LaunchedEffect(Unit) { host.guide?.tick(com.cairnlabs.core.guide.GuideTask.SMART) }
}

/** What every tab's search field says and offers for the open vault. */
@Composable
internal fun smartSearchUi(host: AppHost, onOpen: () -> Unit): com.cairnlabs.core.ui.SmartSearchUi? {
    val v = host.openVault() ?: return null
    val features = smartFeatures(host)
    return com.cairnlabs.core.ui.SmartSearchUi(
        on = anySmartOn(host, v),
        // The hint counts photos; recordings being turned into text are not among them.
        status = com.cairnlabs.core.ui.SmartText.ready(features.mapNotNull { it.progress }.filter { it.kind != com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS }),
        onOpen = onOpen,
    )
}

/** People and Categories as folders of Photos' Albums row, over the open vault. */
private fun smartFolders(host: AppHost, onPeople: () -> Unit, onCategories: () -> Unit): com.cairnlabs.core.ui.SmartFolders? {
    val vault = host.openVault() ?: return null
    return com.cairnlabs.core.ui.SmartFolders({ face, loaded -> host.faceCrop(vault, face, loaded) }, onPeople, onCategories)
}

/** The Categories album over the open vault: its list, worked out from photo search's saved results, and its changes. */
@Composable
private fun CategoriesHost(
    host: AppHost,
    onOpen: (String, Set<com.cairnlabs.core.format.ObjectId>) -> Unit,
    onTurnOnPhotoSearch: () -> Unit,
    onBack: () -> Unit,
    /** Faces (2026-12-25): the People row above the categories; null when this build has no face models. */
    onPeople: (() -> Unit)? = null,
) {
    val vault = host.openVault() ?: return
    var list by remember(vault) { mutableStateOf(vault.smartCategories) }
    var found by remember(vault) { mutableStateOf<Map<String, List<com.cairnlabs.core.format.ObjectId>>?>(null) }
    val on = vault.photoSearchOn
    // Worked out again every 50 photos read and once reading ends, not at every photo (the vectors reload at each commit).
    val progress = host.photoSearchProgress
    val step = progress?.let { if (it.done >= it.total) -1 else it.done / 50 }
    LaunchedEffect(list, on, step) {
        if (!on) return@LaunchedEffect
        host.categorize(vault, list) { out -> found = out?.associate { (c, ids) -> c.name to ids } }
    }
    var notSaved by remember { mutableStateOf(false) }
    // The last removal or reset, for its Undo; any other change ends it.
    var change by remember(vault) { mutableStateOf<com.cairnlabs.core.ui.CategoryChange?>(null) }
    val save: (List<com.cairnlabs.core.format.v2.SmartCategory>, String?) -> Unit = { next, words ->
        val before = list
        list = next
        change = words?.let { com.cairnlabs.core.ui.CategoryChange(it, before) }
        host.setSmartCategories(vault, next) { ok -> if (!ok) { list = before; notSaved = true; change = null } }
    }
    // The covers of the new look, each category's its own while it has another photo.
    val covers = if (com.cairnlabs.core.ui.ember.emberUi()) remember(vault) { host.newThumbnails(vault) } else null
    if (covers != null) DisposableEffect(covers) { onDispose { covers.dispose() } }
    val coverOf = remember(vault, list, found) {
        val live = if (covers == null || vault.isLocked) emptyMap() else vault.items.associateBy { it.id }
        com.cairnlabs.core.gallery.differentCovers(list.map { c -> found?.get(c.name).orEmpty().mapNotNull(live::get) }, list.map { c -> c.thumb?.let(live::get) })
    }

    val videos = remember(vault, found) { videoIds(vault) }
    com.cairnlabs.core.ui.CategoriesPage(
        host = host,
        photoSearchOn = on,
        tiles = list.mapIndexed { i, c ->
            val ids = found?.get(c.name)
            com.cairnlabs.core.ui.CategoryTile(c, ids?.size, coverOf[i], videos = ids.orEmpty().any { it in videos })
        },
        suggestions = com.cairnlabs.core.format.v2.SmartCategories.SUGGESTIONS.filter { s -> list.none { it.name.equals(s.name, ignoreCase = true) } },
        full = list.size >= com.cairnlabs.core.format.v2.SmartCategories.MAX,
        onOpen = { t -> found?.get(t.category.name)?.let { onOpen(t.category.name, it.toSet()) } },
        onAdd = { c -> if (c.name.isNotBlank() && list.none { it.name.equals(c.name, ignoreCase = true) }) save(list + c, null) },
        onRemove = { c -> save(list.filterNot { it.name == c.name }, com.cairnlabs.core.ui.SmartText.removed(c.name)) },
        onReset = { save(com.cairnlabs.core.format.v2.SmartCategories.DEFAULTS, com.cairnlabs.core.ui.SmartText.WAS_RESET) },
        onTurnOnPhotoSearch = onTurnOnPhotoSearch,
        onBack = onBack,
        notSaved = notSaved,
        onDismissNotSaved = { notSaved = false },
        onPeople = onPeople,
        covers = covers,
        change = change,
        onUndo = { change?.let { save(it.before, null) } },
        onChangeSeen = { change = null },
    )
}

/** For the counts on People and Categories, which say "items" where a video is among them. */
private fun videoIds(vault: UnlockedVaultV2): Set<com.cairnlabs.core.format.ObjectId> =
    if (vault.isLocked) emptySet()
    else vault.items.filter { it.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO }.mapTo(HashSet()) { it.id }

/**
 * The People page over the open vault (faces, 2026-12-25): the people worked out from the saved faces, grouped again
 * when the page opens and once reading ends, never while reading goes on (review fix 2026-12-25: grouping would slow
 * reading down), and the names and hides the owner makes, shown on the last groups.
 */
@Composable
private fun PeopleHost(
    host: AppHost,
    onOpen: (com.cairnlabs.core.smart.face.PersonShown) -> Unit,
    onTurnOn: () -> Unit,
    onBack: () -> Unit,
    /** How many people are shown, for Smart features' card. */
    onCounted: (Int) -> Unit = {},
) {
    val vault = host.openVault() ?: return
    val on = vault.facesOn
    var shown by remember(vault) { mutableStateOf<List<com.cairnlabs.core.smart.face.PersonShown>?>(null) }
    var changes by remember(vault) { mutableStateOf(0) }
    val names = remember(vault) {
        com.cairnlabs.core.gallery.PeoplePageNames(
            rename = { p, name, onDone -> host.renamePerson(vault, p, name, onDone) },
            agree = { ask, onDone -> host.agreeToJoin(vault, ask, onDone) },
            takeBack = { undo, onDone -> host.undoCorrection(vault, undo, onDone) },
            peopleKept = { vault.smartPeople.size },
            changed = { changes++ },
        )
    }
    val progress = host.facesProgress
    val reading = progress?.let { it.running && it.done < it.total } == true
    val opened = remember(vault) { booleanArrayOf(false) }
    LaunchedEffect(on, reading, changes) {
        if (!on) return@LaunchedEffect
        // Grouped again when the page opens and when reading ends; a name or a hide meanwhile uses the last groups.
        val fresh = !opened[0] || !reading
        opened[0] = true
        host.people(vault, fresh = fresh) { out ->
            shown = out ?: emptyList()
            out?.let { onCounted(it.count { p -> !p.hidden }) }
        }
    }
    val videos = remember(vault, shown) { videoIds(vault) }
    com.cairnlabs.core.ui.PeoplePage(
        videos = videos,
        host = host,
        on = on,
        people = shown,
        reading = reading,
        crop = { face, loaded -> host.faceCrop(vault, face, loaded) },
        onOpen = onOpen,
        onName = names::name,
        onHide = { p, hidden ->
            names.end()
            host.hidePerson(vault, p, hidden) { ok -> if (ok) changes++ else names.problem = com.cairnlabs.core.ui.PeopleText.notSaved(vault.smartPeople.size) }
        },
        onTurnOn = onTurnOn,
        onBack = onBack,
        notSaved = names.problem,
        onDismissNotSaved = { names.problem = null },
        named = names.notice,
        onUndo = names::undo,
        onNamedSeen = names::end,
    )
    names.asking?.let { com.cairnlabs.core.ui.HiddenJoinDialog(it.question, names::agree, names::cancel) }
}

/** A category or a person that its page asked Photos to open: Back from it goes [back]; [shown] once it is open. */
internal class AlbumToOpen(
    val album: com.cairnlabs.core.gallery.OpenAlbum.Smart,
    val back: () -> Unit,
    val shown: () -> Unit,
)
