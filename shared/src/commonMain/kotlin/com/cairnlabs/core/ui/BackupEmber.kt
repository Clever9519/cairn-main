package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/** What the one Backup page shows besides the automatic backup: the rows that were on the group page before it. */
@Immutable
class BackupPageMore internal constructor(
    /** The Recovery words row's state ([RecoveryWordsText.rowDetail]); null hides the row (a host that cannot show them). */
    internal val wordsState: String? = null,
    internal val reminderDays: Long = 0,
    /** Saves a new reminder choice. Null hides the row. */
    internal val onReminderDays: ((Long) -> Unit)? = null,
    internal val reminderFailed: Boolean = false,
    internal val onDismissReminderFailed: () -> Unit = {},
    /** Read again whenever the page is drawn anew. */
    internal val changes: () -> BackupChanges = { BackupChanges() },
    /** docs/PLAN_CLOUD_3.md, 3.14: the card above "Back up now", and the row at the top of "On Google Drive"; null: none. */
    internal val downloadCard: (@Composable () -> Unit)? = null,
    internal val downloadRow: (@Composable () -> Unit)? = null,
)

internal const val WHERE_LABEL = "Where to keep your backup"
internal const val WHEN_LABEL = "When"
internal const val ON_DRIVE_LABEL = "On Google Drive"
internal const val GETTING_BACK_LABEL = "Getting it back"

/** Said on the page itself, and again in full in the sheet its row opens. */
internal const val RESTORE_ELSEWHERE = "Restoring starts on the first page of a fresh Cairn, not here."

