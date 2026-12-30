package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.BroughtBack
import com.cairnlabs.core.engine.v2.FreeRefusal
import com.cairnlabs.core.engine.v2.FreeResult
import com.cairnlabs.core.engine.v2.ListsMerge
import com.cairnlabs.core.engine.v2.SkippedCopies
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.announceSetDelete
import com.cairnlabs.core.engine.v2.finishRemovalOf
import com.cairnlabs.core.engine.v2.hasToAsk
import com.cairnlabs.core.engine.v2.whoToAskAbout
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.bringBackFromDrive
import com.cairnlabs.core.engine.v2.decideHeldDeletes
import com.cairnlabs.core.engine.v2.deleteHeld
import com.cairnlabs.core.engine.v2.heldDeletes
import com.cairnlabs.core.engine.v2.forgetDriveHold
import com.cairnlabs.core.engine.v2.dropWhatIsRemoved
import com.cairnlabs.core.engine.v2.fetchBetter
import com.cairnlabs.core.engine.v2.freeSentCopies
import com.cairnlabs.core.engine.v2.freeToDrive
import com.cairnlabs.core.engine.v2.hasMoreForDrive
import com.cairnlabs.core.engine.v2.heldIn
import com.cairnlabs.core.engine.v2.holdWhatIsThere
import com.cairnlabs.core.engine.v2.holdsADecoysAreas
import com.cairnlabs.core.engine.v2.isBeforeFirstPush
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.keepRemovedHere
import com.cairnlabs.core.engine.v2.itemsRecorded
import com.cairnlabs.core.engine.v2.lookForFiles
import com.cairnlabs.core.engine.v2.makeDriveCopies
import com.cairnlabs.core.engine.v2.markTakenOverRead
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.engine.v2.mergeLists
import com.cairnlabs.core.engine.v2.notesAway
import com.cairnlabs.core.engine.v2.putInWhatCame
import com.cairnlabs.core.engine.v2.rememberRemoved
import com.cairnlabs.core.engine.v2.removeSyncDevice
import com.cairnlabs.core.engine.v2.sendWhatDriveLacks
import com.cairnlabs.core.engine.v2.setDriveQuality
import com.cairnlabs.core.engine.v2.shareWithRemoved
import com.cairnlabs.core.engine.v2.stillToCome
import com.cairnlabs.core.engine.v2.syncWithSet
import com.cairnlabs.core.engine.v2.takeBackKeep
import com.cairnlabs.core.engine.v2.takenOverUnread
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.HeldCounts
import com.cairnlabs.core.sync.HeldDeletes
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/** P35.23: how many copies [DeviceSync.prepareCopies] makes before its caller asks again whether it still may. */
private const val PREPARE_AT_ONCE = 5

/** P36.18: [DeviceSync.prepareCopies] leaves the phone this much room. */
private const val AHEAD_SPACE_LEFT = 1024L * 1024 * 1024

/**
 * P36.18: how long until the open vault's sync goes again when it left something ([DeviceSync.owesRetry]), after [tries] in a row
 * that put nothing on Drive. A lost connection must not hold a backup up until the next unlock.
 */
fun syncRetryDelay(tries: Int): Long = RETRY_AFTER_MS[tries.coerceIn(0, RETRY_AFTER_MS.lastIndex)]

private const val LONGEST_RETRY_MS = 300_000L
private val RETRY_AFTER_MS = longArrayOf(5_000, 15_000, 30_000, 60_000, 120_000, LONGEST_RETRY_MS)

/** For [attachToSet], which only writes the index. */
internal object NoStore : SyncStore {
    private fun none(): Nothing = error("no connection here")
    override fun list(): Map<String, Long> = none()
    override fun read(name: String): ByteArray = none()
    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray = none()
    override fun write(name: String, bytes: ByteArray) = none()
    override fun upload(name: String, source: com.cairnlabs.core.io.RandomAccessSource) = none()
    override fun delete(name: String) = none()
}

/**
 * P34.6, plan decision 7: when an open vault syncs with its Drive set. No
 * live sync: at unlock and on "Back up now" (Sync now). Each run is one keyed
 * sync ([syncWithSet]); the keys never leave the vault. P35.10: runs have a
 * thread of their own, never the vault's worker, so a slow Drive holds up no
 * unlock, photo or import; [runs] lets one go at a time.
 * What is still waiting at a lock goes up without keys (P35.21, [OutboxRun]). Step 2: the same job then looks at the set
 * ([LockedFetch]), and an opening makes no sync by itself ([openFromLists]).
 *
 * Only while Drive backup is on (rule 3), never for a decoy (decision 9),
 * and only for the area that owns the set or already joined it. The first run
 * of an owner whose set is still v1 attaches it (§26.11): nothing is uploaded
 * again.
 *
 * P35.18: a run follows "Use mobile data" as the background job does ([WorkRules]). With it off and the phone not on
 * Wi-Fi it opens no connection, and one that loses Wi-Fi on the way stops before the next request. Like a lock, that is
 * no success and no problem: nothing is recorded, what went up stays, and [waiting] says that a sync is still owed.
 *
 * Every failure is swallowed and recorded as the Drive row's problem: a sync
 * never stops the vault.
 */
