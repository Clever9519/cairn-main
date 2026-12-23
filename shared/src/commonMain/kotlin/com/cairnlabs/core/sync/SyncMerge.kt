package com.cairnlabs.core.sync

import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.AlbumClock
import com.cairnlabs.core.format.v2.AlbumMeta
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FieldClock
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SettingsFields
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncSnapshot
import com.cairnlabs.core.format.v2.Tombstone

/**
 * The part of an area's index that devices share (§26.4 snapshot fields) and
 * the clocks that go with it. Holds no key material; an item mid-fold keeps
 * its fold key, but such an item never goes into an op ([SyncMerge.record]).
 */
class SyncShared(
    val items: List<ItemV2>,
    val albums: List<Album>,
    val settings: AreaSettings?,
    val meta: SyncMeta,
)

/**
 * §26.8: merging other devices' changes and snapshots into this device's
 * index, and turning this device's own commits into ops.
 *
 * **Per field, the larger clock wins.** An item's clocks are kept compactly
 * (§26.5): the `FieldClock` of field 1 (`id`) is the clock of the whole
 * entry, and only fields whose clock is above it have one of their own.
 * Field 0 is the clock of `drive_copy`. Equal clocks are settled by the
 * larger encoded value (§26.6), so every device settles on the same value
 * whatever order it reads in.
 *
 * **An item lives while some change to it is later than its purge.** A purge
 * removes an item whose every field and album pair is at or below the
 * purge's clock; an item with a later change survives it (only a device that
 * held the item can have made that change), and the device that holds it is told
 * ([Result.revived]) so it writes the whole entry again with a fresh clock,
 * which brings the item back on every device that removed it.
 *
 * Updates of one merge are applied in clock order. A change made after
 * reading another change always has the larger clock (§26.6), so an item's
 * `put item` comes before any later `set fields` on it. An update for an item
 * this device has never had, with no purge to explain it, is counted in
 * [Result.dropped]; the next snapshot of the device that wrote it carries the
 * whole item and heals it.
 */
object SyncMerge {
    /** §26.8 mass-delete guard: more than this many items deleted or purged by one merge. */
    const val MASS_DELETE_ITEMS = 50

    /** §26.8 mass-delete guard: or more than this percentage of the vault's items. */
    const val MASS_DELETE_PERCENT = 20

    /** §26.8: purges are remembered this long, from their clock's time. */
    const val TOMBSTONE_KEEP_MS = 180L * 24 * 60 * 60 * 1000

    /**
     * The fields an item's clocks cover: every mutable Item field, `drive_copy` (field 0), and
     * `album_ids` (field 11), whose clock is that of the last whole entry: the item's **album
     * floor**. An album pair with no `AlbumClock` of its own counts as out of the album at the
     * floor, so a whole entry at a clock puts the item out of every album it does not list.
     */
    private val CLOCKED: List<Int> = (ItemFields.MUTABLE + ItemFields.DRIVE_COPY_CLOCK + ItemFields.ALBUM_IDS).sorted()

    class Result(
        val shared: SyncShared,
        /** Deletes held back by the guard, waiting for the owner (§26.8); null when nothing was held. */
        val held: SyncChange?,
        /** Items this device kept over a purge because a field of theirs is later; write [reviveOps] for them. */
        val revived: List<ObjectId>,
        /** Updates skipped: a clock too far ahead, or an item never seen with no purge for it. */
        val dropped: Int,
        /** The highest clock read, for `SyncState.clock` (§26.6). */
        val highestClock: Long,
        /** Items newly deleted or purged by this merge. */
        val deleted: Int,
    )

    /** Ops for one commit of this device, and the shared state after it. */
    class Recorded(val ops: List<SyncOp>, val shared: SyncShared)

    // ---- updates: what changes and ops become inside a merge ----

    private sealed class U {
        abstract val sortClock: Long
    }

    /** An item's fields at their clocks. [full]: a whole entry, which may add the item and replaces its album pairs. */
    private class ItemU(
        val item: ItemV2,
        val clocks: Map<Int, Long>,
        val full: Boolean,
        val pairs: List<AlbumClock>,
        val supersedes: ObjectId?,
        val driveCopy: DriveCopy?,
    ) : U() {
        override val sortClock: Long get() = clocks.values.maxOrNull() ?: 0L
    }

