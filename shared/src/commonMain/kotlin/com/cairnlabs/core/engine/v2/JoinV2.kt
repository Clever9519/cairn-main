package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSlotRecord
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.SetKeysV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.sync.FilesOfOthers
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncShared
import com.cairnlabs.core.sync.SyncStore

/**
 * What the 12 words opened for a join (§26.12): the set's `vault_id`, area
 * and VMK, which the joined vault keeps, and what it starts from. Holds the
 * VMK; [close] wipes it.
 *
 * - [fromKeys]: a v2 set. [base] is empty; every device's records fill it.
 * - [fromHead]: a set only an older app wrote (no `keys`). [base] is the
 *   head's vault, and the join turns the set into a v2 set without a second
 *   upload.
 */
class JoinSource internal constructor(
    vaultId: ByteArray,
    val area: Int,
    internal val vmk: SecretBytes,
    val setId: ObjectId,
    internal val backupSlot: BackupSlotRecord?,
    internal val base: SyncShared,
    /** The generation of the head [base] was read from; 0 for none. */
    internal val headGeneration: Long = 0,
) : AutoCloseable {
    private val vaultIdBytes = vaultId.copyOf()
    val vaultId: ByteArray get() = vaultIdBytes.copyOf()
    val isV2Set: Boolean get() = backupSlot != null

    override fun close() {
        vmk.close()
    }

    companion object {
        private val EMPTY = SyncShared(emptyList(), emptyList(), null, SyncMeta())

        /**
         * Opens the set's `keys` with [phrase], or null when the set has none
         * (an older app's set: open its head and use [fromHead]). Throws as
         * [SetKeysV2.open] does.
         */
        fun fromKeys(store: SyncStore, setId: ObjectId, phrase: RecoveryPhrase): JoinSource? {
            if (SyncNames.KEYS !in store.list()) return null
            val opened = SetKeysV2.open(store.read(SyncNames.KEYS), phrase, setId.toByteArray())
            return JoinSource(opened.record.vaultId, opened.area, opened.vmk, setId, opened.backupSlot, EMPTY)
        }

        /** The head [set] opened with the words. [set] stays the caller's; its VMK is copied. */
        fun fromHead(set: OpenedBackupSet): JoinSource {
            val m = set.manifest
            val items = m.items.map { if (it.pendingFold != null) it.copy(pendingFold = null) else it }
            return JoinSource(set.vaultId, set.area, set.copyVmk(), ObjectId.of(set.setId), null, SyncShared(items, m.albums, m.areaSettings, SyncMeta()), set.generation)
        }
    }
}

/** A join's answer: who else is on the set, and which items had no piece on Drive and were left out. */
class JoinedSet internal constructor(
    val devices: List<DeviceView>,
    val leftOutIds: List<ObjectId>,
    /** The phones that "use only this phone" removes. They are off the set, unless [notRemoved]. */
    val revoked: List<ObjectId>,
    val received: Int,
    /**
     * False when something that another phone has on the set could not be read: a damaged or missing record, or a time more than a day ahead (§26.6).
     * Then no phone was cut off, whatever the owner chose, since what was not read would be ignored for good. The owner has to be told.
     */
    val allRead: Boolean = true,
) {
    /** The vault is in place, and Drive could not be told of [revoked]. The next sync tells it ([finishRemovals]). */
    var notRemoved: Boolean = false
        internal set
}

/**
 * docs/DESIGN_CLOUD_2.md, part C: how a new phone joins a set on [account] without a file: everything goes on the list, and what the owner chose comes after.
 * [beforeOpen] is called with the new index once it is whole, right before there is a vault: what is to be fetched has to be written down by
 * then, or a stop in that moment would leave a vault that fetches nothing. If it throws there is no vault.
 */
class JoinAsList(val account: String, val beforeOpen: (ManifestV2) -> Unit)