class DeviceSync(
    private val sets: BackupSets,
    private val states: AutoBackupStateStore,
    /**
     * The set's folder on [account]'s Drive as a §26.1 store, through the Drive gate; null where there is no Drive. `goOn`
     * is asked before every request and between the parts of a long upload; false sends nothing more.
     */
    private val openStore: (account: String, setHex: String, goOn: () -> Boolean) -> SyncStore?,
    private val device: () -> SyncDevice,
    private val now: () -> Long,
    /** P34.6, §26.10: makes the High quality or Saver copies of photos; null where the platform has none (photos go as they are). */
    copies: com.cairnlabs.core.engine.v2.PhotoJpegMaker? = null,
    /** P34.7: what each sync of a vault saw, for the Backup page. Called on the Drive sync thread. */
    private val onView: (UnlockedVaultV2, DriveSyncView) -> Unit = { _, _ -> },
    /** P35.18: the phone's network now. Asked often; opens no connection. If it throws, the sync waits as without Wi-Fi. */
    private val network: () -> PhoneConditions = { PhoneConditions(connected = true, unmetered = true, batteryLow = false) },
    /** P35.18: waits about 2 s, on the Drive sync thread, while the system finds out that Wi-Fi is gone. */
    private val letNetworkSettle: () -> Unit = { },
    /** Step 2, part B: what a job fetched while the vault was locked. Null where there is no job: then [openFromLists] merges nothing. */
    private val lists: LockedLists? = null,
    /** Step 2: the files of other phones' items go on the list instead of being downloaded ([CLOUD_ITEMS]). Tests run with it on and off. */
    val cloudItems: Boolean = CLOUD_ITEMS,
    /** With [cloudItems]: a sealed file up to this size is downloaded all the same. */
    private val smallFiles: Long = SetSync.SMALL_FILE_BYTES,
) {
    private val runs = com.cairnlabs.core.crypto.UseGuard()

    /** The page hears of every copy being made, by a sync or ahead of one. */
    private val maker = copies?.let { made ->
        com.cairnlabs.core.engine.v2.PhotoJpegMaker { vault, item, crop, longEdge, quality -> RunProgress.whileGettingReady { made.jpeg(vault, item, crop, longEdge, quality) } }
    }

    /**
     * P35.26: which photos had a copy made and not kept, for this phone's place in a set (its `device_id`), so that an
     * unlock does not decode them all again. Memory only: a new process tries them once more. Ids only, no key and no vault.
     */
    private class Tried(val device: ObjectId, val skipped: SkippedCopies)

    private var tried: Tried? = null
    private val triedGuard = com.cairnlabs.core.crypto.UseGuard()

    private fun rememberTried(vault: UnlockedVaultV2): Unit = triedGuard.exclusive {
        val device = vault.activeSync?.deviceId ?: return@exclusive
        val known = tried?.takeIf { it.device == device }
        if (known == null) tried = Tried(device, vault.driveCopySkipped) else vault.driveCopySkipped = known.skipped
    }

    /** P35.18: the last [run] was left out, or stopped, for want of Wi-Fi. In memory only; every unlock syncs anyway. */
    @kotlin.concurrent.Volatile
    var waiting: Boolean = false
        private set

    /** P36.18: the last [run] left something that another one may send while the vault stays open ([syncRetryDelay]). */
    @kotlin.concurrent.Volatile
    var owesRetry: Boolean = false
        private set

    /** P36.18: the last [run] put something on Drive, so whatever stopped it is not there every time. */
    @kotlin.concurrent.Volatile
    var gotOn: Boolean = false
        private set

    /** The last [run] left photos for want of space on this phone. */
    @kotlin.concurrent.Volatile
    private var phoneFull: Boolean = false

    /** Step 4: what the last look at the set said of phones that were removed on another account, for this phone's place in a set (its `device_id`). */
    private class Looked(val device: ObjectId, val here: RemovedHere)

    @kotlin.concurrent.Volatile
    private var looked: Looked? = null

    /**
     * Step 4, §26.7: the phones that the owner is asked about on [account]; null when no look at the set there since this unlock, or since the last answer, says.
     * Null too for a decoy and for an area whose backup this is not. Opens no connection.
     */
    fun removedHere(vault: UnlockedVaultV2, account: String): RemovedHere? {
        if (vault.isLocked || refuses(vault)) return null
        return looked?.takeIf { it.device == vault.activeSync?.deviceId && it.here.account.equals(account, ignoreCase = true) }?.here
    }

    private fun looked(vault: UnlockedVaultV2, account: String, about: List<com.cairnlabs.core.sync.DeviceView>, waits: Boolean) {
        looked = if (vault.isLocked) null else vault.activeSync?.let { Looked(it.deviceId, RemovedHere(account, about, waits)) }
        note(vault, account, asks = about.isNotEmpty())
    }

    /** §26.7: for a repair that finds no index, for the job, and for the next unlock ([RemovedPhones]). [asks] on [account]; null: as it was. Only of the area whose backup this is. */
    private fun note(vault: UnlockedVaultV2, account: String, asks: Boolean?) {
        val s = vault.activeSync ?: return
        val phones = s.revoked.filter { it.deviceId != s.deviceId }.associate { it.deviceId.toHex() to it.upto }
        runCatching {
            states.update { now ->
                val asked = when {
                    asks == null -> now.removed.askedOn
                    asks -> account
                    now.removed.askedOn.equals(account, ignoreCase = true) -> ""
                    else -> now.removed.askedOn
                }
                now.copy(removed = RemovedPhones(phones, asked))
            }
        }
    }

    /** Those whose "Keep it removed" failed: something of it may be on the set, and it has to go before another answer counts. */
    @kotlin.concurrent.Volatile
    private var halfKept: Set<ObjectId> = emptySet()

    private fun keep(vault: UnlockedVaultV2, store: SyncStore, target: ObjectId): Boolean {
        val kept = try {
            vault.keepRemovedHere(store, target, now)
        } catch (e: Exception) {
            halfKept = halfKept + target
            throw e
        }
        halfKept = halfKept - target
        return kept
    }

    private fun takeBack(vault: UnlockedVaultV2, account: String, target: ObjectId): Boolean {
        if (target !in halfKept) return true
        val setHex = vault.activeSync?.setId?.toHex() ?: return false
        vault.takeBackKeep(openStore(account, setHex) { true } ?: return false, target, now)
        halfKept = halfKept - target
        return true
    }

    /**
     * Step 4, on the Drive sync thread: Cancel at the question about [target]. Nothing is answered. True when nothing on the set says otherwise: a "Keep it removed" that
     * failed half-way is taken back first. False, or an exception, when that cannot be done now.
     */
    fun leaveRemoved(vault: UnlockedVaultV2, account: String, target: ObjectId): Boolean = refuses(vault) || runs.exclusive { takeBack(vault, account, target) }

    /**
     * Step 4, on the Drive sync thread: the owner's answer about [target], a phone of [removedHere] on [account]. The next sync goes on by it. [share]: "Share this backup
     * with it"; else "Keep it removed", which writes two small files, so on mobile data too, as [removeDevice]. False when there is nothing to answer any more, or
     * Drive backup is on another account by now. Throws when Drive cannot be reached: nothing is answered then.
     */
    fun answerRemoved(vault: UnlockedVaultV2, account: String, target: ObjectId, share: Boolean): Boolean {
        val drive = states.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() && it.account.equals(account, ignoreCase = true) } ?: return false
        if (refuses(vault)) return false
        return runs.exclusive {
            // Another phone's question may be answered while this one asks on.
            if (share) {
                if (!takeBack(vault, drive.account, target)) return@exclusive false
                vault.shareWithRemoved(target)
            } else {
                val setHex = vault.activeSync?.setId?.toHex() ?: return@exclusive false
                val store = openStore(drive.account, setHex) { true } ?: return@exclusive false
                keep(vault, store, target)
            }.also {
                if (it) looked = null
                // The question itself stays until a look says that nobody is left to ask about.
                if (it) note(vault, drive.account, asks = null)
            }
        }
    }

    /**
     * Step 4, on the Drive sync thread, for "Answer" while no look since the unlock says who the question is about: only that look, no sync. It never answers. Some small
     * requests after the owner's own tap, so on mobile data too, as [answerRemoved]. With nobody left to ask about the pause is over, and the next [run] goes on. Never throws.
     */
    fun lookForRemoved(vault: UnlockedVaultV2, account: String): RemovedLook {
        val drive = states.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() && it.account.equals(account, ignoreCase = true) } ?: return RemovedLook.UNREACHED
        if (vault.isLocked || refuses(vault)) return RemovedLook.UNREACHED
        if (!isConnected()) return RemovedLook.NO_INTERNET
        return try {
            runs.exclusive {
                val setHex = vault.activeSync?.setId?.toHex() ?: return@exclusive RemovedLook.UNREACHED
                val goOn = { !vault.isLocked }
                val store = openStore(drive.account, setHex, goOn)?.let { WhileAllowed(it, goOn) } ?: return@exclusive RemovedLook.UNREACHED
                vault.recallRemoved(states)
                val about = vault.whoToAskAbout(store, now)
                looked(vault, drive.account, about, waits = about.isNotEmpty())
                RemovedLook.LOOKED
            }
        } catch (e: Exception) {
            // No exception text (rule 2).
            val problem = (e as? com.cairnlabs.core.backup.set.DestinationException)?.problem
            when {
                vault.isLocked -> RemovedLook.UNREACHED
                problem == com.cairnlabs.core.backup.set.Problem.SIGNED_OUT -> RemovedLook.SIGNED_OUT.also { record(drive.account, now(), problem) }
                !isConnected() -> RemovedLook.NO_INTERNET
                else -> RemovedLook.UNREACHED
            }
        }
    }

    /** At a lock: what a look at the set said belongs to the vault that just closed. */
    fun locked() {
        looked = null
        // The next look takes back what is left of it.
        halfKept = emptySet()
    }

    /** P36.18: how long to wait before the next [run], after [tries] in a row that put nothing on Drive. Room comes back slowly. */
    fun retryAfter(tries: Int): Long = if (phoneFull) LONGEST_RETRY_MS else syncRetryDelay(tries)

    /** P35.18, on the Drive sync thread: the sync that is owed, if there is one and the network allows it now; else null. */
    fun catchUp(vault: UnlockedVaultV2): VaultSyncOutcome? = if (waiting && mayConnect()) run(vault) else null

    internal fun mayConnect(): Boolean =
        states.read().driveOnMobileData || runCatching(network).getOrNull()?.let { it.connected && it.unmetered } == true

    /** False only when the phone says that it has no connection at all. */
    internal fun isConnected(): Boolean = runCatching(network).getOrNull()?.connected != false

    /**
     * Step 2, part A, for [CloudOpen]: the set [setHex] on [account]'s Drive, to read one item's file from; null where there is no Drive.
     * [goOn] is asked before every request. **It takes neither [runs] nor the phone's turn at Drive**: it changes nothing there, and
     * whoever looks at a photo must not wait for a long upload. Not for a caller that writes.
     */
    internal fun storeToRead(account: String, setHex: String, goOn: () -> Boolean): SyncStore? = openStore(account, setHex, goOn)?.let { WhileAllowed(it, goOn) }

    /** The rule for one run: once the network was lost, that run is over, also if it comes back at once. */
    private inner class Rule {
        var lost = false
            private set

        fun goOn(): Boolean {
            if (!lost && !mayConnect()) lost = true
            return !lost
        }
    }

    /**
     * P35.10: the notices still waiting for the owner, as the last sync left them, for the Backup page until this
     * unlock's own sync ends. The phones list comes with that sync. Read from this vault's own sealed index, so no other
     * area, and nothing in the clear, tells of them.
     */
    fun viewAtUnlock(vault: UnlockedVaultV2): DriveSyncView? {
        if (vault.isLocked || refuses(vault)) return null
        val held = heldItems(vault)
        val revoked = vault.takenOverUnread
        return if (held.all == 0 && !revoked) null else DriveSyncView(emptyList(), held.all, oldAppSeen = false, revoked = revoked, held = held)
    }

    /**
     * §26.12: the owner chose "use only this phone" at the restore, and as far as this phone knows the other one is still in the backup. Asked once a [run] has
     * ended: each one tries again first of all. Not with Drive backup off, when this phone is in no backup itself.
     */
    fun otherPhoneStays(vault: UnlockedVaultV2): Boolean =
        !vault.isLocked && vault.activeSync?.removalsOwed.orEmpty().isNotEmpty() && !refuses(vault) && states.read().drive?.let { !it.deleting && it.account.isNotEmpty() } == true

    /** The owner read "another phone took over". On the vault's worker. */
    fun dismissTakenOver(vault: UnlockedVaultV2) = vault.markTakenOverRead()

    /** None while this phone is removed: the question waits until it joins again (§26.7). */
    private fun heldItems(vault: UnlockedVaultV2): HeldCounts = vault.heldDeletes(now()).counts

    /** On the Drive sync thread. Null when nothing ran. */
    fun run(vault: UnlockedVaultV2): VaultSyncOutcome? {
        var unreached: Unreached? = null
        val outcome = runs.exclusive { DriveTurn.forSync { runHoldingRuns(vault) { unreached = it } } }
        // The wait comes after both are given back, so a backup job or another sync can go meanwhile.
        unreached?.let(::settle)
        return outcome
    }

    /** P35.18: [drive], as the run found it, could not be reached at [at], with Wi-Fi still there as far as the system knew. */
    private class Unreached(val drive: DriveDestinationState, val at: Long)

    /** Right after Wi-Fi drops the system may still name it: only a Drive out of reach with Wi-Fi there is a problem. */
    private fun settle(failed: Unreached) {
        letNetworkSettle()
        val drive = states.read().drive
        if (drive?.account != failed.drive.account) return
        if (!mayConnect()) {
            waiting = true
            return
        }
        // A backup job that tried during the wait knows better.
        if (drive.lastAttemptAt == failed.drive.lastAttemptAt) record(failed.drive.account, failed.at, com.cairnlabs.core.backup.set.Problem.UNREACHABLE)
    }

    /** P36.18: tells the page and the state file how a sync gets on. The state's count moves once a step is committed. */
    private inner class Watch(private val vault: UnlockedVaultV2, private val account: String) : com.cairnlabs.core.engine.v2.SyncWatch {
        private var kept = states.read().drive?.itemsThere ?: 0

        private fun total() = vault.manifest.items.size

        /** A first backup can take hours, and a change of account is through from here on. */
        override fun goesOn() {
            if (looked?.here?.waits != false) looked(vault, account, emptyList(), waits = false)
        }

        override fun making() = RunProgress.clear(DestinationKind.DRIVE)

        override fun uploading() = RunProgress.set(DestinationKind.DRIVE, minOf(kept, total()), total())

        override fun recorded(moved: Boolean) {
            if (moved) gotOn = true
            keep(vault.itemsRecorded())
            if (RunProgress.copying(DestinationKind.DRIVE) != null) RunProgress.set(DestinationKind.DRIVE, minOf(kept, total()), total())
        }

        private fun keep(count: Int) {
            kept = count
            runCatching { states.update { s -> s.drive?.takeIf { it.account == account && it.itemsThere != count }?.let { s.copy(drive = it.copy(itemsThere = count)) } ?: s } }
        }
    }

    private fun record(account: String, at: Long, problem: com.cairnlabs.core.backup.set.Problem) {
        if (problem.mayPass) owesRetry = true
        runCatching {
            states.update { s ->
                val d = s.drive?.takeIf { it.account == account } ?: return@update s
                s.copy(
                    drive = d.copy(
                        lastAttemptAt = at,
                        lastProblem = problem,
                        problemSince = if (d.lastProblem == null || d.problemSince == 0L) at else d.problemSince,
                    ),
                )
            }
        }
    }

    private fun runHoldingRuns(vault: UnlockedVaultV2, onUnreached: (Unreached) -> Unit): VaultSyncOutcome? {
        waiting = false
        owesRetry = false
        gotOn = false
        phoneFull = false
        if (vault.isLocked) return null
        if (!vault.mayUseDriveSync) return null
        val drive = states.read().drive ?: return null
        // P35.16: never over another area's Drive destination, whatever this area's own index says of a set.
        if (refuses(vault)) return null
        // An account the owner has to choose again first.
        if (drive.deleting || drive.account.isEmpty()) return null
        if (vault.takenOverUnread) {
            // The app closed between the mark and the switch: finish stopping, never join again by itself (§26.7).
            states.update { s -> if (s.drive?.account == drive.account) s.copy(drive = null) else s }
            onView(vault, DriveSyncView(emptyList(), 0, oldAppSeen = false, revoked = true))
            return null
        }
        // Before the network is asked: the choice holds from now on, whatever goes up and when.
        try {
            applyChoice(vault)
        } catch (e: Exception) {
            // The job waits for the choice too, so the page must not go on as if all were well. No exception text.
            if (!vault.isLocked) record(drive.account, now(), com.cairnlabs.core.backup.set.Problem.FAILED)
            return null
        }
        val attached = vault.activeSync
        val setHex = attached?.setId?.toHex()
            ?: (if (runCatching { sets.status(vault) }.getOrNull() == SetStatus.OWNED) sets.setIdHex() else null)
            ?: return null
        val rule = Rule()
        if (!rule.goOn()) {
            waiting = true
            return null
        }
        val at = now()
        return try {
            val store = openStore(drive.account, setHex, rule::goOn)?.let { WhileAllowed(it, rule::goOn) } ?: return null
            val me = device()
            if (attached == null) {
                vault.attachToSet(store, setId(setHex), now)
            }
            vault.recallRemoved(states)
            rememberTried(vault)
            // Step 2, part C: a sync does not go through the previews of a whole vault, which the queue brings in its own order.
            val queued = sets.wanted(setId(setHex), drive.account)
            val held = if (!cloudItems) emptyMap() else vault.manifest.heldIn(setId(setHex), drive.account)
            val outcome = try {
                vault.syncWithSet(
                    store, me, now, maker, onQuality = { check(sets.takeBackOutbox(vault)) { "locked" } }, watch = Watch(vault, drive.account),
                    // §8.4: the set id stays the same on another account, so the list goes by both.
                    place = drive.account,
                    // §26.2: a head of this very bundle says nothing the index does not. Another set's says nothing of this one.
                    ownHead = ownHead(vault, setHex),
                    cloudItems = cloudItems, smallFiles = smallFiles, later = { it in queued },
                    waits = { name -> lists != null && name in lists.pieces() },
                )
            } finally {
                RunProgress.clear(DestinationKind.DRIVE)
            }
            // P35.21: the set knows everything the outbox held.
            if (outcome is VaultSyncOutcome.Synced) runCatching { sets.synced(vault, outcome.oldAppSeen) }
            if (outcome is VaultSyncOutcome.Synced) wantWhatIsThere(vault, drive.account, held)
            // Step 2: it read more than any job had fetched.
            if (cloudItems) runCatching {
                if (outcome is VaultSyncOutcome.Revoked) sets.forgetOutbox()
                // Not for a set that the owner let go of meanwhile: then nothing of it is kept here.
                if (outcome is VaultSyncOutcome.Synced && states.read().drive?.let { it.account == drive.account && !it.deleting } == true) {
                    lists?.empty()
                    sayWhatIsRead(vault, drive.account)
                    vault.activeSync?.let { lists?.knows(it.setId, drive.account, at, outcome.smallOnSet) }
                }
            }
            // P36.18: photos still wait for their copy, or were added on the way.
            if (outcome is VaultSyncOutcome.Synced && !outcome.oldAppSeen) {
                // Step 2: this sync is done, and what waits for its copy goes with a job once it is made ([prepareCopies]).
                owesRetry = !cloudItems && (outcome.waiting > 0 || vault.hasMoreForDrive())
                phoneFull = outcome.waiting > 0 && vault.driveCopyNoSpace
            }
            states.update { s ->
                val d = s.drive?.takeIf { it.account == drive.account } ?: return@update s
                when (outcome) {
                    // Another phone took over: Drive backup stops here; nothing on this phone is deleted (§26.7).
                    is VaultSyncOutcome.Revoked -> s.copy(drive = null)
                    is VaultSyncOutcome.Synced -> s.copy(
                        drive = d.copy(
                            itemsThere = if (outcome.oldAppSeen) d.itemsThere else vault.itemsRecorded(),
                            synced = d.synced || !outcome.oldAppSeen,
                            // P36.18: not a whole backup while photos wait for their copy.
                            lastSuccessAt = if (outcome.oldAppSeen || outcome.waiting > 0) d.lastSuccessAt else at,
                            lastAttemptAt = at,
                            lastProblem = null,
                            // Everything is there, so an upload a stopped run left is no longer needed.
                            pending = if (outcome.oldAppSeen) d.pending else null,
                            problemSince = 0,
                        ),
                    )
                    // Nothing was backed up, and no problem of Drive's: the owner's answer is awaited.
                    is VaultSyncOutcome.AsksFirst -> s.copy(drive = d.copy(lastAttemptAt = at, lastProblem = null, problemSince = 0))
                    VaultSyncOutcome.NotAttached -> s
                }
            }
            when (outcome) {
                // Noted first: the page reads it as soon as it has the view.
                is VaultSyncOutcome.Synced -> {
                    looked(vault, drive.account, outcome.askAbout, waits = false)
                    onView(vault, DriveSyncView(outcome.devices, 0, outcome.oldAppSeen, revoked = false, account = drive.account, checkedAt = at, askAbout = outcome.askAbout).withHeld(heldItems(vault)))
                }
                is VaultSyncOutcome.AsksFirst -> {
                    looked(vault, drive.account, outcome.about, waits = true)
                    onView(vault, DriveSyncView(emptyList(), 0, oldAppSeen = false, revoked = false, askAbout = outcome.about, waitsForAnswer = true).withHeld(heldItems(vault)))
                }
                is VaultSyncOutcome.Revoked -> onView(vault, DriveSyncView(emptyList(), 0, oldAppSeen = false, revoked = true))
                VaultSyncOutcome.NotAttached -> {}
            }
            outcome
        } catch (e: Exception) {
            // A lock ended it: not a problem with the backup. The next unlock syncs again.
            if (vault.isLocked) return null
            // No exception text (rule 2): it could name a piece.
            val problem = (e as? com.cairnlabs.core.backup.set.DestinationException)?.problem
                ?: com.cairnlabs.core.backup.set.Problem.FAILED
            // P35.18: stopped for want of Wi-Fi, or the connection went with it.
            val unreachable = problem == com.cairnlabs.core.backup.set.Problem.UNREACHABLE
            when {
                rule.lost || (unreachable && !rule.goOn()) -> waiting = true
                unreachable && !states.read().driveOnMobileData -> onUnreached(Unreached(drive, at))
                else -> record(drive.account, at, problem)
            }
            null
        }
    }

    /** §26.2: a head of this very bundle says nothing the index does not. Another set's says nothing of this one. */
    private fun ownHead(vault: UnlockedVaultV2, setHex: String): Long = if (runCatching { sets.setIdHex() }.getOrNull() == setHex) sets.sealedGeneration(vault) else 0

    // ---- Step 2, part B: the opening --------------------------------------------------------------------------------------------------

    /**
     * docs/DESIGN_CLOUD_2.md, part B, "at opening", on the Drive sync thread, once per unlock, **without one request**. In this order: what a
     * job sent counts as sent; the lists it fetched are merged; its previews and small files are put in; then [sweep], the timers that ran
     * out; then Recently deleted; then whatever of this vault the listing lacks waits for the next record. The caller then seals, as
     * after any change. Until the lists are merged no timer and no 30 days delete anything ([com.cairnlabs.core.engine.v2.waitForLists]).
     *
     * Null with [cloudItems] off: the caller sweeps and syncs as it always did. For every other vault the sweeps are done here, also for a decoy
     * and with Drive off; the lists are neither read nor touched for those. Never throws; a lock ends it, and the next opening does the rest.
     *
     * [Opening.fullSync] says that only a sync with the network can go on ([run]), and why: this phone has no finished place in the set, or a job could not send
     * what it was given. The host then makes one, and asks for no other by itself: all else is the owner's tap ("Back up now", Drive turned on, signed in or
     * changed, the Devices page).
     */
    fun openFromLists(vault: UnlockedVaultV2, sweep: () -> Unit): Opening? = if (!cloudItems) null else runs.exclusive { open(vault, sweep) }

    private fun open(vault: UnlockedVaultV2, sweep: () -> Unit): Opening {
        val opening = Opening()
        var whole: LockedLists.Whole? = null
        val account = runCatching { accountToOpenFor(vault) }.getOrNull()
        try {
            val before = vault.manifest.items
            if (account != null) whole = merge(vault, account, opening)
            if (opening.merged && whole != null) settle(vault, account!!, whole.names, before)
            if (account != null && lists != null && vault.activeSync != null && vault.putInWhatCame(lists, whole?.names)) opening.changed = true
        } catch (e: Exception) {
            // Locked, or no list this time. No exception text (rule 2).
        } finally {
            vault.listsFirst = false
        }
        if (vault.isLocked) return opening
        runCatching(sweep)
        runCatching { if (!vault.duressEraseDue && vault.purgeExpired(now()) > 0) opening.changed = true }
        if (account == null || opening.revoked) return opening
        runCatching {
            val listing = whole?.names
            if (opening.merged && listing != null) {
                opening.sentAgain = vault.sendWhatDriveLacks(listing, now)
                // Drive's own SHA-256 is in the listing; a copy without one waits for a sync, which can read it there.
                vault.activeSync?.let { s ->
                    whole.asStore(s.deviceId, marks(vault))?.let { vault.freeSentCopies(it, listing.filterKeys { name -> whole.sha256(name) != null }) }
                }
            }
            opening.notesAway = vault.notesAway()
            sayWhatIsRead(vault, account)
        }
        // "N of M" and the marks in the grid: what the lists brought is on Drive, and so is what a job sent.
        runCatching {
            if (vault.activeSync != null) states.update { s ->
                s.drive?.takeIf { it.account == account && it.synced }?.let { s.copy(drive = it.copy(itemsThere = vault.itemsRecorded())) } ?: s
            }
        }
        return opening
    }

    /**
     * After the merge of the listing [onDrive]: what a job deleted there is done with, what is there already goes as it is, and no job fetches the files of the items
     * that the merge took away; [before], the items until then. One that came back is wanted again.
     */
    private fun settle(vault: UnlockedVaultV2, account: String, onDrive: Map<String, Long>, before: List<com.cairnlabs.core.format.v2.ItemV2>) {
        vault.dropWhatIsRemoved(onDrive)
        vault.holdWhatIsThere(onDrive)
        val live = vault.manifest.items.mapTo(HashSet()) { SyncNames.thumb(it.thumbId) }
        val gone = before.map { SyncNames.thumb(it.thumbId) }.filter { it !in live } + vault.activeSync?.removals.orEmpty().map { it.name }
        val lists = lists ?: return
        vault.activeSync?.let { lists.leaveOut(it.setId, LockedLists.tagOf(account), gone, wanted = live) }
        val came = lists.pieces().toHashSet()
        for (name in gone) if (name in came) lists.dropPiece(name)
    }

    /** The account whose lists this vault may read; null for a decoy, another area's backup, a duress erase, and with Drive off or its set being deleted. */
    private fun accountToOpenFor(vault: UnlockedVaultV2): String? {
        if (vault.isLocked || vault.duressEraseDue || refuses(vault)) return null
        return states.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() }?.account
    }

    /** The first two steps of [openFromLists]. The lists that were there, whatever came of them. */
    private fun merge(vault: UnlockedVaultV2, account: String, opening: Opening): LockedLists.Whole? {
        if (vault.takenOverUnread) {
            // The app closed between the mark and the switch: finish stopping, never join again by itself (§26.7).
            stopped(vault, account, opening)
            return null
        }
        if (sets.takeSent(vault)) opening.changed = true
        val state = vault.activeSync
        // In no set yet, or its first sync there never ended: a job without keys can neither send nor fetch for it.
        // §26.12: phones that the restore was to remove go first, and nobody is asked about those.
        if (state != null && states.read().asksAboutPhone && state.removalsOwed.isEmpty()) opening.fullSync = FullSyncReason.ASKS_FIRST
        else if (state == null || states.read().drive?.synced != true || state.removalsOwed.isNotEmpty()) opening.fullSync = FullSyncReason.NO_PLACE
        else if (sets.waitsForSync(vault)) opening.fullSync = FullSyncReason.JOB_WAITS
        if (state == null) return null
        val whole = lists?.read(state.setId, account) ?: return null
        val store = whole.asStore(state.deviceId, marks(vault)) ?: return whole
        val hex = state.setId.toHex()
        val held = vault.manifest.heldIn(state.setId, account)
        when (val end = vault.mergeLists(store, state.setId, whole.at, account, now, ownHead(vault, hex)) { check(sets.takeBackOutbox(vault)) { "locked" } }) {
            ListsMerge.NotAttached -> {}
            ListsMerge.NoPlace -> if (opening.fullSync != FullSyncReason.ASKS_FIRST) opening.fullSync = FullSyncReason.NO_PLACE
            ListsMerge.NeedsFile -> opening.fullSync = opening.fullSync ?: FullSyncReason.BETTER_FORM
            ListsMerge.Alone -> {
                heard(vault, whole, opening)
                looked(vault, account, emptyList(), waits = false)
                runCatching { sets.listsMerged(vault, oldApp = false) }
                val me = com.cairnlabs.core.sync.DeviceView(state.deviceId, vault.setLook?.info ?: device(), revoked = false, merged = state.nextN - 1, isThisPhone = true)
                onView(vault, DriveSyncView(listOf(me), 0, oldAppSeen = false, revoked = false, account = account, listedAt = whole.at, checkedAt = whole.at).withHeld(heldItems(vault)))
            }
            // Only a sync can bring the question up, and go on after the answer.
            is ListsMerge.AsksFirst -> {
                opening.fullSync = opening.fullSync ?: FullSyncReason.ASKS_FIRST
                looked(vault, account, end.about, waits = true)
            }
            ListsMerge.Revoked -> stopped(vault, account, opening)
            is ListsMerge.Done -> {
                heard(vault, whole, opening)
                opening.merged = end.merged.oldAppHead == null
                if (end.changed) opening.changed = true
                wantWhatIsThere(vault, account, held)
                runCatching { sets.listsMerged(vault, end.merged.oldAppHead != null) }
                onView(vault, DriveSyncView(end.merged.devices, 0, end.merged.oldAppHead != null, revoked = false, account = account, listedAt = whole.at, checkedAt = whole.at, askAbout = end.merged.askAbout).withHeld(heldItems(vault)))
                looked(vault, account, end.merged.askAbout, waits = false)
            }
        }
        return whole
    }

    /** What is still to be fetched goes by the form that the set has now; [before], what the list said of it until now. */
    private fun wantWhatIsThere(vault: UnlockedVaultV2, account: String, before: Map<ObjectId, com.cairnlabs.core.format.v2.HeldItem>) {
        if (before.isEmpty()) return
        val setId = vault.activeSync?.setId ?: return
        fun name(held: com.cairnlabs.core.format.v2.HeldItem) = SyncNames.blob(held.copy?.id ?: held.id)
        val after = vault.manifest.heldIn(setId, account)
        val renames = before.values.mapNotNull { old -> after[old.id]?.takeIf { name(it) != name(old) }?.let { old to it } }
        if (renames.isEmpty()) return
        val sizes = vault.manifest.items.associate { it.id to it.plaintextSize }
        val renamed = renames.associate { (old, new) ->
            name(old) to (name(new) to com.cairnlabs.core.format.v2.ContainerV2.containerSize(com.cairnlabs.core.crypto.ItemKind.BLOB, old.copy?.plaintextSize ?: sizes[old.id] ?: 0L))
        }
        runCatching { sets.wantInstead(setId, account, renamed) }
    }

    /** The lists are in the index. */
    private fun heard(vault: UnlockedVaultV2, whole: LockedLists.Whole, opening: Opening) {
        opening.merged = true
        opening.listedAt = whole.at
        // A record of its own that the index does not count: its answer was lost, or the outbox is gone. Only a sync can read it.
        if (vault.activeSync?.let { s -> whole.names.keys.any { name -> (SyncNames.parse(name) as? SyncNames.Log)?.let { it.device == s.deviceId && it.n >= s.nextN } == true } } == true) {
            opening.fullSync = opening.fullSync ?: FullSyncReason.OWN_RECORD
        }
    }

    /** Another phone took over: Drive backup stops here, as after a sync that found it so. Nothing on this phone is deleted (§26.7). */
    private fun stopped(vault: UnlockedVaultV2, account: String, opening: Opening) {
        opening.revoked = true
        opening.changed = true
        opening.fullSync = null
        states.update { s -> if (s.drive?.account == account) s.copy(drive = null) else s }
        runCatching { sets.forgetOutbox() }
        lists?.forget()
        onView(vault, DriveSyncView(emptyList(), 0, oldAppSeen = false, revoked = true))
    }

    private fun marks(vault: UnlockedVaultV2) = vault.activeSync?.seen.orEmpty().associate { it.deviceId to it.upto }

    /** For the job, which then leaves out what this phone has merged. */
    private fun sayWhatIsRead(vault: UnlockedVaultV2, account: String) {
        val state = vault.activeSync ?: return
        lists?.writeRead(state.setId, account, marks(vault))
    }

    /** P36.18: [applyDriveChoice]. */
    fun applyChoice(vault: UnlockedVaultV2) = applyDriveChoice(vault, sets, states, now)

    /**
     * P35.23, on a thread of its own (P35.26), so that it never waits for a sync: makes the High quality or Saver copies of
     * the photos no sync has sent yet, so that they are ready when the vault locks: without keys nothing can make one. One
     * at a time, [goOn] asked before each; a sync that makes copies meanwhile takes turns with it, photo by photo.
     * Opens no connection, so it needs no Wi-Fi. Photos already on Drive need none (P36.18). It stops while the phone still
     * has [AHEAD_SPACE_LEFT]: copies made ahead of a sync stay until one sends them. At most
     * [limit] a call. Returns how many were made.
     *
     * None while this phone waits for its first sync with a set that a keyless run filled before (a v1 backup): the photos
     * there are originals, which stay, and only that sync can tell which they are. Step 2: any sync that ended there will do; none follows by itself.
     */
    fun prepareCopies(vault: UnlockedVaultV2, limit: Int = PREPARE_AT_ONCE, goOn: () -> Boolean): Int {
        if (vault.isLocked || !states.driveIsOn() || refuses(vault)) return 0
        // First: what is not here must not stand in the way of the rest at a lock.
        runCatching { vault.lookForFiles() }
        // A failure is the sync's to report ([run]).
        if (runCatching { applyChoice(vault) }.isFailure) return 0
        val maker = maker ?: return 0
        if (states.read().drive?.let { it.originalsThere && !(cloudItems && it.synced) } == true && vault.isBeforeFirstPush()) return 0
        rememberTried(vault)
        return vault.makeDriveCopies(maker, now, limit, spaceLeft = AHEAD_SPACE_LEFT) { goOn() && !vault.isLocked }.changed
    }

    /**
     * P34.7: "Remove" on the Devices page, on the Drive sync thread. [target]
     * stops at its next sync; what this phone merged of it ([afterN]) stays.
     * Then a sync, which shows it as removed. Throws when Drive cannot be
     * reached. P35.18: the owner's tap, two small files, so it goes on mobile
     * data too (a lost phone must be stoppable); the sync after it waits for
     * Wi-Fi as any other, and the page then uses [DriveSyncView.withRemoved].
     */
    fun removeDevice(vault: UnlockedVaultV2, target: ObjectId, afterN: Long) {
        val drive = states.read().drive?.takeIf { it.account.isNotEmpty() } ?: return
        if (refuses(vault)) return
        val setHex = vault.activeSync?.setId?.toHex() ?: return
        val store = openStore(drive.account, setHex) { true } ?: return
        // Step 4: for one that was removed on another account this is the answer "Keep it removed", and what counted of it there counts here.
        runs.exclusive {
            // §26.12: one that the restore was to remove goes with the others of that restore, once.
            if (vault.finishRemovalOf(store, target, now)) return@exclusive // the next look notes it
            if (keep(vault, store, target)) {
                looked = null
                note(vault, drive.account, asks = null)
            } else vault.removeSyncDevice(store, target, afterN, now) // the next look notes it
        }
        run(vault)
    }

    /**
     * §26.14, on the Drive sync thread: "turn off and delete" asks first whether anything needs the set: this phone's own list
     * ([safeElsewhere] are the items that the folder has too, just looked at), and what the other phones' notes say. Only
     * when nothing does, [mark] says in the state file that the set is being deleted, before this phone's turn at Drive ends:
     * no sync can come between and take the note back. The job that deletes later has no keys and could not ask.
     *
     * Step 2: this phone first hears what the others wrote ([hearsFirst]).
     *
     * The owner's tap and small files, so on mobile data too. [DriveDeleteAnswer.Unreached] when Drive does not answer:
     * nothing is marked then. Never throws, but for what [mark] throws.
     */
    fun beforeDelete(vault: UnlockedVaultV2, safeElsewhere: Set<ObjectId>, mark: () -> Unit): DriveDeleteAnswer = runs.exclusive {
        DriveTurn.forSync {
            val answer = askBeforeDelete(vault, safeElsewhere)
            if (answer == DriveDeleteAnswer.Marked) mark()
            answer
        }
    }

    private fun askBeforeDelete(vault: UnlockedVaultV2, safeElsewhere: Set<ObjectId>): DriveDeleteAnswer {
        val drive = states.read().drive?.takeIf { it.account.isNotEmpty() } ?: return DriveDeleteAnswer.Unreached
        return try {
            if (refuses(vault)) return DriveDeleteAnswer.Unreached
            val setHex = vault.activeSync?.setId?.toHex() ?: sets.setIdHex() ?: return DriveDeleteAnswer.Unreached
            val store = openStore(drive.account, setHex) { true } ?: return DriveDeleteAnswer.Unreached
            if (vault.activeSync == null) {
                // This phone has no place in the set, so it can neither read nor write a note there. A set that no phone is in
                // yet (an older app's, or one not begun) has none.
                val phones = store.list().keys.any { it == com.cairnlabs.core.sync.SyncNames.KEYS || it.startsWith("d/") }
                return if (phones) DriveDeleteAnswer.No(listOf(com.cairnlabs.core.sync.InTheWay.NotInSet)) else DriveDeleteAnswer.Marked
            }
            // Step 4: the backup there is a phone's that this one has not joined yet, and nothing is written there before the owner's answer.
            val about = vault.whoToAskAbout(store, now)
            if (about.isNotEmpty()) {
                looked(vault, drive.account, about, waits = true)
                return DriveDeleteAnswer.No(listOf(com.cairnlabs.core.sync.InTheWay.NotInSet))
            }
            if (cloudItems && !hearsFirst(vault, store, drive.account)) return DriveDeleteAnswer.Unreached
            val toCome = vault.stillToCome(store.list().keys)
            if (toCome > 0) return DriveDeleteAnswer.No(listOf(com.cairnlabs.core.sync.InTheWay.OwnItems(toCome)))
            when (val answer = vault.announceSetDelete(store, device(), drive.account, now, safeElsewhere)) {
                com.cairnlabs.core.sync.NoteAnswer.May -> {
                    vault.activeSync?.let { vault.forgetDriveHold(it.setId, drive.account) }
                    DriveDeleteAnswer.Marked
                }
                is com.cairnlabs.core.sync.NoteAnswer.No -> DriveDeleteAnswer.No(answer.because)
            }
        } catch (e: Exception) {
            DriveDeleteAnswer.Unreached // no exception text (rule 2)
        }
    }

    /**
     * Step 2: what the others wrote until now is in the index before the set is deleted. An item that this phone has never heard of may be there alone, if the
     * phone that sent it was removed since: with it on the list, the set is needed. Before step 2 every unlock had heard of all. The lists are read as at an
     * opening, but from Drive, and merged; nothing is sent, since it would go with the set. The records come first, so that the vault's change lock never waits
     * for the network. False: not everything could be read, so nobody can say that nothing needs the set.
     */
    private fun hearsFirst(vault: UnlockedVaultV2, store: SyncStore, account: String): Boolean {
        val state = vault.activeSync ?: return false
        val at = now()
        val names = store.list()
        val records = SetSync.recordsToRead(names.keys, state.deviceId, marks(vault)).associateWith { name ->
            if (name == SyncNames.HEAD) store.readRange(name, 0, SetSync.HEAD_BYTES_READ - 1L) else store.read(name)
        }
        val read = object : SyncStore by NoStore {
            override fun list(): Map<String, Long> = names
            override fun read(name: String): ByteArray = records[name]?.copyOf() ?: throw com.cairnlabs.core.backup.set.DestinationException(com.cairnlabs.core.backup.set.Problem.UNREACHABLE)
            override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
                read(name).let { it.copyOfRange(minOf(from, it.size.toLong()).toInt(), minOf(it.size.toLong(), toInclusive + 1).toInt()) }
            override fun fingerprint(name: String): String? = store.fingerprint(name)
        }
        fun merged(noUse: Set<String> = emptySet()) = vault.mergeLists(read, state.setId, at, account, now, ownHead(vault, state.setId.toHex()), noUse) { check(sets.takeBackOutbox(vault)) { "locked" } }
        var end = merged()
        if (end == ListsMerge.NeedsFile) {
            end = merged(noUse = vault.fetchBetter(store, state.setId, account, now, ownHead(vault, state.setId.toHex())))
        }
        return when (end) {
            // No place of this phone there: what it asks next says so.
            ListsMerge.NoPlace, ListsMerge.Alone -> true
            is ListsMerge.Done -> end.merged.heardAll
            // Another phone took this one's place: the next opening or sync says so, and the set is not this phone's to delete.
            ListsMerge.Revoked, ListsMerge.NotAttached -> false
            is ListsMerge.AsksFirst -> false
            // The original of a photo that is here only as its smaller copy is there, and did not come.
            ListsMerge.NeedsFile -> false
        }
    }

    /**
     * §26.14, on the Drive sync thread: the files of [items] leave this phone once Drive is proven to have them, with the phone's
     * turn at Drive held throughout. **Nothing calls this before "Free up space" is built** (a source test).
     */
    fun takeOffPhone(vault: UnlockedVaultV2, items: Collection<ObjectId>): FreeResult {
        fun no(why: FreeRefusal) = FreeResult(emptySet(), items.toSet().size, why)
        return runs.exclusive {
            DriveTurn.forSync {
                val drive = states.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() } ?: return@forSync no(FreeRefusal.BackupNotOn)
                if (refuses(vault)) return@forSync no(FreeRefusal.NotItsBackup)
                val setHex = vault.activeSync?.setId?.toHex() ?: return@forSync no(FreeRefusal.Drive(listOf(com.cairnlabs.core.sync.InTheWay.NotInSet)))
                val rule = Rule()
                val store = openStore(drive.account, setHex, rule::goOn)?.let { WhileAllowed(it, rule::goOn) } ?: return@forSync no(FreeRefusal.BackupNotOn)
                // Step 4: what is there may be the answer's to decide, and this would write a note.
                if (runCatching { vault.hasToAsk(store, now) }.getOrDefault(true)) return@forSync no(FreeRefusal.Drive(listOf(com.cairnlabs.core.sync.InTheWay.NotInSet)))
                vault.freeToDrive(store, device(), drive.account, items, now, folderIsOn = { states.read().folder != null }) { states.read().drive?.let { it.account == drive.account && !it.deleting } == true }
            }
        }
    }

    /**
     * §26.14, on the Drive sync thread: one item's file comes back from the account that is on now, from whichever set there the
     * list names. Throws when Drive cannot be reached; the item then stays on the list.
     */
    fun bringBack(vault: UnlockedVaultV2, id: ObjectId): BroughtBack = runs.exclusive {
        DriveTurn.forSync {
            val drive = states.read().drive?.takeIf { it.account.isNotEmpty() } ?: return@forSync BroughtBack.NOT_THERE
            if (refuses(vault)) return@forSync BroughtBack.NOT_THERE
            var end = BroughtBack.NOT_THERE
            for (hold in vault.manifest.backupOnly) {
                if (hold.kind != BackupHold.DRIVE || !hold.place.equals(drive.account, ignoreCase = true) || hold.items.none { it.id == id }) continue
                val rule = Rule()
                val store = openStore(drive.account, hold.setId.toHex(), rule::goOn)?.let { WhileAllowed(it, rule::goOn) } ?: continue
                end = vault.bringBackFromDrive(store, id)
                if (end == BroughtBack.HERE) break
            }
            end
        }
    }

    /**
     * Step 2, on the Drive sync thread: the owner turns Drive backup off, and nobody knows for sure whether another phone is in the set ([DriveSyncView.aloneOn]). One
     * listing, on the owner's tap, so on mobile data too. False also when Drive does not answer: access left behind does less harm than another phone's backup stopping.
     * It changes nothing there, so it takes no turn.
     */
    fun askOnlyPhone(vault: UnlockedVaultV2, account: String): Boolean = runCatching {
        val state = vault.activeSync
        if (!cloudItems || refuses(vault) || state == null || !isConnected() || states.read().drive?.let { it.account == account && !it.deleting } != true) return@runCatching false
        val names = openStore(account, state.setId.toHex()) { true }?.list()?.keys ?: return@runCatching false
        SyncNames.info(state.deviceId) in names && SetSync.isAlone(names, state.deviceId)
    }.getOrDefault(false)

    /** P34.7: the owner's answer on held deletes, on the vault's worker; returns how many still wait. The caller then starts a [run], which sends a keep to the other phones; step 2: or seals it for a job. */
    fun decideHeld(vault: UnlockedVaultV2, keep: Boolean, asked: Int? = null): HeldCounts {
        vault.decideHeldDeletes(keep, now(), asked)
        return heldItems(vault)
    }

    /** §26.8, on the vault's worker: what waits for the owner's answer now, counted anew. Opens no connection. */
    fun heldNow(vault: UnlockedVaultV2): HeldDeletes = if (vault.isLocked || refuses(vault)) HeldDeletes.NONE else vault.heldDeletes(now())

    /** As [decideHeld] with "delete", for what the owner was shown as [seen] ([com.cairnlabs.core.engine.v2.deleteHeld]). Null: done. Else nothing is deleted, and this is what waits now. */
    fun deleteHeld(vault: UnlockedVaultV2, seen: HeldDeletes): HeldDeletes? = vault.deleteHeld(seen, now())

    /** P35.16: the phone's backup is not [vault]'s ([closedTo]). */
    internal fun refuses(vault: UnlockedVaultV2): Boolean = !vault.mayUseDriveSync || closedTo(vault, sets.standing(vault))

}

