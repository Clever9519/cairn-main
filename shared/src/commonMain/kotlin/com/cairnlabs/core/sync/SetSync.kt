package com.cairnlabs.core.sync

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.format.v2.textForBackup
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FieldClock
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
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
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.FileSource

/** The keys one area's sync needs. All stay the caller's: nothing here closes or copies them. */
class SyncKeys(val syncKey: SecretBytes, val infoKey: SecretBytes, val vaultId: ByteArray, val area: Int)

/** This phone's files and thumbnails, by piece name (`<hex>.blob` in `files/`, `<hex>.thumb` in `thumbs/`). */
interface LocalPieces {
    fun has(name: String): Boolean

    /** Whether the file [name] is on this phone in another place than [has] looks at, whole or in part: it came and is not taken in yet, or it is being looked at. */
    fun waits(name: String): Boolean = false

    /** Opens [name] for upload, or null if this phone does not hold it. */
    fun open(name: String): FileSource?

    /**
     * Writes [name] from [read], which gives bytes [from] to [toInclusive]
     * of the piece, all at once and durably: [has] turns true only once the
     * piece is whole. A piece is ciphertext, so nothing is decrypted here.
     */
    fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray)

    /**
     * As [receive], for the file of [piece] with [content] bytes in it, where another copy of the same photo is here that is let go of once this one is: only a file
     * that opens as that counts. False: it does not, and nothing changed. [sha256] is what the set says of the file, if it says anything: what came is something else then
     * and does not open, so the way here spoiled it. That ends the sync as a lost network does, and nobody hears that the file is bad.
     */
    fun receiveInstead(name: String, size: Long, piece: ObjectId, content: Long, sha256: String?, read: (from: Long, toInclusive: Long) -> ByteArray): Boolean {
        receive(name, size, read)
        return true
    }
}

/** A device of the set as the last [SetSync.pull] read it, for the Devices page. [revoked]: in this very set. */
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
        /** §8.4: the list of what is only in a backup, corrected by what this very set holds. The caller commits it with [shared]. */
        val backupOnly: List<BackupHold> = emptyList(),
        /** Items the list says are in this set, whose file is not there now. They stay on the list; another phone may send it again. */
        val missingFromBackup: Set<ObjectId> = emptySet(),
        /** §26.14: every other phone in the set that was not removed has an app that keeps to its rules. */
        val allKnowBackupOnly: Boolean = false,
        /**
         * §26.8: everything the other phones have on the set is in the merge, but for those that were removed. False when a
         * snapshot, or a change record a phone wrote on from, is damaged or missing. A phone that has more to send is no reason.
         */
        val heardAll: Boolean = false,
        /**
         * Step 2 of cloud storage ([FilesOfOthers]): items whose file is not on this phone and not whole on the set either, so they are
         * not on the list: their phone has not sent it yet, as far as this read knows. Asked again at every read, and never missing.
         */
        val notHereYet: Set<ObjectId> = emptySet(),
        /**
         * §26.8, step 2: items that a purge would have taken but for a change only this phone knows, whose file is nowhere by the listing: every name it may have.
         * They are still in [shared]. [SetSync.askIfNowhere] makes sure, and the next pull leaves them out.
         */
        val maybeNowhere: Map<ObjectId, Set<String>> = emptyMap(),
        /** §26.8: those that this pull left out of [shared], with what waited to be said of them. */
        val nowhere: Set<ObjectId> = emptySet(),
        /** §26.7: phones that were removed on another account and are in this set too. The owner is asked; until then nobody removes them here, and what they changed since stays out. */
        val askAbout: List<DeviceView> = emptyList(),
    ) : PullResult
}

/** docs/DESIGN_CLOUD_2.md, part B: what a [SetSync.pull] does with the files of items that are neither on this phone nor on its list. */
enum class FilesOfOthers {
    /** All are downloaded, before the caller commits what names them. How it was before step 2, and how a phone joins without it. */
    FETCH,

    /**
     * They go on the list (§8.4) where the listing shows the file whole. Previews still come, and so do files of up to
     * [SetSync.SMALL_FILE_BYTES], notes and the history: small, and read without asking.
     */
    LIST,

    /** As [LIST], from lists that a job fetched while the vault was locked, and for a phone that joins: nothing at all is asked for, no preview either. */
    LIST_ONLY,
}

/** §26.14: one thing that keeps this phone from relying on its set, or from deleting it. */
sealed interface InTheWay {
    /** This area has no place in a set, or the set on Drive has none for it: a sync first. */
    object NotInSet : InTheWay

    /** The set's `keys` are not version 3 (§26.2): it has to be made again before anything may rely on it. */
    object OldKeys : InTheWay

    /** Another phone removed this one (§26.7). */
    object Removed : InTheWay

    /** Deletes of another phone wait for the owner's answer (§26.8). */
    object HeldDeletes : InTheWay

    /** A `head` that no phone here took in: an older app writes to the set (§26.11). */
    object OldAppHead : InTheWay

    /** Phones whose app does not know §26.14 yet; the page names them. */
    class PhonesToUpdate(val devices: List<DeviceView>) : InTheWay

    /** Phones whose `info` does not open here: what they need is not known. */
    class PhonesUnreadable(val devices: List<ObjectId>) : InTheWay

    /** Phones about to delete the set. */
    class BeingDeleted(val by: List<DeviceView>) : InTheWay

    /** For a delete: [items] of this phone's own are only in this set. */
    class OwnItems(val items: Int) : InTheWay

    /** For a delete: phones with items only in this set. */
    class ReliedOn(val by: List<DeviceView>) : InTheWay
}

/** The answer of [SetSync.rely] and [SetSync.announceDelete]. */
sealed interface NoteAnswer {
    /** The note is on Drive and nothing is in the way. */
    object May : NoteAnswer

    class No(val because: List<InTheWay>) : NoteAnswer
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
    /** P36.18: items left out of everything this push wrote, since their file may not go up yet. */
    val waiting: Set<ObjectId> = emptySet(),
    /** P36.18: the changes that went up, in this push's record or in one a stopped run left. */
    val sent: Set<SyncOp> = emptySet(),
)

/**
 * docs/DESIGN_CLOUD_2.md, part B: what the open vault knows of its set [setId] on the account [place], from its last sync or from the lists that a job
 * fetched, for the few records it seals at a lock and the names it clears then: a lock asks nobody and reads no file. Memory only, no key.
 *
 * @property info this phone's `info` as it is there, under the counter [infoN]; null when that is not known.
 * @property seen what this phone's `seen` there says, under [seenN], and [relying] (§26.4); null: none, or not known.
 * @property others every other phone with a folder there, but for those removed in this very set; null: not known.
 * @property coveredUpTo §26.9: every one of [others] has merged this phone's changes up to this number.
 * @property ownLogs the numbers of this phone's change records there; null: not known.
 * @property stays §26.9: the files that this phone let go of and that stay all the same, for a phone removed there that put them back.
 */
class SetLook(
    val setId: ObjectId,
    val place: String,
    val infoN: Long = 0,
    val info: SyncDevice? = null,
    val seenN: Long = 0,
    val seen: List<SyncMark>? = null,
    val relying: Boolean = false,
    val others: Set<ObjectId>? = null,
    val coveredUpTo: Long = 0,
    val ownLogs: Set<Long>? = null,
    val stays: Set<ObjectId> = emptySet(),
) {
    /** This one, with this phone's own two records from [older] where that knows younger ones: a job wrote them after it had listed the set. */
    fun orYounger(older: SetLook?): SetLook {
        if (older == null || older.setId != setId || !older.place.equals(place, ignoreCase = true)) return this
        val info = if (older.info != null && older.infoN > infoN) older else this
        val seen = if (older.seen != null && older.seenN > seenN) older else this
        return SetLook(setId, place, info.infoN, info.info, seen.seenN, seen.seen, seen.relying, others, coveredUpTo, ownLogs, stays)
    }
}

/** A sync of this phone got as far as its merge once: it may have records on some set. */
internal val SyncState.hasSynced: Boolean get() = !isNew

/** As a repair makes one of a file that no index named, also if the owner did something to it since: whatever else makes an item knows its size or its hash. */
internal val ItemV2.looksFound: Boolean get() =
    createdAt == 0L && noteKind == 0L && journalDay == 0 && source == 0L && width == 0L && height == 0L && captureSha256 == null && pendingFold == null

private val ItemV2.isFromLooseFile: Boolean get() = looksFound && deletedAt == 0L

/** [this] is still as a repair found it, but for what the owner did to it: this phone never heard or said a whole entry of it, other than below every other clock. */
internal fun ItemV2.isUnheard(meta: ItemMeta?): Boolean =
    looksFound && (meta == null || (meta.clockOf(ItemFields.ID) < Hlc.UNHEARD_BELOW && meta.supersedes == null))

/** A photo as a repair made it, with nothing the owner did to it since, sent or not. A preview the grid made is no such thing. */
internal fun ItemV2.isFoundPhoto(meta: ItemMeta?): Boolean =
    mediaType == ItemV2.MEDIA_PHOTO && isUnheard(meta) && meta?.driveCopy == null && albumIds.isEmpty() && LocalRecord.ownersFields(this, meta).isEmpty()

