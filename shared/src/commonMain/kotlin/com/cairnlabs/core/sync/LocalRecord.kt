package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp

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

    fun apply(old: ManifestV2, next: ManifestV2, nowMs: Long): ManifestV2 {
        val s = next.sync ?: return next
        if (old.sync == null) return next
        val clock = Hlc.next(s.clock, nowMs)
        val base = SyncShared(old.items, old.albums, old.areaSettings, s.meta)
        val rec = SyncMerge.record(base, next.items, next.albums, next.areaSettings, clock, nowMs)
        if (rec.ops.isEmpty()) return next.copy(sync = s.copy(clock = clock))
        // §26.7: revoked, so nothing to send; the clocks still count if this phone joins a set again.
        if (s.takenOver) return next.copy(items = rec.shared.items, sync = s.copy(clock = clock, meta = rec.shared.meta))
        return next.copy(
            items = rec.shared.items,
            sync = s.copy(
                clock = clock,
                meta = rec.shared.meta,
                pending = SyncChange(s.pending?.ops.orEmpty() + rec.ops),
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
     * Each item is written whole, so other phones see the new piece name.
     */
    fun setCopies(m: ManifestV2, copies: Map<ObjectId, ItemMeta>, nowMs: Long): ManifestV2 {
        val s = m.sync ?: return m
        if (copies.isEmpty()) return m
        val clock = Hlc.next(s.clock, nowMs)
        val base = SyncShared(m.items, m.albums, m.areaSettings, s.meta)
        val rec = SyncMerge.record(base, m.items, m.albums, m.areaSettings, clock, nowMs, extra = { copies[it] })
        if (rec.ops.isEmpty()) return m
        return m.copy(
            items = rec.shared.items,
            sync = s.copy(clock = clock, meta = rec.shared.meta, pending = SyncChange(s.pending?.ops.orEmpty() + rec.ops)),
        )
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
        val ops = SyncMerge.keepOps(held, SyncShared(m.items, m.albums, m.areaSettings, s.meta), clock)
        return m.copy(
            sync = s.copy(
                clock = clock,
                heldDeletes = null,
                pending = if (ops.isEmpty()) s.pending else SyncChange(s.pending?.ops.orEmpty() + ops),
            ),
        )
    }

    /**
     * §26.8, P34.7: the owner let the held deletes go through. They are the
     * other phone's ops, applied here as they are; nothing new is recorded.
     * Returns the new manifest; the caller destroys the files of items that
     * are gone from it.
     */
    fun applyHeld(m: ManifestV2, nowMs: Long): ManifestV2 {
        val s = m.sync ?: return m
        val held = s.heldDeletes ?: return m
        val r = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), held, nowMs, guard = false)
        return m.copy(
            items = r.shared.items,
            albums = r.shared.albums,
            areaSettings = r.shared.settings,
            sync = s.copy(heldDeletes = null, meta = r.shared.meta, clock = Hlc.next(maxOf(s.clock, r.highestClock), nowMs)),
        )
    }
}

/** P34.6: the wall clock for a commit's sync clock, in ms since 1970. */
@OptIn(kotlin.time.ExperimentalTime::class)
fun wallClockMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
