package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.CLOUD_ITEMS
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncRevoke
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.AskedMeanwhile
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.sync.FilesOfOthers
import com.cairnlabs.core.sync.HeadToWrite
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.InTheWay
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.NoteAnswer
import com.cairnlabs.core.sync.PendingChanges
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.PushResult
import com.cairnlabs.core.sync.SetLook
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import com.cairnlabs.core.sync.isFoundPhoto
import com.cairnlabs.core.sync.isUnheard

/** What one [syncWithSet] did, for the screens (P34.6, P34.7). */
sealed interface VaultSyncOutcome {
    /** The area has no set to sync with, or is a decoy: nothing moved. */
    object NotAttached : VaultSyncOutcome

    /** Another phone stopped this one (§26.7). Sync is off for this area; nothing was deleted. */
    class Revoked(val proven: Boolean) : VaultSyncOutcome

    /**
     * §26.7: the owner is asked first. [about]: phones they removed on another account, which back up on this one, and this phone has no place in the set
     * here yet. Nothing was sent, and nothing is in the index: what is said there reaches those phones, a delete too. After [keepRemovedHere] or
     * [shareWithRemoved] the next sync goes on.
     */
    class AsksFirst(val about: List<DeviceView>) : VaultSyncOutcome

    class Synced(
        val received: Int,
        /** Another phone's changes were merged, so the screens must read the index again. */
        val changed: Boolean,
        val uploaded: Int,
        val removed: Int,
        val devices: List<DeviceView>,
        /** Deletes from another phone held for the owner (the mass-delete guard, §26.8). */
        val heldDeletes: Int,
        /** An older app wrote the set's head (§26.11): this phone uploads nothing until it is updated or removed. */
        val oldAppSeen: Boolean,
        /** P36.18: photos that are not backed up yet, since their smaller copy could not be made ([photosForDrive] says why). */
        val waiting: Int = 0,
        /** P36.18: items that were not sent and never will be, since their file is gone from this phone ([DriveFiles.lost]). */
        val lost: Int = 0,
        /** §8.4: items the list says are only in this set, and that are not there. They stay on the list. */
        val missingFromBackup: Int = 0,
        /** §8.4: items that are only in another backup, so this set does not have them ([DriveFiles.elsewhere]). None is lost. */
        val elsewhere: Int = 0,
        /** Step 2: items that this phone has only heard of, whose file is not on the set yet. None is missing: the next read asks again. */
        val notHereYet: Int = 0,
        /**
         * Step 2: the small files on the set that this sync knew of, those it read of and this phone's own. None is new to a job from now on
         * ([com.cairnlabs.core.backup.set.LockedLists.knows]). What another phone sent while this sync ran is not among them. Empty without the switch.
         */
        val smallOnSet: Set<String> = emptySet(),
        /** §26.7: as [AsksFirst.about], where this phone was in the set already: its own backup goes on meanwhile. */
        val askAbout: List<DeviceView> = emptyList(),
    ) : VaultSyncOutcome
}

/** P36.18: how a sync gets on, for the page and the state file. Called on the sync's thread; no key and no name. */
interface SyncWatch {
    /** Step 4, §26.7: nobody has to be asked before this phone goes on here. */
    fun goesOn() {}

    /** Photos' copies are being made and nothing goes up, until [uploading] or [recorded]. */
    fun making() {}

    /** Before an item's files go up. They count once a record names them. */
    fun uploading() {}

    /** A step is committed here ([itemsRecorded]). [moved]: it put something on Drive, or found that a job had. */
    fun recorded(moved: Boolean) {}

    companion object {
        val NONE = object : SyncWatch {}
    }
}

/** This area's place in a Drive set; null when it is in none, or another phone revoked it ([SyncState.takenOver]). */
val UnlockedVaultV2.activeSync: SyncState? get() = manifest.sync?.takeIf { !it.takenOver }

/** §26.7: another phone took over and the owner has not read so yet. */
val UnlockedVaultV2.takenOverUnread: Boolean get() = manifest.sync?.takenOverUnread == true

/** The owner read that another phone took over. */
fun UnlockedVaultV2.markTakenOverRead(): Unit = change {
    val s = manifest.sync ?: return@change
    if (s.takenOverUnread) commitIndex(manifest.copy(generation = manifest.generation + 1, sync = s.asTakenOver(read = true)), recordSync = false)
}

/**
 * P34.6: makes an area that backs up to Drive a device of the set [setId]
 * (§26.11, §26.12's first step), from its v1 set if it had one. Refused for
 * a decoy ([mayUseDriveSync]). Does nothing if already attached.
 *
 * P35.10: only the index is written here, so a run that stops keeps the one
 * `device_id`; the first [syncWithSet] after it writes this phone's `info`
 * and `snap`. A phone another one revoked joins again as a new device and
 * keeps what it knew (which photos are held as their Drive copy, which phones
 * were removed) and what its owner has not answered yet (§26.8, `held_deletes`).
 *
 * P36.18, §26.10: [quality], what the owner chose before there was a set, is in the same commit. At High or Saver every item
 * is then a change still to be sent, so that nothing but a finished copy, or a file that goes as it is, is ever ready to go;
 * but for what a repair made of loose files, which waits for the first sync ([LocalRecord.putAtJoin]). No job sends before that.
 * Opens no connection.
 */
fun UnlockedVaultV2.attachToSet(store: SyncStore, setId: ObjectId, now: () -> Long, quality: PhotoQuality = PhotoQuality.ORIGINAL): Unit = change {
    check(mayUseDriveSync) { "this area does not sync" }
    if (activeSync != null) return@change
    val fresh = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random).newDevice(setId)
    val before = manifest.sync
    val state = if (before == null) fresh else fresh.copy(clock = maxOf(fresh.clock, before.clock), meta = before.meta, contentAbsent = before.contentAbsent, heldDeletes = before.heldDeletes, asksFirst = before.asksFirst)
    var next = manifest.copy(generation = manifest.generation + 1, sync = state)
    if (quality != PhotoQuality.ORIGINAL) {
        next = LocalRecord.setQuality(next, quality.level, now()) ?: next
        // One that was in a set before hears first what the others changed since: its own old entries must not win.
        if (before == null) next = LocalRecord.putAtJoin(next, now(), ::pendingChanges)
    }
    // §26.7: the removals too, but for the mark that says it of this very phone ([SyncState.takenOver]).
    val removed = before?.revoked.orEmpty().filter { it.deviceId != before?.deviceId }
    // They were removed on another account, or long ago: not what a restore still has to remove here ([SyncState.removalsOwed]).
    if (removed.isNotEmpty()) next = next.copy(sync = next.sync?.copy(revoked = removed)?.owingNothing())
    commitIndex(next, recordSync = false)
    if (knowsOfRemoved) asksAboutPhone = true // until the first look
}

