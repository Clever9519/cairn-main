package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberTabPage
import com.cairnlabs.core.ui.ember.EmberMove
import com.cairnlabs.core.ui.ember.EmberPlace
import com.cairnlabs.core.ui.ember.EmberStage
import com.cairnlabs.core.ui.ember.emberChildMove
import com.cairnlabs.core.ui.ember.emberList
import com.cairnlabs.core.ui.ember.EmberAdaptive
import androidx.compose.runtime.CompositionLocalProvider
import com.cairnlabs.core.ui.ember.LocalEmberBarButton
import com.cairnlabs.core.ui.ember.LocalNarrowList
import com.cairnlabs.core.ui.ember.emberPanes
import com.cairnlabs.core.ui.ember.emberReadable
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.pro.ProFeature
import com.cairnlabs.core.protection.CameraWhileLocked
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.protection.FingerprintDecoyNote
import com.cairnlabs.core.protection.LockdownModel
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberAppearanceSection
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.LocalAppearance
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.riseIn
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.unlock.ChangeError
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.ChangeStep
import com.cairnlabs.core.unlock.Fingerprint
import com.cairnlabs.core.unlock.FingerprintSetup
import com.cairnlabs.core.unlock.UnlockKind
import kotlinx.coroutines.delay

/**
 * The Vault tab's groups (P21.3, plan D3), in the order the tab lists them. Each opens its own page of rows,
 * except [STORAGE], which opens the Storage page itself.
 */
enum class VaultGroup(val title: String, val intro: String) {
    BACKUP("Backup and recovery", "If this phone is lost or replaced, a backup and your 12 recovery words bring everything back."),
    LOCK("Unlock and lock", "How the vault opens, and when it locks by itself."),
    PRIVACY("Disguise and decoy", "Extra protection for when someone might make you open the app."),
    CAMERA("Camera", "The vault camera saves straight into the vault. Nothing goes to the phone's gallery."),
    /** What the app works out about the open area's photos (VAULT_FORMAT §27); the switches are the area's own. */
    SMART("Smart search", ""),
    /** P36.8, Ember only: Light, Dark or System and Reduce motion. The phone's, not the vault's. */
    APPEARANCE("Appearance", ""),
    STORAGE("Storage", "How much room things take, and duplicates to clear."),
    ABOUT("About security", "What protects your things, read from this phone."),
    /** P36.1: last on the tab. It reads nothing from the vault. */
    HELP("Help and privacy", "Reach us, and what happens to your data."),
}

/** The groups the Vault tab lists: every area alike, from the host's abilities and the open area's index (rule 5). */
internal fun vaultGroups(backup: Boolean, storage: Boolean, privacy: Boolean, appearance: Boolean = false): List<VaultGroup> =
    VaultGroup.entries.filter {
        when (it) {
            VaultGroup.APPEARANCE -> appearance
            VaultGroup.BACKUP -> backup
            VaultGroup.STORAGE -> storage
            VaultGroup.PRIVACY -> privacy
            else -> true
        }
    }

/**
 * The Vault tab's backup header (P21.3), read from the open area alone (plan rule 5): its own item count, its
 * own last backup, its own automatic backup and whether its own words are saved. A decoy gets its own.
 */
@androidx.compose.runtime.Immutable
internal data class VaultHeader(
    val items: Int,
    /** "Last backup 12 days ago" or "Never backed up" ([BackupReminder.lastBackupText]). */
    val lastBackup: String,
    /** The automatic backup's line while it is on; null: off or not here. */
    val autoBackup: String?,
    val wordsSaved: Boolean,
    /** A backup of this area has finished at least once (P26.8 review): only then does the card say "backed up". */
    val backedUp: Boolean = false,
    /** P36.18: items that are not on Google Drive yet; nothing says that everything is backed up while there are any. */
    val driveLeft: Int = 0,
    /** P36.8, Ember: what the Backup page's ring says for this area now ([backupRing]); null: no automatic backup here. */
    val ring: BackupRing? = null,
    /** Deletes from another phone wait for the owner ([deletesWait]): the dot on the Encrypted backup row. */
    val deletesWait: Boolean = false,
    /** "Answer", while the ring says that the backup is paused. */
    val onAnswer: (() -> Unit)? = null,
)

/** P36.8: the Vault tab's two groups of rows under Ember. */
internal const val PROTECTION_LABEL = "Protection"
internal const val APP_LABEL = "App"

private val PROTECTION_GROUPS = setOf(VaultGroup.BACKUP, VaultGroup.LOCK, VaultGroup.PRIVACY)

/** Ember's labelled groups of rows, in the tab's order; "Help and privacy" stays last. */
internal fun vaultSections(groups: List<VaultGroup>): List<Pair<String, List<VaultGroup>>> {
    val (protection, app) = groups.partition { it in PROTECTION_GROUPS }
    return listOf(PROTECTION_LABEL to protection, APP_LABEL to app).filter { it.second.isNotEmpty() }
}

/** The left menu's name for a group: its page keeps its own title (Owner 2026-12-27). */
internal fun menuTitle(group: VaultGroup): String = when (group) {
    VaultGroup.BACKUP -> "Encrypted backup"
    else -> group.title
}

/** Smart search's line in the menu, by the worst first: a download that stopped, or the features stopped after two crashes ([stopped]). */
internal fun smartMenuValue(on: List<FeatureProgress>, stopped: Boolean, reading: Boolean): Pair<String, Tone> {
    val left = on.maxOfOrNull { it.progress?.left ?: 0 } ?: 0
    return when {
        stopped -> "Stopped" to Tone.WARN
        on.isEmpty() -> "Off" to Tone.NEUTRAL
        smartDownloadStopped(on) -> {
            // Turned on by a backup or another phone, none of it is here yet; else it was cut short, or its last try failed.
            val begun = on.any { f -> f.download?.let { !it.ready && (it.doneBytes > 0L || it.state == com.cairnlabs.core.smart.ModelDownload.State.FAILED) } == true }
            (if (begun) "Download stopped" else "Not downloaded yet") to Tone.WARN
        }
        on.any { it.download?.busy == true } -> "Downloading" to Tone.NEUTRAL
        left > 0 && (reading || on.any { it.progress?.running == true }) -> "Reading, ${com.cairnlabs.core.backup.auto.grouped(left)} left" to Tone.NEUTRAL
        else -> "On" to Tone.NEUTRAL
    }
}

/** A feature that is on has no model here and nothing is fetching it: only the owner can start it again. */
internal fun smartDownloadStopped(on: List<FeatureProgress>): Boolean = on.any { f -> f.download?.let { !it.ready && !it.busy } == true }

/**
 * Ember's status card (P36.8). It says "Everything is encrypted and backed up" only when the Backup page's ring says
 * "Backed up" ([backupRing]), by the same rule; without the words saved it says what the Backup page says; anything
 * else that keeps the ring from being whole is said in the ring's words. The other states read as before.
 */
internal fun vaultStatus(header: VaultHeader, ring: BackupRing?): VaultStatus {
    val before = vaultStatus(header)
    fun told(line: String, tone: Tone = Tone.INFO) = VaultStatus(ring!!.title, line, null, StatusAction.NONE, tone, sealed = false)
    return when (ring?.kind) {
        // No automatic backup here: a finished one can't be shown, so never "backed up".
        null -> if (before.sealed) VaultStatus("Waiting for the first backup", header.autoBackup.orEmpty(), null, StatusAction.NONE, Tone.INFO, false) else before
        RingKind.NO_WORDS -> VaultStatus(ring.title, WORDS_OPEN_A_BACKUP, SAVE_RECOVERY_WORDS, StatusAction.SAVE_WORDS, Tone.WARN, sealed = false)
        RingKind.UNKNOWN -> told(ring.line)
        RingKind.OFF -> before.copy(sub = "Turn on encrypted backup.")
        RingKind.NEVER -> VaultStatus("Waiting for the first backup", header.autoBackup.orEmpty(), null, StatusAction.NONE, Tone.INFO, false)
        RingKind.PAUSED -> {
            val paused = ring.paused ?: Paused(folder = false)
            VaultStatus(
                ring.title, ring.menuLine ?: ring.line, RemovedPhoneWords.button(paused), StatusAction.ANSWER, Tone.WARN, sealed = false,
                note = RemovedPhoneWords.look(paused), buttonOn = paused.look != com.cairnlabs.core.backup.auto.AnswerLook.CHECKING,
            )
        }
        // The ring's line points at rows of the Backup page; here it is a short one, with a button to that page.
        RingKind.PROBLEM -> VaultStatus(
            ring.title, ring.menuLine ?: ring.line,
            OPEN_BACKUP.takeIf { ring.ownerFixes }, if (ring.ownerFixes) StatusAction.OPEN_BACKUP else StatusAction.NONE, Tone.WARN, sealed = false,
        )
        RingKind.DELETING, RingKind.RUNNING, RingKind.WAITING, RingKind.BEHIND -> told(ring.line)
        RingKind.SAFE -> VaultStatus("Everything is encrypted and backed up", header.lastBackup, null, StatusAction.NONE, Tone.OK, sealed = true)
    }
}

/** The card's cat: on guard (with its shield) only when sealed, careful when something is wrong, else hello. */
internal fun vaultCardPose(status: VaultStatus): CatPose = when {
    status.sealed -> CatPose.Mood(CatMood.ON_GUARD)
    status.tone == Tone.WARN -> CatPose.Mood(CatMood.CAREFUL)
    else -> CatPose.Mood(CatMood.HELLO)
}

internal const val VAULT_TAB_TITLE = "Vault"
internal const val VAULT_TAB_SUBTITLE = "Safety, storage and settings"
internal const val BACK_UP_NOW = "Back up now"

/** P29.3: the Back up now button while a run it started is starting, waiting or running. */
internal const val BACKING_UP = "Backing up…"

/** The status card's buttons (P26.4, audit C2). */
internal const val SET_UP_BACKUPS = "Set up backups"
internal const val SAVE_RECOVERY_WORDS = "Save recovery words"
internal const val WORDS_NOT_SAVED = "Recovery words not saved"
internal const val OPEN_BACKUP = "Open"
internal const val WORDS_OPEN_A_BACKUP = "Only your 12 recovery words open an encrypted backup."

/** The head of the new look's left menu. */
internal const val MENU_TITLE = "Cairn"
internal const val MENU_SUBTITLE = "Your private space"

/** The Camera row's state while Capture while locked is on (P32.16). */
internal const val WORKS_WITHOUT_UNLOCKING = "Works without unlocking"
internal const val SETTINGS_LABEL = "Settings"

/** What the status card's button does. */
internal enum class StatusAction { SAVE_WORDS, SET_UP_BACKUPS, OPEN_BACKUP, ANSWER, NONE }

/**
 * The Vault tab's one status card (P26.4, audit C2): its headline follows the **worst** state, with one action. The words
 * come before backups, because a backup waits for them. Read from the open area only (rule 5), so a decoy and a first
 * vault in the same state say the same.
 */
