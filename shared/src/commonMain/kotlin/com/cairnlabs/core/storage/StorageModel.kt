package com.cairnlabs.core.storage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.ExtrasMoved
import com.cairnlabs.core.engine.v2.ItemOnlyInBackupException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.awayItems
import com.cairnlabs.core.engine.v2.moveExtrasTo
import com.cairnlabs.core.engine.v2.undoMoveExtras
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.RecentlyDeleted
import com.cairnlabs.core.limits.MediaCounts
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.media.DecryptingReader

/** How much the vault holds, and the room left (P16.6, overnight plan decision 12). */
data class StorageReport(
    val photos: Int,
    val photoBytes: Long,
    val videos: Int,
    val videoBytes: Long,
    /** Sound recordings (P18.1). */
    val recordings: Int = 0,
    val recordingBytes: Long = 0,
    /** Notes (P18.3). */
    val notes: Int = 0,
    val noteBytes: Long = 0,
    /** Files: documents and anything else that is not a photo or video (P16.5). */
    val files: Int = 0,
    val fileBytes: Long = 0,
    /** Items of a type this app does not know (from a newer app, or a repair's unknown files). */
    val others: Int,
    val otherBytes: Long,
    /** Items waiting in Recently deleted (P16.2), and what they take on the phone; the kinds above leave them out. */
    val recentlyDeleted: Int = 0,
    val recentlyDeletedBytes: Long = 0,
    /** The encrypted thumbnails on disk. */
    val thumbnailBytes: Long,
    /** Every file in the vault's folder, encrypted, as it takes room on the phone. */
    val onDisk: Long,
    /** What the phone has left. */
    val free: Long,
)

/** Items whose content is the same, byte for byte (P16.6). [items] oldest added first. */
data class DuplicateGroup(val items: List<ItemV2>) {
    /** What deleting every copy but one frees, before encryption's small overhead. */
    val extraBytes: Long get() = items.drop(1).sumOf { it.plaintextSize }
}

/**
 * The storage screen (P16.6): the report, and duplicates found with no new
 * crypto (decision 13). Candidates share a size and a type; each pair is
 * decrypted side by side and compared byte by byte, so only true copies are
 * shown. **Nothing is deleted without the owner choosing**; a delete merges
 * the copies' albums into the one kept first.
 *
 * **The idle lock is not held off**: a lock stops the check, which can be run
 * again. Public calls on the main thread; the work on [worker].
 */