/**
 * P34.6, §26.6: one sync of this unlocked area with its set: pull, one
 * commit of what merged, push, one commit of this phone's new place. The keys
 * never leave the vault. Items another phone deleted lose their files here too.
 *
 * P35.10: **the change lock is never held while Drive is read or written**, so
 * the app works as usual during a sync. The set is read and its pieces are
 * downloaded first; then, under the lock, the same reads are merged with the
 * index as it is by then and committed; then this phone's side goes up, and
 * only what went up leaves `pending`. One sync runs at a time (the caller's).
 * A lock ends it at its next read or commit; nothing half done is committed.
 *
 * P36.18, §26.10: with a [maker] and a quality other than Original this phone's side goes up in steps: some copies are made,
 * they go up and into a change record, and their files leave the phone, until none is left to make. A photo that needs a
 * copy and has none is held back whole, whatever stops the sync, so its original never goes instead. [onQuality]: another
 * phone's choice of quality is about to be committed here, and again once it is; what was sealed for a job at the old one must
 * go. A throw ends the sync. What is ready goes first: copies are made here only when nothing is, since another thread
 * makes them meanwhile ([makeDriveCopies]). [watch] hears how it gets on.
 *
 * §8.4: [place], the account the set is on, says which of the list's holds this set is; the sync corrects that one for free.
 * [ownHead]: the highest generation of a v1 head this phone itself may have put there (§26.2, [SetSync]).
 *
 * docs/DESIGN_CLOUD_2.md, part B: with [cloudItems] the files of items that are not on this phone go on the list instead of being
 * downloaded, but for those of up to [smallFiles] bytes ([FilesOfOthers.LIST]). Without it nothing goes on the list here. [later]: previews that
 * the queue of downloads brings (part C), so that no sync goes through those of a whole vault. [waits]: files that a job left for the
 * next opening, by their names; they count as here where an item without a file would go (§26.8).
 */
fun UnlockedVaultV2.syncWithSet(
    store: SyncStore,
    device: SyncDevice,
    now: () -> Long,
    maker: PhotoJpegMaker? = null,
    onQuality: () -> Unit = {},
    watch: SyncWatch = SyncWatch.NONE,
    place: String? = null,
    ownHead: Long = 0,
    cloudItems: Boolean = CLOUD_ITEMS,
    smallFiles: Long = SetSync.SMALL_FILE_BYTES,
    later: (String) -> Boolean = { false },
    waits: (String) -> Boolean = { false },
): VaultSyncOutcome {
    val watched = com.cairnlabs.core.sync.UntilAsked(store)
    return try {
        syncOnce(watched, device, now, maker, onQuality, watch, place, ownHead, cloudItems, smallFiles, later, waits)
    } catch (e: AskedMeanwhile) {
        // §26.7: what went up before that phone came stays; what did not is still to be sent. Not to be seen in the listing yet, or gone again: another time.
        VaultSyncOutcome.AsksFirst(phonesToAskAbout(store, now).ifEmpty { throw DestinationException(Problem.UNREACHABLE) })
    }
}

private fun UnlockedVaultV2.syncOnce(
    store: com.cairnlabs.core.sync.UntilAsked, device: SyncDevice, now: () -> Long, maker: PhotoJpegMaker?, onQuality: () -> Unit, watch: SyncWatch, place: String?, ownHead: Long,
    cloudItems: Boolean, smallFiles: Long, later: (String) -> Boolean, waits: (String) -> Boolean,
): VaultSyncOutcome {
    if (!mayUseDriveSync || activeSync == null) return VaultSyncOutcome.NotAttached
    finishRemovals(store, now)
    onDriveForSure = emptyMap()
    // Before the set is listed: what another phone writes from here on may be missed.
    val listedAt = now()
    val reads = ReadOnce(store, ::ensureUnlocked)
    val pieces = VaultPieces(fsForSync, paths, ::opensAsPiece) { name -> waits(name) || (SyncNames.parse(name) as? SyncNames.Piece)?.let { viewCopies.of(it.id) } != null }
    val sync = SetSync(reads, syncKeys(), pieces, now, random, place, ownHead, if (cloudItems) FilesOfOthers.LIST else FilesOfOthers.FETCH, smallFiles, later) { stillNeeds(it) }
    sync.neverSent = lookForFiles().neverSent
    sync.sharedWith = sharedWith

    // §26.7: before anything is downloaded for nothing. Until the answer nothing goes up, comes in or leaves the set.
    sync.phonesToAskAbout(manifest.sync!!).let { about ->
        asksAboutPhone = about.isNotEmpty()
        if (about.isNotEmpty()) return VaultSyncOutcome.AsksFirst(about)
    }
    store.away = sync.notHereYet
    watch.goesOn()
    settleHeldDeletes(now())

    // 1. Everything the network is needed for. Its merge is thrown away: the index may change before step 2.
    val received = when (val first = sync.pull(manifest, manifest.itemsAsFound())) {
        is PullResult.Revoked -> {
            // Stop writing; keep everything on this phone (§26.7).
            syncedWith = null
            change {
                activeSync?.let { commitIndex(manifest.copy(generation = manifest.generation + 1, sync = it.asTakenOver(read = false)), recordSync = false) }
            }
            return VaultSyncOutcome.Revoked(first.proven)
        }
        is PullResult.Merged -> {
            sync.askIfNowhere(first)
            first.received
        }
    }

    // 2. The same reads, merged with the index as it is now.
    var changed = false
    var newQuality = false
    val r = change {
        activeSync ?: return@change null
        val r = sync.pull(manifest, manifest.itemsAsFound()) as? PullResult.Merged ?: return@change null
        val taken = takeIn(sync, r, now, listsFiles = cloudItems, evenIfNothingNew = true, onQuality)
        changed = taken.changed
        newQuality = taken.newQuality
        r
    } ?: return VaultSyncOutcome.NotAttached
    // One may have been sealed between the two.
    if (newQuality) onQuality()
    val listed = if (cloudItems) reads.list().keys.toHashSet() else emptySet()
    val removedPhones = removedPhonesWithWords(sync.removedHere, reads.list())
    reads.forget()
    // §26.8: every restore on the set is known now, so what was due in Recently deleted by then can go, and with this very push. Not known:
    // what an older app says in its head, or a record that could not be read. A file that could not be destroyed is the next sweep's.
    heardSetAt = if (r.oldAppHead == null && r.heardAll) listedAt else 0
    listsFirst = false
    val emptied = try { !duressEraseDue && purgeExpired(now()) > 0 } catch (e: Exception) { ensureUnlocked(); true }

    // 2b. §27.7: what other phones read from photos since, so this one does not read them again. Through [reads], so no
    // byte of it is written after a lock.
    val records = activeSync?.deviceId?.let { me -> runCatching { takeOthersWords(reads, me, now(), notFrom = r.askAbout.mapTo(HashSet()) { it.id }) }.getOrNull() }

    // 3. This phone's side, in one step or, while photos need copies, in several.
    val onDrive = sync.listForPush()
    sync.neverSent = lookForFiles(onDrive).neverSent
    val steps = maker != null
    // Drive has one form of these: nothing more to make, also when a lock seals what waits.
    driveHolds = if (steps) photosOnSet(onDrive) else emptySet()
    val me = activeSync?.deviceId ?: return VaultSyncOutcome.NotAttached
    // A new set's first step only takes this phone's place, so that whatever stops the next ones, a job can go on without keys.
    var making = steps && !sync.isUnannounced(me)
    var uploaded = 0
    var removed = 0
    var left: Set<ObjectId>
    var stopped: Boolean
    while (true) {
        val made = if (making && !hasReady(onDrive)) {
            watch.making()
            makeDriveCopies(maker!!, now, COPIES_A_STEP, onDrive)
        } else {
            null
        }
        val pushed = pushStep(sync, onDrive, device, now, steps, watch) ?: return VaultSyncOutcome.NotAttached
        val progress = pushed.uploaded > 0 || pushed.sent.isNotEmpty() || pushed.removed > 0
        if (!pushed.stopped) watch.recorded(progress)
        uploaded += pushed.uploaded
        removed += pushed.removed
        left = pushed.waiting
        stopped = pushed.stopped
        if (steps && !pushed.stopped) freeSentCopies(reads, onDrive)
        if (left.isEmpty() || pushed.stopped) break
        val moved = !making || made != null && (made.changed > 0 || made.asTheyAre > 0) || progress
        // Another phone may take this one's place in the hours a first backup can take (§26.7): the next pull settles that.
        if (!moved || store.isThere(SyncNames.revoked(me))) break
        making = true
    }
    val small = HashSet<String>()
    if (cloudItems) {
        activeSync?.let { setLook = sync.look(it, onDrive.keys, readsSeen = false) }
        val index = manifest
        val copies = index.driveCopies()
        val own = index.items.mapTo(HashSet()) { SyncNames.blob(copies[it.id]?.id ?: it.id) }
        for ((name, size) in onDrive) if (size <= smallFiles && (name in listed || name in own)) small += name
    }
    if (r.oldAppHead == null && place != null) {
        syncedWith = activeSync?.let { it.setId to place }
        lookWhatDriveHasForSure(sync, store, device, place, now, r.missingFromBackup)
    }

    // 5. §27.7: what a phone removed from the set left there, once this phone's own results on the set cover it.
    if (!stopped) clearWordsOfRemoved(reads, removedPhones, records)
    return VaultSyncOutcome.Synced(
        received = received,
        changed = changed || emptied,
        uploaded = uploaded,
        removed = removed,
        devices = r.devices,
        heldDeletes = r.held?.ops?.size ?: 0,
        oldAppSeen = r.oldAppHead != null,
        waiting = left.size,
        lost = driveFiles?.lost.orEmpty().let { lost -> manifest.items.count { it.id in lost } },
        missingFromBackup = r.missingFromBackup.size,
        elsewhere = (driveFiles?.elsewhere.orEmpty() - r.missingFromBackup).let { away -> manifest.items.count { it.id in away } },
        notHereYet = driveFiles?.onItsWay.orEmpty().let { coming -> manifest.items.count { it.id in coming } },
        smallOnSet = small,
        askAbout = r.askAbout,
    )
}

