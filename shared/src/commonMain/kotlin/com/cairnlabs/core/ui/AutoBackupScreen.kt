package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.driveStatusLine
import com.cairnlabs.core.backup.auto.folderStatusLine
import com.cairnlabs.core.backup.auto.intervalChoiceLabel
import com.cairnlabs.core.backup.auto.intervalLabel
import com.cairnlabs.core.backup.auto.maskAccount
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.cairnlabs.core.backup.auto.QualityQuestion

internal const val BACKUP_INTRO =
    "Copies new items to Google Drive or a folder you choose, soon after changes or on a schedule. Only what's new is copied. " +
        "The copy is encrypted: it opens only with your 12 words."

internal const val DRIVE_NOTE =
    "Drive backup uses the internet, only to reach your Google Drive, and only while it is on. " +
        "Your items are encrypted before they leave the phone; Google can't open them."

/** While Google's account screens are up. Rule 5 gives them up to 180 s before the vault locks. */
internal const val GOOGLE_WAIT_TITLE = "Waiting for Google"
internal const val GOOGLE_WAIT_DETAIL =
    "Sign in and allow access in Google's own screens. The vault stays open for up to 3 minutes while you do."

private const val POLL_MS = 2_000L

/** P35.26: the phone may stop the app while it uploads after closing. */
internal const val BATTERY_TITLE = "Backups may wait on this phone"
internal const val BATTERY_DETAIL =
    "Some phones stop apps that are closed. Allow Cairn to run in the background to finish backups."
internal const val BATTERY_ACTION = "Battery settings"

/** P27.7 (S17): the notice that replaces the permission prompt that used to come straight after the first destination. */
internal const val NOTIFICATION_ASK = "Get a notification if a backup fails?"
internal const val NOTIFICATION_ALLOW = "Allow"
internal const val NOTIFICATION_NOT_NOW = "Not now"

/**
 * The Automatic backup page (P10.7g). Reads [model] every 2 s while shown, for the
 * progress line. While [AutoBackupModel.busy], nothing that could start a second
 * folder pick is enabled. The look is the Backup board's (P21.8a).
 */