internal data class VaultStatus(
    val headline: String,
    val sub: String,
    val button: String?,
    val action: StatusAction,
    val tone: Tone,
    /** Only the all-good state draws the shield: it is the vault's sealed status and nothing else (H9). */
    val sealed: Boolean,
    /** What the last tap on the button came to, in amber above it. */
    val note: String? = null,
    val buttonOn: Boolean = true,
)

internal fun vaultStatus(header: VaultHeader): VaultStatus = when {
    !header.wordsSaved -> VaultStatus(
        "Not protected if you lose this phone",
        "Save your recovery words, then turn on backup.",
        SAVE_RECOVERY_WORDS, StatusAction.SAVE_WORDS, Tone.WARN, sealed = false,
    )
    header.autoBackup == null -> VaultStatus(
        "One step left",
        "Turn on automatic backup to Drive or a folder.",
        SET_UP_BACKUPS, StatusAction.SET_UP_BACKUPS, Tone.INFO, sealed = false,
    )
    // P26.8 review: switched on is not backed up. Until a backup has finished, the card says it is still to come.
    !header.backedUp -> VaultStatus(
        "Waiting for the first backup",
        header.autoBackup.orEmpty(),
        null, StatusAction.NONE, Tone.INFO, sealed = false,
    )
    header.driveLeft > 0 -> VaultStatus(
        "Not everything is backed up yet",
        header.autoBackup.orEmpty(),
        null, StatusAction.NONE, Tone.INFO, sealed = false,
    )
    else -> VaultStatus(
        "Everything is sealed and backed up",
        header.lastBackup,
        null, StatusAction.NONE, Tone.OK, sealed = true,
    )
}


/** While an import runs, a page would end it (P8.8): the rows that open one wait, and say so. */
internal const val PAGES_HELD = "Pages here open once the import is done."

/** What the Vault tab draws, top to bottom, for the same inputs as [SettingsScreen] (P21.3). Every area alike (rule 5). */
internal fun vaultTabOutline(
    header: VaultHeader?,
    groups: List<VaultGroup>,
    backUpNow: Boolean,
    /** The "Cairn Pro" row (P11.3c) is shown: the host has a store. */
    pro: Boolean = false,
): List<String> = buildList {
    add(VAULT_TAB_TITLE)
    add(VAULT_TAB_SUBTITLE)
    if (header != null) {
        // P26.4 (C2): one status card by the worst state; its button only when there is a step to take.
        val status = vaultStatus(header)
        add(status.headline)
        add(status.sub)
        if (backUpNow) status.button?.let { add(it) }
    }
    // P26.3 (upsell A): the slim Pro row sits above the settings.
    if (pro) add(PRO_TITLE)
    add(SETTINGS_LABEL)
    groups.forEach { add(it.title) }
}

/**
 * The Vault tab (P21.3; Settings until then, P5.4 and P8.3): a backup header, then a row for each [VaultGroup].
 * With [group] set it is that group's page instead, with its rows. [fingerprint] and [autoWipe] are the rows
 * later parts added (P5.4b, P5.4c). Every area draws the same rows from these inputs (rule 5; [settingsOutline]).
 */
