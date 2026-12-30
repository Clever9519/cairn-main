package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.textReadingOn
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardBody
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.textForBackup
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.VaultFileSystem

/**
 * A shard's body (§27.2), or null for a bad one: missing, too big (told from its size, before a chunk is opened), not
 * this area's, or not what [shard] lists. The caller closes it.
 */
internal fun readSmartShard(fs: VaultFileSystem, paths: PathsV2, keys: AreaKeys, context: ContainerContext, shard: SmartShard): SmartShardBody? {
    val plain = readShardBytes(fs, paths, keys, context, shard.id) ?: return null
    return try {
        SmartShardCodec.decode(plain, shard)
    } finally {
        VaultCrypto.wipe(plain)
    }
}

/** §27.4, for a repair: true if the unnamed container [id] is a whole shard, so it is no item to take back in. */
internal fun isSmartShard(fs: VaultFileSystem, paths: PathsV2, keys: AreaKeys, context: ContainerContext, id: ObjectId): Boolean {
    val plain = readShardBytes(fs, paths, keys, context, id) ?: return false
    return try {
        SmartShardCodec.decode(plain)?.also { it.close() } != null
    } finally {
        VaultCrypto.wipe(plain)
    }
}

private fun readShardBytes(fs: VaultFileSystem, paths: PathsV2, keys: AreaKeys, context: ContainerContext, id: ObjectId): ByteArray? {
    val path = paths.blob(id)
    var out: ByteArray? = null
    var whole = false
    try {
        if (!fs.exists(path) || fs.size(path) > ContainerV2.containerSize(ItemKind.BLOB, SmartShardCodec.MAX_BYTES.toLong())) return null
        fs.openRead(path).use { source ->
            ContainerV2Reader.open(source, ItemKind.BLOB, context, id.toByteArray(), KeyRegionOpener.Wrapped(keys.fileKey)).use { r ->
                if (r.trueLength > SmartShardCodec.MAX_BYTES) return null
                val bytes = ByteArray(r.trueLength.toInt()).also { out = it }
                var at = 0
                r.readAll(ByteSink { b, offset, length -> b.copyInto(bytes, at, offset, offset + length); at += length })
                whole = at == bytes.size
            }
        }
        return out.takeIf { whole }
    } catch (e: Exception) {
        whole = false
        // A lock in the middle is a lock, not a bad shard.
        if (keys.isClosed) throw VaultLockedException()
        return null
    } finally {
        if (!whole) out?.let(VaultCrypto::wipe)
    }
}

/**
 * The shards' side of an index commit (§27.3), inside the change lock. [prepare] is asked about **every** commit by
 * [UnlockedVaultV2.commitIndex] itself, so no way of losing an item can forget its words.
 */
internal class SmartShards(private val vault: UnlockedVaultV2, private val fs: VaultFileSystem) {
    private val paths = vault.paths
    private val context get() = ContainerContext.Vault(vault.vaultId, vault.area)

    /** What each shard has entries for, once it was read. Ids only. */
    private val idsOf = HashMap<ObjectId, Set<ObjectId>>()

    /**
     * The model this app reads each kind with, once [knowSmartModels] said so; null until then. Memory only, as what is
     * below.
     */
    @kotlin.concurrent.Volatile
    var current: Map<Long, String>? = null

    /**
     * §27.7: what the shards of phones removed from the set speak of, once fetched, so that no sync of this unlock fetches
     * one again to find that it has to stay. Ids only; null for a bad one. The sync's thread only.
     */
    val fetchedIds = HashMap<ObjectId, Set<ObjectId>?>()

    /** §27.7: the `n` of a removed phone's `words` record that a sync of this unlock found with no piece left. */
    val endedRecords = HashMap<ObjectId, Long>()

    /** §27.7: what is known here of this phone's own shards on the set. */
    val onSet = SetWordsMemory(vault.manifest)

    /** What a commit does to the shards' files: [written] exist already, [replaced] go once it is made. */
    class Plan(val next: ManifestV2, val written: List<SmartShard>, val replaced: List<SmartShard>)

