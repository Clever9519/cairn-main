package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.auto.ChosenDownloads
import com.cairnlabs.core.backup.auto.CloudFailed
import com.cairnlabs.core.backup.auto.CloudReason
import com.cairnlabs.core.backup.auto.CloudSeveral
import com.cairnlabs.core.backup.auto.CloudSource
import com.cairnlabs.core.backup.auto.CloudState
import com.cairnlabs.core.backup.auto.grouped

/** What the button of a [CloudBar] asks for. */
enum class CloudAction { CANCEL, OPEN, TRY_AGAIN, USE_MOBILE_DATA, SIGN_IN, TURN_ON, CHOOSE_FOLDER, SEE_STORAGE, DELETE }

/** What a [CloudBar] stands for, for its look and its timing. */
enum class CloudBarKind { OPENING, IDLE, STOPPED, DONE }

/**
 * The one bar over something that is opened from the backup, the same for a photo, a video, a file and a recording (docs/PLAN_CLOUD_3.md, 3.12).
 *
 * @property line null: the title stands alone.
 * @property progress 0..1 while it is being fetched; null otherwise.
 * @property button null together with [action].
 */
data class CloudBar(
    val title: String,
    val line: String? = null,
    val progress: Float? = null,
    val button: String? = null,
    val action: CloudAction? = null,
    val kind: CloudBarKind = CloudBarKind.STOPPED,
) {
    companion object {
        /** A photo is mostly there before this, and then no bar comes at all. */
        const val PHOTO_WAITS_MS = 800L

        /** "Downloaded to this phone" goes by itself. */
        const val DONE_SHOWS_MS = 2_000L
    }

    /** Whether it is on the screen [sinceMs] after its item began to open, or, for [CloudBarKind.DONE], after it was done. */
    fun isUp(photo: Boolean, sinceMs: Long): Boolean = when (kind) {
        CloudBarKind.OPENING -> !photo || sinceMs >= PHOTO_WAITS_MS
        CloudBarKind.DONE -> sinceMs < DONE_SHOWS_MS
        CloudBarKind.IDLE, CloudBarKind.STOPPED -> true
    }
}

/**
 * What the bar says for [state], with the sentences of 3.12. Null: no bar.
 *
 * @param folder the backup of this item is in a folder; while it is being fetched [state] itself says so.
 * @param previewHere there is a preview to look at meanwhile. Without one nothing is said of a preview.
 * @param cancelled the owner stopped it, so [CloudState.Preview] is an end and not the start of a fetch.
 */
fun cloudBar(state: CloudState?, folder: Boolean, previewHere: Boolean, cancelled: Boolean = false): CloudBar? = when (state) {
    null -> null
    is CloudState.Preview ->
        if (cancelled) CloudBar(if (previewHere) CloudText.PREVIEW else CloudText.place(folder), button = "Open", action = CloudAction.OPEN, kind = CloudBarKind.IDLE)
        else opening(folder, 0, state.item.size)
    is CloudState.Loading -> opening(state.from is CloudSource.Folder, state.got, state.total)
    // No page asks for it yet ([com.cairnlabs.core.backup.auto.CloudOpen.openToPlay]): a video that plays while it downloads has no screen of its own.
    is CloudState.Playing -> state.why?.let { stopped(it, previewHere) } ?: opening(state.from is CloudSource.Folder, state.got, state.total)
    is CloudState.Shown -> if (state.notKept) CloudBar(CloudText.place(folder), CloudText.NOT_KEPT, button = CloudText.AGAIN, action = CloudAction.TRY_AGAIN) else null
    is CloudState.Kept -> CloudBar(CloudText.KEPT, kind = CloudBarKind.DONE)
    is CloudState.Stopped -> stopped(state.why, previewHere)
}

private fun opening(folder: Boolean, got: Long, total: Long) = CloudBar(
    CloudText.place(folder),
    "Opening, ${CloudText.partOf(got, total)}",
    progress = if (total <= 0) 0f else (got.toFloat() / total).coerceIn(0f, 1f),
    button = "Cancel",
    action = CloudAction.CANCEL,
    kind = CloudBarKind.OPENING,
)

