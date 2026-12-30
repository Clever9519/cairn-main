package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.EmberBarButtons
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.drive.DriveBackupKind
import com.cairnlabs.core.backup.drive.DriveBackupRow
import com.cairnlabs.core.backup.drive.DriveBackupsModel
import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

internal const val DRIVE_BACKUPS_TITLE = "Backups on Google Drive"
internal const val DRIVE_BACKUPS_ROW_DETAIL = "See and delete the backups this app keeps on your Google account"
internal const val DRIVE_BACKUPS_INTRO =
    "Every backup this app keeps on your Google account. Google Drive does not show them: they are in the app's own " +
        "hidden space. Each opens only with its own 12 words, so the app can't tell whose each one is."
internal const val DRIVE_BACKUPS_ANOTHER_PHONE =
    "If another phone backs up to this Google account, its backup is in this list too. Deleting it leaves that phone without a backup until it backs up again."
internal const val DELETE_ALL_OTHERS = "Delete all except this vault's"

/** The title of a backup's row. */
internal fun driveBackupTitle(row: DriveBackupRow): String = when (row.kind) {
    DriveBackupKind.THIS_VAULT -> "This vault's backup"
    DriveBackupKind.BEFORE_RESTORE -> "From before the restore"
    DriveBackupKind.BEING_DELETED -> "Being deleted"
    DriveBackupKind.OTHER -> "Another backup"
}

/** Its date and size; a set with no head is a cut-off one. */
internal fun driveBackupDetail(row: DriveBackupRow, now: Long): String =
    if (row.summary.lastUploadAt == 0L) "Incomplete · ${sizeText(row.summary.bytes)}" else driveSetText(row.summary.lastUploadAt, row.summary.bytes, now)

internal fun driveBackupsProblemText(problem: DriveBackupsProblem): String = when (problem) {
    DriveBackupsProblem.UNREACHABLE -> "Google Drive could not be reached. Check the connection and try again. Nothing was deleted that the list does not show as gone."
    DriveBackupsProblem.SIGNED_OUT -> "Google needs you to sign in again. Use the Google Drive row on the automatic backup page, then try again."
    DriveBackupsProblem.FAILED -> "Something went wrong. Try again."
}

/** P21.32: the backups this app keeps on the Google account, each deleted only after a question. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DriveBackupsScreen(model: DriveBackupsModel, now: () -> Long, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var confirming by remember { mutableStateOf<DriveBackupRow?>(null) }
    var confirmingAll by remember { mutableStateOf(false) }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .nestedScroll(appBar.nestedScrollConnection),
    ) {
        LargeFlexibleTopAppBar(
            title = { Text(DRIVE_BACKUPS_TITLE) },
            navigationIcon = { EmberBarButtons { VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") } }},
            scrollBehavior = appBar,
            colors = if (emberUi()) {
                // Ember: the title sits on the canvas; no fill when the page scrolls under it.
                TopAppBarDefaults.topAppBarColors(containerColor = Ember.colors.bg, scrolledContainerColor = Ember.colors.bg)
            } else {
                TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                )
            },
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    DRIVE_BACKUPS_INTRO,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
                model.problem?.let { p ->
                    NoticeCard(driveBackupsProblemText(p), tone = Tone.ERROR, action = { VaultTextButton(onClick = model::load) { Text("Try again") } })
                }
                if (!model.loaded && model.busy) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) { BusyIndicator(Modifier.size(56.dp)) }
                }
                if (model.loaded) {
                    if (model.rows.isEmpty()) {
                        NoticeCard("No backups on this Google account.", tone = Tone.NEUTRAL)
                    } else {
                        ListGroup {
                            for (row in model.rows) {
                                ListRow(
                                    title = driveBackupTitle(row),
                                    icon = VaultIcons.Encrypted,
                                    tone = if (row.kind == DriveBackupKind.THIS_VAULT) Tone.OK else Tone.NEUTRAL,
                                    detail = driveBackupDetail(row, now()),
                                    end = if (row.canDelete) RowEnd.Action("Delete", { confirming = row }, enabled = !model.busy) else RowEnd.None,
                                )
                            }
                        }
                    }
                    Text(
                        DRIVE_BACKUPS_ANOTHER_PHONE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    if (model.rows.count { it.canDelete } > 1) {
                        TonalAction(DELETE_ALL_OTHERS, { confirmingAll = true }, enabled = !model.busy)
                    }
                    if (model.busy) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BusyIndicator(Modifier.size(40.dp)) }
                }
            }
        }
    }
    confirming?.let { row ->
        VaultDialog(
            title = "Delete this backup?",
            onDismiss = { confirming = null },
            confirm = DialogAction("Delete", { confirming = null; model.delete(row.summary.hex) }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirming = null }),
            text = "${driveBackupDetail(row, now())}. It is deleted from Google Drive and can't be undone. $DRIVE_BACKUPS_ANOTHER_PHONE",
            icon = VaultIcons.Encrypted,
            tone = Tone.ERROR,
        )
    }
    if (confirmingAll) {
        val n = model.rows.count { it.canDelete }
        VaultDialog(
            title = "Delete $n backups?",
            onDismiss = { confirmingAll = false },
            confirm = DialogAction("Delete all", { confirmingAll = false; model.deleteAllOthers() }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirmingAll = false }),
            text = "Every backup except this vault's is deleted from Google Drive. It can't be undone. $DRIVE_BACKUPS_ANOTHER_PHONE",
            icon = VaultIcons.Encrypted,
            tone = Tone.ERROR,
        )
    }
}