    fun prepare(old: ManifestV2, next: ManifestV2, smartOnly: Boolean): Plan {
        val before = old.smart?.shards.orEmpty()
        var shards = next.smart?.shards.orEmpty()
        var named = next.smart ?: SmartState()
        val written = ArrayList<SmartShard>()
        if ((!smartOnly && (shards.isNotEmpty() || named.namesItems)) || shards.any { it.containerSize == 0L }) {
            val kept = next.items.mapTo(HashSet(next.items.size * 2)) { it.id }
            val gone = if (smartOnly) HashSet() else old.items.mapNotNullTo(HashSet()) { item -> item.id.takeIf { it !in kept } }
            try {
                shards = clean(shards, gone, kept, written)
            } catch (e: Exception) {
                discard(written)
                throw e
            }
            if (gone.isNotEmpty()) {
                if (shards.any { it.containerSize == 0L }) retry = true
                // §27.8, §27.9: no category or person names an item that is gone; a person left with none goes too.
                named = named.namingOnly { it !in gone }
            }
        }
        val generation = if (smartOnly) old.contentGeneration else 0L
        val smart = named.copy(shards = shards, contentGeneration = generation).takeIf { !it.isEmpty }
        val listed = shards.mapTo(HashSet()) { it.id }
        return Plan(next.copy(smart = smart), written, before.filter { it.id !in listed })
    }

    /**
     * [shards] with nothing of [gone], the items a commit takes out, nor of any item that is not among [items], all the
     * index holds: such entries a full phone left behind ([without]). Only a shard with no recorded size can have those, so
     * only such a one is looked into.
     */
    fun clean(shards: List<SmartShard>, gone: Set<ObjectId>, items: Set<ObjectId>, written: MutableList<SmartShard>): List<SmartShard> =
        shards.mapNotNull { s ->
            val dead = if (s.containerSize == 0L) gone + ids(s).orEmpty().filter { it !in items } else gone
            if (dead.isEmpty()) s else without(s, dead, items, written)
        }

    /** A delete left entries behind for want of space: tried again at the end of the change that deleted, once ([retryKept]). */
    private var retry = false

    /** The deleted items' files are destroyed by now, which usually makes the space. Never fails what was asked for. */
    fun retryKept() {
        if (!retry) return
        try {
            vault.dropDeadEntries()
        } catch (_: Exception) {
            // The next commit, reading run or unlock does it.
        } finally {
            retry = false
        }
    }

    /**
     * [shard] with nothing of [gone]: itself, a new one, or null when nothing is left, it is bad, or it cannot be written.
     *
     * One that cannot be written (a full phone) still never stops a delete. It goes, to be built again, unless it has an
     * entry that cannot be made again: of an item among [items] whose file is not on this phone (Owner 2026-12-25, "fix
     * all five"). Then the old one stays, with the deleted item's entry in it, and its size is taken off the index: so no
     * backup, folder or Drive set names it (§27.7), and [clean] knows it. No reader gives an entry of an item that is gone.
     *
     * With [orWhole], one that cannot be written stays as it is: only for entries that need not go now.
     */
    fun without(shard: SmartShard, gone: Set<ObjectId>, items: Set<ObjectId>, written: MutableList<SmartShard>, orWhole: Boolean = false): SmartShard? {
        idsOf[shard.id]?.let { ids -> if (ids.none { it in gone }) return shard }
        val body = read(shard) ?: return null
        body.use { b ->
            if (b.entries.none { it.itemId in gone }) return shard
            val left = b.entries.filter { it.itemId !in gone }
            if (left.isEmpty()) return null
            return try {
                write(shard.kind, shard.modelId, shard.part, left).also { written += it }
            } catch (e: Exception) {
                if (vault.isLocked) throw e
                when {
                    b.entries.all { it.itemId in items } -> shard.takeIf { orWhole }
                    left.any { it.itemId in items && !vault.hasContainer(it.itemId) } -> shard.copy(containerSize = 0)
                    else -> null
                }
            }
        }
    }

    fun read(shard: SmartShard): SmartShardBody? =
        readSmartShard(fs, paths, vault.keys, context, shard)?.also { b -> idsOf[shard.id] = b.entries.mapTo(HashSet()) { it.itemId } }

    fun ids(shard: SmartShard): Set<ObjectId>? = idsOf[shard.id] ?: read(shard)?.use { idsOf[shard.id] }

    /** A new shard's two containers, durable, named by no index yet. */
    fun write(kind: Long, modelId: String, part: Long, entries: List<SmartEntry>): SmartShard {
        val plain = SmartShardCodec.encode(SmartShardBody(kind, modelId, part, entries))
        try {
            val id = ObjectId.random(vault.random)
            vault.writeContainer(ItemKind.BLOB, id, paths.tmpBlob(id), paths.blob(id)) { it.write(plain) }
            val thumbId = try {
                vault.writeThumbnail(null)
            } catch (e: Exception) {
                runCatching { vault.destroy(paths.blob(id)) }
                throw e
            }
            idsOf[id] = entries.mapTo(HashSet()) { it.itemId }
            return SmartShard(id, thumbId, kind, modelId, part, entries.size.toLong(), ContainerV2.containerSize(ItemKind.BLOB, plain.size.toLong()))
        } finally {
            VaultCrypto.wipe(plain)
        }
    }

