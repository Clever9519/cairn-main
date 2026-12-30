package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.AlbumNotFoundException
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.VaultThumbnails
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SealedIndexRecord
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.wallClockMs

/** What the caller knows about a new item (§8.3). The engine fills in ids, size and `capture_sha256`. */
/** What [UnlockedVaultV2.setFoldedFacts] sets on one item; null keeps the field as it is. */
data class FoldedFacts(val addedAt: Long? = null, val modifiedOnImport: Boolean? = null, val pageCount: Long? = null)

data class NewItemV2(
    val mediaType: Long,
    val mimeType: String,
    val createdAt: Long,
    val addedAt: Long,
    val width: Long = 0,
    val height: Long = 0,
    val durationMs: Long = 0,
    val modifiedOnImport: Boolean = false,
    val caption: String = "",
    val originalName: String = "",
    val deleteAfter: Long = 0,
    val linkedIds: List<ObjectId> = emptyList(),
    val marksMs: List<Long> = emptyList(),
    val title: String = "",
    val preview: String = "",
    val noteKind: Long = 0,
    val journalDay: Int = 0,
    val source: Long = 0,
    val pageCount: Long = 0,
)

/**
 * One new item of [UnlockedVaultV2.addReplacing] (P34.5): its record ([item], with its caption, `delete_after` and
 * links), its thumbnail, the albums or folders it joins, its star, and the originals it **takes over**: an item that
 * links to one of those, and an album whose cover is one (when this item is in that album), point at this one instead.
 * [content] is called once, inside the change: it hands the bytes to its argument, which writes them into the item's
 * container, and may wipe them once that returns.
 */
class NewItemPartV2(
    val item: NewItemV2,
    val content: (write: (ByteSource) -> Unit) -> Unit,
    val thumbnail: ByteArray? = null,
    val albumIds: List<ObjectId> = emptyList(),
    val favourite: Boolean = false,
    val takesOver: Set<ObjectId> = emptySet(),
)

/** An item's content, open for reading. Locking the vault closes it, wiping its content key. */
class OpenedItemV2 internal constructor(
    val reader: ContainerV2Reader,
    private val source: FileSource,
    private val onClose: (OpenedItemV2) -> Unit,
) : AutoCloseable {
    private val guard = UseGuard()
    private var closed = false
    private val closeListeners = ArrayList<() -> Unit>()

    /** Its owner closed it, or a lock, or, step 6, the end of what was arriving: no read works any more. */
    internal val isClosed: Boolean get() = guard.exclusive { closed }

    /**
     * Runs [listener] once when this item closes, by its owner or by the
     * vault's lock (at once if it already has): for anything that keeps
     * plaintext read from it, such as a player's current chunk (P6.4).
     */
    fun addCloseListener(listener: () -> Unit) {
        val now = guard.exclusive {
            if (closed) true else {
                closeListeners += listener
                false
            }
        }
        if (now) listener()
    }

    /** Idempotent. */
    override fun close() {
        val listeners = guard.exclusive {
            if (closed) null else {
                closed = true
                closeListeners.toList().also { closeListeners.clear() }
            }
        } ?: return
        // The key and what was read with it first. [onClose] last: it can move the item's file, and a disk can be slow (step 6).
        try {
            reader.close()
        } finally {
            try {
                source.close()
            } finally {
                for (listener in listeners) runCatching { listener() }
                onClose(this)
            }
        }
    }
}

/**
 * One open area of a v2 vault: its keys are in memory until [lock].
 *
 * Every change follows the spec: an item's containers are written and made
 * durable before the index names them, and the index drops an item before
 * its key region is destroyed (v1 §9, v2 §12). A commit is v1 §7.2's four
 * steps for this area's record (§10.2); **nothing of another area is ever
 * rewritten except by copying it byte for byte**. Changes run one at a time.
 */
