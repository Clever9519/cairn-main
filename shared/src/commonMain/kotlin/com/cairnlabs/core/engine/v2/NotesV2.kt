package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.LockedNotes
import com.cairnlabs.core.backup.set.LockedRemove
import com.cairnlabs.core.backup.set.LockedSnap
import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.SetLook
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames

/*
 * docs/DESIGN_CLOUD_2.md, part B: what a job without keys needs of the open vault beside the change record ([sealOutbox]): this phone's `seen` and
 * `info`, a snapshot now and then, and the names of the files that may leave Drive. Until step 2 every sync at an unlock wrote and did all this.
 */

/** What [sealNotes] made. [purged]: files that the set still has of items deleted here; no job is to fetch those. */
internal class NotesAtLock(val notes: LockedNotes, val remove: LockedRemove?, val purged: List<String>)

/** Where the waiting changes stand beside [box], the outbox that is there or is about to be: up to which number they went or go with it, and how many are left over. */
private class Standing(val through: Long, val left: List<SyncOp>, val after: ByteArray?)

private fun standing(state: SyncState, box: Outbox?): Standing {
    val waiting = state.pending?.ops.orEmpty()
    val run = box?.takeIf { it.setId == state.setId && it.deviceId == state.deviceId && it.committedN == state.nextN } ?: return Standing(state.nextN - 1, waiting, null)
    // One that went is behind the next number of the index, which has not heard of it yet; one that has not gone has to go first.
    return Standing(run.n, waiting.drop(run.before + run.ops), if (run.sent) null else VaultCrypto.hash(run.record))
}

/**
 * Right before a lock, on the main thread, behind [sealOutbox] and under its rules: no file is read and no lock taken. [next] is what that one
 * gave, or, when it had nothing to seal, the [last] outbox stands. [account]: the one Drive backup is on, for a phone that has not heard of its set since
 * the unlock ([UnlockedVaultV2.setLook]). [needsSync] is handed on. Null: this area has no place in a set, or nobody knows on which account.
 *
 * **`seen` is leave for the others to delete files** (§26.9). So there is none while deletes wait for the owner, and none while anything this phone has to
 * say is not ready to go, which may be the very change that keeps an item: then its file stays on Drive a little longer. For the same two reasons nothing is
 * cleared then. `info` is written once a day, or when what this phone relies on changed (§26.14).
 */
internal fun UnlockedVaultV2.sealNotes(last: Outbox?, next: Outbox?, account: String?, needsSync: Boolean, nowMs: Long, random: (Int) -> ByteArray): NotesAtLock? {
    if (!mayUseDriveSync) return null
    val index = manifest
    val state = index.sync?.takeIf { !it.takenOver } ?: return null
    val look = setLook?.takeIf { it.setId == state.setId }
    val place = look?.place ?: account?.takeIf { it.isNotEmpty() } ?: return null
    val tag = LockedLists.tagOf(place)
    val at = standing(state, next ?: last)
    val all = at.left.isEmpty()
    val settled = all && state.heldDeletes == null
    val relies = SetSync.reliesOn(index, state.setId, place)
    val me = state.deviceId

    fun counter(before: Long) = maxOf(before + 1, Hlc.next(state.clock, nowMs))
    fun seen(marks: List<SyncMark>, n: Long, relying: Boolean) = DeviceRecordV1.sealSeen(marks, keys.syncKey, vaultId, area, me, n, random, relying)
    fun info(d: SyncDevice, n: Long) = DeviceRecordV1.sealInfo(d, keys.syncKey, vaultId, area, me, n, random)
    val seenDue = settled && (look?.seen != state.seen || look?.relying != relies > 0)
    // One that says "I am about to delete the set" is a sync's to take back.
    val known = look?.info?.takeIf { it.deletingAt == 0L }
    val infoDue = known != null && (nowMs - known.lastSeen > SetSync.INFO_EVERY_MS || known.reliesOn != relies || !known.knowsBackupOnly || !known.readsAvif)
    val out = state.revoked.mapTo(HashSet()) { it.deviceId }
    val notes = LockedNotes(
        state.setId, me, tag, at.after, all, shared = state.seen.any { it.deviceId !in out } || look?.others.orEmpty().isNotEmpty(), needsSync = needsSync,
        // What is due; else what is on Drive as it is, for the next unlock to know ([lookFromNotes]).
        seen = if (seenDue) seen(state.seen, counter(look?.seenN ?: 0L), relies > 0) else look?.seen?.let { seen(it, look.seenN, look.relying) },
        info = if (infoDue) info(known!!.copy(lastSeen = nowMs, knowsBackupOnly = true, reliesOn = relies, readsAvif = true), counter(look!!.infoN)) else known?.let { info(it, look!!.infoN) },
        seenSent = !seenDue, infoSent = !infoDue,
    )
    val remove = if (settled && look != null) cleared(index.items, state, look, at)?.let { (phones, names) -> LockedRemove(state.setId, me, tag, at.after, phones, names) } else null
    return NotesAtLock(notes, remove, state.removals.map { it.name })
}

