package com.cairnlabs.core.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.holdViewCopies
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.files.extensionForMime
import com.cairnlabs.core.files.outgoingMime
import com.cairnlabs.core.files.sharedExtension
import com.cairnlabs.core.files.safeFileName
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.media.NotCleanedException

/** One clean copy ready to share: a path under `filesDir` (inside `share/`) and its type. */
class SharedFile(val path: String, val mimeType: String)

/**
 * The platform's share sheet (on Android, `ACTION_SEND` through
 * `ShareFiles`), and another app opening one file (P16.5,
 * `ACTION_VIEW` through the same provider).
 */
interface ShareLauncher {
    /**
     * Opens the share sheet for [files]. False if it could not open (no app
     * to share with, no activity). Otherwise [onReturned] runs once on the
     * main thread when the sheet comes back; it is not called if the vault
     * locks first.
     */
    fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean

    /**
     * Opens [file] in another app the owner chooses, through the system
     * chooser, with a read-only grant (P16.5), under rule 5's open-in-app
     * grace. When [ViewStart.OPENED], [onReturned] runs once on the main thread
     * when that app is done, as [LaunchWatch] decides (not at the activity
     * result); it is not called if the vault locks first. A platform without
     * this says [ViewStart.NO_APP].
     */
    fun view(file: SharedFile, onReturned: () -> Unit): ViewStart = ViewStart.NO_APP

    /** Takes back every app's access to `share/`. Safe to call when none was given. */
    fun revokeAll()
}

/**
 * A file made for one share that is not an item of the vault (P18.7: the incident report's PDF). [write] puts it
 * into the sink of its copy in `share/`, on the worker, and says whether it could. [release] is called exactly once
 * when the share is over, refused, stopped or locked, on whichever thread the share ends: it wipes whatever the file
 * was made from. **If [ShareModel.start] returns false, it was not called and the caller releases.**
 */
class ShareExtra(
    val name: String,
    val mimeType: String,
    /** The file's size in bytes, for the space check (as an item's plaintext size is for a copy). */
    val size: Long,
    val write: (ByteSink) -> Boolean,
    val release: () -> Unit,
)

/** An item that was not shared, and why (a fixed reason, never text from the file). */
class NotShared(val item: ItemV2, val reason: String)

/** What the last share did, for one dialog after it. */
class ShareSummary(
    val shared: Int,
    val notShared: List<NotShared>,
    val cancelled: Boolean,
    /** Nothing could be shown: no app on the phone takes these files. */
    val noApp: Boolean,
    /** The incident report's PDF could not be written, so nothing was shared (P18.7). */
    val reportFailed: Boolean = false,
)

/**
 * Shares items out of the vault (P9.1): each is decrypted and cleaned of its
 * metadata into a temp copy in `share/<random>/`, the share sheet opens with
 * those copies, and when it comes back every grant is revoked and the copies
 * are deleted. A lock meanwhile revokes and sweeps `share/` (the app's lock
 * listener and `Housekeeping`), and this ends without a word.
 *
 * A file (P16.5, [ItemV2.MEDIA_FILE]) is copied as it is stored, with
 * nothing removed: no cleaner reads it. Its copy keeps its stored type and is
 * named after it ([safeFileName] of its name), so the receiving app sees
 * "Lease.pdf". Photos, videos and recordings are copied and named as before.
 *
 * Public calls on the main thread; the work on [worker], results on [main].
 */
