package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.backup.drive.DriveStorage
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.tabular

/*
 * Step 7a: how full the owner's Google storage is, at the top of "On Google Drive" on the Backup page (HANDOFF_ADDITIONS.md B). Only with Drive backup on, so never in a
 * decoy, and not while the backup is paused.
 */

internal enum class RoomKind(val label: String) { BACKUP("This backup"), OTHERS("Everything else"), FREE("Free") }

/** One line of the legend; [size] empty while nothing is known yet. */
internal data class RoomLine(val kind: RoomKind, val size: String)

/** One piece of the bar and its share. What it leaves is the empty bar. */
internal data class RoomPiece(val kind: RoomKind, val share: Float)

internal enum class RoomButton(val label: String) { TRY_AGAIN("Try again"), SIGN_IN("Sign in") }

internal data class GoogleRoom(
    val line: String,
    val tone: Tone = Tone.NEUTRAL,
    /** Null: no bar. */
    val bar: List<RoomPiece>? = null,
    val legend: List<RoomLine> = emptyList(),
    val below: String? = null,
    val button: RoomButton? = null,
) {
    /** What a screen reader says for the whole card but its button. */
    val spoken: String get() = (listOf(GOOGLE_STORAGE, line) + legend.filter { it.size.isNotEmpty() }.map { "${it.kind.label} ${it.size}" } + listOfNotNull(below?.removeSuffix("."))).joinToString(", ") + "."
}

internal const val GOOGLE_STORAGE = "Google storage"
private const val NO_INTERNET = "No internet"
private const val NOT_ANSWERING = "Google Drive isn't answering"
private const val MAKE_ROOM = "Make room in Gmail, Google Photos or Google Drive."
private const val COUNTING = "Counting…"

/** Under this much free it says so (docs/PLAN_STORAGE_BACKGROUND_MODELS.md). */
internal const val NEARLY_FULL = 1L shl 30

/** [connected]: the phone's own word, since [DriveBackupsProblem.UNREACHABLE] is both no internet and Google not answering. */
internal fun googleRoom(storage: DriveStorage?, problem: DriveBackupsProblem?, connected: Boolean, now: Long): GoogleRoom {
    if (problem == DriveBackupsProblem.SIGNED_OUT) return GoogleRoom("Sign in to Google again", below = "To see how full it is.", button = RoomButton.SIGN_IN)
    val unreached = if (connected) NOT_ANSWERING else NO_INTERNET
    if (storage == null) return when (problem) {
        DriveBackupsProblem.UNREACHABLE -> GoogleRoom(unreached, below = "The numbers come from Google.", button = RoomButton.TRY_AGAIN)
        DriveBackupsProblem.FAILED -> GoogleRoom("Couldn't check", below = "Something went wrong.", button = RoomButton.TRY_AGAIN)
        else -> GoogleRoom("Checking…", bar = emptyList(), legend = RoomKind.entries.map { RoomLine(it, "") })
    }
    val size = { bytes: Long -> CloudText.size(bytes) }
    val free = storage.free
    val limit = storage.google.limit
    val nearly = free != null && free < NEARLY_FULL
    val old = when (problem) {
        DriveBackupsProblem.UNREACHABLE -> "$unreached. Checked ${agoWords(storage.askedAt, now)}."
        DriveBackupsProblem.FAILED -> "Couldn't check just now. These numbers are from ${agoWords(storage.askedAt, now)}."
        else -> null
    }
    return GoogleRoom(
        line = when {
            free == null || limit == null -> "${size(storage.used)} used, no limit"
            storage.full -> "Full"
            nearly -> "Nearly full, ${size(free)} free"
            else -> "${size(storage.used)} of ${size(limit)} used"
        },
        tone = if (storage.full) Tone.ERROR else if (nearly) Tone.WARN else Tone.NEUTRAL,
        // Without an end the bar would look full.
        bar = if (free == null) null else roomBar(storage, free),
        legend = listOfNotNull(
            RoomLine(RoomKind.BACKUP, storage.byBackup?.let(size) ?: COUNTING),
            RoomLine(RoomKind.OTHERS, storage.byOthers?.let(size) ?: COUNTING),
            free?.let { RoomLine(RoomKind.FREE, if (storage.full) "None" else size(it)) },
        ),
        below = old ?: if (storage.full) "Nothing new is backed up until there is room. $MAKE_ROOM" else if (nearly) MAKE_ROOM else null,
        button = if (old != null) RoomButton.TRY_AGAIN else null,
    )
}

