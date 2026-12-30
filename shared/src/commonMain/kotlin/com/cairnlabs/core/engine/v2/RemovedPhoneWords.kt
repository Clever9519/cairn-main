package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.sync.AskedMeanwhile
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import com.cairnlabs.core.sync.WordsPush

/**
 * Of [removedHere], the phones that were removed from this very set ([SetSync.removedHere], §26.7), itself never, those whose `words` record is in [listing]. One that
 * was removed on another account alone still backs up here, and the owner is asked about it: nothing of it is cleared.
 */
internal fun UnlockedVaultV2.removedPhonesWithWords(removedHere: Set<ObjectId>, listing: Map<String, Long>): Set<ObjectId> {
    val sync = activeSync ?: return emptySet()
    return removedHere.filterTo(HashSet()) { it != sync.deviceId && SyncNames.words(it) in listing }
}

/**
 * §27.7, at the end of a sync (review F4, 2026-12-25): clears what the [removed] phones left on the set for Smart features,
 * their shard pieces and their `words` record, which nobody else would. Nothing any phone may still need goes: the photo
 * may be in the backup only, and its results with it.
 *
 * A shard piece goes only when all of this is known:
 * - this phone read the whole shard, and every photo or recording in it is either deleted for good (its mark is still in
 *   the index, 180 days), or has an entry of the same kind and model here, in a shard that this phone's own record on the
 *   set names and whose piece is there;
 * - no phone still in the set names it, and it is no item's file, thumbnail or Drive copy. A record of such a phone that
 *   does not open could name anything, so then nothing is cleared at all.
 *
 * In every other case the piece stays, and the record with it, so that it keeps its name: the feature is off here, this
 * phone has results of another model only, the shard is bad, a photo in it is not known here, or one has no result here.
 * That can be for good, for instance after this phone moved to a newer model.
 *
 * The record goes last, once none of its pieces is left, and only when the names of people and the categories in it are
 * not lost: a person's name or face is in this phone's own record too, and the owner chose categories here as well. When
 * it names a piece that was already missing, the phone may be sending that one right now (it does not know yet that it was
 * removed), so the record then waits for a later sync of this unlock that finds it unchanged.
 *
 * A shard is fetched at most once while the vault is open: what it speaks of is remembered, ids only, in memory. So one
 * that has to stay is fetched once more after each unlock. Two phones clearing at once each stand on their own record,
 * and a piece already gone is no failure. Never fails the sync; what a stop leaves, the next sync clears.
 *
 * Nothing is asked of Drive with every feature off here, or before the app's models are known; or while what stays has
 * nothing new to decide on ([ClearedOn]): the removed phones, the records on the set ([records], as this sync read them),
 * and this phone's own results, names, switches and deletes are as they were when a clean-up last ended with nothing to do.
 * That only ever puts a clean-up off. What is deleted is decided on a listing and records read afresh here.
 */
internal fun UnlockedVaultV2.clearWordsOfRemoved(store: SyncStore, removed: Set<ObjectId>, records: Map<ObjectId, Long>?) {
    if (removed.isEmpty() || smartShards.current == null || SmartShard.CARRIED.none { readsKind(it) }) return
    try {
        val memory = smartShards.onSet
        val basis = records?.let {
            val index = manifest
            ClearedOn(removed, it, SetSync.wordsOf(index), index.sync?.meta?.purged.orEmpty().mapTo(HashSet()) { p -> p.id })
        }
        if (basis != null && memory.cleared == basis) return
        memory.cleared = null
        val sync = activeSync ?: return
        val me = sync.deviceId
        val listing = store.list()
        fun record(d: ObjectId): Pair<Long, SmartState>? {
            if (SyncNames.words(d) !in listing) return null
            val bytes = store.read(SyncNames.words(d))
            return runCatching { DeviceRecordV1.openWords(bytes, keys.syncKey, vaultId, area, d) }.getOrNull()
        }
        val own = record(me)?.second
        val spoken = WordsPush.idsInUse(manifest).toHashSet()
        own?.shards?.mapTo(spoken) { it.id }
        for (d in listing.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Words)?.device }) {
            if (d == me || d in removed) continue
            val other = record(d)
            if (other == null) {
                memory.cleared = basis
                return
            }
            spoken += other.second.shards.map { it.id }
        }
        // This phone's results as the set has them: named by its record, the piece whole.
        val proven = own?.shards.orEmpty().filter { listing[SyncNames.blob(it.id)] == it.containerSize }

        // A delete, or something that the next sync looks at again; or the set does not have this phone's results yet.
        var goesOn = own?.shards != basis?.own?.shards || proven.size != own?.shards.orEmpty().size
        for (d in removed) {
            val (n, left) = record(d) ?: continue
            var stays = false
            var missing = false
            for (shard in left.shards) {
                val name = SyncNames.blob(shard.id)
                if (name !in listing) {
                    missing = true
                } else if (shard.id !in spoken && isHeldHere(store, listing, shard, proven)) {
                    store.delete(name)
                    goesOn = true
                } else {
                    stays = true
                }
            }
            if (stays || !left.people.all { isKnown(it, own) } || (left.categoriesChosen && own?.categoriesChosen != true)) continue
            goesOn = true
            if (missing && smartShards.endedRecords.put(d, n) != n) continue
            store.delete(SyncNames.words(d))
        }
        if (!goesOn) memory.cleared = basis
    } catch (e: AskedMeanwhile) {
        // §26.7: a phone removed on another account came to this set: the owner is asked, and nothing more goes from it.
        throw e
    } catch (_: Exception) {
        // A lock, or no network: the next sync goes on.
    }
}

/** Whether every item [shard] speaks of is deleted for good, or has its entry in one of [proven], this phone's own. */
private fun UnlockedVaultV2.isHeldHere(store: SyncStore, listing: Map<String, Long>, shard: SmartShard, proven: List<SmartShard>): Boolean {
    val mine = proven.filter { it.kind == shard.kind && it.modelId == shard.modelId }.mapTo(HashSet()) { it.id }
    // Off here, or read with another model: no need to fetch it to know that it stays.
    if (shard.kind !in SmartShard.CARRIED || !readsKind(shard.kind) || mine.isEmpty()) return false
    val fetched = smartShards.fetchedIds
    if (shard.id !in fetched) withShardFrom(store, listing, shard) { body -> fetched[shard.id] = body?.entries?.map { it.itemId }?.toSet() }
    val ids = fetched[shard.id] ?: return false
    return change {
        val here = manifest.items.mapTo(HashSet()) { it.id }
        val purged = manifest.sync?.meta?.purged.orEmpty().mapTo(HashSet()) { it.id }
        val have = HashSet<ObjectId>()
        for (s in manifest.smart?.shards.orEmpty()) if (s.id in mine) have += smartShards.ids(s).orEmpty()
        ids.all { it in have || (it !in here && it in purged) }
    }
}

/**
 * Whether nothing is lost with the record that names [person]: this phone's own record, [own], has that name or one of its
 * faces, or all its photos are deleted for good. One hidden without a name is taken by no phone at a sync (§27.9).
 */
private fun UnlockedVaultV2.isKnown(person: SmartPerson, own: SmartState?): Boolean {
    if (person.name.isBlank()) return true
    val name = person.name.trim().lowercase()
    if (own?.people.orEmpty().any { p -> p.name.trim().lowercase() == name || p.anchors.any { it in person.anchors } }) return true
    val index = manifest
    val purged = index.sync?.meta?.purged.orEmpty().mapTo(HashSet()) { it.id }
    return (person.anchors.map { it.itemId } + person.also).all { id -> id in purged && index.items.none { it.id == id } }
}