/** Whether a change names a file of its item, which has to be on the set before it. */
internal val SyncOp.namesFile: Boolean get() = kind == SyncOp.PUT_ITEM || (kind == SyncOp.SET_FIELDS && ItemFields.THUMB_ID in fields)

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
    /** Where the set is, the account's email (§8.4): a set keeps its id on another account. Null: not known, and the list stays as it is. */
    private val place: String? = null,
    /** A `head` up to this generation says nothing this phone does not have: it is its own, or the one it joined from. */
    private val ownHead: Long = 0,
    /** Step 2 of cloud storage. Without [place] the list cannot say where a file is, so [FilesOfOthers.LIST] downloads it all the same. */
    private val filesOfOthers: FilesOfOthers = FilesOfOthers.FETCH,
    /** With [FilesOfOthers.LIST]: a sealed file up to this size is downloaded. */
    private val smallUpTo: Long = SMALL_FILE_BYTES,
    /** Step 2, part C: previews that are fetched some other way, by their names there ([com.cairnlabs.core.backup.set.Wanted]): no pull waits for those. */
    private val later: (String) -> Boolean = { false },
    wordsNeeded: (SmartShard) -> Boolean = { false },
) {
    private var pulledOldAppHead: Long? = null

    /** §26.10.1: the last read found a head that no v2 device records writing. */
    private var headOnlyOlderApps = false
    private var pulledHead: Long? = null
    private var setVersion: Int? = null
    private var ownInfo: Pair<Long, SyncDevice>? = null
    private var ownSeen = OwnSeen(0, null, relying = false)
    /** §27.7: this phone's `words` record and the shard pieces it names. */
    private val words = WordsPush(store, keys, local, random, wordsNeeded)
    private var infos = HashMap<ObjectId, SyncDevice>()
    private var revokedNow = HashMap<ObjectId, Long>()

    /** Those of [revokedNow] this very set says so of. One removed on another account may still sync here, until the owner answers ([PullResult.Merged.askAbout]). */
    private var revokedHere = HashSet<ObjectId>()

    /** The phones removed from this very set, as the last read had it (§26.7): one removed on another account alone is not among them. */
    val removedHere: Set<ObjectId> get() = revokedHere.toSet()
    private var pushListing: MutableMap<String, Long>? = null

    /** §26.8: what [askIfNowhere] is sure of, each with the names it asked for. */
    private var provenNowhere: Map<ObjectId, Set<String>> = emptyMap()

    /** This phone's own `seen` as it is on Drive; [marks] null when there is none, or it does not open. */
    private class OwnSeen(val n: Long, val marks: List<SyncMark>?, val relying: Boolean)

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

    /** Files that came in place of another copy and do not open ([LocalPieces.receiveInstead]): not asked for again by this sync. */
    val doesNotOpen: Set<String> get() = bad
    private val bad = HashSet<String>()

    /**
     * Writes [state]'s device `info`
     * (numbered with [state]'s clock) and its `snap` from [manifest], at the
     * last change it wrote (0 for a new device), then `keys` if the set has
     * none, in that order (§26.11, §26.12). [attach], a join and the first [push] use it.
     *
     * §26.2: `keys` is version 3 then, and the set's `head`, if an older app left one, goes once the rest is up ([removeHead]).
     * This phone's `info` says first which head it took in: stopped in between, any phone of the set can finish.
     */
    fun announce(manifest: ManifestV2, state: SyncState, device: SyncDevice) {
        val listing = store.list()
        val at = now()
        val me = state.deviceId
        val n = maxOf((ownInfo?.first ?: 0L) + 1, state.clock)
        if (SyncNames.KEYS !in listing) setVersion = NO_KEYS else if (setVersion == null || setVersion == NO_KEYS) setVersion = versionOf(store.read(SyncNames.KEYS))
        // §26.10.1: this build reads AVIF copies, whatever the caller's record says.
        val info = device.copy(
            joinedAt = ownInfo?.second?.joinedAt ?: at, lastSeen = at,
            headGeneration = if (neverHasHead) headTakenIn() else device.headGeneration,
            knowsBackupOnly = true, reliesOn = reliesOn(manifest, state.setId), deletingAt = 0, readsAvif = true,
        )
        store.write(SyncNames.info(me), DeviceRecordV1.sealInfo(info, keys.syncKey, keys.vaultId, keys.area, me, n, random))
        ownInfo = n to info
        store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(manifest, state.meta, keys.syncKey, keys.vaultId, keys.area, me, state.nextN - 1, random))
        // Last: a set with `keys` is read from its records alone, so one must be there.
        if (SyncNames.KEYS !in listing) {
            store.write(SyncNames.KEYS, SetKeysV2.write(manifest, keys.infoKey, keys.vaultId, state.setId.toByteArray(), at, random, V2.SET_KEYS_NO_HEAD_VERSION))
            setVersion = V2.SET_KEYS_NO_HEAD_VERSION
        }
    }

    // ---- the head of a set that has none (§26.2, §26.11) ---------------------

    /** The set's version by [bytes], its `keys`: 2 or 3, or [UNREADABLE] for anything that is not this vault's own. */
    private fun versionOf(bytes: ByteArray): Int = SetKeysV2.readOwn(bytes, keys.infoKey, keys.vaultId)?.version ?: UNREADABLE

    /** A version 3 set, or one about to be: nobody writes a head into it, and one that is there goes. */
    private val neverHasHead: Boolean get() = setVersion == V2.SET_KEYS_NO_HEAD_VERSION || setVersion == NO_KEYS

    /** The highest generation of a head whose content is in the set's records, for this phone's `info`. */
    private fun headTakenIn(): Long = maxOf(ownInfo?.second?.headGeneration ?: 0L, pulledHead?.takeIf { pulledOldAppHead == null } ?: 0L)

    /**
     * Deletes the `head` of a version 3 set, once [listing] shows this phone's records and `keys` there. Only one the last
     * [pull] or [joinPull] found taken in; it is read once more right before, since an older app may have written meanwhile.
     */
    fun removeHead(me: ObjectId, onSet: MutableMap<String, Long>? = null) {
        val known = pulledHead ?: return
        if (setVersion != V2.SET_KEYS_NO_HEAD_VERSION || pulledOldAppHead != null) return
        val listing = onSet ?: store.list().toMutableMap()
        if (SyncNames.HEAD !in listing) return
        if (SyncNames.info(me) !in listing || SyncNames.snap(me) !in listing || SyncNames.KEYS !in listing) return
        if ((headGeneration(headPrefix()) ?: return) > known) return
        store.delete(SyncNames.HEAD)
        listing.remove(SyncNames.HEAD)
    }

    private fun headPrefix(): ByteArray = store.readRange(SyncNames.HEAD, 0, BackupSetV1.GENERATION_PREFIX_BYTES - 1L)

    /** The generation of the head [prefix] starts, null when it is not one of this vault. */
    private fun headGeneration(prefix: ByteArray): Long? = BackupSetV1.headGenerationOf(prefix, keys.infoKey, keys.vaultId)

    // ---- what is only in the backup (§26.14) ---------------------------------

    /** Whether [hold] is this set, where it is now. */
    private fun isThisSet(hold: BackupHold, setId: ObjectId): Boolean =
        hold.kind == BackupHold.DRIVE && hold.setId == setId && hold.place != null && hold.place.equals(place, ignoreCase = true)

    /** The items of [manifest] that this phone has only in this set, each with the form that is here. */
    fun heldHere(manifest: ManifestV2): List<HeldItem> {
        val setId = manifest.sync?.setId ?: return emptyList()
        return manifest.backupOnly.filter { isThisSet(it, setId) }.flatMap { it.items }
    }

    private fun heldHere(manifest: ManifestV2, setId: ObjectId): Set<ObjectId> =
        manifest.backupOnly.filter { isThisSet(it, setId) }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }

    private fun reliesOn(manifest: ManifestV2, setId: ObjectId): Long = heldHere(manifest, setId).size.toLong()

    /**
     * §26.12's read for a phone with no vault yet: [state] (from [newDevice])
     * reads every device's records onto [base] (empty for a v2 set, the head's
     * items for a v1 set) as one merge, and [local] receives every piece the
     * merged vault names, or, with [FilesOfOthers.LIST_ONLY], none: then what the
     * set has goes on the list. Writes nothing to the set: the caller builds the
     * vault, then calls [announce].
     */
    fun joinPull(state: SyncState, base: SyncShared = SyncShared(emptyList(), emptyList(), null, SyncMeta())): PullResult =
        pull(ManifestV2(generation = 1, items = base.items, albums = base.albums, areaSettings = base.settings, sync = state.copy(meta = base.meta)), emptySet(), joining = true)

    // ---- pull ----------------------------------------------------------------

    /**
     * Reads every other device's new records in §26.6's order and merges them as one merge (§26.8).
     *
     * [asFound] (P35.17): items a repair made of loose files, which know only their id and size. At clock 0 they would tie
     * with a set's entry of the same age, and the repair's time and empty thumbnail could win for every phone. So one the
     * set names goes into the merge as the set's own entry. It is not left out: a delete of it is still seen as one, by
     * the mass-delete guard too. An entry the set has no more, or of another size, changes nothing. What the owner did to it
     * since the repair stays ([LocalRecord.ownersFields]).
     */
    fun pull(manifest: ManifestV2, asFound: Set<ObjectId> = emptySet()): PullResult = pull(manifest, asFound, joining = false)

    private fun pull(manifest: ManifestV2, asFound: Set<ObjectId>, joining: Boolean): PullResult {
        val state = requireNotNull(manifest.sync) { "not attached" }
        val me = state.deviceId
        val at = now()
        val listing = store.list()
        val names = listing.keys.associateWith(SyncNames::parse)

        // 1 and 2. Whether this phone was removed, and every revoke record of every device.
        readRevokes(state, listing.keys)?.let { return it }
        val revoked = revokedNow
        setVersion = if (SyncNames.KEYS in listing) versionOf(store.read(SyncNames.KEYS)) else NO_KEYS

        // 3. Each other device: info, snap if newer, then each next log until one is missing or damaged.
        val devices = names.values.mapNotNull { deviceOf(it) }.distinct().sortedWith(Comparator(Hlc::compareIds))
        val logs = HashMap<ObjectId, MutableSet<Long>>()
        for (parsed in names.values) if (parsed is SyncNames.Log) logs.getOrPut(parsed.device) { HashSet() } += parsed.n
        val seen = HashMap<ObjectId, Long>()
        for (mark in state.seen) seen[mark.deviceId] = mark.upto
        val snapshots = mutableListOf<SyncSnapshot>()
        val changes = mutableListOf<SyncChange>()
        val deletedByShared = HashSet<ObjectId>()
        var heardAll = true
        infos = HashMap()
        ownInfo = null
        ownSeen = OwnSeen(0, null, relying = false)
        try {
            for (device in devices) {
                if (SyncNames.info(device) in listing) {
                    // Read outside the runCatching: without its number a head of this very set would look like an older app's.
                    val bytes = store.read(SyncNames.info(device))
                    runCatching { DeviceRecordV1.openInfo(bytes, keys.syncKey, keys.vaultId, keys.area, device) }.getOrNull()?.let { (n, info) ->
                        infos[device] = info
                        if (device == me) ownInfo = n to info
                    }
                }
                if (device == me) {
                    if (SyncNames.seen(me) in listing) {
                        readOwnSeen(me)
                    }
                    continue
                }
                val cap = revoked[device] ?: Long.MAX_VALUE
                val have = logs[device].orEmpty()
                var merged = seen[device] ?: 0L
                if (SyncNames.snap(device) in listing) {
                    // A network failure here ends the sync: going on to the logs would mark this device as read and
                    // skip its first snapshot for good.
                    val bytes = store.read(SyncNames.snap(device))
                    val opened = runCatching { DeviceRecordV1.openSnapshot(bytes, keys.syncKey, keys.vaultId, keys.area, device) }.getOrNull()
                    if (opened == null && device !in revokedHere) heardAll = false
                    if (opened == null && device !in seen) continue // damaged: nothing of it until its next snapshot
                    if (opened != null) {
                        val (n, snapshot) = opened
                        // No mark yet: nothing was merged from it, so its first snapshot (`n` 0, §26.11) counts:
                        // it is the only record of what that phone held when it joined the set.
                        if ((device !in seen || n > merged) && n <= cap) {
                            snapshots += snapshot
                            if (device in sharedWith) deletedByShared += snapshot.deletes
                            merged = n
                            seen[device] = n
                        } else {
                            snapshot.close()
                            if (n > cap && device !in revokedHere) heardAll = false
                        }
                    }
                } else if (device !in seen) {
                    if (have.isNotEmpty() && device !in revokedHere) heardAll = false
                    continue // still joining: its first snapshot comes before its changes count
                }
                while (merged < cap && (merged + 1) in have) {
                    val n = merged + 1
                    // A network failure ends the sync here too: another phone's change to an item this one adds would be read
                    // without the item, and never again.
                    val bytes = store.read(SyncNames.log(device, n))
                    val change = runCatching { DeviceRecordV1.openChange(bytes, keys.syncKey, keys.vaultId, keys.area, device, n) }.getOrNull()
                    if (change == null || SyncMerge.isDamaged(change, at)) break
                    changes += change
                    if (device in sharedWith) deletedByShared += change.deletes
                    merged = n
                }
                if (device !in revokedHere && have.any { it > merged }) heardAll = false // the next one is damaged, or not there, or waits for the owner's answer (§26.7)
                if (merged > (seen[device] ?: 0L)) seen[device] = merged
            }

            // 4. An older app's head (§26.11): compared with the highest generation any v2 device recorded.
            pulledOldAppHead = null
            pulledHead = null
            headOnlyOlderApps = false
            if (SyncNames.HEAD in listing) {
                // §26.10.1: a head that no v2 device says it writes is an older app's, whatever its generation.
                headOnlyOlderApps = infos.none { it.key !in revokedHere && it.value.headGeneration > 0 }
                if (neverHasHead) {
                    // §26.2: it is to go, but only once what it names is in the records: then a phone's info says so, one removed
                    // since too. Else it is this phone's own, or the one it joins from, or it is not known what it holds. A failure of
                    // the network ends the sync: this phone's `info` must name the head it takes in before `keys` are there.
                    val g = headGeneration(headPrefix())
                    pulledHead = g
                    val recorded = maxOf(infos.values.maxOfOrNull { it.headGeneration } ?: 0L, ownHead)
                    // A set with no `keys` that this phone was in before any other: only its own app of before can have written there.
                    val own = setVersion == NO_KEYS && (state.nextN == 1L || state.isNew) && !joining && infos.isEmpty()
                    if (g != null && g > recorded && !own) pulledOldAppHead = g
                } else {
                    val recorded = infos.filterKeys { it !in revokedHere }.values.maxOfOrNull { it.headGeneration } ?: 0L
                    if (recorded > 0) {
                        val g = runCatching { headPrefix() }.getOrNull()?.let(::headGeneration)
                        pulledHead = g
                        if (g != null && g > recorded) pulledOldAppHead = g
                    }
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
            val theirs = if (known.isEmpty()) emptyMap() else {
                val rest = SyncShared(manifest.items.filter { it.id !in known }, manifest.albums, manifest.areaSettings, state.meta)
                // One that was deleted for good is taken from what is left of it there: "Keep" brings it back with its name and date.
                val there = SyncMerge.applyAll(rest, snapshots, changes, at, guard = false, purges = false).shared
                // Another phone may know no more of it than this one, for its index was lost too. The clocks settle that, or the two could end with each other's entry.
                there.items.filter { i ->
                    val clock = there.meta.item(i.id)?.clockOf(ItemFields.ID) ?: 0L
                    i.id in known && i.looksFound && clock < Hlc.UNHEARD_BELOW && (clock > 0L || LocalRecord.ownersFields(i, null).isEmpty())
                }.forEach { known -= it.id }
                there.items.filter { it.id in known }.associateBy { it.id }
            }
            // §26.10: a repair also finds the smaller copy of a photo as a file of its own. If the photo was deleted since, the copy would stay as a picture with no name, and nobody
            // would be asked. So the photo goes into the merge in its place, as the set knew it and read from that file, and its delete waits as that of any found item.
            val deletedPhotos = if (joining || state.seen.isNotEmpty()) emptyMap() else deletedPhotosOfCopies(manifest, state, snapshots, changes, namedByOthers, at)
            val asCopies = deletedPhotos.keys
            val asFiles = if (deletedPhotos.isEmpty()) manifest.items else manifest.items.map { deletedPhotos[it.id]?.first ?: it }
            val items = if (known.isEmpty()) asFiles else asFiles.map { mine ->
                theirs[mine.id]?.takeIf { it.plaintextSize == mine.plaintextSize }?.let { entry ->
                    LocalRecord.ownersFields(mine, state.meta.item(mine.id)).fold(entry.copy(deletedAt = 0, albumIds = mine.albumIds)) { i, field -> ItemFields.take(i, mine, field) }
                } ?: mine
            }
            // What was said of these on another account, or waits to be said, was as the repair left them. It gives way to the set's entry on every phone (§26.8), and
            // here it leaves no clock, or it would win over what the set has from before sync. Nor does a preview that the grid made anew count for a change of the
            // owner's: it would win over a delete.
            val saidBefore = state.pending?.ops.orEmpty()
            val said = if (known.isEmpty() && asCopies.isEmpty()) saidBefore else saidBefore.mapNotNull { op ->
                when {
                    op.targetItem in asCopies -> null
                    op.targetItem !in known -> op
                    op.kind == SyncOp.SET_FIELDS && op.fields == listOf(ItemFields.THUMB_ID) -> null
                    else -> op
                }
            }
            // By the ops themselves: two that differ only in what they say of the item count as equal.
            val saidAnew = said.size != saidBefore.size || said.indices.any { said[it] !== saidBefore[it] }
            val meta = if (known.isEmpty() && asCopies.isEmpty()) state.meta else state.meta.copy(
                items = state.meta.items.filter { it.id !in asCopies }.map { m ->
                    if (m.id !in known) return@map m
                    val copy = m.driveCopy?.let { m.clocks.firstOrNull { c -> c.field == ItemFields.DRIVE_COPY_CLOCK }?.clock ?: m.clockOf(ItemFields.ID) }
                    m.copy(clocks = m.clocks.filter { it.field != ItemFields.THUMB_ID && it.field != ItemFields.DRIVE_COPY_CLOCK && it.clock >= Hlc.UNHEARD_BELOW } +
                        listOfNotNull(copy?.takeIf { it > 0 }?.let { FieldClock(ItemFields.DRIVE_COPY_CLOCK, it) }))
                } + deletedPhotos.values.map { (photo, copy) -> ItemMeta(photo.id, driveCopy = copy) },
            )
            val base = restoredAnew(SyncShared(items, manifest.albums, manifest.areaSettings, meta), state, snapshots, changes, listing.keys, at)
            // §26.8: the first merge of a phone whose index was lost, or the first on another account since. Its owner may have been asked about any delete of what the
            // repair found, with the answer still to come, and only that index knew. However few they are now, they wait for the answer. Not an entry of the
            // unlock history, which nobody sees.
            val hidden = items.filter { it.isHistoryItem }.mapTo(HashSet()) { it.id }
            val ask = when {
                joining -> emptySet()
                // The first merge missed something, and what it did hear took the place of what the repair found: it may be about anything here.
                state.asksFirst -> items.mapNotNullTo(HashSet()) { i -> i.id.takeIf { it !in hidden } }
                state.seen.isNotEmpty() -> emptySet()
                else -> manifest.items.filter { it.isFromLooseFile && it.id !in hidden }.mapTo(HashSet()) { deletedPhotos[it.id]?.first?.id ?: it.id }
            }
            val newHere = if (joining) emptySet() else newToAccount(manifest, state, deletedByShared, listing.keys)
            val r = SyncMerge.applyAll(
                base, snapshots, changes, at, guard = true, waiting = state.heldDeletes,
                ask = if (joining) ask else ask + newHere + deletedByRemoved(base, snapshots, changes, listing.keys),
            )
            var shared = r.shared
            var clock = maxOf(state.clock, r.highestClock)
            var pending = if (saidAnew) SyncChange(said) else state.pending
            if (r.revived.isNotEmpty()) {
                val ops = SyncMerge.reviveOps(r.revived, shared)
                clock = maxOf(clock, ops.maxOfOrNull { it.clock } ?: 0L)
                shared = SyncMerge.applyChange(shared, SyncChange(ops), at, guard = false).shared
                pending = SyncChange(pending?.ops.orEmpty() + ops)
            }
            val others = deviceFolders(listing.keys) - me - revokedHere
            val allKnow = others.all { infos[it]?.knowsBackupOnly == true }
            // §26.8: an app from before §26.14 lets the later clock win, so it has to hear of a restore at one. (No app has one rule without the other.)
            val told = if (joining) emptyList() else SyncMerge.tellOps(r.overruled, shared, olderApps = !allKnow, but = r.revived)
            if (told.isNotEmpty()) {
                clock = maxOf(clock, told.maxOf { it.clock })
                shared = SyncMerge.applyChange(shared, SyncChange(told), at, guard = false).shared
                pending = SyncChange(pending?.ops.orEmpty() + told)
            }
            val held = when {
                r.held == null -> state.heldDeletes
                state.heldDeletes == null -> r.held
                else -> SyncChange(state.heldDeletes.ops + r.held.ops)
            }
            val newSeen = seen.entries.map { SyncMark(it.key, it.value) }.sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }
            val newRevoked = revoked.entries.map { SyncMark(it.key, it.value) }.sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }

            // 6. Download what the merged vault names and this phone lacks, before the caller commits it. §8.4: the file of an
            // item on the list is away on purpose and stays so; the listing at hand says for free whether this set holds it.
            // Step 2 ([filesOfOthers]): one that is on no list goes on it instead, which destroys nothing and so needs no proof (§8.4).
            val listed = manifest.backupOnly.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
            val heldBefore = manifest.backupOnly.filter { isThisSet(it, state.setId) }.flatMap { it.items }.associateBy { it.id }
            val found = LinkedHashMap<ObjectId, HeldItem>()
            val notThere = HashSet<ObjectId>()
            val notYet = LinkedHashSet<ObjectId>()
            val fetches = filesOfOthers == FilesOfOthers.FETCH
            fun comes(item: ItemV2, size: Long?): Boolean = fetches || filesOfOthers == FilesOfOthers.LIST &&
                (place == null || size != null && (size <= smallUpTo || item.mediaType == ItemV2.MEDIA_NOTE || item.isHistoryItem))
            // The smaller copies as the index had them: one that is here may be all that this phone has of a photo whose record names
            // another form by now. Such a photo never goes on the list by this: its file would be swept, and nothing was proven (§26.14).
            val copiesBefore = if (fetches) emptyMap() else state.meta.items.mapNotNull { m -> m.driveCopy?.let { m.id to it.id } }.toMap()
            var received = 0
            val missing = mutableListOf<ObjectId>()
            val metaById = shared.meta.items.associateBy { it.id }
            val absent = state.contentAbsent.toMutableSet()
            for (item in shared.items) {
                if (item.pendingFold != null) continue
                val copy = metaById[item.id]?.driveCopy
                val wanted = mutableListOf<String>()
                val original = SyncNames.blob(item.id)
                if (item.id in listed) {
                    if (!local.has(original) && place != null) {
                        fun whole(piece: ObjectId, size: Long) = listing[SyncNames.blob(piece)] == ContainerV2.containerSize(ItemKind.BLOB, size)
                        val before = heldBefore[item.id]
                        when {
                            // The record names the original, and it is there: a smaller copy that is there as well is not the one to fetch.
                            before?.copy != null && copy == null && whole(item.id, item.plaintextSize) -> found[item.id] = HeldItem(item.id, null)
                            before != null && whole(before.copy?.id ?: item.id, before.copy?.plaintextSize ?: item.plaintextSize) -> {}
                            whole(copy?.id ?: item.id, copy?.plaintextSize ?: item.plaintextSize) -> found[item.id] = HeldItem(item.id, copy)
                            before != null -> notThere += item.id
                        }
                    }
                } else if (!local.has(original)) {
                    if (copy != null) absent += item.id
                    val name = SyncNames.blob(copy?.id ?: item.id)
                    val size = listing[name]
                    val had = copiesBefore[item.id]?.let { local.has(SyncNames.blob(it)) } == true
                    when {
                        comes(item, size) || had && size != null && filesOfOthers == FilesOfOthers.LIST -> wanted += name
                        local.has(name) || had -> {}
                        place != null && size == ContainerV2.containerSize(ItemKind.BLOB, copy?.plaintextSize ?: item.plaintextSize) -> found[item.id] = HeldItem(item.id, copy)
                        else -> notYet += item.id
                    }
                }
                if (filesOfOthers != FilesOfOthers.LIST_ONLY) SyncNames.thumb(item.thumbId).let { if (!later(it)) wanted += it }
                var gap = false
                val instead = !fetches && copiesBefore[item.id]?.let { local.has(SyncNames.blob(it)) } == true
                for (name in wanted) {
                    if (local.has(name)) continue
                    val size = listing[name]
                    if (size == null || name in bad) { gap = true; continue }
                    if (instead && name.endsWith(".blob")) {
                        // The smaller copy that is here may be the only good file there is.
                        val content = copy?.plaintextSize ?: item.plaintextSize
                        // One of another length need not come at all.
                        if (size == ContainerV2.containerSize(ItemKind.BLOB, content) &&
                            local.receiveInstead(name, size, copy?.id ?: item.id, content, store.fingerprint(name)) { from, to -> store.readRange(name, from, to) }
                        ) received++
                        else { bad += name; gap = true }
                        continue
                    }
                    local.receive(name, size) { from, to -> store.readRange(name, from, to) }
                    received++
                }
                // §26.10: only the copy is here no longer, or this phone went on naming a copy that may be nowhere.
                if (item.id in absent && copy == null && local.has(original)) absent -= item.id
                if (gap) missing += item.id
            }
            // Step 4, for a sync that downloads: nothing of this phone is in the set yet, as after a change of account or after it joined again. What it lists here may
            // be gone since (seed 781860355), and once it has said its changes here it would never look again. So also while a big delete waits for the owner's answer:
            // with no file anywhere, "Keep" has nothing to keep.
            val noPlaceYet = !joining && hasNothing(me, listing.keys)
            val comesBack = fetches && noPlaceYet
            // §26.8: an item that a purge would have taken but for a change only this phone knows, and whose file is nowhere, goes after all.
            val maybeNowhere = if (joining || held != null && !comesBack || !heardAll || pulledOldAppHead != null) emptyMap()
                else deletedWithNoFile(manifest, shared, state, pending, copiesBefore, notThere + notYet, listing.keys, comesBack)
            val proven = maybeNowhere.filterTo(HashMap()) { (id, names) -> provenNowhere[id]?.containsAll(names) == true }.keys
            // Another backup may have it still, by the list: then only what the list says of this one goes. Else each account would keep what the other lost.
            val notHere = manifest.backupOnly.filter { !isThisSet(it, state.setId) }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }.apply { retainAll(proven) }
            val nowhere = proven - notHere
            var tookChanges = saidAnew
            if (nowhere.isNotEmpty()) {
                shared = SyncShared(shared.items.filter { it.id !in nowhere }, shared.albums, shared.settings, shared.meta.copy(items = shared.meta.items.filter { it.id !in nowhere }))
                clock = Hlc.next(clock, at)
                // Said later, any of these would bring the entry back on every phone, with no file. A purge only says again what the tombstone says.
                val left = pending?.ops.orEmpty().filter { it.targetItem == null || it.targetItem !in nowhere || it.kind == SyncOp.PURGE }
                tookChanges = tookChanges || left.size != pending?.ops.orEmpty().size
                pending = SyncChange(left)
            }
            val live = shared.items.mapTo(HashSet()) { it.id }
            // §26.6: this phone was in the set and nothing of it is there: somebody deleted the set, or it is another account's. A record
            // that this index does not count yet may have gone with it, and others may have read it: its number is not used again.
            // Not before a first push over a v1 set, whose head is known for this phone's own by the number ([own]).
            val gone = noPlaceYet && state.hasSynced &&
                !(state.nextN == 1L && setVersion == NO_KEYS && SyncNames.HEAD in listing)
            // §26.7: another phone removed one. What this phone heard of it may be in no record that still counts, as when it wrote a snapshot past what counts and took its older
            // records away. So this phone says all it knows once: the number that no record has makes its next push write a snapshot (P35.14), as after a removal of its own.
            // A job may have sent a record under this phone's next number, which this index does not count yet: past that one too, or the numbers would have no gap.
            val heardOfARemoval = !joining && state.hasSynced && revoked.keys.any { state.revokedAfter(it) == null }
            val newState = state.copy(
                // A sealed record that no job has sent knows the waiting changes by how many they are: under a new number it counts none of them.
                nextN = if (gone) state.nextN + NUMBERS_SKIPPED else if (heardOfARemoval) maxOf(state.nextN, (ownLogs(me, listing.keys).maxOrNull() ?: 0L) + 1) + 1
                    else if (tookChanges) state.nextN + 1 else state.nextN,
                seen = newSeen,
                revoked = newRevoked,
                heldDeletes = held,
                clock = clock,
                meta = shared.meta,
                contentAbsent = absent.filter { it in live }.sortedWith(Hlc::compareIds),
                pending = pending?.takeIf { it.ops.isNotEmpty() },
                removals = withoutThoseOfOthers(manifest, state, shared.meta, changes),
                // §26.10.1: AVIF copies only while every other device still in the set says it reads them, and no
                // older app keeps the head. An `info` this read could not open counts as an older app's.
                // One that was removed on another account alone is still in this set (§26.7), so it is asked too.
                avifCopies = pulledOldAppHead == null && !headOnlyOlderApps && devices.all { d -> d == me || d in revokedHere || infos[d]?.readsAvif == true },
                asksFirst = (ask + newHere).isNotEmpty() && !heardAll,
            )
            val views = (devices + me).distinct().sortedWith(Comparator(Hlc::compareIds)).map { d ->
                DeviceView(d, infos[d], d in revokedHere, if (d == me) newState.nextN - 1 else seen[d] ?: 0L, d == me)
            }
            return PullResult.Merged(
                shared, newState, r.held, views, missing, received, r.dropped, pulledOldAppHead, namedByOthers,
                backupOnly = withFound(manifest.backupOnly, state.setId, found).let { holds ->
                    if (proven.isEmpty()) holds else holds.map { h -> h.copy(items = h.items.filter { it.id !in nowhere && !(it.id in notHere && isThisSet(h, state.setId)) }) }
                },
                missingFromBackup = notThere - proven,
                allKnowBackupOnly = allKnow, heardAll = heardAll, notHereYet = notYet - nowhere,
                maybeNowhere = maybeNowhere - nowhere, nowhere = nowhere,
                askAbout = views.filter { !it.isThisPhone && it.id in revoked && !it.revoked },
            )
        } finally {
            snapshots.forEach { it.close() }
        }
    }

    /**
     * §26.8: [base], in which a restore that waits here to be sent counts as made after every purge of that item in what was read. No phone has heard of it, so
     * whoever wrote the purge had the item in Recently deleted, at whatever clock. A restore of which a later delete was read is over, and counts for nothing here.
     * Nor while a record that a job sent is not counted yet: then somebody may have heard of the restore.
     */
    private fun restoredAnew(base: SyncShared, state: SyncState, snapshots: List<SyncSnapshot>, changes: List<SyncChange>, names: Set<String>, nowMs: Long): SyncShared {
        val here = base.items.filter { it.deletedAt == 0L && it.pendingFold == null }.mapTo(HashSet()) { it.id }
        val restored = state.pending?.ops.orEmpty()
            .filter { it.kind == SyncOp.SET_FIELDS && ItemFields.DELETED_AT in it.fields && it.item!!.deletedAt == 0L && it.targetItem in here }
            .groupBy({ it.targetItem!! }, { it.clock }).mapValues { (_, clocks) -> clocks.max() }
        if (restored.isEmpty() || names.any { n -> (SyncNames.parse(n) as? SyncNames.Log)?.let { it.device == state.deviceId && it.n >= state.nextN } == true }) return base
        val purges = HashMap<ObjectId, Long>()
        fun purged(id: ObjectId, clock: Long) { if (id in restored && !Hlc.isTooFarAhead(clock, nowMs)) purges[id] = maxOf(purges[id] ?: 0L, clock) }
        for (s in snapshots) for (gone in s.meta.purged) purged(gone.id, gone.clock)
        for (c in changes) for (op in c.ops) if (op.kind == SyncOp.PURGE) purged(op.targetItem!!, op.clock)
        val beaten = purges.filter { (id, clock) -> clock >= restored.getValue(id) }
        if (beaten.isEmpty()) return base
        val without = SyncMerge.applyAll(base, snapshots, changes, nowMs, guard = false, purges = false).shared.items.filter { it.deletedAt == 0L }.mapTo(HashSet()) { it.id }
        return SyncShared(base.items, base.albums, base.settings, base.meta.copy(items = base.meta.items.map { m ->
            val clock = beaten[m.id]?.takeIf { m.id in without } ?: return@map m
            val anew = Hlc.next(maxOf(state.clock, clock), nowMs)
            m.copy(clocks = (m.clocks.filter { it.field != ItemFields.DELETED_AT } + FieldClock(ItemFields.DELETED_AT, anew)).sortedBy { it.field })
        }))
    }

    /**
     * The found photos of [manifest] that are the smaller copy of a photo which the set knows and which was deleted on another phone, each with that photo, as it was before
     * its delete, and the copy's name. Not one whose photo is here itself, or whose id anybody uses as an item. Of a photo that only a tombstone is left of nothing is known.
     */
    private fun deletedPhotosOfCopies(
        manifest: ManifestV2, state: SyncState, snapshots: List<SyncSnapshot>, changes: List<SyncChange>, named: Set<ObjectId>, at: Long,
    ): Map<ObjectId, Pair<ItemV2, DriveCopy>> {
        val loose = manifest.items.filter { it.id !in named && it.isFoundPhoto(state.meta.item(it.id)) && local.has(SyncNames.blob(it.id)) }.associateBy { it.id }
        if (loose.isEmpty()) return emptyMap()
        val here = manifest.items.mapTo(HashSet()) { it.id }
        val none = SyncShared(emptyList(), emptyList(), null, SyncMeta())
        val before = SyncMerge.applyAll(none, snapshots, changes, at, guard = false, purges = false).shared
        val after = SyncMerge.applyAll(none, snapshots, changes, at, guard = false).shared.items.filter { it.deletedAt == 0L }.mapTo(HashSet()) { it.id }
        val used = manifest.items.flatMapTo(HashSet()) { it.linkedIds }
        manifest.albums.mapNotNullTo(used) { it.coverItemId }
        val out = HashMap<ObjectId, Pair<ItemV2, DriveCopy>>()
        for (photo in before.items) {
            if (photo.id in after || photo.id in here || photo.mediaType != ItemV2.MEDIA_PHOTO) continue
            val copy = before.meta.item(photo.id)?.driveCopy ?: continue
            if (copy.id !in used && loose[copy.id]?.plaintextSize == copy.plaintextSize) out[copy.id] = photo.copy(deletedAt = 0, albumIds = emptyList()) to copy
        }
        return out
    }

    /**
     * §26.8, "its file is nowhere": those of [ids], which are not on this phone and not whole on the set, that the index has a purge of and that are here only for
     * changes that still wait in [pending]; each with every name that its file may have. Only by what is at hand: [askIfNowhere] asks the set. None
     *
     * - in a sync that downloads the files of others, as before step 2, but for one that finds nothing of this phone in the set ([comesBack]);
     * - from lists that a job fetched, since nobody can be asked then;
     * - while a record of this phone is on the set that the index does not know yet: a job may have told of the change;
     * - while this phone has no place in the set, which may have been deleted, or be filling up again, but for the same [comesBack].
     *
     * Of one that another backup has by the list only this set's entry goes. Not one of which any file is on this phone, in whatever place, or in [listing] at whatever length.
     */
    private fun deletedWithNoFile(
        manifest: ManifestV2, shared: SyncShared, state: SyncState, pending: SyncChange?, copiesBefore: Map<ObjectId, ObjectId>, ids: Set<ObjectId>, listing: Set<String>,
        comesBack: Boolean,
    ): Map<ObjectId, Set<String>> {
        if (filesOfOthers != FilesOfOthers.LIST && !comesBack || place == null || ids.isEmpty() || pending == null || shared.meta.purged.isEmpty()) return emptyMap()
        val me = state.deviceId
        if (!comesBack && (SyncNames.info(me) !in listing || SyncNames.snap(me) !in listing || ownLogs(me, listing).any { it >= state.nextN })) return emptyMap()
        val purged = shared.meta.purged.associate { it.id to it.clock }
        val waiting = pending.ops.filter { it.targetItem in ids }.groupBy { it.targetItem }
        val out = HashMap<ObjectId, Set<String>>()
        for (id in ids) {
            val purge = purged[id] ?: continue
            val meta = shared.meta.item(id) ?: continue
            val ops = waiting[id] ?: continue
            if (!isOnlyHereSince(purge, meta, ops)) continue
            val forms = listOf(id, meta.driveCopy?.id, copiesBefore[id]) + ops.map { it.meta?.driveCopy?.id } +
                manifest.backupOnly.flatMap { h -> h.items.filter { it.id == id }.map { it.copy?.id } }
            val names = forms.filterNotNull().mapTo(HashSet(), SyncNames::blob)
            if (names.none { it in listing || local.has(it) || local.waits(it) }) out[id] = names
        }
        return out
    }

    /** Whether something of an item is later than its [purge], and all that is says one of its waiting changes [ops], field by field. */
    private fun isOnlyHereSince(purge: Long, meta: ItemMeta, ops: List<SyncOp>): Boolean {
        val fields = meta.clocks.filter { it.clock > purge }
        val pairs = meta.albumClocks.filter { it.clock > purge }
        if (fields.isEmpty() && pairs.isEmpty()) return false
        fun whole(clock: Long) = ops.any { it.kind == SyncOp.PUT_ITEM && it.clock == clock }
        return fields.all { f -> whole(f.clock) || ops.any { it.kind == SyncOp.SET_FIELDS && it.clock == f.clock && f.field in it.fields } } &&
            pairs.all { p -> whole(p.clock) || ops.any { (it.kind == SyncOp.ALBUM_ADD || it.kind == SyncOp.ALBUM_REMOVE) && it.clock == p.clock && it.albumId == p.albumId } }
    }

    /**
     * §26.8: makes sure of [first]'s [PullResult.Merged.maybeNowhere], between that pull and the one that is committed, so not under the change lock. An item is
     * nowhere only if no record on the set has it later than its purge, and the set, asked for each name its file may have, has none. What
     * cannot be read or asked is no answer: the item stays, and the next sync asks again.
     */
    fun askIfNowhere(first: PullResult.Merged) {
        provenNowhere = emptyMap()
        if (first.maybeNowhere.isEmpty()) return
        // Step 4: a sync that downloads asks only while this phone has no place in the set, so this time for all of them, or not at all.
        val once = filesOfOthers == FilesOfOthers.FETCH
        val sure = HashMap<ObjectId, Set<String>>()
        try {
            val left = saidByNobody(first)
            for ((id, names) in first.maybeNowhere.entries.filter { it.key in left }.take(if (once) Int.MAX_VALUE else ASKED_AT_ONCE)) {
                // Not [SyncStore.isThere]: Google may answer with an empty first page, and a file that is on the next one is there.
                if (names.none { store.find(it) != null }) sure[id] = names
            }
        } catch (e: DestinationException) {
            // Those it has an answer for are sure; the sync itself finds out whether the set can still be reached.
            if (once) throw e
        }
        provenNowhere = sure
    }

    /**
     * Those of [first]'s [PullResult.Merged.maybeNowhere] that no phone has a later change of than the purge, by all records on the set. This phone's own too: a
     * job may have told of a change that a sync then left waiting, since it had no file to go with. None if any of it cannot be read, nor while a phone that this one has heard of has nothing there: it may be on another account, with the item and its file.
     */
    private fun saidByNobody(first: PullResult.Merged): Set<ObjectId> {
        val names = store.list().keys
        val purged = first.shared.meta.purged.associate { it.id to it.clock }
        val left = first.maybeNowhere.keys.toHashSet()
        fun isLater(id: ObjectId, clock: Long) = clock > (purged[id] ?: 0L)
        for (device in deviceFolders(names) - revokedHere + (first.state.seen.map { it.deviceId } - revokedNow.keys)) {
            if (device == first.state.deviceId && hasNothing(device, names)) continue
            if (SyncNames.snap(device) !in names) return emptySet()
            // As in [pull], read outside the runCatching: a failure of the network is not a damaged record.
            val bytes = store.read(SyncNames.snap(device))
            val (n, snapshot) = runCatching { DeviceRecordV1.openSnapshot(bytes, keys.syncKey, keys.vaultId, keys.area, device) }.getOrNull() ?: return emptySet()
            snapshot.use { s ->
                val there = s.manifest.items.mapTo(HashSet()) { it.id }
                left.removeAll { id -> id in there && s.meta.item(id)?.let { m -> m.clocks.any { isLater(id, it.clock) } || m.albumClocks.any { isLater(id, it.clock) } } == true }
            }
            for (k in ownLogs(device, names).filter { it > n }) {
                val log = store.read(SyncNames.log(device, k))
                val change = runCatching { DeviceRecordV1.openChange(log, keys.syncKey, keys.vaultId, keys.area, device, k) }.getOrNull() ?: return emptySet()
                for (op in change.ops) op.targetItem?.let { if (op.kind != SyncOp.PURGE && isLater(it, op.clock)) left -= it }
            }
        }
        return left
    }

    /**
     * §26.7: the plain hint first, whatever else is there, then every revoke record of every device, into [revokedNow].
     * Not null when this phone was removed.
     */
    private fun readRevokes(state: SyncState, names: Set<String>): PullResult.Revoked? {
        val me = state.deviceId
        if (SyncNames.revoked(me) in names) {
            val by = runCatching { DeviceRecordV1.readRevokedHint(store.read(SyncNames.revoked(me))) }.getOrNull()
            return PullResult.Revoked(by, proven = false)
        }
        val revoked = HashMap<ObjectId, Long>()
        for (mark in state.revoked) revoked[mark.deviceId] = mark.upto
        val here = HashSet<ObjectId>()
        for (name in names) {
            val parsed = SyncNames.parse(name) as? SyncNames.Revoke ?: continue
            // Read outside the runCatching: a network failure ends the sync, only bad bytes are skipped.
            val bytes = store.read(name)
            val r = runCatching { DeviceRecordV1.openRevoke(bytes, keys.syncKey, keys.vaultId, keys.area, parsed.by) }.getOrNull() ?: continue
            if (r.deviceId != parsed.target) continue
            if (r.deviceId == me) return PullResult.Revoked(parsed.by, proven = true)
            revoked[r.deviceId] = minOf(revoked[r.deviceId] ?: Long.MAX_VALUE, r.afterN)
            here += r.deviceId
        }
        revokedNow = revoked
        revokedHere = here
        return null
    }

    /**
     * §26.7: the phones that the owner has to be asked about before this one says or takes in anything here, or removes a file: removed on another account, by
     * [state], and with a folder in this set. Also when this phone has a place here already. Empty for one that was removed itself.
     */
    fun phonesToAskAbout(state: SyncState): List<DeviceView> {
        val me = state.deviceId
        notHereYet = emptySet()
        if (state.revoked.none { it.deviceId != me }) return emptyList()
        val names = store.list().keys
        if (readRevokes(state, names) != null) return emptyList()
        val (there, away) = (revokedNow.keys - revokedHere - me).partition { id -> names.any { SyncNames.deviceFolder(it) == id } }
        notHereYet = away.toSet()
        return there.sortedWith(Hlc::compareIds).map { id ->
            if (filesOfOthers != FilesOfOthers.LIST_ONLY) takeBackHalf(me, id, names)
            val bytes = if (SyncNames.info(id) in names) store.read(SyncNames.info(id)) else null
            val info = bytes?.let { b -> runCatching { DeviceRecordV1.openInfo(b, keys.syncKey, keys.vaultId, keys.area, id).second }.getOrNull() }
            DeviceView(id, info, revoked = false, merged = 0, isThisPhone = false)
        }
    }

    /** §26.7: the phones that the owner said "Share" of since this phone came to this account: what they deleted counts here without another question. */
    var sharedWith: Set<ObjectId> = emptySet()

    /** Phones removed on another account that had nothing here at the last [phonesToAskAbout]: one of them may come while this phone writes ([UntilAsked]). */
    var notHereYet: Set<ObjectId> = emptySet()
        private set

    /** §26.7: "Keep it removed" that got no further than the hint ([revoke]) counts for nothing, so the hint goes. The owner is asked anew. */
    private fun takeBackHalf(me: ObjectId, target: ObjectId, names: Set<String>) {
        val hint = SyncNames.revoked(target)
        if (hint !in names || SyncNames.revoke(me, target) in names) return
        if (runCatching { DeviceRecordV1.readRevokedHint(store.read(hint)) }.getOrNull() == me) store.delete(hint)
    }

    /** §26.7: whatever [me] wrote of a "Keep it removed" that failed, before "Share" or Cancel counts. Throws while the set cannot be reached. */
    fun takeBackKeep(me: ObjectId, target: ObjectId) {
        val names = store.list().keys
        if (SyncNames.revoke(me, target) in names) store.delete(SyncNames.revoke(me, target))
        takeBackHalf(me, target, names - SyncNames.revoke(me, target))
    }

    /**
     * What the phones that were removed here said after the change that still counts of them (§26.7). Nobody takes it in, but it tells what came from there: a
     * delete that another phone had merged before it heard of the removal, or a photo that was put back there after this phone deleted it.
     */
    private class PastCap {
        /** By item: the clock of its last delete there, for good or into Recently deleted. */
        val deletes = HashMap<ObjectId, Long>()

        /** By item: the clock of its last change there that is no delete for good, and the files its entry names. */
        val changes = HashMap<ObjectId, Long>()
        val pieces = HashMap<ObjectId, HashSet<ObjectId>>()

        /** The items of [changes] that a phone names which has files on the set alone (§26.14), or of which that is not known. */
        val relied = HashSet<ObjectId>()

        /** Something of it cannot be read. */
        var unread = false

        fun late(map: HashMap<ObjectId, Long>, id: ObjectId, clock: Long) { map[id] = maxOf(map[id] ?: 0L, clock) }
        fun names(item: ItemV2, copy: ObjectId?) { pieces.getOrPut(item.id) { HashSet() } += listOfNotNull(item.id, item.thumbId, copy) }
    }

    private var pastCap: PastCap? = null

    /** [PastCap] of all phones removed here, by [names]; read once a sync, and only when something hangs on it. */
    private fun pastCap(names: Set<String>): PastCap = pastCap ?: PastCap().also { out ->
        for (device in revokedHere.filter { d -> names.any { SyncNames.deviceFolder(it) == d } }) {
            val cap = revokedNow[device] ?: continue
            val relies = infos[device]?.reliesOn != 0L
            fun changed(id: ObjectId, clock: Long) { out.late(out.changes, id, clock); if (relies) out.relied += id }
            val logs = names.mapNotNull { (SyncNames.parse(it) as? SyncNames.Log)?.takeIf { l -> l.device == device && l.n > cap }?.n }
            val snap = SyncNames.snap(device)
            val upTo = if (snap !in names) 0L else read({ store.readRange(snap, 0, DeviceRecordV1.HEADER_BYTES - 1L) }) { DeviceRecordV1.snapshotNOf(it, device) } ?: run { out.unread = true; 0L }
            if (logs.isEmpty() && upTo <= cap) continue
            if (snap in names) {
                val opened = read({ store.read(snap) }) { DeviceRecordV1.openSnapshot(it, keys.syncKey, keys.vaultId, keys.area, device) }
                if (opened == null) out.unread = true
                opened?.second?.use { s ->
                    for (i in s.manifest.items) {
                        val m = s.meta.item(i.id)
                        out.names(i, m?.driveCopy?.id)
                        if (upTo <= cap) continue
                        if (i.deletedAt != 0L) out.late(out.deletes, i.id, maxOf(m?.clockOf(ItemFields.DELETED_AT) ?: 0L, m?.clockOf(ItemFields.ID) ?: 0L))
                        m?.let { changed(i.id, maxOf(it.clocks.maxOfOrNull { c -> c.clock } ?: 0L, it.albumClocks.maxOfOrNull { c -> c.clock } ?: 0L)) }
                    }
                    if (upTo > cap) for (t in s.meta.purged) out.late(out.deletes, t.id, t.clock)
                }
            }
            for (n in logs.sorted()) {
                val change = read({ store.read(SyncNames.log(device, n)) }) { DeviceRecordV1.openChange(it, keys.syncKey, keys.vaultId, keys.area, device, n) }
                if (change == null) { out.unread = true; continue }
                for (op in change.ops) {
                    val id = op.targetItem ?: continue
                    if (op.isDelete) out.late(out.deletes, id, op.clock)
                    if (op.kind != SyncOp.PURGE) changed(id, op.clock)
                    if (op.kind == SyncOp.PUT_ITEM) out.names(op.item!!, op.meta?.driveCopy?.id)
                }
            }
        }
        pastCap = out
    }

    /** Null for bytes that do not [open]; from lists that a job fetched also for a record that did not come. Else a failure of the network ends the sync. */
    private fun <T : Any> read(bytes: () -> ByteArray, open: (ByteArray) -> T?): T? {
        val read = try {
            bytes()
        } catch (e: DestinationException) {
            if (filesOfOthers == FilesOfOthers.LIST_ONLY) return null else throw e
        }
        return runCatching { open(read) }.getOrNull()
    }

    private val SyncOp.isDelete: Boolean get() = kind == SyncOp.PURGE ||
        item != null && item.deletedAt != 0L && (kind == SyncOp.PUT_ITEM || kind == SyncOp.SET_FIELDS && ItemFields.DELETED_AT in fields)

    /** The items that a record says are deleted, for good or into Recently deleted. */
    private val SyncChange.deletes: List<ObjectId> get() = ops.filter { it.isDelete }.mapNotNull { it.targetItem }
    private val SyncSnapshot.deletes: List<ObjectId> get() = meta.purged.map { it.id } + manifest.items.filter { it.deletedAt != 0L }.map { it.id }

    /**
     * §26.8: on an account that is new to this phone, the items of which every delete waits for the owner. A phone there may have deleted what this one told that
     * account long ago, or was asked about on another. Not for what is on this phone's list alone, with no file to keep, nor what a phone deleted that the owner just
     * said to share with ([exceptFor]).
     */
    private fun newToAccount(manifest: ManifestV2, state: SyncState, exceptFor: Set<ObjectId>, names: Set<String>): Set<ObjectId> {
        if (!state.hasSynced || !hasNothing(state.deviceId, names)) return emptySet()
        val listed = manifest.backupOnly.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
        return manifest.items.filter { it.id !in listed && it.id !in exceptFor && !it.isHistoryItem }.mapTo(HashSet()) { it.id }
    }

    /**
     * §26.7: the items of [mine] whose delete comes in now, by another phone's [snapshots] or [changes], although it was a phone removed here that deleted them,
     * after what counts of it. "Keep it removed" said that nothing of that phone deletes anything here, so the owner is asked about each. When that phone's
     * records cannot be read, about every delete that comes in.
     */
    private fun deletedByRemoved(mine: SyncShared, snapshots: List<SyncSnapshot>, changes: List<SyncChange>, names: Set<String>): Set<ObjectId> {
        if (revokedHere.none { d -> names.any { SyncNames.deviceFolder(it) == d } }) return emptySet()
        val coming = HashSet<ObjectId>()
        for (s in snapshots) coming += s.deletes
        for (c in changes) coming += c.deletes
        val here = mine.items.filter { it.id in coming }
        if (here.isEmpty()) return emptySet()
        val past = pastCap(names)
        return here.filter { i ->
            val said = past.deletes[i.id] ?: return@filter past.unread
            // Put back here since, as by "Keep them": that settled it.
            val m = mine.meta.item(i.id)
            said > maxOf(m?.clockOf(ItemFields.ID) ?: 0L, m?.clockOf(ItemFields.DELETED_AT) ?: 0L)
        }.mapTo(HashSet()) { it.id }
    }

    /**
     * §26.9: the files of [removals] that a phone removed here still counts on: it put the item back after this phone deleted it, nobody took that in, and it has
     * files that are on the set alone, by its own word.
     */
    private fun putBackByRemoved(state: SyncState, removals: List<Removal>, names: Set<String>): Set<ObjectId> {
        if (removals.isEmpty() || revokedHere.none { d -> names.any { SyncNames.deviceFolder(it) == d } }) return emptySet()
        val past = pastCap(names)
        if (past.unread) return removals.mapTo(HashSet()) { it.pieceId }
        val purged = state.meta.purged.associate { it.id to it.clock }
        return past.changes.filter { (id, clock) -> id in past.relied && purged[id].let { it != null && clock > it } && clock >= (past.deletes[id] ?: 0L) }
            .keys.flatMapTo(HashSet()) { past.pieces[it].orEmpty() + it }
    }

    /**
     * §26.9: the removals of [state] without those of an item that came back since this phone deleted it and that another phone
     * then deleted anew: the others have to read that delete, and the phone that made it removes the pieces.
     */
    private fun withoutThoseOfOthers(before: ManifestV2, state: SyncState, merged: SyncMeta, changes: List<SyncChange>): List<Removal> {
        if (state.removals.isEmpty()) return state.removals
        val known = state.meta.purged.associate { it.id to it.clock }
        val anew = merged.purged.filter { t -> known[t.id].let { it != null && it < t.clock } }.mapTo(HashSet()) { it.id }
        if (anew.isEmpty()) return state.removals
        val pieces = anew.toHashSet()
        for (item in before.items) if (item.id in anew) pieces += item.thumbId
        for (m in state.meta.items) if (m.id in anew) m.driveCopy?.let { pieces += it.id }
        for (c in changes) for (op in c.ops) if (op.kind == SyncOp.PUT_ITEM && op.targetItem in anew) {
            op.item?.let { pieces += it.thumbId }
            op.meta?.driveCopy?.let { pieces += it.id }
        }
        return state.removals.filter { it.pieceId !in pieces }
    }

    private fun readOwnSeen(me: ObjectId) {
        val bytes = store.read(SyncNames.seen(me))
        ownSeen = runCatching {
            val (n, marks) = DeviceRecordV1.openSeen(bytes, keys.syncKey, keys.vaultId, keys.area, me)
            OwnSeen(n, marks, DeviceRecordV1.readHead(bytes).version == V2.SYNC_SEEN_RELYING_VERSION)
        }.getOrDefault(OwnSeen(0, null, relying = false))
    }

    /** [holds] with [found] in this set's own, each in place of what it said of the item before. */
    private fun withFound(holds: List<BackupHold>, setId: ObjectId, found: Map<ObjectId, HeldItem>): List<BackupHold> {
        if (found.isEmpty()) return holds
        val i = holds.indexOfFirst { isThisSet(it, setId) }
        if (i < 0) return holds + BackupHold(BackupHold.DRIVE, setId, place, found.values.toList())
        val kept = holds[i].items.map { found[it.id] ?: it }
        val had = kept.mapTo(HashSet()) { it.id }
        return holds.toMutableList().also { it[i] = holds[i].copy(items = kept + found.values.filter { f -> f.id !in had }) }
    }

    /** Whether [me] has nothing on the set but removals that the owner had written there, as "Keep it removed" does before this phone has a place (§26.7). */
    private fun hasNothing(me: ObjectId, names: Set<String>): Boolean = names.none { SyncNames.deviceFolder(it) == me && SyncNames.parse(it) !is SyncNames.Revoke }

    /** Every device with a folder on the set, whatever is in it (§26.9). */
    private fun deviceFolders(names: Set<String>): Set<ObjectId> = names.mapNotNullTo(LinkedHashSet(), SyncNames::deviceFolder)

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
            state.pending?.ops.orEmpty().all { it.targetItem != null && it.targetItem in neverSent } && state.removals.isEmpty()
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

    /** §26.11: the lowest active `device_id` writes the head of a version 2 set. Nobody does in any other (§26.2). */
    private fun keepsHead(me: ObjectId): Boolean = setVersion == V2.SET_KEYS_VERSION && (infos.keys + me).filter { it !in revokedHere }.minWithOrNull(Hlc::compareIds) == me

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
     * P36.18: items whose file is not on this phone and not on the set, gone or in another backup, as the caller found them: nothing that a [push] writes
     * names them, the head included, and each has a change waiting that puts it, which stays.
     */
    var neverSent: Set<ObjectId> = emptySet()

    /**
     * P36.18: what is on the set now, listed afresh, for one or more [push]es that follow. They work from this very map and
     * keep it true, so that a sync in many small steps lists once.
     */
    fun listForPush(): Map<String, Long> = store.list().toMutableMap().also { pushListing = it }

    /** P36.18: whether [me] has no place in the set of the last [listForPush] yet. */
    fun isUnannounced(me: ObjectId): Boolean = pushListing.orEmpty().keys.let { SyncNames.info(me) !in it || SyncNames.snap(me) !in it || SyncNames.KEYS !in it }

    /**
     * Writes this phone's side, after the caller committed [manifest] with
     * [pull]'s result: every piece this phone holds that the set lacks, then
     * the pending commits as the next change record, its `seen`, its `info`,
     * the v1 head if this phone keeps it, a snapshot now and then, and the
     * pieces its purges freed (§26.9). [device] is this phone's name and
     * platform for `info`. [head] seals the v1 head; asked only when this
     * phone keeps it and the one on the set does not stand ([headStands], P35.28).
     *
     * [waiting] (P36.18, §26.10): asked with what is on the set, it names the items whose file may not go up yet: photos with
     * no copy so far. No piece of theirs goes up and nothing written here names them: their changes stay pending, a snapshot
     * leaves them out (the caller sees to it that each has a change waiting that puts it), and the head and the removals wait until none is left.
     *
     * [placeFirst]: a phone with no place in the set takes it before the pieces, with a snapshot of what is there already;
     * the rest ([notOnSet]) follows as changes, which the caller has put in `pending`. From then on a job without keys can go on with them ([com.cairnlabs.core.backup.auto.OutboxRun]).
     */
    fun push(
        manifest: ManifestV2,
        device: SyncDevice,
        head: (() -> HeadToWrite)? = null,
        placeFirst: Boolean = false,
        waiting: (onSet: Map<String, Long>) -> Set<ObjectId> = { emptySet() },
        /** P36.18: before an item's files go up. */
        onUpload: () -> Unit = {},
    ): PushResult {
        var st = requireNotNull(manifest.sync) { "not attached" }
        val me = st.deviceId
        val committedN = st.nextN
        if (pulledOldAppHead != null) return PushResult(st, 0, 0, wroteChange = false, wroteSnapshot = false, removed = 0, stopped = true)
        val at = now()
        val headStands = headStands(st)
        val listing = pushListing ?: store.list().toMutableMap()
        val sent = HashSet<SyncOp>()

        // P36.18: what never goes is left out as what waits is, but the head and the removals do not wait for it.
        val late = waiting(listing) - neverSent
        val never = if (neverSent.isEmpty()) neverSent else manifest.items.filter { it.id in neverSent }.mapTo(HashSet()) { it.id }
        val wait = late + never

        // A record a stopped run wrote before its commit: those ops are out already. P36.19: but not those of an item left out
        // now, whose file has gone since: its change stays, or no snapshot could leave it out ([without]). A number before it may be
        // a snapshot's alone (§26.7, below): written again under that one, or under its own, the others would pass over it.
        for (n in ownLogs(me, listing.keys).filter { it >= st.nextN }.sorted()) {
            val written = runCatching {
                DeviceRecordV1.openChange(store.read(SyncNames.log(me, n)), keys.syncKey, keys.vaultId, keys.area, me, n)
            }.getOrNull()?.ops.orEmpty().filterTo(HashSet()) { it.targetItem == null || it.targetItem !in wait }
            val rest = st.pending?.ops.orEmpty().filter { it !in written }
            sent += written
            // Removals of purges in that record can wait for it; if none is left, every purge was in it or earlier.
            val removals = if (rest.none { it.kind == SyncOp.PURGE }) st.removals.map { if (it.n == 0L) it.copy(n = n) else it } else st.removals
            st = st.copy(nextN = n + 1, pending = SyncChange(rest).takeIf { rest.isNotEmpty() }, removals = removals)
        }

        // §26.7: this phone merged more of a phone than counts since another removed it. What it knows from there is known to nobody
        // else, so its own snapshot tells them, under a number of its own; until then nobody removes a piece ([mergedAll]).
        val told = st.seen.map { m -> revokedNow[m.deviceId]?.let { cap -> if (m.upto > cap) m.copy(upto = cap) else null } ?: m }
        if (told != st.seen) st = st.copy(nextN = st.nextN + 1, seen = told)

        val metaById = st.meta.items.associateBy { it.id }

        /** The index for a snapshot without [out]: each of those has a change waiting that puts it, or nobody would ever learn of it. */
        fun without(out: Set<ObjectId>): ManifestV2 {
            if (out.isEmpty()) return manifest.copy(sync = st)
            val put = st.pending?.ops.orEmpty().mapNotNullTo(HashSet()) { op -> op.targetItem?.takeIf { op.kind == SyncOp.PUT_ITEM } }
            check(put.containsAll(out)) { "an item left out has a change to come" }
            return manifest.copy(
                items = manifest.items.filter { it.id !in out },
                sync = st.copy(meta = st.meta.copy(items = st.meta.items.filter { it.id !in out })),
            )
        }

        fun place(out: Set<ObjectId>) {
            val shown = without(out)
            announce(shown, shown.sync!!, device)
            for (name in listOf(SyncNames.info(me), SyncNames.snap(me), SyncNames.KEYS)) listing[name] = 0
        }

        val unannounced = SyncNames.info(me) !in listing || SyncNames.snap(me) !in listing || SyncNames.KEYS !in listing
        if (unannounced && placeFirst) {
            place(notOnSet(manifest, listing))
        }

        // Pieces first, so every record names only pieces already there.
        var uploaded = 0
        var notHeld = 0
        for (item in manifest.items) {
            if (item.pendingFold != null || item.id in wait) continue
            if (blobOf(item, metaById) !in listing || SyncNames.thumb(item.thumbId) !in listing) onUpload()
            for (name in listOf(blobOf(item, metaById), SyncNames.thumb(item.thumbId))) {
                if (name in listing) continue
                val source = local.open(name)
                if (source == null) { notHeld++; continue }
                source.use { store.upload(name, it); listing[name] = it.size }
                uploaded++
            }
        }

        // This phone's first push to the set, or one that stopped before it was through (§26.11): after the pieces,
        // before any change, so a reader that sees a change also sees the snapshot under it.
        if (unannounced && !placeFirst) place(wait)

        // §27.7: what Smart features read here, as this phone's shards, in an order in which a stop leaves none unnamed.
        val wordsRemoved = words.push(manifest, me, listing).also { uploaded += it.first }.second

        // P35.14: this set lacks changes this phone numbered, as when they went to another Google account in between.
        // Readers stop at the first missing one, so a snapshot that covers them goes first: should this run stop right
        // after it, or before it, the next one still reads right or still sees the gap.
        var wroteSnapshot = false
        if (hasGap(me, st.nextN - 1, listing.keys)) {
            val n = st.nextN - 1
            val shown = without(wait)
            store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(shown, shown.sync!!.meta, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            wroteSnapshot = true
            for (k in ownLogs(me, listing.keys)) if (k < n && k < committedN) { store.delete(SyncNames.log(me, k)); listing.remove(SyncNames.log(me, k)) }
        }

        // The pending commits as one change record, but none about an item that waits: a reader drops for good what it hears
        // of an item it does not know, and the next snapshot takes the record away.
        var wroteChange = false
        val (held, ready) = st.pending?.ops.orEmpty().partition { it.targetItem != null && it.targetItem in wait }
        if (ready.isNotEmpty()) {
            val n = st.nextN
            store.write(SyncNames.log(me, n), DeviceRecordV1.sealChange(SyncChange(ready), keys.syncKey, keys.vaultId, keys.area, me, n, random))
            listing[SyncNames.log(me, n)] = 0
            sent += ready
            st = st.copy(
                nextN = n + 1, pending = SyncChange(held).takeIf { held.isNotEmpty() },
                removals = if (held.none { it.kind == SyncOp.PURGE }) st.removals.map { if (it.n == 0L) it.copy(n = n) else it } else st.removals,
            )
            wroteChange = true
        }

        // seen, when the one on Drive does not say this yet. After the change record: a `put` that keeps an item goes before the
        // mark that lets its files be removed. §26.9: not at all while deletes wait for the owner, whose files must stay there.
        val relies = reliesOn(manifest, st.setId)
        if (st.heldDeletes == null && (ownSeen.marks != st.seen || ownSeen.relying != relies > 0)) writeSeen(me, st.seen, relies > 0, st.clock)

        // The v1 head, by the lowest active device_id (§26.11): its generation goes in info first, so no reader takes it for an older app's.
        val keeper = keepsHead(me)
        val headToWrite = if (keeper && late.isEmpty() && !(headStands && SyncNames.HEAD in listing)) head?.invoke() else null
        val known = ownInfo?.second
        val wantGen = headToWrite?.generation ?: (if (neverHasHead) headTakenIn() else if (keeper || setVersion == UNREADABLE) known?.headGeneration ?: 0L else 0L)
        val infoDue = known == null || known.headGeneration != wantGen || known.name != device.name ||
            at - known.lastSeen > INFO_EVERY_MS || !known.knowsBackupOnly || !known.readsAvif || known.reliesOn != relies || known.deletingAt != 0L
        if (infoDue) writeInfo(me, device, st.clock, wantGen, relies, deletingAt = 0)
        // Not while something left out of the records has a file here that the head may be the only one to name.
        if (wait.none { SyncNames.blob(it) in listing }) removeHead(me, listing)
        if (headToWrite != null) { store.write(SyncNames.HEAD, headToWrite.bytes); listing[SyncNames.HEAD] = 0 }

        // A snapshot once enough logs piled up; then the logs it covers go.
        val ownLogs = ownLogs(me, listing.keys)
        if (ownLogs.size >= SNAP_EVERY) {
            val n = st.nextN - 1
            val shown = without(wait)
            store.write(SyncNames.snap(me), DeviceRecordV1.sealSnapshot(shown, shown.sync!!.meta, keys.syncKey, keys.vaultId, keys.area, me, n, random))
            wroteSnapshot = true
            // Never the newest: should this run stop before its commit, that log tells the next run that `n` is used.
            // Nor one the last commit does not know yet: the next run counts up over those (P35.14).
            for (k in ownLogs) if (k < n && k < committedN) { store.delete(SyncNames.log(me, k)); listing.remove(SyncNames.log(me, k)) }
        }

        // Pieces this phone's purges freed, once every active device has merged the purge (§26.9).
        var removed = 0
        if (late.isEmpty() && st.removals.any { it.n > 0 }) {
            val others = deviceFolders(listing.keys) - me - revokedHere
            var lowest = lowestSeen(st, others, listing.keys)
            val named = namedPieces(manifest.items, metaById)
            // Deleted, brought back and deleted again, a piece waits for the last delete, not the first.
            val last = HashMap<String, Long>()
            for (r in st.removals) last[r.name] = maxOf(last[r.name] ?: 0L, if (r.n == 0L) Long.MAX_VALUE else r.n)
            // A `seen` may be younger than this phone's pull, and so may what its phone wrote before it to keep an item.
            val due = st.removals.filter { last.getValue(it.name) <= lowest && it.name !in named }
            if (due.isNotEmpty() && !mergedAll(st, others)) lowest = 0
            val stays = if (lowest == 0L) emptySet() else putBackByRemoved(st, due, listing.keys)
            val keep = mutableListOf<Removal>()
            for (r in st.removals) {
                when {
                    r.name in named -> Unit // revived since (§26.8): the piece is in use again
                    r.n != 0L && r.n < last.getValue(r.name) -> Unit
                    // Its file may be nowhere else. While that cannot be told, this phone looks again.
                    r.n > 0 && r.n <= lowest && r.pieceId in stays -> if (pastCap?.unread == true) keep += r
                    r.n > 0 && r.n <= lowest -> { store.delete(r.name); listing.remove(r.name); removed++ }
                    else -> keep += r
                }
            }
            st = st.copy(removals = keep)
        }

        return PushResult(st, uploaded, notHeld, wroteChange, wroteSnapshot, removed + wordsRemoved, stopped = false, waiting = late, sent = sent)
    }

    /** §26.9: up to which change of this phone every one of [others] has merged it, by their `seen` on the set. All, when there is none. */
    private fun lowestSeen(state: SyncState, others: Set<ObjectId>, names: Set<String>): Long {
        val me = state.deviceId
        val merged = state.seen.associate { it.deviceId to it.upto }
        var lowest = Long.MAX_VALUE
        for (other in others) {
            val marks = if (SyncNames.seen(other) in names && other in infos) {
                runCatching {
                    DeviceRecordV1.openSeen(store.read(SyncNames.seen(other)), keys.syncKey, keys.vaultId, keys.area, other).second
                }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            // One that merged more of a third phone than this one may have an item back that this one took for gone.
            val knowsMore = marks.any { it.deviceId != me && it.upto > (merged[it.deviceId] ?: -1L) && (it.deviceId in others || it.deviceId in revokedNow) }
            lowest = minOf(lowest, if (knowsMore) 0L else marks.firstOrNull { it.deviceId == me }?.upto ?: 0L)
        }
        return lowest
    }

    /**
     * Step 2, part B: what the last [pull] here, and the [push] after it, say of the set for what the open vault seals for a job ([SetLook]).
     * [state] is what the caller committed; [names], what is on the set. [readsSeen]: the others' `seen` are read too; else nothing counts as
     * covered while there is another phone. Null without [place], and while an older app writes to the set (§26.11).
     */
    fun look(state: SyncState, names: Set<String>, readsSeen: Boolean): SetLook? {
        if (place == null || pulledOldAppHead != null) return null
        val me = state.deviceId
        val others = deviceFolders(names) - me - revokedHere
        return SetLook(
            state.setId, place, ownInfo?.first ?: 0L, ownInfo?.second, ownSeen.n, ownSeen.marks, ownSeen.relying, others,
            stays = runCatching { putBackByRemoved(state, state.removals, names) }.getOrElse { state.removals.mapTo(HashSet()) { it.pieceId } },
            coveredUpTo = if (others.isEmpty()) Long.MAX_VALUE else if (readsSeen) lowestSeen(state, others, names) else 0L,
            ownLogs = ownLogs(me, names).toHashSet(),
        )
    }

    /**
     * §26.9: lists the set again; true when it has no record or snapshot of another phone that [state] has not merged, and no
     * phone that is not one of [others]. What cannot be told counts as not merged.
     */
    private fun mergedAll(state: SyncState, others: Set<ObjectId>): Boolean {
        val names = store.list().keys
        val me = state.deviceId
        if (SyncNames.revoked(me) in names || (deviceFolders(names) - me - revokedHere - others).isNotEmpty()) return false
        val merged = state.seen.associate { it.deviceId to it.upto }
        for (name in names) {
            val parsed = SyncNames.parse(name)
            if (parsed is SyncNames.Log && parsed.device != me && parsed.n > (merged[parsed.device] ?: -1L) && parsed.n <= capHere(parsed.device)) return false
        }
        for (other in others) {
            if (SyncNames.snap(other) !in names) return false
            val n = DeviceRecordV1.snapshotNOf(store.readRange(SyncNames.snap(other), 0, DeviceRecordV1.HEADER_BYTES - 1L), other) ?: return false
            if (n > (merged[other] ?: -1L)) return false
        }
        return true
    }

    /** Up to which record [device] has a say in this very set: a removal on another account takes none of it away here before the owner's answer (§26.7). */
    private fun capHere(device: ObjectId): Long = revokedNow[device]?.takeIf { device in revokedHere } ?: Long.MAX_VALUE

    private fun writeSeen(me: ObjectId, marks: List<SyncMark>, relying: Boolean, clock: Long) {
        val n = maxOf(ownSeen.n + 1, Hlc.next(clock, now()))
        store.write(SyncNames.seen(me), DeviceRecordV1.sealSeen(marks, keys.syncKey, keys.vaultId, keys.area, me, n, random, relying))
        ownSeen = OwnSeen(n, marks, relying)
    }

    private fun writeInfo(me: ObjectId, device: SyncDevice, clock: Long, headGeneration: Long, relies: Long, deletingAt: Long) {
        val at = now()
        val n = maxOf((ownInfo?.first ?: 0L) + 1, Hlc.next(clock, at))
        val info = SyncDevice(device.name, device.platform, ownInfo?.second?.joinedAt ?: at, at, headGeneration, knowsBackupOnly = true, reliesOn = relies, deletingAt = deletingAt, readsAvif = true)
        store.write(SyncNames.info(me), DeviceRecordV1.sealInfo(info, keys.syncKey, keys.vaultId, keys.area, me, n, random))
        ownInfo = n to info
    }

    // ---- the note (§26.14) -----------------------------------------------------

    /** What the notes on the set say now, and what is on it. */
    private class Notes(val inTheWay: List<InTheWay>, val others: List<DeviceView>, val names: Set<String>)

    /**
     * Lists the set and reads every `info` afresh. A phone whose `info` does not open is in the way of both questions, so it is
     * told of once, here; the rest of [Notes.inTheWay] is about [relying][rely] alone, but for the first two.
     */
    private fun readNotes(state: SyncState): Notes {
        val me = state.deviceId
        val names = store.list().keys
        if (readRevokes(state, names) != null) return Notes(listOf(InTheWay.Removed), emptyList(), names)
        infos = HashMap()
        ownInfo = null
        val unreadable = mutableListOf<ObjectId>()
        for (device in deviceFolders(names).filter { it == me || it !in revokedHere }.sortedWith(Hlc::compareIds)) {
            val bytes = if (SyncNames.info(device) in names) store.read(SyncNames.info(device)) else null
            val opened = bytes?.let { runCatching { DeviceRecordV1.openInfo(it, keys.syncKey, keys.vaultId, keys.area, device) }.getOrNull() }
            if (opened == null) { if (device != me) unreadable += device; continue }
            infos[device] = opened.second
            if (device == me) ownInfo = opened
        }
        if (SyncNames.seen(me) in names) readOwnSeen(me) else ownSeen = OwnSeen(0, null, relying = false)
        setVersion = if (SyncNames.KEYS in names) versionOf(store.read(SyncNames.KEYS)) else NO_KEYS
        val others = infos.filterKeys { it != me }.map { (id, info) -> DeviceView(id, info, revoked = false, merged = 0, isThisPhone = false) }
        // One that said so before it was removed still deletes the set: its job asks nobody.
        val gone = deviceFolders(names).filter { it != me && it in revokedHere && SyncNames.info(it) in names }.sortedWith(Hlc::compareIds).mapNotNull { id ->
            val bytes = store.read(SyncNames.info(id))
            runCatching { DeviceRecordV1.openInfo(bytes, keys.syncKey, keys.vaultId, keys.area, id) }.getOrNull()?.let { DeviceView(id, it.second, revoked = true, merged = 0, isThisPhone = false) }
        }
        return Notes(
            buildList {
                if (ownInfo == null || SyncNames.snap(me) !in names) add(InTheWay.NotInSet)
                if (unreadable.isNotEmpty()) add(InTheWay.PhonesUnreadable(unreadable))
                if (setVersion != V2.SET_KEYS_NO_HEAD_VERSION) add(InTheWay.OldKeys)
                if (SyncNames.HEAD in names) add(InTheWay.OldAppHead)
                others.filterNot { it.info!!.knowsBackupOnly }.takeIf { it.isNotEmpty() }?.let { add(InTheWay.PhonesToUpdate(it)) }
                (others + gone).filter { it.info!!.deletingAt != 0L }.takeIf { it.isNotEmpty() }?.let { add(InTheWay.BeingDeleted(it)) }
            },
            others, names,
        )
    }

    /**
     * §26.14, before content leaves this phone: whether it may rely on the set for [items], which are not on [manifest]'s list
     * yet. The note is written first, for the list as it will be, and the set is read again after it; so this phone and one
     * that is about to delete the set cannot miss each other. A No after the note leaves it, which costs nothing: the next
     * sync puts it right. A failure of the network throws.
     */
    fun rely(manifest: ManifestV2, device: SyncDevice, items: Collection<ObjectId>): NoteAnswer {
        val state = requireNotNull(manifest.sync) { "not attached" }
        if (state.heldDeletes != null) return NoteAnswer.No(listOf(InTheWay.HeldDeletes))
        readNotes(state).inTheWay.takeIf { it.isNotEmpty() }?.let { return NoteAnswer.No(it) }
        val relies = (heldHere(manifest, state.setId) + items).size.toLong()
        val own = ownInfo!!.second
        if (relies > 0 && !ownSeen.relying) writeSeen(state.deviceId, ownSeen.marks.orEmpty(), relying = true, state.clock)
        if (own.reliesOn != relies || !own.knowsBackupOnly || own.deletingAt != 0L) writeInfo(state.deviceId, device, state.clock, own.headGeneration, relies, deletingAt = 0)
        val after = readNotes(state).inTheWay
        return if (after.isEmpty()) NoteAnswer.May else NoteAnswer.No(after)
    }

    /**
     * §26.14, for a phone that joins with its files only on the set: once [announce] has put its note there, the set is read again, as in
     * [rely]. Whether the set stays: no phone is about to delete it, and it has not gone already, files and all. A failure of the network throws.
     */
    fun staysFor(manifest: ManifestV2): Boolean {
        val notes = readNotes(requireNotNull(manifest.sync) { "not attached" })
        if (notes.inTheWay.any { it is InTheWay.BeingDeleted }) return false
        val held = heldHere(manifest)
        return held.isEmpty() || held.any { SyncNames.blob(it.copy?.id ?: it.id) in notes.names }
    }

    /** The phone [me] announced itself and does not join after all: its note must not keep the set from anybody. */
    fun takeBack(me: ObjectId) {
        store.delete(SyncNames.snap(me))
        store.delete(SyncNames.info(me))
    }

    /**
     * §26.14, before the owner's "turn off and delete": says on Drive that this phone is about to delete the set, then reads what
     * the others need. Not while this phone itself has items only there; [safeElsewhere] are those another backup within reach
     * has too. A No takes the note back, if it can; else the next sync does. A failure of the network throws.
     */
    fun announceDelete(manifest: ManifestV2, device: SyncDevice, safeElsewhere: Set<ObjectId> = emptySet()): NoteAnswer {
        val state = requireNotNull(manifest.sync) { "not attached" }
        val own = (heldHere(manifest, state.setId) - safeElsewhere).size
        if (own > 0) return NoteAnswer.No(listOf(InTheWay.OwnItems(own)))
        fun blocks(notes: Notes): List<InTheWay> = notes.inTheWay.filter { it is InTheWay.Removed || it is InTheWay.PhonesUnreadable } +
            listOfNotNull(notes.others.filter { it.info!!.reliesOn > 0 }.takeIf { it.isNotEmpty() }?.let { InTheWay.ReliedOn(it) })
        blocks(readNotes(state)).takeIf { it.isNotEmpty() }?.let { return NoteAnswer.No(it) }
        val known = ownInfo?.second
        val relies = reliesOn(manifest, state.setId)
        writeInfo(state.deviceId, device, state.clock, known?.headGeneration ?: 0L, relies, deletingAt = now())
        val after = blocks(readNotes(state))
        if (after.isEmpty()) return NoteAnswer.May
        if (after.none { it is InTheWay.Removed }) runCatching { writeInfo(state.deviceId, device, state.clock, known?.headGeneration ?: 0L, relies, deletingAt = 0) }
        return NoteAnswer.No(after)
    }

    /** P36.18: the items of [manifest] whose file or thumbnail [onSet] lacks. Not those mid-fold, which no snapshot shows. */
    fun notOnSet(manifest: ManifestV2, onSet: Map<String, Long>): Set<ObjectId> {
        val metaById = manifest.sync?.meta?.items.orEmpty().associateBy { it.id }
        return manifest.items.filter { it.pendingFold == null && (blobOf(it, metaById) !in onSet || SyncNames.thumb(it.thumbId) !in onSet) }.mapTo(HashSet()) { it.id }
    }

    /** §26.10: the piece [item] goes up as. */
    private fun blobOf(item: ItemV2, metaById: Map<ObjectId, com.cairnlabs.core.format.v2.ItemMeta>): String =
        SyncNames.blob(metaById[item.id]?.driveCopy?.id ?: item.id)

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
     *
     * [wholeOrNot], for an answer to a question: the hint goes first, which on its own counts for nothing here ([phonesToAskAbout]), and when the record does not
     * follow, the hint is taken back.
     */
    fun revoke(state: SyncState, target: ObjectId, afterN: Long, reason: Int, wholeOrNot: Boolean = false): SyncState {
        require(target != state.deviceId) { "a phone does not revoke itself" }
        val at = now()
        val clock = Hlc.next(state.clock, at)
        val record = DeviceRecordV1.sealRevoke(SyncRevoke(target, afterN, at, reason), keys.syncKey, keys.vaultId, keys.area, state.deviceId, clock, random)
        fun hint() = store.write(SyncNames.revoked(target), DeviceRecordV1.revokedHint(state.deviceId))
        if (wholeOrNot) hint()
        try {
            store.write(SyncNames.revoke(state.deviceId, target), record)
        } catch (e: Exception) {
            // Offline this fails too; then the next look does it.
            if (wholeOrNot) runCatching { takeBackKeep(state.deviceId, target) }
            throw e
        }
        if (!wholeOrNot) hint()
        val marks = (state.revoked.filter { it.deviceId != target } + SyncMark(target, afterN)).sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }
        return state.copy(revoked = marks, clock = clock)
    }

    companion object {
        /** §27.7: what this phone's `words` record names: text reading's switch and each text shard whose size is known. */
        fun wordsOf(manifest: ManifestV2): SmartState =
            manifest.smart.textForBackup()?.let { t -> t.copy(shards = t.shards.filter { it.containerSize > 0 }) } ?: SmartState()
        /** A snapshot is written once this phone has this many change records in its folder. */
        const val SNAP_EVERY = 64

        /** §26.6: more records than jobs can send between two syncs that end, for a phone that goes on where its records are not known. */
        internal const val NUMBERS_SKIPPED = 1_000L

        /** §26.8: a sync asks the set by name for the files of so many items at the most; the next one goes on. */
        private const val ASKED_AT_ONCE = 25

        /** `info.last_seen` is refreshed at least this often. */
        const val INFO_EVERY_MS = 24L * 60 * 60 * 1000

        /**
         * docs/DESIGN_CLOUD_2.md, part B: a sealed file up to this size comes with the previews. An item is never smaller than 64 KB on
         * Drive, so most notes and journal pages do.
         */
        const val SMALL_FILE_BYTES = 128L * 1024

        /** Of a `head`, a [pull] reads only so much: a job that fetches the lists needs no more of it either. */
        const val HEAD_BYTES_READ = BackupSetV1.GENERATION_PREFIX_BYTES

        /**
         * docs/DESIGN_CLOUD_2.md, part B: of the set's [names], those that a [pull] of the phone [me] reads: `keys`, `head` (its first
         * [HEAD_BYTES_READ] bytes), every revoke, `info` and `seen`, the others' snapshots, and their change records above what it
         * has [read] of each. **The one rule for both sides:** a job without keys fetches these, and the opening merges only when all are there.
         * None for a phone that is [isAlone] in its set: the names say all there is.
         */
        fun recordsToRead(names: Collection<String>, me: ObjectId, read: Map<ObjectId, Long>): Set<String> = if (isAlone(names, me)) emptySet() else names.filterTo(LinkedHashSet()) { name ->
            when (val n = SyncNames.parse(name)) {
                SyncNames.Keys, SyncNames.Head, is SyncNames.Revoke, is SyncNames.Info, is SyncNames.Seen -> true
                is SyncNames.Revoked -> n.device == me
                is SyncNames.Snap -> n.device != me
                is SyncNames.Log -> n.device != me && n.n > (read[n.device] ?: 0L)
                // §27.7: a phone's `words` is read by a sync of the open vault alone, never by the merge of the lists.
                is SyncNames.Piece, is SyncNames.Words, SyncNames.Other -> false
            }
        }

        /**
         * Whether nobody but the phone [me] has a folder in the set of [names], no older app has a `head` there, and nobody says that this
         * phone was removed: then there is nothing to hear.
         */
        fun isAlone(names: Collection<String>, me: ObjectId): Boolean =
            names.none { name -> name == SyncNames.HEAD || name == SyncNames.revoked(me) || SyncNames.deviceFolder(name).let { it != null && it != me } }

        /** §26.14: how many items [manifest] has only in the set [setId] on the account [place]. */
        fun reliesOn(manifest: ManifestV2, setId: ObjectId, place: String): Long =
            manifest.backupOnly.filter { it.kind == BackupHold.DRIVE && it.setId == setId && it.place.equals(place, ignoreCase = true) }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }.size.toLong()

        /** [setVersion] of a set with no `keys` yet, and of one whose `keys` do not open: into that one no head goes, and none is taken out. */
        private const val NO_KEYS = 0
        private const val UNREADABLE = -1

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
