package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.PhoneRoom
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.backup.auto.DownloadState
import com.cairnlabs.core.backup.auto.DownloadsAhead
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.Download
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * docs/PLAN_CLOUD_3.md, 3.14: the row "Download everything" and the card while files come. All of it hangs on a
 * [DownloadQueue], which is null with the switch off and in a decoy. The new look only.
 */

/** What the owner was about to do when they chose "Download them first". */
internal enum class AfterDownload(val line: String) {
    TURN_OFF("You can turn backup off now."),
    DELETE("You can delete the backup now."),
}

/** What the screens remember of the downloads, for one unlock. Memory only. */
internal class DownloadNotes {
    /** A restore of this unlock left files to come, so Photos has the card too. */
    var restored by mutableStateOf(false)
    var then by mutableStateOf<AfterDownload?>(null)

    /** "Got it" on the last card. */
    var seen by mutableStateOf(false)

    fun clear() {
        restored = false
        then = null
        seen = false
    }
}

internal enum class QueueAction { STOP, SIGN_IN, SEE_STORAGE, GOT_IT }

internal data class DownloadCardView(val title: String, val lines: List<String>, val button: String, val action: QueueAction, val progress: Float? = null)

/**
 * The card for [state]; null where there is none. [ahead]: what only Drive still has. [goesOn]: "How often" is not Never. [onPhotos]: the card
 * after a restore, whose last words are its own.
 */
internal fun downloadCard(state: DownloadState, ahead: DownloadsAhead?, goesOn: Boolean, then: AfterDownload?, onPhotos: Boolean): DownloadCardView? {
    fun stop(title: String, line: String) = DownloadCardView(title, listOf(line), "Stop", QueueAction.STOP)
    return when (state) {
        DownloadState.None -> null
        is DownloadState.Running -> DownloadCardView(
            "Downloading",
            listOfNotNull(
                "${grouped(state.done)} of ${grouped(state.total)} · ${CloudText.size(state.bytes)} of ${CloudText.size(state.totalBytes)}",
                "Goes on when Cairn is closed.".takeIf { goesOn },
            ),
            "Stop",
            QueueAction.STOP,
            if (state.totalBytes > 0) (state.bytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) else 0f,
        )
        DownloadState.WaitsForWifi -> stop("Waiting for Wi-Fi", "Mobile data is off for backup.")
        DownloadState.WaitsForInternet -> stop("Waiting for the internet", "It goes on by itself.")
        is DownloadState.WaitsForSignIn -> DownloadCardView("Sign in to Google again", listOf("Downloads wait until you do."), "Sign in", QueueAction.SIGN_IN)
        is DownloadState.NoSpace -> DownloadCardView(
            "Not enough space",
            // [DownloadState.NoSpace.needed] has the tenth that stays free in it; so has what is free.
            listOf("The rest needs ${CloudText.size(state.needed, up = true)}. This phone has room for ${CloudText.size(state.free)}."),
            "See storage",
            QueueAction.SEE_STORAGE,
        )
        DownloadState.Done -> {
            // All that was wanted is here; "everything" only where nothing is left in the cloud.
            val all = ahead != null && ahead.items == 0
            val title = when {
                all -> "Everything is on this phone"
                onPhotos && ahead != null -> "Your photos are here"
                else -> return null
            }
            DownloadCardView(title, listOfNotNull(if (all) then?.line else "The rest is in the encrypted cloud."), "Got it", QueueAction.GOT_IT)
        }
    }
}

internal data class DownloadRowView(val detail: String, val enabled: Boolean)

/** "Download everything"; null until it is known what there is. [room]: what this phone has room for. */
internal fun downloadRow(ahead: DownloadsAhead?, room: Long): DownloadRowView? = when {
    ahead == null -> null
    ahead.items == 0 -> DownloadRowView("Everything is on this phone", false)
    !ahead.fits -> DownloadRowView("Needs ${CloudText.size(ahead.bytes, up = true)}. This phone has room for ${CloudText.size(room)}.", false)
    else -> DownloadRowView(
        "${if (ahead.items == 1) "1 item" else "${grouped(ahead.items)} items"} only in the encrypted cloud · ${CloudText.size(ahead.bytes)}",
        true,
    )
}