    private class PairU(val itemId: ObjectId, val pair: AlbumClock) : U() {
        override val sortClock: Long get() = pair.clock
    }

    private class PurgeU(val itemId: ObjectId, val clock: Long, val at: Long) : U() {
        override val sortClock: Long get() = clock
    }

    private class AlbumPutU(val album: Album, val clock: Long) : U() {
        override val sortClock: Long get() = clock
    }

    private class AlbumRemoveU(val albumId: ObjectId, val clock: Long) : U() {
        override val sortClock: Long get() = clock
    }

    private class SettingsU(val settings: AreaSettings, val clocks: Map<Int, Long>) : U() {
        override val sortClock: Long get() = clocks.values.maxOrNull() ?: 0L
    }

    private class QualityU(val level: Int, val clock: Long) : U() {
        override val sortClock: Long get() = clock
    }

    // ---- public entry points ----

    /** Merges one change record. */
    fun applyChange(base: SyncShared, change: SyncChange, nowMs: Long, guard: Boolean = true): Result =
        applyChanges(base, listOf(change), nowMs, guard)

    /**
     * Merges every new change record read in one sync, from every device, as
     * one merge. Reading them together matters: a `set fields` from one
     * device on an item another device added is applied after that `put
     * item` (its clock is larger), whichever folder was read first.
     */
    fun applyChanges(base: SyncShared, changes: List<SyncChange>, nowMs: Long, guard: Boolean = true): Result =
        applyAll(base, emptyList(), changes, nowMs, guard)

    /** Merges one device's snapshot: its items, albums and settings at the clocks of its [SyncSnapshot.meta]. */
    fun applySnapshot(base: SyncShared, snapshot: SyncSnapshot, nowMs: Long, guard: Boolean = true): Result =
        applyAll(base, listOf(snapshot), emptyList(), nowMs, guard)

    /**
     * Everything one sync read (§26.8 "one merge per sync"): the snapshots of
     * the devices whose snapshot was newer than what was merged from them, and
     * every new change record, applied together in clock order.
     */
    fun applyAll(base: SyncShared, snapshots: List<SyncSnapshot>, changes: List<SyncChange>, nowMs: Long, guard: Boolean = true): Result {
        var dropped = 0
        val updates = mutableListOf<U>()
        for (snapshot in snapshots) dropped += snapshotUpdates(snapshot, nowMs, updates)
        for (op in changes.flatMap { it.ops }) {
            if (Hlc.isTooFarAhead(op.clock, nowMs)) { dropped++; continue }
            updates += updatesOf(op)
        }
        return run(base, updates, nowMs, guard, dropped)
    }

    /** Adds [snapshot]'s updates to [into]; returns how many were dropped. */
    private fun snapshotUpdates(snapshot: SyncSnapshot, nowMs: Long, into: MutableList<U>): Int {
        var dropped = 0
        val m = snapshot.meta
        for (t in m.purged) {
            if (Hlc.isTooFarAhead(t.clock, nowMs)) { dropped++; continue }
            into += PurgeU(t.id, t.clock, t.at)
        }
        for (item in snapshot.manifest.items) {
            if (item.pendingFold != null) { dropped++; continue }
            val im = m.item(item.id)
            val clocks = effective(im)
            if (clocks.values.any { Hlc.isTooFarAhead(it, nowMs) }) { dropped++; continue }
            val pairs = pairsOf(item, im)
            into += ItemU(item, clocks, full = true, pairs = pairs, supersedes = im?.supersedes, driveCopy = im?.driveCopy)
        }
        for (album in snapshot.manifest.albums) {
            val c = m.album(album.id)?.clock ?: 0L
            if (Hlc.isTooFarAhead(c, nowMs)) { dropped++; continue }
            into += AlbumPutU(album, c)
        }
        for (am in m.albums) if (am.removed > 0 && !Hlc.isTooFarAhead(am.removed, nowMs)) into += AlbumRemoveU(am.albumId, am.removed)
        val s = snapshot.manifest.areaSettings ?: AreaSettings()
        into += SettingsU(s, SettingsFields.ALL.associateWith { m.settingsClockOf(it) })
        if (m.backupQualityClock > 0 && !Hlc.isTooFarAhead(m.backupQualityClock, nowMs)) into += QualityU(m.quality, m.backupQualityClock)
        return dropped
    }