/** What [takeIn] did. [changed]: another phone's changes, or its files on the list, are in the index now. */
private class TakenIn(val changed: Boolean, val newQuality: Boolean)

/**
 * Under the change lock: the commit of what [r], a pull of [sync] from this very index, merged; then the files of the items it took
 * away. [onQuality] as in [syncWithSet], and to be called again after the lock when [TakenIn.newQuality] says so. [listsFiles]: the
 * pull put on the list what is not here. Unless [evenIfNothingNew], nothing is saved when the index says all of it already.
 */
private fun UnlockedVaultV2.takeIn(sync: SetSync, r: PullResult.Merged, now: () -> Long, listsFiles: Boolean, evenIfNothingNew: Boolean, onQuality: () -> Unit): TakenIn {
    val state = activeSync ?: return TakenIn(changed = false, newQuality = false)
    val heard = r.state.seen != state.seen
    val before = manifest.items
    val copies = copiesFoundAsItems(manifest, r) { fsForSync.exists(paths.blob(it)) }
    val copiesBefore = state.meta.items.mapNotNull { m -> m.driveCopy?.let { m.id to it.id } }.toMap()
    // Step 2: these are asked for again at the next read, and count as missing nowhere.
    notCome = r.notHereYet - r.state.unsentItems()
    // P35.28: with the merge, so a head is due from this commit on, whatever stops the push.
    val newQuality = r.state.meta.quality != state.meta.quality
    // Before the commit: stopped in between, the job has less to send, never the wrong files.
    if (newQuality) onQuality()
    val merges = heard || copies.isNotEmpty()
    // Without a merge no head is due either, and the same lists read twice must leave the same index.
    val clock = if (merges || evenIfNothingNew) sync.clockForHead(r.state, merged = merges) else r.state.clock
    // §26.14: from here on no copy leaves a phone unchecked. While a phone with an older app is in the set that is not so,
    // whatever its copies' clocks say, so it starts again once there is none.
    val checkedFrom = if (!r.allKnowBackupOnly) 0 else state.copiesCheckedFrom.takeIf { it != 0L } ?: Hlc.next(clock, now())
    val said = r.state.copy(clock = clock, copiesCheckedFrom = checkedFrom)
    // §26.12: only a restore can owe a removal. One that is heard of here was made by another phone.
    val merged = if (state.removalsOwed.isEmpty()) said.owingNothing() else said
    val newOnList = listsFiles && (r.backupOnly != manifest.backupOnly || r.nowhere.isNotEmpty())
    if (!evenIfNothingNew && copies.isEmpty() && merged == state && !newOnList) return TakenIn(changed = false, newQuality = false)
    val next = manifest.copy(
        generation = manifest.generation + 1,
        items = if (copies.isEmpty()) r.shared.items else r.shared.items.filter { it.id !in copies },
        albums = r.shared.albums,
        areaSettings = r.shared.settings,
        sync = if (copies.isEmpty()) merged else merged.withoutItems(copies),
        backupOnly = r.backupOnly,
    )
    commitIndex(keepCopiesThatAreHere(next, copiesBefore, now), recordSync = false)
    destroyGone(before, copiesBefore)
    return TakenIn(changed = heard || newOnList, newQuality)
}

/** Without anything of the items [ids], which were never the photos they looked like. What waited to be said of one would make it an item on every phone. */
private fun SyncState.withoutItems(ids: Set<ObjectId>): SyncState {
    val ops = pending?.ops.orEmpty()
    val left = ops.filter { it.targetItem == null || it.targetItem !in ids }
    // A sealed record that no job has sent knows the waiting changes by how many they are: under a new number it counts none of them.
    val next = if (left.size == ops.size) this else copy(nextN = nextN + 1, pending = SyncChange(left).takeIf { left.isNotEmpty() })
    return next.copy(meta = meta.copy(items = meta.items.filter { it.id !in ids }))
}

/** How a merge of lists that a job fetched ended ([mergeLists]). */
internal sealed interface ListsMerge {
    /** This area is in no set, or in another one than the lists are of: nothing was read. */
    object NotAttached : ListsMerge

    /** The set has no place of this phone, as these lists have it: only a sync of the open vault can go on. Nothing changed. */
    object NoPlace : ListsMerge

    /** Another phone took this one's place (§26.7), as in [VaultSyncOutcome.Revoked]. */
    object Revoked : ListsMerge