@Composable
fun AutoBackupScreen(
    model: AutoBackupModel,
    now: () -> Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** P19.5: the recovery words are saved; otherwise Drive and the folder cannot be turned on, and the page says why. */
    wordsSaved: Boolean = true,
    /** P19.5: opens Recovery words (after the pattern or PIN). */
    onWords: () -> Unit = {},
    /** P21.32: opens Backups on Google Drive; null where there is no such page. */
    onDriveBackups: (() -> Unit)? = null,
    /** P34.6, §26.10: how photos go to Drive; null while this vault is not syncing with a Drive set (no row). */
    driveQuality: com.cairnlabs.core.quality.PhotoQuality? = null,
    onDriveQuality: (com.cairnlabs.core.quality.PhotoQuality) -> Unit = {},
    /** P34.7: what the last Drive sync saw (phones, held deletes, an older app, removed); null before one. */
    syncView: com.cairnlabs.core.backup.auto.DriveSyncView? = null,
    onRemoveDevice: (com.cairnlabs.core.sync.DeviceView) -> Unit = {},
    onHeldDeletes: HeldDeletesActions = HeldDeletesActions(),
    onDismissRevoked: () -> Unit = {},
    /** P36.8: what Ember's one Backup page has besides (words, restore, reminder); the old look has it on Backup and recovery. */
    more: BackupPageMore = BackupPageMore(),
    /** P36.18: what "Photo quality on Drive" shows photos from; null with no open vault. */
    qualitySource: DriveQualitySource? = null,
    /** P36.18: takes Back while that page is open, and puts the backup page's own back when it leaves. */
    holdBack: @Composable (onBack: () -> Unit) -> Unit = {},
    /** P36.18: that page is black and under the bars, so their icons turn light. */
    onDarkPage: (Boolean) -> Unit = {},
) {
    var choosingQuality by remember { mutableStateOf(false) }
    var showingDevices by remember { mutableStateOf(false) }
    var confirmingOff by remember { mutableStateOf(false) }
    var confirmingDriveOff by remember { mutableStateOf(false) }
    var confirmingRemoveOld by remember { mutableStateOf(false) }
    // The poll ends with the page: the effect leaves composition with it.
    LaunchedEffect(model) {
        while (true) {
            model.refresh()
            delay(POLL_MS)
        }
    }
    DisposableEffect(model) {
        onDispose {
            model.clearMessage()
            model.forgetRequests()
            // P36.18: leaving the page with the question open is leaving it unanswered.
            model.leaveQuality()
        }
    }
    // P27.7 (S17): "Not now" and "Allow" hide the notice until the page is opened again. Nothing is stored.
    var notificationAskDone by remember { mutableStateOf(false) }
    val drive = model.state.drive
    // P36.18: "Photo quality on Drive" covers the page while something asks for the choice, or the owner changes it.
    val asked = model.askingQuality
    val use = when {
        asked == QualityQuestion.TURN_ON -> QualityUse.TURN_ON
        asked == QualityQuestion.BACK_UP_NOW -> QualityUse.BACK_UP_NOW
        choosingQuality && driveQuality != null -> QualityUse.CHANGE
        else -> null
    }
    val covering = use != null && qualitySource != null
    val beside = com.cairnlabs.core.ui.ember.emberPanes().side
    val darkPage = covering && !beside
    val currentOnDarkPage by rememberUpdatedState(onDarkPage)
    DisposableEffect(darkPage) {
        if (darkPage) currentOnDarkPage(true)
        onDispose { if (darkPage) currentOnDarkPage(false) }
    }
    Box(modifier, propagateMinConstraints = true) {
    // The page stays under it, so its place is kept; a screen reader does not reach it.
    val under = if (covering) Modifier.clearAndSetSemantics { } else Modifier
    if (emberUi()) {
        // P36.8: one page. Every question and sheet it opens is the one below, as in the old look.
        EmberBackupPage(
            model = model,
            now = now,
            onBack = onBack,
            wordsSaved = wordsSaved,
            onWords = onWords,
            more = more,
            syncView = syncView,
            driveQuality = driveQuality,
            notificationAskDone = notificationAskDone,
            onNotificationAskDone = { notificationAskDone = true },
            onHeldDeletes = onHeldDeletes,
            onDismissRevoked = onDismissRevoked,
            onDriveOff = { confirmingDriveOff = true },
            onFolderOff = { confirmingOff = true },
            onRemoveOld = { confirmingRemoveOld = true },
            onDevices = { showingDevices = true },
            onQuality = { choosingQuality = true },
            onDriveBackups = onDriveBackups,
            modifier = under,
        )
    } else {
        val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Column(
            under
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .nestedScroll(appBar.nestedScrollConnection),
        ) {
            LargeFlexibleTopAppBar(
                title = { Text("Automatic backup") },
                navigationIcon = { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } },
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        BACKUP_INTRO,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).arrive(0),
                    )
                    model.message?.let { NoticeCard(it, tone = Tone.ERROR, onDismiss = model::clearMessage) }
                    if (!notificationAskDone && model.showsNotificationAsk()) NotificationAsk(model) { notificationAskDone = true }
                    // P34.7: what the last Drive sync needs the owner for.
                    DriveSyncNotices(syncView, onHeldDeletes, onDismissRevoked)
                    // P19.5: every backup opens only with the 12 words.
                    WordsNeededBlock(wordsSaved, onWords, Modifier.arrive(0))
                    if (model.waitingForGoogle) GoogleWait()
                    ListGroup(Modifier.arrive(1)) {
                        DriveRow(model, now, wordsSaved, onOff = { confirmingDriveOff = true })
                        OldBackupRow(model, onRemove = { confirmingRemoveOld = true })
                        if (drive != null) {
                            MobileDataRow(model)
                            DevicesRow(syncView, enabled = !model.busy, onOpen = { showingDevices = true })
                            if (driveQuality != null) QualityRow(driveQuality, enabled = !model.busy, onOpen = { choosingQuality = true })
                            // P21.32: every backup on the account, to delete the old ones. Not while Drive is being turned off.
                            if (onDriveBackups != null && !drive.deleting) DriveListRow(enabled = !model.busy, onOpen = onDriveBackups)
                        }
                    }
                    if (model.showsBatteryLine) BatteryCard(model)
                    Text(
                        DRIVE_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).arrive(1),
                    )
                    ListGroup(Modifier.arrive(2)) {
                        FolderRow(model, now, wordsSaved, onOff = { confirmingOff = true })
                    }
                    // P26.4 (M3): nothing about timing or "Back up now" until a destination is on.
                    if (model.state.anyOn) {
                        HowOften(model.state.interval, enabled = !model.busy, onPick = model::setInterval, modifier = Modifier.arrive(3))
                        Spacer(Modifier.height(4.dp))
                        // P29.3: the button says a run is under way until every run it started has ended.
                        if (model.state.canBackUp) TonalAction(
                            if (model.backingUp) BACKING_UP else BACK_UP_NOW,
                            model::backUpNow,
                            Modifier.arrive(3).semantics { liveRegion = LiveRegionMode.Polite },
                            enabled = !model.busy && !model.backingUp,
                        )
                        if (driveQuality != null && drive != null) {
                            PhotosOnDrive(driveQuality, enabled = !model.busy, onChange = { choosingQuality = true })
                        }
                    }
                }
            }
        }
    }
    if (use != null && qualitySource != null) {
        DriveQualityScreen(
            qualitySource,
            use = use,
            current = driveQuality ?: model.driveQuality,
            enabled = !model.busy,
            onChoose = { quality ->
                choosingQuality = false
                if (use == QualityUse.CHANGE) onDriveQuality(quality) else model.chooseQuality(quality)
            },
            onLeave = { choosingQuality = false; model.leaveQuality() },
            holdBack = holdBack,
            beside = beside,
        )
    }
    }
    if (model.showingDriveNotice) {
        DriveNoticeSheet(
            onMobileData = model.state.driveOnMobileData,
            onContinue = model::confirmDriveNotice,
            onCancel = model::dismissDriveNotice,
        )
    }
    if (showingDevices && syncView != null) {
        DevicesSheet(syncView, onDismiss = { showingDevices = false }, onRemove = { d -> showingDevices = false; onRemoveDevice(d) })
    }
    if (confirmingDriveOff) {
        DriveOffDialog(
            deleting = drive?.deleting == true,
            onTurnOff = { alsoDelete -> confirmingDriveOff = false; model.turnDriveOff(alsoDelete) },
            onCancel = { confirmingDriveOff = false },
        )
    }
    if (confirmingRemoveOld) {
        VaultDialog(
            title = "Remove the old backup?",
            onDismiss = { confirmingRemoveOld = false },
            confirm = DialogAction("Remove", { confirmingRemoveOld = false; model.removeOldBackup() }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirmingRemoveOld = false }),
            text = "It is deleted from Google Drive. The new backup stays.",
            icon = VaultIcons.Encrypted,
            tone = Tone.ERROR,
        )
    }
    if (confirmingOff) {
        VaultDialog(
            title = "Turn off automatic backup?",
            onDismiss = { confirmingOff = false },
            confirm = DialogAction("Turn off", { confirmingOff = false; model.turnFolderOff() }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirmingOff = false }),
            text = "The copy already in the folder stays there.",
            icon = VaultIcons.Folder,
            tone = Tone.ERROR,
        )
    }
}