    /** Destroys the files of [shards], which no index names. One that fails is left for the sweep (§12). */
    fun discard(shards: List<SmartShard>) {
        for (shard in shards) {
            onSet.left(shard.id, idsOf.remove(shard.id))
            for (path in listOf(paths.blob(shard.id), paths.thumb(shard.thumbId))) {
                // Exception, not Throwable: a process death must still be one (the crash tests).
                try { vault.destroy(path) } catch (_: Exception) {}
            }
        }
    }
}

/** Whether this area shows Memories (§27.1). On until the owner turns it off here. */
val UnlockedVaultV2.memoriesOn: Boolean get() = manifest.smart?.memoriesOff != true

/** The Memories switch of this area alone. Nothing for a backup or another phone. */
fun UnlockedVaultV2.setMemoriesOn(on: Boolean): Unit = change {
    if (memoriesOn != on) commitSmart { it.copy(memoriesOff = !on) }
}

/** The places where this area shows People and Categories (§27.1 `hidden_places`). All of them until the owner hides one. */
val UnlockedVaultV2.smartPlaces: Set<SmartPlace> get() = SmartPlace.entries.filterTo(LinkedHashSet()) { showsSmart(it) }

/** Whether this area shows [place]'s feature there (§27.1 `hidden_places`). Yes until the owner hides it. */
fun UnlockedVaultV2.showsSmart(place: SmartPlace): Boolean = (manifest.smart?.hiddenPlaces ?: 0L) and place.bit == 0L

/** "Where they show" of this area alone, one place at a time; the other bits stay. Nothing for a backup or another phone. */
fun UnlockedVaultV2.setSmartPlace(place: SmartPlace, shown: Boolean): Unit = change {
    if (showsSmart(place) != shown) commitSmart { it.copy(hiddenPlaces = if (shown) it.hiddenPlaces and place.bit.inv() else it.hiddenPlaces or place.bit) }
}

/** Whether this area reads text in its photos (§27.1 `text_on`). Off until the owner turns it on in Smart features. */
val UnlockedVaultV2.textReadingOn: Boolean get() = manifest.smart.textReadingOn

/**
 * The text reading switch of this area alone. Off keeps what was read, encrypted, and shows none of it ([smartEntry]);
 * on again uses it at once and reads only what is new (§27.3, Owner 2026-12-26). [deleteSmartResults] takes it out.
 */
fun UnlockedVaultV2.setTextReadingOn(on: Boolean): Unit = change {
    if (textReadingOn != on) commitSmart { it.copy(textOn = on) }
}

/**
 * "Delete the saved ..." (§27.3, Owner 2026-12-26): every shard of [kind] goes and its switch turns off, in one commit; for
 * faces the people named or hidden go too. The photos and recordings stay. Another area's results are its own.
 */
fun UnlockedVaultV2.deleteSmartResults(kind: Long): Unit = change {
    require(kind in SmartShard.CARRIED) { "a kind with a switch" }
    val smart = manifest.smart ?: return@change
    val faces = kind == SmartShard.KIND_FACES
    if (!readsKind(kind) && smart.shards.none { it.kind == kind } && !(faces && smart.people.isNotEmpty())) return@change
    commitSmart { s ->
        val left = s.copy(shards = s.shards.filter { it.kind != kind })
        when (kind) {
            SmartShard.KIND_TEXT -> left.copy(textOn = false)
            SmartShard.KIND_COLOURS -> left.copy(coloursOn = false)
            SmartShard.KIND_IMAGE_VECTORS -> left.copy(photoSearchOn = false)
            SmartShard.KIND_TRANSCRIPTS -> left.copy(speechOn = false)
            else -> left.copy(facesOn = false, people = emptyList())
        }
    }
}

/** How many items [kind] has a saved result for, whichever model made it, also while its feature is off. */
fun UnlockedVaultV2.smartSaved(kind: Long): Int = change {
    val here = manifest.items.mapTo(HashSet()) { it.id }
    manifest.smart?.shards.orEmpty().filter { it.kind == kind }.flatMapTo(HashSet()) { smartShards.ids(it).orEmpty() }.count { it in here }
}