    /**
     * A photo is here only as a smaller copy, and by these lists its record names another form by now, which the set has: the original, as a rule. Only a
     * sync with the network can bring that one ([betterOnSet]), so nothing was merged and nothing changed: the lists still say it at the next opening.
     */
    object NeedsFile : ListsMerge

    /** Nobody else has ever written to the set, so there was nothing to merge, and the names say it all. Nothing changed. */
    object Alone : ListsMerge

    /** §26.7: phones removed on another account are in this set, and the owner is asked about them before anything of the lists counts. Nothing changed. */
    class AsksFirst(val about: List<DeviceView>) : ListsMerge

    /** [changed]: the index was saved, with something the screens have to read. */
    class Done(val changed: Boolean, val merged: PullResult.Merged) : ListsMerge
}

/**
 * docs/DESIGN_CLOUD_2.md, part B, "at opening": the lists that a job fetched while the vault was locked, merged with the index as it is
 * now, in one commit, and with no network: [store] reads one folder of this phone, which has everything that the merge reads. A file
 * that is not here goes on the list. A name that [store] lists and does not have ends it as a lost network does, and nothing changed.
 *
 * [listedAt] is when the set was listed. §26.8: only what that listing knew of counts as heard, and only if it was all of it. The same
 * lists merged twice change nothing. [noUse]: files that [fetchBetter] found do not open; they count as not there. It never says that this phone has synced: whoever frees a file, or lets go of a folder, needs a real one.
 */
internal fun UnlockedVaultV2.mergeLists(store: SyncStore, setId: ObjectId, listedAt: Long, place: String, now: () -> Long, ownHead: Long = 0, noUse: Set<String> = emptySet(), onQuality: () -> Unit = {}): ListsMerge {
    if (!mayUseDriveSync || activeSync?.setId != setId) return ListsMerge.NotAttached
    val sync = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random, place, ownHead, FilesOfOthers.LIST_ONLY)
    var newQuality = false
    val end = change {
        val me = activeSync?.takeIf { it.setId == setId }?.deviceId ?: return@change ListsMerge.NotAttached
        val names = store.list()
        // §26.12: the phones that the owner did not want to keep go first, and that needs the network.
        if (activeSync?.removalsOwed.orEmpty().isNotEmpty()) return@change ListsMerge.NoPlace
        // Lists from before it took its place would read as "somebody deleted the set" (§26.6).
        if (SyncNames.revoked(me) !in names && (SyncNames.info(me) !in names || SyncNames.snap(me) !in names || SyncNames.KEYS !in names)) return@change ListsMerge.NoPlace
        if (SetSync.isAlone(names.keys, me)) {
            // No record was fetched: there is none of another phone, so all of them are heard as of that moment.
            if (listedAt <= now()) heardSetAt = maxOf(heardSetAt, listedAt)
            setLook = SetLook(
                setId, place, others = emptySet(), coveredUpTo = Long.MAX_VALUE,
                ownLogs = names.keys.mapNotNullTo(HashSet()) { (SyncNames.parse(it) as? SyncNames.Log)?.n },
            ).orYounger(setLook)
            return@change ListsMerge.Alone
        }
        // §26.7: as a sync does. The answer needs the network, so nothing changes at an opening without it.
        val about = sync.phonesToAskAbout(manifest.sync!!)
        asksAboutPhone = about.isNotEmpty()
        if (about.isNotEmpty()) return@change ListsMerge.AsksFirst(about)
        settleHeldDeletes(now())
        when (val r = sync.pull(manifest, manifest.itemsAsFound())) {
            is PullResult.Revoked -> {
                syncedWith = null
                activeSync?.let { commitIndex(manifest.copy(generation = manifest.generation + 1, sync = it.asTakenOver(read = false)), recordSync = false) }
                ListsMerge.Revoked
            }
            is PullResult.Merged -> {
                if (betterOnSet(r, names - noUse)) return@change ListsMerge.NeedsFile
                val taken = takeIn(sync, r, now, listsFiles = true, evenIfNothingNew = false, onQuality)
                newQuality = taken.newQuality
                // A phone whose time was set back since says nothing by it.
                if (r.oldAppHead == null && r.heardAll && listedAt <= now()) heardSetAt = maxOf(heardSetAt, listedAt)
                activeSync?.let { setLook = sync.look(it, names.keys, readsSeen = true)?.orYounger(setLook) }
                ListsMerge.Done(taken.changed, r)
            }
        }
    }
    if (newQuality) onQuality()
    return end
}

/**
 * docs/PLAN_CLOUD_3.md, job 5: whether [merged], a merge of fetched lists, names a form of a photo that [onSet] has, while only another copy is here.
 * No file comes with such a merge, so [keepCopiesThatAreHere] would take that form for one that is nowhere, and tell every phone that the
 * smaller copy counts. Not for one on the list (§8.4): that says where its file is.
 */
private fun UnlockedVaultV2.betterOnSet(merged: PullResult.Merged, onSet: Map<String, Long>): Boolean {
    val here = manifest.driveCopies()
    if (here.isEmpty()) return false
    val named = merged.shared.meta.items.associate { it.id to it.driveCopy }
    val listed = merged.backupOnly.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
    return merged.shared.items.any { item ->
        val had = here[item.id]?.id ?: return@any false
        val copy = named[item.id]
        val form = copy?.id ?: item.id
        form != had && item.pendingFold == null && item.id !in listed &&
            onSet[SyncNames.blob(form)] == ContainerV2.containerSize(ItemKind.BLOB, copy?.plaintextSize ?: item.plaintextSize) &&
            !fsForSync.exists(paths.blob(form)) && !fsForSync.exists(paths.blob(item.id)) && fsForSync.exists(paths.blob(had))
    }
}

/**
 * After [ListsMerge.NeedsFile], with the network at hand: the files that such a merge lacks come from [store], and nothing else is changed or sent. Not under the
 * change lock, so nobody waits for the network. The next [mergeLists] finds them here. The names of those that came and do not open.
 */
internal fun UnlockedVaultV2.fetchBetter(store: SyncStore, setId: ObjectId, place: String, now: () -> Long, ownHead: Long = 0): Set<String> {
    if (!mayUseDriveSync || activeSync?.setId != setId) return emptySet()
    return SetSync(ReadOnce(store, ::ensureUnlocked), syncKeys(), VaultPieces(fsForSync, paths, ::opensAsPiece), now, random, place, ownHead, FilesOfOthers.LIST, smallUpTo = 0, later = { true })
        .also { it.pull(manifest, manifest.itemsAsFound()) }.doesNotOpen
}

private fun UnlockedVaultV2.opensAsPiece(file: com.cairnlabs.core.io.FileSource, piece: ObjectId, content: Long): Boolean = opensWhole(file, piece, content)

/** §26.14: a sync with the set [setId] on the account [place] ended since this unlock, and Drive backup did not start anew since. */
internal fun UnlockedVaultV2.hasSyncedWith(setId: ObjectId, place: String?): Boolean =
    syncedWith?.let { (set, account) -> set == setId && account.equals(place, ignoreCase = true) } == true