/** §26.9: the files whose delete every other phone has merged, or that nobody else could have, and that no item here names; null for none. */
private fun cleared(items: List<ItemV2>, state: SyncState, look: SetLook, at: Standing): Pair<List<LockedRemove.Phone>, List<String>>? {
    val others = look.others ?: return null
    if (state.removals.isEmpty()) return null
    // Deleted, brought back and deleted again, a piece waits for the last delete. One without a number is in what goes up to [Standing.through].
    val lastAt = HashMap<ObjectId, Long>()
    for (r in state.removals) lastAt[r.pieceId] = maxOf(lastAt[r.pieceId] ?: 0L, if (r.n == 0L) at.through else r.n)
    val free = lastAt.filterValues { it <= look.coveredUpTo }.keys.toHashSet()
    if (free.isEmpty()) return null
    // One that a removed phone put back is not to go. The next sync lets go of it.
    free -= look.stays
    for (item in items) { free -= item.id; free -= item.thumbId }
    val live = if (free.isEmpty()) emptySet() else items.mapTo(HashSet()) { it.id }
    for (m in state.meta.items) if (m.id in live) m.driveCopy?.let { free -= it.id }
    if (free.isEmpty()) return null
    val read = state.seen.associate { it.deviceId to it.upto }
    // One that was removed on another account is in this set until the owner answers (§26.7): all of it counts here.
    val counts = state.revoked.associate { it.deviceId to it.upto }
    val phones = (others + counts.keys + read.keys - state.deviceId).map { LockedRemove.Phone(it, read[it] ?: -1L, counts[it].takeIf { _ -> it !in others }, inSet = it in others) }
    return phones to state.removals.filter { it.pieceId in free }.map { it.name }.distinct()
}

/**
 * On `vault-io` while the vault is open, behind [sealOutbox]: this phone's next snapshot, once it has [SetSync.SNAP_EVERY] change records on the set and
 * those that wait. **Never at a lock**: it holds the whole index. [box] is the outbox that is there now. What does not go with it is left out, as a
 * sync does (§26.10), and only if a change that puts it waits; else there is none this time. Null too while an item is in the middle of a fold, and when
 * the [last] one is as good.
 */
