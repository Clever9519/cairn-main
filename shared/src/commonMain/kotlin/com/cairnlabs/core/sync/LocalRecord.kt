package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState

/**
 * §26.5, P34.6: every local commit of an attached area becomes ops in its
 * `SyncState.pending`, so the next [SetSync.push] carries it to the other
 * phones. Called on each commit with the manifest before ([old]) and the one
 * about to be written ([next]).
 *
 * Nothing is recorded when [next] has no `sync` (not attached, or a decoy),
 * when [old] had none (the commit that attaches), or when the commit is a
 * sync's own (the caller passes that commit as it is, unrecorded).
 *
 * P35.28: a commit that makes no op still moves the clock. The v1 head (§26.11) shows more than the ops carry (the last
 * backup's date, an item mid-fold), and the same clock has to mean the same head ([SetSync.headStands]).
 */
object LocalRecord {

    fun apply(old: ManifestV2, next: ManifestV2, nowMs: Long): ManifestV2 = apply(old, next, nowMs) { null }

    /**
     * [order] (P36.18): where the new changes go among those that wait; null, or none: at the end. [byItself] (§26.8): items gone
     * from [next] that nobody deleted now, as [SyncMerge.record] has it.
     */
    internal fun apply(old: ManifestV2, next: ManifestV2, nowMs: Long, byItself: Set<ObjectId> = emptySet(), order: (SyncState) -> PendingChanges?): ManifestV2 {
        val s = next.sync ?: return next
        if (old.sync == null) return next
        val clock = SyncMerge.clockOfCommit(old.items, next.items, Hlc.next(s.clock, nowMs))
        val base = SyncShared(old.items, old.albums, old.areaSettings, s.meta)
        val rec = SyncMerge.record(base, next.items, next.albums, next.areaSettings, clock, nowMs, byItself = byItself)
        if (rec.ops.isEmpty()) return next.copy(sync = s.copy(clock = clock))
        // §26.7: revoked, so nothing to send; the clocks still count if this phone joins a set again.
        if (s.takenOver) return next.copy(items = rec.shared.items, sync = s.copy(clock = clock, meta = rec.shared.meta))
        return next.copy(
            items = rec.shared.items,
            sync = s.copy(
                clock = clock,
                meta = rec.shared.meta,
                pending = s.pending?.ops.orEmpty().let { ops -> SyncChange(order(s)?.add(ops, rec.ops) ?: (ops + rec.ops)) },
                // §26.9: what this commit's purges free on Drive, once every phone has seen them.
                removals = s.removals + SetSync.removalsFor(rec.ops, base),
            ),
        )
    }

    /**
     * §26.10: the owner picked how photos go to Drive. One `QUALITY` op, so
     * every phone in the set takes the same level. Null when [m] is not
     * attached to a set (there is nothing to share it with).
     */
    fun setQuality(m: ManifestV2, level: Int, nowMs: Long): ManifestV2? {
        val s = m.sync?.takeIf { !it.takenOver } ?: return null
        require(level in SyncMeta.QUALITY_ORIGINAL..SyncMeta.QUALITY_SAVER) { "quality is 1, 2 or 3" }
        if (s.meta.quality == level) return m
        val clock = Hlc.next(s.clock, nowMs)
        return m.copy(
            sync = s.copy(
                clock = clock,
                meta = s.meta.copy(backupQuality = level, backupQualityClock = clock),
                pending = SyncChange(s.pending?.ops.orEmpty() + SyncOp.quality(level, clock)),
            ),
        )
    }

    /**
     * §26.10: this phone made, changed or dropped the Drive copies of some
     * photos ([copies]: item id to its new meta, `drive_copy` null = none).
     * Each item is written whole, so other phones see the new piece name; what waited to be sent about it is in there.
     *
     * An item whose delete waits for the owner is told of below that delete ([sayBelow]): a fresh clock would win over the delete everywhere, and
     * answer for the owner.
     */
    fun setCopies(m: ManifestV2, copies: Map<ObjectId, ItemMeta>, nowMs: Long): ManifestV2 = setCopies(m, copies, nowMs) { null }