/**
 * §26.14: only with items in a folder too, where it decides whether the folder may go. The note first and the others' after it,
 * as before a free: a phone that is about to delete the set asked who needs it before this one did, maybe.
 */
private fun UnlockedVaultV2.lookWhatDriveHasForSure(sync: SetSync, store: SyncStore, device: SyncDevice, place: String, now: () -> Long, missing: Set<ObjectId>) {
    val inFolder = manifest.backupOnly.filter { it.kind == BackupHold.FOLDER }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
    if (inFolder.isEmpty()) return
    val there = sync.heldHere(manifest).filter { it.id in inFolder && it.id !in missing }
    if (there.isEmpty()) return
    val may = try {
        relyOnSet(store, device, place, emptyList(), now) == NoteAnswer.May
    } catch (e: DestinationException) {
        false // the sync itself is done
    }
    // Drive's own fingerprints came with the listing: no call.
    if (may) onDriveForSure = there.associate { it.id to SeenOnDrive(it, store.fingerprint(SyncNames.blob(it.copy?.id ?: it.id))) }
}

/** P36.18: at most this many copies are made, and files sent, before a change record says so and the copies leave the phone. */
private const val COPIES_A_STEP = 25

/** P36.18: nor more than about this much, so that a few long videos do not hold back the record of what is there. */
private const val BYTES_A_STEP = 64L * 1024 * 1024

/** P36.18: something is ready to go up now, so nothing has to be made for it first. */
private fun UnlockedVaultV2.hasReady(onDrive: Map<String, Long>): Boolean {
    val index = manifest
    val state = index.sync ?: return false
    val unsent = state.unsentItems()
    val lost = driveFiles?.neverSent.orEmpty()
    val out = photosWaiting(index, onDrive, lost)
    return index.items.any { it.id in unsent && it.id !in out && it.id !in lost && it.pendingFold == null }
}

/** One push from one snapshot of the index, and the commit of this phone's new place. Null when the area is in no set any more. */
private fun UnlockedVaultV2.pushStep(sync: SetSync, onDrive: Map<String, Long>, device: SyncDevice, now: () -> Long, steps: Boolean, watch: SyncWatch): PushResult? {
    val atQuality = steps && PhotoQuality.of(activeSync?.meta?.quality ?: 0) != PhotoQuality.ORIGINAL
    val me = activeSync?.deviceId ?: return null
    val placeFirst = atQuality && sync.isUnannounced(me)
    val sent = change {
        nameWhatIsHeld(sync, onDrive, now)
        // What this push leaves out has a change to come, in the index before anything goes up (§26.6). A file that is gone
        // is left out like a photo that waits, only for good; deleted by the owner, its change goes with the deletion.
        val lost = findFiles(onDrive = onDrive).also { driveFiles = it }.neverSent
        sync.neverSent = lost
        val out = lost + (if (steps) photosWaiting(manifest, onDrive, lost) else emptySet()) + if (placeFirst) sync.notOnSet(manifest, onDrive) else emptySet()
        val next = if (out.isEmpty()) manifest else LocalRecord.putAgain(manifest, out, now(), unheardBelow = true, byItself = true, order = ::pendingChanges)
        if (next !== manifest) commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
        // §27.7: from this commit on, with the shards that the push is about to send.
        manifest.also { smartShards.onSet.sending(it) }
    }
    val state = sent.sync?.takeIf { !it.takenOver } ?: return null
    // A head is made only when nothing is mid-fold (§24.9).
    val lost = sync.neverSent + driveFiles?.onItsWay.orEmpty()
    val pushed = sync.push(
        sent, device,
        head = if (sent.items.any { it.pendingFold != null }) null else ({
            // P35.28: the clock of the index the head shows, already committed ([SetSync.headStands]).
            val generation = state.clock
            HeadToWrite(
                BackupSetV1.writeHead(
                    // An older app reads only the head, so it names what is on Drive: the copy, where a photo has one (§26.10).
                    (if (lost.isEmpty()) sent else sent.copy(items = sent.items.filter { it.id !in lost })).withCopies(sent.driveCopies()),
                    area, keys.indexKey, keys.backupInfoKey, vaultId,
                    state.setId.toByteArray(), generation, now(), random,
                ),
                generation,
            )
        }),
        placeFirst = placeFirst,
        waiting = { onSet -> if (steps) stepLeavesOut(sent, onSet, lost) else emptySet() },
        onUpload = watch::uploading,
    )

    // 4. This phone's new place; what changed during the push stays waiting for the next one.
    change {
        val current = activeSync ?: return@change
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = afterPush(current, state, pushed, ::pendingChanges)), recordSync = false)
    }
    return pushed
}

/**
 * §26.10: what the merge made of the index, [next], may name another form of a photo than the copy that is on this phone
 * ([copiesBefore]). Where that form is, [SetSync.pull] has brought it by now. Where it is not, as when it went to another
 * account, the copy here may be the only file there is: the record goes on naming it, or the next sweep would take it. The
 * other phones hear of it, unless the photo has a delete waiting: a change now would answer for the owner.
 */
private fun UnlockedVaultV2.keepCopiesThatAreHere(next: ManifestV2, copiesBefore: Map<ObjectId, ObjectId>, now: () -> Long): ManifestV2 {
    if (copiesBefore.isEmpty()) return next
    val state = next.sync ?: return next
    val old = manifest.driveCopies()
    val copies = next.driveCopies()
    val kept = next.items.filter { item ->
        val had = copiesBefore[item.id] ?: return@filter false
        val named = copies[item.id]?.id ?: item.id
        named != had && !fsForSync.exists(paths.blob(named)) && !fsForSync.exists(paths.blob(item.id)) && fsForSync.exists(paths.blob(had))
    }.mapNotNull { item -> old[item.id]?.let { item.id to it } }.toMap()
    if (kept.isEmpty()) return next
    val waiting = state.heldDeletes?.ops.orEmpty().mapNotNullTo(HashSet()) { it.targetItem }
    val quiet = next.copy(sync = state.copy(meta = state.meta.copy(items = state.meta.items.map { m -> kept[m.id]?.takeIf { m.id in waiting }?.let { m.copy(driveCopy = it) } ?: m })))
    val told = kept.filterKeys { it !in waiting }.mapValues { (id, copy) -> ItemMeta(id, supersedes = state.meta.item(id)?.supersedes, driveCopy = copy) }
    return LocalRecord.setCopies(quiet, told, now(), ::pendingChanges)
}

/**
 * §26.10: Drive has one form of a photo, and that one stays. The record of a listed photo may name another, a smaller copy that
 * went to another account or the original there: this set has the form that the list says. Then the record names that one, or
 * nothing about the photo could be sent here, not even the change that keeps it from a delete (§26.9). Under the change lock.
 */
private fun UnlockedVaultV2.nameWhatIsHeld(sync: SetSync, onDrive: Map<String, Long>, now: () -> Long) {
    val meta = manifest.sync?.meta ?: return
    val copies = manifest.driveCopies()
    val other = sync.heldHere(manifest).filter { held ->
        val named = copies[held.id]
        named != held.copy && SyncNames.blob(named?.id ?: held.id) !in onDrive && SyncNames.blob(held.copy?.id ?: held.id) in onDrive &&
            !fsForSync.exists(paths.blob(held.id))
    }
    if (other.isEmpty()) return
    val next = LocalRecord.setCopies(manifest, other.associate { it.id to ItemMeta(it.id, supersedes = meta.item(it.id)?.supersedes, driveCopy = it.copy) }, now(), ::pendingChanges)
    if (next !== manifest) commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
}

