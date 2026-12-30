package com.cairnlabs.core.storage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.gallery.ThumbnailSource

/**
 * Storage > Clean up > Similar photos (private gallery 3a, built on Owner's go-ahead of 2026-12-23, awaiting his check;
 * spec: the plan, "Similar photos"). Runs [SimilarPhotos.find] on the vault's worker, never holds off the idle lock, and
 * keeps nothing: leaving the page ([dispose]) or a lock ends the run and drops every result.
 *
 * Nothing is chosen in advance. What the owner chooses goes to Recently deleted only, with Undo.
 *
 * [luma] gives a photo's thumbnail as brightness (the host decodes it; null when it has none that opens).
 */
class SimilarPhotosModel<I>(
    private val vault: UnlockedVaultV2,
    private val luma: (ItemV2) -> LumaPicture?,
    private val thumbnails: ThumbnailSource<I>,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
) : ThumbnailRequests<I> {
    /** Null until a run has ended. */
    var groups by mutableStateOf<List<List<ItemV2>>?>(null)
        private set

    /** While running: photos looked at, and how many there are. */
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    /** Photos that could not be read in the last run, so were left out. */
    var unread by mutableStateOf(0)
        private set

    var chosen by mutableStateOf<Set<ObjectId>>(emptySet())
        private set

    var moving by mutableStateOf(false)
        private set

    /** What the last move put in Recently deleted, for Undo; empty when there is nothing to undo. */
    var moved by mutableStateOf<List<ObjectId>>(emptyList())
        private set

    var failed by mutableStateOf(false)
        private set

    @kotlin.concurrent.Volatile
    private var stopped = false

    /** Each run's number, so a stopped run still finishing on the worker never shows its groups. */
    @kotlin.concurrent.Volatile
    private var run = 0

    private var lastGroups: List<List<ItemV2>>? = null

    val running: Boolean get() = progress != null

    fun find() {
        if (running || moving || vault.isLocked) return
        stopped = false
        chosen = emptySet()
        failed = false
        clearUndo()
        progress = 0 to 0
        val mine = ++run
        fun over() = stopped || run != mine || vault.isLocked
        worker {
            var misses = 0
            val found = runCatching {
                SimilarPhotos.find(
                    vault.items,
                    read = { item -> luma(item).also { if (it == null) misses++ } },
                    stopped = ::over,
                    onProgress = { done, total -> main { if (!over()) progress = done to total } },
                )
            }.getOrNull()
            main {
                if (run != mine) return@main
                progress = null
                if (over()) return@main
                if (found == null) failed = true else groups = found
                unread = misses
            }
        }
    }

    /** The Stop button. */
    fun stop() {
        stopped = true
        run++
        progress = null
    }

    fun toggle(item: ItemV2) {
        if (moving) return
        chosen = if (item.id in chosen) chosen - item.id else chosen + item.id
    }

    /** True when every photo of at least one group is chosen: the question says so. */
    val wholeGroups: Int get() = groups.orEmpty().count { g -> g.all { it.id in chosen } }

    /** Moves what is chosen to Recently deleted, in one commit; the groups lose those photos. */
    fun moveChosen(onDone: () -> Unit = {}) {
        val ids = chosen.toList()
        if (ids.isEmpty() || moving || running || vault.isLocked) return
        moving = true
        failed = false
        val before = groups
        worker {
            val ok = !vault.isLocked && runCatching { vault.moveToRecentlyDeleted(ids, now()) }.isSuccess
            main {
                moving = false
                if (vault.isLocked) return@main
                if (ok) {
                    lastGroups = before
                    groups = before?.map { g -> g.filter { it.id !in ids } }?.filter { it.size > 1 }
                    chosen = emptySet()
                    moved = ids
                } else {
                    failed = true
                }
                onDone()
            }
        }
    }

    /** The Undo bar: the photos come back and the groups as they were. */
    fun undo() {
        val ids = moved
        if (ids.isEmpty() || moving || vault.isLocked) return
        val back = lastGroups
        clearUndo()
        moving = true
        worker {
            val ok = !vault.isLocked && runCatching { vault.undoDelete(ids, now()) }.isSuccess
            main {
                moving = false
                if (vault.isLocked) return@main
                if (ok) groups = back else failed = true
            }
        }
    }

    fun clearUndo() {
        moved = emptyList()
        lastGroups = null
    }

    @kotlin.concurrent.Volatile
    private var disposed = false

    override fun cachedThumbnail(id: ObjectId): ThumbnailLease<I>? =
        if (disposed || vault.isLocked) null else runCatching { thumbnails.leaseIfCached(id) }.getOrNull()

    override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<I>?) -> Unit): () -> Unit {
        var cancelled = false
        worker {
            if (cancelled || disposed || vault.isLocked) return@worker
            val lease = runCatching { thumbnails.lease(id) }.getOrNull()
            main { if (cancelled || disposed) lease?.close() else onReady(lease) }
        }
        return { cancelled = true }
    }

    /** The page is gone, or the vault locked: the run ends and nothing found is kept. */
    fun dispose() {
        if (disposed) return
        disposed = true
        runCatching { thumbnails.close() }
        stopped = true
        progress = null
        groups = null
        chosen = emptySet()
        clearUndo()
    }

    companion object {
        const val TITLE = "Similar photos"
        const val DETAIL = "Finds photos that look almost the same. Nothing is deleted unless you choose."
        const val FIND = "Find similar photos"
        const val STOP = "Stop"
        const val LOOK_CLOSELY = "Look closely: small differences may not show here."
        const val NONE = "No similar photos found."
        const val SOME_UNREAD = "Some photos could not be read, so they were left out."
        const val LARGEST = "Largest"
        const val FAILED = "Something went wrong. Try again."

        fun looking(done: Int, total: Int) = "Looking at $done of $total"

        fun moveQuestion(n: Int) = if (n == 1) "Move 1 photo to Recently deleted?" else "Move $n photos to Recently deleted?"

        fun wholeGroupsNote(groups: Int) = if (groups == 1) "This is every photo in 1 group." else "This is every photo in $groups groups."

        fun movedText(n: Int) = if (n == 1) "1 photo moved to Recently deleted" else "$n photos moved to Recently deleted"

        fun moveButton(n: Int) = if (n == 1) "Move 1 to Recently deleted" else "Move $n to Recently deleted"
    }
}