/** The Google Drive switch, with the account and where its backup stands. */
@Composable
internal fun DriveRow(model: AutoBackupModel, now: () -> Long, wordsSaved: Boolean, onOff: () -> Unit) {
    val drive = model.state.drive
    val paused = drive != null && model.paused
    SwitchRow(
        icon = VaultIcons.Cloud,
        title = "Back up to Google Drive",
        detail = if (paused) maskAccount(drive.account) else if (drive != null) {
            "${maskAccount(drive.account)}\n${model.requestedLine(DestinationKind.DRIVE) ?: driveStatusLine(drive, now(), model.copying(DestinationKind.DRIVE), model.driveStanding)}"
        } else {
            "Off"
        },
        // In place of the count, and of a reason: nothing goes to Drive before the answer.
        waits = if (paused) RemovedPhoneWords.ROW else null,
        checked = drive != null,
        // While a copy is being deleted the switch still works: turning it off then gives the delete up.
        // P19.5: it can be turned off any time, but on only once the words are saved.
        enabled = !model.busy && (wordsSaved || drive != null),
        // A tap on the row, not the switch, when Google has to be signed in to again.
        onRowClick = if (model.driveNeedsSignIn) ({ model.signInAgain() }) else null,
        onCheckedChange = { want -> if (want) model.turnDriveOn() else onOff() },
    )
}

/** The folder switch, with the folder's name and where its backup stands. */
@Composable
internal fun FolderRow(model: AutoBackupModel, now: () -> Long, wordsSaved: Boolean, onOff: () -> Unit) {
    val folder = model.state.folder
    val copying = model.copying(DestinationKind.FOLDER)
    val unreachable = folder?.lastProblem == Problem.UNREACHABLE && copying == null
    SwitchRow(
        icon = VaultIcons.Folder,
        title = "Back up to a folder",
        detail = if (folder != null) {
            "${folder.label}\n${model.requestedLine(DestinationKind.FOLDER) ?: folderStatusLine(folder, now(), copying)}"
        } else {
            "Off"
        },
        checked = folder != null,
        enabled = !model.busy && (wordsSaved || folder != null),
        // A tap on the row, not the switch, when the folder is gone: choose it again.
        onRowClick = if (unreachable) ({ model.chooseFolderAgain() }) else null,
        onCheckedChange = { want -> if (want) model.turnFolderOn() else onOff() },
    )
}