/**
 * The photos that may not go up yet, and the changes past [COPIES_A_STEP] files or [BYTES_A_STEP]: a change record after
 * every step means that a backup of days that stops half-way can be restored up to there, and counted.
 */
private fun UnlockedVaultV2.stepLeavesOut(index: ManifestV2, onSet: Map<String, Long>, lost: Set<ObjectId>): Set<ObjectId> {
    val out = photosWaiting(index, onSet, lost)
    val state = index.sync ?: return out
    val unsent = state.unsentItems()
    val copies = index.driveCopies()
    val more = index.items.filter { it.id in unsent && it.id !in out && it.id !in lost && it.pendingFold == null && SyncNames.blob(copies[it.id]?.id ?: it.id) !in onSet }
    var files = 0
    var bytes = 0L
    // Always one at least, however big.
    val now = more.takeWhile {
        val fits = files == 0 || (files < COPIES_A_STEP && bytes < BYTES_A_STEP)
        files++
        bytes += copies[it.id]?.plaintextSize ?: it.plaintextSize
        fits
    }.size
    return if (now == more.size) out else out + more.drop(now).map { it.id }
}

/** P36.18: the photos still waiting as changes that Drive holds already, as their original or as a copy of any level. */
private fun UnlockedVaultV2.photosOnSet(onDrive: Map<String, Long>): Set<ObjectId> {
    val index = manifest
    val state = index.sync ?: return emptySet()
    val unsent = state.unsentItems()
    val copies = index.driveCopies()
    return index.items.filter { it.id in unsent && it.mediaType == ItemV2.MEDIA_PHOTO && SyncNames.blob(copies[it.id]?.id ?: it.id) in onDrive }.mapTo(HashSet()) { it.id }
}

/**
 * The state after a push made from [sent] ended as [pushed], when commits may have moved it on to [current]
 * meanwhile. P36.18: what went up is known by its changes, not by their number, since a push may leave some out and a copy
 * made meanwhile puts its photo anew. `removals` only grow (LocalRecord), so what is past [sent]'s part is new.
 */
internal fun afterPush(current: SyncState, sent: SyncState, pushed: PushResult, order: (SyncState) -> PendingChanges? = { null }): SyncState {
    val left = current.pending?.ops.orEmpty().let { ops -> if (pushed.sent.isEmpty()) ops else ops.filter { it !in pushed.sent } }
    // One sync runs at a time, and nothing else moves `seen`.
    val next = current.copy(nextN = pushed.state.nextN, seen = pushed.state.seen, removals = pushed.state.removals + current.removals.drop(sent.removals.size))
    // Under a new number no sealed record counts them any more.
    val ops = if (next.nextN == current.nextN) left else order(next)?.arrange(left) ?: left
    return next.copy(pending = SyncChange(ops).takeIf { ops.isNotEmpty() })
}

/**
 * [store], answering a second pull from what the first one read, so that one needs no network: records and the
 * listing, never a piece's bytes (they are on the phone by then). A failed read fails the same way again. [forget]
 * ends that: the push lists and reads afresh. Every call first asks [check], which throws once the vault is locked:
 * no downloaded byte is written after a lock, and no new file starts up. One already going up is let finish, since
 * stopping a long video would send it again from zero.
 */
private class ReadOnce(private val store: SyncStore, private val check: () -> Unit) : SyncStore by store {
    private var listing: Map<String, Long>? = null
    private val records = HashMap<String, Result<ByteArray>>()
    private var head: Result<ByteArray>? = null
    private var keep = true

    fun forget() {
        keep = false
        listing = null
        records.clear()
        head = null
    }

    override fun list(): Map<String, Long> {
        check()
        return listing ?: store.list().also { if (keep) listing = it }
    }

    /** Always asked afresh, so never under the change lock. */
    override fun isThere(name: String): Boolean {
        check()
        return store.isThere(name)
    }

    /** As [isThere]. */
    override fun find(name: String): Long? {
        check()
        return store.find(name)
    }

    override fun read(name: String): ByteArray {
        check()
        if (!keep) return store.read(name)
        return records.getOrPut(name) { runCatching { store.read(name) } }.getOrThrow().also { check() }
    }

    override fun write(name: String, bytes: ByteArray) { check(); store.write(name, bytes) }
    override fun upload(name: String, source: RandomAccessSource) { check(); store.upload(name, source) }
    override fun delete(name: String) { check(); store.delete(name) }

    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
        check()
        // Asked again once the bytes are here: a lock meanwhile must keep them from being written to the vault.
        if (!keep || name != SyncNames.HEAD) return store.readRange(name, from, toInclusive).also { check() }
        return (head ?: runCatching { store.readRange(name, from, toInclusive) }.also { head = it }).getOrThrow()
    }
}

/**
 * The files of the items of [before] that the commit just made left out, and their Drive copies ([copiesBefore]). After
 * the commit, so a crash leaves an orphan for the sweep, never a hole; and not a file a kept photo opens from.
 */
private fun UnlockedVaultV2.destroyGone(before: List<ItemV2>, copiesBefore: Map<ObjectId, ObjectId>) {
    val kept = manifest.items.mapTo(HashSet()) { it.id }
    val gone = before.filter { it.id !in kept }
    if (gone.isEmpty()) return
    val used = blobsInUse()
    for (item in gone) {
        for (id in listOfNotNull(item.id, copiesBefore[item.id])) {
            if (paths.blob(id) !in used) runCatching { destroy(paths.blob(id)) }
        }
        runCatching { destroy(paths.thumb(item.thumbId)) }
    }
}

/** P35.17: what [SetSync.pull] takes as found: only before the first merge with the set. */
private fun ManifestV2.itemsAsFound(): Set<ObjectId> {
    val state = sync?.takeIf { it.seen.isEmpty() } ?: return emptySet()
    // Or the owner did something to it since, or it went to another account first: the rest is still as the repair left it.
    return items.filter { it.isAsFound(state) || it.isUnheard(state.meta.item(it.id)) }.mapTo(HashSet()) { it.id }
}

/** An item as a repair makes it of a loose file, that nobody has touched since: what it is and how big, and nothing else. */
private fun ItemV2.isAsFound(state: SyncState): Boolean {
    val m = state.meta.item(id)
    return createdAt == 0L && originalName.isEmpty() && caption.isEmpty() && title.isEmpty() && preview.isEmpty() && !favourite &&
        albumIds.isEmpty() && linkedIds.isEmpty() && marksMs.isEmpty() && deletedAt == 0L && deleteAfter == 0L && noteKind == 0L &&
        journalDay == 0 && source == 0L && pendingFold == null &&
        (m == null || (m.clocks.isEmpty() && m.albumClocks.isEmpty() && m.driveCopy == null && m.supersedes == null))
}

