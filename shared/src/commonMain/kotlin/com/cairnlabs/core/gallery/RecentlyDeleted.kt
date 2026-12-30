package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2

/** Where a tile or the viewer gets a thumbnail from: the gallery, or Recently deleted (P16.2). */
interface ThumbnailRequests<I> {
    /**
     * Loads item [id]'s thumbnail on the worker and hands the lease to [onReady]
     * on the main thread; returns a function that cancels (a late load closes
     * its own lease).
     */
    fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<I>?) -> Unit): () -> Unit

    /**
     * A lease on [id]'s thumbnail if it is already in memory, at once (P22 B2); the caller closes it. Null
     * otherwise, and once the screen is gone or the vault is locked: then ask [requestThumbnail]. Main thread.
     */
    fun cachedThumbnail(id: ObjectId): ThumbnailLease<I>?
}

/** The rules of Recently deleted (P16.2). */
object RecentlyDeleted {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** What [deleted] takes on the phone, as a backup would count it (also what Empty frees). */
    fun sizeOf(deleted: List<ItemV2>): Long =
        deleted.sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) + ContainerV2.containerSize(ItemKind.THUMBNAIL, 0) }

    /**
     * Deletes [ids] for good, each by destroying its key first, and returns how
     * many could not be deleted. One that is no longer in Recently deleted, since
     * another phone brought it back, stays and is no failure. **The only place besides the engine's own
     * 30-day purge that reaches the for-good delete** (P16.2); worker thread.
     */
    fun deleteForGood(vault: UnlockedVaultV2, ids: Collection<ObjectId>): Int {
        var failed = 0
        for (id in ids) {
            if (vault.isLocked || runCatching { vault.deleteFromRecentlyDeleted(id) }.isFailure) failed++
        }
        return failed
    }

    /**
     * Whole days before an item is deleted for good: 30 on the day it was
     * deleted, 1 on the last day, never below 1 (an item due but not yet
     * purged) and never above 30 (the phone's clock moved back, decision 8).
     */
    fun daysLeft(deletedAt: Long, now: Long): Int {
        val remaining = UnlockedVaultV2.RETENTION_MS - (now - deletedAt)
        val days = (remaining + DAY_MS - 1) / DAY_MS
        return days.coerceIn(1L, 30L).toInt()
    }

    /**
     * Deletes for good what has been here 30 days, on the worker, then calls
     * [onChanged] on the main thread if anything went (or the attempt failed:
     * the screen re-reads either way). Started once the gallery or the Recently
     * deleted screen is on screen, never inside the unlock (the duress erase
     * must stay the first thing a duress unlock does), and never while a
     * duress erase is due. A failure is swallowed and tried again next time.
     */
    fun purgeInBackground(
        vault: UnlockedVaultV2,
        worker: (() -> Unit) -> Unit,
        main: (() -> Unit) -> Unit,
        now: () -> Long,
        onChanged: () -> Unit,
    ) {
        worker {
            if (vault.isLocked || vault.duressEraseDue) return@worker
            val gone = runCatching { vault.purgeExpired(now()) }.getOrNull()
            if (gone != 0) main { onChanged() }
        }
    }
}

/**
 * The Recently deleted screen's state and work (P16.2), kept apart from the
 * composables so the JVM tests reach it. Public calls on the main thread;
 * vault work through [worker], results through [main]. Thumbnails are leased
 * from [thumbnails] while a tile is on screen, as in [GalleryModel].
 */