private const val A_DAY_MS = 24L * 60 * 60 * 1000

/** Why the open vault needs a sync with the network ([DeviceSync.run]) that no job without keys can stand in for. */
enum class FullSyncReason {
    /** This phone has no finished place in the set: its first sync there is still to come or was cut off, phones are to be removed first (§26.12), or somebody deleted the set. */
    NO_PLACE,

    /** The set has a change record of this phone that its index does not count. */
    OWN_RECORD,

    /** The set has the original of a photo that is here only as its smaller copy ([ListsMerge.NeedsFile]). */
    BETTER_FORM,

    /** A job could not send this phone's record ([OutboxEnd.WAITS]): a file of it is gone or was changed since, or its number is taken there. */
    JOB_WAITS,

    /** §26.7: a phone that was removed on another account is in the set too, and the owner is asked before anything goes on there. */
    ASKS_FIRST,
}

/** What [DeviceSync.openFromLists] did. */
class Opening {
    /** The index is another one than before, so the screens read it again. What the sweeps deleted has its own answer. */
    var changed: Boolean = false
        internal set

    /** Lists were merged, all that the set had by them. */
    var merged: Boolean = false
        internal set

    /** When the set was listed that [merged] is about (ms); 0: there was none. */
    var listedAt: Long = 0
        internal set