/**
 * P10.9: the backup from before a restore, once the new one is complete or Drive is full. No button while it is being
 * removed, or while busy.
 */
@Composable
internal fun OldBackupRow(model: AutoBackupModel, onRemove: () -> Unit, icon: ImageVector? = null) {
    val detail = model.oldBackupDetail ?: return
    ListRow(
        title = "Your backup from before the restore is still on Google Drive.",
        icon = icon,
        detail = detail,
        end = if (model.canRemoveOldBackup && !model.busy) RowEnd.Action("Remove", onRemove) else RowEnd.None,
    )
}

@Composable
internal fun MobileDataRow(model: AutoBackupModel, icon: ImageVector = VaultIcons.Settings) {
    SwitchRow(
        icon = icon,
        title = "Use mobile data",
        detail = if (model.state.driveOnMobileData) {
            "On: Google Drive backup also uses mobile data."
        } else {
            "Off: Google Drive backup waits for Wi-Fi."
        },
        checked = model.state.driveOnMobileData,
        enabled = !model.busy,
        onCheckedChange = { model.setDriveOnMobileData(it) },
    )
}

@Composable
internal fun QualityRow(quality: com.cairnlabs.core.quality.PhotoQuality, enabled: Boolean, onOpen: () -> Unit, icon: ImageVector? = null) {
    ListRow(
        title = "Photo quality on Drive",
        icon = icon,
        detail = QUALITY_ROW_DETAIL,
        value = quality.label,
        end = RowEnd.Chevron,
        enabled = enabled,
        onClick = onOpen,
    )
}

@Composable
internal fun DriveListRow(enabled: Boolean, onOpen: () -> Unit, icon: ImageVector? = null) {
    ListRow(title = DRIVE_BACKUPS_TITLE, icon = icon, detail = DRIVE_BACKUPS_ROW_DETAIL, end = RowEnd.Chevron, enabled = enabled, onClick = onOpen)
}

/** P27.7 (S17). [onDone] hides it until the page is opened again. */
@Composable
internal fun NotificationAsk(model: AutoBackupModel, onDone: () -> Unit) {
    NoticeCard(
        NOTIFICATION_ASK,
        tone = Tone.NEUTRAL,
        icon = VaultIcons.Info,
        action = {
            Row {
                VaultTextButton(onClick = { onDone(); model.allowNotifications() }) { Text(NOTIFICATION_ALLOW) }
                VaultTextButton(onClick = onDone) { Text(NOTIFICATION_NOT_NOW) }
            }
        },
    )
}

/** P35.26: the button is under the words, so it fits a small phone and large text. */
@Composable
internal fun BatteryCard(model: AutoBackupModel) {
    NoticeCard(
        BATTERY_TITLE,
        tone = Tone.NEUTRAL,
        detail = BATTERY_DETAIL,
        action = { VaultTextButton(onClick = model::openBatterySettings) { Text(BATTERY_ACTION) } },
    )
}

/** Google's account screens are up, or about to be: what is happening, and how long the vault waits. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GoogleWait() {
    Surface(
        // Ember: a banner on surface3, as every other notice on the page.
        color = if (emberUi()) Ember.colors.surface3 else MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BusyIndicator(Modifier.size(40.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(GOOGLE_WAIT_TITLE, style = MaterialTheme.typography.titleSmall)
                Text(GOOGLE_WAIT_DETAIL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * What "How often" offers (P29.2, reverses P26.4 M3): After changes, Daily, Weekly, Never. Monthly is no longer
 * offered; a vault that saved it keeps showing it until another is picked.
 */
internal val HOW_OFTEN_CHOICES: List<BackupInterval> =
    listOf(BackupInterval.AFTER_CHANGES, BackupInterval.DAILY, BackupInterval.WEEKLY, BackupInterval.NEVER)

/** P29.2: what After changes does, above the choices. */
internal const val HOW_OFTEN_BODY =
    "After changes backs up soon after the vault locks with new items. Google Drive waits for Wi-Fi unless mobile data is on."

/**
 * "How often": a row with its value that opens the one radio sheet (P26.4, M2), which saves on tap. A vault that had
 * "Never" saved keeps showing it (the app never changes what was chosen) until another is picked.
 */
