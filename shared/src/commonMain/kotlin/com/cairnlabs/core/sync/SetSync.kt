package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.Removal
import com.cairnlabs.core.format.v2.SetKeysV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncRevoke
import com.cairnlabs.core.format.v2.SyncSnapshot
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.io.FileSource

/** The keys one area's sync needs. All stay the caller's: nothing here closes or copies them. */
class SyncKeys(val syncKey: SecretBytes, val infoKey: SecretBytes, val vaultId: ByteArray, val area: Int)

/** This phone's files and thumbnails, by piece name (`<hex>.blob` in `files/`, `<hex>.thumb` in `thumbs/`). */
interface LocalPieces {
    fun has(name: String): Boolean

    /** Opens [name] for upload, or null if this phone does not hold it. */
    fun open(name: String): FileSource?

    /**
     * Writes [name] from [read], which gives bytes [from] to [toInclusive]
     * of the piece, all at once and durably: [has] turns true only once the
     * piece is whole. A piece is ciphertext, so nothing is decrypted here.
     */
    fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray)
}

/** A device of the set as the last [SetSync.pull] read it, for the Devices page. */
class DeviceView(val id: ObjectId, val info: SyncDevice?, val revoked: Boolean, val merged: Long, val isThisPhone: Boolean)

/** The v1 head for older app versions (§26.11), sealed by the caller from the committed manifest. */
class HeadToWrite(val bytes: ByteArray, val generation: Long)

sealed interface PullResult {
    /**
     * This phone was revoked (§26.7): a revoke record names it, or the plain
     * `revoked` hint is in its folder ([proven] false: anyone could have
     * written it). Either way it stops writing to the set and turns Drive
     * backup off; it deletes nothing.
     */
    class Revoked(val by: ObjectId?, val proven: Boolean) : PullResult

    /**
     * What one sync read, merged (§26.8). The caller commits [shared] and
     * [state] as one commit, and only then calls [SetSync.push].
     */
    class Merged(
        val shared: SyncShared,
        val state: SyncState,
        /** Deletes held back by the mass-delete guard, now in [state]'s `held_deletes`; the owner is asked. */
        val held: SyncChange?,
        val devices: List<DeviceView>,
        /** Items whose file or thumbnail was not on Drive to download; tried again next sync. */
        val missing: List<ObjectId>,
        val received: Int,
        val dropped: Int,
        /**
         * §26.11: the generation of a `head` an older app wrote, above every
         * generation a v2 device recorded; null when none. While set, [SetSync.push]
         * uploads nothing, and the owner is asked to update or remove the app on
         * the other phone.
         */
        val oldAppHead: Long?,
        /** P35.16: every id this read saw another device's record use as an item, deleted since or not. */
        val namedByOthers: Set<ObjectId> = emptySet(),
    ) : PullResult
}

/** What [SetSync.push] did. The caller commits [state] whatever else it says. */
class PushResult(
    val state: SyncState,
    val uploaded: Int,
    /** Pieces this phone held none of, so it could not upload them. */
    val notHeld: Int,
    val wroteChange: Boolean,
    val wroteSnapshot: Boolean,
    val removed: Int,
    /** True when nothing was written: an older app's head was found ([PullResult.Merged.oldAppHead]). */
    val stopped: Boolean,
)

/**
 * One area's sync with a v2 backup set (§26): [attach] once, then each sync
 * is [pull], a commit by the caller, and [push]. Only ciphertext and sealed
 * records move; the keys are the caller's.
 *
 * Runs for one set must be one at a time. Not thread safe.
 */