class UnlockedVaultV2 internal constructor(
    private val fs: VaultFileSystem,
    internal val paths: PathsV2,
    internal val keys: AreaKeys,
    header: HeaderV2,
    private var committed: Commit,
    manifest: ManifestV2,
    internal val random: (Int) -> ByteArray,
    /** True when a duress slot opened this area (§13). */
    val openedByDuress: Boolean = false,
    /**
     * During the unlock only: reseals the slot that opened this area under
     * the same key, with the given duress flag. A spent duress slot is
     * rewritten with flag 0 this way (§13), since its key exists only then.
     */
    private val resealOpenedSlot: ((duress: Boolean) -> Pair<Int, ByteArray>)? = null,
) : AutoCloseable {

    val area: Int get() = keys.area

    /** P34.6: the wall clock for the sync clock of a recorded commit; tests set their own. */
    internal var syncClock: () -> Long = ::wallClockMs

    /**
     * P35.23: called after a commit that gave this phone something new to tell its set, under the change lock: it must only
     * pass the word on. Holds nothing of the vault for longer than the vault is open.
     */
    @kotlin.concurrent.Volatile
    var onChangeToSend: (() -> Unit)? = null

    /**
     * §27.3: called after a commit that changed which items are in [items]: one was added, restored, filed from the locked
     * inbox or came in a sync, or one left. Under the change lock, as [onChangeToSend]: it must only pass the word on.
     */
    @kotlin.concurrent.Volatile
    var onItemsChanged: (() -> Unit)? = null

    /** P34.6: photos whose Drive copy was not kept (not smaller, or unreadable). P35.26: the sync hands it on to the next unlock. */
    @kotlin.concurrent.Volatile
    internal var driveCopySkipped: SkippedCopies = SkippedCopies()

    /**
     * P36.18: photos still waiting as changes that the last listing of Drive showed there in one form: they go as they are,
     * for a lock and for what makes copies ahead, which see no listing. For this unlock only; a sync has the listing itself.
     */
    @kotlin.concurrent.Volatile
    internal var driveHolds: Set<ObjectId> = emptySet()

    /** §26.14: the items in a folder whose file the last sync since this unlock saw on Drive, with the note on it there. Empty until one ended. */
    @kotlin.concurrent.Volatile
    internal var onDriveForSure: Map<ObjectId, SeenOnDrive> = emptyMap()

    /** §26.14: the set and the account of the last sync that ended since this unlock. What the index calls sent was sent there. */
    @kotlin.concurrent.Volatile
    internal var syncedWith: Pair<ObjectId, String>? = null

    /** §26.8: whether Drive backup is on, for [purgeExpired]. [com.cairnlabs.core.backup.set.BackupSets] says so after the unlock. */
    @kotlin.concurrent.Volatile
    internal var driveBackupIsOn: () -> Boolean = { true }

    /**
     * §26.8: when the listing was made (ms) of the last read of the set that the index took in, if it had all that the other phones had
     * written by then ([com.cairnlabs.core.sync.PullResult.Merged.heardAll]). 0: not all, or none since this unlock.
     */
    @kotlin.concurrent.Volatile
    internal var heardSetAt: Long = 0

    /**
     * Step 2, part B: this opening still has lists to merge that a job fetched while the vault was locked ([waitForLists]). Until they
     * are, neither a timer nor the 30 days delete anything: another phone may have taken the timer off, or the item back.
     */
    @kotlin.concurrent.Volatile
    internal var listsFirst: Boolean = false

    /**
     * §26.7: the owner has not answered yet about a phone removed on another account that is in this set too, as the last look had it, or the one before this
     * unlock. Also before the first look on another account, for a vault that [knowsOfRemoved] phones. While Drive backup is on nothing runs out then, neither a timer nor the 30 days: that phone may have said otherwise.
     */
    @kotlin.concurrent.Volatile
    internal var asksAboutPhone: Boolean = false

    /** §26.7: the phones of which the owner said "Share" since the unlock, on the account that Drive backup is on now ([SetSync.sharedWith][com.cairnlabs.core.sync.SetSync.sharedWith]). */
    @kotlin.concurrent.Volatile
    internal var sharedWith: Set<ObjectId> = emptySet()

    /** §26.7: whether the owner removed another phone, on whatever account. */
    internal val knowsOfRemoved: Boolean get() = activeSync?.let { s -> s.revoked.any { it.deviceId != s.deviceId } } == true

    private val waitsForAnswer: Boolean get() = asksAboutPhone && activeSync != null && driveBackupIsOn()

    /** Step 2, part B: items of other phones whose file is neither here nor on the set, as the last read had it. Heard of, not missing. */
    @kotlin.concurrent.Volatile
    internal var notCome: Set<ObjectId> = emptySet()

    /** Step 2, part B: files here that the last full listing of the set lacks, by their names there. [sealOutbox] sends them again. */
    @kotlin.concurrent.Volatile
    internal var driveLacks: Set<String> = emptySet()

    /**
     * Step 2, part B: what the last sync, or the lists that a job fetched, said of the set, for what a lock seals and clears ([sealNotes]).
     * Null: not known, or not with step 2 ([com.cairnlabs.core.backup.auto.CLOUD_ITEMS]).
     */
    @kotlin.concurrent.Volatile
    internal var setLook: com.cairnlabs.core.sync.SetLook? = null

    /** P36.18: the items still waiting as changes that a record the job sent names already ([goesOnFrom]), for [driveCount]. */
    @kotlin.concurrent.Volatile
    internal var driveNamed: Set<ObjectId> = emptySet()

    /** P36.18: what this phone lacks of what Drive is still to get ([lookForFiles]); null until someone looked. */
    @kotlin.concurrent.Volatile
    internal var driveFiles: DriveFiles? = null

    /**
     * P36.18: the change number the last sealed outbox stood at, and how many of the waiting changes it and those before it
     * hold ([sealOutbox]). Null while that is not known: then the waiting changes only grow at their end.
     */
    @kotlin.concurrent.Volatile
    internal var driveSealed: Pair<Long, Int>? = null

    /** P36.18: the last try to make a Drive copy found too little space on the phone. */
    @kotlin.concurrent.Volatile
    internal var driveCopyNoSpace: Boolean = false

    /** P36.18: the copy that found too little space, by its photo, and its size: it is not made again before that much is there. */
    @kotlin.concurrent.Volatile
    internal var driveCopyNeeds: Pair<ObjectId, Long>? = null

    /** P35.26: held while one photo's Drive copy is made, by a sync or ahead of one, so no photo is made twice. Never by a lock. */
    internal val driveCopyGuard = UseGuard()

    /** P35.27: how many of the other two areas this one accounts for, as [settleAreasHeld] left it; null until it ran. */
    @kotlin.concurrent.Volatile
    internal var areasHeld: Int? = null

    /**
     * This session began with a repair that found no index that opens (§10.4). [com.cairnlabs.core.backup.set.BackupSets] then
     * leaves a folder's set as it is and starts another, since this index does not know what only that set has.
     */
    @kotlin.concurrent.Volatile
    internal var indexWasLost: Boolean = false

    /** P34.6: the file system, for the sync's local pieces. */
    internal val fsForSync: VaultFileSystem get() = fs

    /** §26.14: the files of items that are only in a backup, here to be looked at. */
    internal val viewCopies = ViewCopies(fs, paths, random)
    private val vaultIdBytes = header.vaultId
    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    internal var header: HeaderV2 = header
        private set
    private val changes = UseGuard()
    private val openGuard = UseGuard()
    private val openItems = mutableSetOf<OpenedItemV2>()
    /** Drafts being written, under [openGuard]: [lock] wipes each. */
    private val openDrafts = mutableSetOf<ItemDraftV2>()

    /** What holds a key only while something is being done, under [openGuard]: [untilLock]. */
    private val atWork = ArrayList<AutoCloseable>()

    /**
     * The area's current index. Replaced as a whole on every change. Volatile (P12.3c K1): the backup worker and the
     * lock read it from other threads without the change lock, and must see the latest one.
     */
    @kotlin.concurrent.Volatile
    var manifest: ManifestV2 = manifest
        private set

    val isLocked: Boolean get() = keys.isClosed

    private val context get() = ContainerContext.Vault(vaultIdBytes, area)

    /**
     * What every unlock does once the area is open: `inbox.pub` becomes this
     * area's key (§14.1), then the fold-in (§14.4): cut-short folds finished,
     * waiting captures taken in, `inbox/` emptied.
     */
    internal fun afterUnlock() = change {
        // §13 step 1, the keys first, before anything is shown (W-6). Only "every unlock by the duress
        // slot" does it (§13); an unlock by this area's own secret while the erase is pending repeats
        // step 5 alone (step 6), so it never touches a slot of a decoy this area set up since (P15.2 I1).
        if (duressUnlockDue) Decoys(this, fs).destroyOtherKeys()
        if (openedByDuress && manifest.duressSpent) {
            resealOpenedSlot?.invoke(false)?.let { (index, slot) -> commitHeader(currentHeader().withSlot(index, slot)) }
        }
        writeInboxPub(keys.inbox.publicKey)
        FoldIn(this, fs).run()
        Decoys(this, fs).finishChildStates()
        // §8.4: a free or a fetch that stopped half-way. What cannot be saved now is saved at the next unlock: until then the
        // file is here and is read from here.
        try {
            takeOffWhatIsHere()
        } catch (e: Exception) {
            ensureUnlocked()
        }
        if (manifest.erasePending) Decoys(this, fs).markSpentIfDone()
    }

    /**
     * True when a duress erase has work in this session: an unlock by a duress
     * slot not yet spent (steps 1 and 3), or `erase_pending` (step 5 again, step
     * 6). The session calls [continueDuressErase] for the first, once the
     * gallery is on screen, and builds [eraseList] for either.
     */
    val duressEraseDue: Boolean get() = duressUnlockDue || manifest.erasePending

    /**
     * True for an unlock by a duress slot not yet spent (§13: "every unlock by
     * the duress slot does steps 1 and 3 again"). The other areas belonged to
     * someone else at that moment; with only `erase_pending`, this area may have
     * set up a decoy or a backup set of its own since (P15.2 fix round I1, M2).
     */
    val duressUnlockDue: Boolean get() = openedByDuress && !manifest.duressSpent

    /**
     * True when this session found a decoy setup cut short and undid it (§2).
     * Only a parent can find one. In memory only, and **no screen says it**
     * (Owner, 2026-12-28): it would show that a decoy was begun. The tests of
     * the undoing ask it.
     */
    var decoySetupUndone: Boolean = false
        internal set

    fun decoyNoticeShown() {
        decoySetupUndone = false
    }

    /**
     * How many captures made while locked this session's fold-in took in (§14.4; P17.2, plan E7), a fold a
     * crash had cut short included. Photos says so once ("3 items were added while the vault was locked."),
     * then calls [foldedInNoticeShown]. In memory only, like [decoySetupUndone]; the same in every area.
     */
    var foldedIn: Int = 0
        internal set

    fun foldedInNoticeShown() {
        foldedIn = 0
    }

    /**
     * The ids this session's fold-in took in (P17.3 fix round), for the app's pass after it ([takeFoldedIn]).
     * In memory only, like [foldedIn].
     */
    internal val foldedInIds = ArrayList<ObjectId>()

    /** Hands over, once, the ids of the items this session's fold-in took in (P17.3 fix round). */
    fun takeFoldedIn(): List<ObjectId> = change { foldedInIds.toList().also { foldedInIds.clear() } }

    /**
     * Sets, in **one index commit**, the facts a kind 2 payload cannot carry (P17.3 fix round; spec §6.2 has no
     * `added_at`, `modified_on_import` or page count): for each id, a null keeps what is there. An id that is not
     * an item here (deleted since) is skipped. Nothing is committed when nothing changes. An API addition, not a
     * format change: the fields already exist (§8.3).
     */
    fun setFoldedFacts(facts: Map<ObjectId, FoldedFacts>): Unit = change {
        var changed = false
        val items = manifest.items.map { item ->
            val f = facts[item.id] ?: return@map item
            val addedAt = f.addedAt ?: item.addedAt
            val modified = f.modifiedOnImport ?: item.modifiedOnImport
            val pages = f.pageCount ?: item.pageCount
            if (addedAt == item.addedAt && modified == item.modifiedOnImport && pages == item.pageCount) return@map item
            changed = true
            item.copy(addedAt = addedAt, modifiedOnImport = modified, pageCount = pages)
        }
        if (changed) commitIndex(manifest.copy(generation = manifest.generation + 1, items = items))
    }

    /** §13 step 3, after the gallery is drawn. See [Decoys.eraseIndexStep]. */
    fun continueDuressErase(): Unit = change { Decoys(this, fs).eraseIndexStep() }

    /**
     * §13 step 5: the containers this area cannot open, while an erase is
     * pending. The list holds no key; [EraseList.run] may run after the vault
     * locks, and only once the app has left the screen (V-5).
     */
    fun eraseList(): EraseList = change { Decoys(this, fs).eraseList() }

    internal fun writeInboxPub(publicKey: ByteArray) {
        fs.writeDurably(paths.tmpInboxPub, publicKey)
        fs.rename(paths.tmpInboxPub, paths.inboxPub)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(paths.inboxPub, PathsV2.FIXED_MTIME)
    }

    // ---- Items -----------------------------------------------------------------

    /**
     * Adds an item: its container (padded, §6.3), its thumbnail container (a
     * placeholder when [thumbnail] is null, §7), both folders made durable,
     * then one index commit. `capture_sha256` is computed as it streams in.
     *
     * @param thumbnail at most 65,520 bytes, or null for a placeholder. The caller wipes it.
     */
    fun addItem(item: NewItemV2, content: ByteSource, thumbnail: ByteArray?): ItemV2 = change {
        thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
        val id = ObjectId.random(random)
        val (size, sha) = writeBlob(id, content)
        val entry = describe(id, writeThumbnail(thumbnail), size, sha, item)
        commitIndex(manifest.copy(generation = manifest.generation + 1, items = manifest.items + entry))
        entry
    }

    /**
     * Replaces [oldId] with a new item in one index commit (an edited note is
     * a new container, §9), keeping its albums, favourite, caption and links.
     * The old containers are destroyed only after the commit.
     */
    fun replaceItem(
        oldId: ObjectId,
        item: NewItemV2,
        content: ByteSource,
        thumbnail: ByteArray?,
        /** P18.5: the links the new container carries; null keeps the old one's. Ids not in the vault are dropped. */
        links: List<ObjectId>? = null,
    ): ItemV2 = change {
        val old = itemOrThrow(oldId)
        val id = ObjectId.random(random)
        val (size, sha) = writeBlob(id, content)
        val entry = describe(id, writeThumbnail(thumbnail), size, sha, item).copy(
            albumIds = old.albumIds, favourite = old.favourite, caption = old.caption,
            // P18.9: a note's edit writes a new container and keeps the timer. (A photo's "Replace the original" does not
            // come through here: PhotoEditSaver adds a new item and gives it the timer itself.)
            deleteAfter = old.deleteAfter,
            linkedIds = links?.let { wanted ->
                val known = manifest.items.mapTo(HashSet()) { it.id }
                wanted.filter { it in known && it != oldId }.distinct()
            } ?: old.linkedIds,
        )
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id == oldId) entry else relink(it, oldId, id) },
                albums = manifest.albums.map { if (it.coverItemId == oldId) it.copy(coverItemId = id) else it },
            ),
        )
        forgetCached(oldId)
        if (paths.blob(oldId) !in blobsInUse()) destroy(paths.blob(oldId))
        destroy(paths.thumb(old.thumbId))
        entry
    }

    /**
     * Starts an item whose content arrives over time: see [ItemDraftV2]. No
     * change lock is held while it is written.
     */
    fun beginItem(): ItemDraftV2 {
        ensureUnlocked()
        val id = ObjectId.random(random)
        val tmpPath = paths.tmpBlob(id)
        val sink = fs.openWrite(tmpPath)
        val draft = try {
            val writer = whileUnlocked {
                ContainerV2Writer(sink, ItemKind.BLOB, context, id.toByteArray(), KeyRegionSealer.Wrapped(keys.wrappingKeyFor(ItemKind.BLOB)), random)
            }
            ItemDraftV2(this, id, tmpPath, sink, writer, VaultCrypto.streamingSha256()) { path -> fs.delete(path) }
        } catch (e: Exception) {
            runCatching { sink.close() }
            runCatching { fs.delete(tmpPath) }
            throw e
        }
        openGuard.exclusive {
            // Checked under the guard lock() takes: a draft begun while the
            // vault locks is either wiped by lock() or refused here.
            if (keys.isClosed) {
                draft.dropForLock()
                throw VaultLockedException()
            }
            openDrafts.add(draft)
        }
        return draft
    }

    /** [ItemDraftV2.commit]'s last step, under the change lock: the container into `files/`, the thumbnail, the index. */
    internal fun commitDraft(id: ObjectId, tmpPath: String, size: Long, sha: ByteArray, item: NewItemV2, thumbnail: ByteArray?): ItemV2 = change {
        val finalPath = paths.blob(id)
        fs.rename(tmpPath, finalPath)
        fs.setModifiedTime(finalPath, PathsV2.FIXED_MTIME)
        fs.setModifiedTime(paths.files, PathsV2.FIXED_MTIME)
        val entry = describe(id, writeThumbnail(thumbnail), size, sha, item)
        commitIndex(manifest.copy(generation = manifest.generation + 1, items = manifest.items + entry))
        entry
    }

    internal fun forgetDraft(draft: ItemDraftV2) {
        openGuard.exclusive { openDrafts.remove(draft) }
    }

    private fun relink(item: ItemV2, from: ObjectId, to: ObjectId): ItemV2 =
        if (from in item.linkedIds) item.copy(linkedIds = item.linkedIds.map { if (it == from) to else it }) else item

    /**
     * The items shown anywhere in the app: everything not in Recently deleted (P16.2), **and not the app's own
     * history items** (P17.5, [ItemV2.isHistoryItem]), so they appear in no list, search, count, share or reminder.
     * [manifest] has all of them.
     */
    val items: List<ItemV2> get() = manifest.items.filter { it.deletedAt == 0L && !it.isHistoryItem }

    /** The ids of what [items] gives of [all]. */
    private fun listedIds(all: List<ItemV2>): Set<ObjectId> =
        all.mapNotNullTo(HashSet(all.size * 2)) { it.id.takeIf { _ -> it.deletedAt == 0L && !it.isHistoryItem } }

    /** Recently deleted, newest deletion first (P16.2); never a history item (P17.5). */
    val recentlyDeleted: List<ItemV2> get() = manifest.items.filter { it.deletedAt != 0L && !it.isHistoryItem }.sortedByDescending { it.deletedAt }

    /** Moves [ids] to Recently deleted in one commit. An item already there keeps its date. */
    fun moveToRecentlyDeleted(ids: Collection<ObjectId>, now: Long): Unit = change {
        require(now > 0L) { "a date of 0 means not deleted" }
        val wanted = requireItems(ids)
        val cleared = manifest.items.filter { it.id in wanted && it.deletedAt == 0L && it.hasTimer }.associate { it.id to it.deleteAfter }
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                // P18.9: deleting by hand ends an auto-delete timer (Recently deleted has its own 30 days).
                items = manifest.items.map { if (it.id in wanted && it.deletedAt == 0L) it.copy(deletedAt = now, deleteAfter = 0) else it },
            ),
        )
        // P18.9 fix round (M3): the timers just ended, for an Undo seconds later ([undoDelete]); in memory only.
        timersEndedByDelete.putAll(cleared)
    }

    /** Timers a hand delete just ended, by item id, for [undoDelete]. Memory only: never written, gone with the vault. */
    private val timersEndedByDelete = HashMap<ObjectId, Long>()

    /**
     * The Undo of a hand delete (P18.9 fix round, M3): as [restore], and an item whose timer the delete ended gets it
     * back **if that time has not passed** (an Undo of an item the timer would already have deleted keeps it, without
     * a timer: it was undone on purpose). Only an Undo does this; [restore] from Recently deleted never does.
     */
    fun undoDelete(ids: Collection<ObjectId>, now: Long): Unit = change {
        val wanted = requireItems(ids)
        val back = wanted.mapNotNull { id -> timersEndedByDelete[id]?.takeIf { it > now }?.let { id to it } }.toMap()
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in wanted) it.copy(deletedAt = 0L, deleteAfter = back[it.id] ?: it.deleteAfter) else it },
            ),
        )
        for (id in wanted) timersEndedByDelete.remove(id)
    }

    /** Brings [ids] back from Recently deleted in one commit. */
    fun restore(ids: Collection<ObjectId>): Unit = change {
        val wanted = requireItems(ids)
        for (id in wanted) timersEndedByDelete.remove(id)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in wanted) it.copy(deletedAt = 0L) else it },
            ),
        )
    }

    /**
     * Deletes for good every item that has been in Recently deleted for
     * [RETENTION_MS] or more, and returns how many went. An item dated in the
     * future (the clock moved back) stays. One commit for all of them, as
     * [deleteDue]: each commit may have to write the shards again (§27.3).
     * In a set, where a sync does this, and with no smart results: one commit
     * for each, so a lock stops between two.
     *
     * §26.8: a photo may have been restored on another phone. So while this area is in a set and Drive backup is on, an item
     * goes only once this phone has read all of the set as it was on the item's 30th day or later ([heardSetAt]; [syncWithSet]
     * then calls this itself); if it cannot, the item goes [HEAR_FIRST_MS] later all the same. A restore that nobody heard of by then
     * wins even so: the delete that is told to the other phones is as old as the item's last change here.
     */
    fun purgeExpired(now: Long): Int {
        if (listsFirst || waitsForAnswer) return 0
        val asks = activeSync != null && driveBackupIsOn()
        val heardAt = heardSetAt
        fun ItemV2.isDue() = deletedAt != 0L && deletedAt <= now && now - deletedAt >= RETENTION_MS &&
            (!asks || heardAt - deletedAt >= RETENTION_MS || now - deletedAt >= RETENTION_MS + HEAR_FIRST_MS)
        // Asked again under the change lock: a sync or the owner may have brought one back since, or the owner is asked about a phone (§26.7).
        fun delete(ids: Collection<ObjectId>): Int = change {
            val due = if (waitsForAnswer) emptySet() else manifest.items.filter { it.id in ids && it.isDue() }.mapTo(HashSet()) { it.id }
            if (due.isNotEmpty()) deleteBatch(due, tolerateDestroyFailures = true, byItself = true)
            due.size
        }
        val due = manifest.items.filter { it.isDue() }.mapTo(LinkedHashSet()) { it.id }
        return if (activeSync != null && manifest.smart == null) due.sumOf { delete(listOf(it)) } else delete(due)
    }

    /** Deletes an item for good: the index first, then each key region destroyed (v1 §9.1). Links to it are dropped. */
    fun deleteForGood(id: ObjectId): Unit = change { deleteOne(id) }

    /**
     * [deleteForGood] for the owner's "Empty" and "Delete now": only while the item is still in Recently deleted, asked under the change lock. The page may be
     * older than a sync that brought in another phone's restore, and a delete by hand would win over that everywhere. False when it was left alone.
     */
    fun deleteFromRecentlyDeleted(id: ObjectId): Boolean = change {
        if (itemOrThrow(id).deletedAt == 0L) false else {
            deleteOne(id)
            true
        }
    }

    /** [deleteForGood]'s work, inside the change lock. */
    private fun deleteOne(id: ObjectId) {
        val entry = itemOrThrow(id)
        val copies = copyFiles(listOf(id))
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = (manifest.items - entry).map { if (id in it.linkedIds) it.copy(linkedIds = it.linkedIds - id) else it },
                albums = manifest.albums.map { if (it.coverItemId == id) it.copy(coverItemId = null) else it },
            ),
        )
        forgetCached(id)
        val used = blobsInUse()
        if (paths.blob(id) !in used) destroy(paths.blob(id))
        destroy(paths.thumb(entry.thumbId))
        for (copy in copies) if (copy !in used) destroy(copy)
    }

    /**
     * Deletes [ids] for good in **one** index commit (P17.5: a history's event items, perhaps hundreds), then
     * destroys each one's containers. An id that is not an item here is skipped. Crash-safe as [deleteForGood]:
     * the index first, so a cut-short run leaves unnamed containers for the sweeps. An API addition, no format change.
     */
    fun deleteForGood(ids: Collection<ObjectId>): Unit = change { deleteBatch(ids.toHashSet()) }

    /**
     * Deletes for good every item whose auto-delete timer has run out at [now] ([ItemV2.isTimerDue], P18.9), in
     * **one** index commit, and returns how many went. Which items are due is decided inside the change lock, so
     * a "Keep" that came first is honoured; [exclude] are ids with a timer change still waiting to be written. Crash-safe as [deleteForGood]: the index first, then each key region
     * destroyed, so a cut-short run leaves unnamed containers for the sweeps and never a named item without its
     * content. Links to the deleted items are dropped, as for any delete. An API addition, no format change.
     * §26.8: a timer that another phone took off or moved wins, also when this one has not heard of it yet.
     */
    fun deleteDue(now: Long, exclude: Set<ObjectId> = emptySet()): Int = change {
        if (listsFirst || waitsForAnswer) return@change 0 // the opening sweeps once they are merged, or the sync after the answer
        val due = manifest.items.filter { it.isTimerDue(now) && it.id !in exclude }.mapTo(HashSet()) { it.id }
        // Once the index is committed they are gone: a container that then fails to be destroyed is left for the
        // sweeps (§12), and the count is still right (P18.9 fix round, M4).
        if (due.isNotEmpty()) deleteBatch(due, tolerateDestroyFailures = true, byItself = true)
        due.size
    }

    /** [deleteForGood]'s work for [wanted], inside the change lock. An id that is not an item here is skipped. [byItself] (§26.8): their 30 days or timers ran out; the owner did not delete them now. */
    private fun deleteBatch(wanted: Set<ObjectId>, tolerateDestroyFailures: Boolean = false, byItself: Boolean = false) {
        val gone = manifest.items.filter { it.id in wanted }
        if (gone.isEmpty()) return
        val goneIds = gone.mapTo(HashSet()) { it.id }
        val copies = copyFiles(goneIds)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.filter { it.id !in goneIds }.map { item ->
                    if (item.linkedIds.any { it in goneIds }) item.copy(linkedIds = item.linkedIds.filter { it !in goneIds }) else item
                },
                albums = manifest.albums.map { if (it.coverItemId in goneIds) it.copy(coverItemId = null) else it },
            ),
            goneByItself = if (byItself) goneIds else emptySet(),
        )
        val used = blobsInUse()
        for (entry in gone) {
            forgetCached(entry.id)
            val blob = paths.blob(entry.id).takeIf { it !in used }
            if (tolerateDestroyFailures) {
                // Exception, not Throwable: a process death must still be one (the crash test).
                try { blob?.let { destroy(it) } } catch (_: Exception) {}
                try { destroy(paths.thumb(entry.thumbId)) } catch (_: Exception) {}
            } else {
                blob?.let { destroy(it) }
                destroy(paths.thumb(entry.thumbId))
            }
        }
        for (copy in copies) {
            if (copy in used) continue
            if (tolerateDestroyFailures) try { destroy(copy) } catch (_: Exception) {} else destroy(copy)
        }
    }

    /**
     * Replaces [oldId] (if any) with a new item and deletes [alsoDelete] for good, **in one index commit** (P17.5 fix
     * round, review M5): the history merge's swap of the old history for the new one, with the folded event items gone,
     * so a crash leaves all or nothing. Containers are destroyed only after the commit. An id that is not an item here
     * is skipped. An API addition, no format change.
     */
    fun replaceItemDeleting(oldId: ObjectId?, item: NewItemV2, content: ByteSource, thumbnail: ByteArray?, alsoDelete: Collection<ObjectId>): ItemV2 = change {
        thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
        val gone = (listOfNotNull(oldId) + alsoDelete).toHashSet()
        val goneItems = manifest.items.filter { it.id in gone }
        val id = ObjectId.random(random)
        val (size, sha) = writeBlob(id, content)
        val entry = describe(id, writeThumbnail(thumbnail), size, sha, item)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.filter { it.id !in gone }.map { other ->
                    if (other.linkedIds.any { it in gone }) other.copy(linkedIds = other.linkedIds.filter { it !in gone }) else other
                } + entry,
                albums = manifest.albums.map { if (it.coverItemId in gone) it.copy(coverItemId = null) else it },
            ),
        )
        val used = blobsInUse()
        for (old in goneItems) {
            forgetCached(old.id)
            if (paths.blob(old.id) !in used) destroy(paths.blob(old.id))
            destroy(paths.thumb(old.thumbId))
        }
        entry
    }

    /**
     * Adds [parts] and moves [originals] to Recently deleted **in one index commit** (P34.5, the doc scanner's combine
     * and split): a lock, a failure or a crash leaves all or nothing. Each part's content and thumbnail containers are
     * written first, then [beforeCommit] runs (it may throw to stop), then the commit adds the new items with their
     * albums, star, caption, timer and links, points the referrers and album covers of each original at the part that
     * takes it over, and dates the originals [now] (a hand delete: their timers end, as in [moveToRecentlyDeleted],
     * and an Undo can give them back). If the commit does not happen, the containers already written are destroyed
     * here; any left by a lock or a crash are named by no index and go in the next unlock's [sweepOrphans]. A part's
     * links that name an original are pointed at the part that takes it over; links to itself, to an original nobody
     * takes over, or to an unknown id are dropped. An original already in Recently deleted keeps its date. Albums
     * follow [addToAlbum]'s rule (a folder holds only files); an unknown album throws [AlbumNotFoundException] before
     * anything is written. An API addition, no format change: every field is one the index already has.
     */
    fun addReplacing(parts: List<NewItemPartV2>, originals: Collection<ObjectId>, now: Long, beforeCommit: () -> Unit = {}): List<ItemV2> = change {
        require(now > 0L) { "a date of 0 means not deleted" }
        require(parts.isNotEmpty()) { "nothing to add" }
        val gone = requireItems(originals)
        val takers = HashMap<ObjectId, Int>()
        parts.forEachIndexed { i, part ->
            part.thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
            for (original in part.takesOver) {
                require(original in gone) { "a part takes over only an original" }
                require(takers.put(original, i) == null) { "an original is taken over by one part" }
            }
        }
        checkAlbums(parts)
        val written = ArrayList<String>()
        try {
            val described = parts.map { part ->
                val id = ObjectId.random(random)
                var blob: Pair<Long, ByteArray>? = null
                part.content { source ->
                    check(blob == null) { "the content is given once" }
                    blob = writeBlob(id, source)
                    written += paths.blob(id)
                }
                val (size, sha) = blob ?: error("no content was given")
                val thumbId = writeThumbnail(part.thumbnail)
                written += paths.thumb(thumbId)
                describe(id, thumbId, size, sha, part.item)
            }
            beforeCommit()
            ensureUnlocked()
            // Again: the content callbacks ran the caller's code, which could have changed the albums.
            checkAlbums(parts)
            val moved = takers.mapValues { (_, i) -> described[i].id }
            val known = manifest.items.mapTo(HashSet()) { it.id }.apply { described.forEach { add(it.id) } }
            val entries = described.mapIndexed { i, entry ->
                entry.copy(
                    albumIds = parts[i].albumIds.distinct(),
                    favourite = parts[i].favourite,
                    linkedIds = entry.linkedIds.map { moved[it] ?: it }.filter { it in known && it != entry.id && it !in gone }.distinct(),
                )
            }
            val byId = entries.associateBy { it.id }
            val cleared = manifest.items.filter { it.id in gone && it.deletedAt == 0L && it.hasTimer }.associate { it.id to it.deleteAfter }
            commitIndex(
                manifest.copy(
                    generation = manifest.generation + 1,
                    items = manifest.items.map { other ->
                        when {
                            other.id in gone -> if (other.deletedAt == 0L) other.copy(deletedAt = now, deleteAfter = 0) else other
                            other.linkedIds.any { it in moved } -> other.copy(linkedIds = other.linkedIds.map { moved[it] ?: it }.distinct())
                            else -> other
                        }
                    } + entries,
                    albums = manifest.albums.map { album ->
                        val to = album.coverItemId?.let { moved[it] }
                        if (to != null && album.id in byId.getValue(to).albumIds) album.copy(coverItemId = to) else album
                    },
                ),
            )
            timersEndedByDelete.putAll(cleared)
            entries
        } catch (e: Exception) {
            // Past the new index's rename the disk may name them (P12.3c 1.8): left as they are; the vault locks.
            if (!memoryMayLagDisk) for (path in written) runCatching { destroy(path) }
            throw e
        }
    }

    /** [addReplacing]'s albums: each one here, and [addToAlbum]'s rule (a folder holds only files). */
    private fun checkAlbums(parts: List<NewItemPartV2>) {
        for (part in parts) for (id in part.albumIds) {
            if (album(id).forFiles) {
                require(part.item.mediaType == ItemV2.MEDIA_FILE) { "a folder holds only files" }
            } else {
                require(part.item.mediaType != ItemV2.MEDIA_FILE) { "an album holds no files" }
            }
        }
    }

    /**
     * Runs [block] on each decoy this area set up that is in use, opened with the keys the area holds (spec §2, as
     * [removeDuressSecret] does), one at a time, locked when [block] returns. A decoy that cannot be opened is skipped
     * (its error is swallowed: [block] is a courtesy to it, never a part of the caller's own work). P17.5 fix round I1.
     */
    fun forEachDecoy(block: (UnlockedVaultV2) -> Unit): Unit = change {
        for (child in manifest.children.filter { it.state == com.cairnlabs.core.format.v2.ChildArea.STATE_IN_USE }) {
            try {
                Decoys(this, fs).withChild(child) { block(it) }
            } catch (e: VaultLockedException) {
                throw e
            } catch (_: Exception) {
                // A decoy that does not open has nothing to give and nothing to miss.
            }
        }
    }

    /**
     * The one-shot unlock note (P17.5 fix round C1): the time this vault instance was handed over, set once by the app
     * when it opens ([armUnlockNote]), taken by the history pass ([unlockNoteAt], [unlockNoteDone]). In memory only,
     * so each unlocked vault instance is recorded once, however often the gallery is composed again.
     */
    private var unlockNote = 0L
    private var unlockNoteIsDone = false

    /** Sets the unlock's time if it has not been set (the first call wins). */
    fun armUnlockNote(atMs: Long): Unit = change { if (unlockNote == 0L && !unlockNoteIsDone) unlockNote = atMs.coerceAtLeast(1) }

    /** The armed time, or 0 when none is waiting (not armed, or already recorded). */
    fun unlockNoteAt(): Long = change { if (unlockNoteIsDone) 0L else unlockNote }

    /** Whether [unlockNoteDone] has been called. */
    fun unlockNoteTaken(): Boolean = change { unlockNoteIsDone }

    /** The unlock has been recorded (or is not to be): no later pass records it again. */
    fun unlockNoteDone(): Unit = change { unlockNoteIsDone = true }
    /** A new thumbnail (or a placeholder) for [id], under a fresh thumbnail id; the old one destroyed after the commit. */
    fun setThumbnail(id: ObjectId, thumbnail: ByteArray?): Unit = change {
        val entry = itemOrThrow(id)
        val thumbId = writeThumbnail(thumbnail)
        commitIndex(manifest.copy(generation = manifest.generation + 1, items = manifest.items.map { if (it.id == id) it.copy(thumbId = thumbId) else it }))
        forgetCached(id)
        destroy(paths.thumb(entry.thumbId))
    }

    fun renameItem(id: ObjectId, name: String) = update(id) { it.copy(originalName = name) }
    fun setFavourite(id: ObjectId, favourite: Boolean) = update(id) { it.copy(favourite = favourite) }

    /** Stars or un-stars several items in one commit (P16.3). An id that is not an item here changes nothing. */
    fun setFavourite(ids: Collection<ObjectId>, favourite: Boolean): Unit = change {
        val wanted = requireItems(ids)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in wanted) it.copy(favourite = favourite) else it },
            ),
        )
    }
    fun setCaption(id: ObjectId, caption: String) = update(id) { it.copy(caption = caption) }

    /** Recently deleted (P16.2): [deletedAt] in ms, or 0 to bring it back. The item and its files stay. */
    fun setDeletedAt(id: ObjectId, deletedAt: Long) = update(id) { it.copy(deletedAt = deletedAt) }
    /** Unguarded, for the tests that make a state something else could (a backup): the app uses the guarded [setDeleteAfter] by ids. */
    internal fun setDeleteAfter(id: ObjectId, deleteAfter: Long) = update(id) { it.copy(deleteAfter = deleteAfter) }

    /**
     * Sets, or with 0 removes, the auto-delete timer of several items in **one** commit (P18.9). A time (above 0)
     * is set only on an item that shows in the app: never on a hidden history item (P17.5) or one in Recently
     * deleted. Removing a timer works on any item. Returns how many items changed; an id that is not an item
     * here throws [ItemNotFoundException] before anything is written. No format change: `delete_after` is §8.3
     * field 18.
     */
    fun setDeleteAfter(ids: Collection<ObjectId>, deleteAfter: Long): Int = change {
        require(deleteAfter >= 0L) { "a timer is a time in ms, or 0 for none" }
        val wanted = requireItems(ids)
        var changed = 0
        val next = manifest.items.map { item ->
            if (item.id !in wanted || item.deleteAfter == deleteAfter) return@map item
            if (deleteAfter > 0L && (item.isHistoryItem || item.deletedAt != 0L)) return@map item
            changed++
            item.copy(deleteAfter = deleteAfter)
        }
        if (changed > 0) commitIndex(manifest.copy(generation = manifest.generation + 1, items = next))
        changed
    }
    fun setMarks(id: ObjectId, marksMs: List<Long>) = update(id) { it.copy(marksMs = marksMs) }

    /** An incident entry's attachments (P18.7). Every id must be an item here. */
    fun setLinks(id: ObjectId, linkedIds: List<ObjectId>) = update(id) {
        val known = manifest.items.mapTo(HashSet()) { i -> i.id }
        if (!known.containsAll(linkedIds) || id in linkedIds) throw ItemNotFoundException()
        it.copy(linkedIds = linkedIds)
    }

    private fun update(id: ObjectId, change: (ItemV2) -> ItemV2): Unit = change {
        val entry = itemOrThrow(id)
        val next = change(entry)
        commitIndex(manifest.copy(generation = manifest.generation + 1, items = manifest.items.map { if (it.id == id) next else it }))
    }

    private fun itemOrThrow(id: ObjectId): ItemV2 = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()

    // ---- Albums --------------------------------------------------------------------

    /** An album, or with [forFiles] a folder of the Files tab (P20.4, schema 7), which holds only files. */
    fun createAlbum(name: String, createdAt: Long, forFiles: Boolean = false): Album = change {
        val album = Album(ObjectId.random(random), name, createdAt, null, forFiles)
        commitIndex(manifest.copy(generation = manifest.generation + 1, albums = manifest.albums + album))
        album
    }

    fun renameAlbum(id: ObjectId, name: String): Unit = change {
        album(id)
        commitIndex(manifest.copy(generation = manifest.generation + 1, albums = manifest.albums.map { if (it.id == id) it.copy(name = name) else it }))
    }

    fun deleteAlbum(id: ObjectId): Unit = change {
        album(id)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (id in it.albumIds) it.copy(albumIds = it.albumIds - id) else it },
                albums = manifest.albums.filter { it.id != id },
            ),
        )
    }

    /** P20.4: a folder takes only files, and an album never takes a file ([IllegalArgumentException] otherwise). */
    fun addToAlbum(id: ObjectId, itemIds: Collection<ObjectId>): Unit = change {
        val album = album(id)
        val wanted = requireItems(itemIds)
        val kinds = manifest.items.filter { it.id in wanted }
        if (album.forFiles) {
            require(kinds.all { it.mediaType == ItemV2.MEDIA_FILE }) { "a folder holds only files" }
        } else {
            require(kinds.none { it.mediaType == ItemV2.MEDIA_FILE }) { "an album holds no files" }
        }
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in wanted && id !in it.albumIds) it.copy(albumIds = it.albumIds + id) else it },
            ),
        )
    }

    fun removeFromAlbum(id: ObjectId, itemIds: Collection<ObjectId>): Unit = change {
        val album = album(id)
        val unwanted = requireItems(itemIds)
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in unwanted) it.copy(albumIds = it.albumIds - id) else it },
                albums = if (album.coverItemId in unwanted) manifest.albums.map { if (it.id == id) it.copy(coverItemId = null) else it } else manifest.albums,
            ),
        )
    }

    fun setAlbumCover(id: ObjectId, itemId: ObjectId?): Unit = change {
        album(id)
        if (itemId != null) require(id in itemOrThrow(itemId).albumIds) { "the cover must be in the album" }
        commitIndex(manifest.copy(generation = manifest.generation + 1, albums = manifest.albums.map { if (it.id == id) it.copy(coverItemId = itemId) else it }))
    }

    private fun album(id: ObjectId) = manifest.albums.firstOrNull { it.id == id } ?: throw AlbumNotFoundException()

    private fun requireItems(ids: Collection<ObjectId>): Set<ObjectId> {
        val wanted = ids.toSet()
        if (!manifest.items.mapTo(HashSet()) { it.id }.containsAll(wanted)) throw ItemNotFoundException()
        return wanted
    }

    // ---- Area settings ---------------------------------------------------------------

    fun setAreaSettings(settings: com.cairnlabs.core.format.v2.AreaSettings): Unit = change {
        commitIndex(manifest.copy(generation = manifest.generation + 1, areaSettings = settings))
    }

    fun setLastBackupAt(millis: Long): Unit = change {
        commitIndex(manifest.copy(generation = manifest.generation + 1, lastBackupAt = millis))
    }

    // ---- The recovery words kept in the index (P19.1, spec §8.3 fields 16, 17) ---------

    /** True if this area's index keeps its 12 words (made or restored on P19.1 or later); false for an older vault. */
    val wordsKept: Boolean get() = manifest.recoveryEntropy != null

    /**
     * True unless the owner skipped saving the words at setup and has not saved them since. An older vault, whose
     * owner typed all 12 back at setup, reads as saved (the field is absent).
     */
    val wordsSaved: Boolean get() = !manifest.wordsNotSaved

    /** The 12 words this area keeps, as a new phrase the caller closes; null for an older vault that keeps none. */
    fun recoveryWords(): com.cairnlabs.core.crypto.RecoveryPhrase? {
        ensureUnlocked()
        return manifest.recoveryEntropy?.let { com.cairnlabs.core.crypto.RecoveryPhrase.fromIndex(it) }
    }

    /** The owner wrote the words down or saved the file: backups may be turned on (P19.4, P19.5). One commit, once. */
    fun markWordsSaved(): Unit = change {
        if (manifest.wordsNotSaved) commitIndex(manifest.copy(generation = manifest.generation + 1, wordsNotSaved = false))
    }

    /**
     * "Don't keep them on this phone" (P19.8, Owner's option 1): the words leave this area's index for good, in one
     * commit, and count as saved (the owner says they have them). The index swap wipes the copy in memory. Nothing
     * can show them here again; they still open the recovery slot and the backups, wherever the owner keeps them.
     */
    fun forgetRecoveryWords(): Unit = change {
        if (manifest.recoveryEntropy != null || manifest.wordsNotSaved) {
            commitIndex(manifest.copy(generation = manifest.generation + 1, recoveryEntropy = null, wordsNotSaved = false))
        }
    }

    // ---- Read ---------------------------------------------------------------------------

    /**
     * Opens an item's content; its sealed length is checked against the index (§6.4). An item that is only in a backup is read from its
     * view copy while it has one ([ViewCopies]), which stays at least until this closes.
     *
     * @throws ItemOnlyInBackupException if its file left this phone and a backup has it (§8.4).
     */
    fun openItem(id: ObjectId): OpenedItemV2 {
        ensureUnlocked()
        val entry = itemOrThrow(id)
        val standIn = standIn(id)
        val here = standIn != null || fs.exists(paths.blob(id))
        val viewed = if (here) null else viewCopies.open(id)
        if (!here && viewed == null) {
            // It came back, or was kept, just now.
            if (hasContainer(id)) return openItem(id)
            // §8.4: away on purpose. Asked only when nothing is here, so a file that is here all the same is read.
            if (manifest.backupOnly.any { h -> h.items.any { it.id == id } }) throw ItemOnlyInBackupException()
        }
        val copy = if (viewed == null) standIn else viewed.first.form
        val container = copy?.id ?: id
        val source = viewed?.second ?: fs.openRead(paths.blob(container))
        try {
            val reader = whileUnlocked {
                ContainerV2Reader.open(source, ItemKind.BLOB, context, container.toByteArray(), KeyRegionOpener.Wrapped(keys.fileKey))
            }
            if (reader.trueLength != (copy?.plaintextSize ?: entry.plaintextSize)) {
                reader.close()
                com.cairnlabs.core.format.v2.damaged(DamagedV2Exception.Part.ITEM, DamagedV2Exception.Reason.WRONG_SIZE)
            }
            val opened = OpenedItemV2(reader, source) { closed ->
                openGuard.exclusive { openItems.remove(closed) }
                viewed?.let { viewCopies.letGo(it.first) }
            }
            openGuard.exclusive {
                if (keys.isClosed) {
                    opened.close()
                    throw VaultLockedException()
                }
                openItems.add(opened)
            }
            return opened
        } catch (e: Throwable) {
            source.close()
            viewed?.let { viewCopies.letGo(it.first) }
            throw e
        }
    }

    /**
     * Step 6: opens [container], an item's file with [size] bytes of content, from [source], where it is still arriving ([ArrivingCopy]). [lock] closes it as
     * any open item, which wipes its key and ends a read that waits. [source] is closed with it, also when this throws.
     */
    internal fun openArriving(source: FileSource, container: ObjectId, size: Long, onClosed: (OpenedItemV2) -> Unit = {}): OpenedItemV2 {
        try {
            ensureUnlocked()
            val reader = whileUnlocked {
                ContainerV2Reader.open(source, ItemKind.BLOB, context, container.toByteArray(), KeyRegionOpener.Wrapped(keys.fileKey))
            }
            val opened = OpenedItemV2(reader, source) { closed ->
                openGuard.exclusive { openItems.remove(closed) }
                onClosed(closed)
            }
            val locked = openGuard.exclusive { keys.isClosed.also { if (!it) openItems.add(opened) } }
            if (locked || reader.trueLength != size) {
                opened.close()
                if (locked) throw VaultLockedException()
                com.cairnlabs.core.format.v2.damaged(DamagedV2Exception.Part.ITEM, DamagedV2Exception.Reason.WRONG_SIZE)
            }
            return opened
        } catch (e: Throwable) {
            source.close()
            throw e
        }
    }

    /**
     * As [openItem], but never from a view copy: for the fingerprint check, and for what puts something new in the item's place.
     * Such an item has to be brought back first.
     */
    internal fun openKept(id: ObjectId): OpenedItemV2 {
        ensureUnlocked()
        if (isOnlyViewed(id)) throw ItemOnlyInBackupException()
        return openItem(id)
    }

    /** Whether [id]'s content container is on disk (P18.8: a missing one is damage, not "try again"). */
    internal fun hasContainer(id: ObjectId): Boolean = fs.exists(paths.blob(id)) || standIn(id) != null

    /**
     * §26.10: the Drive copy this phone reads [id] from, because the copy is here and the item's own container is
     * not (it came from a set at High quality or Saver). Null for every other item. Asked of the disk, not of
     * `content_absent`, so an original that arrived later is used at once.
     */
    internal fun standIn(id: ObjectId, from: ManifestV2 = manifest): DriveCopy? {
        val copy = from.sync?.meta?.item(id)?.driveCopy ?: return null
        return copy.takeIf { !fs.exists(paths.blob(id)) && fs.exists(paths.blob(copy.id)) }
    }

    /**
     * [item] as its bytes on this phone are, for a copy that leaves the vault: itself, or, when only its Drive copy
     * is here ([standIn], or as what [openItem] reads while it is looked at), a JPEG of the copy's size, named `.jpg`, with
     * no fingerprint (that was of the original).
     */
    fun asHeld(item: ItemV2): ItemV2 {
        val copy = standIn(item.id) ?: viewCopies.of(item.id)?.form?.takeIf { !fs.exists(paths.blob(item.id)) }
        return copy?.let { item.asCopy(item.id, it) } ?: item
    }

    /** The files of the Drive copies of [ids] (§26.10), to destroy with the items. Asked before the commit that drops them. */
    private fun copyFiles(ids: Collection<ObjectId>): List<String> {
        val meta = manifest.sync?.meta ?: return emptyList()
        return ids.mapNotNull { meta.item(it)?.driveCopy }.map { paths.blob(it.id) }
    }

    /**
     * P35.17: the content files the index as it is now opens something from: each item's own, and its Drive copy (§26.10).
     * One file can be both, an item a repair found and another photo's copy, so whoever destroys a file after a commit
     * asks here first.
     */
    internal fun blobsInUse(): Set<String> {
        val out = HashSet<String>(manifest.items.size * 2)
        manifest.items.mapTo(out) { paths.blob(it.id) }
        val meta = manifest.sync?.meta?.items.orEmpty().filter { it.driveCopy != null }
        if (meta.isEmpty()) return out
        val ids = manifest.items.mapTo(HashSet()) { it.id }
        for (m in meta) if (m.id in ids) m.driveCopy?.let { out += paths.blob(it.id) }
        return out
    }

    /** An item's whole content into [sink]. */
    fun readItem(id: ObjectId, sink: ByteSink): Long = openItem(id).use { it.reader.readAll(sink) }

    /** An item's thumbnail; empty for a placeholder (§7). The caller wipes it. */
    fun readThumbnail(id: ObjectId): ByteArray {
        ensureUnlocked()
        val entry = itemOrThrow(id)
        return fs.openRead(paths.thumb(entry.thumbId)).use { source ->
            whileUnlocked {
                ContainerV2Reader.open(source, ItemKind.THUMBNAIL, context, entry.thumbId.toByteArray(), KeyRegionOpener.Wrapped(keys.thumbKey))
                    .use { r -> Collect().also { r.readAll(it) }.bytes() }
            }
        }
    }

    /**
     * True if [id]'s thumbnail holds a picture, false for a placeholder (§7).
     * Cheap: opens the thumbnail's key region for its sealed length and
     * decrypts no chunk. For finding thumbnails still to be made (P4.6).
     */
    fun hasThumbnailPicture(id: ObjectId): Boolean {
        ensureUnlocked()
        val entry = itemOrThrow(id)
        return fs.openRead(paths.thumb(entry.thumbId)).use { source ->
            whileUnlocked {
                ContainerV2Reader.open(source, ItemKind.THUMBNAIL, context, entry.thumbId.toByteArray(), KeyRegionOpener.Wrapped(keys.thumbKey))
                    .use { it.trueLength > 0 }
            }
        }
    }

    private class Collect : ByteSink {
        private var buf = ByteArray(0)
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            buf += bytes.copyOfRange(offset, offset + length)
        }
        fun bytes() = buf
    }

    // ---- The sweep (§12) -----------------------------------------------------------------

    /**
     * After an unlock: every container in `files/` and `thumbs/` this index
     * does not name is looked at. Its own orphan (kind 1 under this area's
     * keys) is destroyed; anything else is left (another area's, or a
     * capture waiting to be folded, §14). Returns how many were removed.
     */
    fun sweepOrphans(): Int = change {
        val named = manifest.items.flatMap { listOf(paths.blob(it.id), paths.thumb(it.thumbId)) }.toHashSet()
        // §26.10: a photo's Drive copy is named by its sync meta, not by an item.
        manifest.sync?.meta?.items?.forEach { m -> m.driveCopy?.let { named += paths.blob(it.id) } }
        // §27.4: so are the shards.
        named += shardFiles()
        var removed = 0
        for ((dir, kind) in listOf(paths.files to ItemKind.BLOB, paths.thumbs to ItemKind.THUMBNAIL)) {
            for (name in fs.list(dir)) {
                val path = "$dir/$name"
                if (path in named) continue
                val id = idFromName(name, kind) ?: continue
                if (opensAsKind1(path, kind, id)) {
                    destroy(path)
                    removed++
                }
            }
        }
        removed
    }

    /** Both files of every shard this index lists (§27.1). */
    internal fun shardFiles(): List<String> = manifest.smart?.shards.orEmpty().flatMap { listOf(paths.blob(it.id), paths.thumb(it.thumbId)) }

    internal fun idFromName(name: String, kind: ItemKind): ObjectId? {
        val suffix = if (kind == ItemKind.BLOB) ".blob" else ".thumb"
        if (!name.endsWith(suffix) || name.length != 32 + suffix.length) return null
        val hex = name.substring(0, 32)
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ObjectId.of(ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }

    /** One AEAD open of the key region under this area's own key. */
    internal fun opensAsKind1(path: String, kind: ItemKind, id: ObjectId): Boolean {
        val region = keyRegionOf(path) ?: return false
        return try {
            ContainerV2.openKeyRegion(region, KeyRegionOpener.Wrapped(keys.wrappingKeyFor(kind)), kind, context, id.toByteArray()).close()
            true
        } catch (e: VaultTamperedException) {
            false
        }
    }

    internal fun keyRegionOf(path: String): ByteArray? {
        if (!fs.exists(path) || fs.size(path) < ContainerV2.HEADER_BYTES) return null
        return fs.openRead(path).use { s ->
            ByteArray(ContainerV2.KEY_REGION_BYTES).also { s.readFully(ContainerV2.OFFSET_KEY_REGION.toLong(), it, 0, it.size) }
        }
    }

    // ---- Secrets and the fingerprint (§3) ------------------------------------------------------

    /**
     * A new pattern or PIN for this area: its unlock slot rewritten under the
     * header's own salt and parameters, by a header commit (§10.2). The prefix
     * never changes, and no other slot is touched, except one: once this
     * area's duress slot is spent (`duress_spent`, §13), "the next change of
     * pattern or PIN makes it random", in the same commit (P15.2 behaviour 4).
     */
    fun changeUnlockSecret(newSecret: ByteArray, hardwareSecret: HardwareSecret): Unit = change {
        val h = currentHeader()
        val p = h.unlockParameters
        val index = SlotTable.index(area, SlotRole.UNLOCK)
        val key = UnlockPath.deriveUnlockKey(newSecret, vaultIdBytes, h.unlockSalt, p.opsLimit, p.memLimit, hardwareSecret)
        val slot = try {
            SlotsV2.sealA(key, SlotPayload(keys.copyVmk(), area, false), V2.slotAd(vaultIdBytes, index, h.unlockSalt, p.opsLimit, p.memLimit), random)
        } finally {
            key.close()
        }
        val next = h.withSlot(index, slot)
        commitHeader(if (manifest.duressSpent) next.withSlot(SlotTable.index(area, SlotRole.DURESS), SlotsV2.random(random)) else next)
    }

    /**
     * "Enter your current pattern or PIN" (P5.4): opens **this area's own
     * unlock slot** and nothing else. Unlike a second unlock it writes
     * nothing, never opens another area (a decoy's PIN does not pass), and a
     * duress PIN runs no erase.
     *
     * @throws WrongCredentialException if [secret] does not open it.
     */
    fun checkUnlockSecret(secret: ByteArray, hardwareSecret: HardwareSecret) {
        ensureUnlocked()
        val h = currentHeader()
        val p = h.unlockParameters
        val index = SlotTable.index(area, SlotRole.UNLOCK)
        val key = UnlockPath.deriveUnlockKey(secret, vaultIdBytes, h.unlockSalt, p.opsLimit, p.memLimit, hardwareSecret)
        val payload = try {
            SlotsV2.openA(key, h.slot(index), V2.slotAd(vaultIdBytes, index, h.unlockSalt, p.opsLimit, p.memLimit))
        } finally {
            key.close()
        }
        val mine = payload != null && payload.area == area
        payload?.close()
        if (!mine) throw com.cairnlabs.core.engine.WrongCredentialException(com.cairnlabs.core.engine.WrongCredentialException.Credential.PATTERN)
    }

    /**
     * Points the fingerprint at this area (§3.4): [seal] gets slot 2's GCM
     * plaintext (`VMK ‖ area ‖ 15 zeros`) and associated data and returns
     * the Keystore's IV and output. Slot 2 is in no anchor, so the header is
     * written on its own; then an index commit records the slot's hash.
     */
    fun enableFingerprint(seal: (plaintext: ByteArray, associatedData: ByteArray) -> Pair<ByteArray, ByteArray>): Unit = change {
        val plain = keys.useVmk { SlotsV2.bioPlaintext(it, area) }
        val (iv, out) = try {
            seal(plain, V2.bioSlotAd(vaultIdBytes))
        } finally {
            VaultCrypto.wipe(plain)
        }
        val slot = SlotsV2.assembleB(iv, out, random)
        writeSlot2(slot)
        commitIndex(manifest.copy(generation = manifest.generation + 1, fingerprintSlotHash = VaultCrypto.hash(slot)))
        // P15.3 review I2: no decoy of this area keeps a hash that is no longer the one in use.
        clearDescendantFingerprintHashes()
    }

    /** Turns the fingerprint off, whichever area it opened: slot 2 random. The platform deletes its key afterwards. */
    fun disableFingerprint(): Unit = change {
        writeSlot2(SlotsV2.random(random))
        if (manifest.fingerprintSlotHash != null) {
            commitIndex(manifest.copy(generation = manifest.generation + 1, fingerprintSlotHash = null))
        }
        clearDescendantFingerprintHashes()
    }

    /** True when slot 2 on disk is the one this area recorded (§3.4). */
    fun fingerprintIsMine(): Boolean {
        val stored = manifest.fingerprintSlotHash ?: return false
        return VaultCrypto.constantTimeEquals(stored, VaultCrypto.hash(currentHeader().slot(V2.FINGERPRINT_SLOT)))
    }

    /** Slot 2 alone: in no anchor (§3.4), so tmp → fsync → rename, with no anchor step. */
    private fun writeSlot2(slot: ByteArray) {
        val next = currentHeader().withSlot(V2.FINGERPRINT_SLOT, slot)
        fs.writeDurably(paths.tmpHeader, next.encode())
        fs.rename(paths.tmpHeader, paths.header)
        fs.syncDirectory(paths.base)
        fs.setModifiedTime(paths.header, PathsV2.FIXED_MTIME)
        header = next
    }

    /**
     * The header on disk, which must still hash, over the prefix and this
     * area's row, to what the anchor committed (§10.1).
     */
    internal fun currentHeader(): HeaderV2 {
        val h = HeaderV2.decode(fs.readBytes(paths.header))
        if (!VaultCrypto.constantTimeEquals(AnchorV2.headerHash(h, area), committed.headerHash)) throw RollbackDetectedException()
        header = h
        return h
    }

    // ---- Lock -----------------------------------------------------------------------------

    /**
     * Wipes every key now: the area's, each open item's and draft's, each
     * thumbnail cache's, and the index's key material. Idempotent.
     */
    fun lock() {
        lockSecrets()
        lockFiles()
    }

    /**
     * The part of [lock] that wipes, and all of it that matters: the area's keys, then the recovery words and a decoy's key, then the keys of what is open or being worked on, then
     * what was decrypted. Moves or deletes nothing of what is only in a backup, so it never waits for that ([lockFiles]). Idempotent.
     */
    internal fun lockSecrets() {
        viewCopies.lockBegins()
        keys.close()
        manifest.close()
        val working = openGuard.exclusive { atWork.toList() }
        for (one in working) runCatching { one.close() }
        val open = openGuard.exclusive { openItems.toList() }
        for (item in open) runCatching { item.close() }
        val caches = openGuard.exclusive { thumbnailCaches.toList().also { thumbnailCaches.clear() } }
        for (cache in caches) runCatching { cache.closeForLock() }
        // Last: a draft waits for a write that is going on.
        val drafts = openGuard.exclusive { openDrafts.toList().also { openDrafts.clear() } }
        for (draft in drafts) runCatching { draft.dropForLock() }
    }

    /**
     * The rest of [lock], after [lockSecrets]: the sealed files of what was looked at or was arriving. The disk may be slow, so who has more to do at a lock does it before
     * ([com.cairnlabs.core.session.LockManager]). Idempotent.
     */
    internal fun lockFiles() = viewCopies.closeForLock()

    /**
     * [block] with [secret], which is closed when it ends, and at once when the vault locks: a file that is being written or checked, or a decoy that is being changed, holds a key that is not
     * the vault's own, and what it waits for can take long. [block] then fails as on a locked vault.
     */
    internal fun <C : AutoCloseable, R> untilLock(secret: C, block: (C) -> R): R {
        try {
            val locked = openGuard.exclusive { keys.isClosed.also { if (!it) atWork += secret } }
            if (locked) throw VaultLockedException()
            return whileUnlocked { block(secret) }
        } finally {
            openGuard.exclusive { atWork.removeAll { it === secret } }
            secret.close()
        }
    }

    // ---- Thumbnail and decoded-item caches (v1's P4.4, P6.3) ------------------------------------

    private val thumbnailCaches = mutableSetOf<VaultThumbnails<*>>()

    /**
     * A cache of decoded thumbnails for a grid. A placeholder (an empty
     * thumbnail, §7) is null: no entry. [lock] closes every cache made here,
     * and deleting or replacing an item drops its entry.
     */
    fun <T : Any> thumbnails(maxBytes: Long, sizeOf: (T) -> Long, wipe: (T) -> Unit, decode: (ByteArray) -> T): VaultThumbnails<T> =
        register(maxBytes, sizeOf, wipe) { id ->
            val bytes = readThumbnail(id)
            if (bytes.isEmpty()) {
                null
            } else {
                var decoded: T? = null
                try {
                    decoded = decode(bytes)
                    decoded
                } finally {
                    if (decoded !== bytes) VaultCrypto.wipe(bytes)
                }
            }
        }

    /** A cache of decoded whole items for the photo viewer, under the same rules as [thumbnails]. */
    fun <T : Any> decodedItems(maxBytes: Long, sizeOf: (T) -> Long, wipe: (T) -> Unit, load: (UnlockedVaultV2, ItemV2) -> T?): VaultThumbnails<T> =
        register(maxBytes, sizeOf, wipe) { id ->
            ensureUnlocked()
            load(this, itemOrThrow(id))
        }

    /** A cache of the decrypted thumbnail bytes themselves. */
    fun thumbnailBytes(maxBytes: Long = com.cairnlabs.core.engine.UnlockedVault.DEFAULT_THUMBNAIL_CACHE_BYTES): VaultThumbnails<ByteArray> =
        thumbnails(maxBytes, sizeOf = { it.size.toLong() }, wipe = VaultCrypto::wipe, decode = { it })

    private fun <T : Any> register(maxBytes: Long, sizeOf: (T) -> Long, wipe: (T) -> Unit, load: (ObjectId) -> T?): VaultThumbnails<T> {
        ensureUnlocked()
        val cache = VaultThumbnails({ isLocked }, com.cairnlabs.core.engine.ThumbnailCache(maxBytes, sizeOf, wipe), load) { closed ->
            openGuard.exclusive { thumbnailCaches.remove(closed) }
        }
        openGuard.exclusive {
            if (keys.isClosed) {
                cache.closeForLock()
                throw VaultLockedException()
            }
            thumbnailCaches.add(cache)
        }
        return cache
    }

    /** Drops [id] from every cache: the item is gone or replaced. */
    internal fun forgetCached(id: ObjectId) {
        for (cache in openGuard.exclusive { thumbnailCaches.toList() }) cache.remove(id)
    }

    override fun close() = lock()

    // ---- Internals --------------------------------------------------------------------------

    internal fun <R> change(block: () -> R): R = changes.exclusive {
        ensureUnlocked()
        changeDepth++
        try {
            val done = whileUnlocked(block)
            // §27.3: what a delete on a full phone could not take out of a shard, now that the item's files are gone.
            if (changeDepth == 1) smartShards.retryKept()
            done
        } finally {
            changeDepth--
            // P12.3c 1.8: only at the outermost change, once every key the block used is let go.
            if (changeDepth == 0 && memoryMayLagDisk) lockAfterFailedSave()
        }
    }

    /** How many [change]s this thread is inside; read and written only under [changes]. */
    private var changeDepth = 0

    /**
     * P12.3c 1.8 (Owner's option A, 2026-12-08): true from the rename of a commit's new `index` or `vault.hdr` until
     * memory holds what that commit wrote. A disk error in between (a full or failing disk, the process living on)
     * leaves the disk ahead of memory, and the next commit would seal an anchor naming the file memory holds, not
     * the one on disk: an area no PIN opens. So the vault locks instead, and the next unlock settles the commit from
     * disk (§10.2's pending record), as after a kill.
     */
    @kotlin.concurrent.Volatile
    private var memoryMayLagDisk = false

    /**
     * Called, on the thread of the failed change, after the vault locked itself following a save that failed part
     * way ([memoryMayLagDisk]). The app uses it to run its own lock, so the screens leave the vault.
     */
    @kotlin.concurrent.Volatile
    var onLockedAfterFailedSave: (() -> Unit)? = null

    /**
     * A save attempted inside the same [change] after one failed past its rename (a rollback in a `catch`) is refused
     * as if the vault were already locked, which it will be when that change ends.
     */
    private fun refuseWhileMemoryMayLagDisk() {
        if (memoryMayLagDisk) throw VaultLockedException()
    }

    private fun lockAfterFailedSave() {
        memoryMayLagDisk = false
        runCatching { lock() }
        runCatching { onLockedAfterFailedSave?.invoke() }
    }

    private fun <R> whileUnlocked(block: () -> R): R =
        try {
            block()
        } catch (e: IllegalStateException) {
            if (keys.isClosed) throw VaultLockedException()
            throw e
        }

    internal fun ensureUnlocked() {
        if (keys.isClosed) throw VaultLockedException()
    }

    private fun describe(id: ObjectId, thumbId: ObjectId, size: Long, sha: ByteArray, item: NewItemV2) = ItemV2(
        id = id, thumbId = thumbId, mediaType = item.mediaType, mimeType = item.mimeType, plaintextSize = size,
        createdAt = item.createdAt, addedAt = item.addedAt, width = item.width, height = item.height,
        durationMs = item.durationMs, modifiedOnImport = item.modifiedOnImport, caption = item.caption,
        originalName = item.originalName, captureSha256 = sha, deleteAfter = item.deleteAfter,
        linkedIds = item.linkedIds, marksMs = item.marksMs, title = item.title, preview = item.preview,
        noteKind = item.noteKind, journalDay = item.journalDay, source = item.source, pageCount = item.pageCount,
    )

    /** Streams [content] into a new item container: tmp → fsync → rename into `files/`. Returns size and SHA-256. */
    internal fun writeBlob(id: ObjectId, content: ByteSource): Pair<Long, ByteArray> {
        val sha = VaultCrypto.streamingSha256()
        val size = writeContainer(ItemKind.BLOB, id, paths.tmpBlob(id), paths.blob(id)) { w ->
            val buffer = ByteArray(ContainerV2.CHUNK_SIZE)
            try {
                while (true) {
                    ensureUnlocked()
                    val n = content.read(buffer)
                    if (n < 0) break
                    w.write(buffer, 0, n)
                    sha.update(buffer, 0, n)
                }
            } finally {
                VaultCrypto.wipe(buffer)
            }
        }
        return size to sha.finish()
    }

    /** A thumbnail container (a placeholder for null), then both folders made durable. Returns its id. */
    internal fun writeThumbnail(thumbnail: ByteArray?): ObjectId {
        val thumbId = ObjectId.random(random)
        writeContainer(ItemKind.THUMBNAIL, thumbId, paths.tmpThumb(thumbId), paths.thumb(thumbId)) { w ->
            thumbnail?.let { w.write(it) }
        }
        fs.syncDirectory(paths.files)
        fs.syncDirectory(paths.thumbs)
        return thumbId
    }

    internal fun writeContainer(kind: ItemKind, id: ObjectId, tmpPath: String, finalPath: String, fill: (ContainerV2Writer) -> Unit): Long {
        val length = try {
            fs.openWrite(tmpPath).use { sink ->
                // What it is filled from can keep it waiting.
                val n = untilLock(ContainerV2Writer(sink, kind, context, id.toByteArray(), KeyRegionSealer.Wrapped(keys.wrappingKeyFor(kind)), random)) { w ->
                    fill(w)
                    w.finish()
                }
                sink.sync()
                n
            }
        } catch (e: Throwable) {
            runCatching { fs.delete(tmpPath) }
            throw e
        }
        fs.rename(tmpPath, finalPath)
        fs.setModifiedTime(finalPath, PathsV2.FIXED_MTIME)
        fs.setModifiedTime(finalPath.substringBeforeLast('/'), PathsV2.FIXED_MTIME)
        return length
    }

    /**
     * v1 §7.2 for this area's index record (§10.2): the whole `index` file
     * rewritten with this record sealed afresh and every other copied byte
     * for byte; pending; rename; committed. Key material the old index held
     * and the new one does not is wiped.
     *
     * §8.4: the one place that keeps `backup_only` tidy. An entry goes in the same commit as its item, so no way of
     * deleting can forget it, and an area known to be a decoy never gets the list.
     */
    internal fun commitIndex(
        next: ManifestV2,
        shrink: Boolean = false,
        /** Other areas' records written in the same commit: a parent setting up its decoy (§2). */
        others: Map<Int, SealedIndexRecord> = emptyMap(),
        /** Areas whose index records become random (a decoy deleted, the duress erase). */
        randomAreas: Set<Int> = emptySet(),
        /** Other areas' anchor records written with this commit's pending step (sealed, or random). */
        otherAnchors: Map<Int, ByteArray> = emptyMap(),
        /** P34.6: false for a sync's own commit, which must not be recorded as this phone's change (§26.5). */
        recordSync: Boolean = true,
        /** §26.8: items gone from [next] whose 30 days or timer ran out, not deleted by the owner now. */
        goneByItself: Set<ObjectId> = emptySet(),
        /** §27.4: only `smart` changes, so there is nothing new to back up or send. */
        smartOnly: Boolean = false,
    ) {
        refuseWhileMemoryMayLagDisk()
        val recorded = (if (recordSync) com.cairnlabs.core.sync.LocalRecord.apply(manifest, next, syncClock(), byItself = goneByItself, order = ::pendingChanges) else next)
            .let { if (isDecoyForBackup && it.backupOnly.isNotEmpty()) it.copy(backupOnly = emptyList()) else it.withTidyHolds() }
        // §27.3: here, and not in each caller, so whatever drops an item drops what its shards say of it.
        val plan = smartShards.prepare(manifest, recorded, smartOnly)
        val before = manifest.items
        try {
            writeIndex(plan.next, shrink, others, randomAreas, otherAnchors)
        } catch (e: Exception) {
            if (!memoryMayLagDisk) smartShards.discard(plan.written)
            throw e
        }
        smartShards.discard(plan.replaced)
        if (recordSync && plan.next.sync?.pending != null) runCatching { onChangeToSend?.invoke() }
        onItemsChanged?.let { tell -> if (plan.next.items !== before && listedIds(plan.next.items) != listedIds(before)) runCatching(tell) }
    }

    /** §27: this area's shards, read and written inside [change]. */
    internal val smartShards = SmartShards(this, fs)

    /** §27.7: other phones' shards already taken in a sync while this vault is open, so none is fetched twice. Memory only. */
    internal val othersShardsTaken = HashSet<ObjectId>()

    /** After a failed commit: the disk may already hold it, so what it names must stay (P12.3c 1.8). */
    internal val commitMayHaveLanded: Boolean get() = memoryMayLagDisk

    private fun writeIndex(
        next: ManifestV2,
        shrink: Boolean,
        others: Map<Int, SealedIndexRecord>,
        randomAreas: Set<Int>,
        otherAnchors: Map<Int, ByteArray>,
    ) {
        val sealed = IndexFileV2.sealRecord(next, area, keys.indexKey, vaultIdBytes, random)
        val current = IndexFileV2.parse(fs.readBytes(paths.index))
        val bytes = IndexFileV2.writeMany(current, others + (area to sealed), shrink, random, randomAreas)
        val nextCommit = Commit(next.generation, sealed.hash(), committed.headerHash)
        val itemsBefore = manifest.items

        tidyIfCutShort(paths.tmpIndex) {
            fs.writeDurably(paths.tmpIndex, bytes)                         // 1
            writeAnchor(VaultStateRecord(committed, nextCommit), otherAnchors) // 2
            memoryMayLagDisk = true // P12.3c 1.8: from here until memory catches up below
            fs.rename(paths.tmpIndex, paths.index)                          // 3
            fs.syncDirectory(paths.base)
            writeAnchor(VaultStateRecord(nextCommit, null))                 // 4
        }

        committed = nextCommit
        replaceManifest(next)
        memoryMayLagDisk = false
        for (p in listOf(paths.index, paths.state, paths.tmp, paths.base)) fs.setModifiedTime(p, PathsV2.FIXED_MTIME)
        // Here, so that no way of deleting an item can forget what the cache has of it, another phone's delete too. Best effort: every opening does it again.
        viewCopies.cache?.let { cache ->
            // A save that only adds or changes items, as one of an import of many, asks the folder nothing.
            val after = next.items
            if (itemsBefore !== after && (itemsBefore.size > after.size || itemsBefore.indices.any { itemsBefore[it].id != after[it].id })) try { tidyCache() } catch (_: Exception) {}
            try { cache.trim { !isLocked } } catch (_: Exception) {}
        }
    }

    /**
     * [save], and if a lock or the disk ends it part-way: its file in `tmp/` goes, and the times of the vault's files are the usual ones again. Else the phone would show until the app's next start
     * that something was being saved, a decoy for one, and when (Owner, 2026-12-28). The end of the app leaves that to the launch sweep. What the vault itself holds is settled at its next opening (§10.2).
     */
    private inline fun tidyIfCutShort(tmpFile: String, save: () -> Unit) {
        try {
            save()
        } catch (e: Exception) {
            for (p in listOf(tmpFile, paths.tmpState)) runCatching { if (fs.exists(p)) fs.delete(p) }
            runCatching { paths.usualTimes(fs) }
            throw e
        }
    }

    /** v1 §7.2 for `vault.hdr`, when this area's row changes: the anchor's header hash moves; the index does not. */
    internal fun commitHeader(next: HeaderV2) {
        refuseWhileMemoryMayLagDisk()
        val nextHash = AnchorV2.headerHash(next, area)
        val nextCommit = Commit(committed.generation, committed.manifestHash, nextHash)
        tidyIfCutShort(paths.tmpHeader) {
            fs.writeDurably(paths.tmpHeader, next.encode())                 // 1
            writeAnchor(VaultStateRecord(committed, nextCommit))            // 2
            memoryMayLagDisk = true // P12.3c 1.8: from here until memory catches up below
            fs.rename(paths.tmpHeader, paths.header)                        // 3
            fs.syncDirectory(paths.base)
            writeAnchor(VaultStateRecord(nextCommit, null))                 // 4
        }
        committed = nextCommit
        header = next
        memoryMayLagDisk = false
        for (p in listOf(paths.header, paths.state, paths.tmp, paths.base)) fs.setModifiedTime(p, PathsV2.FIXED_MTIME)
    }

    internal fun replaceManifest(next: ManifestV2) {
        // By identity: SecretBytes has no hash code, on purpose.
        val kept = next.secrets()
        for (s in manifest.secrets()) if (kept.none { it === s }) s.close()
        manifest = next
        // The vault locked meanwhile, and wiped the one before: whichever of the two came last sees the other.
        if (keys.isClosed) next.close()
    }

    /** This area's anchor record sealed afresh; every other copied byte for byte. */
    internal fun writeAnchor(record: VaultStateRecord, others: Map<Int, ByteArray> = emptyMap()) {
        val current = fs.readBytes(paths.state)
        val mine = AnchorV2.sealRecord(record, area, keys.stateKey, vaultIdBytes, random)
        fs.writeDurably(paths.tmpState, AnchorV2.write(current, others + (area to mine), random))
        fs.rename(paths.tmpState, paths.state)
        fs.syncDirectory(paths.base)
    }

    /**
     * v1 §9.1 with the v2 container: the 560-byte key region overwritten and
     * fsynced, then the file deleted. **The container is first moved into
     * `tmp/`** (both folders fsynced): a crash after the overwrite would
     * otherwise leave in `files/` a container whose key region opens under no
     * key, which §12's sweep must leave alone as possibly another area's, for
     * ever. In `tmp/`, the launch sweep finishes the job ([destroyTmp]).
     */
    internal fun destroy(path: String) = destroyContainer(fs, paths, path, random)

    internal companion object {
        /** How long an item stays in Recently deleted: 30 days (P16.2). */
        const val RETENTION_MS: Long = 30L * 24 * 60 * 60 * 1000

        /** §26.8: how much longer it stays at most, while this phone cannot hear whether another one restored it: 30 days. */
        const val HEAR_FIRST_MS: Long = 30L * 24 * 60 * 60 * 1000

        fun destroyContainer(fs: VaultFileSystem, paths: PathsV2, path: String, random: (Int) -> ByteArray) {
            if (!fs.exists(path)) return
            val dir = path.substringBeforeLast('/')
            val parked = "${paths.tmp}/${path.substringAfterLast('/')}"
            if (dir != paths.tmp) {
                fs.rename(path, parked)
                fs.syncDirectory(dir)
                fs.syncDirectory(paths.tmp)
            }
            destroyTmp(fs, parked, random)
        }

        /** Overwrites a container's key region in place (if it is long enough to have one), then deletes it. */
        fun destroyTmp(fs: VaultFileSystem, path: String, random: (Int) -> ByteArray) {
            if (fs.size(path) >= ContainerV2.HEADER_BYTES) {
                fs.overwriteDurably(path, ContainerV2.OFFSET_KEY_REGION.toLong(), random(ContainerV2.KEY_REGION_BYTES))
            }
            fs.delete(path)
        }
    }

    internal val committedCommit: Commit get() = committed

    /** For [Decoys] and the decoy operations beside this class. */
    internal val fsForDecoys: VaultFileSystem get() = fs
}
