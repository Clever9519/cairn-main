package com.cairnlabs.core.engine.v2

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
import com.cairnlabs.core.format.v2.SyncRevoke
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.DeviceView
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
            return JoinSource(set.vaultId, set.area, set.copyVmk(), ObjectId.of(set.setId), null, SyncShared(items, m.albums, m.areaSettings, SyncMeta()))
        }
    }
}

/** A join's answer: who else is on the set, and which items had no piece on Drive and were left out. */
class JoinedSet internal constructor(
    val devices: List<DeviceView>,
    val leftOutIds: List<ObjectId>,
    val revoked: List<ObjectId>,
    val received: Int,
)

/** What [joinIntoStage] left in its folder: the keys (the caller owns them), the header and the manifest. */
internal class JoinBuilt(val keys: AreaKeys, val files: VaultFiles, val joined: JoinedSet)

/**
 * §26.12 into [stage], deleted first. In this order, so a failure leaves no
 * vault and, before step 4, nothing new on the set:
 *
 * 1. A new device of the set, with a random `device_id`.
 * 2. Every device's records read onto [JoinSource.base] as one merge, and
 *    every piece the merged vault names copied byte for byte into [stage]'s
 *    containers. An item whose file or thumbnail the set does not hold is
 *    left out, as a restore leaves it out.
 * 3. [adjustItems] (a Replace moves timers already past, as a restore does).
 * 4. With [replace]: every other device not yet revoked is revoked with
 *    reason 1 (replaced by restore), each after the change it last merged.
 * 5. The header (this phone's secret and the same 12 words), index, anchor
 *    and the other fixed files, with the set's `vault_id`, area and VMK.
 * 6. This phone's `info` and `snap` (and `keys`, for an older app's set).
 *
 * Nothing is renamed into place: the caller does that.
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
): JoinBuilt {
    fs.deleteRecursively(stage.base)
    for (dir in stage.containerDirs()) fs.createDirectories(dir)
    val keys = AreaKeys(SecretBytes.adopt(source.vmk.copyToUnmanagedByteArray()), source.area)
    try {
        val vaultId = source.vaultId
        val pieces = VaultPieces(fs, stage)
        val sync = SetSync(store, SyncKeys(keys.syncKey, keys.backupInfoKey, vaultId, source.area), pieces, now, random)

        // 1 and 2.
        val fresh = sync.newDevice(source.setId)
        val merged = when (val r = sync.joinPull(fresh, source.base)) {
            is PullResult.Merged -> r
            // A new device_id is named by no revoke, so this is a set that is not what it says.
            is PullResult.Revoked -> error("a new device was revoked")
        }
        var state: SyncState = merged.state
        val meta = state.meta.items.associateBy { it.id }
        val absent = state.contentAbsent.toSet()
        val gone = HashSet<ObjectId>()
        for (item in merged.shared.items) {
            val copy = meta[item.id]?.driveCopy
            val file = if (item.id in absent && copy != null) SyncNames.blob(copy.id) else SyncNames.blob(item.id)
            if (item.pendingFold != null || !pieces.has(file) || !pieces.has(SyncNames.thumb(item.thumbId))) gone += item.id
        }
        val (kept, albums) = withoutItems(merged.shared.items, merged.shared.albums, gone)

        // 3.
        val items = adjustItems(kept)

        // 4.
        val revoked = mutableListOf<ObjectId>()
        if (replace) {
            for (d in merged.devices) {
                if (d.isThisPhone || d.revoked) continue
                state = sync.revoke(state, d.id, d.merged, SyncRevoke.REPLACED_BY_RESTORE)
                revoked += d.id
            }
        }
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
            )
        }

        // 6.
        sync.announce(files.manifest, state, device)
        files.manifest.recoveryEntropy?.close()
        val left = merged.shared.items.map { it.id }.filter { it in gone }
        return JoinBuilt(keys, files, JoinedSet(merged.devices, left, revoked, merged.received))
    } catch (e: Throwable) {
        keys.close()
        throw e
    }
}