internal fun downloadQuestion(ahead: DownloadsAhead): String =
    "${if (ahead.items == 1) "1 item" else "${grouped(ahead.items)} items"}, ${CloudText.size(ahead.bytes)}. They stay in your encrypted backup too."

/** What the phone has room for, a tenth of it left free; 0 where it cannot be told. */
internal fun roomOn(vault: UnlockedVaultV2): Long = runCatching {
    (vault.fsForSync.usableSpace() - PhoneRoom.staysFree(vault.fsForSync.totalSpace())).coerceAtLeast(0)
}.getOrDefault(0L)

/** The card on Photos after a restore, set by the app around the gallery; null for none. */
internal val LocalPhotosDownloadCard = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** The card of [queue] as a piece of a page, or null where there is none to draw. [show] may be asked for it anywhere. */
@Composable
internal fun downloadCardPiece(
    queue: DownloadQueue?,
    notes: DownloadNotes,
    goesOn: Boolean,
    onPhotos: Boolean,
    onSignIn: () -> Unit,
    onSeeStorage: () -> Unit,
): (@Composable () -> Unit)? {
    if (queue == null || !emberUi()) return null
    val state = queue.state
    LaunchedEffect(state == DownloadState.Done) { if (state != DownloadState.Done) notes.seen = false }
    if (state == DownloadState.Done && notes.seen) return null
    val card = downloadCard(state, queue.ahead, goesOn, notes.then, onPhotos) ?: return null
    return {
        DownloadCardBox(card) {
            when (card.action) {
                QueueAction.STOP -> {
                    notes.then = null
                    queue.stop()
                }
                QueueAction.SIGN_IN -> onSignIn()
                QueueAction.SEE_STORAGE -> onSeeStorage()
                QueueAction.GOT_IT -> {
                    notes.seen = true
                    notes.then = null
                    notes.restored = false
                }
            }
        }
    }
}

/** The row of [queue] with its question, or null where there is none. */
@Composable
internal fun downloadRowPiece(queue: DownloadQueue?, vault: UnlockedVaultV2?, notes: DownloadNotes): (@Composable () -> Unit)? {
    if (queue == null || vault == null || !emberUi()) return null
    val ahead = queue.ahead ?: return null
    val row = downloadRow(ahead, remember(ahead) { roomOn(vault) }) ?: return null
    return {
        var asking by remember { mutableStateOf(false) }
        ListRow(
            title = "Download everything",
            icon = VaultIcons.Download,
            detail = row.detail,
            enabled = row.enabled,
            onClick = { asking = true },
        )
        if (asking) {
            VaultDialog(
                title = "Download everything?",
                onDismiss = { asking = false },
                confirm = DialogAction("Download", {
                    asking = false
                    notes.then = null
                    notes.seen = false
                    queue.everything()
                }, DialogStyle.FILLED),
                dismiss = DialogAction("Cancel", { asking = false }),
                text = downloadQuestion(ahead),
                icon = VaultIcons.Download,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadCardBox(card: DownloadCardView, modifier: Modifier = Modifier, onAct: () -> Unit) {
    val c = Ember.colors
    Column(modifier.fillMaxWidth().background(c.surface2, EmberShapes.Md).padding(horizontal = 16.dp, vertical = 8.dp)) {
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (card.action == QueueAction.GOT_IT) VaultIcons.Check else VaultIcons.Download, contentDescription = null, tint = c.coral, modifier = Modifier.size(20.dp))
                Column(Modifier.widthIn(max = 280.dp)) {
                    // Read out when the card says something else, not at each file.
                    Text(card.title, style = Ember.type.rowTitle, color = c.textPrimary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    for (line in card.lines) Text(line, style = Ember.type.meta, color = c.textSecondary)
                }
            }
            VaultTextButton(onClick = onAct) { Text(card.button) }
        }
        card.progress?.let { p ->
            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).background(c.outline)) {
                Box(Modifier.fillMaxWidth(p).height(3.dp).background(c.coral))
            }
        }
    }
}