/**
 * §27.7: records the `container_size` of each shard written before field 7 existed, so the backup sets and Drive can
 * name it. Reads each file's size, so on `vaultIo`, never at the lock. A missing file is left to §27.3.
 *
 * At each unlock, so also where what a delete on a full phone left behind goes ([SmartShards.without]); while it cannot,
 * that shard stays without a size.
 */
fun UnlockedVaultV2.recordShardSizes(): Unit = change {
    dropDeadEntries()
    val smart = manifest.smart ?: return@change
    if (smart.shards.none { it.containerSize == 0L }) return@change
    val fs = fsForSync
    val filled = smart.shards.map { s -> if (s.containerSize == 0L && holdsOnlyItems(s)) s.copy(containerSize = fs.size(paths.blob(s.id))) else s }
    if (filled != smart.shards) commitSmart { it.copy(shards = it.shards.map { s -> filled.firstOrNull { f -> f.id == s.id } ?: s }) }
}

/** Whether [shard] is good and has entries only of items the index holds: only such a one may be in a backup or a set (§27.7). */
internal fun UnlockedVaultV2.holdsOnlyItems(shard: SmartShard): Boolean = change {
    val here = manifest.items.mapTo(HashSet()) { it.id }
    smartShards.ids(shard)?.all { it in here } == true
}

/** Takes out what a delete on a full phone left behind ([SmartShards.without]), if it can be written now. One commit, or none. */
internal fun UnlockedVaultV2.dropDeadEntries(): Unit = change {
    val shards = manifest.smart?.shards.orEmpty()
    if (shards.none { it.containerSize == 0L }) return@change
    val written = ArrayList<SmartShard>()
    try {
        val next = smartShards.clean(shards, emptySet(), manifest.items.mapTo(HashSet()) { it.id }, written)
        if (next != shards) commitSmart { it.copy(shards = next) }
    } catch (e: Exception) {
        if (!commitMayHaveLanded) smartShards.discard(written)
        throw e
    }
}

/** Whether this area finds colours in its photos (§27.1 `colours_on`). Off until the owner turns it on in Smart features. */
val UnlockedVaultV2.coloursOn: Boolean get() = manifest.smart?.coloursOn == true

/** The colours switch of this area alone. Off keeps what was found, as [setTextReadingOn]. */
fun UnlockedVaultV2.setColoursOn(on: Boolean): Unit = change {
    if (coloursOn != on) commitSmart { it.copy(coloursOn = on) }
}

/** Whether this area reads what is in its photos for search (§27.1 `photo_search_on`). Off until turned on. */
val UnlockedVaultV2.photoSearchOn: Boolean get() = manifest.smart?.photoSearchOn == true

/** Photo search's switch of this area alone. Off keeps what was found, as [setTextReadingOn]. */
fun UnlockedVaultV2.setPhotoSearchOn(on: Boolean): Unit = change {
    if (photoSearchOn != on) commitSmart { it.copy(photoSearchOn = on) }
}

/** Whether this area turns speech in its recordings into text (§27.1 `speech_on`, §27.2.4). Off until turned on. */
val UnlockedVaultV2.speechOn: Boolean get() = manifest.smart?.speechOn == true

/** The speech switch of this area alone. Off keeps what was found, as [setTextReadingOn]. */
fun UnlockedVaultV2.setSpeechOn(on: Boolean): Unit = change {
    if (speechOn != on) commitSmart { it.copy(speechOn = on) }
}

/** Whether this area groups its photos by face (§27.1 `faces_on`, §27.2.5). Off until turned on. */
val UnlockedVaultV2.facesOn: Boolean get() = manifest.smart?.facesOn == true

/** The faces switch of this area alone. Off keeps the faces and the people named, as [setTextReadingOn], and shows none. */
fun UnlockedVaultV2.setFacesOn(on: Boolean): Unit = change {
    if (facesOn != on) commitSmart { it.copy(facesOn = on) }
}

/** The people the owner named or hid in this area (§27.9); none while faces are off, though they are kept. */
val UnlockedVaultV2.smartPeople: List<com.cairnlabs.core.format.v2.SmartPerson> get() = if (facesOn) manifest.smart?.people.orEmpty() else emptyList()