    /** Another phone took this one's place: Drive backup is off now. */
    var revoked: Boolean = false
        internal set

    /** How many items have a file that Drive lost, and that waits to be sent again. */
    var sentAgain: Int = 0
        internal set

    /** The files of notes that are only in the backup, by their names there: longer than what comes by itself. For the next run to fetch. */
    var notesAway: Set<String> = emptySet()
        internal set

    /** Null: nothing here needs the network. */
    var fullSync: FullSyncReason? = null
        internal set
}

/** [DeviceSync.beforeDelete]'s answer. The page has its own words for each. */
sealed interface DriveDeleteAnswer {
    /** Nothing needs the set, and the state file says that it is being deleted. */
    object Marked : DriveDeleteAnswer

    /** The set is needed, or that is not known: it stays, and Drive backup stays on. */
    class No(val because: List<com.cairnlabs.core.sync.InTheWay>) : DriveDeleteAnswer

    /** Drive did not answer. */
    object Unreached : DriveDeleteAnswer
}

private fun setId(hex: String) = ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })

/** One at a time in this process: a sync and the owner's tap may both be here, and the choice read last must be the one kept. */
private val choices = com.cairnlabs.core.crypto.UseGuard()

/**
 * P36.18, any thread but a lock's, no network: takes a choice of quality made before this area was in a set, or while no
 * vault could take it, into [vault]'s own index ([DriveDestinationState.qualityToApply]). At High or Saver the area
 * joins its set here, with everything still to be sent, so a photo is held back from the first moment. And a quality
 * other than Original, wherever it came from, stops the keyless run's list of originals ([DriveDestinationState.bySyncOnly]).
 * Nothing for an area whose backup this is not ([closedTo]).
 */