/** P36.8: Ember's one Backup page. What it draws is [backupParts]; what the ring says is [backupRing]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmberBackupPage(
    model: AutoBackupModel,
    now: () -> Long,
    onBack: () -> Unit,
    wordsSaved: Boolean,
    onWords: () -> Unit,
    more: BackupPageMore,
    syncView: DriveSyncView?,
    driveQuality: PhotoQuality?,
    notificationAskDone: Boolean,
    onNotificationAskDone: () -> Unit,
    onHeldDeletes: HeldDeletesActions,
    onDismissRevoked: () -> Unit,
    onDriveOff: () -> Unit,
    onFolderOff: () -> Unit,
    onRemoveOld: () -> Unit,
    onDevices: () -> Unit,
    onQuality: () -> Unit,
    onDriveBackups: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (!emberUi()) return
    val view = backupPageView(
        model, now(), wordsSaved,
        changes = more.changes(),
        sync = syncView,
        notificationAskDone = notificationAskDone,
        wordsRow = more.wordsState != null,
        qualityRow = driveQuality != null,
        driveListRow = onDriveBackups != null,
        reminderRow = more.onReminderDays != null,
        reminderFailed = more.reminderFailed,
    )
    val parts = backupParts(view)
    val free = !model.busy
    var choosingReminder by remember { mutableStateOf(false) }
    var restoreHow by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        TopAppBar(
            title = { Text(VaultGroup.BACKUP.title, style = Ember.type.screenTitle) },
            navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Ember.colors.bg, scrolledContainerColor = Ember.colors.bg),
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp)) {
                RingHead(view)
                if (BackupPart.SAVE_WORDS in parts) {
                    PrimaryAction(RecoveryWordsText.NEEDED_WRITE, onWords, Modifier.padding(top = 20.dp))
                    QuietAction(RecoveryWordsText.SAVE_FILE, onWords, Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                more.downloadCard?.let { Box(Modifier.padding(top = 16.dp)) { it() } }
                if (BackupPart.BACK_UP_NOW in parts) {
                    // P29.3: the button says a run is under way until every run it started has ended.
                    val label = if (model.backingUp) BACKING_UP else BACK_UP_NOW
                    val can = free && !model.backingUp
                    val place = Modifier.padding(top = if (BackupPart.SAVE_WORDS in parts) 4.dp else 20.dp).semantics { liveRegion = LiveRegionMode.Polite }
                    // One main button at a time: the words come first.
                    if (BackupPart.SAVE_WORDS in parts) TonalAction(label, model::backUpNow, place, enabled = can)
                    else PrimaryAction(label, model::backUpNow, place, enabled = can)
                }
                if (BackupPart.PHOTOS_ON_DRIVE in parts && driveQuality != null) {
                    PhotosOnDrive(driveQuality, enabled = free, onChange = onQuality)
                }
                // Between the ring and the switches, so that what a tap on a switch says is beside it.
                val paused = pauseToShow(view)
                if (paused != null || parts.any { it in NOTICES }) Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (paused != null) PausedCard(paused, RemovedPhoneWords.TITLE, RemovedPhoneWords.pageLine(paused), model::answer)
                    if (BackupPart.MESSAGE in parts) NoticeCard(view.message.orEmpty(), tone = Tone.ERROR, onDismiss = model::clearMessage)
                    if (BackupPart.NOTIFICATION_ASK in parts) NotificationAsk(model, onNotificationAskDone)
                    if (BackupPart.SYNC_NOTICES in parts) DriveSyncNotices(syncView, onHeldDeletes, onDismissRevoked)
                    if (BackupPart.GOOGLE_WAIT in parts) GoogleWait()
                }
                Section(WHERE_LABEL) {
                    DriveRow(model, now, wordsSaved, onDriveOff)
                    FolderRow(model, now, wordsSaved, onFolderOff)
                }
                if (BackupPart.BATTERY in parts) Box(Modifier.padding(top = 12.dp)) { BatteryCard(model) }
                Help(BACKUP_INTRO)
                Help(DRIVE_NOTE)
                if (BackupPart.HOW_OFTEN in parts) {
                    Section(WHEN_LABEL) {
                        HowOftenRow(view.state.interval, enabled = free, onPick = model::setInterval)
                        if (BackupPart.MOBILE_DATA in parts) MobileDataRow(model, VaultIcons.MobileCamera)
                    }
                }
                val downloadRow = more.downloadRow?.takeIf { view.state.drive?.deleting == false }
                val storage = showsGoogleStorage(view)
                if (storage || downloadRow != null || parts.any { it in ON_DRIVE }) {
                    Section(ON_DRIVE_LABEL) {
                        if (storage) GoogleStorage(model, now)
                        downloadRow?.invoke()
                        if (BackupPart.PHONES in parts) DevicesRow(syncView, enabled = free, onOpen = onDevices, icon = VaultIcons.MobileCamera)
                        if (BackupPart.QUALITY in parts && driveQuality != null) QualityRow(driveQuality, enabled = free, onOpen = onQuality, icon = VaultIcons.Image)
                        if (BackupPart.DRIVE_LIST in parts && onDriveBackups != null) DriveListRow(enabled = free, onOpen = onDriveBackups, icon = VaultIcons.Cloud)
                        if (BackupPart.OLD_BACKUP in parts) OldBackupRow(model, onRemove = onRemoveOld, icon = VaultIcons.RestartAlt)
                    }
                }
                Section(GETTING_BACK_LABEL) {
                    if (BackupPart.WORDS in parts) {
                        ListRow(
                            title = RecoveryWordsText.ROW_TITLE,
                            icon = VaultIcons.Key,
                            detail = RecoveryWordsText.NEEDED_QUIET,
                            value = more.wordsState,
                            valueTone = if (wordsSaved) Tone.NEUTRAL else Tone.WARN,
                            end = RowEnd.Chevron,
                            onClick = onWords,
                        )
                    }
                    SettingRow(VaultIcons.RestartAlt, SettingsWords.RESTORE_TITLE, "See how, step by step", onClick = { restoreHow = true })
                    if (BackupPart.REMINDER in parts) {
                        ListRow(
                            title = "Backup reminder",
                            icon = VaultIcons.Timer,
                            value = BackupReminder.choiceLabel(more.reminderDays),
                            end = RowEnd.Chevron,
                            onClick = { choosingReminder = true },
                        )
                    }
                }
                if (BackupPart.REMINDER_ERROR in parts) {
                    NoticeCard(REMINDER_NOT_CHANGED, tone = Tone.ERROR, onDismiss = more.onDismissReminderFailed, modifier = Modifier.padding(top = 12.dp))
                }
                Help(RESTORE_ELSEWHERE)
                Help(VaultGroup.BACKUP.intro)
            }
        }
    }
    if (choosingReminder && more.onReminderDays != null) {
        ReminderSheet(more.reminderDays, more.onReminderDays, onDismiss = { choosingReminder = false })
    }
    if (restoreHow) RestoreHowSheet { restoreHow = false }
}

private val NOTICES = setOf(BackupPart.MESSAGE, BackupPart.NOTIFICATION_ASK, BackupPart.SYNC_NOTICES, BackupPart.GOOGLE_WAIT)
private val ON_DRIVE = setOf(BackupPart.PHONES, BackupPart.QUALITY, BackupPart.DRIVE_LIST, BackupPart.OLD_BACKUP)

@Composable
private fun Section(label: String, rows: @Composable ColumnScope.() -> Unit) {
    GroupLabel(label)
    ListGroup(content = rows)
}

/** Help under a card, on the label's keyline. */
@Composable
private fun Help(text: String) {
    Text(text, style = Ember.type.help, color = Ember.colors.textTertiary, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp))
}

