package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames

/** At most this many changes go into one record made at a lock, which must be quick. The rest go at the next. */
internal const val OUTBOX_MAX_OPS = 5_000

/**
 * P35.21: this area's waiting changes as its next change record, sealed while the keys are still open, for a job without
 * them. On the main thread right before a lock: no file is read and no lock taken, everything comes from the one
 * immutable index. Null when there is nothing to send. [last] is the outbox before this one; it is returned itself when
 * it already says it all.
 *
 * A record is read in order, so it holds the waiting changes up to the first that names a photo whose smaller copy
 * (§26.10) is not made yet: that can only be done while the vault is open, and the original is not sent instead. A copy
 * puts its photo a second time, so of photos added together with only some copies made, none goes before the next unlock.
 */
internal fun UnlockedVaultV2.sealOutbox(last: Outbox?, random: (Int) -> ByteArray): Outbox? {
    if (!mayUseDriveSync) return null
    val index = manifest
    val state = index.sync?.takeIf { !it.takenOver } ?: return null
    val chain = last?.takeIf { it.setId == state.setId && it.deviceId == state.deviceId && it.committedN == state.nextN }
    val before = if (chain == null) 0 else if (chain.sent) chain.before + chain.ops else chain.before
    val n = if (chain == null) state.nextN else if (chain.sent) chain.n + 1 else chain.n
    val waiting = state.pending?.ops.orEmpty().drop(before)
    if (waiting.isEmpty()) return null

    val byId = index.items.associateBy { it.id }
    val copies = index.driveCopies()
    fun piecesOf(count: Int): List<String> {
        val pieces = LinkedHashSet<String>()
        for (op in waiting.take(count)) {
            val item = op.targetItem?.let { byId[it] } ?: continue // deleted for good, in this same record: it needs no file
            if (op.kind == SyncOp.PUT_ITEM) pieces += SyncNames.blob(copies[item.id]?.id ?: item.id)
            if (op.kind == SyncOp.PUT_ITEM || op.setsThumb) pieces += SyncNames.thumb(item.thumbId)
        }
        return pieces.toList()
    }
    val unsent = chain?.takeIf { !it.sent && it.ops <= waiting.size }
    val mayEnd = endsThatLeaveNothingHalf(waiting)
    // What an earlier lock found ready stays ready while its files are the same: "tried and not kept" is forgotten at
    // each unlock. Not once the quality was changed.
    val already = unsent?.ops?.takeIf { n -> mayEnd(n) && waiting.drop(n).none { it.kind == SyncOp.QUALITY } && piecesOf(n) == unsent.pieces } ?: 0
    val count = maxOf(already, (readyOps(state, byId, copies, waiting) downTo 0).first(mayEnd))
    if (count == 0) return null
    val all = count == waiting.size
    val pieces = piecesOf(count)
    // Changes are only ever added at the end, so the same number of them are the same ones.
    if (unsent != null && unsent.ops == count && unsent.all == all && unsent.pieces == pieces) return unsent

    val record = DeviceRecordV1.sealChange(SyncChange(waiting.take(count)), keys.syncKey, vaultId, area, state.deviceId, n, random)
    return Outbox(
        setId = state.setId, deviceId = state.deviceId, committedN = state.nextN, n = n, before = before, ops = count,
        all = all, items = index.items.size, sent = false, pieces = pieces, record = record,
    )
}

private val SyncOp.setsThumb: Boolean get() = kind == SyncOp.SET_FIELDS && ItemFields.THUMB_ID in fields

/**
 * Where a record of the first of [waiting] may end: not between a change that names a file of an item and a later one that
 * names another for it, or deletes it for good. The files sent are the item's of now, so what came first would name one
 * that is not on Drive. One pass, whatever the order (rule 5).
 */
private fun endsThatLeaveNothingHalf(waiting: List<SyncOp>): (Int) -> Boolean {
    val first = HashMap<ObjectId, Int>()
    val last = HashMap<ObjectId, Int>()
    waiting.forEachIndexed { i, op ->
        val id = op.targetItem ?: return@forEachIndexed
        val names = op.kind == SyncOp.PUT_ITEM || op.setsThumb
        if (names && id !in first) first[id] = i
        if (id in first && (names || op.kind == SyncOp.PURGE)) last[id] = i
    }
    val change = IntArray(waiting.size + 2)
    for ((id, from) in first) {
        change[from + 1]++
        change[last.getValue(id) + 1]--
    }
    val ok = BooleanArray(waiting.size + 1)
    var open = 0
    for (end in ok.indices) {
        open += change[end]
        ok[end] = open == 0
    }
    return { ok[it] }
}

/** How many of [waiting] come before the first that cannot go yet, and no more than [OUTBOX_MAX_OPS]. */
private fun UnlockedVaultV2.readyOps(state: SyncState, byId: Map<ObjectId, ItemV2>, copies: Map<ObjectId, DriveCopy>, waiting: List<SyncOp>): Int {
    val some = waiting.take(OUTBOX_MAX_OPS)
    val quality = PhotoQuality.of(state.meta.quality)
    val absent = state.contentAbsent.toHashSet()
    val notYet = some.indexOfFirst { op ->
        op.kind == SyncOp.PUT_ITEM && byId[op.item!!.id]?.let {
            it.pendingFold != null || wantsDriveCopy(it, quality, copies[it.id], it.id in absent)
        } == true
    }
    return if (notYet < 0) some.size else notYet
}

/**
 * §26.10: [item] goes to Drive as a smaller copy at [quality] that this phone has not made yet. False for one whose copy
 * was tried and not kept ([SkippedCopies]): it goes as it is. [absent]: the photo is held here only as its copy.
 */
internal fun UnlockedVaultV2.wantsDriveCopy(item: ItemV2, quality: PhotoQuality, copy: DriveCopy?, absent: Boolean, skipped: SkippedCopies = driveCopySkipped): Boolean =
    quality != PhotoQuality.ORIGINAL && item.mediaType == ItemV2.MEDIA_PHOTO && item.pendingFold == null && !absent &&
        copy?.level != quality.level && PhotoQuality.copies(item.mimeType) && !skipped.has(item.id, quality)