fun applyDriveChoice(vault: UnlockedVaultV2, sets: BackupSets, states: AutoBackupStateStore, now: () -> Long): Unit = choices.exclusive {
    val drive = states.read().drive ?: return@exclusive
    if (vault.isLocked || drive.deleting || drive.account.isEmpty() || !vault.mayUseDriveSync || closedTo(vault, sets.standing(vault))) return@exclusive
    fun change(change: (DriveDestinationState) -> DriveDestinationState) {
        states.update { s -> s.drive?.takeIf { it.account == drive.account }?.let { s.copy(drive = change(it)) } ?: s }
    }
    if (drive.qualityToApply != 0) {
        val quality = PhotoQuality.of(drive.qualityToApply)
        if (vault.activeSync != null) {
            vault.setDriveQuality(quality, now())
            // What an earlier lock left for the job names the photos at the size chosen before. Also when the index had the
            // choice already: an earlier try may have ended right here. Until it is done the choice stays to be applied, and
            // the job waits for that ([BackupRun]).
            if (!sets.takeBackOutbox(vault)) return@exclusive
        } else if (quality != PhotoQuality.ORIGINAL) {
            if (vault.takenOverUnread) return@exclusive
            val hex = (if (runCatching { sets.status(vault) }.getOrNull() == SetStatus.OWNED) sets.setIdHex() else null) ?: return@exclusive
            // Before it joins: a stop in between must not lose it.
            if (drive.lastSuccessAt > 0) change { it.copy(originalsThere = true) }
            vault.attachToSet(NoStore, setId(hex), now, quality)
            vault.recallRemoved(states)
        }
        change { d -> if (d.qualityToApply == drive.qualityToApply) d.copy(qualityToApply = 0) else d }
    }
    if (PhotoQuality.of(vault.activeSync?.meta?.quality ?: 0) != PhotoQuality.ORIGINAL) change { it.copy(bySyncOnly = true) }
}