/** Keeps [list] as this area's people (§27.9), as a reader would keep them. Only while faces are on: else nothing is kept. */
fun UnlockedVaultV2.setSmartPeople(list: List<com.cairnlabs.core.format.v2.SmartPerson>): Unit = change {
    if (!facesOn) return@change
    val here = manifest.items.mapTo(HashSet()) { it.id }
    val clean = com.cairnlabs.core.format.v2.SmartPeople.cleanAll(
        list.mapNotNull { p -> p.only { it in here }?.let { it.copy(name = it.name.trim(), anchors = it.anchors.take(com.cairnlabs.core.format.v2.SmartPeople.MAX_ANCHORS)) } },
    )
    if (clean != smartPeople) commitSmart { it.copy(people = clean) }
}

/** The people as [edit] makes them of those of this moment, inside the change lock; false when [edit] says null. */
fun UnlockedVaultV2.editSmartPeople(edit: (List<com.cairnlabs.core.format.v2.SmartPerson>) -> List<com.cairnlabs.core.format.v2.SmartPerson>?): Boolean = change {
    val next = edit(smartPeople) ?: return@change false
    setSmartPeople(next)
    true
}

/**
 * §27.9, at a sync: the people other phones named that this one takes, as [com.cairnlabs.core.smart.face.PeopleFromOthers]
 * decides: all new names while this phone has no people yet (a join, a restore, faces just turned on), and after that
 * only a person none of whose faces a person here holds, faces matched by box in this phone's face data, so a name, a
 * hide, a rename or a join made on this phone is never undone from another. Only while faces are on. One commit, or none.
 */
fun UnlockedVaultV2.addOthersPeople(others: List<com.cairnlabs.core.format.v2.SmartPerson>): Unit = change {
    if (!facesOn || others.isEmpty()) return@change
    val mine = smartPeople
    val here = manifest.items.mapTo(HashSet()) { it.id }
    val wanted = HashSet<ObjectId>()
    for (p in mine + others) for (a in p.anchors + p.notFaces) if (a.itemId in here) wanted += a.itemId
    val boxes = faceBoxes(wanted)
    val added = com.cairnlabs.core.smart.face.PeopleFromOthers.take(mine, others, here) { boxes[it] }
    if (added.isEmpty()) return@change
    val next = com.cairnlabs.core.format.v2.SmartPeople.cleanAll(mine + added)
    if (next != mine) commitSmart { it.copy(people = next) }
}

/**
 * §27.9: this phone's face boxes (x, y, w, h over 0 to 65535) of [items], in each item's face order (§27.2.5), from its
 * newest face shard that has the item; an item no shard has is missing. The vectors are wiped at once.
 */
private fun UnlockedVaultV2.faceBoxes(items: Set<ObjectId>): Map<ObjectId, List<IntArray>> {
    // Faces that another model found (kept for a photo whose file is not here, §27.3) are never mixed in: their order is its own.
    val model = smartShards.current?.get(SmartShard.KIND_FACES)
    return faceBoxes(items, manifest.smart?.shards.orEmpty().filter { it.kind == SmartShard.KIND_FACES && (model == null || it.modelId == model) })
}

private fun UnlockedVaultV2.faceBoxes(items: Set<ObjectId>, shards: List<SmartShard>): Map<ObjectId, List<IntArray>> {
    val out = HashMap<ObjectId, List<IntArray>>()
    if (items.isEmpty()) return out
    for (shard in shards.sortedByDescending { it.part }) {
        val ids = smartShards.ids(shard) ?: continue
        if (ids.none { it in items && it !in out }) continue
        smartShards.read(shard)?.use { body ->
            for (e in body.entries) {
                if (e.itemId !in items || e.itemId in out) continue
                out[e.itemId] = boxesIn(e.data)
            }
        }
    }
    return out
}

/** The boxes in one item's face data, in its order; the vectors are wiped at once. */
private fun boxesIn(data: ByteArray): List<IntArray> {
    val faces = com.cairnlabs.core.smart.face.FaceData.decode(data)
    return faces.map { intArrayOf(it.x, it.y, it.w, it.h) }.also { faces.forEach { f -> f.wipe() } }
}

/** The items a person's anchors or `not_faces` are on (§27.9): their old face data goes only once a new model has its own. */
private fun UnlockedVaultV2.itemsWithNamedFaces(): Set<ObjectId> =
    manifest.smart?.people.orEmpty().flatMapTo(HashSet()) { p -> (p.anchors + p.notFaces).map { it.itemId } }

/** The Categories album's list (§27.8): the owner's once they changed it, the app's own until then. */
val UnlockedVaultV2.smartCategories: List<SmartCategory> get() = SmartCategories.of(manifest.smart)