class SetSync(
    private val store: SyncStore,
    private val keys: SyncKeys,
    private val local: LocalPieces,
    private val now: () -> Long,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    private var pulledOldAppHead: Long? = null
    private var pulledHead: Long? = null
    private var pulledSeenChanged = false
    private var ownInfo: Pair<Long, SyncDevice>? = null
    private var ownSeenN = 0L
    private var infos = HashMap<ObjectId, SyncDevice>()
    private var revokedNow = HashMap<ObjectId, Long>()

    /**
     * §26.11 and §26.12's first step for this phone: makes [manifest]'s area
     * a device of the set [setId]. Writes `keys` if the set has none (a v1 set
     * becoming v2, or a new set), this phone's `info`, and its `snap` at `n` 0,
     * in that order. Returns the [SyncState] the caller commits with the
     * manifest. No piece is uploaded again: the next [push] uploads only what
     * the set lacks.
     */
    fun attach(manifest: ManifestV2, setId: ObjectId, device: SyncDevice): SyncState {
        require(manifest.sync == null) { "already attached" }
        val state = newDevice(setId)
        announce(manifest, state, device)
        return state
    }

    /** A new device of [setId]: a random `device_id` and the clock at [now]. Writes nothing. */
    fun newDevice(setId: ObjectId): SyncState =
        SyncState(deviceId = ObjectId.of(random(ObjectId.BYTES)), setId = setId, clock = Hlc.of(now()))

    /**
     * Writes [state]'s device `info`
     * (numbered with [state]'s clock) and its `snap` from [manifest], at the
     * last change it wrote (0 for a new device), then `keys` if the set has
     * none, in that order (§26.11, §26.12). [attach], a join and the first [push] use it.
     */
    fun announce(manifest: ManifestV2, state: SyncState, device: SyncDevice) {
        val listing = store.list()
        val at = now()
        val me = state.deviceId
        val n = maxOf((ownInfo?.first ?: 0L) + 1, state.clock)
        val info = device.copy(joinedAt = ownInfo?.second?.joinedAt ?: at, lastSeen = at)
        store.write(SyncNames.info(me), DeviceRecordV1.sealInfo(info, keys.syncKey, keys.vaultId, keys.area, me, n, random))
        ownInfo = n to info
        store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(manifest, state.meta, keys.syncKey, keys.vaultId, keys.area, me, state.nextN - 1, random))
        // Last: a set with `keys` is read from its records alone, so one must be there.
        if (SyncNames.KEYS !in listing) {
            store.write(SyncNames.KEYS, SetKeysV2.write(manifest, keys.infoKey, keys.vaultId, state.setId.toByteArray(), at, random))
        }
    }

    /**
     * §26.12's read for a phone with no vault yet: [state] (from [newDevice])
     * reads every device's records onto [base] (empty for a v2 set, the head's
     * items for a v1 set) as one merge, and [local] receives every piece the
     * merged vault names. Writes nothing to the set: the caller builds the
     * vault, then calls [announce].
     */
    fun joinPull(state: SyncState, base: SyncShared = SyncShared(emptyList(), emptyList(), null, SyncMeta())): PullResult =
        pull(ManifestV2(generation = 1, items = base.items, albums = base.albums, areaSettings = base.settings, sync = state.copy(meta = base.meta)))

    // ---- pull ----------------------------------------------------------------

    /**
     * Reads every other device's new records in §26.6's order and merges them as one merge (§26.8).
     *
     * [asFound] (P35.17): items a repair made of loose files, which know only their id and size. At clock 0 they would tie
     * with a set's entry of the same age, and the repair's time and empty thumbnail could win for every phone. So one the
     * set names goes into the merge as the set's own entry. It is not left out: a delete of it is still seen as one, by
     * the mass-delete guard too. An entry the set has no more, or of another size, changes nothing.
     */
    fun pull(manifest: ManifestV2, asFound: Set<ObjectId> = emptySet()): PullResult {
        val state = requireNotNull(manifest.sync) { "not attached" }
        val me = state.deviceId
        val at = now()
        val listing = store.list()
        val names = listing.keys.associateWith(SyncNames::parse)

        // 1. The plain hint: stop at once, whatever else is there.
        if (SyncNames.revoked(me) in listing) {
            val by = runCatching { DeviceRecordV1.readRevokedHint(store.read(SyncNames.revoked(me))) }.getOrNull()
            return PullResult.Revoked(by, proven = false)
        }

        // 2. Every revoke record of every device.
        val revoked = HashMap<ObjectId, Long>()
        for (mark in state.revoked) revoked[mark.deviceId] = mark.upto
        for ((name, parsed) in names) {
            if (parsed !is SyncNames.Revoke) continue
            // Read outside the runCatching: a network failure ends the sync, only bad bytes are skipped.
            val bytes = store.read(name)
            val r = runCatching { DeviceRecordV1.openRevoke(bytes, keys.syncKey, keys.vaultId, keys.area, parsed.by) }.getOrNull() ?: continue
            if (r.deviceId != parsed.target) continue
            if (r.deviceId == me) return PullResult.Revoked(parsed.by, proven = true)
            revoked[r.deviceId] = minOf(revoked[r.deviceId] ?: Long.MAX_VALUE, r.afterN)
        }
        revokedNow = revoked

        // 3. Each other device: info, snap if newer, then each next log until one is missing or damaged.
        val devices = names.values.mapNotNull { deviceOf(it) }.distinct().sortedWith(Comparator(Hlc::compareIds))
        val logs = HashMap<ObjectId, MutableSet<Long>>()
        for (parsed in names.values) if (parsed is SyncNames.Log) logs.getOrPut(parsed.device) { HashSet() } += parsed.n
        val seen = HashMap<ObjectId, Long>()
        for (mark in state.seen) seen[mark.deviceId] = mark.upto
        val snapshots = mutableListOf<SyncSnapshot>()
        val changes = mutableListOf<SyncChange>()
        infos = HashMap()
        ownInfo = null
        ownSeenN = 0L
        try {
            for (device in devices) {
                if (SyncNames.info(device) in listing) {
                    runCatching {
                        DeviceRecordV1.openInfo(store.read(SyncNames.info(device)), keys.syncKey, keys.vaultId, keys.area, device)
                    }.getOrNull()?.let { (n, info) ->
                        infos[device] = info
                        if (device == me) ownInfo = n to info
                    }
                }
                if (device == me) {
                    if (SyncNames.seen(me) in listing) {
                        ownSeenN = runCatching {
                            DeviceRecordV1.openSeen(store.read(SyncNames.seen(me)), keys.syncKey, keys.vaultId, keys.area, me).first
                        }.getOrDefault(0L)
                    }
                    continue
                }
                val cap = revoked[device] ?: Long.MAX_VALUE
                var merged = seen[device] ?: 0L
                if (SyncNames.snap(device) in listing) {
                    // A network failure here ends the sync: going on to the logs would mark this device as read and
                    // skip its first snapshot for good.
                    val bytes = store.read(SyncNames.snap(device))
                    val opened = runCatching { DeviceRecordV1.openSnapshot(bytes, keys.syncKey, keys.vaultId, keys.area, device) }.getOrNull()
                    if (opened == null && device !in seen) continue // damaged: nothing of it until its next snapshot
                    if (opened != null) {
                        val (n, snapshot) = opened
                        // No mark yet: nothing was merged from it, so its first snapshot (`n` 0, §26.11) counts:
                        // it is the only record of what that phone held when it joined the set.
                        if ((device !in seen || n > merged) && n <= cap) {
                            snapshots += snapshot
                            merged = n
                            seen[device] = n
                        } else {
                            snapshot.close()
                        }
                    }
                } else if (device !in seen) {
                    continue // still joining: its first snapshot comes before its changes count
                }
                val have = logs[device].orEmpty()
                while (merged < cap && (merged + 1) in have) {
                    val n = merged + 1
                    val change = runCatching {
                        DeviceRecordV1.openChange(store.read(SyncNames.log(device, n)), keys.syncKey, keys.vaultId, keys.area, device, n)
                    }.getOrNull()
                    if (change == null || SyncMerge.isDamaged(change, at)) break
                    changes += change
                    merged = n
                }
                if (merged > (seen[device] ?: 0L)) seen[device] = merged
            }

            // 4. An older app's head (§26.11): compared with the highest generation any v2 device recorded.
            pulledOldAppHead = null
            pulledHead = null
            if (SyncNames.HEAD in listing) {
                val recorded = infos.filterKeys { it !in revoked }.values.maxOfOrNull { it.headGeneration } ?: 0L
                if (recorded > 0) {
                    val prefix = runCatching {
                        store.readRange(SyncNames.HEAD, 0, BackupSetV1.GENERATION_PREFIX_BYTES - 1L)
                    }.getOrNull()
                    val g = prefix?.let { BackupSetV1.headGenerationOf(it, keys.infoKey, keys.vaultId) }
                    pulledHead = g
                    if (g != null && g > recorded) pulledOldAppHead = g
                }
            }

            // 5. One merge.
            val namedByOthers = HashSet<ObjectId>()
            for (s in snapshots) {
                s.manifest.items.mapTo(namedByOthers) { it.id }
                s.meta.purged.mapTo(namedByOthers) { it.id }
            }
            for (c in changes) c.ops.mapNotNullTo(namedByOthers) { it.targetItem }
            val known = asFound.filterTo(HashSet()) { it in namedByOthers }
            val items = if (known.isEmpty()) manifest.items else {
                val rest = SyncShared(manifest.items.filter { it.id !in known }, manifest.albums, manifest.areaSettings, state.meta)
                val theirs = SyncMerge.applyAll(rest, snapshots, changes, at, guard = false).shared.items.filter { it.id in known }.associateBy { it.id }
                manifest.items.map { mine ->
                    theirs[mine.id]?.takeIf { it.plaintextSize == mine.plaintextSize }?.copy(deletedAt = 0, albumIds = emptyList()) ?: mine
                }
            }
            val base = SyncShared(items, manifest.albums, manifest.areaSettings, state.meta)
            val r = SyncMerge.applyAll(base, snapshots, changes, at, guard = true)
            var shared = r.shared
            var clock = maxOf(state.clock, r.highestClock)
            var pending = state.pending
            if (r.revived.isNotEmpty()) {
                clock = Hlc.next(clock, at)
                val ops = SyncMerge.reviveOps(r.revived, shared, clock)
                shared = SyncMerge.applyChange(shared, SyncChange(ops), at, guard = false).shared
                pending = SyncChange(pending?.ops.orEmpty() + ops)
            }
            val held = when {
                r.held == null -> state.heldDeletes
                state.heldDeletes == null -> r.held
                else -> SyncChange(state.heldDeletes.ops + r.held.ops)
            }
            val newSeen = seen.entries.map { SyncMark(it.key, it.value) }.sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }
            pulledSeenChanged = newSeen != state.seen || SyncNames.seen(me) !in listing
            val newRevoked = revoked.entries.map { SyncMark(it.key, it.value) }.sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }

            // 6. Download what the merged vault names and this phone lacks, before the caller commits it.
            var received = 0
            val missing = mutableListOf<ObjectId>()
            val metaById = shared.meta.items.associateBy { it.id }
            val absent = state.contentAbsent.toMutableSet()
            for (item in shared.items) {
                if (item.pendingFold != null) continue
                val copy = metaById[item.id]?.driveCopy
                val wanted = mutableListOf<String>()
                val original = SyncNames.blob(item.id)
                if (!local.has(original)) {
                    if (copy != null) {
                        wanted += SyncNames.blob(copy.id)
                        absent += item.id
                    } else {
                        wanted += original
                    }
                }
                wanted += SyncNames.thumb(item.thumbId)
                var gap = false
                for (name in wanted) {
                    if (local.has(name)) continue
                    val size = listing[name]
                    if (size == null) { gap = true; continue }
                    local.receive(name, size) { from, to -> store.readRange(name, from, to) }
                    received++
                }
                if (gap) missing += item.id
            }
            val live = shared.items.mapTo(HashSet()) { it.id }
            val newState = state.copy(
                seen = newSeen,
                revoked = newRevoked,
                heldDeletes = held,
                clock = clock,
                meta = shared.meta,
                contentAbsent = absent.filter { it in live }.sortedWith(Hlc::compareIds),
                pending = pending?.takeIf { it.ops.isNotEmpty() },
            )
            val views = (devices + me).distinct().sortedWith(Comparator(Hlc::compareIds)).map { d ->
                DeviceView(d, infos[d], d in revoked, if (d == me) newState.nextN - 1 else seen[d] ?: 0L, d == me)
            }
            return PullResult.Merged(shared, newState, r.held, views, missing, received, r.dropped, pulledOldAppHead, namedByOthers)
        } finally {
            snapshots.forEach { it.close() }
        }
    }

    /**
     * P35.28, §26.11: after a [pull], whether the v1 head on the set says already what this phone would write of an index
     * whose sync state is [state]: this phone keeps the head, its `info` on the set names the generation of the head that
     * is there, that generation is [state]'s clock, and nothing waits to be sent or removed.
     *
     * That is proof, because a head is written with its index's clock as its generation, committed before the head goes up,
     * and every later commit that changes what a head shows moves the clock on. A merge does so in the commit that takes it
     * in, so one whose push never came, or whose head failed after its `info`, shows here as another number.
     */
    fun headStands(state: SyncState): Boolean {
        val there = pulledHead ?: return false
        return there == state.clock && ownInfo?.second?.headGeneration == there && keepsHead(state.deviceId) &&
            state.pending == null && state.removals.isEmpty()
    }

    /**
     * The clock to commit with a merge before the push: [state]'s own if nothing is due, else a new one. For the phone that
     * writes the head it is above the generation of every head it knows of. [merged]: the pull changed [state]; that moves
     * the clock of any phone, since one that does not keep the head now may keep it again later.
     *
     * A head's generation is another phone's clock, so §26.6 holds for it too: one too far ahead, from a phone with a wrong
     * date, is left out. Taken in, it would be in every later change of this phone, and the others would refuse those.
     */
    fun clockForHead(state: SyncState, merged: Boolean): Long {
        val keeper = keepsHead(state.deviceId)
        if (!merged && (!keeper || headStands(state))) return state.clock
        val at = now()
        val known = if (keeper) listOfNotNull(pulledHead, ownInfo?.second?.headGeneration).filterNot { Hlc.isTooFarAhead(it, at) } else emptyList()
        return Hlc.next(maxOf(state.clock, known.maxOrNull() ?: 0L), at)
    }

    /** §26.11: the lowest active `device_id` writes the head. */
    private fun keepsHead(me: ObjectId): Boolean = (infos.keys + me).filter { it !in revokedNow }.minWithOrNull(Hlc::compareIds) == me

    private fun deviceOf(name: SyncNames.Name): ObjectId? = when (name) {
        is SyncNames.Info -> name.device
        is SyncNames.Snap -> name.device
        is SyncNames.Seen -> name.device
        is SyncNames.Log -> name.device
        is SyncNames.Revoke -> name.by
        else -> null
    }

    // ---- push ----------------------------------------------------------------

    /**
     * Writes this phone's side, after the caller committed [manifest] with
     * [pull]'s result: every piece this phone holds that the set lacks, then
     * the pending commits as the next change record, its `seen`, its `info`,
     * the v1 head if this phone keeps it, a snapshot now and then, and the
     * pieces its purges freed (§26.9). [device] is this phone's name and
     * platform for `info`. [head] seals the v1 head; asked only when this
     * phone keeps it and the one on the set does not stand ([headStands], P35.28).
     */
    fun push(manifest: ManifestV2, device: SyncDevice, head: (() -> HeadToWrite)? = null): PushResult {
        var st = requireNotNull(manifest.sync) { "not attached" }
        val me = st.deviceId
        val committedN = st.nextN
        if (pulledOldAppHead != null) return PushResult(st, 0, 0, wroteChange = false, wroteSnapshot = false, removed = 0, stopped = true)
        val at = now()
        val headStands = headStands(st)
        val listing = store.list().toMutableMap()

        // A record a stopped run wrote before its commit: those ops are out already.
        while (SyncNames.log(me, st.nextN) in listing) {
            val n = st.nextN
            val written = runCatching {
                DeviceRecordV1.openChange(store.read(SyncNames.log(me, n)), keys.syncKey, keys.vaultId, keys.area, me, n)
            }.getOrNull()
            val ops = st.pending?.ops.orEmpty()
            val rest = if (written != null && ops.take(written.ops.size) == written.ops) ops.drop(written.ops.size) else ops
            // Removals of purges in that record can wait for it; if nothing is left, every purge was in it or earlier.
            val removals = if (rest.isEmpty()) st.removals.map { if (it.n == 0L) it.copy(n = n) else it } else st.removals
            st = st.copy(nextN = n + 1, pending = SyncChange(rest).takeIf { rest.isNotEmpty() }, removals = removals)
        }

        // Pieces first, so every record names only pieces already there.
        var uploaded = 0
        var notHeld = 0
        val metaById = st.meta.items.associateBy { it.id }
        for (item in manifest.items) {
            if (item.pendingFold != null) continue
            val copy = metaById[item.id]?.driveCopy
            val blob = if (copy != null) SyncNames.blob(copy.id) else SyncNames.blob(item.id)
            for (name in listOf(blob, SyncNames.thumb(item.thumbId))) {
                if (name in listing) continue
                val source = local.open(name)
                if (source == null) { notHeld++; continue }
                source.use { store.upload(name, it); listing[name] = it.size }
                uploaded++
            }
        }

        // This phone's first push to the set, or one that stopped before it was through (§26.11): after the pieces,
        // before any change, so a reader that sees a change also sees the snapshot under it.
        if (SyncNames.info(me) !in listing || SyncNames.snap(me) !in listing || SyncNames.KEYS !in listing) {
            announce(manifest.copy(sync = st), st, device)
            for (name in listOf(SyncNames.info(me), SyncNames.snap(me), SyncNames.KEYS)) listing[name] = 0
        }

        // P35.14: this set lacks changes this phone numbered, as when they went to another Google account in between.
        // Readers stop at the first missing one, so a snapshot that covers them goes first: should this run stop right
        // after it, or before it, the next one still reads right or still sees the gap.
        var wroteSnapshot = false
        if (hasGap(me, st.nextN - 1, listing.keys)) {
            val n = st.nextN - 1
            store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(manifest, st.meta, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            wroteSnapshot = true
            for (k in ownLogs(me, listing.keys)) if (k < n && k < committedN) { store.delete(SyncNames.log(me, k)); listing.remove(SyncNames.log(me, k)) }
        }

        // The pending commits as one change record.
        var wroteChange = false
        val pending = st.pending
        if (pending != null && pending.ops.isNotEmpty()) {
            val n = st.nextN
            store.write(SyncNames.log(me, n), DeviceRecordV1.sealChange(pending, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            listing[SyncNames.log(me, n)] = 0
            st = st.copy(nextN = n + 1, pending = null, removals = st.removals.map { if (it.n == 0L) it.copy(n = n) else it })
            wroteChange = true
        }

        // seen, when the last pull moved it.
        if (pulledSeenChanged) {
            val n = maxOf(ownSeenN + 1, Hlc.next(st.clock, at))
            store.write(SyncNames.seen(me), DeviceRecordV1.sealSeen(st.seen, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            ownSeenN = n
            pulledSeenChanged = false
        }

        // The v1 head, by the lowest active device_id (§26.11): its generation goes in info first, so no reader takes it for an older app's.
        val keeper = keepsHead(me)
        val headToWrite = if (keeper && !(headStands && SyncNames.HEAD in listing)) head?.invoke() else null
        val known = ownInfo?.second
        val wantGen = headToWrite?.generation ?: (if (keeper) known?.headGeneration ?: 0L else 0L)
        val infoDue = known == null || known.headGeneration != wantGen || known.name != device.name ||
            at - known.lastSeen > INFO_EVERY_MS
        if (infoDue) {
            val n = maxOf((ownInfo?.first ?: 0L) + 1, Hlc.next(st.clock, at))
            val info = SyncDevice(device.name, device.platform, known?.joinedAt ?: at, at, wantGen)
            store.write(SyncNames.info(me), DeviceRecordV1.sealInfo(info, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            ownInfo = n to info
        }
        if (headToWrite != null) store.write(SyncNames.HEAD, headToWrite.bytes)

        // A snapshot once enough logs piled up; then the logs it covers go.
        val ownLogs = ownLogs(me, listing.keys)
        if (ownLogs.size >= SNAP_EVERY) {
            val n = st.nextN - 1
            store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(manifest, st.meta, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            wroteSnapshot = true
            // Never the newest: should this run stop before its commit, that log tells the next run that `n` is used.
            // Nor one the last commit does not know yet: the next run counts up over those (P35.14).
            for (k in ownLogs) if (k < n && k < committedN) store.delete(SyncNames.log(me, k))
        }

        // Pieces this phone's purges freed, once every active device has merged the purge (§26.9).
        var removed = 0
        if (st.removals.any { it.n > 0 }) {
            val others = infos.keys.filter { it != me && it !in revokedNow }
            var lowest = Long.MAX_VALUE
            for (other in others) {
                val upto = if (SyncNames.seen(other) in listing) {
                    runCatching {
                        DeviceRecordV1.openSeen(store.read(SyncNames.seen(other)), keys.syncKey, keys.vaultId, keys.area, other).second
                    }.getOrNull()?.firstOrNull { it.deviceId == me }?.upto ?: 0L
                } else {
                    0L
                }
                lowest = minOf(lowest, upto)
            }
            val named = namedPieces(manifest.items, metaById)
            val keep = mutableListOf<Removal>()
            for (r in st.removals) {
                when {
                    r.name in named -> Unit // revived since (§26.8): the piece is in use again
                    r.n > 0 && r.n <= lowest -> { store.delete(r.name); removed++ }
                    else -> keep += r
                }
            }
            st = st.copy(removals = keep)
        }

        return PushResult(st, uploaded, notHeld, wroteChange, wroteSnapshot, removed, stopped = false)
    }

    private fun ownLogs(me: ObjectId, names: Set<String>): List<Long> =
        names.mapNotNull { (SyncNames.parse(it) as? SyncNames.Log)?.takeIf { l -> l.device == me }?.n }

    /**
     * True when neither this phone's change records on the set nor its snapshot there cover its changes up to [last].
     * The snapshot is read only when the records alone, normally one unbroken run up to [last], do not settle it.
     */
    private fun hasGap(me: ObjectId, last: Long, names: Set<String>): Boolean {
        if (last < 1) return false
        val logs = ownLogs(me, names).toHashSet()
        if (last in logs && logs.size.toLong() == last - logs.min() + 1) return false
        return ((ownSnapshotN(me) + 1).coerceAtLeast(1)..last).any { it !in logs }
    }

    /** The last change this phone's own snapshot on the set includes; -1 when it cannot be read as ours. */
    private fun ownSnapshotN(me: ObjectId): Long {
        val bytes = store.read(SyncNames.snap(me)) // a network failure ends the sync, as everywhere
        return runCatching {
            DeviceRecordV1.openSnapshot(bytes, keys.syncKey, keys.vaultId, keys.area, me).let { (n, s) -> s.close(); n }
        }.getOrDefault(-1L)
    }

    private fun namedPieces(items: List<ItemV2>, metaById: Map<ObjectId, com.cairnlabs.core.format.v2.ItemMeta>): Set<String> {
        val out = HashSet<String>(items.size * 3)
        for (item in items) {
            out += SyncNames.blob(item.id)
            out += SyncNames.thumb(item.thumbId)
            metaById[item.id]?.driveCopy?.let { out += SyncNames.blob(it.id) }
        }
        return out
    }

    // ---- revoke ----------------------------------------------------------------

    /**
     * §26.7: this phone revokes [target] (replaced by a restore, or removed on
     * the Devices page): its own `revoke/<target>` record, then the plain hint
     * in the target's folder. [afterN] is the last change of the target's that
     * counts. The caller adds the mark to its `SyncState.revoked` and commits.
     */
    fun revoke(state: SyncState, target: ObjectId, afterN: Long, reason: Int): SyncState {
        require(target != state.deviceId) { "a phone does not revoke itself" }
        val at = now()
        val clock = Hlc.next(state.clock, at)
        val record = DeviceRecordV1.sealRevoke(SyncRevoke(target, afterN, at, reason), keys.syncKey, keys.vaultId, keys.area, state.deviceId, clock, random)
        store.write(SyncNames.revoke(state.deviceId, target), record)
        store.write(SyncNames.revoked(target), DeviceRecordV1.revokedHint(state.deviceId))
        val marks = (state.revoked.filter { it.deviceId != target } + SyncMark(target, afterN)).sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }
        return state.copy(revoked = marks, clock = clock)
    }

    companion object {
        /** A snapshot is written once this phone has this many change records in its folder. */
        const val SNAP_EVERY = 64

        /** `info.last_seen` is refreshed at least this often. */
        const val INFO_EVERY_MS = 24L * 60 * 60 * 1000

        /**
         * The pieces an own purge leaves unused: the item's file, its thumbnail and
         * its photo copy, as [Removal]s with no change number yet ([SetSync.push]
         * gives them the number of the record that carries the purge). [old] is the
         * shared state before the commit that made [ops].
         */
        fun removalsFor(ops: List<SyncOp>, old: SyncShared): List<Removal> {
            val byId = old.items.associateBy { it.id }
            val metaById = old.meta.items.associateBy { it.id }
            val out = mutableListOf<Removal>()
            for (op in ops) {
                if (op.kind != SyncOp.PURGE) continue
                val id = op.itemId ?: continue
                val item = byId[id] ?: continue
                out += Removal(0, item.id, thumb = false)
                out += Removal(0, item.thumbId, thumb = true)
                metaById[id]?.driveCopy?.let { out += Removal(0, it.id, thumb = false) }
            }
            return out
        }

        /** The shared part of [manifest], with its sync meta, as the merge reads it. */
        fun sharedOf(manifest: ManifestV2): SyncShared =
            SyncShared(manifest.items, manifest.albums, manifest.areaSettings, manifest.sync?.meta ?: SyncMeta())
    }
}