class ShareModel(
    private val vault: UnlockedVaultV2,
    /** Rooted at `filesDir`. */
    private val files: VaultFileSystem,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val launcher: ShareLauncher,
    /** A HEIC re-encoded as a JPEG into the sink (the platform's decoder). Throws [NotCleanedException] if it cannot. Worker. */
    private val reencode: (UnlockedVaultV2, ItemV2, ByteSink) -> Unit,
    /** Holds the idle lock while copies are made; returns the release. */
    private val holdIdle: () -> (() -> Unit),
    private val newFolderName: () -> String = { ObjectId.random().toHex() },
    /**
     * A smaller or cropped photo (P9.3): a fresh JPEG with no metadata at all,
     * made by the platform into the sink. Throws [NotCleanedException] if it
     * cannot. Worker. Null: only P9.1's copies.
     */
    private val transform: ((UnlockedVaultV2, ItemV2, ShareOptions, ByteSink) -> Unit)? = null,
) {
    var running by mutableStateOf(false)
        private set

    /** Items done so far and in all, for "Preparing 2 of 5". */
    var done by mutableStateOf(0)
        private set
    var total by mutableStateOf(0)
        private set

    /** 0..1 within the item being prepared (a long video). */
    var itemProgress by mutableStateOf(0f)
        private set

    /** Shown after a share that left something out, was stopped or found no app; null otherwise. */
    var summary by mutableStateOf<ShareSummary?>(null)
        private set

    /** Nothing but the report's PDF is being prepared (the dialog does not say "Removing location..." then). */
    var onlyExtra by mutableStateOf(false)
        private set

    /** The share sheet is open now. */
    var sheetOpen by mutableStateOf(false)
        private set

    @kotlin.concurrent.Volatile
    private var cancelled = false

    @kotlin.concurrent.Volatile
    private var disposed = false

    /**
     * Makes clean copies of [items] and opens the share sheet. The screen has already said what is removed.
     * [extra] (P18.7) is one more file, made by the caller, shared with them; **if it cannot be written nothing is
     * shared**. False if nothing was started (busy, or nothing to share); then [extra] was not touched.
     */
    fun start(
        items: List<ItemV2>,
        options: ShareOptions = ShareOptions(),
        extra: ShareExtra? = null,
        /**
         * P18.7 fix round (I2): a neutral name for some items' copies, **without an extension** (the share adds the
         * type's own, as [neutralCopyName] does). Null: every copy is named as it always was. An item not in the map
         * is named as it always was. Never built from a file's own name.
         */
        names: Map<ObjectId, String>? = null,
    ): Boolean {
        if (running || sheetOpen || (items.isEmpty() && extra == null)) return false
        // Crop and turn are for one photo only; a size applies to every photo.
        val chosen = if (items.size == 1) options else options.copy(crop = null, rotation = 0, covers = emptyList())
        running = true
        cancelled = false
        summary = null
        done = 0
        total = items.size + if (extra != null) 1 else 0
        onlyExtra = items.isEmpty()
        itemProgress = 0f
        val release = holdIdle()
        // §26.14: what is only looked at stays until the share ends, also when its page closes meanwhile.
        val letGo = vault.holdViewCopies(items.map { it.id })
        worker {
            val folder = "${VaultPaths.SHARE}/${newFolderName()}"
            val ready = ArrayList<SharedFile>()
            val notShared = ArrayList<NotShared>()
            var photos = 0
            var videos = 0
            var recordings = 0
            var reportFailed = false
            var extraReleased = false
            val taken = HashSet<String>()
            try {
                files.createDirectories(folder)
                if (extra != null) {
                    val name = uniqueName(extra.name, taken)
                    taken += name
                    val path = "$folder/$name"
                    val made = try {
                        !(cancelled || disposed || vault.isLocked) && files.usableSpace() >= extra.size + SPARE_BYTES &&
                            files.openWrite(path).use { sink -> extra.write(sink) }
                    } catch (e: Exception) {
                        false
                    } finally {
                        extraReleased = true
                        extra.release()
                    }
                    if (made) {
                        ready += SharedFile(path, extra.mimeType)
                    } else {
                        runCatching { files.delete(path) }
                        reportFailed = true
                    }
                    main { done += 1; itemProgress = 0f }
                }
                for (chosenItem in if (reportFailed) emptyList() else items) {
                    val item = vault.asHeld(chosenItem)
                    if (cancelled || disposed || vault.isLocked) break
                    // P21.22 (Owner 2026-11-29: "share as is"): every item leaves as it is stored, nothing removed; only a
                    // smaller or cropped copy the owner chose (P9.3) is a new JPEG.
                    val fresh = item.mediaType != ItemV2.MEDIA_FILE && transform != null && chosen.appliesTo(item)
                    val (mime, ext) = when {
                        fresh -> "image/jpeg" to "jpg"
                        else -> outgoingMime(item.mimeType) to sharedExtension(item.mimeType)
                    }
                    val given = names?.get(item.id)
                    val name = uniqueName(
                        when {
                            given != null -> if (fresh) "$given.jpg" else neutralCopyName(item, given)
                            // P21.25: its own name if it has one; a photo, video or recording with none is numbered.
                            else -> namedCopyName(item, fresh) ?: when (item.mediaType) {
                                ItemV2.MEDIA_FILE -> copyNameFor(item)
                                ItemV2.MEDIA_VIDEO -> "video-${++videos}.$ext"
                                ItemV2.MEDIA_AUDIO -> "recording-${++recordings}.$ext"
                                else -> "photo-${++photos}.$ext"
                            }
                        },
                        taken,
                    )
                    taken += name
                    val path = "$folder/$name"
                    val reason = when {
                        fresh -> copyTransformed(item, chosen, path)
                        // Private gallery: covers drawn over a photo that cannot be made as a fresh copy (or with no way to
                        // make one) would leave uncovered: it is not shared.
                        chosen.covers.isNotEmpty() && item.mediaType == ItemV2.MEDIA_PHOTO -> COVERS_NOT_APPLIED
                        else -> copyAsStored(vault, files, item, path, stop = { cancelled || disposed }) { percent ->
                            main { itemProgress = percent / 100f }
                        }
                    }
                    if (reason == null) ready += SharedFile(path, mime) else if (reason != LOCKED) notShared += NotShared(item, reason)
                    main { done += 1; itemProgress = 0f }
                }
            } catch (e: Exception) {
                // The folder could not be made: nothing is shared.
                if (extra != null && !extraReleased) reportFailed = true
                for (item in items.drop(ready.size + notShared.size)) notShared += NotShared(item, "it could not be copied")
            }
            // The extra is released whatever happened: it holds plaintext.
            if (extra != null && !extraReleased) {
                extraReleased = true
                extra.release()
            }
            val stopped = cancelled
            val locked = vault.isLocked
            if (stopped || locked || disposed || reportFailed || ready.isEmpty()) runCatching { files.deleteRecursively(folder) }
            main {
                release()
                running = false
                if (stopped || locked || vault.isLocked || disposed || reportFailed || ready.isEmpty()) letGo?.let { worker(it) }
                when {
                    locked -> {} // the lock ends the screen; the folder is gone
                    // Asked again here: the vault may have locked, or the screen gone, since the copies were
                    // made. Nothing is launched after a lock, and what was copied is deleted.
                    vault.isLocked || disposed -> worker { runCatching { files.deleteRecursively(folder) } }
                    stopped -> summary = ShareSummary(0, emptyList(), cancelled = true, noApp = false)
                    reportFailed -> summary = ShareSummary(0, emptyList(), cancelled = false, noApp = false, reportFailed = true)
                    ready.isEmpty() -> summary = ShareSummary(0, notShared, cancelled = false, noApp = false)
                    else -> open(folder, ready, notShared, letGo)
                }
            }
        }
        return true
    }

    private fun open(folder: String, ready: List<SharedFile>, notShared: List<NotShared>, letGo: (() -> Unit)?) {
        sheetOpen = true
        val opened = runCatching {
            launcher.launch(ready) {
                sheetOpen = false
                launcher.revokeAll()
                worker { letGo?.invoke(); runCatching { files.deleteRecursively(folder) } }
                if (notShared.isNotEmpty()) summary = ShareSummary(ready.size, notShared, cancelled = false, noApp = false)
            }
        }.getOrDefault(false)
        if (!opened) {
            sheetOpen = false
            launcher.revokeAll()
            worker { letGo?.invoke(); runCatching { files.deleteRecursively(folder) } }
            summary = ShareSummary(0, notShared, cancelled = false, noApp = true)
        }
    }

    /** Writes a smaller or cropped JPEG of [item] to [path] (P9.3). Null if it worked, else why not ([LOCKED] if the vault locked). Worker. */
    private fun copyTransformed(item: ItemV2, options: ShareOptions, path: String): String? {
        if (files.usableSpace() < item.plaintextSize + SPARE_BYTES) return NOT_ENOUGH_SPACE
        return try {
            files.openWrite(path).use { sink -> transform!!(vault, item, options, sink) }
            null
        } catch (e: NotCleanedException) {
            runCatching { files.delete(path) }
            e.message ?: "it could not be made smaller"
        } catch (e: Exception) {
            runCatching { files.delete(path) }
            if (vault.isLocked) LOCKED else "it could not be read"
        }
    }

    /** Stops after the item being copied; nothing is shared. */
    fun cancel() {
        if (running) cancelled = true
    }

    fun dismissSummary() {
        summary = null
    }

    /** The screen is gone (the vault may still be open). A copy in progress stops; the folder is swept at the next lock or launch. */
    fun dispose() {
        disposed = true
    }

    companion object {
        /** Kept free beyond the copy itself, so sharing never fills the phone. */
        const val SPARE_BYTES = 64L shl 20

        private const val LOCKED = COPY_LOCKED
        /** Covers could not be drawn into this photo, so it is not shared uncovered (private gallery). */
        internal const val COVERS_NOT_APPLIED = "its covers could not be drawn on it"
    }
}

