package com.cairnlabs.core.ui

import androidx.compose.ui.layout.layout
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.VAULT_APP_NAME
import com.cairnlabs.core.backup.RestoreError
import com.cairnlabs.core.backup.RestoreFlow
import com.cairnlabs.core.backup.RestoreStep
import com.cairnlabs.core.engine.upgrade.RestoreResultV2
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.tabular

/**
 * Backup export (P10.1): what a backup is, the button that opens the system
 * file picker, the progress while it is written and checked, and the result.
 * All state lives in [model]. The look is the Backup board's (P21.8a): while the
 * file is being written or checked there is no top bar, only the button that stops it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
/** "3 KB", "12.4 MB", "2.31 GB". */
internal fun sizeText(bytes: Long): String = when {
    bytes < 1024L * 1024 -> "${(bytes + 1023) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "${bytes * 10 / (1024 * 1024) / 10}.${bytes * 10 / (1024 * 1024) % 10} MB"
    else -> {
        val hundredths = bytes * 100 / (1024L * 1024 * 1024)
        "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')} GB"
    }
}

/**
 * Restore from a backup on first run (P10.2). Each step arrives; the one
 * before is gone at once, so a pad or the typed words never linger.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RestoreScreen(
    flow: RestoreFlow,
    background: BackgroundSignal,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    /** Milliseconds since the epoch, for "Last upload today" on the Drive backups (P10.9). */
    now: () -> Long = { 0L },
    /** docs/PLAN_CLOUD_3.md, 3.13: what was chosen at [RestoreStep.CHOOSE_WHAT], true where files are to come; null: the restore is at its start. */
    onChose: (Boolean?) -> Unit = {},
    cloudItems: Boolean = com.cairnlabs.core.backup.auto.CLOUD_ITEMS,
) {
    StepColumn(modifier) {
        // P21.4 (Onboarding v3's restore path): find the backup, the words, a pattern or PIN, bringing it back.
        restoreStepPlace(flow.step)?.let { StepBar(it) }
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) RestoreStep.ENTER else flow.step) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    RestoreStep.START -> {
                        LaunchedEffect(Unit) { onChose(null) }
                        // P27.6 (S19): the title says what this is; "Welcome back." is the line under it.
                        StepPage(VaultIcons.Shield, RESTORE_TITLE, top = 24.dp, barred = true, gap = 12.dp, actions = { QuietAction("Back", onCancel) }) {
                            StepWords(RESTORE_WELCOME)
                            flow.error?.let {
                                NoticeCard(restoreErrorText(it, flow.neededBytes, flow.availableBytes), tone = Tone.ERROR, modifier = Modifier.padding(bottom = 12.dp))
                            }
                            StepWords(RESTORE_START_TEXT)
                            Spacer(Modifier.height(12.dp))
                            StepLabel(RESTORE_WHERE)
                            // P27.6 (S19): the two usual places first; a single file is the odd one out, under "Other".
                            ListGroup {
                                ListRow(RESTORE_FOLDER, icon = VaultIcons.Folder, detail = RESTORE_FOLDER_DETAIL, end = RowEnd.Chevron, onClick = flow::chooseFolder)
                                if (flow.canRestoreFromDrive) {
                                    ListRow("Google Drive", icon = VaultIcons.Cloud, detail = "The account it was backed up to", end = RowEnd.Chevron, onClick = flow::chooseDrive)
                                }
                            }
                            StepLabel(RESTORE_OTHER, top = 12.dp)
                            ListGroup {
                                ListRow(RESTORE_FILE, icon = VaultIcons.Description, end = RowEnd.Chevron, onClick = flow::chooseFile)
                            }
                        }
                    }
                    RestoreStep.NEEDS_SCREEN_LOCK -> {
                        StepPage(VaultIcons.Lock, "Set a screen lock first", actions = {
                            PrimaryAction("Open settings", flow::openScreenLockSettings)
                            QuietAction("I've set one, continue", flow::chooseAgain)
                            QuietAction("Back", onCancel)
                        }) {
                            StepWords(
                                "Your vault's key is kept in this phone's secure hardware, which relies on the phone's own screen lock. " +
                                    "Set a PIN, pattern or password for the phone, then come back.",
                            )
                        }
                    }
                    RestoreStep.OPENING -> Creating(if (flow.fromDrive) "Looking for backups on Google Drive…" else RESTORE_OPENING)
                    RestoreStep.CHOOSE_SET -> {
                        StepPage(null, "Choose a backup", top = 16.dp, barred = true, gap = 8.dp, actions = { QuietAction("Back", flow::backToStart) }) {
                            StepWords("This Google account has more than one backup. The newest is first.")
                            Spacer(Modifier.height(12.dp))
                            val at = now()
                            ListGroup {
                                flow.driveSets.forEachIndexed { i, set ->
                                    ListRow(
                                        driveSetText(set.lastUploadAt, set.bytes, at),
                                        icon = VaultIcons.Shield,
                                        value = if (i == 0) "Latest" else null,
                                        // Ember keeps orange for what makes something new.
                                        valueTone = if (emberUi()) Tone.NEUTRAL else Tone.INFO,
                                        end = RowEnd.Chevron,
                                        onClick = { flow.chooseSet(set) },
                                    )
                                }
                            }
                        }
                    }
                    RestoreStep.OFFER_COPY -> {
                        StepPage(VaultIcons.Info, RESTORE_COPY_TITLE, barred = true, actions = {
                            PrimaryAction(RESTORE_COPY, flow::copyToPhone)
                            QuietAction(RESTORE_CHOOSE_ANOTHER, flow::declineCopy)
                        }) { StepWords(RESTORE_COPY_OFFER) }
                    }
                    RestoreStep.COPYING -> {
                        Spacer(Modifier.height(72.dp))
                        Title(RESTORE_COPYING)
                        if (flow.copyProgress >= 0f) {
                            val progress by animateFloatAsState(flow.copyProgress, VaultMotion.progress(), label = "copy")
                            WavyBar(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
                        } else {
                            BusyIndicator(Modifier.padding(vertical = 16.dp).size(56.dp))
                        }
                        Body(RESTORE_COPYING_BODY)
                    }
                    RestoreStep.OTHER_PHONES -> {
                        StepPage(null, "Are you still using another phone with this backup?", top = 16.dp, barred = true, gap = 8.dp, actions = { QuietAction("Back", { flow.back() }) }) {
                            Spacer(Modifier.height(if (emberUi()) 10.dp else 20.dp))
                            ListGroup {
                                ListRow(
                                    "Yes, keep both in step",
                                    detail = if (cloudItems) WhatText.KEEP_BOTH_LINE else "This phone joins the backup. Photos and changes show up on both phones.",
                                    end = RowEnd.Chevron,
                                    onClick = { flow.chooseReplaceOthers(false) },
                                )
                                ListRow(
                                    "No, use only this phone",
                                    detail = "Any other phone stops backing up and keeps what it has.",
                                    end = RowEnd.Chevron,
                                    onClick = { flow.chooseReplaceOthers(true) },
                                )
                            }
                        }
                    }
                    RestoreStep.PHRASE -> {
                        val reading = flow.readingLists && cloudItems
                        if (reading) ReadingBackup { flow.back() }
                        // The pad stays composed and is only not placed, so wrong words are still there to put right.
                        Column(
                            Modifier.layout { measurable, constraints ->
                                val placed = measurable.measure(constraints)
                                if (reading) layout(0, 0) {} else layout(placed.width, placed.height) { placed.place(0, 0) }
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            EntryTitle(RESTORE_WORDS_TITLE)
                            if (flow.newestOfSeveral) EntryBody(RESTORE_NEWEST)
                            flow.chosenSet?.let { EntryBody(driveDownloadText(it.bytes)) }
                            when (val e = flow.error) {
                                RestoreError.INVALID_PHRASE, RestoreError.WRONG_PHRASE ->
                                    NoticeCard(restoreErrorText(e, 0, 0), tone = Tone.ERROR, modifier = Modifier.padding(bottom = 12.dp))
                                else -> EntryBody(RESTORE_WORDS_BODY)
                            }
                            TwelveWordEntry(
                                wrong = emptySet(),
                                submitLabel = "Continue",
                                onSubmit = flow::phraseEntered,
                                onCancel = { if (!flow.back()) onCancel() },
                                shakeOn = flow.error?.takeIf { it == RestoreError.INVALID_PHRASE || it == RestoreError.WRONG_PHRASE },
                                busy = flow.checking,
                            )
                        }
                    }
                    // P27.2 (S13): CHOOSE_KIND is never entered; the PIN pad comes first.
                    // Only with the switch for cloud items on (CLOUD_ITEMS).
                    RestoreStep.CHOOSE_WHAT -> flow.whatToFetch?.let { ask ->
                        WhatToFetchPage(ask, { coming -> onChose(coming); flow.chosen() }, { flow.back() })
                    }
                    RestoreStep.CHOOSE_KIND, RestoreStep.ENTER, RestoreStep.WARNINGS -> EnterSecret(flow, background, confirming = false, purpose = SecretPurpose.RESTORE)
                    RestoreStep.CONFIRM -> EnterSecret(flow, background, confirming = true, purpose = SecretPurpose.RESTORE)
                    RestoreStep.RESTORING -> {
                        Spacer(Modifier.height(56.dp))
                        if (flow.totalItems > 0) {
                            val progress by animateFloatAsState(
                                flow.restoredItems.toFloat() / flow.totalItems,
                                VaultMotion.progress(),
                                label = "restore",
                            )
                            ProgressRing({ progress }, label = restorePercent(flow.restoredItems, flow.totalItems))
                            Spacer(Modifier.height(20.dp))
                            Title(RESTORING_TITLE)
                            Body(restoringCount(flow.restoredItems, flow.totalItems))
                        } else {
                            Title(RESTORING_TITLE)
                            BusyIndicator(Modifier.padding(vertical = 16.dp).size(56.dp))
                        }
                        Body(RESTORING_BODY)
                        // The board's pill (P21.33): the new pattern or PIN was set before the restore began.
                        Spacer(Modifier.height(16.dp))
                        ProofChip(keySetText(flow.choice.kind), VaultIcons.Check)
                    }
                    RestoreStep.CONSENT -> {
                        StepPage(VaultIcons.Warning, RESTORE_CONSENT_TITLE, Tone.ERROR, barred = true, actions = {
                            PrimaryAction(RESTORE_THE_REST, flow::agreeToPartial)
                            QuietAction("Cancel", onCancel)
                        }) { StepWords(restoreConsentText(flow.unreadableItems, flow.missingThumbnails, flow.fileVerified)) }
                    }
                    RestoreStep.FAILED -> {
                        StepPage(VaultIcons.Error, RESTORE_FAILED_TITLE, Tone.ERROR, actions = {
                            if (flow.canRetry) PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
                            QuietAction("Back", onCancel)
                        }) { StepWords(restoreErrorText(flow.error ?: RestoreError.FAILED, flow.neededBytes, flow.availableBytes)) }
                    }
                }
            }
        }
    }
}

