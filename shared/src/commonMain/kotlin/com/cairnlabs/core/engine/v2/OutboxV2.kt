package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.namesFile

/** At most this many changes go into one record made at a lock, which must be quick. The rest go at the next. */
internal const val OUTBOX_MAX_OPS = 5_000

/**
 * P35.21: this area's waiting changes as its next change record, sealed while the keys are still open, for a job without
 * them. On the main thread right before a lock: no file is read and no lock taken, everything comes from the one
 * immutable index and what an earlier look found missing ([lookForFiles]). In a vault locked before anyone looked nothing
 * counts as missing: should a file be, the job writes no record ([com.cairnlabs.core.backup.auto.OutboxEnd.WAITS]). [mayLook],
 * never at a lock: the two folders may be listed for it. Null when there is nothing to send. [last] is the outbox before this one; it is returned itself when
 * it already says it all.
 *
 * A record is read in order, so it holds the waiting changes up to the first that names a photo whose smaller copy
 * (§26.10) is not made yet: that can only be done while the vault is open, and the original is not sent instead. P36.18:
 * those photos stand at the end of what waits ([com.cairnlabs.core.sync.PendingChanges]), so they hold up nothing else. So do
 * items whose file is not on this phone: a job that cannot open one would write no record at all.
 */
internal fun UnlockedVaultV2.sealOutbox(last: Outbox?, random: (Int) -> ByteArray, mayLook: Boolean = false): Outbox? {
    if (!mayUseDriveSync) return null
    val index = manifest
    val state = index.sync?.takeIf { !it.takenOver } ?: return null
    val chain = last?.takeIf { it.setId == state.setId && it.deviceId == state.deviceId && it.committedN == state.nextN }
    val before = if (chain == null) 0 else if (chain.sent) chain.before + chain.ops else chain.before
    val n = if (chain == null) state.nextN else if (chain.sent) chain.n + 1 else chain.n
    // From here on no commit moves these changes: a record that holds them is known by their number.
    driveSealed = state.nextN to before + if (chain == null || chain.sent) 0 else chain.ops
    val waiting = state.pending?.ops.orEmpty().drop(before)
    if (waiting.isEmpty()) return null

    val byId = index.items.associateBy { it.id }
    val copies = index.driveCopies()
    val files = driveFiles ?: if (mayLook) findFiles(index) else DriveFiles(emptySet(), emptySet(), emptySet())
    // §8.4: the job opens every file of its record, and the list says that these are not here.
    val noFile = index.listedItems().filterTo(files.notReady.toHashSet()) { it !in driveHolds }
    fun piecesOf(count: Int): List<String> {
        val pieces = LinkedHashSet<String>()
        for (op in waiting.take(count)) {
            val item = op.targetItem?.let { byId[it] } ?: continue // deleted for good, in this same record: it needs no file
            val file = SyncNames.blob(copies[item.id]?.id ?: item.id)
            if (op.kind == SyncOp.PUT_ITEM || op.setsThumb && file in driveLacks) pieces += file
            if ((op.kind == SyncOp.PUT_ITEM || op.setsThumb) && item.thumbId !in files.noThumb) pieces += SyncNames.thumb(item.thumbId)
        }
        return pieces.toList()
    }
    val unsent = chain?.takeIf { !it.sent && it.ops <= waiting.size }
    val mayEnd = endsThatLeaveNothingHalf(waiting)
    // What an earlier lock found ready stays ready while its files are the same: "tried and not kept" is forgotten at
    // each unlock. Not once the quality was changed.
    val already = unsent?.ops?.takeIf { n -> mayEnd(n) && waiting.drop(n).none { it.kind == SyncOp.QUALITY } &&
        waiting.take(n).none { it.kind == SyncOp.PUT_ITEM && it.targetItem!! in noFile } && piecesOf(n) == unsent.pieces } ?: 0
    val count = maxOf(already, (readyOps(state, byId, copies, waiting, noFile) downTo 0).first(mayEnd))
    if (count == 0) return null
    driveSealed = state.nextN to before + count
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

/**
 * At an unlock, or when a set starts: what the outbox [last] found there tells of this vault's waiting changes, how many a
 * sealed record holds ([UnlockedVaultV2.driveSealed]) and, P36.18, which photos the job has sent already in the form their
 * record names ([UnlockedVaultV2.driveHolds]). Those need no copy now, and there may be no Wi-Fi to look.
 */
internal fun UnlockedVaultV2.goesOnFrom(last: Outbox?) {
    driveSealed = last?.let { it.committedN to it.before + it.ops } ?: (0L to 0)
    driveNamed = emptySet()
    val state = activeSync ?: return
    if (last == null || last.setId != state.setId || last.deviceId != state.deviceId || last.committedN != state.nextN) return
    val sent = last.before + if (last.sent) last.ops else 0
    driveNamed = state.pending?.ops.orEmpty().take(sent).mapNotNullTo(HashSet()) { op -> op.targetItem?.takeIf { op.kind == SyncOp.PUT_ITEM } }
    driveHolds += driveNamed
}

/**
 * docs/DESIGN_CLOUD_2.md, part B, at the opening: the job sent [box] while the vault was locked, so what it holds is on Drive. As the push
 * of a sync does on finding the record there ([com.cairnlabs.core.sync.SetSync.push]), but from the outbox's own mark: those changes no
 * longer wait, and the next record has the next number. In one commit; the caller lets go of the outbox after it.
 *
 * Only for this very place in this set. The record is opened with the area's key and has to hold the changes that wait where the
 * outbox says; if anything does not fit, nothing changes, and the next sync finds the record on Drive.
 */
internal fun UnlockedVaultV2.takeSentRecord(box: Outbox): Boolean = change {
    if (!mayUseDriveSync || !box.sent) return@change false
    val state = activeSync ?: return@change false
    if (box.setId != state.setId || box.deviceId != state.deviceId || box.n < state.nextN) return@change false
    val sameRun = box.committedN == state.nextN
    val waiting = state.pending?.ops.orEmpty()
    val rest = if (box.record.isEmpty()) {
        // It stands for the records before one that was taken back ([Outbox.recordBefore]): only their number is known.
        if (!sameRun || waiting.size < box.ops) return@change false
        waiting.drop(box.ops)
    } else {
        val written = runCatching { DeviceRecordV1.openChange(box.record, keys.syncKey, vaultId, area, state.deviceId, box.n) }
            .getOrNull()?.ops?.toHashSet() ?: return@change false
        // A commit that came between its seal and now moved the number on, and what went before it with that.
        val before = if (sameRun) box.before else 0
        if (sameRun && (waiting.size < before + box.ops || waiting.subList(before, before + box.ops).any { it !in written })) return@change false
        waiting.drop(before).filter { it !in written }
    }
    val sent = state.copy(
        nextN = box.n + 1,
        // Removals of purges in that record can wait for it now; if none is left, every purge was in it or earlier.
        removals = if (rest.none { it.kind == SyncOp.PURGE }) state.removals.map { if (it.n == 0L) it.copy(n = box.n) else it } else state.removals,
    )
    // Under a new number no sealed record counts them any more.
    val ops = pendingChanges(sent)?.arrange(rest) ?: rest
    commitIndex(manifest.copy(generation = manifest.generation + 1, sync = sent.copy(pending = SyncChange(ops).takeIf { ops.isNotEmpty() })), recordSync = false)
    driveSealed = sent.nextN to 0
    driveNamed = emptySet()
    true
}

private val SyncOp.setsThumb: Boolean get() = kind != SyncOp.PUT_ITEM && namesFile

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
private fun UnlockedVaultV2.readyOps(state: SyncState, byId: Map<ObjectId, ItemV2>, copies: Map<ObjectId, DriveCopy>, waiting: List<SyncOp>, noFile: Set<ObjectId>): Int {
    val some = waiting.take(OUTBOX_MAX_OPS)
    val waits = waitsForCopy(state)
    val notYet = some.indexOfFirst { op ->
        op.kind == SyncOp.PUT_ITEM && byId[op.item!!.id]?.let {
            it.pendingFold != null || it.id in noFile || waits(it, copies[it.id])
        } == true
    }
    return if (notYet < 0) some.size else notYet
}
