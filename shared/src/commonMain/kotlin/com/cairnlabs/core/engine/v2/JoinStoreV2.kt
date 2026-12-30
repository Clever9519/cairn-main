package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.backup.BackupContents
import com.cairnlabs.core.backup.WhatKind
import com.cairnlabs.core.backup.dateForChoice
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.sync.FilesOfOthers
import com.cairnlabs.core.sync.LocalPieces
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/**
 * §26.12 (P34.5): this phone joins the set [source] opened, with [newSecret]
 * as its unlock secret, and opens the joined vault. [replace] is the
 * "Replace" choice (a restore: every other device of the set stops); false is
 * "Keep both". Replaces §15.4's new-vault restore for Drive sets: the joined
 * vault keeps the set's `vault_id`, area and VMK, so nothing is encrypted or
 * uploaded again. A `.vault` file and a folder set still restore with
 * [restoreFromBackup] and [restoreFromSet].
 *
 * With [replace] the other phones are removed last, once the vault is in place and [inPlace] has run ([finishRemovals]): until then a stop costs them nothing.
 * If Drive cannot be told, [JoinedSet.notRemoved] says so, and the next sync does it.
 *
 * Refused when a vault exists, as a restore is. A decoy never joins: only an
 * area opened by its own secret attaches a set ([mayUseDriveSync]), and a
 * joined vault is that area on this phone.
 *
 * @throws com.cairnlabs.core.engine.VaultAlreadyExistsException if a vault exists.
 */
fun VaultStoreV2.joinFromSet(
    store: SyncStore,
    source: JoinSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    device: SyncDevice,
    replace: Boolean,
    now: () -> Long,
    /** Step 2: the vault opens before any file or preview is here; null: they all come first, as ever. */
    asList: JoinAsList? = null,
    /** What has to be on the phone beside the new vault, before the network is used again: a stop after it finds a vault that knows of its backup. */
    inPlace: (UnlockedVaultV2) -> Unit = {},
): Pair<UnlockedVaultV2, JoinedSet> {
    val fs = fsForRepair
    if (fs.exists(paths.base)) throw com.cairnlabs.core.engine.VaultAlreadyExistsException()
    val postponeAt = now()
    val built = joinIntoStage(
        fs, randomForRepair, PathsV2(PathsV2.STAGING), store, source, phrase, newSecret, hardwareSecret, parameters,
        com.cairnlabs.core.format.v2.AttemptsV2.encode(0), device, replace, now,
        // A Replace is a restore: a timer already past moves a day ahead (P12.3c case 1.6). Keep both leaves timers to the set.
        adjustItems = if (!replace) ({ it }) else ({ items ->
            items.map { if (it.isTimerDue(postponeAt + RESTORE_RUN_MARGIN_MS)) it.copy(deleteAfter = postponeAt + RESTORE_TIMER_GRACE_MS) else it }
        }),
        asList = asList,
    )
    try {
        asList?.beforeOpen?.invoke(built.files.manifest)
        fs.rename(PathsV2.STAGING, paths.base)
        fs.syncDirectory("")
        val vault = openArea(built.keys, built.files.header, built.files.header.encode(), duress = false)
        inPlace(vault)
        try {
            vault.finishRemovals(store, now)
        } catch (e: Exception) {
            built.joined.notRemoved = true
        }
        // §27.7: the words another phone read, so the photos are not read again. After the removals, which matter more.
        vault.takeWordsFrom(store)
        // A full phone: a save above failed half-way, and such a vault locks itself. It is whole on the disk, so it is opened again.
        if (vault.isLocked) return unlock(newSecret, hardwareSecret) to built.joined
        return vault to built.joined
    } catch (e: Throwable) {
        built.keys.close()
        throw e
    }
}

/**
 * docs/DESIGN_CLOUD_2.md, part C: what the set that [source] opened holds, for the owner to choose from before there is a vault: every device's records as a join
 * reads them, and no file. Writes nothing. [account]: where the set is. No key is kept, and of the items only their kind, date and size.
 *
 * @throws SetIsBeingDeletedException if there is nothing to choose: another phone is about to delete the set, so all of it has to come first.
 */
fun whatTheSetHolds(store: SyncStore, source: JoinSource, account: String, now: () -> Long): BackupContents {
    val listing = store.list()
    val once = object : SyncStore by store {
        override fun list(): Map<String, Long> = listing
    }
    val keys = AreaKeys(SecretBytes.adopt(source.vmk.copyToUnmanagedByteArray()), source.area)
    try {
        val sync = SetSync(
            once, SyncKeys(keys.syncKey, keys.backupInfoKey, source.vaultId, source.area), NoPieces, now,
            place = account, ownHead = source.headGeneration, filesOfOthers = FilesOfOthers.LIST_ONLY,
        )
        val merged = sync.joinPull(sync.newDevice(source.setId), source.base) as? PullResult.Merged ?: error("a new device was revoked")
        if (merged.isBeingDeleted) throw SetIsBeingDeletedException()
        val held = merged.backupOnly.flatMap { it.items }.associateBy { it.id }
        return BackupContents(
            merged.shared.items.mapNotNull { item ->
                val form = held[item.id]?.takeIf { item.pendingFold == null && item.deletedAt == 0L } ?: return@mapNotNull null
                BackupContents.Item(
                    WhatKind.of(item), dateForChoice(item), file = ContainerV2.containerSize(ItemKind.BLOB, form.copy?.plaintextSize ?: item.plaintextSize),
                    preview = listing[SyncNames.thumb(item.thumbId)] ?: 0L,
                )
            },
        )
    } finally {
        keys.close()
    }
}