    /**
     * This device's own commit, from [old] to the new items, albums and
     * settings, as ops at [clock] (which must be above every clock this
     * device has seen: [Hlc.next]). [extra] gives an item's `supersedes` and
     * `drive_copy` when the app sets them; an item whose `drive_copy` changes
     * is written whole. Items mid-fold are left out until their fold is done.
     */
    fun record(
        old: SyncShared,
        items: List<ItemV2>,
        albums: List<Album>,
        settings: AreaSettings?,
        clock: Long,
        nowMs: Long,
        extra: (ObjectId) -> ItemMeta? = { null },
    ): Recorded {
        val before = old.items.filter { it.pendingFold == null }.associateBy { it.id }
        val after = items.filter { it.pendingFold == null }.associateBy { it.id }
        val ops = mutableListOf<SyncOp>()
        for ((id, n) in after) {
            val o = before[id]
            val x = extra(id)
            if (o == null) {
                ops += SyncOp.putItem(n, clock, x)
                continue
            }
            val cur = old.meta.item(id)
            if (x != null && (x.driveCopy != cur?.driveCopy || (x.supersedes != null && x.supersedes != cur?.supersedes))) {
                ops += SyncOp.putItem(n, clock, ItemMeta(id, supersedes = x.supersedes ?: cur?.supersedes, driveCopy = x.driveCopy))
                continue
            }
            val changed = ItemFields.changed(o, n)
            if (changed.isNotEmpty()) ops += SyncOp.setFields(n, changed, clock)
            for (a in n.albumIds.toSet() - o.albumIds.toSet()) ops += SyncOp.albumAdd(id, a, clock)
            for (a in o.albumIds.toSet() - n.albumIds.toSet()) ops += SyncOp.albumRemove(id, a, clock)
        }
        for (id in before.keys - after.keys) {
            // An item that went mid-fold is not gone; only one missing from the new list is purged.
            if (items.none { it.id == id }) ops += SyncOp.purge(id, clock)
        }
        val oldAlbums = old.albums.associateBy { it.id }
        val newAlbums = albums.associateBy { it.id }
        for ((id, a) in newAlbums) if (oldAlbums[id] != a) ops += SyncOp.putAlbum(a, clock)
        for (id in oldAlbums.keys - newAlbums.keys) ops += SyncOp.removeAlbum(id, clock)
        val sf = SettingsFields.changed(old.settings, settings)
        if (sf.isNotEmpty()) ops += SyncOp.settings(settings ?: AreaSettings(), sf, clock)

        val merged = applyChange(old, SyncChange(ops), nowMs, guard = false)
        // The caller's items, but album lists as the merge sees them: an album made again shows the items
        // other phones put in it meanwhile.
        val albumsOf = merged.shared.items.associate { it.id to it.albumIds }
        val out = items.map { i -> albumsOf[i.id]?.takeIf { it.toSet() != i.albumIds.toSet() }?.let { i.copy(albumIds = it) } ?: i }
        return Recorded(ops, SyncShared(out, albums, settings, merged.shared.meta))
    }

    /** The owner kept the items a held merge would have deleted: this device's own ops, at [clock], undo it everywhere (§26.8). */
    fun keepOps(held: SyncChange, shared: SyncShared, clock: Long): List<SyncOp> {
        val byId = shared.items.associateBy { it.id }
        val out = mutableListOf<SyncOp>()
        for (id in held.ops.mapNotNull { it.targetItem }.distinct()) {
            val item = byId[id] ?: continue
            if (item.pendingFold != null) continue
            out += if (held.ops.any { it.kind == SyncOp.PURGE && it.itemId == id }) {
                SyncOp.putItem(item, clock, shared.meta.item(id))
            } else {
                SyncOp.setFields(item.copy(deletedAt = 0), listOf(ItemFields.DELETED_AT), clock)
            }
        }
        return out
    }