/** What a copy returns, in place of a reason, when the vault locked or the copy was stopped. */
internal const val COPY_LOCKED = "\u0000locked"

internal const val NOT_ENOUGH_SPACE = "there is not enough free space on the phone"

/**
 * The name of a file's copy (P16.5): its own name, made safe for a folder
 * ([safeFileName]: no separators, never `..`), with the usual extension for
 * its type when the name has none, else `.bin`.
 */
internal fun copyNameFor(item: ItemV2): String =
    safeFileName(item.originalName, extensionForMime(item.mimeType) ?: "bin")

/** Endings a photo's, video's or recording's name can already have; one of these is not given a second. */
private val MEDIA_NAME_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "tif", "tiff", "heic", "heif", "avif",
    "mp4", "m4v", "mov", "3gp", "mkv", "webm",
    "mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "amr",
)

/**
 * The name of a photo's, video's or recording's copy (P21.25, Owner: "if the file is renamed then it should be shared
 * in the new name"): its own name, made safe for a folder, with its type's extension if it ends in none. [fresh] is a
 * smaller or cropped JPEG, whose name ends in `.jpg`. Null for a file, and for an item with no name.
 */
internal fun namedCopyName(item: ItemV2, fresh: Boolean): String? {
    if (item.mediaType == ItemV2.MEDIA_FILE || item.originalName.isBlank()) return null
    val name = item.originalName.trim()
    val ext = if (fresh) "jpg" else sharedExtension(item.mimeType)
    val own = name.substringAfterLast('.', "").lowercase()
    val keeps = if (fresh) own == "jpg" || own == "jpeg" else own in MEDIA_NAME_EXTENSIONS || ext == "bin"
    if (keeps) return safeFileName(name, ext)
    val stem = if (fresh && own in MEDIA_NAME_EXTENSIONS) name.substringBeforeLast('.') else name
    return safeFileName("$stem.$ext", ext)
}