/**
 * P35.16, §26.10: a repair that lost the index also finds the Drive copies of photos as files of their own. Sent as
 * items they would be a second picture of each photo on every phone. The ids of those [before] held that the merge [r]
 * shows to be the copy of a photo that is live: they leave the index, and the photo opens from the file, which stays.
 * Anything less sure keeps the item: the photo is gone or in Recently deleted; the set itself
 * or anything here uses the id as an item; the sizes differ; the file is not here.
 */
private fun copiesFoundAsItems(before: ManifestV2, r: PullResult.Merged, isHere: (ObjectId) -> Boolean): Set<ObjectId> {
    val state = before.sync?.takeIf { it.seen.isEmpty() } ?: return emptySet()
    val found = before.items.filter { it.id !in r.namedByOthers && it.isFoundPhoto(state.meta.item(it.id)) }.associateBy { it.id }
    if (found.isEmpty()) return emptySet()
    val live = r.shared.items.associateBy { it.id }
    val waiting = r.state.heldDeletes?.ops.orEmpty().mapNotNullTo(HashSet()) { it.targetItem }
    val used = r.shared.items.flatMapTo(HashSet()) { it.linkedIds }
    r.shared.albums.mapNotNullTo(used) { it.coverItemId }
    return r.shared.meta.items.mapNotNullTo(HashSet()) { m ->
        val copy = m.driveCopy ?: return@mapNotNullTo null
        val item = found[copy.id] ?: return@mapNotNullTo null
        val photo = live[m.id] ?: return@mapNotNullTo null
        copy.id.takeIf {
            photo.id != item.id && photo.mediaType == ItemV2.MEDIA_PHOTO && photo.deletedAt == 0L && photo.pendingFold == null &&
                // One the owner is asked about reads from its original, so the copy beside it is no second picture either.
                (photo.id !in waiting || isHere(photo.id)) && item.id !in used && item.plaintextSize == copy.plaintextSize && isHere(it)
        }
    }
}

private fun UnlockedVaultV2.syncKeys() = SyncKeys(keys.syncKey, keys.backupInfoKey, vaultId, area)

/**
 * §26.8, P34.7: the owner's answer to deletes another phone made that the
 * mass-delete guard held back. [keep] true puts the items back for every
 * phone (sent at the next sync); false lets the deletes through here, and
 * the files of items now gone are destroyed after the commit. Not while
 * this phone is removed from the set (§26.7): nobody is asked then, and the
 * question waits until it joins again.
 */
fun UnlockedVaultV2.decideHeldDeletes(keep: Boolean, nowMs: Long, count: Int? = null): Unit = change {
    if (!mayUseDriveSync) return@change
    val s = activeSync ?: return@change
    if (s.heldDeletes == null) return@change
    val before = manifest.items
    val copiesBefore = s.meta.items.mapNotNull { m -> m.driveCopy?.let { m.id to it.id } }.toMap()
    val asked = s.heldDeletes.ops.mapNotNullTo(HashSet()) { it.targetItem }
    // Held deletes only ever get more. A sync that held others since the question leaves them all waiting: the page asks again.
    if (!keep && count != null && asked.size != count) return@change
    val answered = if (keep) LocalRecord.keepHeld(manifest, nowMs) else LocalRecord.applyHeld(manifest, nowMs)
    // §26.10: while the delete waited, the name of the copy that is here was this index's alone ([keepCopiesThatAreHere]). Now it is told,
    // or the records go on naming a file that is nowhere, and whoever joins gets a photo without one. It answers nothing: a date is
    // repeated, and what another phone did since, a delete for good too, still wins.
    val copies = answered.driveCopies()
    val onlyAsCopy = answered.items.filter { i -> i.id in asked && copies[i.id]?.let { fsForSync.exists(paths.blob(it.id)) } == true && !fsForSync.exists(paths.blob(i.id)) }
    // What this phone named meanwhile was told below the delete, but for the few that had no room there.
    val silent = if (keep) LocalRecord.namedInSilence(manifest) else emptySet()
    val next = LocalRecord.tellCopies(answered, onlyAsCopy.mapTo(HashSet()) { it.id } + silent, nowMs, ::pendingChanges)
    commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
    if (!keep) destroyGone(before, copiesBefore)
}

/**
 * §26.7, P34.7: "Remove" on the Devices page. [target] stops writing to the
 * set at its next sync; what it wrote up to [afterN] (what this phone has
 * merged of it) still counts. Its phone keeps everything it holds.
 *
 * A phone that was removed itself writes nothing more, this neither: the others no longer waited for it, so what it has not
 * merged of [target] may be deletes whose files are gone, and they must go on counting. The sync that follows tells the owner.
 */
fun UnlockedVaultV2.removeSyncDevice(store: SyncStore, target: ObjectId, afterN: Long, now: () -> Long) {
    if (!mayUseDriveSync) return
    // Those that the restore was to remove (§26.12), before this one uses the number that says they are owed.
    if (finishRemovalOf(store, target, now)) return
    removeFromSet(store, target, afterN, now, wholeOrNot = false)
}

private fun UnlockedVaultV2.removeFromSet(store: SyncStore, target: ObjectId, afterN: Long, now: () -> Long, wholeOrNot: Boolean) {
    if (!mayUseDriveSync) return
    val s = activeSync ?: return
    if (store.isThere(SyncNames.revoked(s.deviceId))) return
    val sent = store.list().keys.maxOfOrNull { n -> (SyncNames.parse(n) as? SyncNames.Log)?.takeIf { it.device == s.deviceId }?.n ?: 0L } ?: 0L
    // Drive first, without the change lock (P35.10); then this phone's mark.
    val next = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random).revoke(s, target, afterN, REVOKE_REMOVED, wholeOrNot)
    change {
        val current = activeSync ?: return@change
        // The number no record has makes this phone's next push write a snapshot (P35.14): what it merged of [target] elsewhere, on
        // another account say, may have reached nobody else, and [target] will not send it again.
        val sync = current.copy(revoked = next.revoked, clock = maxOf(current.clock, next.clock), nextN = maxOf(current.nextN, sent + 1) + 1)
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = sync), recordSync = false)
    }
}

/** §26.7: whether the owner has to be asked first, as [VaultSyncOutcome.AsksFirst] says. One listing, and only for a phone that knows of a removal. */
internal fun UnlockedVaultV2.hasToAsk(store: SyncStore, now: () -> Long): Boolean = whoToAskAbout(store, now).isNotEmpty()

/** As [hasToAsk]: the phones themselves. */
internal fun UnlockedVaultV2.whoToAskAbout(store: SyncStore, now: () -> Long): List<DeviceView> {
    finishRemovals(store, now) // §26.12: the owner has said it of those already
    return phonesToAskAbout(store, now)
}

private fun UnlockedVaultV2.phonesToAskAbout(store: SyncStore, now: () -> Long): List<DeviceView> {
    val state = activeSync ?: return emptyList()
    return SetSync(ReadOnce(store, ::ensureUnlocked), syncKeys(), VaultPieces(fsForSync, paths), now, random).phonesToAskAbout(state).also { asksAboutPhone = it.isNotEmpty() }
}