@Composable
internal fun SettingsScreen(
    settings: AppSettings,
    onChange: (AppSettings) -> Unit,
    protection: ProtectionInfo?,
    onChangeSecret: () -> Unit,
    modifier: Modifier = Modifier,
    /** The group page open over the tab; null: the tab itself. */
    group: VaultGroup? = null,
    onGroup: (VaultGroup?) -> Unit = {},
    /** The arrow on a group page: where Back goes too. */
    onLeaveGroup: () -> Unit = { onGroup(null) },
    onLock: () -> Unit = {},
    /** A long press on the Lock button: lockdown (P15.3). */
    onLockdown: () -> Unit = {},
    /** The bottom bar, drawn on the tab (not on a group page); it hides while scrolling down. */
    tabs: (@Composable (Modifier) -> Unit)? = null,
    /** The backup header, from the open area; null hides it. */
    header: VaultHeader? = null,
    /** An import is running: the rows that would open a page wait ([PAGES_HELD]). */
    pagesHeld: Boolean = false,
    fingerprint: @Composable () -> Unit = {},
    autoWipe: @Composable () -> Unit = {},
    /** Opens the backup page (P10.1); null where there is no file picker. */
    onBackup: (() -> Unit)? = null,
    /** Opens the storage page (P16.6). */
    onStorage: (() -> Unit)? = null,
    /** "Last backup 12 days ago" or "Never backed up", first in the backup row's text (P10.4). Null: the old text. */
    lastBackupLine: String? = null,
    /** The backup reminder in days, 0 = off (P10.4). */
    reminderDays: Long = 0,
    /** Saves a new reminder choice (P10.4). Null hides the row. */
    onReminderDays: ((Long) -> Unit)? = null,
    /** Memories in Photos, in the open area; null while no vault is open. */
    memories: Boolean? = null,
    onMemories: (Boolean) -> Unit = {},
    memoriesError: Boolean = false,
    onDismissMemoriesError: () -> Unit = {},
    /** Read text in photos and PDFs, in the open area; null while no vault is open or this build has no text models. */
    textReading: Boolean? = null,
    onTextReading: (Boolean) -> Unit = {},
    /** How far reading is ([com.cairnlabs.core.smart.SmartProgress]); null: nothing to show. */
    textProgress: com.cairnlabs.core.smart.SmartProgress? = null,
    textReadingError: Boolean = false,
    onDismissTextReadingError: () -> Unit = {},
    /** Find colours in photos, in the open area; null while no vault is open. */
    colours: Boolean? = null,
    onColours: (Boolean) -> Unit = {},
    coloursProgress: com.cairnlabs.core.smart.SmartProgress? = null,
    coloursError: Boolean = false,
    onDismissColoursError: () -> Unit = {},
    /** Search by what's in photos, in the open area; null while no vault is open or this build has no photo search model. */
    photoSearch: Boolean? = null,
    onPhotoSearch: (Boolean) -> Unit = {},
    photoProgress: com.cairnlabs.core.smart.SmartProgress? = null,
    photoSearchError: Boolean = false,
    onDismissPhotoSearchError: () -> Unit = {},
    /** Opens the Categories album; null while no vault is open. */
    onCategories: (() -> Unit)? = null,
    /** Turn speech into text, in the open area; null while no vault is open or this build has no speech model. */
    speech: Boolean? = null,
    onSpeech: (Boolean) -> Unit = {},
    speechProgress: com.cairnlabs.core.smart.SmartProgress? = null,
    speechError: Boolean = false,
    onDismissSpeechError: () -> Unit = {},
    /** Group photos by face, in the open area; null while no vault is open or this build has no face models. */
    faces: Boolean? = null,
    onFaces: (Boolean) -> Unit = {},
    facesProgress: com.cairnlabs.core.smart.SmartProgress? = null,
    facesError: Boolean = false,
    onDismissFacesError: () -> Unit = {},
    /** Opens the People page; null while no vault is open or this build has no face models. */
    onPeople: (() -> Unit)? = null,
    /** Where each feature's downloaded model is (Owner 2026-12-25); a feature not in the map needs none. */
    modelDownloads: Map<com.cairnlabs.core.smart.SmartFeature, com.cairnlabs.core.smart.ModelDownload> = emptyMap(),
    /** Download or Try again under a feature, or the notice's button: each shows the size, so a press is the owner's yes. */
    onDownloadModels: (List<com.cairnlabs.core.smart.SmartFeature>) -> Unit = {},
    /** Bytes of downloaded models on this phone; 0 hides the old look's "Downloads". */
    modelBytes: Long = 0L,
    /** After its own question: turns off the features that use models and deletes every model file. Null hides the row. */
    onRemoveModels: (() -> Unit)? = null,
    /** Remove for one download, after its own question: turns that feature off, keeps what it found, and deletes its files. */
    onRemoveModel: (com.cairnlabs.core.smart.SmartFeature) -> Unit = {},
    /** Stop on a download that is going on or waits: turns the feature off; what came stays for next time. */
    onStopDownload: (com.cairnlabs.core.smart.SmartFeature) -> Unit = {},
    /** "Where they show": the places that show People and Categories in the open area; null while no vault is open. */
    smartPlaces: Set<com.cairnlabs.core.format.v2.SmartPlace>? = null,
    smartPlacesError: Boolean = false,
    onDismissSmartPlacesError: () -> Unit = {},
    onSmartPlace: (com.cairnlabs.core.format.v2.SmartPlace, Boolean) -> Unit = { _, _ -> },
    /** Free space on this phone, for the downloads; null when not known. */
    freeBytes: Long? = null,
    /** The new look: opens the Downloads page, and, with [downloads], draws it in place of the settings. */
    onDownloads: (() -> Unit)? = null,
    downloads: Boolean = false,
    onDownloadsBack: () -> Unit = {},
    /** Why reading waits now ([com.cairnlabs.core.SmartPause]); null while it may run. */
    smartPause: com.cairnlabs.core.SmartPause? = null,
    /** Something is read now ([com.cairnlabs.core.AppHost.smartReading]). */
    smartReading: Boolean = false,
    /** Saved results per [com.cairnlabs.core.format.v2.SmartShard] kind, also of features that are off. */
    smartSaved: Map<Long, Int> = emptyMap(),
    /** "Delete the saved ..." for a shard kind, after its question. */
    onDeleteSmart: (Long) -> Unit = {},
    smartDeleteError: Boolean = false,
    onDismissSmartDeleteError: () -> Unit = {},
    /** The Smart features page's "Keep the screen on" hold ([com.cairnlabs.core.AppHost.setReadNow]). */
    onKeepScreenOn: (Boolean) -> Unit = {},
    /** The numbers on the People and Categories cards; null when not known. */
    peopleCount: Int? = null,
    categoryCount: Int? = null,
    /** Stop after two crashes: smart features are off until the owner turns them on again. */
    smartStopped: Boolean = false,
    onSmartRestart: () -> Unit = {},
    /** The last change of the reminder failed (P10.4). */
    reminderError: Boolean = false,
    onDismissReminderError: () -> Unit = {},
    /** The detail line of the Automatic backup row (P10.7g). Null hides the row. */
    autoBackupDetail: String? = null,
    onAutoBackup: () -> Unit = {},
    /** The privacy rows (P15.1), the same in every area. Null hides them (tests of older screens). */
    coercion: ProtectionModel? = null,
    /** A tap on "Decoy vault": set one up, open the decoy page, or find a lost one. */
    onDecoy: () -> Unit = {},
    /** A tap on "Duress PIN" (P15.2): set one up, or its page with Change and Remove. */
    onDuress: () -> Unit = {},
    /** The phone reports its boot count, so "Require pattern or PIN after restart" can be turned on (P15.3). */
    restartRuleAvailable: Boolean = true,
    /** The "App icon and name" row's detail line (P15.4), the install's choice; null hides the row (no launcher aliases here). */
    disguiseDetail: String? = null,
    onDisguise: () -> Unit = {},
    /** The "Unlock history" row's detail line (P17.5); its page has the switch and the list. Null hides the row. */
    unlockHistoryDetail: String? = null,
    onUnlockHistory: () -> Unit = {},
    /** "Camera while locked" (P17.2): on or off, the install's; null hides the row (no tile or shortcut here). */
    cameraWhileLocked: Boolean? = null,
    onCameraWhileLocked: (Boolean) -> Unit = {},
    /** P20.1: "Add Capture to home screen" (P23.3: and Scan) under Capture while locked; null hides them (off, or a launcher that cannot pin). */
    onPinLockedCamera: ((com.cairnlabs.core.protection.LockedShortcut) -> Unit)? = null,
    /** P27.7 (S16): "Add Capture to Quick Settings": the phone's own add-tile question. Null: the phone cannot be asked (before Android 13). */
    onAddCaptureTile: (() -> Unit)? = null,
    /** "Photo after wrong tries" (P17.4): the Camera permission is granted now (read when the sheet is shown). */
    cameraAllowed: () -> Boolean = { true },
    /** Asks for the Camera permission (P17.4), here and never on the unlock screen; [onAsked] runs on the main thread once the prompt has been answered, whatever the answer. */
    onAllowCamera: (onAsked: () -> Unit) -> Unit = { it() },
    /** "Recovery words" (P19.4): its detail line; null hides the row (a host that cannot show them). */
    recoveryWordsDetail: String? = null,
    onRecoveryWords: () -> Unit = {},
    /** Pro or the trial (Phase 11 §1.3): asked before a Pro feature is turned on or chosen. Turning off never asks. */
    proAllows: (ProFeature) -> Boolean = { true },
    /** The unlock screen's kind (P26.4, H5): the Unlock and lock rows fit it. The same in every area (SCREEN_MAP §15). Null: both. */
    unlockKind: UnlockKind? = null,
    /** The Vault tab's scroll, kept above this screen so Back from Storage finds it where it was (P26.4, M15). */
    tabScrollState: androidx.compose.foundation.ScrollState? = null,
    /** "Email us" (P36.1): false when there is no mail app. Null greys the row (tests of older screens). */
    onEmailUs: (() -> Boolean)? = null,
    /** The app's version, for "Help and privacy". */
    appVersion: String = "",
    /** P36.13: only the tab's list, beside a page that has the rest of the window ([openRow] is the row it came from). */
    listOnly: Boolean = false,
    openRow: VaultGroup? = null,
    /** The new look's menu: Smart search's line, and the room the vault takes ("412 MB"); null: no line. */
    smartValue: Pair<String, Tone>? = null,
    storageValue: String? = null,
) {
    if (downloads) {
        SmartDownloadsPage(
            offered = listOfNotNull(
                SmartRowKind.TEXT.takeIf { textReading != null },
                SmartRowKind.THINGS.takeIf { photoSearch != null },
                SmartRowKind.PEOPLE.takeIf { faces != null },
                SmartRowKind.SPEECH.takeIf { speech != null },
            ).toSet(),
            downloads = ownDownloads(
                modelDownloads,
                on = listOfNotNull(
                    com.cairnlabs.core.smart.SmartFeature.TEXT_READING.takeIf { textReading == true },
                    com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH.takeIf { photoSearch == true },
                    com.cairnlabs.core.smart.SmartFeature.FACES.takeIf { faces == true },
                    com.cairnlabs.core.smart.SmartFeature.SPEECH.takeIf { speech == true },
                ).toSet(),
            ),
            modelBytes = modelBytes,
            freeBytes = freeBytes,
            onDownload = { kind ->
                when (kind) {
                    SmartRowKind.TEXT -> onTextReading(true)
                    SmartRowKind.THINGS -> onPhotoSearch(true)
                    SmartRowKind.PEOPLE -> onFaces(true)
                    SmartRowKind.SPEECH -> onSpeech(true)
                    SmartRowKind.COLOURS -> Unit
                }
            },
            onRemove = onRemoveModel,
            onStop = onStopDownload,
            onRemoveAll = onRemoveModels,
            errors = listOfNotNull(
                TEXT_READING_NOT_CHANGED.takeIf { textReadingError },
                PHOTO_SEARCH_NOT_CHANGED.takeIf { photoSearchError },
                FACES_NOT_CHANGED.takeIf { facesError },
                SPEECH_NOT_CHANGED.takeIf { speechError },
            ),
            onDismissErrors = {
                onDismissTextReadingError()
                onDismissPhotoSearchError()
                onDismissFacesError()
                onDismissSpeechError()
            },
            onBack = onDownloadsBack,
        )
        return
    }
    var noMailApp by remember { mutableStateOf(false) }
    var needsPro by remember { mutableStateOf<ProFeature?>(null) }
    /** Runs [action] with Pro; without it, says the feature is part of Pro. */
    fun withPro(feature: ProFeature, action: () -> Unit) {
        if (proAllows(feature)) action() else needsPro = feature
    }
    needsPro?.let { ProSheet(ProReason.Feature(it)) { needsPro = null } }
    // The Pro row's Get Pro.
    var getPro by remember { mutableStateOf(false) }
    // P24.1: the About group's Offline Vault row opens its short sheet.
    var offlineVaultSheet by remember { mutableStateOf(false) }
    if (offlineVaultSheet) OfflineVaultSheet { offlineVaultSheet = false }
    if (getPro) ProSheet(ProReason.None) { getPro = false }
    // P11.3c: on every Pro row until Pro is bought; the rows are never hidden.
    val proTag = proTag()
    var choosingReminder by remember { mutableStateOf(false) }
    var changeInfo by remember { mutableStateOf(false) }
    // P32.11: restore lives on the welcome screen (P10.2); this only says how to get there and what it costs.
    var restoreInfo by remember { mutableStateOf(false) }
    if (restoreInfo) {
        InfoSheet(SettingsWords.RESTORE_TITLE, SettingsWords.RESTORE_INFO) { restoreInfo = false }
    }
    if (changeInfo) {
        InfoSheet(
            if (unlockKind == UnlockKind.PATTERN) "Change pattern" else "Change PIN",
            if (unlockKind == UnlockKind.PATTERN) SettingsWords.CHANGE_INFO_PATTERN else SettingsWords.CHANGE_INFO,
        ) { changeInfo = false }
    }
    var explainLockedCamera by remember { mutableStateOf(false) }
    var intruderSheet by remember { mutableStateOf(false) }
    // Re-read after the permission prompt answers.
    var cameraAllowedNow by remember { mutableStateOf(true) }
    // A row that opens a page waits while an import runs: the page would replace the screen that holds the import.
    fun page(open: (() -> Unit)?): (() -> Unit)? = open?.takeIf { !pagesHeld }
    if (intruderSheet) {
        IntruderPhotoSheet(
            after = settings.intruderPhotoAfter,
            onChoose = { n ->
                if (n != 0 && !proAllows(ProFeature.INTRUDER_PHOTO)) {
                    intruderSheet = false
                    needsPro = ProFeature.INTRUDER_PHOTO
                } else {
                    onChange(settings.copy(intruderPhotoAfter = n))
                    cameraAllowedNow = cameraAllowed()
                    // Turning it on with no Camera permission asks here, once; refused, the sheet says no photo is taken.
                    if (n != 0 && !cameraAllowedNow) onAllowCamera { cameraAllowedNow = cameraAllowed() }
                }
            },
            cameraAllowed = cameraAllowedNow,
            onAllowCamera = { onAllowCamera { cameraAllowedNow = cameraAllowed() } },
            onClose = { intruderSheet = false },
        )
    }
    if (explainLockedCamera) {
        CameraWhileLockedSheet(
            onTurnOn = {
                explainLockedCamera = false
                onCameraWhileLocked(true)
            },
            onNotNow = { explainLockedCamera = false },
        )
    }
    if (choosingReminder && onReminderDays != null) {
        ReminderSheet(reminderDays, onReminderDays, onDismiss = { choosingReminder = false })
    }
    val groups = vaultGroups(
        backup = onBackup != null, storage = onStorage != null, privacy = coercion != null,
        appearance = emberUi() && LocalAppearance.current != null,
    )
    // P25.1: the tab and each group page keep their own scroll and top bar. One shared pair opened a group page
    // mid-way down (where the tab had been scrolled to) with its title collapsed, and Back lost the tab's place.
    val tabBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val tabScroll = tabScrollState ?: rememberScrollState()
    val pageBar = key(group) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior() }
    val pageScroll = key(group) { rememberScrollState() }
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // P36.13: in a wide window the tab's list stays and a group opens beside it.
    val panes = emberPanes()
    val beside = panes.list.takeIf { !listOnly }
    // A row of the list opens its page in place of the group beside it, so Back from it does not find that group again.
    fun fromList(open: (() -> Unit)?): (() -> Unit)? =
        if (open == null || (beside == null && !listOnly)) open else ({ onGroup(null); open() })
    // The tab's own list for null, else a group's page.
    val shownGroup = group
    val pane: @Composable (VaultGroup?, Modifier) -> Unit = { group, modifier ->
        val onTab = group == null
        val appBar = if (onTab) tabBar else pageBar
        val scroll = if (onTab) tabScroll else pageScroll
        Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (beside == null) Modifier.emberTabPage() else Modifier)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                // The left menu's head is no bar: one that is never drawn would swallow every scroll of the rows.
                .then(if (onTab && emberUi()) Modifier else Modifier.nestedScroll(appBar.nestedScrollConnection))
                .glassSource(),
        ) {
            val lockButton: @Composable () -> Unit = {
                LockButton(onLock = onLock, onLockdown = onLockdown)
                // P25.3: the Lock button in the same place as on Photos and Files. P36.8, Ember: far right.
                if (!emberUi()) MoreSlot()
            }
            // P36.13: the title and Back stand over the rows, which are never wider than a line of text.
            Box(Modifier.emberReadable()) { if (onTab && emberUi()) EmberMenuHead(lockButton, onGetPro = { getPro = true }) else LargeFlexibleTopAppBar(
                title = { Text(group?.title ?: VAULT_TAB_TITLE) },
                subtitle = if (onTab) ({ Text(VAULT_TAB_SUBTITLE) }) else null,
                navigationIcon = { EmberBarButtons {
                    if (!onTab) VaultIconButton(onClick = onLeaveGroup) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") }
                }},
                actions = { EmberBarButtons {
                    if (onTab) lockButton()
                }},
                scrollBehavior = appBar,
                colors = if (emberUi()) {
                    // Ember: the title sits on the canvas; no fill when the list scrolls under it.
                    TopAppBarDefaults.topAppBarColors(containerColor = Ember.colors.bg, scrolledContainerColor = Ember.colors.bg)
                } else {
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    )
                },
            ) }
            Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = navBottom + (if (onTab && tabs != null) tabsHeight() else 0.dp) + 32.dp),
                ) {
                    if (pagesHeld && (onTab || beside == null)) NoticeCard(PAGES_HELD, tone = Tone.NEUTRAL, modifier = Modifier.padding(top = 8.dp))
                    when (group) {
                        null -> VaultTabBody(
                            header = header,
                            groups = groups,
                            settings = settings,
                            cameraWhileLocked = cameraWhileLocked,
                            unlockKind = unlockKind,
                            // P21.31: the backup page opens only where it exists.
                            onSetUpBackups = if (autoBackupDetail != null) fromList(page(onAutoBackup)) else null,
                            backupIsOnePage = autoBackupDetail != null,
                            openRow = openRow ?: shownGroup.takeIf { beside != null },
                            onRecoveryWords = fromList(page(onRecoveryWords)),
                            onStorage = fromList(page(onStorage)),
                            onGroup = onGroup,
                            onGetPro = { getPro = true },
                            smartValue = smartValue,
                            storageValue = storageValue,
                        )
                        VaultGroup.BACKUP -> GroupPage(group, grouped = false) {
                            // P26.4: two sections. The words first, since every backup opens only with them (P19.4).
                            if (recoveryWordsDetail != null) {
                                PageSection("Recovery") {
                                    SettingRow(VaultIcons.Key, RecoveryWordsText.ROW_TITLE, recoveryWordsDetail, page(onRecoveryWords))
                                }
                            }
                            PageSection("Automatic backup") {
                                if (autoBackupDetail != null) {
                                    SettingRow(VaultIcons.Cloud, "Automatic backup", autoBackupDetail, page(onAutoBackup))
                                }
                                // P10.4 (M3): the reminder belongs with the backup it nags about; a radio sheet saves on tap (M2).
                                if (onReminderDays != null) {
                                    ListRow(
                                        title = "Backup reminder",
                                        icon = VaultIcons.Timer,
                                        value = BackupReminder.choiceLabel(reminderDays),
                                        end = RowEnd.Chevron,
                                        onClick = { choosingReminder = true },
                                    )
                                }
                            }
                            // P32.11: the same in every vault (a decoy too); it opens an explainer, it restores nothing.
                            PageSection("Restore") {
                                SettingRow(VaultIcons.RestartAlt, SettingsWords.RESTORE_TITLE, SettingsWords.RESTORE_DETAIL, onClick = { restoreInfo = true })
                            }
                        }
                        // P26.4 (H5): three sections by what the owner wants, short rows, and rows that fit the unlock kind.
                        VaultGroup.LOCK -> GroupPage(group, grouped = false) {
                            val pin = unlockKind != UnlockKind.PATTERN
                            val pattern = unlockKind != UnlockKind.PIN
                            PageSection("Unlocking") {
                                ListRow(
                                    title = if (unlockKind == UnlockKind.PATTERN) "Change pattern" else if (unlockKind == UnlockKind.PIN) "Change PIN" else "Change pattern or PIN",
                                    icon = VaultIcons.LockReset,
                                    end = RowEnd.Action("Info", onClick = { changeInfo = true }),
                                    onClick = page(onChangeSecret),
                                )
                                fingerprint()
                                // P15.3 (plan D6): in every area alike; they are the install's.
                                if (coercion != null) {
                                    SwitchRow(
                                        icon = VaultIcons.Fingerprint,
                                        title = if (unlockKind == UnlockKind.PIN) "Require PIN after restart" else if (unlockKind == UnlockKind.PATTERN) "Require pattern after restart" else LockdownModel.PIN_AFTER_RESTART_TITLE,
                                        detail = if (restartRuleAvailable) SettingsWords.RESTART else LockdownModel.PIN_AFTER_RESTART_UNAVAILABLE,
                                        checked = settings.pinAfterRestart,
                                        // A phone with no boot count cannot keep the rule (it would never offer the fingerprint): it can
                                        // be turned off there, never on (P15.3 review M6). The same in every area: it is the phone's.
                                        enabled = restartRuleAvailable || settings.pinAfterRestart,
                                        onCheckedChange = { onChange(settings.copy(pinAfterRestart = it)) },
                                    )
                                    if (pin) {
                                        SwitchRow(
                                            icon = VaultIcons.Pin,
                                            title = if (unlockKind == null) ProtectionModel.SHUFFLE_KEYPAD_TITLE else "Shuffle the keypad",
                                            detail = SettingsWords.SHUFFLE,
                                            checked = settings.shuffleKeypad,
                                            onCheckedChange = { onChange(settings.copy(shuffleKeypad = it)) },
                                        )
                                    }
                                }
                                if (pattern) {
                                    SwitchRow(
                                        icon = VaultIcons.Gesture,
                                        title = "Show pattern lines",
                                        detail = SettingsWords.TRAIL,
                                        checked = settings.showPatternTrail,
                                        onCheckedChange = { onChange(settings.copy(showPatternTrail = it)) },
                                    )
                                }
                            }
                            PageSection("Locking") {
                                LockAfterRow(settings, onChange)
                                if (coercion != null) {
                                    SwitchRow(
                                        icon = VaultIcons.Lock,
                                        title = ProtectionModel.PANIC_LOCK_TITLE,
                                        detail = SettingsWords.PANIC,
                                        checked = settings.panicLock,
                                        onCheckedChange = { onChange(settings.copy(panicLock = it)) },
                                    )
                                }
                                // The quick-lockdown tip (P15.3 review M7: the long press has no other name on screen).
                                if (coercion != null && !emberUi()) HelpLine(SettingsWords.LOCKDOWN_TIP)
                            }
                            // P36.8, Ember: under the card, so the card keeps its round corners.
                            if (coercion != null && emberUi()) HelpLine(SettingsWords.LOCKDOWN_TIP)
                            PageSection("If someone guesses") {
                                autoWipe()
                                // P17.4 / P17.5: moved here from "Privacy and disguise": they are about wrong guesses.
                                if (coercion != null) SettingRow(
                                    icon = VaultIcons.PhotoCamera,
                                    title = com.cairnlabs.core.intruder.IntruderPhoto.ROW_TITLE,
                                    detail = "",
                                    tag = proTag,
                                    onClick = {
                                        cameraAllowedNow = cameraAllowed()
                                        intruderSheet = true
                                    },
                                    value = com.cairnlabs.core.intruder.IntruderPhoto.choiceLabel(settings.intruderPhotoAfter),
                                )
                                if (coercion != null && unlockHistoryDetail != null) {
                                    SettingRow(
                                        icon = VaultIcons.Description,
                                        title = com.cairnlabs.core.history.HistoryText.ROW_TITLE,
                                        detail = "",
                                        tag = proTag,
                                        onClick = page(onUnlockHistory),
                                        value = if (settings.unlockHistory) "On" else "Off",
                                    )
                                }
                            }
                        }
                        VaultGroup.CAMERA -> GroupPage(group, grouped = false) {
                            // P17.2 (plan E1): in every area alike; the switch is the install's (the Capture tile's state).
                            if (coercion != null && cameraWhileLocked != null) {
                                // P27.7 (S16): one banner above the group, as Disguise and decoy, in place of a tag on every row.
                                ProBanner(Modifier.padding(top = if (emberUi()) 16.dp else 4.dp, bottom = 12.dp))
                                PageSection("Locked capture") {
                                    SwitchRow(
                                        icon = VaultIcons.PhotoCamera,
                                        title = CameraWhileLocked.ROW_TITLE,
                                        detail = CameraWhileLocked.ROW_DETAIL,
                                        checked = cameraWhileLocked,
                                        // On: the help sheet first, then Turn on. Off: at once.
                                        onCheckedChange = { on ->
                                            if (on) withPro(ProFeature.CAPTURE_WHILE_LOCKED) { explainLockedCamera = true } else onCameraWhileLocked(false)
                                        },
                                    )
                                    // P20.1: the launcher asks "Add to Home screen?" itself.
                                    if (cameraWhileLocked && onPinLockedCamera != null) {
                                        for (kind in com.cairnlabs.core.protection.LockedShortcut.OFFERED) {
                                            SettingRow(VaultIcons.Add, kind.pinTitle, kind.pinDetail, { withPro(ProFeature.CAPTURE_WHILE_LOCKED) { onPinLockedCamera(kind) } })
                                        }
                                    }
                                    // P27.7 (S16): turning the switch on no longer asks the phone to add the tile by itself; this row does, on Android 13+.
                                    if (cameraWhileLocked && onAddCaptureTile != null) {
                                        SettingRow(VaultIcons.Add, CameraWhileLocked.ADD_TILE_TITLE, CameraWhileLocked.ADD_TILE_DETAIL, { withPro(ProFeature.CAPTURE_WHILE_LOCKED) { onAddCaptureTile() } })
                                    }
                                }
                            }
                            PageSection("Camera") {
                                SwitchRow(
                                    icon = VaultIcons.Videocam,
                                    title = "Explain before the phone's camera opens",
                                    detail = "A short note shown before the phone's own camera opens.",
                                    checked = !settings.hidePhoneCameraNote,
                                    onCheckedChange = { onChange(settings.copy(hidePhoneCameraNote = !it)) },
                                )
                            }
                        }
                        VaultGroup.SMART -> GroupPage(group, grouped = false) {
                            fun row(kind: SmartRowKind, on: Boolean?, progress: com.cairnlabs.core.smart.SmartProgress?) =
                                on?.let { SmartRow(kind, it, progress, kind.feature?.let(modelDownloads::get), smartSaved[kind.shard] ?: 0) }
                            SmartFeaturesContent(
                                rows = listOfNotNull(
                                    row(SmartRowKind.TEXT, textReading, textProgress),
                                    row(SmartRowKind.THINGS, photoSearch, photoProgress),
                                    row(SmartRowKind.PEOPLE, faces, facesProgress),
                                    row(SmartRowKind.COLOURS, colours, coloursProgress),
                                    row(SmartRowKind.SPEECH, speech, speechProgress),
                                ),
                                pause = smartPause,
                                reading = smartReading,
                                showing = shownGroup == VaultGroup.SMART,
                                onKeepScreenOn = onKeepScreenOn,
                                onSwitch = { kind, on ->
                                    when (kind) {
                                        SmartRowKind.TEXT -> onTextReading(on)
                                        SmartRowKind.THINGS -> onPhotoSearch(on)
                                        SmartRowKind.PEOPLE -> onFaces(on)
                                        SmartRowKind.COLOURS -> onColours(on)
                                        SmartRowKind.SPEECH -> onSpeech(on)
                                    }
                                },
                                onDownload = { onDownloadModels(listOf(it)) },
                                onDelete = { onDeleteSmart(it.shard) },
                                peopleCount = peopleCount,
                                onPeople = onPeople,
                                categoryCount = categoryCount,
                                onCategories = onCategories,
                                memories = memories,
                                onMemories = onMemories,
                                modelBytes = modelBytes,
                                onRemoveModels = onRemoveModels,
                                smartPlaces = smartPlaces,
                                onSmartPlace = onSmartPlace,
                                onDownloads = page(onDownloads),
                            )
                        }
                        // P26.4 (H2): one banner for the whole page instead of a tag on every row.
                        VaultGroup.PRIVACY -> GroupPage(group, grouped = false) {
                            ProBanner(Modifier.padding(top = if (emberUi()) 16.dp else 4.dp, bottom = 12.dp))
                            Group {
                            // P15.1 (plan D1): in every area alike (THREAT_MODEL T5).
                            if (coercion != null) {
                                SettingRow(
                                    icon = VaultIcons.VisibilityOff,
                                    title = ProtectionModel.DECOY_ROW_TITLE,
                                    detail = coercion.decoyDetail,
                                    onClick = if (coercion.decoyRowOpens) page(onDecoy) else null,
                                )
                                // P15.2: in every area too; it opens only where this area has a decoy (L9: otherwise it is grey).
                                ListRow(
                                    title = coercion.duressTitle,
                                    icon = VaultIcons.Warning,
                                    detail = coercion.duressDetail,
                                    end = if (coercion.duressRowOpens) RowEnd.Chevron else RowEnd.None,
                                    enabled = coercion.duressRowOpens,
                                    onClick = if (coercion.duressRowOpens) page(onDuress) else null,
                                )
                            }
                            // P15.4 (plan D7): in every area alike; the launcher look belongs to the install.
                            if (disguiseDetail != null) SettingRow(VaultIcons.Image, Disguise.ROW_TITLE, disguiseDetail, page(onDisguise))
                            }
                        }
                        // Opens the Storage page itself; never shown as a group page.
                        VaultGroup.STORAGE -> Unit
                        VaultGroup.APPEARANCE -> EmberAppearanceSection(Modifier.emberBleed().padding(top = 8.dp))
                        VaultGroup.ABOUT -> GroupPage(group) {
                            ListRow(
                                title = OfflineVaultText.TITLE,
                                icon = VaultIcons.Lock,
                                detail = OfflineVaultText.DETAIL,
                                end = RowEnd.Chevron,
                                onClick = { offlineVaultSheet = true },
                            )
                            for ((title, value, detail) in aboutRows(protection)) {
                                ListRow(title = title, value = value, detail = detail)
                            }
                        }
                        VaultGroup.HELP -> GroupPage(group) {
                            // Leaving for the mail app locks the vault as leaving always does; a running import waits, as for a page.
                            HelpAndPrivacyRows(onEmailUs?.takeIf { !pagesHeld }, { noMailApp = true }, appVersion)
                        }
                    }
                    if (group == VaultGroup.HELP && noMailApp) {
                        NoticeCard(HelpText.noMailApp, tone = Tone.INFO, onDismiss = { noMailApp = false }, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && smartStopped) {
                        NoticeCard(
                            SMART_STOPPED,
                            tone = Tone.NEUTRAL,
                            icon = VaultIcons.Info,
                            modifier = Modifier.padding(top = 10.dp),
                            action = { VaultTextButton(onClick = onSmartRestart) { Text(SMART_TURN_ON_AGAIN) } },
                        )
                    }
                    if (group == VaultGroup.SMART && textReadingError) {
                        NoticeCard(TEXT_READING_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissTextReadingError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && photoSearchError) {
                        NoticeCard(PHOTO_SEARCH_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissPhotoSearchError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && facesError) {
                        NoticeCard(FACES_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissFacesError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && speechError) {
                        NoticeCard(SPEECH_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissSpeechError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && coloursError) {
                        NoticeCard(COLOURS_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissColoursError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && smartDeleteError) {
                        NoticeCard(SMART_NOT_DELETED, tone = Tone.ERROR, onDismiss = onDismissSmartDeleteError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && smartPlacesError) {
                        NoticeCard(PLACES_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissSmartPlacesError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.SMART && memoriesError) {
                        NoticeCard(MEMORIES_NOT_CHANGED, tone = Tone.ERROR, onDismiss = onDismissMemoriesError, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (group == VaultGroup.BACKUP && reminderError) {
                        NoticeCard(
                            REMINDER_NOT_CHANGED,
                            tone = Tone.ERROR,
                            onDismiss = onDismissReminderError,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
        }
        if (onTab && tabs != null) {
            tabs(Modifier.align(Alignment.BottomCenter))
        }
        }
    }
    val list: @Composable (Modifier) -> Unit = { m ->
        CompositionLocalProvider(LocalNarrowList provides (panes.list?.let { it < EmberAdaptive.NarrowList } == true)) { pane(null, m) }
    }
    if (listOnly) {
        list(modifier)
        return
    }
    // The group's page keeps its one place here whether the list is beside it or not, so a fold keeps it as it is.
    Box(if (beside != null) modifier.fillMaxSize().emberTabPage() else modifier.fillMaxSize()) {
        if (beside != null) list(Modifier.emberList(beside))
        // Ember: a group is a page of its own, pushed in from the right and back out to it (P36.4).
        Box(if (beside != null) Modifier.fillMaxSize().padding(start = beside + EmberAdaptive.SideLine).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier.fillMaxSize()) {
            EmberStage(
                EmberPlace.GROUP,
                key = group?.name ?: "",
                move = { from, to -> emberChildMove(from, to, open = EmberMove.PUSH, close = EmberMove.BACK) },
            ) {
                if (group == null && beside != null) Box(Modifier.fillMaxSize().safeDrawingPadding()) { EmberNothingOpen(VaultTab.VAULT, nothingToPick = false) } else pane(group, Modifier)
            }
        }
        if (beside != null) EmberSideLine(Modifier.padding(start = beside))
    }
}

/** Vault cards appear together under Ember (P36.4), not one after another. */
internal fun vaultCardOrder(order: Int, ember: Boolean): Int = if (ember) 0 else order

/** The left menu's head: it stays while the rows scroll. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmberMenuHead(lock: @Composable () -> Unit, onGetPro: () -> Unit) {
    val c = Ember.colors
    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                // The Pro chip beside the name; with large text, or in a narrow menu, under it.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(MENU_TITLE, style = Ember.type.screenTitle, color = c.textPrimary, modifier = Modifier.semantics { heading() })
                    EmberProChip(onGetPro)
                }
                Text(MENU_SUBTITLE, style = Ember.type.help, color = c.textSecondary)
            }
            // The round button of the tabs' top row.
            CompositionLocalProvider(LocalEmberBarButton provides true) { lock() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
    }
}

/**
 * The Vault tab itself (P26.4): the status card, the slim Pro row, then SETTINGS: one row per group. In the new look it is
 * the left menu's list (Owner 2026-12-27), with its rows on the plain ground and every state under its title.
 */
@Composable
private fun VaultTabBody(
    header: VaultHeader?,
    groups: List<VaultGroup>,
    settings: AppSettings,
    cameraWhileLocked: Boolean?,
    unlockKind: UnlockKind?,
    onSetUpBackups: (() -> Unit)?,
    /** P36.8, Ember: the Backup row opens the one Backup page. Without automatic backup it is the group page, as before. */
    backupIsOnePage: Boolean,
    /** P36.13: the group open beside this list. */
    openRow: VaultGroup?,
    onRecoveryWords: (() -> Unit)?,
    onStorage: (() -> Unit)?,
    onGroup: (VaultGroup?) -> Unit,
    onGetPro: () -> Unit,
    smartValue: Pair<String, Tone>?,
    storageValue: String?,
) {
    val ember = emberUi()
    if (header != null) {
        Spacer(Modifier.height(8.dp))
        val status = if (ember) vaultStatus(header, header.ring) else vaultStatus(header)
        VaultStatusCard(status, onSaveWords = onRecoveryWords, onSetUpBackups = onSetUpBackups, onAnswer = header.onAnswer, modifier = Modifier.riseIn(0))
    }
    // P26.3 (upsell A): the slim Pro row sits above the settings, with its status as the value.
    LocalPro.current?.let { ProCard(it, onGetPro, Modifier.padding(top = 12.dp).riseIn(vaultCardOrder(1, ember))) }
    val appearance = LocalAppearance.current
    // P36.8: Ember has two labelled groups; the original look keeps its one "Settings" group.
    val sections = if (ember) vaultSections(groups) else listOf(SETTINGS_LABEL to groups)
    for ((label, rows) in sections) {
        GroupLabel(label, Modifier.riseIn(vaultCardOrder(2, ember)))
        MenuRows(ember, Modifier.riseIn(vaultCardOrder(2, ember))) {
            for (g in rows) {
                val (state, tone) = when {
                    g == VaultGroup.APPEARANCE -> appearance?.mode?.name?.lowercase()?.replaceFirstChar { it.uppercase() } to Tone.NEUTRAL
                    ember && g == VaultGroup.SMART && smartValue != null -> smartValue
                    ember && g == VaultGroup.STORAGE -> storageValue to Tone.NEUTRAL
                    else -> groupValue(g, header, settings, cameraWhileLocked, unlockKind, ember)
                }
                // Rows that open a page of their own wait while an import runs ([PAGES_HELD]); a group opens in place.
                val ownPage = g == VaultGroup.STORAGE || (ember && g == VaultGroup.BACKUP && backupIsOnePage)
                val open = if (g == VaultGroup.STORAGE) onStorage else if (ownPage) onSetUpBackups else ({ onGroup(g) })
                ListRow(
                    modifier = if (ember) Modifier.emberOrigin(emberGroupKey(g)) else Modifier,
                    title = if (ember) menuTitle(g) else g.title,
                    icon = groupIcon(g),
                    tone = if (ember) Tone.NEUTRAL else tone,
                    detail = state,
                    detailTone = tone,
                    end = if (ember) RowEnd.None else RowEnd.Chevron,
                    onClick = open,
                    enabled = open != null,
                    open = g == openRow,
                    plain = ember,
                    needsYou = ember && g == VaultGroup.BACKUP && header?.deletesWait == true,
                )
            }
        }
    }
}

@Composable
private fun MenuRows(plain: Boolean, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (plain) Column(modifier.fillMaxWidth(), content = content) else ListGroup(modifier, content)
}

/** The status card (P26.4, C2): a headline by the worst state, one line, one button; no separate words card. */
@Composable
private fun VaultStatusCard(status: VaultStatus, onSaveWords: (() -> Unit)?, onSetUpBackups: (() -> Unit)?, onAnswer: (() -> Unit)?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ember = emberUi()
    if (ember) {
        EmberStatusCard(status, onSaveWords, onSetUpBackups, onAnswer, modifier)
        return
    }
    Surface(
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconTile(if (status.sealed) VaultIcons.ShieldFilled else VaultIcons.Warning, status.tone, size = 48.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(status.headline, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    Text(status.sub, style = MaterialTheme.typography.bodySmall.tabular(), color = scheme.onSurfaceVariant)
                }
            }
            val button = status.button
            when (status.action) {
                // The screen's one gradient button (principle 2): the words come first.
                StatusAction.SAVE_WORDS -> if (button != null && onSaveWords != null) PrimaryAction(button, onSaveWords)
                StatusAction.SET_UP_BACKUPS -> if (button != null && onSetUpBackups != null) TonalAction(button, onSetUpBackups)
                StatusAction.OPEN_BACKUP, StatusAction.ANSWER, StatusAction.NONE -> Unit
            }
        }
    }
}

/** P36.8: Ember's status card, with the cat beside its words and the one button under them. */
@Composable
private fun EmberStatusCard(status: VaultStatus, onSaveWords: (() -> Unit)?, onSetUpBackups: (() -> Unit)?, onAnswer: (() -> Unit)?, modifier: Modifier) {
    val c = Ember.colors
    Column(modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val words: @Composable (Modifier) -> Unit = { place ->
            Column(place, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(status.headline, style = Ember.type.sectionTitle, color = c.textPrimary, modifier = Modifier.semantics { heading() })
                if (status.sub.isNotEmpty()) Text(status.sub, style = Ember.type.help.tabular(), color = c.textSecondary)
            }
        }
        // With large text the words take the card's whole width, under the cat.
        if (largeText()) {
            Cat(vaultCardPose(status), Modifier.size(88.dp).align(Alignment.CenterHorizontally))
            words(Modifier.fillMaxWidth())
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Cat(vaultCardPose(status), Modifier.size(76.dp))
                words(Modifier.weight(1f))
            }
        }
        val button = status.button
        status.note?.let { Text(it, style = Ember.type.help, color = c.tints.amber.content, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        when (status.action) {
            StatusAction.ANSWER -> if (button != null && onAnswer != null) PrimaryAction(button, onAnswer, enabled = status.buttonOn)
            StatusAction.SAVE_WORDS -> if (button != null && onSaveWords != null) PrimaryAction(button, onSaveWords)
            StatusAction.SET_UP_BACKUPS -> if (button != null && onSetUpBackups != null) TonalAction(button, onSetUpBackups)
            StatusAction.OPEN_BACKUP -> if (button != null && onSetUpBackups != null) PrimaryAction(button, onSetUpBackups)
            StatusAction.NONE -> Unit
        }
    }
}

/** The short words of the Unlock and lock page (P26.4, H5): one line each; the long text lives on a sheet or is gone. */
internal object SettingsWords {
    const val RESTORE_TITLE = "Restore a backup"
    const val RESTORE_DETAIL = "Done from the welcome screen"
    /** What starting fresh on this phone costs. */
    const val RESTORE_HERE =
        "To get there on this phone, uninstall the app or clear its storage in the phone's settings, then open it again. " +
            "That deletes everything in the app on this phone for good, including anything that is not in the backup. " +
            "Make a new backup first if you want to keep it."
    const val RESTORE_INFO =
        "A backup is restored when the app starts fresh. On the welcome screen, tap \"I already have a backup\", " +
            "choose the backup file or Google Drive, and enter that backup's 12 recovery words.\n\n" +
            RESTORE_HERE + "\n\n" +
            "The backup then becomes the vault, and it opens with a new pattern or PIN that you choose."
    const val CHANGE_INFO = "Old copies of the vault still open with the old PIN."
    const val CHANGE_INFO_PATTERN = "Old copies of the vault still open with the old pattern."
    const val RESTART = "Asked once after a restart."
    const val SHUFFLE = "The digits move every time."
    const val TRAIL = "Off hides the lines."
    const val PANIC = "Or lay it face down. A video is lost."
    const val LOCKDOWN_TIP = "Long-press Lock for quick lockdown"
    const val FINGERPRINT = "PIN or pattern still works."
}

/** A page's section: its small label, then its rows in one card (P26.4). */
@Composable
internal fun PageSection(label: String, content: @Composable ColumnScope.() -> Unit) {
    GroupLabel(label)
    Group(content = content)
}

/**
 * One pattern for "pick one" (P26.4, audit M2): a radio list in a sheet that saves on tap, with no Save button, and
 * closes. The row that opens it shows the new value.
 */
@Composable
internal fun <T> ChoiceSheet(
    title: String,
    options: List<Pair<T, String>>,
    current: T,
    onChoose: (T) -> Unit,
    onDismiss: () -> Unit,
    body: String? = null,
) {
    VaultSheet(onDismiss = onDismiss, title = title) {
        if (body != null) {
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(14.dp))
        }
        if (emberUi()) {
            EmberChoiceList(options, current, onChoose, onDismiss)
            return@VaultSheet
        }
        ListGroup(Modifier.selectableGroup()) {
            for ((value, label) in options) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .selectable(selected = value == current, role = Role.RadioButton, onClick = { onChoose(value); onDismiss() })
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = value == current, onClick = null)
                    Spacer(Modifier.size(12.dp))
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

internal const val MEMORIES_TITLE = "Memories"
internal const val MEMORIES_DETAIL = "Photos from past years"
internal const val MEMORIES_NOT_CHANGED = "Memories could not be changed. Try again."
internal const val PLACES_NOT_CHANGED = "That could not be saved. Try again."
internal const val TEXT_READING_TITLE = "Text in photos and PDFs"
internal const val TEXT_READING_NOT_CHANGED = "Text in photos could not be changed. Try again."

internal const val SMART_HOW =
    "Smart search looks inside your photos, PDFs and recordings so it can find them. Everything is worked out on this phone and stays " +
        "encrypted in your vault: nothing of yours is sent anywhere. All are free, and each is off until you turn it on. " +
        "The first time you turn one on, its model is downloaded once; after that it works offline."
internal const val SMART_FOOTER =
    "Each photo is read once, while Cairn is open and unlocked. Results stay encrypted in the vault and go into your backups " +
        "(backup files, folder backups and Google Drive) while the feature is on, so a restore or a new phone doesn't read them again. " +
        "Turning a feature off keeps what was read, and search ignores it until it is on again. Reading pauses while the phone is hot. " +
        "While the battery is at 20% or less and not charging, or battery saver is on, reading, automatic backups and sync with your " +
        "other phones pause too, and carry on by themselves once it's charging. A backup or restore you start yourself still runs. " +
        "Models come once, over an encrypted connection, from Cairn's model host, and each is checked before it is used. " +
        "Nothing about you or your photos is sent. Removing downloads turns off what needs them and frees the space; " +
        "what was read is kept."
internal const val PHOTO_SEARCH_TITLE = "Objects in photos"
internal const val PHOTO_SEARCH_NOT_CHANGED = "Objects in photos could not be changed. Try again."
internal const val COLOURS_TITLE = "Colours"
internal const val COLOURS_NOT_CHANGED = "Finding colours could not be changed. Try again."
internal const val SPEECH_TITLE = "Speech to text"
internal const val SPEECH_NOT_CHANGED = "Speech to text could not be changed. Try again."
internal const val FACES_TITLE = "People"
internal const val FACES_NOT_CHANGED = "People in photos could not be changed. Try again."
internal const val SMART_STOPPED = "Smart search stopped because the app closed twice while it was working."
internal const val SMART_TURN_ON_AGAIN = "Turn on again"
internal const val REMINDER_NOT_CHANGED = "The reminder could not be changed. Try again."

/** P26.4 (M2): a radio list that saves on tap. A value that is not among the choices (a later version's) shows too. */
@Composable
internal fun ReminderSheet(days: Long, onChoose: (Long) -> Unit, onDismiss: () -> Unit) {
    val options = if (days in BackupReminder.CHOICES) BackupReminder.CHOICES else BackupReminder.CHOICES + days
    ChoiceSheet(
        title = "Remind me to back up",
        options = options.map { it to BackupReminder.choiceLabel(it) },
        current = days,
        onChoose = onChoose,
        onDismiss = onDismiss,
    )
}

/** A small sheet that says one thing (P26.4, H5): what used to be a paragraph under a row. */
@Composable
internal fun InfoSheet(title: String, text: String, onDismiss: () -> Unit) {
    VaultSheet(onDismiss = onDismiss, title = title) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Got it", onDismiss)
    }
}

/** A group page: its intro, then its rows in one card (or, with [grouped] false, the page's own sections). */
@Composable
private fun GroupPage(group: VaultGroup, footer: (@Composable () -> Unit)? = null, grouped: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    if (emberUi()) {
        EmberGroupPage(group, footer, grouped, content)
        return
    }
    Text(
        group.intro,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = if (grouped) 16.dp else 0.dp).riseIn(0),
    )
    if (grouped) Group(Modifier.riseIn(1), content = content) else Column(Modifier.riseIn(1), content = content)
    if (footer != null) Box(Modifier.padding(top = 12.dp).riseIn(2)) { footer() }
}

/** The quick-lockdown tip (P15.3 review M7: the long press has no other name on screen; Security board, P21.8b). */
@Composable
private fun LockdownTip() {
    NoticeCard(LOCKDOWN_TIP_TITLE, tone = Tone.NEUTRAL, icon = VaultIcons.LockFilled, detail = LockdownModel.LOCKDOWN_HELP)
}

internal const val LOCKDOWN_TIP_TITLE = "Quick lockdown"

/** A line of help under a row, lined up with the row's text. */
@Composable
private fun HelpLine(text: String) {
    if (emberUi()) {
        // Ember: help under the card, lined up with the label keyline (skill 29).
        Text(text, style = Ember.type.help, color = Ember.colors.textTertiary, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp))
        return
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 68.dp, end = 16.dp, bottom = 12.dp),
    )
}

/**
 * "Lock after" (Security board, P21.8b): a row with the time, which opens a sheet of the four choices as chips. A
 * choice applies at once, as before; Done closes the sheet.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LockAfterRow(settings: AppSettings, onChange: (AppSettings) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    ListRow(
        title = "Lock after inactivity",
        icon = VaultIcons.Timer,
        value = idleLabel(settings.idleMinutes),
        end = RowEnd.Chevron,
        onClick = { choosing = true },
    )
    if (choosing) {
        // P26.4 (M2): the same radio sheet as every other "pick one"; it saves on tap and closes.
        ChoiceSheet(
            title = LOCK_AFTER_SHEET_TITLE,
            body = LOCK_AFTER_SHEET_BODY,
            options = AppSettings.IDLE_CHOICES.map { it to idleLabel(it) },
            current = settings.idleMinutes,
            onChoose = { m -> if (m != settings.idleMinutes) onChange(settings.copy(idleMinutes = m)) },
            onDismiss = { choosing = false },
        )
    }
}

/** "5 min": the Lock-after row's value and its chips. */
internal fun idleLabel(minutes: Int): String = "$minutes min"

internal const val LOCK_AFTER_SHEET_TITLE = "Lock after no touch"
internal const val LOCK_AFTER_SHEET_BODY =
    "The vault locks by itself after this long without a touch. It always locks at once when you leave the app."

/** P26.4 (H9): the shield is the vault's sealed status alone; every group has its own mark. */
private fun groupIcon(group: VaultGroup): ImageVector = when (group) {
    VaultGroup.BACKUP -> VaultIcons.Cloud
    VaultGroup.LOCK -> VaultIcons.Key
    VaultGroup.CAMERA -> VaultIcons.PhotoCamera
    VaultGroup.PRIVACY -> VaultIcons.VisibilityOff
    VaultGroup.STORAGE -> VaultIcons.HardDrive
    VaultGroup.ABOUT -> VaultIcons.Info
    VaultGroup.APPEARANCE -> VaultIcons.Settings
    VaultGroup.SMART -> VaultIcons.AutoFix
    VaultGroup.HELP -> VaultIcons.Description
}

/**
 * The state under a group's title on the tab (P32.16; at the row's end until then), and its tone. Only what reads alike in every area: the
 * install's settings, and the open area's own words (a decoy whose words are not saved says so, as a first vault does).
 */
internal fun groupValue(
    group: VaultGroup,
    header: VaultHeader?,
    settings: AppSettings,
    cameraWhileLocked: Boolean?,
    unlockKind: UnlockKind? = null,
    /** P36.8: Ember's Backup row says "Off" too. */
    ember: Boolean = false,
): Pair<String?, Tone> = when (group) {
    VaultGroup.BACKUP -> when {
        header != null && !header.wordsSaved -> WORDS_NOT_SAVED to Tone.WARN
        header?.ring?.kind == RingKind.PAUSED -> RemovedPhoneWords.MENU_ROW to Tone.WARN
        header?.autoBackup != null -> "On" to Tone.NEUTRAL
        else -> (if (ember && header != null) "Off" else null) to Tone.NEUTRAL
    }
    VaultGroup.LOCK -> (when (unlockKind) {
        UnlockKind.PIN -> "PIN, locks"
        UnlockKind.PATTERN -> "Pattern, locks"
        null -> "Locks"
    } + " after " + idleLabel(settings.idleMinutes)) to Tone.NEUTRAL
    VaultGroup.CAMERA -> (if (cameraWhileLocked == true) WORKS_WITHOUT_UNLOCKING else null) to Tone.NEUTRAL
    else -> null to Tone.NEUTRAL
}

/** About security's rows (title, value, detail), read from the phone ([protection]) and the app's own rules. */
internal fun aboutRows(protection: ProtectionInfo?): List<Triple<String, String, String?>> = listOf(
    Triple("Encryption", "XChaCha20-Poly1305", "Every item is sealed before it is written."),
    Triple(
        "Key from your pattern or PIN",
        "Argon2id",
        protection?.let {
            "Each unlock attempt costs ${it.memoryBytes / (1024 * 1024)} MiB of memory and ${it.passes} passes, which slows guessing on any computer."
        } ?: "Reading…",
    ),
    Triple("Key storage", keyStorageValue(protection), protection?.let { keyStorageText(it.keyStorage) }),
    Triple("Account", "None", null),
    Triple("Ads and analytics", "None", null),
)

private fun keyStorageValue(protection: ProtectionInfo?): String = when (protection?.keyStorage) {
    HardwareSecurityLevel.STRONGBOX -> "StrongBox"
    HardwareSecurityLevel.TRUSTED_ENVIRONMENT -> "Secure area"
    HardwareSecurityLevel.SECURE_HARDWARE -> "Secure hardware"
    HardwareSecurityLevel.SOFTWARE -> "No secure hardware"
    null -> if (protection == null) "Reading…" else "Not checked"
}


/**
 * The Vault tab's group pages, each group's title then its row titles, in the order [SettingsScreen] draws them for
 * the same inputs (P15.1; grouped by P21.3). Every area's tab is drawn from these inputs alone, so a decoy and a
 * first vault in the same state list the same rows (THREAT_MODEL T5); the tests pin that. Storage is a group with no
 * rows (it opens its own page). Keep in step with [SettingsScreen].
 */
internal fun settingsOutline(
    fingerprintShown: Boolean,
    storage: Boolean,
    backup: Boolean,
    autoBackup: Boolean,
    reminder: Boolean,
    coercion: ProtectionModel?,
    /** The "App icon and name" row (P15.4) is shown: the host has launcher aliases. */
    disguise: Boolean = true,
    /** The "Camera while locked" row (P17.2) is shown: the host has the Capture tile and shortcut. */
    cameraWhileLocked: Boolean = true,
    /** The "Unlock history" row (P17.5) is shown. */
    unlockHistory: Boolean = true,
    /** The "Photo after wrong tries" row (P17.4) is shown, last under Privacy and disguise. */
    intruderPhoto: Boolean = true,
    /** The "Recovery words" row (P19.4) is shown, first under Backup and recovery. */
    recoveryWords: Boolean = true,
): List<String> = buildList {
    for (group in vaultGroups(backup = backup, storage = storage, privacy = coercion != null)) {
        add(group.title)
        when (group) {
            VaultGroup.BACKUP -> {
                if (recoveryWords) add(RecoveryWordsText.ROW_TITLE)
                if (autoBackup) add("Automatic backup")
                if (reminder) add("Backup reminder")
            }
            VaultGroup.LOCK -> {
                add("Change pattern or PIN")
                if (fingerprintShown) add(com.cairnlabs.core.unlock.BiometricWords.now.unlock)
                if (coercion != null) add(LockdownModel.PIN_AFTER_RESTART_TITLE)
                // P26.4: a PIN vault shows the shuffle, a pattern vault the trail; the outline names both (the kind is not an input).
                if (coercion != null) add(ProtectionModel.SHUFFLE_KEYPAD_TITLE)
                add("Show pattern lines")
                add("Lock after inactivity")
                if (coercion != null) add(ProtectionModel.PANIC_LOCK_TITLE)
                if (coercion != null) add(SettingsWords.LOCKDOWN_TIP)
                add("Erase after ${com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES} wrong attempts")
                if (coercion != null && intruderPhoto) add(com.cairnlabs.core.intruder.IntruderPhoto.ROW_TITLE)
                if (coercion != null && unlockHistory) add(com.cairnlabs.core.history.HistoryText.ROW_TITLE)
            }
            VaultGroup.CAMERA -> {
                if (coercion != null && cameraWhileLocked) add(CameraWhileLocked.ROW_TITLE)
                add("Explain before the phone's camera opens")
            }
            VaultGroup.PRIVACY -> {
                add(ProtectionModel.DECOY_ROW_TITLE)
                add(coercion?.duressTitle ?: ProtectionModel.DURESS_ROW_TITLE)
                if (disguise) add(Disguise.ROW_TITLE)
            }
            VaultGroup.SMART -> add(MEMORIES_TITLE)
            VaultGroup.STORAGE, VaultGroup.APPEARANCE -> Unit
            VaultGroup.ABOUT -> {
                add(OfflineVaultText.TITLE)
                aboutRows(null).forEach { add(it.first) }
            }
            VaultGroup.HELP -> {
                add(HelpText.EMAIL)
                add(PrivacyPolicyText.TITLE)
                add(HelpText.VERSION)
            }
        }
    }
}

private fun keyStorageText(level: HardwareSecurityLevel?): String = when (level) {
    HardwareSecurityLevel.STRONGBOX -> "The device key is in a separate secure chip (StrongBox)."
    HardwareSecurityLevel.TRUSTED_ENVIRONMENT -> "The device key is in the processor's secure area (TEE)."
    HardwareSecurityLevel.SECURE_HARDWARE -> "The device key is in secure hardware."
    HardwareSecurityLevel.SOFTWARE ->
        "This phone has no secure hardware for the device key, so a guess needs only a copy of the files and " +
            "this app. Use a long PIN."
    null -> "The device key could not be checked just now."
}

@Composable
internal fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    if (emberUi()) {
        // Ember's section label (skill 29): sentence case, never capitals, on the 32 dp keyline inside a 16 dp page margin.
        Text(
            text,
            style = Ember.type.sectionLabel,
            color = Ember.colors.textLabel,
            modifier = modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp).semantics { heading() },
        )
        return
    }
    // The section label (P21.1 type scale): small capitals, muted.
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 24.dp, bottom = 10.dp),
    )
}

/** A rounded container of rows. */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (emberUi()) {
        // Ember: the same settings card as [ListGroup], so every card on a page splits its rows alike.
        ListGroup(modifier, content)
        return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

/** A row that opens something (with a chevron) or only says something (no [onClick]): the shared [ListRow] (P21.3). */
@Composable
internal fun SettingRow(icon: ImageVector, title: String, detail: String, onClick: (() -> Unit)? = null, tag: String? = null, value: String? = null) {
    ListRow(title = title, icon = icon, detail = detail.ifEmpty { null }, value = value, end = if (onClick != null) RowEnd.Chevron else RowEnd.None, onClick = onClick, tag = tag)
}

/** A row with a switch; the whole row toggles it. The thumb shows a check when on. */
@Composable
internal fun SwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    icon: ImageVector = VaultIcons.Settings,
    /** A tap on the row, not the switch. Null: the row toggles like the switch. */
    onRowClick: (() -> Unit)? = null,
    /** A small label after the title; only for a row that toggles itself ([onRowClick] null). */
    tag: String? = null,
    /** Under [detail], in amber: it waits for the owner. */
    waits: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    if (onRowClick == null) {
        ListRow(title = title, icon = icon, detail = detail, end = RowEnd.Toggle(checked, onCheckedChange), enabled = enabled, tag = tag, waits = waits)
        return
    }
    // The row and the switch do different things, so the switch takes its own taps (the shared row's look).
    val scheme = MaterialTheme.colorScheme
    val ember = emberUi()
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (ember) Ember.colors.surface1 else scheme.surfaceContainer)
            .clickable(enabled = enabled, role = Role.Button, onClick = onRowClick)
            .heightIn(min = if (ember) 56.dp else 64.dp)
            .padding(start = 14.dp, top = 10.dp, end = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconTile(icon, Tone.NEUTRAL)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = if (ember) Ember.type.rowTitle else MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            if (waits != null) Text(waits, style = MaterialTheme.typography.bodySmall, color = toneTile(Tone.WARN).second)
        }
        VaultSwitch(checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** The container key of a group's row on the Vault tab, and of the page it opens (Ember). */
internal fun emberGroupKey(group: VaultGroup): String = EmberKeys.settings("group:" + group.name.lowercase())

/**
 * Ember pieces that draw edge to edge (the Appearance section, [EmberSettingsGroup]) bring their own 16 dp margin;
 * inside a page that already has one, this widens them by that margin on each side so the keylines line up.
 */
private fun Modifier.emberBleed(margin: androidx.compose.ui.unit.Dp = 16.dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    if (!constraints.hasBoundedWidth) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val wide = constraints.copy(minWidth = constraints.minWidth + extra * 2, maxWidth = constraints.maxWidth + extra * 2)
    val placeable = measurable.measure(wide)
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/** Ember's group page: its intro as help text on the keyline, then the same rows and footer as before. */
@Composable
private fun EmberGroupPage(group: VaultGroup, footer: (@Composable () -> Unit)?, grouped: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (group.intro.isNotEmpty()) Text(
        group.intro,
        style = Ember.type.meta,
        color = Ember.colors.textSecondary,
        // Under the page title, on its 16 dp keyline (principles.md 2).
        modifier = Modifier.padding(top = 4.dp, bottom = if (grouped) 20.dp else 0.dp).riseIn(0),
    )
    if (grouped) Group(Modifier.riseIn(1), content = content) else Column(Modifier.riseIn(1), content = content)
    if (footer != null) Box(Modifier.padding(top = 12.dp).riseIn(2)) { footer() }
}

/**
 * Ember's "pick one" (skill 26): a surface1 card of rows, the chosen one in the link colour with a check, no radio.
 * Each row is still selectable as a radio button; a tap saves and closes, as before.
 */
@Composable
private fun <T> EmberChoiceList(options: List<Pair<T, String>>, current: T, onChoose: (T) -> Unit, onDismiss: () -> Unit) {
    val c = Ember.colors
    Column(
        Modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1).selectableGroup(),
    ) {
        for ((value, label) in options) {
            val picked = value == current
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = picked, role = Role.RadioButton, onClick = { onChoose(value); onDismiss() })
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = Ember.type.body, color = if (picked) c.link else c.textPrimary, modifier = Modifier.weight(1f))
                if (picked) Icon(VaultIcons.Check, contentDescription = null, tint = c.link, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/**
 * Changing the pattern or PIN (P5.4 decision 2; Security board, P21.4): a step bar over the current one, the new one
 * and its repeat, then re-sealing and done. Each step arrives; the last one is gone at once.
 */
@Composable
fun ChangeSecretScreen(
    flow: ChangeSecretFlow,
    background: BackgroundSignal,
    showTrail: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    StepColumn(modifier) {
        changeStepPlace(flow.step)?.let { StepBar(it) }
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) ChangeStep.ENTER else flow.step) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    ChangeStep.CURRENT, ChangeStep.CHECKING -> Current(flow, background, showTrail, onDone)
                    // P27.2 (S13): CHOOSE_KIND is never entered; the PIN pad comes first.
                    ChangeStep.CHOOSE_KIND, ChangeStep.ENTER, ChangeStep.WARNINGS -> {
                        // P15.1 fix round (review I4): the new one is refused if it opens any vault here, counted.
                        // P21.12: the kept-kind note is the same in every area, so it says nothing about a decoy.
                        // P27.10 (B1, B2): it sits in the pad's header; a refused PIN's notice goes under the pad.
                        EnterSecret(
                            flow, background, confirming = false, purpose = SecretPurpose.CHANGE,
                            chooseNotice = flow.keptKindNotice,
                            refused = flow.inUse,
                            notice = { NewSecretNotice(flow.inUse, flow::remainingMs, flow.failedAttempts, wipeArmed = false, sayInUse = false) },
                        )
                    }
                    ChangeStep.CONFIRM -> EnterSecret(flow, background, confirming = true, purpose = SecretPurpose.CHANGE, chooseNotice = flow.keptKindNotice)
                    ChangeStep.SAVING -> Creating(CHANGE_SEALING_TITLE, CHANGE_SEALING_BODY)
                    ChangeStep.DONE -> {
                        val what = if (flow.choice.kind == UnlockKind.PATTERN) "pattern" else "PIN"
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.CheckCircle, tone = Tone.OK)
                        Spacer(Modifier.height(24.dp))
                        Title(changeDoneTitle(what))
                        Body(changeDoneBody(what))
                        Spacer(Modifier.height(20.dp))
                        PrimaryAction("Done", onDone)
                    }
                    ChangeStep.FAILED -> {
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.Error, tone = Tone.ERROR)
                        Spacer(Modifier.height(24.dp))
                        Title("Nothing was changed")
                        Body(
                            when (flow.error) {
                                ChangeError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
                                ChangeError.LOCKED -> "The vault locked before the change was saved. Your old one still works."
                                else -> "Something went wrong. Your old one still works, and trying again is safe."
                            },
                        )
                        Spacer(Modifier.height(20.dp))
                        if (flow.error != ChangeError.LOCKED) PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
                        QuietAction("Cancel", onDone)
                    }
                }
            }
        }
    }
}