/** The ring with the cat in it, and what it says. The words tell all of it; the drawing is not read out. */
@Composable
private fun RingHead(view: BackupPageView) {
    val ring = backupRing(view)
    // The happy cat, once: this visit saw the page before the first backup, and now there is one.
    var sawNone by remember { mutableStateOf(false) }
    if (beforeFirstBackup(view)) LaunchedEffect(Unit) { sawNone = true }
    val c = Ember.colors
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_WINDOW
    val side = if (short) 148.dp else 196.dp
    val part by animateFloatAsState(ring.part, if (emberCalm()) EmberMotion.quick() else EmberMotion.ease(700), label = "ring")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(side), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
                val stroke = size.minDimension * 0.06f
                val at = Offset(stroke / 2, stroke / 2)
                val box = Size(size.width - stroke, size.height - stroke)
                drawArc(c.surface4, 0f, 360f, useCenter = false, topLeft = at, size = box, style = Stroke(stroke))
                if (part > 0f) drawArc(c.coral, -90f, 360f * part, useCenter = false, topLeft = at, size = box, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            val cat = Modifier.size(side * 0.8f)
            // On guard holds a shield with a tick, which says "safe" as plainly as a whole ring does: only when it is.
            if (ring.kind != RingKind.SAFE) Cat(CatPose.Mood(CatMood.CAREFUL), cat)
            else if (sawNone) Cat(CatPose.Mood(CatMood.SAVED), cat)
            else Cat(CatPose.Mood(CatMood.ON_GUARD), cat)
        }
        Text(
            ring.title,
            style = Ember.type.headline,
            color = c.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp, start = 8.dp, end = 8.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite },
        )
        if (ring.line.isNotEmpty()) {
            Text(ring.line, style = Ember.type.label, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, start = 8.dp, end = 8.dp))
        }
    }
}

/** Under this height the ring gives its room to the words. */
private val SHORT_WINDOW = 700.dp

/** How a backup is restored, as steps (the prototype's), then what it costs on this phone, as before the redesign. */
internal val RESTORE_STEPS: List<Pair<String, String?>> = listOf(
    "Install Cairn on the new phone" to null,
    "Tap \"I already have a backup\"" to "It is on the first page.",
    "Choose where your backup is" to "Google Drive, a backup folder, or a single .vault file.",
    "Enter that backup's 12 recovery words" to "Only they open it.",
    "Choose a new pattern or PIN" to "The backup then becomes the vault, and opens with it.",
)

@Composable
private fun RestoreHowSheet(onDismiss: () -> Unit) {
    val c = Ember.colors
    VaultSheet(onDismiss = onDismiss, title = SettingsWords.RESTORE_TITLE) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 4.dp)) {
            RESTORE_STEPS.forEachIndexed { i, (title, detail) ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(32.dp).background(c.tints.coral.container, CircleShape), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = Ember.type.label, color = c.tints.coral.content)
                    }
                    Column(Modifier.weight(1f).padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, style = Ember.type.rowTitle, color = c.textPrimary)
                        if (detail != null) Text(detail, style = Ember.type.meta, color = c.textSecondary)
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        NoticeCard("On this same phone?", tone = Tone.WARN, detail = SettingsWords.RESTORE_HERE)
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Got it", onDismiss)
    }
}