private fun stopped(why: CloudReason, previewHere: Boolean): CloudBar {
    val look = if (previewHere) "You see a small preview." else null
    val title = CloudText.why(why)
    return when (why) {
        CloudReason.NoInternet, CloudReason.DriveNotAnswering, CloudReason.Damaged -> CloudBar(title, look, button = CloudText.AGAIN, action = CloudAction.TRY_AGAIN)
        is CloudReason.WaitsForWifi -> CloudBar(title, "This is ${CloudText.size(why.size)}.", button = "Use mobile data", action = CloudAction.USE_MOBILE_DATA)
        is CloudReason.SignIn -> CloudBar(title, "To open your encrypted backup.", button = "Sign in", action = CloudAction.SIGN_IN)
        CloudReason.DriveOff -> CloudBar(title, "Turn it on to open this.", button = "Turn on", action = CloudAction.TURN_ON)
        is CloudReason.OtherAccount -> CloudBar(title, why.account?.let { "It was backed up with $it." })
        is CloudReason.FolderNotReachable -> CloudBar(title, "Choose it again to open this.", button = "Choose folder", action = CloudAction.CHOOSE_FOLDER)
        is CloudReason.NoSpace -> CloudBar(title, CloudText.needs(why.needed, why.free), button = "See storage", action = CloudAction.SEE_STORAGE)
        CloudReason.Nowhere -> CloudBar(title, if (previewHere) "Only the small preview is left." else null, button = "Delete", action = CloudAction.DELETE)
        CloudReason.NotHereYet -> CloudBar(title, "Another phone is still backing it up.", button = CloudText.AGAIN, action = CloudAction.TRY_AGAIN)
        CloudReason.RemovedFromBackup -> CloudBar(title, look)
    }
}

/**
 * [bar] at its time: that of a photo waits, and the last one goes ([CloudBar.isUp]). [of]: what the bar is about, so that another item starts anew; progress
 * alone does not.
 */
@Composable
fun timedCloudBar(bar: CloudBar?, photo: Boolean, of: Any?): CloudBar? {
    var since by remember(of, bar?.kind) { mutableLongStateOf(0L) }
    LaunchedEffect(of, bar?.kind) {
        val after = when (bar?.kind) {
            CloudBarKind.OPENING -> CloudBar.PHOTO_WAITS_MS.takeIf { photo }
            CloudBarKind.DONE -> CloudBar.DONE_SHOWS_MS
            else -> null
        } ?: return@LaunchedEffect
        kotlinx.coroutines.delay(after)
        since = after
    }
    return bar?.takeIf { it.isUp(photo, since) }
}

/** The words about items that are only in the backup, one place for all pages. */
object CloudText {
    const val PREVIEW = "Small preview"
    const val KEPT = "Downloaded to this phone"
    const val NOT_KEPT = "Couldn't download. Try again."
    const val AGAIN = "Try again"
    const val DOWNLOAD = "Download to this phone"
    const val STOP = "Stop"

    /** The cloud mark after the date or the size, and what a screen reader reads for it. */
    fun place(folder: Boolean): String = if (folder) "Encrypted folder" else "Encrypted cloud"

    /** The bar's title, and the reason in a sentence about several. */
    fun why(reason: CloudReason): String = when (reason) {
        CloudReason.NoInternet -> "No internet"
        CloudReason.DriveNotAnswering -> "Google Drive isn't answering"
        is CloudReason.WaitsForWifi -> "Waiting for Wi-Fi"
        is CloudReason.SignIn -> "Sign in to Google again"
        CloudReason.DriveOff -> "Google Drive backup is off"
        is CloudReason.OtherAccount -> "In another Google account"
        is CloudReason.FolderNotReachable -> "The backup folder can't be reached"
        is CloudReason.NoSpace -> "Not enough space"
        CloudReason.Damaged -> "This copy can't be opened"
        CloudReason.Nowhere -> "Not in any backup"
        CloudReason.NotHereYet -> "Not here yet"
        CloudReason.RemovedFromBackup -> "This phone was removed from the backup"
    }