    internal fun setCopies(m: ManifestV2, copies: Map<ObjectId, ItemMeta>, nowMs: Long, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val asked = askedAbout(m)
        if (asked.isEmpty() || copies.keys.none { it in asked }) return setTheirCopies(m, copies, nowMs, order)
        val meta = m.sync!!.meta
        val named = m.items.filter { it.id in copies && it.id in asked && it.pendingFold == null }.mapNotNull { item ->
            val had = meta.item(item.id)
            val to = copies.getValue(item.id)
            if (to.driveCopy == had?.driveCopy) null else item to ItemMeta(item.id, supersedes = to.supersedes ?: had?.supersedes, driveCopy = to.driveCopy)
        }
        val said = sayBelow(m, named, asked, nowMs) { ops, puts -> order(m.sync)?.replace(ops, puts) ?: (ops + puts) }
        return setTheirCopies(said, copies - asked.keys, nowMs, order)
    }

    /**
     * §26.8: the items whose delete waits for the owner's answer, each with the lowest clock of those deletes. Only those count that nothing done here since wins over: a
     * name below another one would be below what this phone told already, too, and nobody would hear it. Not an item with none left: there is nothing to answer.
     */
    private fun askedAbout(m: ManifestV2): Map<ObjectId, Long> {
        val s = m.sync ?: return emptyMap()
        val held = s.heldDeletes?.ops.orEmpty().filter { it.targetItem != null }.groupBy { it.targetItem!! }
        if (held.isEmpty()) return emptyMap()
        return m.items.mapNotNull { i -> held[i.id]?.let { SyncMerge.stillCount(s.meta.item(i.id), it) }?.takeIf { it.isNotEmpty() }?.let { ops -> i.id to ops.minOf { it.clock } } }.toMap()
    }

    /** The clock of the name of an item's smaller copy, also of the name "none". */
    private fun nameClock(meta: ItemMeta?): Long = meta?.clocks?.firstOrNull { it.field == ItemFields.DRIVE_COPY_CLOCK }?.clock ?: meta?.clockOf(ItemFields.ID) ?: 0L

    /** Where the next name of an item goes whose delete at [delete] waits: within the millisecond before it, above the last name. Null: there is no room, for the last one stands there or later. */
    private fun nextBelow(delete: Long, meta: ItemMeta?): Long? = maxOf(1L, delete - Hlc.of(1), nameClock(meta) + 1).takeIf { it < delete }