    /** Whole entries for items kept over a purge ([Result.revived]), at a fresh [clock]. */
    fun reviveOps(ids: List<ObjectId>, shared: SyncShared, clock: Long): List<SyncOp> {
        val byId = shared.items.associateBy { it.id }
        return ids.distinct().mapNotNull { id ->
            byId[id]?.takeIf { it.pendingFold == null }?.let { SyncOp.putItem(it, clock, shared.meta.item(id)) }
        }
    }

    /** §26.6 reader check: a change with any clock more than 24 hours ahead of [nowMs] is damaged. */
    fun isDamaged(change: SyncChange, nowMs: Long): Boolean = change.ops.any { Hlc.isTooFarAhead(it.clock, nowMs) }

    // ---- the merge ----

    private class IM(val id: ObjectId) {
        val clocks = HashMap<Int, Long>()
        val pairs = HashMap<ObjectId, AlbumClock>()
        var supersedes: ObjectId? = null
        var driveCopy: DriveCopy? = null

        fun clockOf(field: Int): Long = clocks[field] ?: 0L
        /** The latest change to the item: its fields and its album pairs. A purge removes it only above this. */
        fun maxClock(): Long = maxOf(clocks.values.maxOrNull() ?: 0L, pairs.values.maxOfOrNull { it.clock } ?: 0L)
        val floor: Long get() = clockOf(ItemFields.ALBUM_IDS)

        /** A pair at or below the floor says nothing the floor does not, unless it puts the item in. */
        fun tidyPairs() {
            val f = floor
            pairs.values.removeAll { it.clock < f || (it.clock == f && it.removed) }
        }
    }

    private class Work(base: SyncShared) {
        val items = LinkedHashMap<ObjectId, ItemV2>()
        val im = HashMap<ObjectId, IM>()
        val tombs = HashMap<ObjectId, Tombstone>()
        val albums = LinkedHashMap<ObjectId, Album>()
        val am = HashMap<ObjectId, AlbumMeta>()
        var settings: AreaSettings? = base.settings
        val sclocks = HashMap<Int, Long>()
        var quality = base.meta.backupQuality
        var qclock = base.meta.backupQualityClock

        init {
            for (i in base.items) {
                items[i.id] = i
                val m = IM(i.id)
                val stored = base.meta.item(i.id)
                m.clocks.putAll(effective(stored))
                for (p in pairsOf(i, stored)) m.pairs[p.albumId] = p
                m.tidyPairs()
                m.supersedes = stored?.supersedes
                m.driveCopy = stored?.driveCopy
                im[i.id] = m
            }
            for (t in base.meta.purged) tombs[t.id] = t
            for (a in base.albums) albums[a.id] = a
            for (a in base.meta.albums) am[a.albumId] = a
            for (a in base.albums) if (a.id !in am) am[a.id] = AlbumMeta(a.id, 0, 0)
            for (f in SettingsFields.ALL) sclocks[f] = base.meta.settingsClockOf(f)
        }

        fun albumExists(id: ObjectId): Boolean {
            if (id !in albums) return false
            val m = am[id] ?: return true
            return m.removed == 0L || m.clock > m.removed
        }
    }

    private fun run(base: SyncShared, updates: List<U>, nowMs: Long, guard: Boolean, droppedIn: Int): Result {
        val first = merge(base, updates, nowMs, droppedIn)
        if (!guard) return first.result
        val deletedIds = newlyDeleted(base, first.result.shared)
        val total = base.items.count { !it.isHistoryItem }
        val tripped = deletedIds.size > MASS_DELETE_ITEMS || (deletedIds.isNotEmpty() && deletedIds.size * 100 > total * MASS_DELETE_PERCENT)
        if (!tripped) return first.result

        val held = mutableListOf<SyncOp>()
        val kept = mutableListOf<U>()
        for (u in updates) {
            when {
                u is PurgeU && u.itemId in deletedIds -> held += SyncOp.purge(u.itemId, u.clock)
                u is ItemU && u.item.id in deletedIds && ItemFields.DELETED_AT in u.clocks && u.item.deletedAt != 0L -> {
                    held += SyncOp.setFields(u.item.copy(pendingFold = null), listOf(ItemFields.DELETED_AT), u.clocks.getValue(ItemFields.DELETED_AT))
                    val rest = u.clocks - ItemFields.DELETED_AT
                    if (rest.isNotEmpty() || u.pairs.isNotEmpty()) {
                        kept += ItemU(u.item, rest, u.full, u.pairs, u.supersedes, u.driveCopy)
                    }
                }
                else -> kept += u
            }
        }
        val second = merge(base, kept, nowMs, droppedIn).result
        return Result(second.shared, SyncChange(held), second.revived, second.dropped, maxOf(first.result.highestClock, second.highestClock), second.deleted)
    }