/**
 * §26.14: a phone may not join a set [JoinAsList], with its files only there, while another phone is about to delete it. There is no vault then. A join that
 * brings every file first may still go on: it needs the set no more once it is done, and the phone that wanted the set gone may never do so.
 */
class SetIsBeingDeletedException : Exception("another phone is deleting this set")

/** Whether a phone says on the set that it is about to delete it, one that was removed since too: its job asks nobody (§26.14). */
internal val PullResult.Merged.isBeingDeleted: Boolean get() = devices.any { !it.isThisPhone && (it.info?.deletingAt ?: 0L) != 0L }

/** What [joinIntoStage] left in its folder: the keys (the caller owns them), the header and the manifest. */
internal class JoinBuilt(val keys: AreaKeys, val files: VaultFiles, val joined: JoinedSet)

/**
 * §26.12 into [stage], deleted first. In this order, so a failure leaves no
 * vault, no other phone cut off and, before step 6, nothing new on the set:
 *
 * 1. A new device of the set, with a random `device_id`.
 * 2. Every device's records read onto [JoinSource.base] as one merge, and
 *    every piece the merged vault names copied byte for byte into [stage]'s
 *    containers. An item whose file or thumbnail the set does not hold is
 *    left out, as a restore leaves it out.
 * 3. [adjustItems] (a Replace moves timers already past, as a restore does).
 * 4. With [replace]: every other device not yet revoked gets its mark in this
 *    phone's index, each after the change it last merged. None does, if anything
 *    of another device could not be read ([JoinedSet.allRead]). The set hears of
 *    it only once the vault is in place ([finishRemovals]): stopped before, the
 *    other phones back up as ever.
 * 5. The header (this phone's secret and the same 12 words), index, anchor
 *    and the other fixed files, with the set's `vault_id`, area and VMK.
 * 6. This phone's `info` and `snap` (and `keys`, for an older app's set, whose head goes then, §26.2).
 *    With phones to remove, the `snap` has the number that [finishRemovals] uses.
 *
 * Nothing is renamed into place: the caller does that.
 *
 * docs/DESIGN_CLOUD_2.md, part C, with [asList]: **no piece is downloaded.** In step 2 every item whose file the set has goes on the list (§8.4)
 * instead, so the note that this phone relies on the set is up with step 6, before there is a vault. An item without its preview on the set is kept;
 * one whose file is not there, whole, is left out as ever. Whether another phone is about to delete the set is asked in step 2, and once more behind the
 * note ([SetIsBeingDeletedException]).
 */