/** Where a restore is, for its step bar: finding the backup, the words, a PIN or pattern; bringing it back keeps the full bar (P21.4, P27.1 S12: only screens the owner sees count). */
internal fun restoreStepPlace(step: RestoreStep): StepPlace? = when (step) {
    RestoreStep.START, RestoreStep.OPENING, RestoreStep.CHOOSE_SET, RestoreStep.OFFER_COPY, RestoreStep.COPYING,
    RestoreStep.OTHER_PHONES,
    -> StepPlace(0, 3)
    RestoreStep.PHRASE -> StepPlace(1, 3)
    RestoreStep.CHOOSE_WHAT, RestoreStep.CHOOSE_KIND, RestoreStep.ENTER, RestoreStep.WARNINGS, RestoreStep.CONFIRM -> StepPlace(2, 3)
    RestoreStep.RESTORING, RestoreStep.CONSENT -> StepPlace(2, 3)
    RestoreStep.NEEDS_SCREEN_LOCK, RestoreStep.FAILED -> null
}

/** A Drive backup's row on "Choose a backup" (P10.9): "Last upload today · 2.40 GB". */
internal fun driveSetText(lastUploadAt: Long, bytes: Long, now: Long): String = lastUploadText(lastUploadAt, now) + " · " + sizeText(bytes)

