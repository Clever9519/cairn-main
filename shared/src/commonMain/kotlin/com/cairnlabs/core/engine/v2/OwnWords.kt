package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.smart.text.PdfLines
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import com.cairnlabs.core.sync.WordsPush

/**
 * §27.7: what this unlock remembers about the results on the set, so that no sync asks Drive for something twice. Ids
 * only, in memory, never written. Inside the change lock, except [cleared], which is the sync's thread's own.
 */
internal class SetWordsMemory(index: ManifestV2) {

    /** The shards this phone's record may name: those of the index at the unlock, then at each push. */
    private var sent: Set<ObjectId> = idsOf(index)

    /** What a shard of [sent] had entries for when it left the index, or a fetched one has. Since the last push; before it. */
    private var gone = HashMap<ObjectId, Set<ObjectId>>()
    private var goneBefore = HashMap<ObjectId, Set<ObjectId>>()

    private val badOnce = HashSet<ObjectId>()

    /** What the last clean-up of removed phones that had nothing to do stood on ([clearWordsOfRemoved]). */
    var cleared: ClearedOn? = null

    /** A push of [index] begins. Two pushes' worth is kept: a shard may be replaced while its piece goes up. */
    fun sending(index: ManifestV2) {
        sent = idsOf(index)
        goneBefore = gone
        gone = HashMap()
    }

    /** [shard] left the index; [ids] is what it held, null when it was not read here. */
    fun left(shard: ObjectId, ids: Set<ObjectId>?) {
        if (ids != null && shard in sent) gone[shard] = ids
    }

    fun fetched(shard: ObjectId, ids: Set<ObjectId>) {
        gone[shard] = ids
    }

    /** A fetched piece did not open. It is tried once more; after that it holds nothing for anyone. */
    fun bad(shard: ObjectId) {
        if (!badOnce.add(shard)) gone[shard] = emptySet()
    }

    /** What [shard], no longer in the index, held; null when that is not known. */
    fun held(shard: ObjectId): Set<ObjectId>? = gone[shard] ?: goneBefore[shard]

    private fun idsOf(index: ManifestV2) = index.smart?.shards.orEmpty().mapTo(HashSet()) { it.id }
}

/** See [SetWordsMemory.cleared]. [records]: every other phone's `words` record on the set, by its `n`. */
internal data class ClearedOn(val removed: Set<ObjectId>, val records: Map<ObjectId, Long>, val own: SmartState, val purged: Set<ObjectId>)

/** What [kind] reads: recordings for transcripts (§27.2.4), photos and PDFs for text, photos for the rest. */
internal fun ItemV2.isReadFor(kind: Long): Boolean = when (kind) {
    SmartShard.KIND_TRANSCRIPTS -> mediaType == ItemV2.MEDIA_AUDIO
    SmartShard.KIND_TEXT -> mediaType == ItemV2.MEDIA_PHOTO || PdfLines.isPdf(this)
    else -> mediaType == ItemV2.MEDIA_PHOTO
}

/**
 * Of [items], those for which a shard of [kind] and [model] on the set would bring something: that model has no result for
 * the item here. For another model than this app's also: this app's has none, and the file is not on this phone, so nothing
 * here could read it (§27.3).
 */
internal fun UnlockedVaultV2.lacking(kind: Long, model: String, items: List<ItemV2>): Set<ObjectId> {
    val left = items.filter { it.isReadFor(kind) }.mapTo(HashSet()) { it.id }
    left -= smartIndexed(kind, model)
    val current = smartShards.current?.get(kind)
    if (current != null && current != model) {
        left -= smartIndexed(kind, current)
        left.removeAll { hasContainer(it) }
    }
    return left
}

/**
 * §27.7 (2026-12-25): whether [shard], which this phone's own record on the set names, may hold a result this phone does
 * not have any more: its local shard was damaged or missing and left the index. Such a piece is fetched back
 * ([takeOwnWordsBack]), and until then no push deletes it ([WordsPush]). Asked of this phone alone, so it is known without
 * the network, and also when the sync could not read the set.
 *
 * An item in Recently deleted counts, unlike for another phone's results: this may be the only copy. A shard replaced by a
 * fuller one holds nothing that is missing. A feature turned off needs nothing.
 */
internal fun UnlockedVaultV2.stillNeeds(shard: SmartShard): Boolean = change {
    if (shard.kind !in SmartShard.CARRIED || !readsKind(shard.kind)) return@change false
    val held = smartShards.onSet.held(shard.id)
    if (held != null && held.isEmpty()) return@change false
    lacking(shard.kind, shard.modelId, manifest.items).any { held == null || it in held }
}

/**
 * §27.7 (2026-12-25): the shards this phone's own record names, that the index does not list and [stillNeeds] asks for:
 * fetched, and added as any other phone's. The record is read only while something is unread here.
 */
internal fun UnlockedVaultV2.takeOwnWordsBack(store: SyncStore, me: ObjectId, listing: Map<String, Long>, wanted: Set<Long>) {
    if (SyncNames.words(me) !in listing) return
    val ours = smartShards.current.orEmpty()
    if (wanted.all { kind -> ours[kind]?.let { lacking(kind, it, manifest.items).isEmpty() } == true }) return
    val bytes = store.read(SyncNames.words(me))
    val own = runCatching { DeviceRecordV1.openWords(bytes, keys.syncKey, vaultId, area, me).second }.getOrNull() ?: return
    val index = manifest
    val listed = index.smart?.shards.orEmpty().mapTo(HashSet()) { it.id }
    val inUse = WordsPush.idsInUse(index)
    for (shard in own.shards) {
        if (shard.id in listed || shard.id in inUse || !stillNeeds(shard)) continue
        try {
            withShardFrom(store, listing, shard) { body ->
                if (body == null) {
                    change { smartShards.onSet.bad(shard.id) }
                } else {
                    val left = lacking(body.kind, body.modelId, manifest.items)
                    addSmartEntries(body.kind, body.modelId, body.entries.filter { it.itemId in left })
                    // Only now: what could not be added is still needed.
                    change { smartShards.onSet.fetched(shard.id, body.entries.mapTo(HashSet()) { it.itemId }) }
                }
            }
        } catch (e: Exception) {
            // The piece stays on the set and is tried again at the next sync.
            if (e is VaultLockedException) throw e
        }
    }
}