class RecentlyDeletedModel<I>(
    private val vault: UnlockedVaultV2,
    private val thumbnails: ThumbnailSource<I>,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Milliseconds since the epoch. */
    val now: () -> Long,
) : ThumbnailRequests<I> {
    /** What is in Recently deleted, newest deletion first. */
    var items by mutableStateOf(vault.recentlyDeleted)
        private set

    /** The size of everything in Recently deleted on disk, as a backup would count it. */
    var totalBytes by mutableStateOf(sizeOf(vault.recentlyDeleted))
        private set

    var selection by mutableStateOf<Set<ObjectId>>(emptySet())
        private set

    /** A restore or delete is running. */
    var busy by mutableStateOf(false)
        private set

    /** How many items of the last delete could not be deleted. */
    var failures by mutableStateOf(0)
        private set

    private var disposed = false

    /** When the screen opens: what is 30 days old goes for good (P16.2), and the list is read again. */
    fun start() = RecentlyDeleted.purgeInBackground(vault, worker, main, now) { refresh() }

    private fun sizeOf(deleted: List<ItemV2>): Long = RecentlyDeleted.sizeOf(deleted)

    /** What the viewer pages through: photos and videos only, in the grid's order. */
    val viewable: List<ItemV2>
        get() = items.filter { it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO }

    /** Re-reads the vault's index. */
    fun refresh() {
        if (disposed || vault.isLocked) return
        val deleted = vault.recentlyDeleted
        items = deleted
        totalBytes = sizeOf(deleted)
        val shown = deleted.mapTo(HashSet()) { it.id }
        selection = selection.filterTo(mutableSetOf()) { it in shown }
    }

    fun toggle(id: ObjectId) {
        selection = if (id in selection) selection - id else selection + id
    }

    fun clearSelection() {
        selection = emptySet()
    }

    /** The failure notice was read (the viewer's dialog, P16.2). */
    fun dismissFailures() {
        failures = 0
    }

    fun restoreSelected(onDone: (Boolean) -> Unit = {}) = restore(selection.toList(), onDone)

    fun deleteNowSelected(onDone: (Boolean) -> Unit = {}) = deleteNow(selection.toList(), onDone)

    /** Brings [ids] back, in one commit. [onDone] runs on the main thread with true if it worked. */
    fun restore(ids: List<ObjectId>, onDone: (Boolean) -> Unit = {}) {
        if (ids.isEmpty() || busy) return
        busy = true
        failures = 0
        worker {
            val ok = !vault.isLocked && runCatching { vault.restore(ids) }.isSuccess
            main {
                busy = false
                if (!ok) failures = ids.size
                selection = emptySet()
                refresh()
                onDone(ok)
            }
        }
    }

    /** Deletes [ids] for good, each by destroying its key first (spec v2 section 12). */
    fun deleteNow(ids: List<ObjectId>, onDone: (Boolean) -> Unit = {}) {
        if (ids.isEmpty() || busy) return
        busy = true
        failures = 0
        worker {
            val failed = RecentlyDeleted.deleteForGood(vault, ids)
            main {
                busy = false
                failures = failed
                selection = emptySet()
                refresh()
                onDone(failed == 0)
            }
        }
    }

    /** Deletes for good everything in Recently deleted that the owner was [asked] about; what came in since stays. */
    fun empty(asked: Set<ObjectId> = items.mapTo(HashSet()) { it.id }, onDone: (Boolean) -> Unit = {}) =
        deleteNow(items.map { it.id }.filter { it in asked }, onDone)

    override fun cachedThumbnail(id: ObjectId): ThumbnailLease<I>? =
        if (disposed || vault.isLocked) null else runCatching { thumbnails.leaseIfCached(id) }.getOrNull()

    /** As [GalleryModel.requestThumbnail]. */
    override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<I>?) -> Unit): () -> Unit {
        var cancelled = false
        worker {
            if (cancelled || vault.isLocked) return@worker
            val lease = runCatching { thumbnails.lease(id) }.getOrNull()
            main {
                if (cancelled || disposed) lease?.close() else onReady(lease)
            }
        }
        return { cancelled = true }
    }

    fun trimMemory() = thumbnails.clear()

    /** The vault locked, and the screen goes later (iPhone): nothing of what was listed stays here. */
    fun locked() {
        items = emptyList()
        totalBytes = 0
        selection = emptySet()
    }

    /** The screen is gone (the vault may still be open): wipe its thumbnails. */
    fun dispose() {
        disposed = true
        runCatching { thumbnails.close() }
    }
}