/** "Last upload today", "yesterday", "12 days ago", as the reminder's day words; "Last upload unknown" when Drive's time could not be read. */
internal fun lastUploadText(lastUploadAt: Long, now: Long): String =
    if (lastUploadAt == 0L) "Last upload unknown" else com.cairnlabs.core.backup.BackupReminder.lastBackupText(lastUploadAt, now).replaceFirst("Last backup", "Last upload")

/** Above the phrase field when the backup is on Drive (P10.9). */
internal fun driveDownloadText(bytes: Long): String = "This downloads ${sizeText(bytes)} from Google Drive. Use Wi-Fi if you can."

/** What a restore brought back, by kind (P21.33), for "Everything's back.". Counts only, never names. */
class RestoredSummary(
    val photosAndVideos: Int,
    val files: Int,
    val audio: Int,
    val notes: Int,
    val skipped: Int,
    /** P12.3b K8: when the backup was made; 0 when not known (a v1 backup). */
    val backupCreatedAt: Long = 0,
    /** [RESTORED_NOT_ALL_READ] is to be said. */
    val notAllRead: Boolean = false,
    /** The area that was restored: a warning still unread at a lock is said there and nowhere else. */
    val area: Int = 0,
) {
    /** [OTHER_PHONE_STAYS] is to be said. */
    var otherPhoneStays: Boolean = false
}