/**
 * Keeps [list] as the owner's categories (§27.8), in its order. The photos put in or taken out of a category by hand, and
 * the one chosen to show for it, stay with its name: a category that is there now keeps those of this moment, not [list]'s, which may be older; one that is not
 * comes with [list]'s (a rename, or one removed a moment ago and put back). One not in [list] goes with its corrections.
 */
fun UnlockedVaultV2.setSmartCategories(list: List<SmartCategory>): Unit = change {
    val now = smartCategories.associateBy { it.name.trim().lowercase() }
    commitCategories(list.map { c -> now[c.name.trim().lowercase()]?.let(c::withChoicesOf) ?: c })
}

/** After a restore or a join: [list] as the backup had it, its corrections too. */
internal fun UnlockedVaultV2.restoreSmartCategories(list: List<SmartCategory>): Unit = change { commitCategories(list) }

private fun UnlockedVaultV2.commitCategories(list: List<SmartCategory>) {
    val here = manifest.items.mapTo(HashSet()) { it.id }
    val clean = list.map { it.copy(name = it.name.trim().take(SmartCategories.MAX_NAME), words = it.words.trim().take(SmartCategories.MAX_WORDS)).only { id -> id in here }.cleanLists() }
        .filter { it.name.isNotEmpty() }.distinctBy { it.name.lowercase() }.take(SmartCategories.MAX)
    commitSmart { it.copy(categories = clean, categoriesChosen = true) }
}

/** Tests only: every shard as one written before `container_size` (§27.1 field 7). */
internal fun UnlockedVaultV2.clearShardSizesForTest(): Unit = change { commitSmart { it.copy(shards = it.shards.map { s -> s.copy(containerSize = 0) }) } }

internal fun UnlockedVaultV2.commitSmart(edit: (SmartState) -> SmartState) {
    commitIndex(
        manifest.copy(generation = manifest.generation + 1, smart = edit(manifest.smart ?: SmartState())),
        recordSync = false,
        smartOnly = true,
    )
}

/** The items this very model has already looked at, never another's. A shard that turns out bad counts for none. */
fun UnlockedVaultV2.smartIndexed(kind: Long, modelId: String): Set<ObjectId> = change { indexed(kind, modelId) }

/** [smartIndexed], inside [UnlockedVaultV2.change]. */
private fun UnlockedVaultV2.indexed(kind: Long, modelId: String): Set<ObjectId> {
    val out = HashSet<ObjectId>()
    val shards = shardsOf(kind, modelId)
    for (shard in shards) smartShards.ids(shard)?.let { out += it }
    // What a delete on a full phone left behind is no item's.
    if (shards.any { it.containerSize == 0L }) out.retainAll(manifest.items.mapTo(HashSet()) { it.id })
    return out
}

/**
 * The kinds whose `data` means the same whichever model made it: words, the shares of colours, what was said. What an
 * older model found is shown and searched until the current one has looked (§27.3); data that does not decode reads as
 * nothing found. Never image vectors or faces: numbers of two models cannot be compared. A model whose `data` has
 * another layout must not join these without a check of its own.
 */
private val COMPARABLE = setOf(SmartShard.KIND_TEXT, SmartShard.KIND_COLOURS, SmartShard.KIND_TRANSCRIPTS)

/** Other models' shards of [kind], in the index's order, when what they say may stand in for [modelId]'s. */
private fun UnlockedVaultV2.standInShards(kind: Long, modelId: String): List<SmartShard> =
    if (kind !in COMPARABLE) emptyList() else manifest.smart?.shards.orEmpty().filter { it.kind == kind && it.modelId != modelId }

/**
 * What [modelId] found in [itemId] (§27.2 `data`), or, when it has not looked, what another model did ([COMPARABLE]).
 * Null when none has, the item is not shown, or the feature is off here (§27.3). The caller wipes it.
 */
fun UnlockedVaultV2.smartEntry(kind: Long, modelId: String, itemId: ObjectId, now: Long): ByteArray? = change {
    if (isKeptUnseen(kind)) return@change null
    if (manifest.items.none { it.id == itemId && it.isShown(now) }) return@change null
    for (shard in shardsOf(kind, modelId).sortedByDescending { it.part } + standInShards(kind, modelId).asReversed()) {
        if (smartShards.ids(shard)?.contains(itemId) != true) continue
        smartShards.read(shard)?.use { body -> body.entries.firstOrNull { it.itemId == itemId }?.let { return@change it.data.copyOf() } }
    }
    null
}