    private class Pass(val result: Result)

    private fun merge(base: SyncShared, updates: List<U>, nowMs: Long, droppedIn: Int): Pass {
        val w = Work(base)
        var dropped = droppedIn
        var highest = 0L
        val revived = LinkedHashSet<ObjectId>()
        for (u in updates.sortedBy { it.sortClock }) {
            highest = maxOf(highest, u.sortClock)
            when (u) {
                is ItemU -> if (!applyItem(w, u)) dropped++
                is PairU -> if (!applyPair(w, u.itemId, u.pair)) dropped++
                is PurgeU -> applyPurge(w, u, revived)
                is AlbumPutU -> applyAlbumPut(w, u)
                is AlbumRemoveU -> applyAlbumRemove(w, u)
                is SettingsU -> applySettings(w, u)
                is QualityU -> if (u.clock > w.qclock || (u.clock == w.qclock && u.level > w.quality)) {
                    w.quality = u.level
                    w.qclock = u.clock
                }
            }
        }
        val shared = output(w, nowMs)
        val result = Result(shared, null, revived.filter { it in w.items }, dropped, highest, newlyDeleted(base, shared).size)
        return Pass(result)
    }

    /** Applies an item update; false when it names an item this device cannot place. */
    private fun applyItem(w: Work, u: ItemU): Boolean {
        val id = u.item.id
        val tomb = w.tombs[id]?.clock ?: -1L
        val present = w.items[id]
        if (present == null) {
            val top = u.clocks.values.maxOrNull() ?: 0L
            if (!u.full) return tomb >= top
            if (tomb >= 0 && top <= tomb) return true
            val m = IM(id)
            for (f in CLOCKED) m.clocks[f] = u.clocks[f] ?: 0L
            m.supersedes = u.supersedes
            m.driveCopy = u.driveCopy
            for (p in u.pairs) mergePair(m, p)
            m.tidyPairs()
            w.items[id] = u.item.copy(pendingFold = null)
            w.im[id] = m
            return true
        }
        val m = w.im.getValue(id)
        var item: ItemV2 = present
        for ((f, c) in u.clocks) {
            if (f == ItemFields.DRIVE_COPY_CLOCK) {
                val lc = m.clockOf(f)
                if (c > lc || (c == lc && compareCopy(u.driveCopy, m.driveCopy) > 0)) {
                    m.driveCopy = u.driveCopy
                    m.clocks[f] = c
                }
                continue
            }
            if (f == ItemFields.ALBUM_IDS) {
                if (c > m.floor) m.clocks[f] = c
                continue
            }
            if (f !in ItemFields.MUTABLE) continue
            val lc = m.clockOf(f)
            if (c > lc || (c == lc && compareBytes(ManifestV2Codec.itemFieldBytes(u.item, f), ManifestV2Codec.itemFieldBytes(item, f)) > 0)) {
                item = ItemFields.take(item, u.item, f)
                m.clocks[f] = c
            }
        }
        if (m.supersedes == null && u.supersedes != null) m.supersedes = u.supersedes
        for (p in u.pairs) mergePair(m, p)
        m.tidyPairs()
        w.items[id] = item
        return true
    }

    private fun applyPair(w: Work, itemId: ObjectId, pair: AlbumClock): Boolean {
        val m = w.im[itemId] ?: return w.tombs.containsKey(itemId)
        mergePair(m, pair)
        m.tidyPairs()
        return true
    }