/** §26.7: after a repair without its index a vault does not know which phones its owner removed; the state file does. Opens no connection. */
private fun UnlockedVaultV2.recallRemoved(states: AutoBackupStateStore) {
    val phones = states.read().removed.phones
    if (phones.isNotEmpty()) rememberRemoved(phones.mapKeys { setId(it.key) })
}

/** [store], asking [goOn] before every call (P35.18); a call it refuses fails as a lost connection does, with nothing sent. */
private class WhileAllowed(private val store: SyncStore, private val goOn: () -> Boolean) : SyncStore {
    private fun ask() {
        if (!goOn()) throw com.cairnlabs.core.backup.set.DestinationException(com.cairnlabs.core.backup.set.Problem.UNREACHABLE)
    }

    override fun list(): Map<String, Long> { ask(); return store.list() }
    override fun isThere(name: String): Boolean { ask(); return store.isThere(name) }
    override fun find(name: String): Long? { ask(); return store.find(name) }
    override fun read(name: String): ByteArray { ask(); return store.read(name) }
    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray { ask(); return store.readRange(name, from, toInclusive) }
    override fun write(name: String, bytes: ByteArray) { ask(); store.write(name, bytes) }
    override fun upload(name: String, source: com.cairnlabs.core.io.RandomAccessSource) { ask(); store.upload(name, source) }
    override fun fingerprint(name: String): String? = store.fingerprint(name)
    override fun mark(name: String): com.cairnlabs.core.sync.FileMark? = store.mark(name)
    override fun delete(name: String) { ask(); store.delete(name) }
}