/** Where Change PIN is, for its step bar: the current one, the new one, its repeat (P21.4). */
internal fun changeStepPlace(step: ChangeStep): StepPlace? = when (step) {
    ChangeStep.CURRENT, ChangeStep.CHECKING -> StepPlace(0, 3)
    ChangeStep.CHOOSE_KIND, ChangeStep.ENTER, ChangeStep.WARNINGS -> StepPlace(1, 3)
    ChangeStep.CONFIRM -> StepPlace(2, 3)
    ChangeStep.SAVING, ChangeStep.DONE, ChangeStep.FAILED -> null
}

internal const val CHANGE_SEALING_TITLE = "Re-sealing your key…"
internal const val CHANGE_SEALING_BODY = "Your photos stay as they are."

internal fun changeDoneTitle(what: String) = if (what == "PIN") "PIN changed" else "Pattern changed"

/** What the done screen says (P21.4): the words don't change, backups still open with them, and old copies keep the old one. */
internal fun changeDoneBody(what: String) =
    "Use the new $what from now on. Your 12 recovery words stay the same, and your backups still open with them. " +
        "Anyone who already holds a copy of this phone's vault files can still open that copy with the old $what."

@Composable
internal fun Current(
    flow: com.cairnlabs.core.unlock.CurrentSecretAsk,
    background: BackgroundSignal,
    showTrail: Boolean,
    onCancel: () -> Unit,
    /** In place of "Enter your current PIN"; with it, [line] under it says what for, and the page's own back arrow is the way out. */
    title: String? = null,
    line: String? = null,
) {
    var remaining by remember { mutableLongStateOf(flow.remainingMs()) }
    LaunchedEffect(flow) {
        while (true) {
            remaining = flow.remainingMs()
            delay(500)
        }
    }
    val pattern = flow.currentPad == UnlockKind.PATTERN
    val checking = flow.checking
    val locked = remaining > 0
    val what = if (pattern) "pattern" else "PIN"
    Spacer(Modifier.height(24.dp))
    Title(title ?: "Enter your current $what")
    if (line != null) Body(line)
    Box(Modifier.heightIn(min = 56.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        val (text, alarm) = when {
            locked -> "Too many wrong attempts. Try again in ${countdown(remaining)}." to true
            checking -> "Checking…" to false
            flow.tryAgain -> "The phone's secure hardware is busy. Try again." to true
            flow.wrong -> wrongText(what, flow.failedAttempts) to true
            else -> "Wrong attempts here count the same as on the unlock screen." to false
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
    key(flow.currentPad) {
        if (pattern) {
            val pad = rememberPatternPadState(background)
            LaunchedEffect(flow.wrong) { if (flow.wrong) pad.showError = true }
            PatternPad(
                state = pad,
                onPattern = flow::submitCurrent,
                showTrail = showTrail,
                enabled = !checking && !locked,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(12.dp),
            )
        } else {
            val pad = rememberPinPadState(background)
            LaunchedEffect(flow.wrong) { if (flow.wrong) pad.showError = true }
            PinPad(state = pad, onPin = flow::submitCurrent, enabled = !checking && !locked)
        }
    }
    Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
        if (checking) BusyIndicator(Modifier.size(44.dp))
    }
    // Spec v2 §2 (W-15): this area's kind may not be the one shown first.
    QuietAction(if (pattern) "Use a PIN instead" else "Use a pattern instead", flow::switchCurrentPad, enabled = !checking)
    if (title == null) QuietAction("Cancel", onCancel)
}

/**
 * The fingerprint row (P5.4b). Shown when the phone can do it, or when it is
 * on (so it can always be turned off). Turning it on asks for a fingerprint.
 */
@Composable
fun FingerprintRow(
    fingerprint: Fingerprint,
    vault: UnlockedVaultV2,
    onTurnedOn: () -> Unit = {},
    /** P12.1b part 2: asks, off the main thread, whether the fingerprint opens this area ([AppHost.fingerprintOpens]). */
    fingerprintOpens: (onDone: (Boolean) -> Unit) -> Unit = { it(false) },
) {
    val initial = remember { fingerprintRowState(fingerprint) }
    val available = remember { fingerprint.isAvailable() }
    var on by remember { mutableStateOf(initial == true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var cancel by remember { mutableStateOf<(() -> Unit)?>(null) }
    // P12.1b part 2: "opens this vault, not its decoy", in the area the fingerprint opens, when it has a decoy.
    val hasDecoy = remember(vault) { FingerprintDecoyNote.hasDecoy(vault) }
    var opensHere by remember(vault) { mutableStateOf(false) }
    // Queued on the vault's worker before any turn on or off, so its answer arrives first and never undoes theirs.
    LaunchedEffect(vault) { if (hasDecoy) fingerprintOpens { opensHere = it } }
    DisposableEffect(Unit) { onDispose { cancel?.invoke() } }
    if (!available && !on) return
    SwitchRow(
        icon = VaultIcons.Fingerprint,
        title = com.cairnlabs.core.unlock.BiometricWords.now.unlock,
        // P26.11 (B7): one line beside the switch.
        detail = SettingsWords.FINGERPRINT,
        checked = on,
        enabled = !busy,
        onCheckedChange = { want ->
            busy = true
            message = null
            if (want) {
                cancel = fingerprint.turnOn(vault) { result ->
                    busy = false
                    cancel = null
                    on = result == FingerprintSetup.ON
                    if (on) opensHere = true
                    if (on) onTurnedOn()
                    if (result == FingerprintSetup.FAILED) message = "${com.cairnlabs.core.unlock.BiometricWords.now.unlock} could not be turned on."
                }
            } else {
                fingerprint.turnOff(vault) {
                    busy = false
                    on = false
                    opensHere = false
                }
            }
        },
    )
    if (FingerprintDecoyNote.shows(on, opensHere, hasDecoy)) {
        Text(
            FingerprintDecoyNote.SETTINGS,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp),
        )
    }
    message?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp),
        )
    }
}

