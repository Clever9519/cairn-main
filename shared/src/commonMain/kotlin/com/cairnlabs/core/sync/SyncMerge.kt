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
 * ([Result.revived]) so it writes the whole entry again just above that change ([reviveOps]), once for each purge,
 * which brings the item back on every device that removed it. Only the owner's own changes count for this, not the app's ([APPS_OWN]).
 * A purge of an item in Recently deleted, by hand or when its 30 days or a timer ran out, stands at the owner's last change
 * to it ([record]); one of an item that was not in there, at the time of it.
 *
 * **A restore wins over a delete that came before it** (approved by Owner 2026-12-26). `deleted_at` is the one field whose
 * clock alone does not decide: a phone that has not heard of a restore can write the whole entry again, which gives the old
 * date a new clock. The date itself tells when the delete was, so a date older than its clock counts as of that date ([weightOf]).
 * A `set fields` is the owner's own delete, never a repeat, and counts as of its clock whatever that phone's time was ([dated]).
 *
 * Updates of one merge are applied in clock order. A change made after
 * reading another change always has the larger clock (§26.6), so an item's
 * `put item` comes before any later `set fields` on it. A snapshot's entry
 * does not: it stands at its highest clock, so an older change to another of
 * its fields comes first. **What finds no item therefore waits until the rest
 * is applied**, and is applied then if the item is there. An update for an item
 * this device has never had, with no purge to explain it, is counted in
 * [Result.dropped]; the next snapshot of the device that wrote it carries the
 * whole item and heals it.
 */
object SyncMerge {
    /** §26.8 mass-delete guard: more than this many items deleted or purged by one merge. */
    const val MASS_DELETE_ITEMS = 50

    /** §26.8 mass-delete guard: or more than this percentage of the vault's items. */
    const val MASS_DELETE_PERCENT = 20

    private val ONLY_PREVIEW = listOf(ItemFields.THUMB_ID)

    /** Of a value that any other one wins over, also one with no clock. */
    private const val BELOW_ALL = -1L

    /** §26.8: purges are remembered this long, from when this device learned of them ([Tombstone.at]). */
    const val TOMBSTONE_KEEP_MS = 180L * 24 * 60 * 60 * 1000

    /**
     * The fields an item's clocks cover: every mutable Item field, `drive_copy` (field 0), and
     * `album_ids` (field 11), whose clock is that of the last whole entry: the item's **album
     * floor**. An album pair with no `AlbumClock` of its own counts as out of the album at the
     * floor, so a whole entry at a clock puts the item out of every album it does not list.
     */
    private val CLOCKED: List<Int> = (ItemFields.MUTABLE + ItemFields.DRIVE_COPY_CLOCK + ItemFields.ALBUM_IDS).sorted()

    /**
     * §26.8: the clocks that no change of the owner's moves. A preview is made anew by the app, and the name of a smaller copy goes with a whole entry. These alone neither keep an
     * item that was deleted for good nor bring it back.
     */
    internal val APPS_OWN: Set<Int> = setOf(ItemFields.THUMB_ID, ItemFields.DRIVE_COPY_CLOCK)

    /** The clock of the last change that the owner made, by a whole entry, a field or an album. */
    private fun ownersLast(clocks: Map<Int, Long>): Long = clocks.maxOfOrNull { (field, clock) -> if (field in APPS_OWN) 0L else clock } ?: 0L