/**
 * §26.7, "Keep it removed": the owner removed [target] on another account and wants it out of the set here too. As [removeSyncDevice], with what counted
 * of it there. Nothing on that phone is deleted. False when there is nothing to answer any more. When it fails nothing of it counts: what was written is taken
 * back, or by [takeBackKeep] and by the next look, if the set cannot be reached.
 */
fun UnlockedVaultV2.keepRemovedHere(store: SyncStore, target: ObjectId, now: () -> Long): Boolean {
    val counts = activeSync?.takeIf { it.deviceId != target }?.revokedAfter(target) ?: return false
    removeFromSet(store, target, counts, now, wholeOrNot = true)
    return true
}

/** §26.7: after a [keepRemovedHere] that failed, before another answer counts: nothing on the set says any more that this phone removed [target]. Throws when it cannot be reached. */
internal fun UnlockedVaultV2.takeBackKeep(store: SyncStore, target: ObjectId, now: () -> Long) {
    val me = activeSync?.deviceId ?: return
    SetSync(ReadOnce(store, ::ensureUnlocked), syncKeys(), VaultPieces(fsForSync, paths), now, random).takeBackKeep(me, target)
}

/** §26.7: phones that the owner removed on another account, and how much of each counts, that this index does not know of: a repair without it knew of none. */
fun UnlockedVaultV2.rememberRemoved(phones: Map<ObjectId, Long>): Unit = change {
    val s = activeSync ?: return@change
    val new = phones.filterKeys { it != s.deviceId && s.revokedAfter(it) == null }
    // While a restore still has to remove phones (§26.12) these would go with them, unasked. The next sync remembers them.
    if (new.isEmpty() || s.removalsOwed.isNotEmpty()) return@change
    val marks = (s.revoked + new.map { SyncMark(it.key, it.value) }).sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) }
    commitIndex(manifest.copy(generation = manifest.generation + 1, sync = s.copy(revoked = marks).owingNothing()), recordSync = false)
}

/**
 * §26.7, "Share this backup with it": [target] is a phone of the set here like any other. The next sync reads all that it said since it was removed, its
 * deletes too, under the mass-delete guard. Only this index forgets the removal: where it was removed the set says so still, and a phone that reads it
 * there asks again here. Opens no connection. False when there is nothing to answer any more.
 */
fun UnlockedVaultV2.shareWithRemoved(target: ObjectId): Boolean = change {
    val s = activeSync?.takeIf { it.deviceId != target && it.revokedAfter(target) != null } ?: return@change false
    commitIndex(manifest.copy(generation = manifest.generation + 1, sync = s.copy(revoked = s.revoked.filter { it.deviceId != target }).asNewAs(s)), recordSync = false)
    sharedWith = sharedWith + target
    true
}

/**
 * §26.12, "use only this phone": removes from the set the other phones that the join marked, now that the vault is in place. The join does it right away; if it
 * was stopped there, or Drive could not be reached, every sync tries first of all ([SyncState.removalsOwed]). Nothing when none is owed: no request then.
 * What they wrote after the join counts for nothing, whenever this ends. Throws when Drive cannot be reached.
 */
internal fun UnlockedVaultV2.finishRemovals(store: SyncStore, now: () -> Long) {
    if (!mayUseDriveSync) return
    val s = activeSync ?: return
    val owed = s.removalsOwed
    if (owed.isEmpty()) return
    val names = store.list().keys
    // Removed itself meanwhile: it writes nothing more (§26.7), and the sync that follows tells the owner.
    if (SyncNames.revoked(s.deviceId) in names) return
    // Somebody deleted the set, or it is another account's: a file written now would hide that from the sync that follows (§26.6).
    if (SyncNames.info(s.deviceId) !in names || SyncNames.snap(s.deviceId) !in names) return
    val said = names.mapNotNullTo(HashSet()) { (SyncNames.parse(it) as? SyncNames.Revoke)?.target }
    val sync = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random)
    var next = s
    for (mark in owed) {
        // Both files are there already: this phone did it and was stopped before it could note so, or another phone had.
        if (mark.deviceId in said && SyncNames.revoked(mark.deviceId) in names) continue
        next = sync.revoke(next, mark.deviceId, mark.upto, SyncRevoke.REPLACED_BY_RESTORE)
    }
    change {
        val current = activeSync?.takeIf { it.deviceId == s.deviceId && it.removalsOwed.isNotEmpty() } ?: return@change
        // The number of the `snap` that the join wrote: done, and nothing is missing for whoever reads it.
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = current.copy(clock = maxOf(current.clock, next.clock), nextN = current.nextN + 1)), recordSync = false)
    }
}

/** [finishRemovals], and whether [target] was one of them and is off the set now: nothing is left to do about it. */
internal fun UnlockedVaultV2.finishRemovalOf(store: SyncStore, target: ObjectId, now: () -> Long): Boolean {
    val owed = activeSync?.removalsOwed.orEmpty().any { it.deviceId == target }
    finishRemovals(store, now)
    return owed && activeSync?.removalsOwed.orEmpty().isEmpty()
}

/**
 * §26.14, step 2 of removing content from this phone: writes the note that this phone relies on its set for [items] too, lists
 * the set again and says whether anything is in the way. The caller holds the Drive turn, has asked what no set can tell (the
 * words saved, no erase and no delete of the backup under way), and frees [items] only after [NoteAnswer.May], and only
 * those proven to be there ([isOnDrive]). A failure of the network throws, and is a no. Not under the change lock.
 */
fun UnlockedVaultV2.relyOnSet(store: SyncStore, device: SyncDevice, place: String, items: Collection<ObjectId>, now: () -> Long): NoteAnswer {
    if (!mayUseDriveSync || activeSync == null) return NoteAnswer.No(listOf(InTheWay.NotInSet))
    return noteSync(store, place, now).rely(manifest, device, items)
}

/**
 * §26.14, before Drive backup is turned off **with** delete: says on Drive that this phone is about to delete the set, then reads
 * whether any phone needs it. After [NoteAnswer.May] the caller marks the set for deletion, and no sync of this phone may run
 * before that, since the next one takes the note back. [safeElsewhere]: items the current folder has too. [InTheWay.NotInSet]
 * alone: this area never joined the set, so it has no note to write there; what else is known of the set has to decide.
 */
fun UnlockedVaultV2.announceSetDelete(store: SyncStore, device: SyncDevice, place: String, now: () -> Long, safeElsewhere: Set<ObjectId> = emptySet()): NoteAnswer {
    if (!mayUseDriveSync || activeSync == null) return NoteAnswer.No(listOf(InTheWay.NotInSet))
    return noteSync(store, place, now).announceDelete(manifest, device, safeElsewhere)
}

private fun UnlockedVaultV2.noteSync(store: SyncStore, place: String, now: () -> Long) =
    SetSync(ReadOnce(store, ::ensureUnlocked).also { it.forget() }, syncKeys(), VaultPieces(fsForSync, paths), now, random, place)

/** `SyncRevoke.reason` for a phone removed on the Devices page (§26.7). */
private const val REVOKE_REMOVED = 2