/** For a read that keeps no file. */
private object NoPieces : LocalPieces {
    override fun has(name: String): Boolean = false
    override fun open(name: String): FileSource? = null
    override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) = error("no file is asked for")
}

/**
 * P35.16: this area's own index, or how it was opened, proves it is a decoy, so it never backs up by itself. Only a
 * duress slot leads to any of the three (§13), and only a decoy's row ever gets one, so a main vault never has them.
 *
 * A decoy opened by its own secret is known by [holdsADecoysAreas] instead, which is asked only where this area has no
 * backup of its own ([com.cairnlabs.core.backup.auto.closedTo]).
 */
val UnlockedVaultV2.isDecoyForBackup: Boolean get() = openedByDuress || manifest.erasePending || manifest.duressSpent

/** [UnlockedVaultV2.areasHeld] where the indexes cannot tell. */
internal const val AREAS_UNSURE = -1

/**
 * P35.27: works out [UnlockedVaultV2.areasHeld], once for an unlock and again when [changed] (a decoy set up, deleted or taken
 * back, or the areas claimed). On `vaultIo`, under the change lock: it may open the decoy's index. What cannot be told
 * leaves an earlier answer as it was.
 */
internal fun UnlockedVaultV2.settleAreasHeld(changed: Boolean = false): Unit = change {
    if (changed || areasHeld == null) areasHeld = Decoys(this, fsForDecoys).areasHeld() ?: areasHeld ?: AREAS_UNSURE
}

/**
 * P35.27: this area is a decoy by the areas it accounts for. There are three. A main vault accounts for both others in every
 * whole state: free, its decoy's, or its decoy's decoy's. A decoy accounts for one, the area above it never being named in
 * its index. False until [settleAreasHeld] ran, where it could not tell, and for an area that syncs, which no decoy does.
 *
 * Two kinds it does not catch, as before P35.27: a decoy's decoy and an area repaired without its index, which account for
 * none. And it takes a main vault for a decoy if an area was lost to it for good: a delete cut short by an older build, or
 * a decoy deleted after its index was lost. So it never outweighs a backup the area already has.
 */
internal val UnlockedVaultV2.holdsADecoysAreas: Boolean get() = areasHeld == 1 && activeSync == null

/** Plan decision (P34): a decoy never attaches to a Drive set or syncs with one ([isDecoyForBackup]). */
val UnlockedVaultV2.mayUseDriveSync: Boolean get() = !isDecoyForBackup

/**
 * [backupSetPhraseIsWrong] for a set on Google Drive: by its `keys`, which every set has that a phone of this app was in and
 * since version 3 nothing else (§26.2), and only without them by its heads. True only when [phrase] is certainly wrong.
 */
fun drivePhraseIsWrong(store: SyncStore, set: com.cairnlabs.core.backup.set.BackupSetSource, setId: com.cairnlabs.core.format.ObjectId, phrase: RecoveryPhrase): Boolean {
    val fromKeys = try {
        JoinSource.fromKeys(store, setId, phrase)
    } catch (_: com.cairnlabs.core.format.WrongRecoveryPhraseException) {
        return true
    }
    if (fromKeys == null) return backupSetPhraseIsWrong(set, phrase)
    fromKeys.close()
    return false
}

/**
 * P34.5: what a Drive restore joins. The set's `keys` when it has one (a v2
 * set); otherwise its newest head that opens (an older app's set, which the
 * join turns into a v2 set). Wrong words leave as
 * [com.cairnlabs.core.engine.WrongCredentialException], as a restore's do.
 */
fun joinSourceFor(store: SyncStore, set: com.cairnlabs.core.backup.set.BackupSetSource, setId: com.cairnlabs.core.format.ObjectId, phrase: RecoveryPhrase): JoinSource {
    val fromKeys = try {
        JoinSource.fromKeys(store, setId, phrase)
    } catch (_: com.cairnlabs.core.format.WrongRecoveryPhraseException) {
        throw com.cairnlabs.core.engine.WrongCredentialException(com.cairnlabs.core.engine.WrongCredentialException.Credential.RECOVERY_PHRASE)
    }
    if (fromKeys != null) return fromKeys
    val opened = openFirstHead(set, phrase)
    try {
        return JoinSource.fromHead(opened)
    } finally {
        opened.close()
    }
}