/** Counts the restored vault's items by kind (P21.33). */
internal fun restoredSummary(vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2, skipped: Int, backupCreatedAt: Long = 0, notAllRead: Boolean = false): RestoredSummary {
    val items = runCatching { vault.items }.getOrDefault(emptyList())
    fun count(vararg types: Long) = items.count { it.mediaType in types }
    return RestoredSummary(
        photosAndVideos = count(com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO),
        files = count(com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE),
        audio = count(com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO),
        notes = count(com.cairnlabs.core.format.v2.ItemV2.MEDIA_NOTE),
        skipped = skipped,
        backupCreatedAt = backupCreatedAt,
        notAllRead = notAllRead,
        area = vault.area,
    )
}

/**
 * After a restore (Onboarding v3 "Everything's back.", P21.33): a tick, how many of each kind came back, and that the
 * fingerprint is off until turned on again. The vault is open behind it; "Open my vault" goes in.
 */
@Composable
fun RestoredScreen(
    summary: RestoredSummary,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    /** P27.6 (S15): opens the vault on Unlock and lock. Null: the fingerprint line stays plain text. */
    onTurnOnFingerprint: (() -> Unit)? = null,
    /** P27.6 (S15, F6): opens the vault on Automatic backup. Null: no button. */
    onSetUpBackups: (() -> Unit)? = null,
    /** P27.8: the unlock kind, so a pattern vault reads "duress pattern" (P21.11, T5). */
    unlockKind: com.cairnlabs.core.unlock.UnlockKind? = null,
) {
    StepColumn(modifier, actions = { PrimaryAction(RESTORED_OPEN, onOpen) }) {
        val ember = emberUi()
        val from = summary.backupCreatedAt.takeIf { it > 0 }?.let { restoredFrom(formatDate(it)) }
        val counted = listOfNotNull(from, restoredChecked(summary.skipped, summary.notAllRead)).joinToString(" ")
        if (ember) {
            Column(Modifier.arrive()) {
                StepHead(VaultIcons.CheckCircle, RESTORED_TITLE, Tone.OK)
                StepWords(counted)
            }
        } else {
            Spacer(Modifier.height(40.dp))
            HeroIcon(VaultIcons.CheckCircle, modifier = Modifier.arrive())
            Spacer(Modifier.height(24.dp))
            Title(RESTORED_TITLE, Modifier.arrive(1))
            Body(counted, modifier = Modifier.arrive(1))
        }
        Spacer(Modifier.height(12.dp))
        androidx.compose.material3.Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
            border = if (ember) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().arrive(2),
        ) {
            Column {
                val rows = restoredRows(summary)
                if (rows.isEmpty()) {
                    Text(RESTORED_EMPTY, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
                }
                for ((label, n) in rows) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(n.toString(), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        if (summary.notAllRead) {
            NoticeCard(RESTORED_NOT_ALL_READ, tone = Tone.WARN, icon = VaultIcons.Info, modifier = Modifier.padding(top = 12.dp).arrive(3))
        }
        if (summary.otherPhoneStays) {
            NoticeCard(OTHER_PHONE_STAYS, tone = Tone.WARN, icon = VaultIcons.Info, modifier = Modifier.padding(top = 12.dp).arrive(3))
        }
        // P27.6 (S2): always, so it never says whether there was a decoy or a duress PIN.
        NoticeCard(com.cairnlabs.core.protection.duressWording(RESTORED_NOT_IN_BACKUPS, unlockKind), tone = Tone.NEUTRAL, icon = VaultIcons.Info, modifier = Modifier.padding(top = 12.dp).arrive(3))
        if (onTurnOnFingerprint != null) {
            NoticeCard(
                RESTORED_FINGERPRINT_OFF,
                tone = Tone.WARN,
                icon = VaultIcons.Info,
                modifier = Modifier.padding(top = 12.dp).arrive(3),
                action = { VaultTextButton(onClick = onTurnOnFingerprint) { Text(RESTORED_TURN_ON_FINGERPRINT) } },
            )
        } else {
            NoticeCard(RESTORED_FINGERPRINT, tone = Tone.WARN, icon = VaultIcons.Info, modifier = Modifier.padding(top = 12.dp).arrive(3))
        }
        if (onSetUpBackups != null) {
            QuietAction(RESTORED_SET_UP_BACKUPS, onSetUpBackups, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}
