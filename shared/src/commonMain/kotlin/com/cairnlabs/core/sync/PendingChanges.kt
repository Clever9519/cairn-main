package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.quality.PhotoQuality

/**
 * P36.18, §26.10: whether a photo that is not on Drive yet still has to be made ready for [quality]: it has no copy at that
 * level, or, at Original, it has one. [settled] knows the photos that go as they stand: a copy was tried and not kept, one
 * form is on Drive already, or the photo is held here only as its copy.
 */
internal fun waitsForCopy(item: ItemV2, copy: DriveCopy?, quality: PhotoQuality, settled: (ObjectId) -> Boolean): Boolean =
    item.mediaType == ItemV2.MEDIA_PHOTO && item.pendingFold == null && PhotoQuality.copies(item.mimeType) &&
        (if (quality == PhotoQuality.ORIGINAL) copy != null else copy?.level != quality.level) && !settled(item.id)

/**
 * P36.18: the order of `SyncState.pending`. Without keys a job sends one record of the first changes, up to the first photo
 * that waits for its copy ([com.cairnlabs.core.engine.v2.sealOutbox]). So the waiting photos stand last, with whatever else
 * changed on them, and a new video or a finished copy goes in front of them.
 *
 * [floor]: that many changes may be in a sealed record already. Those never move, since the record is known by their number.
 */
internal class PendingChanges(
    private val floor: Int,
    private val quality: PhotoQuality,
    /** Its file is not on this phone, so it stands with those that wait. */
    private val noFile: (ObjectId) -> Boolean = { false },
    private val settled: (ObjectId) -> Boolean = { false },
) {

    private fun waits(op: SyncOp): Boolean =
        op.kind == SyncOp.PUT_ITEM && (noFile(op.item!!.id) || waitsForCopy(op.item, op.meta?.driveCopy, quality, settled))

    private fun startOfWaiting(ops: List<SyncOp>): Int {
        for (i in minOf(floor, ops.size) until ops.size) if (waits(ops[i])) return i
        return ops.size
    }

    /** [ops] and what a commit adds to them. */
    fun add(ops: List<SyncOp>, new: List<SyncOp>): List<SyncOp> {
        val at = startOfWaiting(ops)
        if (at == ops.size) return ops + arrange(new)
        val last = (ops.subList(at, ops.size) + new).filter(::waits).mapTo(HashSet()) { it.targetItem }
        val (behind, front) = new.partition { it.targetItem != null && it.targetItem in last }
        return ops.subList(0, at) + front + ops.subList(at, ops.size) + behind
    }

    /**
     * [puts] say all of their items as they are now, so they take the place of what waited on them. Not of a change that is later than its put, as when that one
     * goes below a delete that waits for the owner ([LocalRecord.setCopies]): it keeps its own clock.
     */
    fun replace(ops: List<SyncOp>, puts: List<SyncOp>): List<SyncOp> {
        val from = minOf(floor, ops.size)
        val clocks = puts.filter { it.kind == SyncOp.PUT_ITEM }.associate { it.targetItem to it.clock }
        return add(ops.subList(0, from) + ops.subList(from, ops.size).filter { op -> op.kind == SyncOp.PURGE || (op.targetItem?.let { clocks[it] } ?: 0L) < op.clock }, puts)
    }

    /** [ops] in their order again, those a sealed record may hold as they are. */
    fun settle(ops: List<SyncOp>): List<SyncOp> = minOf(floor, ops.size).let { ops.subList(0, it) + arrange(ops.subList(it, ops.size)) }

    /** Only for changes no sealed record counts. */
    fun arrange(ops: List<SyncOp>): List<SyncOp> {
        val last = ops.filter(::waits).mapTo(HashSet()) { it.targetItem }
        if (last.isEmpty()) return ops
        val (behind, front) = ops.partition { it.targetItem != null && it.targetItem in last }
        return front + behind
    }
}