/**
 * P35.16: the phone's backup is not [vault]'s to see or to change: [vault] is a decoy ([isDecoyForBackup]), or the local
 * bundle is another area's. [status] is [BackupSets.standing]'s or [BackupSets.settle]'s. P35.27: with no bundle of
 * [vault]'s own, also when the areas it accounts for are a decoy's ([holdsADecoysAreas]), so on a phone with no backup too.
 * Its own bundle outweighs that: a set a decoy started under an older build goes on until the main vault's next unlock
 * stops it ([BackupSets.forgetIfDecoyOwns]), and no main vault can lose a backup it has.
 *
 * Reads memory only; [BackupSets] has the areas counted on `vaultIo` after the unlock and before any set is started.
 */
fun closedTo(vault: UnlockedVaultV2, status: SetStatus): Boolean =
    vault.isDecoyForBackup || status == SetStatus.ELSEWHERE || (status != SetStatus.OWNED && vault.holdsADecoysAreas)

/**
 * P35.16, on `vaultIo` after every unlock, behind [BackupSets.afterUnlock]: a vault that joined a Drive set by its 12
 * words gets a local bundle under that set's id. It proves, by the area's own keys, whose this phone's backup is, also
 * once the index is lost. Only the area that joined writes one, only while Drive is on and only if there is none; a
 * failure is tried again at the next unlock. With a folder on, this is the phone that made the set, its bundle damaged:
 * one that joined has no folder. It gets its bundle back but no [AutoBackupState.sharesSet], so its folder backup goes
 * on, with the originals ([AutoBackupState.bundleIsForDriveAlone]). With Drive alone the two cannot be told apart: such
 * a phone is taken for one that joined, and is refused a folder.
 */