/** While the backup is still being counted, what is used is one grey piece. */
private fun roomBar(storage: DriveStorage, free: Long): List<RoomPiece> {
    val all = (storage.used + free).coerceAtLeast(1L)
    val pieces = listOf(RoomKind.BACKUP to (storage.byBackup ?: 0L), RoomKind.OTHERS to (storage.byOthers ?: storage.used))
    return pieces.filter { it.second > 0 }.map { (kind, bytes) -> RoomPiece(kind, (bytes.toDouble() / all).toFloat().coerceIn(MIN_BAR_SHARE, 1f)) }
}

/** "just now", "12 minutes ago". The numbers are forgotten at every lock, so they are never older than one visit. */
internal fun agoWords(at: Long, now: Long): String {
    val minutes = (now - at) / 60_000
    val hours = minutes / 60
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
        else -> if (hours == 1L) "1 hour ago" else "$hours hours ago"
    }
}

/** Asks Google when the page opens, after a backup, and once the owner signed in again; else only at "Try again". */
@Composable
internal fun GoogleStorage(model: AutoBackupModel, now: () -> Long) {
    if (!emberUi()) return
    val bar = model.storageBar
    val doneAt = model.state.drive?.lastSuccessAt
    val running = model.copying(DestinationKind.DRIVE) != null
    LaunchedEffect(bar, doneAt, running) { if (!running) bar.load() }
    LaunchedEffect(bar, model.busy) { if (!model.busy && bar.problem == DriveBackupsProblem.SIGNED_OUT) bar.load() }
    GoogleStorageCard(googleRoom(bar.storage, bar.problem, bar.connected, now())) { button ->
        if (button == RoomButton.SIGN_IN) model.signInAgain() else bar.load()
    }
}

@Composable
internal fun GoogleStorageCard(room: GoogleRoom, onButton: (RoomButton) -> Unit) {
    val c = Ember.colors
    Column(Modifier.fillMaxWidth().background(c.surface1).padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)) {
        Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = room.spoken }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconTile(VaultIcons.HardDrive, Tone.NEUTRAL)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(GOOGLE_STORAGE, style = Ember.type.rowTitle, color = c.textPrimary)
                    Text(room.line, style = MaterialTheme.typography.bodySmall.tabular(), color = if (room.tone == Tone.NEUTRAL) c.textSecondary else toneTile(room.tone).second)
                }
            }
            room.bar?.let { RoomBar(it, Modifier.padding(top = 12.dp)) }
            if (room.legend.isNotEmpty()) Column(Modifier.padding(top = 10.dp)) {
                for (l in room.legend) Row(
                    Modifier.fillMaxWidth().heightIn(min = 26.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(10.dp).background(roomColor(l.kind), CircleShape).border(1.dp, if (l.kind == RoomKind.FREE) c.textTertiary else Color.Transparent, CircleShape))
                    Text(l.kind.label, style = Ember.type.label, color = c.textPrimary, modifier = Modifier.weight(1f))
                    Text(l.size, style = Ember.type.meta.tabular(), color = c.textSecondary)
                }
            }
        }
        val button: @Composable () -> Unit = { room.button?.let { b -> VaultTextButton(onClick = { onButton(b) }) { Text(b.label) } } }
        val below: @Composable (Modifier) -> Unit = { place ->
            // Read with the card above.
            room.below?.let { Text(it, style = Ember.type.help, color = c.textSecondary, modifier = place.clearAndSetSemantics { }) }
        }
        if (room.below != null || room.button != null) {
            if (largeText()) Column(Modifier.padding(top = 8.dp)) {
                below(Modifier.fillMaxWidth())
                button()
            } else Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                below(Modifier.weight(1f))
                button()
            }
        }
    }
}

@Composable
private fun RoomBar(pieces: List<RoomPiece>, modifier: Modifier) {
    val taken = pieces.sumOf { it.share.toDouble() }.toFloat()
    Row(modifier.fillMaxWidth().height(16.dp).clip(CircleShape).background(roomColor(RoomKind.FREE)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (p in pieces) Box(Modifier.weight(p.share).fillMaxHeight().background(roomColor(p.kind)))
        if (taken < 1f) Spacer(Modifier.weight(1f - taken))
    }
}

@Composable
private fun roomColor(kind: RoomKind): Color = when (kind) {
    RoomKind.BACKUP -> Ember.colors.coral
    RoomKind.OTHERS -> Ember.colors.textTertiary
    RoomKind.FREE -> Ember.colors.surface4
}