internal fun UnlockedVaultV2.sealSnap(box: Outbox?, random: (Int) -> ByteArray, last: LockedSnap? = null): LockedSnap? {
    if (!mayUseDriveSync) return null
    val index = manifest
    val state = index.sync?.takeIf { !it.takenOver } ?: return null
    val look = setLook?.takeIf { it.setId == state.setId } ?: return null
    val logs = look.ownLogs ?: return null
    val newest = logs.maxOrNull() ?: return null
    // Another run than this index's: a sync ended in between.
    if (box != null && (box.setId != state.setId || box.deviceId != state.deviceId || box.committedN != state.nextN)) return null
    val at = standing(state, box)
    if (logs.size + (at.through - newest).coerceAtLeast(0) < SetSync.SNAP_EVERY || index.items.any { it.pendingFold != null }) return null
    if (last != null && last.n == at.through && last.committedN == state.nextN && (last.after ?: ByteArray(0)).contentEquals(at.after ?: ByteArray(0))) return null
    val out = at.left.mapTo(HashSet()) { it.targetItem ?: return null }
    if (!at.left.filter { it.kind == SyncOp.PUT_ITEM }.mapTo(HashSet()) { it.targetItem }.containsAll(out)) return null
    val meta = state.meta
    val shown = if (out.isEmpty()) index else index.copy(items = index.items.filter { it.id !in out })
    val record = DeviceRecordV1.sealSnapshot(
        shown, if (out.isEmpty()) meta else meta.copy(items = meta.items.filter { it.id !in out }), keys.syncKey, vaultId, area, state.deviceId, at.through, random,
    )
    return LockedSnap(state.setId, state.deviceId, LockedLists.tagOf(look.place), at.after, at.through, state.nextN, record)
}

/**
 * At the unlock: what the last lock left in [notes] and a job sent since is on Drive, and what it did not send still says how this phone's `info` there
 * begins. So a lock that hears of nothing new writes neither again. Not when the opening has heard of the set already.
 */
internal fun UnlockedVaultV2.lookFromNotes(notes: LockedNotes, account: String) {
    val state = activeSync ?: return
    if (setLook != null || notes.setId != state.setId || notes.deviceId != state.deviceId || !notes.tag.contentEquals(LockedLists.tagOf(account))) return
    val info = notes.info?.let { runCatching { DeviceRecordV1.openInfo(it, keys.syncKey, vaultId, area, state.deviceId) }.getOrNull() }
    val seen = notes.seen?.takeIf { notes.seenSent }
    val opened = seen?.let { runCatching { DeviceRecordV1.openSeen(it, keys.syncKey, vaultId, area, state.deviceId) }.getOrNull() }
    setLook = SetLook(
        state.setId, account,
        // Not sent: what is there is older, so it is due again.
        infoN = info?.first ?: 0L, info = info?.second?.let { if (notes.infoSent) it else it.copy(lastSeen = 0) },
        seenN = opened?.first ?: 0L, seen = opened?.second,
        relying = seen != null && DeviceRecordV1.readHead(seen).version == com.cairnlabs.core.format.v2.V2.SYNC_SEEN_RELYING_VERSION,
    )
}

/**
 * At the opening, after the merge of lists: a job deletes the files of [sealNotes]' list and tells nobody. What the listing [onDrive] has no more, and
 * was made after the record that let go of it, is done with. In one commit, if there is any.
 */
internal fun UnlockedVaultV2.dropWhatIsRemoved(onDrive: Map<String, Long>): Unit = change {
    val state = activeSync?.takeIf { it.removals.isNotEmpty() } ?: return@change
    val look = setLook?.takeIf { it.setId == state.setId } ?: return@change
    val upTo = minOf(look.coveredUpTo, look.ownLogs?.maxOrNull() ?: 0L)
    val left = state.removals.filter { it.n == 0L || it.n > upTo || it.name in onDrive }
    if (left.size != state.removals.size) commitIndex(manifest.copy(generation = manifest.generation + 1, sync = state.copy(removals = left)), recordSync = false)
}

/**
 * At the opening, after the merge of lists: what [onDrive] has already of the items that wait to be sent goes as it is there, listed ones too (§8.4),
 * whose file no phone has to send again. Should one be gone by then, the job sends no record, and a sync goes on.
 */
internal fun UnlockedVaultV2.holdWhatIsThere(onDrive: Map<String, Long>) {
    val index = manifest
    val unsent = index.sync?.unsentItems().orEmpty()
    if (unsent.isEmpty()) return
    val listed = index.listedItems()
    val copies = index.driveCopies()
    val there = index.items.filter { it.id in unsent && (it.mediaType == ItemV2.MEDIA_PHOTO || it.id in listed) && SyncNames.blob(copies[it.id]?.id ?: it.id) in onDrive }
    if (there.isNotEmpty()) driveHolds = driveHolds + there.map { it.id }
}
