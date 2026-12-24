package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.FoldPendingException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.sealOutbox
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.driveCopies
import com.cairnlabs.core.engine.v2.manifestForBackup
import com.cairnlabs.core.engine.v2.withCopies
import com.cairnlabs.core.engine.v2.anyDecoyArea
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.backup.auto.closedTo
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerV2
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
 */
class BackupSets(
    private val store: BackupSetStore,
    private val clock: () -> Long,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    private val beforeForget: () -> Unit = {},
    private val keepJoinedDrive: (liveSetHex: String) -> Boolean = { false },
    private val onlyForDrive: (startsShared: Boolean) -> Boolean = { false },
) {

    /** What this area's own head said, for one unlocked vault instance. Holds no key. [forDrive] as in [seal]. */
    private class Owner(val vault: UnlockedVaultV2, val setId: ByteArray, val headGeneration: Long, val indexGeneration: Long, val forDrive: Boolean)

    @kotlin.concurrent.Volatile
    private var owner: Owner? = null

    /** P35.21: the outbox as [owner]'s unlock found it, or as it was sealed since, so that a lock need not read it. Ciphertext only. */
    @kotlin.concurrent.Volatile
    private var lastOutbox: Outbox? = null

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
        val found = writes.exclusive {
            owner = null
            isOpen = false
            // P15.2 fix round M2, P35.16: whatever set there is belongs to an area the erase took, or was started by
            // this one before decoys stopped backing up. With only `erase_pending` a killed session left it behind.
            if (vault.duressUnlockDue || vault.manifest.erasePending) {
                forgetHoldingWrites()
                true
            } else {
                takeHoldingWrites(vault)
            }
        }
        // Best effort: the backup page settles again, and nothing else asks before it.
        if (!found) runCatching { forgetIfDecoyOwns(vault) }
        countAreas(vault)
    }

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
            lastOutbox = store.readOutbox()
            owner = Owner(vault, own.setId, own.generation, own.indexGeneration, forDriveOnly(startsShared = false))
            isOpen = true
            // Read off `vaultIo`'s queue a lock could have come between: no locked vault stays reachable from here.
            if (vault.isLocked) {
                owner = null
                isOpen = false
            }
        }
        return true
    }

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
     * Any thread; reads the cache and the vault's current `manifest` reference, as [sealAtLock] does, and never waits.
     */
    fun bundleIsBehind(): Boolean {
        val cached = owner ?: return false
        return try {
            cached.vault.manifest.generation > cached.indexGeneration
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
     * and a restore from the second finds no other phone to stop.
     *
     * @throws SetOwnedElsewhereException if the phone's backup is not [vault]'s
     *   ([closedTo]): the bundle's head verifies and another area owns it (plan
     *   decision 1), or [vault] is a decoy (P35.16, P35.27). Checked first, before any
     *   randomness is drawn or anything is written, so a decoy can never
     *   replace the owner's bundle.
     * @throws FoldPendingException if an entry is still mid-fold (§24.3).
     */
    fun startSet(vault: UnlockedVaultV2): SealedBundle = vault.change {
        countAreas(vault)
        if (closedTo(vault, status(vault))) throw SetOwnedElsewhereException()
        val manifest = vault.manifest
        if (isMidFold(manifest)) throw FoldPendingException()
        // P19.5: no backup set until the words are saved (they are the only key to it).
        if (manifest.wordsNotSaved) throw com.cairnlabs.core.engine.v2.WordsNotSavedException()
        val live = vault.activeSync?.setId?.toByteArray()
        val forDrive = live != null && forDriveOnly(startsShared = true)
        val bundle = seal(vault, manifest, live ?: random(SET_ID_BYTES), 1, forDrive)
        writes.exclusive { commit(vault, bundle, manifest.generation, forDrive) }
        bundle
    }

    /**
     * Seals the next head now, on `vaultIo`, under the vault's change lock.
     * Null when this area is not the owner, nothing changed since the last
     * head, or an entry is mid-fold.
     */
    fun sealNow(vault: UnlockedVaultV2): SealedBundle? = vault.change {
        val cached = owner
        val manifest = vault.manifest
        val setId = cached?.let { liveSetId(vault, it) }
        if (cached == null || setId == null || cached.vault !== vault || isMidFold(manifest) ||
            (manifest.generation <= cached.indexGeneration && setId.contentEquals(cached.setId))
        ) {
            null
        } else {
            val bundle = seal(vault, manifest, setId, cached.headGeneration + 1, cached.forDrive)
            writes.exclusive {
                if (owner === cached) {
                    commit(vault, bundle, manifest.generation, cached.forDrive)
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
            if (cached == null || cached.vault !== vault || manifest.generation <= cached.indexGeneration || isMidFold(manifest)) {
                null
            } else {
                val bundle = seal(vault, manifest, liveSetId(vault, cached), cached.headGeneration + 1, cached.forDrive)
                val task: () -> Unit = {
                    writes.exclusive {
                        if (owner === cached) {
                            owner = null
                            store.write(bundle)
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
                val next = vault.sealOutbox(last, random)
                // One sealed while the vault was open may be there instead, for the same changes or fewer.
                if (next == null) null else ({ (next !== last && store.keepOutbox(next)) || store.readOutbox()?.sent == false })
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
                val next = vault.sealOutbox(last, random)
                if (next == null) null else ({ writes.exclusive { keepWhileOpen(vault, last, next) } })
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

    /** P35.21, after a sync of [vault] was committed, on the Drive sync thread: [BackupSetStore.settleOutbox]. */
    fun synced(vault: UnlockedVaultV2, oldApp: Boolean) {
        val nextN = vault.manifest.sync?.nextN ?: return
        writes.exclusive { store.settleOutbox(nextN, oldApp) }
    }

    /** P35.26, on `vaultIo`: Drive backup was turned off while the folder goes on with the set. */
    fun forgetOutbox(): Unit = writes.exclusive {
        lastOutbox = null
        store.forgetOutbox()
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
                if (runCatching { keepJoinedDrive(live) }.getOrDefault(false)) store.forgetBundle() else store.forget()
            }
        }
        return true
    }

    /** [forget] for a caller already holding [writes], which is not promised to be reentrant. */
    private fun forgetHoldingWrites() {
        owner = null
        isOpen = false
        stopJobs()
        store.forget()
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
    private fun commit(vault: UnlockedVaultV2, bundle: SealedBundle, indexGeneration: Long, forDrive: Boolean) {
        owner = null
        store.write(bundle)
        owner = Owner(vault, bundle.setId, bundle.headGeneration, indexGeneration, forDrive)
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
        val head = BackupSetV1.writeHead(
            manifest, vault.area, vault.keys.indexKey, vault.keys.backupInfoKey, vault.vaultId,
            setId, generation, clock(), random,
        )
        val pieces = manifest.items.flatMap {
            listOf(
                Piece(BackupSetV1.pieceName(it.id, ItemKind.BLOB), ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize)),
                Piece(BackupSetV1.pieceName(it.thumbId, ItemKind.THUMBNAIL), ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)),
            )
        }
        return SealedBundle(setId, generation, head, pieces)
    }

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