    /**
     * Whole entries for [items], each with what its record is to name, below the delete of it that waits ([asked]). So the answer stays the owner's, and of several
     * names the last one wins on every phone. Where there is no room below the delete the name is this index's alone until the answer ([namedInSilence]).
     */
    private fun sayBelow(
        m: ManifestV2, items: List<Pair<ItemV2, ItemMeta?>>, asked: Map<ObjectId, Long>, nowMs: Long, add: (ops: List<SyncOp>, puts: List<SyncOp>) -> List<SyncOp>,
    ): ManifestV2 {
        val s = m.sync ?: return m
        if (items.isEmpty()) return m
        val (counted, silent) = items.map { (item, to) ->
            val delete = asked.getValue(item.id)
            val clock = nextBelow(delete, s.meta.item(item.id))
            SyncOp.putItem(item, clock ?: maxOf(1L, delete - 1), to) to (clock != null)
        }.partition { it.second }
        val meta = if (counted.isEmpty()) s.meta else
            SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(counted.map { it.first }), nowMs, guard = false).shared.meta
        val names = silent.associate { (op, _) -> op.targetItem!! to op.meta }
        val known = if (names.isEmpty()) emptySet() else meta.items.mapTo(HashSet()) { it.id }
        val all = if (names.isEmpty()) meta else meta.copy(
            items = meta.items.map { i -> if (i.id in names) i.copy(supersedes = names[i.id]?.supersedes ?: i.supersedes, driveCopy = names[i.id]?.driveCopy) else i } +
                names.filterKeys { it !in known }.map { (id, to) -> ItemMeta(id, supersedes = to?.supersedes, driveCopy = to?.driveCopy) },
        )
        return m.copy(sync = s.copy(meta = all, pending = SyncChange(add(s.pending?.ops.orEmpty(), counted.map { it.first } + silent.map { it.first }))))
    }

    /**
     * The items with a held delete that have a smaller copy whose name found no room below that delete ([sayBelow]): once the owner kept them it is to be told ([tellCopies]).
     * By all of their deletes: one that counts no more, for the owner deleted the photo here too, may have counted when the name was kept to this index.
     */
    internal fun namedInSilence(m: ManifestV2): Set<ObjectId> {
        val s = m.sync ?: return emptySet()
        val lowest = s.heldDeletes?.ops.orEmpty().filter { it.targetItem != null }.groupBy({ it.targetItem!! }, { it.clock }).mapValues { (_, clocks) -> clocks.min() }
        return lowest.filter { (id, delete) -> s.meta.item(id).let { it?.driveCopy != null && nextBelow(delete, it) == null } }.keys
    }

    /** [isUnheard], and no phone deleted it for good as far as this one knows. */
    private fun isUnheardOf(s: SyncState, item: ItemV2): Boolean = item.isUnheard(s.meta.item(item.id)) && s.meta.tombstone(item.id) == null

    /**
     * Whole entries for [items], each with what its record is to name, below every other clock ([Hlc.UNHEARD_BELOW]) and above the last one said there. What the owner
     * did to one since is said after it, at its own clock: such an entry wins over nothing, and with a restore left out the photo stayed in Recently deleted on every
     * other phone (seed 581086708).
     */
    private fun putBelow(m: ManifestV2, items: List<Pair<ItemV2, ItemMeta?>>, nowMs: Long, add: (ops: List<SyncOp>, puts: List<SyncOp>) -> List<SyncOp>): ManifestV2 {
        val s = m.sync ?: return m
        val waiting = s.pending?.ops.orEmpty()
        val puts = items.flatMap { (item, to) ->
            val had = s.meta.item(item.id)
            val last = maxOf(had?.clockOf(ItemFields.ID) ?: 0L, nameClock(had).takeIf { it < Hlc.UNHEARD_BELOW } ?: 0L)
            listOf(SyncOp.putItem(item, minOf(last + 1, Hlc.UNHEARD_BELOW - 1), to)) + (sinceFound(item, had) - waiting.toSet())
        }
        val meta = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(puts), nowMs, guard = false).shared.meta
        return m.copy(sync = s.copy(meta = meta, pending = SyncChange(add(waiting, puts))))
    }

    /**
     * [item] whole, for a change of the app's own ([to] names a smaller copy, or it is said again for another account): just above the last whole entry, so that it wins over that
     * one alone, and what the owner did since after it, each at its own clock. At a fresh clock it would pass for something the owner did, and bring back what was deleted for good.
     */
    private fun wholeByItself(item: ItemV2, had: ItemMeta?, to: ItemMeta?): List<SyncOp> =
        SyncMerge.clockOfEntries(listOf(item), nameClock(had) + 1).let { at -> listOf(SyncOp.putItem(item, at, to)) + since(item, had, at + 1) }

    /**
     * What this index alone notes of an entry of [wholeByItself], in no record: its preview counts as said right after it. That is no change of the owner's, and [isNew] tells
     * by it such an entry that still waits from the one with which an item was added.
     */
    private fun marksOf(ops: List<SyncOp>): List<SyncOp> = ops.filter { it.kind == SyncOp.PUT_ITEM }.map { SyncOp.setFields(it.item!!, listOf(ItemFields.THUMB_ID), it.clock + 1) }

    /**
     * The entry with which [item] was added still waits, so no phone can have heard of it, nor deleted it. One that got a new preview meanwhile looks like one said again
     * ([marksOf]): then the answer is no, which costs one look at its smaller copy (§26.5).
     */
    private fun isNew(s: SyncState, item: ItemV2): Boolean {
        val had = s.meta.item(item.id) ?: return false
        val at = nameClock(had)
        return item.deletedAt == 0L && had.clockOf(ItemFields.THUMB_ID) <= at && s.pending?.ops.orEmpty().any { it.kind == SyncOp.PUT_ITEM && it.targetItem == item.id && it.clock == at }
    }

    /** What was done to [item] since a repair found it, each at the clock it has here. Not the preview: the grid makes that one anew by itself. */
    private fun sinceFound(item: ItemV2, meta: ItemMeta?): List<SyncOp> = since(item, meta, Hlc.UNHEARD_BELOW)

    private fun since(item: ItemV2, meta: ItemMeta?, from: Long): List<SyncOp> =
        meta?.clocks.orEmpty().filter { it.clock >= from && it.field in ItemFields.MUTABLE && it.field != ItemFields.THUMB_ID }
            .groupBy({ it.clock }, { it.field }).map { (clock, fields) -> SyncOp.setFields(item, fields.sorted(), clock) } +
            meta?.albumClocks.orEmpty().filter { it.clock >= from }
                .map { if (it.removed) SyncOp.albumRemove(item.id, it.albumId, it.clock) else SyncOp.albumAdd(item.id, it.albumId, it.clock) }

    private fun setTheirCopies(m: ManifestV2, copies: Map<ObjectId, ItemMeta>, nowMs: Long, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val s = m.sync ?: return m
        if (copies.isEmpty()) return m
        val unheard = m.items.filter { it.id in copies && it.pendingFold == null && isUnheardOf(s, it) }
        if (unheard.isNotEmpty()) {
            val named = unheard.filter { copies.getValue(it.id).driveCopy != s.meta.item(it.id)?.driveCopy }.map { it to copies.getValue(it.id) }
            val said = if (named.isEmpty()) m else putBelow(m, named, nowMs) { ops, puts -> order(s)?.replace(ops, puts) ?: (ops + puts) }
            return setTheirCopies(said, copies - unheard.map { it.id }.toSet(), nowMs, order)
        }
        val ops = s.pending?.ops.orEmpty()
        val marks = mutableListOf<SyncOp>()
        val puts = m.items.filter { it.id in copies && it.pendingFold == null }.flatMap { item ->
            val to = copies.getValue(item.id)
            val had = s.meta.item(item.id)
            if (to.driveCopy == had?.driveCopy && (to.supersedes == null || to.supersedes == had?.supersedes)) emptyList()
            else ItemMeta(item.id, supersedes = to.supersedes ?: had?.supersedes, driveCopy = to.driveCopy).let {
                if (nameClock(had) == 0L || isNew(s, item)) listOf(SyncOp.putItem(item, SyncMerge.clockOfEntries(listOf(item), Hlc.next(s.clock, nowMs)), it)) else wholeByItself(item, had, it).also { said -> marks += marksOf(said) } - ops.toSet()
            }
        }
        if (puts.isEmpty()) return m
        val shared = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(puts + marks), nowMs, guard = false).shared
        return m.copy(sync = s.copy(clock = maxOf(s.clock, puts.maxOf { it.clock }), meta = shared.meta, pending = SyncChange(order(s)?.replace(ops, puts) ?: (ops + puts))))
    }

    /**
     * P36.18: the items [ids] of [m] as changes still to be sent, those that have none waiting: Drive does not hold them,
     * so what goes up first must not name them. One whose delete waits for the owner goes below that delete ([sayBelow]).
     * [m] itself when there is nothing to add. With [unheardBelow] what [isUnheard] goes below every other clock: this phone cannot know that
     * the set has no more to say of it, on another account or in a record that could not be read. With [byItself] the app says them again, not the owner ([wholeByItself]).
     */
    internal fun putAgain(m: ManifestV2, ids: Set<ObjectId>, nowMs: Long, unheardBelow: Boolean = false, byItself: Boolean = false, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val s = m.sync ?: return m
        val waiting = s.pending?.ops.orEmpty()
        val put = waiting.mapNotNullTo(HashSet()) { op -> op.targetItem?.takeIf { op.kind == SyncOp.PUT_ITEM } }
        val asked = askedAbout(m)
        val (quiet, items) = m.items.filter { it.id in ids && it.id !in put && it.pendingFold == null }.partition { it.id in asked }
        if (quiet.isNotEmpty()) {
            val said = sayBelow(m, quiet.map { it to s.meta.item(it.id) }, asked, nowMs) { ops, puts -> order(s)?.add(ops, puts) ?: (ops + puts) }
            return putAgain(said, ids, nowMs, unheardBelow, byItself, order)
        }
        if (items.isEmpty()) return m
        if (unheardBelow) {
            val low = items.filter { isUnheardOf(s, it) }
            if (low.isNotEmpty()) return putAgain(putBelow(m, low.map { it to s.meta.item(it.id) }, nowMs) { ops, puts -> order(s)?.add(ops, puts) ?: (ops + puts) }, ids, nowMs, true, byItself, order)
        }
        val fresh = Hlc.next(s.clock, nowMs)
        val marks = mutableListOf<SyncOp>()
        val ops = items.flatMap { item ->
            val had = s.meta.item(item.id)
            // Never said by any phone: the owner's own doing, as a photo added just now.
            if (!byItself || nameClock(had) == 0L) listOf(SyncOp.putItem(item, SyncMerge.clockOfEntries(listOf(item), fresh), had)) else wholeByItself(item, had, had).also { said -> marks += marksOf(said) } - waiting.toSet()
        }
        val clock = maxOf(s.clock, ops.maxOf { it.clock })
        val meta = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(ops + marks), nowMs, guard = false).shared.meta
        return m.copy(sync = s.copy(clock = clock, meta = meta, pending = SyncChange(order(s)?.add(waiting, ops) ?: (waiting + ops))))
    }

    /**
     * What the owner did to [item] since a repair made it of a loose file ([looksFound]): the fields that no repair fills in, and those that have a clock.
     * The rest is what the repair did not know.
     */
    internal fun ownersFields(item: ItemV2, meta: ItemMeta?): List<Int> = OWNERS.filter { (_, isSet) -> isSet(item) }.map { it.first }
        // Not the preview: the grid makes that one anew by itself.
        .union(meta?.clocks.orEmpty().filter { it.clock >= Hlc.UNHEARD_BELOW && it.field in ItemFields.MUTABLE && it.field != ItemFields.THUMB_ID }.map { it.field }).sorted()

    private val OWNERS: List<Pair<Int, (ItemV2) -> Boolean>> = listOf(
        ItemFields.DELETED_AT to { it.deletedAt != 0L },
        ItemFields.FAVOURITE to { it.favourite },
        ItemFields.CAPTION to { it.caption.isNotEmpty() },
        ItemFields.ORIGINAL_NAME to { it.originalName.isNotEmpty() },
        ItemFields.DELETE_AFTER to { it.deleteAfter != 0L },
        ItemFields.LINKED_IDS to { it.linkedIds.isNotEmpty() },
        ItemFields.MARKS_MS to { it.marksMs.isNotEmpty() },
        ItemFields.TITLE to { it.title.isNotEmpty() },
        ItemFields.PREVIEW to { it.preview.isNotEmpty() },
    )

    /**
     * [putAgain] for a phone that takes its first place in a set, for all but what a repair made of loose files ([looksFound]). Of those this phone knows no
     * name, date or preview, and the set may: a whole entry at a fresh clock would blank them on every phone and undo older deletes. Only what the owner
     * did to one since is said; the first sync hears the rest, and what the set does not know goes up with it.
     */
    internal fun putAtJoin(m: ManifestV2, nowMs: Long, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val (found, own) = m.items.filter { it.pendingFold == null }.partition { it.looksFound }
        val put = putAgain(m, own.mapTo(HashSet()) { it.id }, nowMs, order = order)
        val s = put.sync ?: return put
        val touched = found.filter { ownersFields(it, null).isNotEmpty() || it.albumIds.isNotEmpty() }
        if (touched.isEmpty()) return put
        val clock = SyncMerge.clockOfEntries(touched, Hlc.next(s.clock, nowMs))
        val ops = touched.flatMap { item ->
            val fields = ownersFields(item, null) - ItemFields.DELETED_AT
            listOfNotNull(
                fields.takeIf { it.isNotEmpty() }?.let { SyncOp.setFields(item, it, clock) },
                // A delete counts as of when it was made, or it would win over a later restore.
                item.takeIf { it.deletedAt != 0L }?.let { SyncOp.setFields(it, listOf(ItemFields.DELETED_AT), Hlc.of(it.deletedAt).coerceIn(1L, clock)) },
            ) + item.albumIds.distinct().map { SyncOp.albumAdd(item.id, it, clock) }
        }
        val waiting = s.pending?.ops.orEmpty()
        val meta = SyncMerge.applyChange(SyncShared(put.items, put.albums, put.areaSettings, s.meta), SyncChange(ops), nowMs, guard = false).shared.meta
        return put.copy(sync = s.copy(clock = clock, meta = meta, pending = SyncChange(order(s)?.add(waiting, ops) ?: (waiting + ops))))
    }

    /**
     * §26.10: tells which copy [m]'s index names for the items [ids], where it has kept that to itself so far. Whole entries, for only
     * those carry the name, each just above the clock that the name has: it wins over the name it takes the place of, and over nothing that another
     * phone did since and this one has not heard of, a purge above all. Not one whose name a waiting change says already. [m] itself when there is nothing to tell.
     */
    internal fun tellCopies(m: ManifestV2, ids: Set<ObjectId>, nowMs: Long, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val s = m.sync ?: return m
        val waiting = s.pending?.ops.orEmpty()
        val puts = waiting.filter { it.kind == SyncOp.PUT_ITEM }.groupBy { it.targetItem }
        val ops = m.items.filter { it.id in ids && it.pendingFold == null }.mapNotNull { item ->
            val meta = s.meta.item(item.id)
            val at = nameClock(meta)
            if (puts[item.id].orEmpty().any { it.clock == at && it.meta?.driveCopy == meta?.driveCopy }) return@mapNotNull null
            SyncOp.putItem(item, SyncMerge.clockOfEntries(listOf(item), at + 1), meta)
        }
        if (ops.isEmpty()) return m
        val clock = maxOf(s.clock, ops.maxOf { it.clock })
        val meta = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(ops), nowMs, guard = false).shared.meta
        return m.copy(sync = s.copy(clock = clock, meta = meta, pending = SyncChange(order(s)?.add(waiting, ops) ?: (waiting + ops))))
    }

    /**
     * Step 2, part B: the items [ids] of [m] are known on the set, but a file of theirs is there no more. A change that says nothing new,
     * the name of the preview at the clock it has, goes with the file: the job sends no file without a record. Not [putAgain], whose fresh
     * clock would win over what another phone did meanwhile, a delete too. [m] itself when there is nothing to add.
     */
    internal fun sayAgain(m: ManifestV2, ids: Set<ObjectId>, nowMs: Long, order: (SyncState) -> PendingChanges?): ManifestV2 {
        val s = m.sync ?: return m
        val items = m.items.filter { it.id in ids && it.pendingFold == null }
        if (items.isEmpty()) return m
        val ops = items.map { item ->
            val meta = s.meta.item(item.id)
            val clock = meta?.clocks?.firstOrNull { it.field == ItemFields.THUMB_ID }?.clock ?: meta?.clockOf(ItemFields.ID) ?: 0L
            SyncOp.setFields(item, listOf(ItemFields.THUMB_ID), maxOf(1L, clock)) // an item from before sync has none
        }
        val waiting = s.pending?.ops.orEmpty()
        val meta = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(ops), nowMs, guard = false).shared.meta
        return m.copy(sync = s.copy(meta = meta, pending = SyncChange(order(s)?.add(waiting, ops) ?: (waiting + ops))))
    }

    /**
     * §26.8, P34.7: the owner kept the items another phone's deletes would
     * have removed (held by the mass-delete guard). This phone's own ops, at
     * a fresh clock, put them back for every phone. Nothing held: [m] as it is.
     */
    fun keepHeld(m: ManifestV2, nowMs: Long): ManifestV2 {
        val s = m.sync ?: return m
        val held = s.heldDeletes ?: return m
        val clock = Hlc.next(s.clock, nowMs)
        val here = SyncShared(m.items, m.albums, m.areaSettings, s.meta)
        val ops = SyncMerge.keepOps(held, here, clock)
        // Here too, clocks included: a later delete of the same item, small enough to be let through, may stand in this index,
        // and the item would stay in Recently deleted on this phone alone, to be deleted from all of them after 30 days.
        // And with the purges, so that this index has their marks as every other phone's has: what was kept over one may be on the set already, in a form that only a
        // sync can tell (§26.10).
        val r = SyncMerge.applyChange(here, SyncChange(held.ops.filter { it.kind == SyncOp.PURGE } + ops), nowMs, guard = false).shared
        return m.copy(
            items = r.items,
            albums = r.albums,
            sync = s.copy(
                clock = clock,
                meta = r.meta,
                heldDeletes = null,
                pending = if (ops.isEmpty()) s.pending else SyncChange(s.pending?.ops.orEmpty() + ops),
            ),
        )
    }

    /**
     * §26.8: what [applyHeld] would do to the items of [m]: those it would take away or put into Recently deleted. By the same merge, so the owner is told what happens.
     */
    internal fun heldEffect(m: ManifestV2, nowMs: Long): HeldDeletes {
        val s = m.sync ?: return HeldDeletes.NONE
        val held = s.heldDeletes?.ops.orEmpty().takeIf { it.isNotEmpty() } ?: return HeldDeletes.NONE
        val asked = held.mapNotNullTo(HashSet()) { it.targetItem }
        val here = m.items.filter { it.id in asked && !it.isHistoryItem }
        if (here.isEmpty()) return HeldDeletes.NONE
        // Not fewer because this phone's time was set back: what is not told now would be deleted later.
        val at = maxOf(nowMs, held.maxOf { Hlc.msOf(it.clock) })
        val base = SyncShared(here, m.albums, m.areaSettings, s.meta.copy(items = s.meta.items.filter { it.id in asked }))
        val after = SyncMerge.applyChange(base, SyncChange(held), at, guard = false).shared.items.associateBy { it.id }
        val (gone, left) = here.partition { it.id !in after }
        val (binned, live) = gone.partition { it.deletedAt != 0L }
        return HeldDeletes(
            toRecentlyDeleted = left.filter { it.deletedAt == 0L && after.getValue(it.id).deletedAt != 0L }.mapTo(HashSet()) { it.id },
            forGood = live.mapTo(HashSet()) { it.id },
            outOfRecentlyDeleted = binned.mapTo(HashSet()) { it.id },
        )
    }

    /**
     * §26.8, P34.7: the owner let the held deletes go through. They are the
     * other phone's ops, applied here as they are. An item changed here since stays: that change
     * wins (§26.8), and the other phones, which let the item go, get it back whole, as when a sync finds one.
     *
     * The held ops are always sent on, as they are and at their own clocks, which changes nothing where they are known. This may
     * be the only phone that can tell them: they came on another account, or from a phone that was removed since (§26.7), past what counts of it.
     * It may be the only one to remove their files too (§26.9), so it does, once every phone has read them in its own record.
     * Returns the new manifest; the caller destroys the files of items that
     * are gone from it.
     */
    fun applyHeld(m: ManifestV2, nowMs: Long): ManifestV2 {
        val s = m.sync ?: return m
        val held = s.heldDeletes ?: return m
        val base = SyncShared(m.items, m.albums, m.areaSettings, s.meta)
        val r = SyncMerge.applyChange(base, held, nowMs, guard = false)
        val ops = SyncMerge.reviveOps(r.revived, r.shared)
        val clock = maxOf(s.clock, r.highestClock, ops.maxOfOrNull { it.clock } ?: 0L)
        val shared = if (ops.isEmpty()) r.shared else SyncMerge.applyChange(r.shared, SyncChange(ops), nowMs, guard = false).shared
        // Each once: a set read from its start again (§26.6) can have added the same delete a second time.
        val told = held.ops.distinct() + ops
        val live = shared.items.mapTo(HashSet()) { it.id }
        val gone = held.ops.filter { it.kind == SyncOp.PURGE && it.itemId !in live }.distinctBy { it.itemId }
        return m.copy(
            items = shared.items,
            albums = shared.albums,
            areaSettings = shared.settings,
            sync = s.copy(
                heldDeletes = null, meta = shared.meta, clock = clock,
                pending = SyncChange(s.pending?.ops.orEmpty() + told).takeIf { it.ops.isNotEmpty() },
                removals = s.removals + SetSync.removalsFor(gone, base),
            ),
        )
    }
}

/** P34.6: the wall clock for a commit's sync clock, in ms since 1970. */
@OptIn(kotlin.time.ExperimentalTime::class)
fun wallClockMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
