package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.SkippedCopies
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.decideHeldDeletes
import com.cairnlabs.core.engine.v2.removeSyncDevice
import com.cairnlabs.core.engine.v2.holdsADecoysAreas
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.engine.v2.makeDriveCopies
import com.cairnlabs.core.engine.v2.markTakenOverRead
import com.cairnlabs.core.engine.v2.takenOverUnread
import com.cairnlabs.core.engine.v2.syncWithSet
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncStore

/** P35.23: how many copies [DeviceSync.prepareCopies] makes before its caller asks again whether it still may. */
private const val PREPARE_AT_ONCE = 5

/**
 * P34.6, plan decision 7: when an open vault syncs with its Drive set. No
 * live sync: at unlock and on "Back up now" (Sync now). Each run is one keyed
 * sync ([syncWithSet]); the keys never leave the vault. P35.10: runs have a
 * thread of their own, never the vault's worker, so a slow Drive holds up no
 * unlock, photo or import; [runs] lets one go at a time.
 * What is still waiting at a lock goes up without keys (P35.21, [OutboxRun]). The plan's keyless 6-hourly prefetch is not
 * built yet.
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
    private val copies: com.cairnlabs.core.engine.v2.PhotoJpegMaker? = null,
    /** P34.7: what each sync of a vault saw, for the Backup page. Called on the Drive sync thread. */
    private val onView: (UnlockedVaultV2, DriveSyncView) -> Unit = { _, _ -> },
    /** P35.18: the phone's network now. Asked often; opens no connection. If it throws, the sync waits as without Wi-Fi. */
    private val network: () -> PhoneConditions = { PhoneConditions(connected = true, unmetered = true, batteryLow = false) },
    /** P35.18: waits about 2 s, on the Drive sync thread, while the system finds out that Wi-Fi is gone. */
    private val letNetworkSettle: () -> Unit = { },
) {
    private val runs = com.cairnlabs.core.crypto.UseGuard()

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

    /** P35.18, on the Drive sync thread: the sync that is owed, if there is one and the network allows it now; else null. */
    fun catchUp(vault: UnlockedVaultV2): VaultSyncOutcome? = if (waiting && mayConnect()) run(vault) else null

    private fun mayConnect(): Boolean =
        states.read().driveOnMobileData || runCatching(network).getOrNull()?.let { it.connected && it.unmetered } == true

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
        return if (held == 0 && !revoked) null else DriveSyncView(emptyList(), held, oldAppSeen = false, revoked = revoked)
    }

    /** The owner read "another phone took over". On the vault's worker. */
    fun dismissTakenOver(vault: UnlockedVaultV2) = vault.markTakenOverRead()

    private fun heldItems(vault: UnlockedVaultV2): Int =
        vault.manifest.sync?.heldDeletes?.ops?.mapNotNull { it.targetItem }?.distinct()?.size ?: 0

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

    private fun record(account: String, at: Long, problem: com.cairnlabs.core.backup.set.Problem) {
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
            rememberTried(vault)
            // Copies first, each in its own commit, so this push already carries them.
            copies?.let { maker -> runCatching { vault.makeDriveCopies(maker, now) }.onFailure { if (it is com.cairnlabs.core.engine.VaultLockedException) throw it } }
            val outcome = vault.syncWithSet(store, me, now)
            // P35.21: the set knows everything the outbox held.
            if (outcome is VaultSyncOutcome.Synced) runCatching { sets.synced(vault, outcome.oldAppSeen) }
            states.update { s ->
                val d = s.drive?.takeIf { it.account == drive.account } ?: return@update s
                when (outcome) {
                    // Another phone took over: Drive backup stops here; nothing on this phone is deleted (§26.7).
                    is VaultSyncOutcome.Revoked -> s.copy(drive = null)
                    is VaultSyncOutcome.Synced -> s.copy(
                        drive = d.copy(
                            itemsThere = vault.manifest.items.size,
                            lastSuccessAt = if (outcome.oldAppSeen) d.lastSuccessAt else at,
                            lastAttemptAt = at,
                            lastProblem = null,
                            // Everything is there, so an upload a stopped run left is no longer needed.
                            pending = if (outcome.oldAppSeen) d.pending else null,
                            problemSince = 0,
                        ),
                    )
                    VaultSyncOutcome.NotAttached -> s
                }
            }
            when (outcome) {
                is VaultSyncOutcome.Synced -> onView(vault, DriveSyncView(outcome.devices, heldItems(vault), outcome.oldAppSeen, revoked = false, account = drive.account))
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

    /**
     * P35.23, on a thread of its own (P35.26), so that it never waits for a sync: makes the High quality or Saver copies of
     * the photos no sync has sent yet, so that they are ready when the vault locks: without keys nothing can make one. One
     * at a time, [goOn] asked before each; a sync that makes copies meanwhile takes turns with it, photo by photo.
     * Opens no connection, so it needs no Wi-Fi. Photos already on Drive wait for a sync, as before: after a change of
     * the quality there can be thousands. At most
     * [limit] a call. Returns how many were made.
     */
    fun prepareCopies(vault: UnlockedVaultV2, limit: Int = PREPARE_AT_ONCE, goOn: () -> Boolean): Int {
        val maker = copies ?: return 0
        if (vault.isLocked || !states.driveIsOn() || refuses(vault)) return 0
        rememberTried(vault)
        var made = 0
        while (made < limit && goOn() && !vault.isLocked) {
            val state = vault.activeSync ?: break
            // At Original a copy is only ever taken back, which the sync does.
            if (PhotoQuality.of(state.meta.quality) == PhotoQuality.ORIGINAL) break
            val unsent = state.pending?.ops.orEmpty().mapNotNullTo(HashSet()) { op -> op.item?.id?.takeIf { op.kind == SyncOp.PUT_ITEM } }
            if (unsent.isEmpty() || vault.makeDriveCopies(maker, now, limit = 1, only = unsent) == 0) break
            made++
        }
        return made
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
        runs.exclusive { vault.removeSyncDevice(store, target, afterN, now) }
        run(vault)
    }

    /** P34.7: the owner's answer on held deletes, on the vault's worker. The caller then starts a [run], which sends a keep to the other phones. */
    fun decideHeld(vault: UnlockedVaultV2, keep: Boolean) = vault.decideHeldDeletes(keep, now())

    /** P35.16: the phone's backup is not [vault]'s ([closedTo]). */
    private fun refuses(vault: UnlockedVaultV2): Boolean = !vault.mayUseDriveSync || closedTo(vault, sets.standing(vault))

    private fun setId(hex: String) = ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
}

/** [store], asking [goOn] before every call (P35.18); a call it refuses fails as a lost connection does, with nothing sent. */
private class WhileAllowed(private val store: SyncStore, private val goOn: () -> Boolean) : SyncStore {
    private fun ask() {
        if (!goOn()) throw com.cairnlabs.core.backup.set.DestinationException(com.cairnlabs.core.backup.set.Problem.UNREACHABLE)
    }

    override fun list(): Map<String, Long> { ask(); return store.list() }
    override fun isThere(name: String): Boolean { ask(); return store.isThere(name) }
    override fun read(name: String): ByteArray { ask(); return store.read(name) }
    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray { ask(); return store.readRange(name, from, toInclusive) }
    override fun write(name: String, bytes: ByteArray) { ask(); store.write(name, bytes) }
    override fun upload(name: String, source: com.cairnlabs.core.io.RandomAccessSource) { ask(); store.upload(name, source) }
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
    // First: with a bundle and no mark, a folder backup would be allowed under the other phones' set id.
    val next = states.update { s -> if (s.drive != null && s.folder == null) s.copy(sharesSet = true) else s }
    if (next.drive != null) startSet(vault)
}

/**
 * P34.7: what the last Drive sync saw. [devices] includes this phone
 * ([DeviceView.isThisPhone]); [heldDeletes] counts the ops waiting for the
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
) {
    /**
     * P35.13: the sync, on [account], saw no other phone in the set. False whenever that is not known. A removed phone
     * still counts: it needs Google's access to learn that it was removed (§26.7).
     */
    fun onlyThisPhoneOn(account: String): Boolean =
        this.account == account && !revoked && !oldAppSeen && devices.any { it.isThisPhone } && devices.none { !it.isThisPhone }

    /** P35.18: the owner just removed [target]. Its revoke is on Drive, also when the sync that shows it waits for Wi-Fi. */
    fun withRemoved(target: ObjectId): DriveSyncView = copy(
        devices = devices.map { d ->
            if (d.id == target) com.cairnlabs.core.sync.DeviceView(d.id, d.info, revoked = true, merged = d.merged, isThisPhone = d.isThisPhone) else d
        },
    )
}