/**
 * Everything found with [modelId], for a search in memory, by item, and for an item it has not looked at what another
 * model found ([COMPARABLE]). Only of items that are shown (§27.3): not of one in Recently deleted, past its timer or
 * hidden. Nothing while the feature is off here. The caller zero-fills the arrays.
 */
fun UnlockedVaultV2.smartEntries(kind: Long, modelId: String, now: Long): Map<ObjectId, ByteArray> = change {
    if (isKeptUnseen(kind)) return@change emptyMap()
    val live = manifest.items.filter { it.isShown(now) }.mapTo(HashSet()) { it.id }
    val out = HashMap<ObjectId, ByteArray>()
    try {
        // The current model's last, so its entry is the one that stays.
        for (shard in standInShards(kind, modelId) + shardsOf(kind, modelId).sortedBy { it.part }) {
            smartShards.read(shard)?.use { body ->
                for (e in body.entries) if (e.itemId in live) out.put(e.itemId, e.data.copyOf())?.let(VaultCrypto::wipe)
            }
        }
        out
    } catch (e: Exception) {
        out.values.forEach(VaultCrypto::wipe)
        throw e
    }
}

/** [kind]'s feature is off here, so what it saved is kept but shown nowhere (§27.3). */
private fun UnlockedVaultV2.isKeptUnseen(kind: Long): Boolean = kind in SmartShard.CARRIED && !readsKind(kind)

internal fun ItemV2.isShown(now: Long): Boolean = deletedAt == 0L && !isTimerDue(now) && !isHistoryItem

private fun UnlockedVaultV2.shardsOf(kind: Long, modelId: String) =
    manifest.smart?.shards.orEmpty().filter { it.kind == kind && it.modelId == modelId }

/**
 * Adds what a model found, in one commit that is nothing to back up or send. An item deleted meanwhile, or already
 * looked at, is left out (§27.3). Returns how many were added. The caller wipes [entries].
 */
fun UnlockedVaultV2.addSmartEntries(kind: Long, modelId: String, entries: List<SmartEntry>): Int = change {
    require(entries.all { it.data.size <= SmartShardCodec.MAX_ENTRY_BYTES }) { "an entry is at most 65,536 bytes" }
    // §27.1: text read while the owner turned it off is not kept.
    if (kind == SmartShard.KIND_TEXT && !textReadingOn) return@change 0
    if (kind == SmartShard.KIND_COLOURS && !coloursOn) return@change 0
    if (kind == SmartShard.KIND_IMAGE_VECTORS && !photoSearchOn) return@change 0
    if (kind == SmartShard.KIND_TRANSCRIPTS && !speechOn) return@change 0
    if (kind == SmartShard.KIND_FACES && !facesOn) return@change 0
    // A bad part goes now, so its number and its items are free again.
    val good = shardsOf(kind, modelId).filter { smartShards.ids(it) != null }.sortedBy { it.part }
    val known = good.flatMapTo(HashSet()) { smartShards.ids(it).orEmpty() }
    val here = manifest.items.mapTo(HashSet()) { it.id }
    val new = entries.filter { it.itemId in here && known.add(it.itemId) }
    if (new.isEmpty()) return@change 0

    val written = ArrayList<SmartShard>()
    val last = good.lastOrNull()
    val body = last?.let { smartShards.read(it) }
    try {
        var part = last?.part ?: 0L
        val batch = ArrayList<SmartEntry>()
        var size = 0
        var replaced: SmartShard? = null
        if (last != null && body != null && body.entries.sumOf { SmartShardCodec.sizeOf(it) } < SmartShardCodec.FULL_BYTES) {
            batch += body.entries.filter { it.itemId in here }
            size = batch.sumOf { SmartShardCodec.sizeOf(it) }
            replaced = last
        } else if (last != null) {
            part = last.part + 1
        }
        fun close() {
            if (batch.isEmpty()) return
            written += smartShards.write(kind, modelId, part++, batch.toList())
            batch.clear()
            size = 0
        }
        for (entry in new) {
            if (size >= SmartShardCodec.FULL_BYTES) close()
            batch += entry
            size += SmartShardCodec.sizeOf(entry)
        }
        close()
        val keep = good.filter { it !== replaced }.mapTo(HashSet()) { it.id }
        val made = written.toList()
        val moved = if (kind == SmartShard.KIND_FACES && modelId == smartShards.current?.get(kind)) namedFacesMoved(modelId, new) else null
        // The old model's data of those items goes in the same commit: the places no longer mean it.
        val others = HashMap<ObjectId, SmartShard?>()
        if (moved != null) {
            for (s in manifest.smart?.shards.orEmpty()) if (s.kind == kind && s.modelId != modelId) others[s.id] = smartShards.without(s, moved.items, here, written, orWhole = true)
        }
        commitSmart { s ->
            val old = s.shards.mapNotNull { if (it.id in others) others[it.id] else it }
            s.copy(shards = old.filter { it.kind != kind || it.modelId != modelId || it.id in keep } + made, people = moved?.people ?: s.people)
        }
        new.size
    } catch (e: Exception) {
        if (!commitMayHaveLanded) smartShards.discard(written)
        throw e
    } finally {
        body?.close()
    }
}

