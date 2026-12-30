package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.FoldPendingException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.goesOnFrom
import com.cairnlabs.core.engine.v2.lookFromNotes
import com.cairnlabs.core.engine.v2.sealNotes
import com.cairnlabs.core.engine.v2.sealOutbox
import com.cairnlabs.core.engine.v2.sealSnap
import com.cairnlabs.core.engine.v2.takeSentRecord
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.driveCopies
import com.cairnlabs.core.engine.v2.idOfBlob
import com.cairnlabs.core.engine.v2.manifestForBackup
import com.cairnlabs.core.engine.v2.withCopies
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.textForBackup
import com.cairnlabs.core.engine.v2.anyDecoyArea
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.backup.auto.CLOUD_ITEMS
import com.cairnlabs.core.backup.auto.closedTo
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.io.RandomAccessSource

/**
 * Decides when the owner's backup set head is sealed, and keeps the latest
 * one in [store] (P10.6).
 *
 * **Only the area that owns the set ever seals into it** (plan decision 1).
 * Nothing in the clear says which area that is: after each unlock,
 * [afterUnlock] opens the local head's info record with the unlocked area's
 * own keys. If it opens, that area is the owner, and the set id, head
 * generation and index generation are cached in memory for that unlocked
 * vault instance. A decoy's keys do not open it, so a decoy never seals and
 * never learns the set exists.
 *
 * Threads: [afterUnlock], [startSet], [sealNow], [locked] and the task
 * [sealAtLock] returns run on `vaultIo`; [sealAtLock] runs on the main
 * thread. The cache is one volatile reference to an immutable [Owner],
 * compared by vault instance identity. Every write of the bundle and of the cache happens
 * under [writes]; a write made from a cached [Owner] goes ahead only if that
 * [Owner] is still the cached one, so a seal that lost a race (a newer seal,
 * an unlock, a [forget]) writes nothing. [sealAtLock] only reads the cache
 * and never waits.
 *
 * **No locked vault stays reachable from here:** the seal task clears the
 * cache instead of moving it on, and [locked], queued after it, clears a
 * cache still naming the locked vault. The next unlock reads ownership from
 * the bundle again.
 *
 * [beforeForget] (P10.8, plan decision 10) is called once, just before every
 * forget, while the bundle and the state file beside it are still there; the
 * Android hook stops the phone's backup jobs. It is called under [writes], so
 * it must not call back into this class, must not wait, and holds no key. Any
 * exception it throws is swallowed: the forget goes ahead regardless.
 *
 * [keepJoinedDrive] (P35.16) is asked after it when a decoy's set is forgotten
 * on a phone whose main vault syncs with the Drive set of the given id (32 hex
 * digits): it drops the decoy's part of the state, keeps the main vault's Drive
 * destination and answers true; false if there is none to keep, and then the
 * state goes too. The same rules hold for it.
 *
 * [onlyForDrive] (P35.16) says whether the bundle is of a set other phones use
 * too, with no folder backup beside it, so that it may name Drive's reduced
 * copies ([seal]). Its argument is true for a set that starts under such an id
 * now, before the state says so. A folder must always get the originals, so
 * anything unsure is false. Read on `vaultIo`.
 *
 * [folderNow] is the address of the folder that the automatic backup copies to now, or null. A set for a folder that this
 * area's index has items in (§8.4) goes on under the id that the index says; and after a repair without the index a new set
 * starts, since the list is gone with it and the next head would drop what only the old set has.
 *
 * [driveNow]: whether Drive backup is on. Then the repaired area goes on with its set instead: joining it again brings names, dates
 * and albums back (§26.12), and a new id would give that up for good. Until a sync has done so nothing is sealed, so a
 * run to the folder keeps the old list; after it, what only that list named stays in the folder ([BackupSetStore.repaired]). If
 * it cannot be told it counts as on: waiting is asked again at the next unlock, a new set is not taken back.
 * An open vault asks it too, before it empties Recently deleted ([UnlockedVaultV2.purgeExpired]).
 *
 * [accountNow] (step 2, part B): the account Drive backup is on, read at the unlock on `vaultIo`; null when it is off. [cloudItems]: with it a lock leaves
 * a job without keys what it needs beside the change record ([sealNotes]), and the open vault a snapshot now and then ([snapWhileOpen]).
 *
 * [asksNow] (step 4, §26.7): whether the last look at the set, by a sync or by a job, found a phone there that the owner has to be asked about first, on the
 * account that Drive backup is on. Then nothing in the open vault runs out, from its unlock on.
 *
 * [arriving] (step 2, part C): the files that are on their way here from the set; they go wherever the outbox does.
 */
