package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.sync.DeviceView

/**
 * P34.7, on the Automatic backup page: what the last Drive sync needs the
 * owner for. Another phone removed this one; another phone deleted many
 * items at once (§26.8, held until the owner answers); an older app on
 * another phone writes the backup (§26.11, this phone uploads nothing).
 */
@Composable
internal fun DriveSyncNotices(
    view: DriveSyncView?,
    onHeldDeletes: (keep: Boolean) -> Unit,
    onDismissRevoked: () -> Unit,
) {
    if (view == null) return
    if (view.revoked) {
        NoticeCard(REVOKED_NOTICE, tone = Tone.WARN, onDismiss = onDismissRevoked)
    }
    if (view.heldDeletes > 0) {
        var confirming by remember { mutableStateOf(false) }
        NoticeCard(
            heldDeletesNotice(view.heldDeletes),
            tone = Tone.WARN,
            action = {
                Row {
                    VaultTextButton(onClick = { onHeldDeletes(true) }) { Text("Keep them") }
                    VaultTextButton(onClick = { confirming = true }) { Text("Delete them here too") }
                }
            },
        )
        if (confirming) {
            VaultDialog(
                title = "Delete them on this phone too?",
                onDismiss = { confirming = false },
                confirm = DialogAction("Delete", { confirming = false; onHeldDeletes(false) }, DialogStyle.DANGER),
                dismiss = DialogAction("Cancel", { confirming = false }),
                text = "${itemsWord(view.heldDeletes)} will be deleted from this phone, as they were on the other phone. This can't be undone.",
            )
        }
    }
    if (view.oldAppSeen) {
        NoticeCard(OLD_APP_NOTICE, tone = Tone.WARN)
    }
}

/** P34.7: "Phones using this backup", under the Drive switch. Opens [DevicesSheet]. */
@Composable
internal fun DevicesRow(view: DriveSyncView?, enabled: Boolean, onOpen: () -> Unit, icon: ImageVector? = null) {
    val active = view?.devices?.count { !it.revoked } ?: return
    if (view.revoked || active == 0) return
    ListRow(
        title = "Phones using this backup",
        icon = icon,
        detail = if (active == 1) "Only this phone" else "This phone and ${active - 1} more",
        value = active.toString(),
        end = RowEnd.Chevron,
        enabled = enabled,
        onClick = onOpen,
    )
}

/**
 * P34.7, the Devices page as a sheet: every phone in the set, newest seen
 * first after this one. "Remove" stops that phone writing to the backup; it
 * keeps what it has and is told so at its next sync (§26.7).
 */
@Composable
internal fun DevicesSheet(view: DriveSyncView, onDismiss: () -> Unit, onRemove: (DeviceView) -> Unit) {
    var removing by remember { mutableStateOf<DeviceView?>(null) }
    VaultSheet(onDismiss = onDismiss, title = "Phones using this backup") {
        Text(
            DEVICES_INTRO,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        ListGroup {
            for (d in orderedDevices(view.devices)) {
                ListRow(
                    title = deviceName(d),
                    detail = deviceLine(d),
                    end = if (!d.isThisPhone && !d.revoked) RowEnd.Action("Remove", { removing = d }) else RowEnd.None,
                )
            }
        }
    }
    removing?.let { d ->
        VaultDialog(
            title = "Remove ${deviceName(d)}?",
            onDismiss = { removing = null },
            confirm = DialogAction("Remove", { removing = null; onRemove(d) }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { removing = null }),
            text = "It stops backing up to this Google Drive at its next sync. Nothing is deleted from it or from Drive. " +
                "To use it again, restore it from Google Drive with the 12 recovery words.",
        )
    }
}

/** This phone first, then the others by when they were last seen, then removed ones. */
internal fun orderedDevices(devices: List<DeviceView>): List<DeviceView> =
    devices.sortedWith(compareBy<DeviceView>({ !it.isThisPhone }, { it.revoked }, { -(it.info?.lastSeen ?: 0L) }))

internal fun deviceName(d: DeviceView): String =
    d.info?.name?.takeIf { it.isNotBlank() } ?: if (d.info?.platform == SyncDevice.IPHONE) "iPhone" else "A phone"

/** "This phone", "Last synced 3 Dec 2026", "Removed". */
internal fun deviceLine(d: DeviceView, date: (Long) -> String = ::formatDate): String = when {
    d.isThisPhone -> "This phone"
    d.revoked -> "Removed. It no longer backs up here."
    (d.info?.lastSeen ?: 0L) > 0 -> "Last synced ${date(d.info!!.lastSeen)}"
    else -> "Not synced yet"
}

internal fun heldDeletesNotice(count: Int): String =
    "Another phone deleted ${itemsWord(count).lowercase()} at once. They're still on this phone. " +
        "Keep them on every phone, or delete them here too?"

private fun itemsWord(count: Int) = if (count == 1) "1 item" else "$count items"

internal const val REVOKED_NOTICE =
    "Another phone took over this Google Drive backup, so this phone stopped backing up to it. Everything on this phone is still here."

internal const val OLD_APP_NOTICE =
    "A phone with an older version of Cairn also backs up to this Google Drive account, so this phone is waiting. " +
        "Update Cairn on that phone, or turn its Drive backup off."

internal const val DEVICES_INTRO =
    "These phones share this vault through your Google Drive. Changes on one show up on the others when they sync."
