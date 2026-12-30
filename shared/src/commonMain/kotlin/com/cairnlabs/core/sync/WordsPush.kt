package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState

/**
 * §27.7: this phone's results on the set: its shard pieces, and the `words` record that names them.
 *
 * **Every shard piece on the set is named by a record at every moment** (review F4, 2026-12-25), so a stop anywhere leaves
 * nothing that nobody would clear, and the next [push] ends what this one began. The order:
 *
 * 1. if something has to go up: the record, as it was, with the shards about to go up added. Its switches, people and
 *    categories are still the old ones;
 * 2. the pieces the set lacks;
 * 3. the pieces the record names and this phone no longer keeps are deleted;
 * 4. the record as it should be.
 *
 * So a record may name a piece that is not there (not yet, or no more), and every reader skips such a one. Only pieces
 * this phone's own record names are ever deleted, and none that is an item's file, thumbnail or Drive copy, or that
 * [needed] says may hold a result this phone lost: that one stays, with its name, until a sync has fetched it back.
 *
 * One of these lives as long as its [SetSync], and only for that one's set.
 */
internal class WordsPush(
    private val store: SyncStore,
    private val keys: SyncKeys,
    private val local: LocalPieces,
    private val random: (Int) -> ByteArray,
    /** Asked just before the deletes, of a shard that the index does not list. */
    private val needed: (SmartShard) -> Boolean,
) {
    /** The record on the set: its `n`, and what it names; null names for one that does not open. */
    private class Record(val n: Long, val state: SmartState?)

    /** The record as last read or written here. Null while that is not known, as after a write that failed. */
    private var own: Record? = null

    /** Brings the set in step with [manifest]'s shards. Returns how many pieces went up and how many were deleted. */
    fun push(manifest: ManifestV2, me: ObjectId, listing: MutableMap<String, Long>): Pair<Int, Int> {
        val before = if (SyncNames.words(me) in listing) own ?: read(me) else null
        own = before
        val all = SetSync.wordsOf(manifest)
        // A missing file, or one that is not what the index says, is named by no record.
        val wanted = all.shards.filter { s ->
            val name = SyncNames.blob(s.id)
            name in listing || local.open(name)?.use { it.size == s.containerSize } == true
        }
        if (before == null && all.copy(shards = wanted).isEmpty) return 0 to 0

        // A record that does not open is written afresh; the pieces it named are not known, so they stay.
        var named = before?.state
        var uploaded = 0
        val toUpload = wanted.filter { SyncNames.blob(it.id) !in listing }
        if (toUpload.isNotEmpty()) {
            val known = named?.shards.orEmpty().mapTo(HashSet()) { it.id }
            val first = named?.let { it.copy(shards = it.shards + wanted.filter { s -> s.id !in known }) } ?: all.copy(shards = wanted)
            if (first != named) write(first, me, listing)
            named = first
            for (shard in toUpload) {
                val name = SyncNames.blob(shard.id)
                // Reading goes on during a sync, so a shard may have been replaced since: the next sync sends the new one.
                val source = local.open(name) ?: continue
                source.use {
                    if (it.size == shard.containerSize) {
                        store.upload(name, it)
                        listing[name] = it.size
                        uploaded++
                    }
                }
            }
        }

        val (there, missing) = all.shards.partition { SyncNames.blob(it.id) in listing }
        // One of this kind and model could not go up: what the set has of them stays until the next sync, so that another
        // phone never finds fewer results there than before.
        val short = missing.mapTo(HashSet()) { it.kind to it.modelId }
        val ids = there.mapTo(HashSet()) { it.id }
        val inUse by lazy { idsInUse(manifest) }
        val stay = named?.shards.orEmpty().filter {
            it.id !in ids && SyncNames.blob(it.id) in listing && ((it.kind to it.modelId) in short || (it.id !in inUse && needed(it)))
        }
        val final = all.copy(shards = there + stay)

        var deleted = 0
        val keep = final.shards.mapTo(HashSet()) { it.id }
        for (old in named?.shards.orEmpty()) {
            val name = SyncNames.blob(old.id)
            if (old.id in keep || name !in listing || old.id in inUse) continue
            store.delete(name)
            listing.remove(name)
            deleted++
        }
        if (final != named) write(final, me, listing)
        return uploaded to deleted
    }

    private fun read(me: ObjectId): Record {
        // A network failure ends the sync, as everywhere: only a record that does not open is taken as damaged.
        val bytes = store.read(SyncNames.words(me))
        return runCatching { DeviceRecordV1.openWords(bytes, keys.syncKey, keys.vaultId, keys.area, me) }.getOrNull()
            ?.let { (n, state) -> Record(n, state) } ?: Record(0, null)
    }

    private fun write(state: SmartState, me: ObjectId, listing: MutableMap<String, Long>) {
        val n = (own?.n ?: 0L) + 1
        // Should the write fail, it may still have landed: the next push reads what is there.
        own = null
        store.write(SyncNames.words(me), DeviceRecordV1.sealWords(state, keys.syncKey, keys.vaultId, keys.area, me, n, random))
        listing[SyncNames.words(me)] = 0
        own = Record(n, state)
    }

    companion object {
        /** Every id [manifest] uses for an item's file, its thumbnail or a Drive copy (§26.10): never a shard to delete. */
        fun idsInUse(manifest: ManifestV2): Set<ObjectId> {
            val out = HashSet<ObjectId>(manifest.items.size * 2)
            for (item in manifest.items) {
                out += item.id
                out += item.thumbId
            }
            manifest.sync?.meta?.items?.forEach { m -> m.driveCopy?.let { out += it.id } }
            return out
        }
    }
}