    fun needs(needed: Long, free: Long): String = "Needs ${size(needed, up = true)}, ${size(free)} free."

    // ---- Several at once ---------------------------------------------------------------------------------

    /** Null while there is nothing to count: all of them are on this phone. */
    fun getting(of: CloudSeveral.Fetching): String? = if (of.total <= 0) null else "Getting ${grouped(minOf(of.done + 1, of.total))} of ${grouped(of.total)}"

    fun noSpaceForAll(needed: Long, free: Long): String = "Not enough space for all of them. ${needs(needed, free)}"

    /** After the fetch for a share or a save. [ready]: how many can be used, those that were here all the time among them. Null: nothing to say. */
    fun gotSeveral(ready: Int, failed: List<CloudFailed>): String? = when {
        failed.isEmpty() -> null
        ready > 0 -> "${grouped(ready)} ready. ${grouped(failed.size)} couldn't be opened."
        failed.size == 1 -> "${why(failed.single().why)}."
        else -> listOfNotNull("None of them could be opened.", oneReason(failed)).joinToString(" ")
    }

    /** What came of "Download to this phone" for several. Null: nothing was chosen. */
    fun chosen(of: ChosenDownloads): String? {
        val space = of.noSpace
        val not = of.notPossible.size
        return when {
            of.failed -> NOT_KEPT
            space != null -> noSpaceForAll(space.needed, space.free)
            of.coming > 0 -> listOfNotNull(
                if (of.coming == 1) "1 item is downloading." else "${grouped(of.coming)} items are downloading.",
                if (not > 0) "${grouped(not)} can't be downloaded." else null,
            ).joinToString(" ")
            not > 0 -> listOfNotNull(if (not == 1) "It can't be downloaded." else "${grouped(not)} can't be downloaded.", oneReason(of.notPossible)).joinToString(" ")
            of.here > 0 -> "Already on this phone."
            else -> null
        }
    }

    /** The reason, where all have the same. */
    private fun oneReason(failed: List<CloudFailed>): String? = failed.map { why(it.why) }.distinct().singleOrNull()?.let { "$it." }

    // ---- Sizes --------------------------------------------------------------------------------------------

    /** "640 MB", "3.4 MB", "1 GB": short, as a sentence reads it. [up]: rounded up, for what is needed. */
    fun size(bytes: Long, up: Boolean = false): String {
        val unit = unitOf(bytes, up)
        return "${number(bytes, unit, up)} ${unit.second}"
    }

    /** "1.2 of 3.4 MB", both in the unit of [total]. */
    fun partOf(got: Long, total: Long): String {
        val unit = unitOf(total, up = false)
        return "${number(got.coerceIn(0, total.coerceAtLeast(0)), unit, up = false, tenths = total < unit.first * 10 && unit.first > KB)} of ${number(total, unit, up = false)} ${unit.second}"
    }

    private const val KB = 1024L
    private const val MB = KB * 1024
    private const val GB = MB * 1024

    private fun unitOf(bytes: Long, up: Boolean): Pair<Long, String> = when {
        bytes < MB -> KB to "KB"
        // 1,023.6 MB rounds to a GB, not to "1,024 MB".
        bytes < GB && !(up && bytes > GB - MB) -> MB to "MB"
        else -> GB to "GB"
    }

    /** A tenth below ten, whole from there; no ".0". [tenths]: whether the other number beside it has tenths. */
    private fun number(bytes: Long, unit: Pair<Long, String>, up: Boolean, tenths: Boolean = bytes < unit.first * 10 && unit.first > KB): String {
        val per = if (tenths) unit.first / 10.0 else unit.first.toDouble()
        val exact = bytes / per
        val n = (if (up) kotlin.math.ceil(exact) else kotlin.math.floor(exact)).toLong().let { if (it == 0L && bytes > 0 && unit.first == KB) 1L else it }
        return if (!tenths) grouped(n.toInt()) else if (n % 10 == 0L) "${n / 10}" else "${n / 10}.${n % 10}"
    }
}