    /** Larger clock wins; on an equal clock the album is kept (§26.8). No pair of its own: out, at the floor. */
    private fun mergePair(m: IM, p: AlbumClock) {
        val cur = m.pairs[p.albumId] ?: AlbumClock(p.albumId, m.floor, removed = true)
        m.pairs[p.albumId] = when {
            p.clock > cur.clock -> p
            p.clock == cur.clock -> AlbumClock(p.albumId, p.clock, cur.removed && p.removed)
            else -> cur
        }
    }

    private fun applyPurge(w: Work, u: PurgeU, revived: MutableSet<ObjectId>) {
        val old = w.tombs[u.itemId]
        if (old == null || u.clock > old.clock) w.tombs[u.itemId] = Tombstone(u.itemId, u.clock, u.at)
        val m = w.im[u.itemId] ?: return
        if (m.maxClock() <= u.clock) {
            w.items.remove(u.itemId)
            w.im.remove(u.itemId)
        } else {
            revived += u.itemId
        }
    }

    private fun applyAlbumPut(w: Work, u: AlbumPutU) {
        val id = u.album.id
        val m = w.am[id] ?: AlbumMeta(id, 0, 0)
        val known = id in w.albums
        if (!known) {
            // The clock is the largest put seen, kept or not, so every device records the same one.
            w.am[id] = AlbumMeta(id, maxOf(m.clock, u.clock), m.removed)
            if (m.removed == 0L || u.clock > m.removed) w.albums[id] = u.album
            return
        }
        if (u.clock > m.clock || (u.clock == m.clock && compareBytes(ManifestV2Codec.albumBytes(u.album), ManifestV2Codec.albumBytes(w.albums.getValue(id))) > 0)) {
            w.albums[id] = u.album
            w.am[id] = AlbumMeta(id, u.clock, m.removed)
        }
    }

    private fun applyAlbumRemove(w: Work, u: AlbumRemoveU) {
        val id = u.albumId
        val m = w.am[id] ?: AlbumMeta(id, 0, 0)
        val removed = maxOf(m.removed, u.clock)
        w.am[id] = AlbumMeta(id, m.clock, removed)
        if (m.clock <= removed) w.albums.remove(id)
    }

    private fun applySettings(w: Work, u: SettingsU) {
        var s = w.settings
        for ((f, c) in u.clocks) {
            val lc = w.sclocks[f] ?: 0L
            val win = c > lc || (c == lc && compareBytes(
                ManifestV2Codec.settingsFieldBytes(u.settings, f),
                ManifestV2Codec.settingsFieldBytes(s ?: AreaSettings(), f),
            ) > 0)
            if (win) {
                s = SettingsFields.take(s, u.settings, f)
                w.sclocks[f] = c
            }
        }
        w.settings = s
    }

    /** Builds the shared state back from the work: album lists from pairs, compact clocks, tombstones within 180 days. */
    private fun output(w: Work, nowMs: Long): SyncShared {
        val items = w.items.values.map { i ->
            val m = w.im[i.id]
            val ids = if (m == null) {
                i.albumIds.filter { w.albumExists(it) }
            } else {
                m.pairs.values.filter { !it.removed && w.albumExists(it.albumId) }.map { it.albumId }.sortedWith(::compareIds)
            }
            if (ids == i.albumIds) i else i.copy(albumIds = ids)
        }
        val metas = w.items.keys.mapNotNull { id -> w.im[id]?.let { compact(it, w) } }
        val tombs = w.tombs.values.filter { it.at + TOMBSTONE_KEEP_MS >= nowMs }.sortedWith { a, b -> compareIds(a.id, b.id) }
        val albumMetas = w.am.values.filter { it.albumId in w.albums || it.removed > 0 }.sortedWith { a, b -> compareIds(a.albumId, b.albumId) }
        val meta = SyncMeta(
            items = metas,
            purged = tombs,
            albums = albumMetas,
            settingsClocks = SettingsFields.ALL.sorted().mapNotNull { f -> w.sclocks[f]?.takeIf { it > 0 }?.let { FieldClock(f, it) } },
            backupQuality = w.quality,
            backupQualityClock = w.qclock,
        )
        return SyncShared(items, w.albums.values.toList(), w.settings, meta)
    }

