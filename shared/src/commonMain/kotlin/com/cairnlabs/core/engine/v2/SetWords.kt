package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardBody
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.format.v2.carriesSmart
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/**
 * §27.7, after a join (§26.12): the words another phone of the set read from photos, so this one does not read them
 * again. Every device's `words` record is read; the one naming the most read photos is taken (one device's, so no photo
 * is in two shards). Each of its text shards is fetched into `files/` under its own name (a joined vault keeps the set's
 * `vault_id`, area and keys, so it opens as it is), its entries added as this vault's own (§27.3), and the fetched file
 * destroyed. Anything missing or bad is left out: those photos are read again. Never fails the join, also when the
 * vault locks meanwhile (the words are then simply not all taken).
 */
internal fun UnlockedVaultV2.takeWordsFrom(store: SyncStore) {
    try {
        val listing = store.list()
        val best = listing.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Words)?.device }.mapNotNull { d ->
            runCatching { DeviceRecordV1.openWords(store.read(SyncNames.words(d)), keys.syncKey, vaultId, area, d).second }.getOrNull()
        }.filter { it.carriesSmart }.maxByOrNull { s ->
            // A record may name a piece that is not there (WordsPush): only what can be fetched counts.
            s.shards.filter { it.kind in SmartShard.CARRIED && SyncNames.blob(it.id) in listing }.sumOf { it.itemCount }
        } ?: return
        takeTextFrom(best) { add ->
            for (shard in best.shards.filter { it.kind in SmartShard.CARRIED }) {
                try {
                    withShardFrom(store, listing, shard) { body -> body?.let(add) }
                } catch (e: Exception) {
                    // This shard is left out and its photos are read again; the others still come.
                    if (e is VaultLockedException) throw e
                }
            }
        }
    } catch (_: Exception) {
        // Left out; the photos are read again.
    }
}

/**
 * Fetches [shard]'s piece into `files/` under its own name, gives [read] what it holds (null when it is bad), and
 * destroys the file. [read] is not called when the piece is not on the set, is too big, or this vault has a file of that
 * name. The body is closed after [read].
 */
internal fun UnlockedVaultV2.withShardFrom(store: SyncStore, listing: Map<String, Long>, shard: SmartShard, read: (SmartShardBody?) -> Unit) {
    val fs = fsForSync
    val name = SyncNames.blob(shard.id)
    val size = listing[name] ?: return
    val path = paths.blob(shard.id)
    // Never over a file of this vault's own.
    if (size > ContainerV2.containerSize(ItemKind.BLOB, SmartShardCodec.MAX_BYTES.toLong()) || fs.exists(path)) return
    try {
        VaultPieces(fs, paths).receive(name, size) { from, to -> store.readRange(name, from, to) }
        val body = readSmartShard(fs, paths, keys, ContainerContext.Vault(vaultId, area), shard)
        if (body == null) read(null) else body.use(read)
    } finally {
        runCatching { if (fs.exists(path)) destroy(path) }
    }
}

/** Whether this area has the feature that fills [kind] on (§27.1). */
internal fun UnlockedVaultV2.readsKind(kind: Long): Boolean = when (kind) {
    SmartShard.KIND_TEXT -> textReadingOn
    SmartShard.KIND_COLOURS -> coloursOn
    SmartShard.KIND_IMAGE_VECTORS -> photoSearchOn
    SmartShard.KIND_TRANSCRIPTS -> speechOn
    SmartShard.KIND_FACES -> facesOn
    else -> false
}