/**
 * [base] with the extension its copy gets (P18.7 fix round, I2): a file's by its type (`.bin` if unknown), anything
 * else's by what the share makes of it (a HEIC is a `.jpg`). The one place that says it, so the report can print the
 * name a copy will have before it is made. A type that cannot be cleaned is not copied at all.
 */
fun neutralCopyName(item: ItemV2, base: String): String {
    val ext = if (item.mediaType == ItemV2.MEDIA_FILE) extensionForMime(item.mimeType) ?: "bin" else sharedExtension(item.mimeType)
    return "$base.$ext"
}

/** [name], or `name (2).ext`, `name (3).ext`... when [taken] has it, so two copies never overwrite each other. */
internal fun uniqueName(name: String, taken: Set<String>): String {
    if (name !in taken) return name
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var n = 2
    while ("$stem ($n)$ext" in taken) n++
    return "$stem ($n)$ext"
}

/**
 * Writes [item]'s content to [path] exactly as it is stored, streamed chunk by
 * chunk (P16.5: a file shared, or opened in another app). Null if it worked;
 * otherwise why not, or [COPY_LOCKED] when the vault locked or [stop] said so;
 * nothing is then left at [path]. [onPercent] hears each whole percent. Worker.
 */
internal fun copyAsStored(
    vault: UnlockedVaultV2,
    files: VaultFileSystem,
    item: ItemV2,
    path: String,
    stop: () -> Boolean,
    onPercent: (Int) -> Unit = {},
): String? {
    // Room for the copy, and some to spare, before anything is written.
    if (files.usableSpace() < item.plaintextSize + ShareModel.SPARE_BYTES) return NOT_ENOUGH_SPACE
    return try {
        files.openWrite(path).use { sink ->
            vault.openItem(item.id).use { opened ->
                val size = item.plaintextSize.coerceAtLeast(1)
                var written = 0L
                var shown = -1
                opened.reader.readAll { bytes, offset, length ->
                    if (stop() || vault.isLocked) throw CopyStopped()
                    sink.write(bytes, offset, length)
                    written += length
                    val percent = (written * 100 / size).toInt().coerceIn(0, 100)
                    if (percent != shown) {
                        shown = percent
                        onPercent(percent)
                    }
                }
            }
        }
        null
    } catch (e: Exception) {
        runCatching { files.delete(path) }
        if (vault.isLocked || e is CopyStopped) COPY_LOCKED else "it could not be read"
    }
}

private class CopyStopped : Exception()