@Composable
private fun HowOften(current: BackupInterval, enabled: Boolean, onPick: (BackupInterval) -> Unit, modifier: Modifier = Modifier) {
    ListGroup(modifier) { HowOftenRow(current, enabled, onPick) }
}

@Composable
internal fun HowOftenRow(current: BackupInterval, enabled: Boolean, onPick: (BackupInterval) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    ListRow(
        title = "How often",
        icon = VaultIcons.Timer,
        value = intervalLabel(current),
        end = RowEnd.Chevron,
        enabled = enabled,
        onClick = { choosing = true },
    )
    if (choosing) {
        ChoiceSheet(
            title = "How often",
            options = HOW_OFTEN_CHOICES.map { it to intervalChoiceLabel(it) },
            current = current,
            onChoose = onPick,
            onDismiss = { choosing = false },
            body = HOW_OFTEN_BODY,
        )
    }
}

/** Under the chips: only "Never" needs more than its name. */
internal fun intervalNote(interval: BackupInterval): String? =
    if (interval == BackupInterval.NEVER) intervalChoiceLabel(interval) else null

/** The notice before the first Google sign-in (P10.8g): it explains, so it is a sheet. */
@Composable
private fun DriveNoticeSheet(onMobileData: Boolean, onContinue: () -> Unit, onCancel: () -> Unit) {
    VaultSheet(onDismiss = onCancel, title = "Back up to Google Drive?") {
        Text(
            DRIVE_NOTE,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 14.dp),
        )
        ListGroup {
            ListRow("Sealed here, stored there", icon = VaultIcons.Encrypted, detail = "The copy opens only with your 12 words.")
            ListRow("When it uploads", icon = VaultIcons.Timer, detail = driveNetworkLine(onMobileData))
        }
        Spacer(Modifier.height(18.dp))
        PrimaryAction("Continue", onContinue)
        QuietAction("Cancel", onCancel, Modifier.fillMaxWidth())
    }
}

internal fun driveNetworkLine(onMobileData: Boolean): String =
    if (onMobileData) "On Wi-Fi and on mobile data, as you chose." else "On Wi-Fi only, unless you allow mobile data."

/** P35.16: under the ticked box. Any phone that still syncs puts the set back (`SetSync.push`). */
internal const val DELETE_FOR_EVERY_PHONE =
    "This deletes the backup for every phone using it. Other phones still using it will upload it again when they next sync."

/**
 * Turning Google Drive backup off: the copy on Drive stays unless the owner ticks the box (P10.8 decision 9).
 * While a delete is already under way ([deleting]) there is no box: turning off gives that delete up.
 */
@Composable
private fun DriveOffDialog(deleting: Boolean, onTurnOff: (alsoDelete: Boolean) -> Unit, onCancel: () -> Unit) {
    var alsoDelete by remember { mutableStateOf(false) }
    VaultDialog(
        title = "Turn off Google Drive backup?",
        onDismiss = onCancel,
        confirm = DialogAction("Turn off", { onTurnOff(alsoDelete && !deleting) }, DialogStyle.DANGER),
        dismiss = DialogAction("Cancel", onCancel),
        text = "The backup already on Google Drive stays there unless you delete it.",
        icon = VaultIcons.Encrypted,
        tone = Tone.ERROR,
        // A delete already under way cannot be asked for again; turning off here gives it up.
        content = if (deleting) {
            null
        } else {
            {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(alsoDelete, role = Role.Checkbox) { alsoDelete = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (emberUi()) EmberTickBox(alsoDelete) else Checkbox(checked = alsoDelete, onCheckedChange = null)
                    Text("Also delete the backup from Google Drive", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Start)
                }
                // Last in the dialog's scrolling body: nothing above it moves, and at the largest text it scrolls.
                if (alsoDelete) {
                    Text(
                        DELETE_FOR_EVERY_PHONE,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
    )
}

/** P34.6: under the photo quality row. */
internal const val QUALITY_ROW_DETAIL = "Videos and other files always go as they are."

/** P36.18: under "Back up now" while Drive is on: the level in use. How far the backup is stands in the ring and the Drive row. */
@Composable
internal fun PhotosOnDrive(quality: com.cairnlabs.core.quality.PhotoQuality, enabled: Boolean, onChange: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        FlowRow(horizontalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(photosOnDriveLine(quality), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            VaultTextButton(
                onClick = onChange,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Change photo quality on Drive" },
            ) { Text("Change") }
        }
    }
}

internal fun photosOnDriveLine(quality: com.cairnlabs.core.quality.PhotoQuality): String = "Photos on Drive: ${quality.label}"