/** The auto-wipe row (P5.4c). Turning it on asks for confirmation first; off is immediate. */
@Composable
fun AutoWipeRow(settings: AppSettings, onChange: (AppSettings) -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val n = com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES
    SwitchRow(
        icon = VaultIcons.DeleteForever,
        title = "Erase after $n wrong attempts",
        // P26.13 (B7): one line; the title already says how many.
        detail = "Wrong tries in a row.",
        checked = settings.autoWipe,
        onCheckedChange = { want ->
            if (want) confirming = true else onChange(settings.copy(autoWipe = false))
        },
    )
    if (confirming) {
        // P21.8b (Security board): it explains, so a sheet; it erases, so the answer is rose and says so in words.
        // Only the look changed: turning it on sets the same flag, and when the erase runs is the unlock's.
        VaultSheet(onDismiss = { confirming = false }, title = "Erase after $n wrong attempts?") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                IconTile(VaultIcons.DeleteForever, Tone.ERROR, size = 40.dp)
                Text(autoWipeConfirmText(n), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(20.dp))
            DangerAction(
                "Turn on",
                {
                    confirming = false
                    onChange(settings.copy(autoWipe = true))
                },
            )
            QuietAction("Cancel", { confirming = false }, Modifier.fillMaxWidth())
        }
    }
}

/** What turning on the erase means (P5.4c), word for word as before. */
internal fun autoWipeConfirmText(n: Long): String =
    "If someone enters a wrong pattern or PIN $n times in a row, the vault and everything in it is " +
        "erased for good. Your recovery words cannot bring it back; only a backup can. With the waits " +
        "between attempts, $n tries take about 11 hours."

/**
 * What the fingerprint row shows when Settings opens (P15.1 behaviour 8): null when it is
 * hidden (the phone cannot, and it is off), else the switch. It reads the **install's**
 * state only (spec §3.4: the Keystore key exists), never the open area's, so every area
 * shows the same.
 */
internal fun fingerprintRowState(fingerprint: Fingerprint): Boolean? {
    val on = fingerprint.isOn()
    return if (!fingerprint.isAvailable() && !on) null else on
}