/**
 * §27.7, at every sync (Owner 2026-12-24: a second or third phone gets what another phone read, so no photo is read
 * twice): for each kind that is on here and still has photos this phone has not read, the shards other phones' `words`
 * records name and this vault has not taken yet are fetched, their entries for photos this phone has and has not read
 * added as its own (§27.3, which skips what it already holds), and each fetched file destroyed. No switch is turned on:
 * that stays the owner's choice on each phone. Outside the change lock, like the rest of a sync's network reads. Never
 * fails the sync; a lock ends it at the next read or commit.
 *
 * Not "still to read" (review F5, 2026-12-25): a photo that is not shown at [now] (in Recently deleted, past its timer).
 * One whose file is not on this phone counts: its results can only come from another phone. For the same reason results of
 * another model than this app's are taken for such a photo, as long as this app's model has none for it (§27.3); for any
 * other they would be dropped at once, so they are not fetched. So until the app has said which models it reads with
 * ([knowSmartModels]), nothing is taken, no name either: the next sync does it.
 *
 * First this phone's own results come back from its own record, where a damaged or missing file lost them here
 * ([takeOwnWordsBack]).
 *
 * [notFrom]: phones the owner is still asked about (§26.7). Nothing of theirs comes in before the answer.
 *
 * Returns the `n` of each other phone's record as read (-1 for one that was not), or null when none was looked at.
 */
internal fun UnlockedVaultV2.takeOthersWords(store: SyncStore, me: ObjectId, now: Long, notFrom: Set<ObjectId> = emptySet()): Map<ObjectId, Long>? {
    var seen: Map<ObjectId, Long>? = null
    try {
        val wanted = SmartShard.CARRIED.filterTo(HashSet()) { readsKind(it) }
        val ours = smartShards.current
        if (wanted.isEmpty() || ours == null) return null
        val removed = activeSync?.revoked.orEmpty().mapTo(HashSet()) { it.deviceId }
        if (removed.isEmpty() && manifest.items.none { item -> wanted.any(item::isReadFor) }) return null
        // Listed only on a phone with a feature on, so a sync with everything off asks Drive for nothing more.
        val listing = store.list()
        takeOwnWordsBack(store, me, listing, wanted)
        val found = listing.keys.mapNotNull { (SyncNames.parse(it) as? SyncNames.Words)?.device }.filter { it != me && it !in notFrom }.associateWith { d ->
            runCatching { DeviceRecordV1.openWords(store.read(SyncNames.words(d)), keys.syncKey, vaultId, area, d) }.getOrNull()
        }
        seen = found.mapValues { it.value?.first ?: -1L }
        val records = found.mapNotNull { (d, r) -> r?.let { d to it.second } }
        // §27.9: the people other phones named, that this one does not know yet (faces on here only).
        if (facesOn) runCatching { addOthersPeople(records.flatMap { it.second.people }) }.onFailure { if (it is VaultLockedException) throw it }
        val ofRemoved = records.filter { it.first in removed }.flatMapTo(HashSet()) { (_, s) -> s.shards.map { it.id } }
        val shards = records.flatMap { it.second.shards }.filter { it.kind in wanted && it.id !in othersShardsTaken }
        if (shards.isEmpty()) return seen
        // Only a kind and model with photos still to read here.
        val items = manifest.items.filter { it.isShown(now) }
        val toRead = shards.map { it.kind to it.modelId }.distinct().associateWith { (kind, model) -> lacking(kind, model, items) }
        for (shard in shards) {
            val left = toRead.getValue(shard.kind to shard.modelId)
            if (left.isEmpty()) {
                othersShardsTaken += shard.id
                continue
            }
            val current = ours[shard.kind]
            try {
                withShardFrom(store, listing, shard) { body ->
                    // For the clean-up after the push, so it does not fetch this one again.
                    if (shard.id in ofRemoved) smartShards.fetchedIds[shard.id] = body?.entries?.map { it.itemId }?.toSet()
                    if (body != null) {
                        val entries = if (current == null || current == body.modelId) body.entries else body.entries.filter { it.itemId in left }
                        addSmartEntries(body.kind, body.modelId, entries)
                    }
                    othersShardsTaken += shard.id
                }
            } catch (e: Exception) {
                // This shard is tried again at the next sync.
                if (e is VaultLockedException) throw e
            }
        }
    } catch (_: Exception) {
        // Left out; those photos are read here, or taken at the next sync.
    }
    return seen
}