class StorageModel(
    private val vault: UnlockedVaultV2,
    /** Rooted at `filesDir`. */
    private val files: VaultFileSystem,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Milliseconds since the epoch: the date an extra copy goes to Recently deleted (P16.2). */
    private val now: () -> Long,
    private val bufferSize: Int = 64 * 1024,
) {
    var report by mutableStateOf<StorageReport?>(null)
        private set

    /** Null until a check has finished. */
    var duplicates by mutableStateOf<List<DuplicateGroup>?>(null)
        private set

    var checking by mutableStateOf(false)
        private set

    /** 0..1 through the bytes to compare. */
    var progress by mutableStateOf(0f)
        private set

    var deleting by mutableStateOf(false)
        private set

    /** One line on screen: what the last delete or check could not do. */
    var message by mutableStateOf<String?>(null)
        private set

    /** For each group (by its first item's id), the item to keep; the oldest added unless the owner picks another. */
    var keep by mutableStateOf<Map<ObjectId, ObjectId>>(emptyMap())
        private set

    /** The copies the last "Move extra copies" moved, while its Undo is offered (P21.8a); empty otherwise. */
    var moved by mutableStateOf<List<ObjectId>>(emptyList())
        private set

    /** What [undoDelete] puts back besides the items: the albums the kept copies joined, and the check's results. */
    private var undo: CopiesUndo? = null

    private class CopiesUndo(
        /** (album, kept item) for each album a kept item joined for the move. */
        val joined: List<Pair<ObjectId, ObjectId>>,
        /** What the kept items took over from the copies (their timers, stars, notes and links). */
        val moves: List<ExtrasMoved>,
        val groups: List<DuplicateGroup>,
        val keep: Map<ObjectId, ObjectId>,
    )

    @kotlin.concurrent.Volatile
    private var cancelled = false

    @kotlin.concurrent.Volatile
    private var disposed = false

    /** Reads the report on the worker. */
    fun load() {
        worker {
            val made = if (vault.isLocked) null else runCatching { measure() }.getOrNull()
            main { if (made != null && !disposed) report = made }
        }
    }

    private fun measure(): StorageReport {
        val items = vault.items
        val deleted = vault.recentlyDeleted
        // The files of Recently deleted are still on the phone.
        // P17.5: the hidden history items (spec §23) are not counted here either, so turning the history on changes nothing on this page.
        val onDiskItems = vault.manifest.items.filter { !it.isHistoryItem }
        // Phase 11 §4.1: the free limits count with this too, so the two cannot disagree.
        val counted = MediaCounts.of(items)
        val photos = counted.photos
        val videos = counted.videos
        val recordings = items.filter { it.mediaType == ItemV2.MEDIA_AUDIO }
        val notes = items.filter { it.mediaType == ItemV2.MEDIA_NOTE }
        val fileItems = counted.files
        val others = items - photos.toSet() - videos.toSet() - recordings.toSet() - notes.toSet() - fileItems.toSet()
        // §8.4: what is only in a backup takes no room here; the counts, which the free limits use, keep it.
        val away = vault.awayItems()
        fun here(list: List<ItemV2>) = list.sumOf { if (it.id in away) 0L else it.plaintextSize }
        return StorageReport(
            photos = photos.size,
            photoBytes = here(photos),
            videos = videos.size,
            videoBytes = here(videos),
            recordings = recordings.size,
            recordingBytes = here(recordings),
            notes = notes.size,
            noteBytes = here(notes),
            files = fileItems.size,
            fileBytes = here(fileItems),
            others = others.size,
            otherBytes = here(others),
            // Spec v2 §17 (W-15): only the containers this vault names, never the folders, which may
            // also hold a decoy's. Their sizes follow from the index (§8.3, §7).
            recentlyDeleted = deleted.size,
            recentlyDeletedBytes = RecentlyDeleted.sizeOf(deleted) -
                deleted.filter { it.id in away }.sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) },
            thumbnailBytes = onDiskItems.size * ContainerV2.containerSize(ItemKind.THUMBNAIL, 0),
            onDisk = onDiskItems.filter { it.id !in away }.sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) } +
                onDiskItems.size * ContainerV2.containerSize(ItemKind.THUMBNAIL, 0) +
                SHARED_FILES.sumOf { fileBytes("${VaultPaths.LIVE}/$it") },
            free = files.usableSpace(),
        )
    }

    private fun fileBytes(path: String): Long =
        if (files.exists(path) && !files.isDirectory(path)) runCatching { files.size(path) }.getOrDefault(0) else 0

    private companion object {
        /** The files every area shares (spec v2 §1); their sizes say nothing about any one area. */
        val SHARED_FILES = listOf("vault.hdr", "index", "vault.state", "vault.attempts", "inbox.pub")
    }

    /** Finds byte-for-byte copies (decision 13). Cancellable; a lock stops it. */
    fun findDuplicates() {
        if (checking || deleting) return
        checking = true
        cancelled = false
        progress = 0f
        message = null
        clearUndo()
        worker {
            val outcome = runCatching { if (vault.isLocked) null else compareCandidates() }
            main {
                checking = false
                if (disposed || vault.isLocked) return@main
                val groups = outcome.getOrNull()
                when {
                    cancelled -> message = "Stopped. Nothing was deleted."
                    groups == null -> message = "The check could not finish. Try again."
                    else -> {
                        duplicates = groups
                        keep = groups.associate { it.items.first().id to it.items.first().id }
                    }
                }
            }
        }
    }

    /** Groups of true copies, or null if stopped. Worker. */
    private fun compareCandidates(): List<DuplicateGroup>? {
        // §8.4: what is only in a backup cannot be compared, and is left out.
        val away = vault.awayItems()
        val candidates = DuplicateCandidates.of(vault.items.filter { it.id !in away })
        val total = candidates.sumOf { group -> group.sumOf { it.plaintextSize } }.coerceAtLeast(1)
        var compared = 0L
        val found = ArrayList<DuplicateGroup>()
        val a = ByteArray(bufferSize)
        val b = ByteArray(bufferSize)
        try {
            for (group in candidates) {
                // Each item joins the first cluster whose first item it equals, else starts one.
                val clusters = ArrayList<MutableList<ItemV2>>()
                for (item in group) {
                    if (cancelled || disposed || vault.isLocked) return null
                    // A file that left since the listing drops its item out of the check, and only it.
                    while (true) {
                        try {
                            val home = clusters.firstOrNull { same(it.first(), item, a, b) }
                            if (home != null) home += item else clusters += mutableListOf(item)
                            break
                        } catch (e: ItemOnlyInBackupException) {
                            val gone = vault.awayItems()
                            clusters.forEach { c -> c.removeAll { it.id in gone } }
                            clusters.removeAll { it.isEmpty() }
                            if (item.id in gone) break
                        }
                    }
                    compared += item.plaintextSize
                    val shown = (compared.toDouble() / total).toFloat()
                    main { progress = shown }
                }
                val gone = vault.awayItems()
                for (c in clusters.map { c -> c.filter { it.id !in gone } }) if (c.size > 1) found += DuplicateGroup(c.sortedWith(compareBy<ItemV2> { it.addedAt }.thenBy { it.id.toHex() }))
            }
        } finally {
            VaultCrypto.wipe(a)
            VaultCrypto.wipe(b)
        }
        return found.sortedByDescending { it.extraBytes }
    }

    /** True if [x] and [y] decrypt to the same bytes. Plaintext only in [a] and [b], one buffer each at a time. */
    private fun same(x: ItemV2, y: ItemV2, a: ByteArray, b: ByteArray): Boolean {
        DecryptingReader(vault.openItem(x.id)).use { rx ->
            DecryptingReader(vault.openItem(y.id)).use { ry ->
                if (rx.size != ry.size) return false
                var at = 0L
                while (at < rx.size) {
                    if (cancelled || disposed) throw Stopped()
                    val n = minOf(a.size.toLong(), rx.size - at).toInt()
                    readFully(rx, at, a, n)
                    readFully(ry, at, b, n)
                    for (i in 0 until n) if (a[i] != b[i]) return false
                    at += n
                }
                return true
            }
        }
    }

    private fun readFully(reader: DecryptingReader, position: Long, into: ByteArray, length: Int) {
        var done = 0
        while (done < length) {
            val n = reader.readAt(position + done, into, done, length - done)
            if (n <= 0) throw IllegalStateException("the item ended early")
            done += n
        }
    }

    fun cancel() {
        if (checking) cancelled = true
    }

    /** The owner chose [itemId] as the copy to keep in its group. */
    fun choose(group: DuplicateGroup, itemId: ObjectId) {
        if (group.items.none { it.id == itemId }) return
        keep = keep + (group.items.first().id to itemId)
    }

    fun kept(group: DuplicateGroup): ObjectId = keep[group.items.first().id] ?: group.items.first().id

    /** How many items "Delete extra copies" would delete. */
    val extraCount: Int get() = duplicates.orEmpty().sumOf { it.items.size - 1 }

    /**
     * Deletes every copy but the kept one in each group. The kept item first
     * joins every album a deleted copy was in, so no album loses a picture.
     * It takes over the copies' star, note and links, and keeps a timer only if every copy had one ([moveExtrasTo]).
     * The screen asks first; the copies go to Recently deleted (P16.2), one commit per group,
     * and what moved is offered back for a few seconds ([moved], [undoDelete]).
     */
    fun deleteExtraCopies(onDone: () -> Unit = {}) {
        val groups = duplicates ?: return
        if (deleting || checking || groups.isEmpty()) return
        deleting = true
        message = null
        clearUndo()
        val chosen = keep
        val plan = groups.map { group -> kept(group) to group.items.map { it.id } }
        worker {
            var failures = 0
            val moves = ArrayList<ExtrasMoved>()
            val joined = ArrayList<Pair<ObjectId, ObjectId>>()
            for ((keepId, ids) in plan) {
                if (vault.isLocked) break
                val current = vault.items
                val keepItem = current.firstOrNull { it.id == keepId } ?: continue
                val albums = current.filter { it.id in ids && it.id != keepId }.flatMap { it.albumIds }.toSet() - keepItem.albumIds.toSet()
                for (album in albums) {
                    if (runCatching { vault.addToAlbum(album, listOf(keepId)) }.isFailure) failures++ else joined += album to keepId
                }
                val extras = ids.filter { it != keepId }
                if (extras.isEmpty()) continue
                // Never a plain move: a kept copy with a timer would take the photo with it when its time comes.
                runCatching { vault.moveExtrasTo(keepId, extras, now()) }.fold({ if (it != null) moves += it }, { failures += extras.size })
            }
            val after = if (vault.isLocked) null else runCatching { measure() }.getOrNull()
            main {
                deleting = false
                if (disposed || vault.isLocked) return@main
                duplicates = emptyList()
                keep = emptyMap()
                if (after != null) report = after
                message = if (failures > 0) "$failures could not be changed. Run the check again." else null
                if (moves.isNotEmpty()) {
                    undo = CopiesUndo(joined, moves, groups, chosen)
                    moved = moves.flatMap { it.extras }
                }
                onDone()
            }
        }
    }

    /**
     * The Undo of [deleteExtraCopies] (P21.8a): the copies come back as a hand delete's Undo brings items back
     * (timers included), the kept items leave the albums they joined for the move, and the check's results return.
     */
    fun undoDelete(onDone: () -> Unit = {}) {
        val last = undo ?: return
        if (deleting || checking) return
        clearUndo()
        if (vault.isLocked) return
        deleting = true
        message = null
        worker {
            val back = !vault.isLocked && runCatching { vault.undoMoveExtras(last.moves, now()) }.isSuccess
            var left = 0
            if (back) {
                for ((album, keptId) in last.joined) {
                    if (vault.isLocked || runCatching { vault.removeFromAlbum(album, listOf(keptId)) }.isFailure) left++
                }
            }
            val after = if (vault.isLocked) null else runCatching { measure() }.getOrNull()
            main {
                deleting = false
                if (disposed || vault.isLocked) return@main
                if (after != null) report = after
                if (back) {
                    duplicates = last.groups
                    keep = last.keep
                }
                message = when {
                    !back -> "Could not undo. The copies are in Recently deleted."
                    left > 0 -> "The copies are back. A kept copy could not be taken out of an album it joined."
                    else -> null
                }
                onDone()
            }
        }
    }

    /** The Undo bar timed out, or something newer happened. */
    fun clearUndo() {
        undo = null
        moved = emptyList()
    }

    /** What is in Recently deleted now, for the question of [emptyRecentlyDeleted]. */
    fun inRecentlyDeleted(): List<ObjectId> = if (vault.isLocked) emptyList() else vault.recentlyDeleted.map { it.id }

    /**
     * Deletes everything in Recently deleted for good, to free room (P16.2);
     * the screen asks first, and only what it [asked] about goes: what a sync brought in since stays. The report is read again.
     * [onDone] runs on the main thread.
     */
    fun emptyRecentlyDeleted(asked: List<ObjectId> = inRecentlyDeleted(), onDone: () -> Unit = {}) {
        if (deleting || checking) return
        deleting = true
        message = null
        // Copies moved a moment ago are about to be gone for good: nothing is left to undo.
        clearUndo()
        worker {
            val there = if (vault.isLocked) emptySet() else vault.recentlyDeleted.mapTo(HashSet()) { it.id }
            val ids = asked.filter { it in there }
            val failures = RecentlyDeleted.deleteForGood(vault, ids)
            val after = if (vault.isLocked) null else runCatching { measure() }.getOrNull()
            main {
                deleting = false
                if (disposed || vault.isLocked) return@main
                if (after != null) report = after
                message = if (failures > 0) "$failures could not be deleted. Try again." else null
                onDone()
            }
        }
    }

    fun dismissMessage() {
        message = null
    }

    /** The screen is gone: a check in progress stops at the next buffer. */
    fun dispose() {
        disposed = true
        cancelled = true
    }

    private class Stopped : Exception()
}

/** Which items might be copies of each other: the same size and type, two or more (P16.6). */
object DuplicateCandidates {
    fun of(items: List<ItemV2>): List<List<ItemV2>> =
        items.groupBy { it.plaintextSize to it.mimeType.lowercase() }.values.filter { it.size > 1 }
}