    class Result(
        val shared: SyncShared,
        /** Deletes held back by the guard, waiting for the owner (§26.8); null when nothing was held. */
        val held: SyncChange?,
        /** Items this device kept over a purge because a field of theirs is later; write [reviveOps] for them. */
        val revived: List<ObjectId>,
        /** Updates skipped: a clock too far ahead, or an item never seen with no purge for it, unless it is so old that a purge would be forgotten by now. */
        val dropped: Int,
        /** The highest clock read, for `SyncState.clock` (§26.6). */
        val highestClock: Long,
        /** Items newly deleted or purged by this merge. */
        val deleted: Int,
        /** Items whose `deleted_at` here won over another value that has this clock, not a lower one. Not every phone may know so: [tellOps]. */
        val overruled: Map<ObjectId, Long> = emptyMap(),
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
     *
     * [waiting]: the deletes that wait for the owner's answer already. While they do, every further delete of the same items waits with
     * them, also the same one read again, when what was read of the others starts anew or in a newer snapshot; however few they are ([run]).
     *
     * [ask]: items of which every delete waits for the owner in the same way, though none does yet: this device cannot know whether the owner was asked already.
     * Without [purges] those are passed over: what the entries were before.
     */
    fun applyAll(
        base: SyncShared, snapshots: List<SyncSnapshot>, changes: List<SyncChange>, nowMs: Long, guard: Boolean = true, waiting: SyncChange? = null, ask: Set<ObjectId> = emptySet(),
        purges: Boolean = true,
    ): Result {
        var dropped = 0
        val updates = mutableListOf<U>()
        for (snapshot in snapshots) dropped += snapshotUpdates(snapshot, nowMs, updates)
        for (op in changes.flatMap { it.ops }) {
            if (Hlc.isTooFarAhead(op.clock, nowMs)) { dropped++; continue }
            updates += updatesOf(op, nowMs)
        }
        if (!purges) updates.removeAll { it is PurgeU }
        return run(base, updates, nowMs, guard, dropped, waiting, ask)
    }

    /** Adds [snapshot]'s updates to [into]; returns how many were dropped. */
    private fun snapshotUpdates(snapshot: SyncSnapshot, nowMs: Long, into: MutableList<U>): Int {
        var dropped = 0
        val m = snapshot.meta
        for (t in m.purged) {
            if (Hlc.isTooFarAhead(t.clock, nowMs)) { dropped++; continue }
            // Nobody learned of it later than now: a phone years ahead in time must not have it remembered for years.
            into += PurgeU(t.id, t.clock, minOf(t.at, learnedAt(t.clock, nowMs)))
        }
        for (item in snapshot.manifest.items) {
            if (item.pendingFold != null) { dropped++; continue }
            val im = m.item(item.id)
            val clocks = effective(im)
            if (clocks.values.any { Hlc.isTooFarAhead(it, nowMs) }) { dropped++; continue }
            val pairs = pairsOf(item, im)
            into += ItemU(datedIfSet(item, clocks, nowMs), clocks, full = true, pairs = pairs, supersedes = im?.supersedes, driveCopy = im?.driveCopy)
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
     *
     * An item put into Recently deleted gets [clock]'s time as its date, if the phone's own time is behind that: a delete must
     * never look older than a restore this phone knew of. The items to commit are those of [Recorded.shared].
     *
     * [byItself]: those of the items gone from [items] that nobody deleted now: their 30 days in Recently deleted, or their timer,
     * ran out. Their purge is written at the item's own last change ([lastChangeOf]), so any change this phone has not heard of,
     * a restore or a timer taken off, is later and brings the item back everywhere. The same for one that the owner takes out of Recently
     * deleted for good by hand: it may have been restored on another phone since. Only what was not in there goes at [clock].
     */
    fun record(
        old: SyncShared,
        items: List<ItemV2>,
        albums: List<Album>,
        settings: AreaSettings?,
        clock: Long,
        nowMs: Long,
        extra: (ObjectId) -> ItemMeta? = { null },
        byItself: Set<ObjectId> = emptySet(),
    ): Recorded {
        val before = old.items.filter { it.pendingFold == null }.associateBy { it.id }
        @Suppress("NAME_SHADOWING")
        val items = items.map { n -> if (before[n.id].let { it != null && it.deletedAt != n.deletedAt }) dated(n, clock, nowMs) else n }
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
            // Links that only follow what went, or was put in place of it, are the app's own (§26.8): just above the last ones, so that they win over those alone.
            val follows = ItemFields.LINKED_IDS in changed && (o.linkedIds - n.linkedIds.toSet()).let { off -> off.isNotEmpty() && off.none { it in after } } &&
                (n.linkedIds - o.linkedIds.toSet()).all { it !in before }
            val owners = if (follows) changed - ItemFields.LINKED_IDS else changed
            // The app makes a preview that is missing anew by itself, and nobody else changes one alone. It goes just above the preview before it: at a fresh clock it
            // would count for the owner's own change, and win over a delete for good that waits for the owner here, or that this phone has not heard of (§26.8).
            // Never with the whole entry: an app from before 2026-12-27 has no rule by which a blank one gives way, and would blank a photo's name.
            if (owners.isNotEmpty()) ops += SyncOp.setFields(n, owners, if (owners == ONLY_PREVIEW) minOf(clock, effective(cur).getValue(ItemFields.THUMB_ID) + 1) else clock)
            if (follows) ops += SyncOp.setFields(n, listOf(ItemFields.LINKED_IDS), minOf(clock, effective(cur).getValue(ItemFields.LINKED_IDS) + 1))
            for (a in n.albumIds.toSet() - o.albumIds.toSet()) ops += SyncOp.albumAdd(id, a, clock)
            for (a in o.albumIds.toSet() - n.albumIds.toSet()) ops += SyncOp.albumRemove(id, a, clock)
        }
        for (id in before.keys - after.keys) {
            // An item that went mid-fold is not gone; only one missing from the new list is purged.
            if (items.none { it.id == id }) ops += SyncOp.purge(id, before.getValue(id).let { if (id in byItself || it.deletedAt != 0L) lastChangeOf(it, old.meta.item(id)) else clock })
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

    /**
     * The owner kept the items a held merge would have deleted: this device's own ops, at [clock], undo it everywhere (§26.8). One op for
     * an item, however many deletes of it are held. Only dates: out of Recently deleted. With a purge among them the whole entry, as the item
     * is here: one that was in Recently deleted before stays there, with the latest date, for a whole entry does not beat a later one elsewhere.
     */
    fun keepOps(held: SyncChange, shared: SyncShared, clock: Long): List<SyncOp> {
        val byId = shared.items.associateBy { it.id }
        val out = mutableListOf<SyncOp>()
        for (id in held.ops.mapNotNull { it.targetItem }.distinct()) {
            val item = byId[id] ?: continue
            if (item.pendingFold != null) continue
            val ops = held.ops.filter { it.targetItem == id }
            out += if (ops.any { it.kind == SyncOp.PURGE }) {
                val latest = maxOf(item.deletedAt, ops.maxOf { it.item?.deletedAt ?: 0L })
                SyncOp.putItem(if (item.deletedAt == 0L) item else item.copy(deletedAt = latest), clock, shared.meta.item(id))
            } else {
                SyncOp.setFields(item.copy(deletedAt = 0), listOf(ItemFields.DELETED_AT), clock)
            }
        }
        return out
    }

    /**
     * What won over a later clock ([Result.overruled]), for the phones that would not come to the same by themselves: those that
     * purged the item and had it back by the whole entry with the old date, so that what won is gone from them, and, for a
     * restore, those whose app goes by the clock alone ([olderApps]: there may be one). The items [but] are sent whole anyway.
     *
     * What won is sent as it is, at the clock it counts as of ([weightOf]): said again, it wins over nothing it had not won over
     * already, so a delete or a restore this phone has not heard of yet keeps its turn. Only a restore for [olderApps] goes just
     * above the old date's clock, where every phone that sees to it writes the same; not at a fresh one, for a delete made since
     * then has to win over it.
     */
    fun tellOps(overruled: Map<ObjectId, Long>, shared: SyncShared, olderApps: Boolean, but: Collection<ObjectId> = emptyList()): List<SyncOp> {
        if (overruled.isEmpty()) return emptyList()
        val purged = shared.meta.purged.mapTo(HashSet()) { it.id }
        return shared.items.filter { it.id in overruled && it.id !in but && it.pendingFold == null && (it.id in purged || olderApps && it.deletedAt == 0L) }
            .map {
                val own = effective(shared.meta.item(it.id)).getValue(ItemFields.DELETED_AT)
                val clock = if (olderApps && it.deletedAt == 0L) overruled.getValue(it.id) + 1 else maxOf(1L, weightOf(it.deletedAt, own))
                SyncOp.setFields(it, listOf(ItemFields.DELETED_AT), clock)
            }
    }

    /**
     * [clock] for whole entries of [items], moved on by a millisecond if one of them was deleted in this very one: the date
     * then tells that it is only repeated ([weightOf]). That can be on a phone whose time is behind, where clocks only count up.
     */
    fun clockOfEntries(items: List<ItemV2>, clock: Long): Long =
        if (items.any { it.deletedAt != 0L && it.deletedAt == Hlc.msOf(clock) }) Hlc.of(Hlc.msOf(clock) + 1) else clock

    /**
     * [clock] for a commit that makes [old] into [new], moved on to the next millisecond if it deletes something and is not the
     * first of its own: the date says no more than the millisecond, and with it every phone keeps the same clock for the field.
     */
    fun clockOfCommit(old: List<ItemV2>, new: List<ItemV2>, clock: Long): Long {
        if (clock == Hlc.of(Hlc.msOf(clock))) return clock
        val dates = old.associate { it.id to it.deletedAt }
        return if (new.any { n -> n.deletedAt != 0L && dates[n.id].let { it != null && it != n.deletedAt } }) Hlc.of(Hlc.msOf(clock) + 1) else clock
    }

    /**
     * Whole entries for items kept over a purge ([Result.revived]), each just above the last change to it here and above that purge. Not at a fresh clock: the app says it, not the
     * owner, so it must not win over what they did on another phone since, such as deleting it for good once more. Never below [atLeast].
     */
    fun reviveOps(ids: List<ObjectId>, shared: SyncShared, atLeast: Long = 0L): List<SyncOp> {
        val byId = shared.items.associateBy { it.id }
        return ids.distinct().mapNotNull { id ->
            byId[id]?.takeIf { it.pendingFold == null }?.let { item ->
                val m = shared.meta.item(id)
                val last = maxOf(effective(m).values.max(), m?.albumClocks.orEmpty().maxOfOrNull { it.clock } ?: 0L, shared.meta.tombstone(id)?.clock ?: 0L)
                SyncOp.putItem(item, clockOfEntries(listOf(item), maxOf(last + 1, atLeast)), m)
            }
        }
    }

    /**
     * Those of [deletes], all of one item, that would still do something to it as it is here ([meta]): a purge until any later change, a date until a later one or a
     * restore (§26.8).
     */
    fun stillCount(meta: ItemMeta?, deletes: List<SyncOp>): List<SyncOp> {
        val clocks = effective(meta)
        val last = maxOf(ownersLast(clocks), meta?.albumClocks.orEmpty().maxOfOrNull { it.clock } ?: 0L)
        return deletes.filter { (if (it.kind == SyncOp.PURGE) last else clocks.getValue(ItemFields.DELETED_AT)) <= it.clock }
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
        /** The owner's latest change to the item: its fields and its album pairs. A purge removes it only above this. */
        fun maxClock(): Long = maxOf(ownersLast(clocks), pairs.values.maxOfOrNull { it.clock } ?: 0L)
        val floor: Long get() = clockOf(ItemFields.ALBUM_IDS)

        /** A pair at or below the floor says nothing the floor does not, unless it puts the item in. */
        fun tidyPairs() {
            val f = floor
            pairs.values.removeAll { it.clock < f || (it.clock == f && it.removed) }
        }
    }

    private class Work(base: SyncShared, nowMs: Long) {
        val items = LinkedHashMap<ObjectId, ItemV2>()
        val im = HashMap<ObjectId, IM>()
        val tombs = HashMap<ObjectId, Tombstone>()
        val albums = LinkedHashMap<ObjectId, Album>()
        val am = HashMap<ObjectId, AlbumMeta>()
        var settings: AreaSettings? = base.settings
        val sclocks = HashMap<Int, Long>()
        var quality = base.meta.backupQuality
        var qclock = base.meta.backupQualityClock

        /** By item, the highest clock at which a value lost to one with no higher clock. */
        val overruled = HashMap<ObjectId, Long>()

        /** What this merge's purges took: the `deleted_at` of each. A whole entry that brings one back may have an older date, or one told of may be read here. */
        val gone = HashMap<ObjectId, ItemU>()

        init {
            for (i in base.items) {
                val m = IM(i.id)
                val stored = base.meta.item(i.id)
                m.clocks.putAll(effective(stored))
                items[i.id] = datedIfSet(i, m.clocks, nowMs)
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

    /**
     * The merge with the mass-delete guard. While the owner is asked about an item ([waiting]), no delete of it goes through, whatever its
     * clock: not the same one read again, nor a later one, as when the other phone empties Recently deleted before the answer. Judged by
     * itself, or in small rounds, it would pass for a small one, and the question would be answered by itself. It waits with the others
     * and is no part of what the guard counts. The same for the items [ask] names.
     */
    private fun run(base: SyncShared, updates: List<U>, nowMs: Long, guard: Boolean, droppedIn: Int, waiting: SyncChange?, ask: Set<ObjectId> = emptySet()): Result {
        val all = merge(base, updates, nowMs, droppedIn)
        if (!guard) return all.result
        val askedAbout = waiting?.ops.orEmpty().mapNotNullTo(HashSet()) { it.targetItem } + ask
        // Not one that has a change later than all of its deletes: that change wins, and is told at once, as without a question. By the
        // merge of everything read, so one that beats the delete that waits, but not a later one, lets nothing through.
        val asked = if (askedAbout.isEmpty()) emptySet() else {
            val after = all.result.shared.items.associateBy { it.id }
            base.items.filter { i -> i.id in askedAbout && after[i.id].let { it == null || i.deletedAt == 0L && it.deletedAt != 0L } }.mapTo(HashSet()) { it.id }
        }
        val (again, news) = if (asked.isEmpty()) emptyList<SyncOp>() to updates else holdBack(updates) { id -> id in asked }
        val first = if (again.isEmpty()) all else merge(base, news, nowMs, droppedIn)
        val stillHeld = again.distinct().filter { it !in waiting?.ops.orEmpty() }

        val deletedIds = newlyDeleted(base, first.result.shared)
        val total = base.items.count { !it.isHistoryItem }
        val tripped = deletedIds.size > MASS_DELETE_ITEMS || (deletedIds.isNotEmpty() && deletedIds.size * 100 > total * MASS_DELETE_PERCENT)
        if (!tripped) return if (again.isEmpty()) first.result else with(first.result) {
            Result(shared, SyncChange(stillHeld).takeIf { stillHeld.isNotEmpty() }, revived, dropped, maxOf(all.result.highestClock, highestClock), deleted, overruled)
        }

        val (held, kept) = holdBack(news) { id -> id in deletedIds }
        val second = merge(base, kept, nowMs, droppedIn).result
        return Result(second.shared, SyncChange(stillHeld + held), second.revived, second.dropped, maxOf(all.result.highestClock, second.highestClock), second.deleted, second.overruled)
    }

    /** The deletes of [updates] whose item [holds] says so of, as ops for the owner to answer, each at the clock it counts as of; and what is left. */
    private fun holdBack(updates: List<U>, holds: (id: ObjectId) -> Boolean): Pair<List<SyncOp>, List<U>> {
        val held = mutableListOf<SyncOp>()
        val kept = mutableListOf<U>()
        for (u in updates) {
            // An old date that a whole entry repeats keeps its age: as a `set fields` it would pass for a new delete.
            fun asOf(u: ItemU) = maxOf(1L, weightOf(u.item.deletedAt, u.clocks.getValue(ItemFields.DELETED_AT)))
            when {
                u is PurgeU && holds(u.itemId) -> held += SyncOp.purge(u.itemId, u.clock)
                u is ItemU && ItemFields.DELETED_AT in u.clocks && u.item.deletedAt != 0L && holds(u.item.id) -> {
                    held += SyncOp.setFields(u.item.copy(pendingFold = null), listOf(ItemFields.DELETED_AT), asOf(u))
                    val rest = u.clocks - ItemFields.DELETED_AT
                    if (rest.isNotEmpty() || u.pairs.isNotEmpty()) {
                        kept += ItemU(u.item, rest, u.full, u.pairs, u.supersedes, u.driveCopy)
                    }
                }
                else -> kept += u
            }
        }
        return held to kept
    }

    private class Pass(val result: Result)

    private fun merge(base: SyncShared, updates: List<U>, nowMs: Long, droppedIn: Int): Pass {
        val w = Work(base, nowMs)
        var dropped = droppedIn
        var highest = 0L
        val revived = LinkedHashSet<ObjectId>()
        val early = mutableListOf<U>()
        // A purge after what else has its clock: that may be the very change it was written at ([lastChangeOf]).
        for (u in updates.sortedWith(compareBy({ it.sortClock }, { it is PurgeU }))) {
            highest = maxOf(highest, u.sortClock)
            when (u) {
                is ItemU -> if (!applyItem(w, u)) early += u
                is PairU -> if (!applyPair(w, u.itemId, u.pair)) early += u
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
        // Once more, for those whose item came after them. The clocks decide per field, so nothing newer is undone.
        for (u in early) {
            val (id, placed) = when (u) {
                is ItemU -> u.item.id to applyItem(w, u)
                is PairU -> u.itemId to applyPair(w, u.itemId, u.pair)
                else -> continue
            }
            // Older than purges are remembered, and no record names the item: its purge was forgotten, and nothing is missing.
            val forgotten = id !in w.tombs && Hlc.msOf(u.sortClock) + TOMBSTONE_KEEP_MS < nowMs
            if (!placed && !forgotten && (w.tombs[id]?.clock ?: -1L) < u.sortClock) dropped++
        }
        val shared = output(w, nowMs)
        val overruled = w.overruled.filter { (id, c) -> w.im[id]?.let { it.clockOf(ItemFields.DELETED_AT) <= c } == true }
        val result = Result(shared, null, revived.filter { it in w.items }, dropped, highest, newlyDeleted(base, shared).size, overruled)
        return Pass(result)
    }

    /** Applies an item update; false when its item is not here (yet). A whole entry puts it here, unless a purge explains it. */
    private fun applyItem(w: Work, u: ItemU): Boolean {
        val id = u.item.id
        val tomb = w.tombs[id]?.clock ?: -1L
        val present = w.items[id]
        if (present == null) {
            val top = ownersLast(u.clocks)
            if (!u.full) return false
            if (tomb >= 0 && top <= tomb) return true
            val m = IM(id)
            for (f in CLOCKED) m.clocks[f] = u.clocks[f] ?: 0L
            m.supersedes = u.supersedes
            m.driveCopy = u.driveCopy
            for (p in u.pairs) mergePair(m, p)
            m.tidyPairs()
            w.items[id] = u.item.copy(pendingFold = null)
            w.im[id] = m
            w.gone.remove(id)?.let { applyItem(w, it) }
            return true
        }
        val m = w.im.getValue(id)
        val whole = m.floor
        var item: ItemV2 = present
        // §26.8: what a repair made of a file, and nobody said more of, gives way to any other whole entry, also to one from before sync, which has no clock.
        // Only the name of its smaller copy counts, by its clock, for that file may be all there is on the set.
        val blankHere = isBlank(present, whole)
        val blankThere = isBlank(u.item, u.clocks[ItemFields.ALBUM_IDS] ?: 0L)
        val givesWay = u.full && blankThere && !blankHere
        val takes = u.full && blankHere && !blankThere
        // What no change sets comes with it too: a repair takes a note for a file, for it only looks at what is inside.
        if (takes && u.item.plaintextSize == present.plaintextSize) {
            item = ItemFields.MUTABLE.fold(u.item.copy(pendingFold = null, albumIds = present.albumIds)) { i, f -> ItemFields.take(i, present, f) }
        }
        for ((f, c) in u.clocks) {
            if (givesWay && c < Hlc.UNHEARD_BELOW && f != ItemFields.DRIVE_COPY_CLOCK && !(f == ItemFields.DELETED_AT && u.item.deletedAt != 0L)) continue
            if (f == ItemFields.DRIVE_COPY_CLOCK) {
                val lc = m.clockOf(f)
                if (c > lc || (c == lc && compareCopy(u.driveCopy, m.driveCopy) > 0)) {
                    m.driveCopy = u.driveCopy
                    m.clocks[f] = c
                }
                continue
            }
            if (f == ItemFields.ALBUM_IDS) {
                if (c > m.floor || takes) m.clocks[f] = c
                continue
            }
            if (f !in ItemFields.MUTABLE) continue
            val lc = m.clockOf(f).let { if (takes && it < Hlc.UNHEARD_BELOW && !(f == ItemFields.DELETED_AT && item.deletedAt != 0L)) BELOW_ALL else it }
            if (f == ItemFields.DELETED_AT) {
                val wins = compareDeletedAt(u.item.deletedAt, c, item.deletedAt, lc) > 0
                // What was here may have won over a later whole entry before: by the clock alone, that entry's value is still the one to beat.
                // At the very same clock too: a phone whose time is behind counts up to just where another one told of a restore.
                val lost = if (wins) maxOf(lc, if (takes) 0L else whole) else c
                val kept = if (wins) c else lc
                if (lost > kept || lost == kept && item.deletedAt != u.item.deletedAt) w.overruled[id] = maxOf(w.overruled[id] ?: 0L, lost)
                if (wins) {
                    item = ItemFields.take(item, u.item, f)
                    m.clocks[f] = c
                }
                continue
            }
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

    /** An entry that a repair made of a file, whose whole was never said at a phone's own time ([Hlc.UNHEARD_BELOW]). */
    private fun isBlank(item: ItemV2, whole: Long): Boolean = item.looksFound && whole < Hlc.UNHEARD_BELOW

    private fun applyPair(w: Work, itemId: ObjectId, pair: AlbumClock): Boolean {
        val m = w.im[itemId] ?: return false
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
        w.tombs[u.itemId] = Tombstone(u.itemId, maxOf(u.clock, old?.clock ?: 0L), maxOf(u.at, old?.at ?: 0L))
        val m = w.im[u.itemId] ?: return
        if (m.maxClock() <= u.clock && !isRestoreUnheardOf(w.items[u.itemId], m, u.clock)) {
            w.items.remove(u.itemId)?.let {
                w.gone[u.itemId] = ItemU(it, mapOf(ItemFields.DELETED_AT to m.clockOf(ItemFields.DELETED_AT)), full = false, pairs = emptyList(), supersedes = null, driveCopy = null)
            }
            w.im.remove(u.itemId)
        } else if (old == null || old.clock < u.clock || m.floor <= u.clock) {
            // Said once. A purge that is read again (§26.6) has had its answer: another whole entry at a fresh clock would win over
            // what another phone did since and has not sent yet. Unless nobody wrote the item whole since: one that came back out of a snapshot.
            revived += u.itemId
        }
    }

    /**
     * Whether a purge at [purge] is of a phone that had [item] in Recently deleted and had not heard that it was restored. Its clock is that of the last change
     * the phone knew of ([lastChangeOf]). Here that change is the whole entry said again, whose date the restore had won over. A phone that
     * knew of the restore would have had to delete the item once more, and that date would stand here.
     */
    private fun isRestoreUnheardOf(item: ItemV2?, m: IM, purge: Long): Boolean =
        item != null && item.deletedAt == 0L && item.deleteAfter == 0L && m.maxClock() == purge &&
            m.clockOf(ItemFields.DELETED_AT) in 1L until purge && m.floor == purge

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

    // ---- Recently deleted: which value of `deleted_at` wins ----

    /** As of when [deletedAt] at [clock] counts: a restore, and a delete made at that clock, of the clock; a date older than it, of the date. */
    private fun weightOf(deletedAt: Long, clock: Long): Long =
        if (deletedAt == 0L || deletedAt >= Hlc.msOf(clock)) clock else Hlc.of(maxOf(deletedAt, 0L))

    /**
     * Above 0 when `deleted_at` [a] at clock [ac] wins over [b] at [bc]. One fixed order over all values, so the largest wins
     * whatever the order of reading, and however merges are grouped: the weight; a restore before a date; the value; the clock, which
     * then says no more than which entry repeated the date last. A 0 that never had a clock is no restore: from before sync, a photo
     * in Recently deleted on one phone stays there, as it always did.
     */
    private fun compareDeletedAt(a: Long, ac: Long, b: Long, bc: Long): Int =
        weightOf(a, ac).compareTo(weightOf(b, bc)).takeIf { it != 0 }
            ?: (a == 0L && ac > 0).compareTo(b == 0L && bc > 0).takeIf { it != 0 }
            ?: a.compareTo(b).takeIf { it != 0 }
            ?: ac.compareTo(bc)

    /** [item] deleted at [clock]: its date is not older than that. A clock no other phone would take says nothing of the time. */
    private fun dated(item: ItemV2, clock: Long, nowMs: Long): ItemV2 =
        if (item.deletedAt == 0L || item.deletedAt >= Hlc.msOf(clock) || Hlc.isTooFarAhead(clock, nowMs)) item else item.copy(deletedAt = Hlc.msOf(clock))

    /** The entry [item] with [clocks]: its date is of a `set fields` when it is younger than the last whole entry, whose clock the album list has. */
    private fun datedIfSet(item: ItemV2, clocks: Map<Int, Long>, nowMs: Long): ItemV2 {
        val clock = clocks[ItemFields.DELETED_AT] ?: 0L
        return if (clock > (clocks[ItemFields.ALBUM_IDS] ?: 0L)) dated(item, clock, nowMs) else item
    }

    // ---- helpers ----

    /** When this device learned of a purge at [clock] that it reads now: now, or the purge's own time if this phone's is behind that. */
    private fun learnedAt(clock: Long, nowMs: Long): Long = maxOf(nowMs, Hlc.msOf(clock))

    /**
     * The clock of the last change to [item], its album pairs included ([IM.maxClock]), but not one before the
     * time it was deleted: a delete from before sync has no clock. An op has a clock above 0.
     */
    private fun lastChangeOf(item: ItemV2, m: ItemMeta?): Long =
        maxOf(maxOf(ownersLast(effective(m)), m?.albumClocks.orEmpty().maxOfOrNull { it.clock } ?: 0L), maxOf(Hlc.of(maxOf(item.deletedAt, 0L)), 1L))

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

    private fun updatesOf(op: SyncOp, nowMs: Long): List<U> = when (op.kind) {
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
        SyncOp.SET_FIELDS -> listOf(ItemU(if (ItemFields.DELETED_AT in op.fields) dated(op.item!!, op.clock, nowMs) else op.item!!, op.fields.associateWith { op.clock }, full = false, pairs = emptyList(), supersedes = null, driveCopy = null))
        SyncOp.PURGE -> listOf(PurgeU(op.itemId!!, op.clock, learnedAt(op.clock, nowMs)))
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
        else -> compareIds(a.id, b.id).takeIf { it != 0 } ?: a.level.compareTo(b.level).takeIf { it != 0 } ?: a.format.compareTo(b.format)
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