    /** §26.5: field 1 holds the lowest clock of the item's fields; only fields above it keep their own. */
    private fun compact(m: IM, w: Work): ItemMeta {
        val base = CLOCKED.minOf { m.clockOf(it) }
        val clocks = buildList {
            if (base > 0) add(FieldClock(ItemFields.ID, base))
            for (f in CLOCKED) if (m.clockOf(f) > base) add(FieldClock(f, m.clockOf(f)))
        }
        val pairs = m.pairs.values
            .filter { !(m.floor == 0L && it.clock == 0L && !it.removed && w.albumExists(it.albumId)) }
            .sortedWith { a, b -> compareIds(a.albumId, b.albumId) }
        return ItemMeta(m.id, clocks, pairs, m.supersedes, m.driveCopy)
    }

    // ---- helpers ----

    /** Every clocked field's clock: its own `FieldClock`, else field 1's (the whole entry), else 0. */
    private fun effective(m: ItemMeta?): Map<Int, Long> {
        val base = m?.clockOf(ItemFields.ID) ?: 0L
        return CLOCKED.associateWith { f -> m?.clocks?.firstOrNull { it.field == f }?.clock ?: base }
    }

    /** The item's album pairs: those with clocks, and each of its albums without one at clock 0. */
    private fun pairsOf(item: ItemV2, m: ItemMeta?): List<AlbumClock> {
        val explicit = m?.albumClocks.orEmpty()
        val named = explicit.map { it.albumId }.toSet()
        return explicit + item.albumIds.filter { it !in named }.map { AlbumClock(it, 0, removed = false) }
    }

    private fun updatesOf(op: SyncOp): List<U> = when (op.kind) {
        SyncOp.PUT_ITEM -> {
            val item = op.item!!
            listOf(
                ItemU(
                    item, CLOCKED.associateWith { op.clock }, full = true,
                    pairs = item.albumIds.map { AlbumClock(it, op.clock, removed = false) },
                    supersedes = op.meta?.supersedes, driveCopy = op.meta?.driveCopy,
                ),
            )
        }
        SyncOp.SET_FIELDS -> listOf(ItemU(op.item!!, op.fields.associateWith { op.clock }, full = false, pairs = emptyList(), supersedes = null, driveCopy = null))
        SyncOp.PURGE -> listOf(PurgeU(op.itemId!!, op.clock, Hlc.msOf(op.clock)))
        SyncOp.PUT_ALBUM -> listOf(AlbumPutU(op.album!!, op.clock))
        SyncOp.REMOVE_ALBUM -> listOf(AlbumRemoveU(op.albumId!!, op.clock))
        SyncOp.ALBUM_ADD -> listOf(PairU(op.itemId!!, AlbumClock(op.albumId!!, op.clock, removed = false)))
        SyncOp.ALBUM_REMOVE -> listOf(PairU(op.itemId!!, AlbumClock(op.albumId!!, op.clock, removed = true)))
        SyncOp.SETTINGS -> listOf(SettingsU(op.settings!!, op.fields.associateWith { op.clock }))
        SyncOp.QUALITY -> listOf(QualityU(op.quality, op.clock))
        else -> emptyList()
    }

    /** Items live and not in Recently deleted in [before] that are gone or in Recently deleted in [after]. */
    private fun newlyDeleted(before: SyncShared, after: SyncShared): Set<ObjectId> {
        val now = after.items.associateBy { it.id }
        return before.items.filter { !it.isHistoryItem && it.deletedAt == 0L }
            .filter { val n = now[it.id]; n == null || n.deletedAt != 0L }
            .map { it.id }.toSet()
    }

    private fun compareIds(a: ObjectId, b: ObjectId): Int = Hlc.compareIds(a, b)

    private fun compareCopy(a: DriveCopy?, b: DriveCopy?): Int = when {
        a == b -> 0
        a == null -> -1
        b == null -> 1
        else -> compareIds(a.id, b.id).takeIf { it != 0 } ?: a.level.compareTo(b.level)
    }

    /** Bytewise, unsigned; a shorter array that is a prefix of the other is smaller. */
    internal fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val c = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (c != 0) return c
        }
        return a.size - b.size
    }
}