fun BackupSets.holdJoinedSet(vault: UnlockedVaultV2, states: AutoBackupStateStore) {
    if (vault.isDecoyForBackup || vault.activeSync == null) return
    if (status(vault) != SetStatus.NONE) return
    // Step 2, part C: stopped right after the join: what the restore would have written next, so that it goes on without the words.
    if (states.readIfIntact() == AutoBackupStateStore.Intact.Missing) joinedAndWanting(vault)?.let { account ->
        states.write(
            AutoBackupState(
                drive = DriveDestinationState(account, itemsThere = vault.manifest.items.size, lastSuccessAt = vault.manifest.lastBackupAt, qualityAsked = true, synced = true),
                sharesSet = true,
            ),
        )
    }
    // First: with a bundle and no mark, a folder backup would be allowed under the other phones' set id.
    val next = states.update { s -> if (s.drive != null && s.folder == null) s.copy(sharesSet = true) else s }
    if (next.drive != null) startSet(vault)
}

/**
 * Step 4, §26.7: [phones] back up on [account], and the owner removed them on another one: nobody removes them here, and nothing comes from them, before the answer.
 * [waits]: this phone sends nothing and takes in nothing there until the answer. Empty: nobody has to be asked about.
 */
class RemovedHere(val account: String, val phones: List<com.cairnlabs.core.sync.DeviceView>, val waits: Boolean)

/** How [DeviceSync.lookForRemoved] went. */
enum class RemovedLook {
    /** [DeviceSync.removedHere] says who the owner is asked about, or that it is nobody. */
    LOOKED,
    NO_INTERNET,

    /** Drive did not answer, or not with what is needed. */
    UNREACHED,
    SIGNED_OUT,
}

/**
 * P34.7: what the last Drive sync saw. [devices] includes this phone
 * ([DeviceView.isThisPhone]); [heldDeletes] counts the items waiting for the
 * owner; [oldAppSeen]: an older app wrote the set's head, so nothing was
 * uploaded; [revoked]: another phone removed this one, Drive backup is off.
 */
data class DriveSyncView(
    val devices: List<com.cairnlabs.core.sync.DeviceView>,
    val heldDeletes: Int,
    val oldAppSeen: Boolean,
    val revoked: Boolean,
    /** The Google account that sync used; null when none has ended. */
    val account: String? = null,
    /** Step 2: this is from the lists a job fetched, which were made then (ms). Null: from a sync of the open vault. */
    val listedAt: Long? = null,
    /** Step 2: when the set was looked at that this tells of (ms), by a job or by a sync, for "Checked today". Null: not since this unlock. */
    val checkedAt: Long? = null,
    /** Step 4, §26.7: phones in the set that the owner removed on another account, and who has not said yet whether they stay in this set ([DeviceSync.answerRemoved]). */
    val askAbout: List<com.cairnlabs.core.sync.DeviceView> = emptyList(),
    /** Step 4: this phone backs up nothing on Drive and takes in nothing before that answer. Then [devices] is empty: the set is not this phone's to manage. */
    val waitsForAnswer: Boolean = false,
    /** [heldDeletes] by what "delete" would do to each here, for the words of the card. */
    val held: HeldCounts = HeldCounts(forGood = heldDeletes),
) {
    /** The same with [counts] of what waits for the owner's answer. */
    fun withHeld(counts: HeldCounts): DriveSyncView = copy(heldDeletes = counts.all, held = counts)

    /**
     * Step 2: whether no other phone is in the set on [account], where this says so for sure at [now]; null when it does not, as from lists that are older than
     * a day: then Drive has to be asked ([DeviceSync.askOnlyPhone]).
     */
    fun aloneOn(account: String, now: Long): Boolean? = when {
        this.account != account || devices.none { it.isThisPhone } -> null
        revoked || oldAppSeen || devices.any { !it.isThisPhone } -> false
        listedAt != null && now - listedAt !in 0..A_DAY_MS -> null
        else -> true
    }

    /**
     * P35.13: the sync, on [account], saw no other phone in the set. False whenever that is not known, as from lists that were made before. A removed phone
     * still counts: it needs Google's access to learn that it was removed (§26.7).
     */
    fun onlyThisPhoneOn(account: String): Boolean =
        this.account == account && listedAt == null && !revoked && !oldAppSeen && devices.any { it.isThisPhone } && devices.none { !it.isThisPhone }

    /** P35.18: the owner just removed [target]. Its revoke is on Drive, also when the sync that shows it waits for Wi-Fi. */
    fun withRemoved(target: ObjectId): DriveSyncView = copy(
        devices = devices.map { d ->
            if (d.id == target) com.cairnlabs.core.sync.DeviceView(d.id, d.info, revoked = true, merged = d.merged, isThisPhone = d.isThisPhone) else d
        },
    )
}