private class MovedFaces(val items: Set<ObjectId>, val people: List<com.cairnlabs.core.format.v2.SmartPerson>)

/**
 * §27.9: the people once face model [modelId] has [new], its first entries of these items: where another model's data of an
 * item is still here, each anchor and `not_faces` on it goes to the new face at the same place in the picture
 * ([com.cairnlabs.core.smart.face.PeopleCorrections.moved]). Null when none is on such an item.
 */
private fun UnlockedVaultV2.namedFacesMoved(modelId: String, new: List<SmartEntry>): MovedFaces? {
    val named = itemsWithNamedFaces()
    val entries = new.filter { it.itemId in named }
    if (entries.isEmpty()) return null
    val old = faceBoxes(entries.mapTo(HashSet()) { it.itemId }, manifest.smart?.shards.orEmpty().filter { it.kind == SmartShard.KIND_FACES && it.modelId != modelId })
    if (old.isEmpty()) return null
    val now = entries.filter { it.itemId in old }.associate { it.itemId to boxesIn(it.data) }
    return MovedFaces(old.keys, com.cairnlabs.core.smart.face.PeopleCorrections.moved(manifest.smart?.people.orEmpty(), old, now))
}

/**
 * The model this app reads each kind with (kind to model id), told as soon as the reading loop is made and before any sync.
 * Until then no result or name of another phone is taken (§27.7): it could be an older model's, to be dropped again.
 */
fun UnlockedVaultV2.knowSmartModels(current: Map<Long, String>) {
    smartShards.current = current
}

/**
 * Before indexing: drops what a kind in [current] (kind to model id) no longer needs (§27.3): the bad shards, and of
 * another model's shards each entry whose item [current]'s model has looked at, or whose file is on this phone, so it is
 * read again. An entry of an item whose file is not here (nor a smaller copy of it) stays until the current model has one:
 * it could not be made again. So nothing is lost when a restored or joined phone has a newer app and its files come later,
 * and nothing stays for ever once they are there. A kind the app does not know stays whole. One commit, or none.
 *
 * Faces a person's anchors or `not_faces` are on stay as well, until the current model has read that photo: only their boxes
 * say which new face is the same one ([namedFacesMoved], §27.9).
 *
 * On a full phone a shard that cannot be written without some entries stays as it is, and is tried again at the next run.
 * An entry of an item that is gone, left by a delete on a full phone, goes here too ([SmartShards.without]).
 */
fun UnlockedVaultV2.dropStaleSmartShards(current: Map<Long, String>): Unit = change {
    knowSmartModels(current)
    val shards = manifest.smart?.shards.orEmpty()
    val read = HashMap<Long, Set<ObjectId>>()
    val written = ArrayList<SmartShard>()
    try {
        val here = manifest.items.mapTo(HashSet()) { it.id }
        val named = itemsWithNamedFaces()
        val next = shards.mapNotNull { s ->
            val model = current[s.kind]
            if (model == null && s.containerSize > 0) return@mapNotNull s
            val ids = smartShards.ids(s) ?: return@mapNotNull s.takeIf { model == null }
            val known = if (model == null || s.modelId == model) null else read.getOrPut(s.kind) { indexed(s.kind, model) }
            val gone = ids.filterTo(HashSet()) {
                it !in here || (known != null && (it in known || (hasContainer(it) && !(s.kind == SmartShard.KIND_FACES && it in named))))
            }
            smartShards.without(s, gone, here, written, orWhole = true)
        }
        if (next != shards) commitSmart { it.copy(shards = next) }
    } catch (e: Exception) {
        if (!commitMayHaveLanded) smartShards.discard(written)
        throw e
    }
}