internal fun joinIntoStage(
    fs: VaultFileSystem,
    random: (Int) -> ByteArray,
    stage: PathsV2,
    store: SyncStore,
    source: JoinSource,
    phrase: RecoveryPhrase,
    secret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    attempts: ByteArray,
    device: SyncDevice,
    replace: Boolean,
    now: () -> Long,
    adjustItems: (List<ItemV2>) -> List<ItemV2> = { it },
    asList: JoinAsList? = null,
): JoinBuilt {
    fs.deleteRecursively(stage.base)
    for (dir in stage.newDirs()) fs.createDirectories(dir)
    val keys = AreaKeys(SecretBytes.adopt(source.vmk.copyToUnmanagedByteArray()), source.area)
    try {
        val vaultId = source.vaultId
        val pieces = VaultPieces(fs, stage)
        val sync = SetSync(
            store, SyncKeys(keys.syncKey, keys.backupInfoKey, vaultId, source.area), pieces, now, random,
            place = asList?.account, ownHead = source.headGeneration, filesOfOthers = if (asList == null) FilesOfOthers.FETCH else FilesOfOthers.LIST_ONLY,
        )

        // 1 and 2.
        val fresh = sync.newDevice(source.setId)
        val merged = when (val r = sync.joinPull(fresh, source.base)) {
            is PullResult.Merged -> r
            // A new device_id is named by no revoke, so this is a set that is not what it says.
            is PullResult.Revoked -> error("a new device was revoked")
        }
        if (asList != null && merged.isBeingDeleted) throw SetIsBeingDeletedException()
        var state: SyncState = merged.state
        val meta = state.meta.items.associateBy { it.id }
        val absent = state.contentAbsent.toSet()
        val gone = HashSet<ObjectId>()
        if (asList != null) {
            val listed = merged.backupOnly.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
            for (item in merged.shared.items) if (item.pendingFold != null || item.id !in listed) gone += item.id
        } else for (item in merged.shared.items) {
            val copy = meta[item.id]?.driveCopy
            val file = if (item.id in absent && copy != null) SyncNames.blob(copy.id) else SyncNames.blob(item.id)
            if (item.pendingFold != null || !pieces.has(file) || !pieces.has(SyncNames.thumb(item.thumbId))) gone += item.id
        }
        val (kept, albums) = withoutItems(merged.shared.items, merged.shared.albums, gone)

        // 3.
        val items = adjustItems(kept)

        // 4.
        // What was not read stands behind the last change that was. A revoke there would have every later restore ignore it, for good.
        val allRead = merged.heardAll && merged.dropped == 0
        val toRemove = if (replace && allRead) merged.devices.filter { !it.isThisPhone && !it.revoked } else emptyList()
        val revoked = toRemove.map { it.id }
        val marks = state.revoked.filter { it.deviceId !in revoked } + toRemove.map { SyncMark(it.id, it.merged) }
        state = state.copy(revoked = marks.sortedWith { a, b -> Hlc.compareIds(a.deviceId, b.deviceId) })
        // [SyncState.removalsOwed]: with none to remove, a removal that this phone has read of must not look like one it still owes.
        if (toRemove.isEmpty() && state.removalsOwed.isNotEmpty()) state = state.copy(nextN = state.nextN + 1)
        val live = items.mapTo(HashSet()) { it.id }
        state = state.copy(contentAbsent = state.contentAbsent.filter { it in live })

        // 5.
        val area = source.area
        val unlockSalt = random(VaultCrypto.SALT_BYTES)
        val recoverySalt = random(VaultCrypto.SALT_BYTES)
        val files = writeVaultFiles(
            fs, random, stage, keys, vaultId, unlockSalt, recoverySalt, phrase, secret, hardwareSecret,
            parameters, parameters, attempts,
        ) {
            val slot = source.backupSlot
                ?: keys.useVmk { BackupV2.makeBackupSlot(phrase, it, area, parameters.opsLimit, parameters.memLimit, random) }
            ManifestV2(
                generation = 1,
                items = items,
                albums = albums,
                areaSettings = merged.shared.settings,
                lastBackupAt = now(),
                freeAreas = (0 until V2.AREA_COUNT).filter { it != area },
                backupSlot = slot,
                recoveryEntropy = phrase.entropyForIndex(),
                sync = state,
                backupOnly = merged.backupOnly.map { h -> h.copy(items = h.items.filter { it.id in live }) }.filter { it.items.isNotEmpty() },
            )
        }

        // 6.
        sync.announce(files.manifest, if (toRemove.isEmpty()) state else state.copy(nextN = state.nextN + 1), device)
        files.manifest.recoveryEntropy?.close()
        if (asList != null) {
            var stays = false
            try {
                stays = sync.staysFor(files.manifest)
            } finally {
                // Not where this phone's records are the only ones under new `keys`: the next join replaces it.
                if (!stays && source.isV2Set) runCatching { sync.takeBack(state.deviceId) }
            }
            if (!stays) throw SetIsBeingDeletedException()
        }
        // §26.2. The set is whole without this: should Drive fail here, the next sync of any phone does it.
        try {
            sync.removeHead(state.deviceId)
        } catch (_: DestinationException) {
        }
        val left = merged.shared.items.map { it.id }.filter { it in gone }
        return JoinBuilt(keys, files, JoinedSet(merged.devices, left, revoked, merged.received, allRead))
    } catch (e: Throwable) {
        keys.close()
        throw e
    }
}