class BackupSets(
    private val store: BackupSetStore,
    private val clock: () -> Long,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    private val beforeForget: () -> Unit = {},
    private val keepJoinedDrive: (liveSetHex: String) -> Boolean = { false },
    private val onlyForDrive: (startsShared: Boolean) -> Boolean = { false },
    private val folderNow: () -> String? = { null },
    private val driveNow: () -> Boolean = { false },
    private val accountNow: () -> String? = { null },
    private val cloudItems: Boolean = CLOUD_ITEMS,
    private val arriving: ArrivingFiles? = null,
    private val asksNow: (knowsOfRemoved: Boolean) -> Boolean = { false },
) {

    /** What this area's own head said, for one unlocked vault instance. Holds no key. [forDrive] as in [seal]. [waits]: see [driveNow]. */
    private class Owner(
        val vault: UnlockedVaultV2,
        val setId: ByteArray,
        val headGeneration: Long,
        val indexGeneration: Long,
        val forDrive: Boolean,
        /** §27.7: the text shards (and whether text reading was on) the head names, so a change to them seals a new one. */
        val text: SmartState?,
        val waits: Boolean = false,
    ) {
        /** A set that has no head yet: the one before it is left alone, see [folderNow]. */
        val startsAnew: Boolean get() = headGeneration == 0L
    }

    @kotlin.concurrent.Volatile
    private var owner: Owner? = null

    /** P35.21: the outbox as [owner]'s unlock found it, or as it was sealed since, so that a lock need not read it. Ciphertext only. */
    @kotlin.concurrent.Volatile
    private var lastOutbox: Outbox? = null

    /** Step 2, of [owner]'s unlock: the account then, and whether a job had found that only a sync can go on ([LockedNotes.needsSync]) and none has ended since. */
    @kotlin.concurrent.Volatile
    private var account: String? = null

    @kotlin.concurrent.Volatile
    private var needsSync = false

    /** What [snapWhileOpen] sealed last, by its number and the record before it: not again for the same. */
    @kotlin.concurrent.Volatile
    private var lastSnap: LockedSnap? = null

    /**
     * P35.26: the owner's vault is open in this process, from its unlock until [locked], which comes after the lock's own
     * outbox is written. Not the same as [owns]: [sealAtLock]'s task lets go of the vault earlier. Any thread.
     */
    @kotlin.concurrent.Volatile
    var isOpen: Boolean = false
        private set

    /** Held for every write of the bundle or the cache. Never held while taking a vault's change lock. */
    private val writes = UseGuard()

    /**
     * After an unlock, on `vaultIo`. A duress unlock, or one while its erase is
     * pending, forgets the set (plan decision 8). Otherwise this area owns the
     * set only if the local head opens with its keys and names its vault; a set
     * a decoy started before P35.16 is let go of ([settle]).
     * The cache is cleared first and set only on success, so a throw leaves
     * no owner.
     */
    fun afterUnlock(vault: UnlockedVaultV2) {
        vault.driveBackupIsOn = ::driveIsOn
        vault.asksAboutPhone = runCatching { asksNow(vault.knowsOfRemoved) }.getOrDefault(false)
        val found = writes.exclusive {
            owner = null
            isOpen = false
            // P15.2 fix round M2, P35.16: whatever set there is belongs to an area the erase took, or was started by
            // this one before decoys stopped backing up. With only `erase_pending` a killed session left it behind.
            if (vault.duressUnlockDue || vault.manifest.erasePending) {
                forgetHoldingWrites(keepsFiles = true) // the erase destroys them, and this unlock must not wait for it
                true
            } else {
                takeHoldingWrites(vault)
            }
        }
        // Best effort: the backup page settles again, and nothing else asks before it.
        if (!found) runCatching { forgetIfDecoyOwns(vault) }
        else owner?.takeIf { it.vault === vault }?.let {
            if (it.startsAnew) startAnew(vault)
            // Drive was turned off before the sync that it waited for, and this area is in the set for good.
            else if (it.waits && vault.activeSync != null && !driveIsOn()) runCatching { endWait(vault) }
        }
        countAreas(vault)
    }

    /**
     * The new set's list takes the old one's place on the phone at once: a process killed before the next lock could not tell
     * any more that the index was lost. If it cannot be written, the old list is
     * deleted all the same, and the next seal makes the new one.
     */
    private fun startAnew(vault: UnlockedVaultV2) {
        if (runCatching { sealNow(vault) }.getOrNull() != null) return
        writes.exclusive { if (owner?.startsAnew == true) runCatching { store.forgetBundle() } }
    }

    private fun driveIsOn(): Boolean = runCatching { driveNow() }.getOrDefault(true)

    /**
     * The index of [vault] knows by now what its set on Drive knows, so the next list may take the old one's place. What only the old
     * one names is written down first, but for the files of items that were deleted. The lock seals the next one, which also queues
     * the run for it. An older app in the set changes nothing here: what the other phones know was merged all the same.
     */
    private fun endWait(vault: UnlockedVaultV2) {
        writes.exclusive {
            val cached = owner?.takeIf { it.vault === vault && it.waits } ?: return@exclusive
            val old = store.read()?.takeIf { it.setId.contentEquals(cached.setId) } ?: return@exclusive
            val index = vault.manifestForBackup()
            val named = index.items.flatMapTo(HashSet()) { listOf(BackupSetV1.pieceName(it.id, ItemKind.BLOB), BackupSetV1.pieceName(it.thumbId, ItemKind.THUMBNAIL)) }
            val deleted = index.sync?.meta?.purged.orEmpty().mapTo(HashSet()) { BackupSetV1.pieceName(it.id, ItemKind.BLOB) }
            val left = store.repaired(cached.setId)?.names.orEmpty().toHashSet()
            var leaves = false
            for (piece in old.itemPieces) {
                // A preview stands behind its file (§24.5).
                if (piece.name.endsWith(".blob")) leaves = piece.name !in named && piece.name !in deleted
                if (leaves && piece.name !in named) left += piece.name
            }
            store.writeRepaired(cached.setId, BackupSetStore.Repaired(waiting = false, left))
            owner = Owner(vault, cached.setId, cached.headGeneration, 0, cached.forDrive, cached.text)
        }
    }

    /**
     * On `vaultIo`, by a repair that is about to leave out the items whose files are [ids], since none of them opens on this phone: the folder may have
     * their only good copy, so what the list there names of them stays ([BackupSetStore.repaired]), although no later list does. Written before the
     * repair writes anything, so a process killed in between loses nothing. Needs no key: the ids of another area's items are on no list here,
     * and then nothing is written. Throws if it could not be written.
     */
    fun keepInFolder(ids: Set<ObjectId>): Unit = writes.exclusive {
        val bundle = store.read() ?: return@exclusive
        val blobs = ids.mapTo(HashSet()) { BackupSetV1.pieceName(it, ItemKind.BLOB) }
        val kept = HashSet<String>()
        var keeps = false
        for (piece in bundle.pieces) {
            // A preview stands behind its file (§24.5).
            if (piece.name.endsWith(".blob")) keeps = piece.name in blobs
            if (keeps) kept += piece.name
        }
        if (kept.isEmpty()) return@exclusive
        val before = store.repaired(bundle.setId)
        store.writeRepaired(bundle.setId, BackupSetStore.Repaired(before?.waiting == true, before?.names.orEmpty() + kept))
    }

    /**
     * Under [writes]: takes off the names that [keepInFolder] and [endWait] wrote down what need not be there. A repair that noted a photo and was then cut
     * off left it in the vault, so the list says itself what becomes of its files ([listed]); and what the owner deleted for good since, here or on another
     * phone, is to leave the folder. Otherwise both stay there for ever. While a list waits everything stays ([BackupSetStore.repaired]).
     */
    private fun settleKept(setId: ByteArray, index: ManifestV2, listed: () -> List<String>) {
        val kept = store.repaired(setId)?.takeIf { !it.waiting && it.names.isNotEmpty() } ?: return
        val deleted = index.sync?.meta?.purged.orEmpty().map { BackupSetV1.pieceName(it.id, ItemKind.BLOB) }
        val left = kept.names - listed().toHashSet() - deleted.toHashSet()
        if (left.size == kept.names.size) return
        // A preview stands behind its file (§24.5): with no file left none is kept.
        store.writeRepaired(setId, BackupSetStore.Repaired(waiting = false, if (left.none { it.endsWith(".blob") }) emptySet() else left))
    }

    /** The folder's address, null also when it cannot be told. */
    private fun folder(): String? = runCatching { folderNow() }.getOrNull()

    /**
     * P35.27, on `vaultIo`, never under [writes]: whether [vault] is a decoy by the areas it accounts for, worked out once and
     * kept on the vault for [closedTo]. Not asked of one that has a backup. A failure leaves it open, as before.
     */
    private fun countAreas(vault: UnlockedVaultV2) {
        if (!owns(vault) && !vault.isDecoyForBackup && vault.activeSync == null) runCatching { vault.settleAreasHeld() }
    }

    /**
     * Under [writes]: whether the local head opens with [vault]'s own keys. If so this area owns the set, and the cache
     * says so, or the set is forgotten when the area is a decoy ([isDecoyForBackup]).
     */
    private fun takeHoldingWrites(vault: UnlockedVaultV2): Boolean {
        val own = store.read()?.let { ownHead(vault, it) } ?: return false
        if (vault.isDecoyForBackup) {
            forgetHoldingWrites()
        } else {
            // The list on the phone was sealed from an index that is younger than this one: this one was made anew by a repair.
            // With Drive on it goes on with its set and waits ([driveNow]).
            val waited = store.repaired(own.setId)
            val lost = folder() != null && (vault.indexWasLost || own.indexGeneration > vault.manifest.generation)
            val anew = (lost || waited?.waiting == true) && vault.activeSync == null && folder() != null && !driveIsOn()
            val waits = !anew && (lost || waited?.waiting == true)
            // Before anything is sealed. If it cannot be written, the generations say the same at the next unlock, mostly.
            if (waits && waited?.waiting != true) runCatching { store.writeRepaired(own.setId, BackupSetStore.Repaired(waiting = true, waited?.names.orEmpty())) }
            if (!waits && !anew) runCatching { settleKept(own.setId, vault.manifest) { piecesOf(vault.manifestForBackup()).map { it.name } } }
            lastOutbox = if (anew) null else store.readOutbox()
            vault.goesOnFrom(lastOutbox)
            if (cloudItems) takeBackNotes(vault, own.setId)
            owner = if (anew) Owner(vault, random(SET_ID_BYTES), 0, 0, forDrive = false, text = null)
            else Owner(vault, own.setId, own.generation, own.indexGeneration, forDriveOnly(startsShared = false), own.text, waits)
            isOpen = true
            // Read off `vaultIo`'s queue a lock could have come between: no locked vault stays reachable from here.
            if (vault.isLocked) {
                owner = null
                isOpen = false
            }
        }
        return true
    }

    /** Under [writes], before [isOpen]: the last lock's notes are not to go any more. A failure leaves them, and the job still stops for the open vault. */
    private fun takeBackNotes(vault: UnlockedVaultV2, setId: ByteArray) {
        lastSnap = null
        account = runCatching { accountNow() }.getOrNull()
        val notes = runCatching { store.takeBackNotes(setId) }.getOrNull()
        needsSync = notes?.needsSync == true
        if (notes != null) account?.let { on -> runCatching { vault.lookFromNotes(notes, on) } }
    }

    /** Step 2: a job could not send what the last lock had left, and only a sync of the open [vault] can go on. Until one ends. */
    fun waitsForSync(vault: UnlockedVaultV2): Boolean = needsSync && owns(vault)

    private fun ownHead(vault: UnlockedVaultV2, bundle: SealedBundle) =
        BackupSetV1.readOwnHead(ArraySource(bundle.head), vault.area, vault.keys.indexKey, vault.keys.backupInfoKey, vault.vaultId)

    /**
     * P35.16, on `vaultIo`: [status], with ELSEWHERE left only for a set that is neither [vault]'s own nor its decoy's.
     * Its own is owned again (a bundle that could not be written, or a failed read at the unlock, leaves the cache
     * empty while the set is still its own), and its decoy's is forgotten, so the main vault can back up.
     */
    fun settle(vault: UnlockedVaultV2): SetStatus {
        countAreas(vault)
        val found = writes.exclusive { if (!owns(vault) && takeHoldingWrites(vault)) null else statusHoldingWrites(vault) }
        // Just taken (owned again) or just forgotten.
        if (found == null) return status(vault)
        return if (found == SetStatus.ELSEWHERE && forgetIfDecoyOwns(vault)) SetStatus.NONE else found
    }

    /** P35.16, any thread: [status], with a set whose head opens with [vault]'s own keys as OWNED, cached or not. Changes nothing. */
    fun standing(vault: UnlockedVaultV2): SetStatus = writes.exclusive {
        val found = statusHoldingWrites(vault)
        if (found == SetStatus.ELSEWHERE && store.read()?.let { ownHead(vault, it) } != null) SetStatus.OWNED else found
    }

    /** True only when the cache is for this very vault instance. */
    fun owns(vault: UnlockedVaultV2): Boolean = owner?.vault === vault

    /** P36.8: the generation of the head last sealed for [vault], 0 when it does not own the set. Any thread; changes nothing. */
    fun sealedGeneration(vault: UnlockedVaultV2): Long = owner?.takeIf { it.vault === vault }?.headGeneration ?: 0L

    /** A set's list as the phone keeps it: the id of the set, and the item files it names, in its order (§24.5). */
    class SealedList(val setId: ObjectId, val generation: Long, val files: List<ObjectId>)

    /**
     * Step 1c, on `vaultIo`: the list last sealed for [vault]; null when it does not own the set, or while that list says nothing of
     * the index: it is from before a repair, and a sync or a new set comes first ([driveNow], [folderNow]). Reads no key.
     */
    fun sealedList(vault: UnlockedVaultV2): SealedList? = writes.exclusive {
        val own = owner?.takeIf { it.vault === vault && !it.waits && !it.startsAnew } ?: return@exclusive null
        store.read()?.takeIf { it.setId.contentEquals(own.setId) }
            ?.let { b -> SealedList(ObjectId.of(b.setId), b.headGeneration, b.itemPieces.mapNotNull { idOfBlob(it.name) }) }
    }

    /**
     * Where [vault]'s area stands with the local set (P10.7, plan decision 1),
     * on `vaultIo`: [SetStatus.OWNED] if [owns]; [SetStatus.ELSEWHERE] if the
     * bundle's head verifies but [vault] does not own it (another area owns
     * it); otherwise [SetStatus.NONE], including a bundle that is damaged.
     * Reads no key and changes nothing.
     */
    fun status(vault: UnlockedVaultV2): SetStatus = writes.exclusive { statusHoldingWrites(vault) }

    /** [status] for a caller already holding [writes], which is not promised to be reentrant. */
    private fun statusHoldingWrites(vault: UnlockedVaultV2): SetStatus {
        if (owns(vault)) return SetStatus.OWNED
        val bundle = store.read() ?: return SetStatus.NONE
        return if (BackupSetV1.verify(ArraySource(bundle.head))) SetStatus.ELSEWHERE else SetStatus.NONE
    }

    /**
     * P12.3c K1: true while the owner's vault is open and its index has moved past the one the local bundle was
     * sealed from, so a piece the bundle names may have been replaced by an edit since. Memory only: false with no
     * owner cached (a locked vault, another area open, a process started since), which lets a run move on as before.
     * True as well while the next list waits for a sync ([driveNow]), whatever the generations of a rebuilt index say.
     * Any thread; reads the cache and the vault's current `manifest` reference, as [sealAtLock] does, and never waits.
     *
     * Results of Smart features read since (§27.7) do not count, on purpose (review F9, 2026-12-25). They are replaced
     * every few seconds while reading goes on, and a held run waits for the next lock or "Back up now", so every run
     * could end held, with new photos copied and no head that names them. Moving on costs only results: the
     * destination's head then names a shard that is not there, a restore leaves it out and reads those photos again, and
     * the next head, which [sealNow] and [sealAtLock] make for changed results too, names the new shard.
     */
    fun bundleIsBehind(): Boolean {
        val cached = owner ?: return false
        return try {
            cached.waits || cached.vault.manifest.contentGeneration > cached.indexGeneration
        } catch (e: Exception) {
            false
        }
    }

    /** For tests: the vault instance the cache names, if any. */
    internal val cachedVault: UnlockedVaultV2? get() = owner?.vault

    /**
     * After [vault] locked, on `vaultIo`, queued after [sealAtLock]'s task:
     * clears the cache if it still names [vault], so its decrypted index is
     * not kept reachable. A cache for another vault instance is left alone.
     */
    fun locked(vault: UnlockedVaultV2): Unit = writes.exclusive {
        if (owner?.vault === vault) owner = null
        if (owner == null) isOpen = false
    }

    /**
     * Starts a set for [vault]'s area, its head at generation 1, written to
     * [store]; this area then owns it. On `vaultIo`, under the vault's change lock.
     *
     * The set id is new, unless the vault already syncs with a Drive set
     * ([activeSync]): then it is that set's (P35.14). Turning Drive off forgets
     * the bundle but not the vault's place in its set, so a new id here would
     * split the backup: the sync writes to one set, the upload job to another,
     * and a restore from the second finds no other phone to stop. §8.4: or the id of the set in [folder], where this
     * vault has items that are only there.
     *
     * @throws SetOwnedElsewhereException if the phone's backup is not [vault]'s
     *   ([closedTo]): the bundle's head verifies and another area owns it (plan
     *   decision 1), or [vault] is a decoy (P35.16, P35.27). Checked first, before any
     *   randomness is drawn or anything is written, so a decoy can never
     *   replace the owner's bundle.
     * @throws FoldPendingException if an entry is still mid-fold (§24.3).
     */
    fun startSet(vault: UnlockedVaultV2, folder: String? = folder()): SealedBundle = vault.change {
        countAreas(vault)
        if (closedTo(vault, status(vault))) throw SetOwnedElsewhereException()
        val manifest = vault.manifest
        if (isMidFold(manifest)) throw FoldPendingException()
        // P19.5: no backup set until the words are saved (they are the only key to it).
        if (manifest.wordsNotSaved) throw com.cairnlabs.core.engine.v2.WordsNotSavedException()
        val live = vault.activeSync?.setId?.toByteArray()
        val forDrive = live != null && forDriveOnly(startsShared = true)
        // §8.4: the bundle was damaged or forgotten, and the folder has items that are nowhere else: its set goes on.
        val held = manifest.backupOnly.lastOrNull { it.kind == BackupHold.FOLDER && folder != null && it.place == folder }?.setId?.toByteArray()
        val bundle = seal(vault, manifest, live ?: held ?: random(SET_ID_BYTES), 1, forDrive)
        writes.exclusive { commit(vault, bundle, manifest, forDrive) }
        bundle
    }

    /**
     * Seals the next head now, on `vaultIo`, under the vault's change lock.
     * Null when this area is not the owner, nothing changed since the last
     * head, an entry is mid-fold, or a sync has to come first ([driveNow]).
     */
    fun sealNow(vault: UnlockedVaultV2): SealedBundle? = vault.change {
        val cached = owner
        val manifest = vault.manifest
        val setId = cached?.let { liveSetId(vault, it) }
        if (cached == null || setId == null || cached.vault !== vault || cached.waits || isMidFold(manifest) ||
            (manifest.contentGeneration <= cached.indexGeneration && setId.contentEquals(cached.setId) && textForHead(manifest) == cached.text)
        ) {
            null
        } else {
            val bundle = seal(vault, manifest, setId, cached.headGeneration + 1, cached.forDrive)
            writes.exclusive {
                if (owner === cached) {
                    commit(vault, bundle, manifest, cached.forDrive)
                    bundle
                } else {
                    null
                }
            }
        }
    }

    /**
     * Before the vault locks, on the main thread (plan decision 2, rule 5).
     * **Takes no change lock and never throws.** Seals the next head from the
     * current `manifest` reference, an immutable snapshot, and returns the
     * task that writes it and moves the cache on; null when this area is not
     * the owner, nothing changed, an entry is mid-fold, or anything fails.
     *
     * The snapshot is safe without the lock: `writeHead` drops `children` and
     * refuses `pending_fold`, so it reads no secret a concurrent change could
     * close. `manifest` is not volatile, so the snapshot may be slightly
     * stale; the index generation only rises, so `>` never seals an older
     * index under a newer head generation.
     *
     * The task runs on `vaultIo` and may throw. It writes nothing if the
     * cache moved on in the meantime (a newer seal, an unlock, a [forget]).
     * It leaves the cache empty, never naming the locked vault: the next
     * unlock reads the head it wrote.
     */
    fun sealAtLock(vault: UnlockedVaultV2): (() -> Unit)? =
        try {
            val cached = owner
            val manifest = vault.manifest
            if (cached == null || cached.vault !== vault || cached.waits || isMidFold(manifest) ||
                (manifest.contentGeneration <= cached.indexGeneration && textForHead(manifest) == cached.text)
            ) {
                null
            } else {
                val bundle = seal(vault, manifest, liveSetId(vault, cached), cached.headGeneration + 1, cached.forDrive)
                val task: () -> Unit = {
                    writes.exclusive {
                        if (owner === cached) {
                            owner = null
                            store.write(bundle)
                            runCatching { settleKept(bundle.setId, manifest) { bundle.pieces.map { it.name } } }
                        }
                    }
                }
                task
            }
        } catch (e: Throwable) {
            null // Rule 5: the lock never fails because of a backup.
        }

    /**
     * P35.21, before the vault locks, on the main thread, beside [sealAtLock] and under the same rules: takes no lock,
     * reads no file, never throws. What this area has still to tell its Drive set is sealed as one change record
     * ([sealOutbox]). Returns the task that keeps it for the background job, or null: not the owner, nothing waiting, or
     * a failure. The task runs on `vaultIo`, **after** [sealAtLock]'s, which may move the bundle to the live set; it
     * answers whether there is something for the job to send.
     */
    fun outboxAtLock(vault: UnlockedVaultV2): (() -> Boolean)? =
        try {
            if (owner?.vault !== vault) {
                null
            } else {
                val last = lastOutbox
                val quality = vault.qualityInIndex()
                val next = vault.sealOutbox(last, random)
                // Step 2: a few hundred bytes more, and the names that may go. No snapshot: that one holds the whole index.
                val beside = if (cloudItems) runCatching { vault.sealNotes(last, next, account, needsSync, clock(), random) }.getOrNull() else null
                // One sealed while the vault was open may be there instead, for the same changes or fewer.
                if (next == null && beside == null) null else ({
                    val sends = next != null && ((next !== last && quality == vault.qualityInIndex() && store.keepOutbox(next)) || store.readOutbox()?.sent == false)
                    // Behind the outbox, which it names. Without it the files stay on Drive a little longer.
                    if (beside != null) runCatching { if (store.hasBundle()) store.keepNotes(beside) }
                    sends
                })
            }
        } catch (e: Throwable) {
            null // Rule 5: the lock never fails because of a backup.
        }

    /**
     * P35.26, on `vaultIo`, a while after the last change of the open [vault]: what [outboxAtLock] would seal now, in case
     * the app is killed before it can lock. The same answer and the same rules: no change lock, and never a throw.
     *
     * The task writes nothing once [vault] is locked or no longer the owner, or when a sync committed meanwhile. A lock
     * that comes in between has the last word: its own task is queued behind this one. Not to be called while a keyless
     * run has the turn ([com.cairnlabs.core.backup.auto.DriveTurn.running]): it may be sending the outbox this one goes on from.
     */
    fun outboxWhileOpen(vault: UnlockedVaultV2): (() -> Boolean)? =
        try {
            if (vault.isLocked || !owns(vault)) {
                null
            } else {
                val last = store.readOutbox()
                val quality = vault.qualityInIndex()
                val next = vault.sealOutbox(last, random, mayLook = true)
                if (next == null) null else ({ writes.exclusive { quality == vault.qualityInIndex() && keepWhileOpen(vault, last, next) } })
            }
        } catch (e: Throwable) {
            null // Locked in the middle of it, as a rule: the lock has sealed its own.
        }

    /** Under [writes], as [synced] is: a sync's commit comes before this, which then keeps nothing, or after, and settles it. */
    private fun keepWhileOpen(vault: UnlockedVaultV2, last: Outbox?, next: Outbox): Boolean {
        if (vault.isLocked || !owns(vault) || vault.manifest.sync?.nextN != next.committedN) return false
        if (next !== last && !store.keepOutbox(next)) return false
        lastOutbox = next
        return !next.sent
    }

    /**
     * Step 2, part B, on `vaultIo`, behind [outboxWhileOpen]'s task and under the same rules: this phone's next snapshot, when its records on the set have
     * piled up ([sealSnap]). It goes up with a later job, right behind the outbox that is there now. Whether one was sealed. Never a throw.
     */
    fun snapWhileOpen(vault: UnlockedVaultV2): Boolean =
        try {
            val box = if (!cloudItems || vault.isLocked || !owns(vault)) null else store.readOutbox()
            val snap = if (!cloudItems || vault.isLocked || !owns(vault)) null else vault.sealSnap(box, random, lastSnap)
            writes.exclusive {
                if (snap == null || vault.isLocked || !owns(vault) || vault.manifest.sync?.nextN != snap.committedN) false else {
                    store.keepSnap(snap)
                    lastSnap = snap
                    true
                }
            }
        } catch (e: Throwable) {
            false
        }

    /** P35.21, after a sync of [vault] was committed, on the Drive sync thread: [BackupSetStore.settleOutbox]. Ends a wait too ([driveNow]). */
    fun synced(vault: UnlockedVaultV2, oldApp: Boolean) {
        val nextN = vault.manifest.sync?.nextN ?: return
        writes.exclusive {
            store.settleOutbox(nextN, oldApp)
            if (cloudItems) {
                store.dropNotes()
                lastSnap = null
                if (!oldApp && owns(vault)) needsSync = false
            }
        }
        if (owner?.let { it.vault === vault && it.waits } == true) endWait(vault)
    }

    /**
     * Step 2, part B, at the opening, on the Drive sync thread: what a job sent while the vault was locked counts as sent from here on, by
     * the outbox's own mark and without a request ([takeSentRecord]). Whether there was such an outbox. Only the owner's.
     */
    fun takeSent(vault: UnlockedVaultV2): Boolean {
        val box = writes.exclusive { if (owns(vault)) store.readOutbox() else null } ?: return false
        if (!vault.takeSentRecord(box)) return false
        val nextN = vault.manifest.sync?.nextN ?: return true
        // Stopped before this, it stands for a number that the index has passed, and nobody goes on from it.
        writes.exclusive {
            store.settleSent(nextN)
            if ((lastOutbox?.committedN ?: nextN) < nextN) lastOutbox = null
        }
        return true
    }

    /** Step 2, part B, after lists were merged that a job fetched: whether an older app writes to the set, as they have it ([BackupSetStore.settleOutbox]). */
    fun listsMerged(vault: UnlockedVaultV2, oldApp: Boolean) {
        val nextN = vault.manifest.sync?.nextN ?: return
        writes.exclusive { store.settleOutbox(nextN, oldApp) }
    }

    /** P35.26, on `vaultIo`: Drive backup was turned off while the folder goes on with the set. */
    fun forgetOutbox(): Unit = writes.exclusive {
        lastOutbox = null
        lastSnap = null
        needsSync = false
        store.forgetOutbox()
        runCatching { arriving?.forget() }
    }

    /** Step 2, part C: the files of the set [setId] on [account] that are still to be fetched to this phone; no sync brings those by the way. */
    internal fun wanted(setId: ObjectId, account: String): Set<String> =
        if (!cloudItems) emptySet() else store.readWanted()?.takeIf { it.isOf(setId, account) }?.names.orEmpty().toHashSet()

    /** docs/PLAN_CLOUD_3.md, job 5: the set has other forms of some photos now ([renamed]), and the queue's list goes by them ([com.cairnlabs.core.backup.auto.wantRenamed]). */
    internal fun wantInstead(setId: ObjectId, account: String, renamed: Map<String, Pair<String, Long>>) {
        if (cloudItems && renamed.isNotEmpty()) com.cairnlabs.core.backup.auto.wantRenamed(store, arriving, setId, account, wanted(setId, account), renamed)
    }

    /**
     * Step 2, part C, on `vaultIo`: the account of the set that [vault] joined and still wants files of. With no word of any backup in the state file the app was
     * stopped right after the join, before it wrote that Drive backup is on. Null: nothing is wanted, or not of the vault's own set.
     */
    internal fun joinedAndWanting(vault: UnlockedVaultV2): String? {
        val wanted = (if (cloudItems) store.readWanted() else null) ?: return null
        val setId = vault.activeSync?.setId ?: return null
        return vault.manifest.backupOnly.firstOrNull { h -> h.kind == BackupHold.DRIVE && h.setId == setId && h.place?.let { wanted.isOf(setId, it) } == true }?.place
    }

    /**
     * On `vaultIo`, before Drive backup is turned off: nothing more is to be fetched. First, since what is still wanted by a vault that
     * joined a set, with no word of Drive backup beside it, stands for a restore that was cut short ([com.cairnlabs.core.backup.auto.holdJoinedSet]).
     */
    fun forgetWanted() {
        store.dropWanted()
        runCatching { arriving?.forget() }
    }

    /** What an outbox is sealed at. P36.18: one sealed right before a commit that changes it is not kept after that commit. */
    private fun UnlockedVaultV2.qualityInIndex(): Int? = manifest.sync?.meta?.quality

    /**
     * P36.18, not on the main thread: the quality of [vault]'s photos on Drive changes; [BackupSetStore.takeBackOutbox].
     * False when the vault locked and one that its set sealed may still be there: to be asked again. Needs no key.
     */
    fun takeBackOutbox(vault: UnlockedVaultV2): Boolean = writes.exclusive {
        if (!owns(vault)) {
            val there = store.readOutbox()
            if (there == null || there.sent || there.setId != vault.manifest.sync?.setId) return@exclusive true
            if (vault.isLocked) return@exclusive false
        }
        lastOutbox = store.takeBackOutbox()
        true
    }

    /**
     * The id of the set the local bundle holds, spelled as the 32 lower case hex
     * digits every destination names its set folder with (P10.8 decision 9), or
     * null if there is no bundle. Reads no key.
     */
    fun setIdHex(): String? = writes.exclusive { store.read()?.setId?.let { BackupSetV1.folderName(it) } }

    /** Deletes the bundle and clears the cache (plan decision 8). */
    fun forget(): Unit = writes.exclusive { forgetHoldingWrites() }

    /**
     * If [parent]'s decoy, or the decoy's own decoy, owns the set (its head opens
     * under that area's keys, which [parent] holds), its backup stops:
     * [beforeForget] ends its jobs, the bundle and the state go, and the folder
     * permission is given back once the state no longer names it. Copies already
     * made stay, and so does Google's access. The parent can then set up its own.
     * A [parent] that syncs with a Drive set keeps its Drive backup on
     * ([keepJoinedDrive]): the phone had no bundle to keep the decoy out.
     * Run at the parent's unlock (P35.16) and before it deletes the decoy (P15.1
     * review I3), on `vaultIo`, while the decoy's keys still open. Returns
     * whether it forgot.
     */
    fun forgetIfDecoyOwns(parent: UnlockedVaultV2): Boolean {
        if (parent.manifest.children.isEmpty()) return false
        val head = writes.exclusive { store.read()?.head } ?: return false
        val owned = parent.anyDecoyArea { area, indexKey, infoKey ->
            BackupSetV1.readOwnHead(ArraySource(head), area, indexKey, infoKey, parent.vaultId) != null
        }
        if (!owned) return false
        val live = parent.activeSync?.setId?.toHex()
        writes.exclusive {
            if (live == null) {
                forgetHoldingWrites()
            } else {
                owner = null
                isOpen = false
                stopJobs()
                // A state that cannot be changed goes as a whole: nothing of the parent's may go where the decoy chose.
                if (runCatching { keepJoinedDrive(live) }.getOrDefault(false)) store.forgetBundle() else {
                    store.forget()
                    runCatching { arriving?.forget() }
                }
            }
        }
        return true
    }

    /** [forget] for a caller already holding [writes], which is not promised to be reentrant. */
    private fun forgetHoldingWrites(keepsFiles: Boolean = false) {
        owner = null
        isOpen = false
        stopJobs()
        try {
            store.forget()
        } finally {
            // Behind the state: a job that still fetches is over at its next question, and one that asked before finds that it may keep nothing.
            runCatching { if (keepsFiles) arriving?.end() else arriving?.forget() }
        }
    }

    private fun stopJobs() {
        try {
            beforeForget()
        } catch (e: Throwable) {
            // Best effort by design: stopping the jobs never stops the local forget.
        }
    }

    /**
     * Writes [bundle] and caches it for [vault]. Under [writes]. If the write
     * fails, no owner is left cached: the disk may hold the old bundle or the
     * new one, and the next unlock reads whichever it is.
     */
    private fun commit(vault: UnlockedVaultV2, bundle: SealedBundle, index: ManifestV2, forDrive: Boolean) {
        owner = null
        store.write(bundle)
        runCatching { settleKept(bundle.setId, index) { bundle.pieces.map { it.name } } }
        owner = Owner(vault, bundle.setId, bundle.headGeneration, index.generation, forDrive, textForHead(index))
        if (vault.driveSealed == null) vault.goesOnFrom(lastOutbox)
        // Step 2: a set that starts after the unlock, as after a restore: the unlock found none, and did not look for the account ([takeBackNotes]).
        if (cloudItems && (account == null || bundle.headGeneration == 1L)) account = runCatching { accountNow() }.getOrNull()
        isOpen = true
    }

    /**
     * P35.14: the set [vault] syncs with, else [cached]'s. They differ only on a phone whose backup was split before
     * P35.14: the next head moves the bundle to the live set, and nothing more goes to the other one.
     */
    private fun liveSetId(vault: UnlockedVaultV2, cached: Owner): ByteArray = vault.activeSync?.setId?.toByteArray() ?: cached.setId

    /** The head of [manifest] at [generation] (§24.3) and its pieces in §24.5's order. */
    private fun seal(vault: UnlockedVaultV2, index: ManifestV2, setId: ByteArray, generation: Long, forDrive: Boolean): SealedBundle {
        // §26.10: a photo held only as its Drive copy is backed up as that copy, the file that is really here. [forDrive]:
        // every photo that has a copy goes as it, as the sync sends it, so the keyless run puts no original beside it.
        val manifest = if (forDrive) index.withCopies(index.driveCopies()) else vault.manifestForBackup(index)
        // §27.7: the words read from photos go with the items: the head names the text shards, which follow as pieces
        // after them. Read from the index alone (each shard's size is in it), so the lock can seal it with no file read.
        val text = textForHead(index)
        val head = BackupSetV1.writeHead(
            manifest, vault.area, vault.keys.indexKey, vault.keys.backupInfoKey, vault.vaultId,
            setId, generation, clock(), random, smart = text,
        )
        val shards = text?.shards.orEmpty().map { Piece(BackupSetV1.pieceName(it.id, ItemKind.BLOB), it.containerSize) }
        return SealedBundle(setId, generation, head, piecesOf(manifest) + shards, shards.size)
    }

    private fun piecesOf(manifest: ManifestV2): List<Piece> = manifest.items.flatMap {
        listOf(
            Piece(BackupSetV1.pieceName(it.id, ItemKind.BLOB), ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize)),
            Piece(BackupSetV1.pieceName(it.thumbId, ItemKind.THUMBNAIL), ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)),
        )
    }

    /** §27.7: the `smart` a head keeps: text reading's, with each text shard whose size the index records. */
    private fun textForHead(index: ManifestV2): SmartState? =
        index.smart.textForBackup()?.let { t -> t.copy(shards = t.shards.filter { it.containerSize > 0 }) }

    private fun forDriveOnly(startsShared: Boolean) = runCatching { onlyForDrive(startsShared) }.getOrDefault(false)

    private fun isMidFold(manifest: ManifestV2) = manifest.items.any { it.pendingFold != null }

    private companion object {
        const val SET_ID_BYTES = 16
    }
}

/** Where an unlocked area stands with the local backup set: see [BackupSets.status]. */
enum class SetStatus { NONE, OWNED, ELSEWHERE }

/** [BackupSets.startSet] was asked by an area that does not own the set (plan decision 1). */
class SetOwnedElsewhereException : Exception("backup is set up from another area")

/** A bundle's head, read in place: by [BackupSets] to read ownership and by [BackupSetCopier] to put it. */
internal class ArraySource(private val bytes: ByteArray) : RandomAccessSource {
    override val size: Long get() = bytes.size.toLong()

    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && length >= 0 && position + length <= bytes.size) { "read past the end of the head" }
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
    }
}
