package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.v2.AnchorV2
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SlotPayload
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.VaultFileSystem

/**
 * [items] and [albums] without the items in [gone]: every `linkedIds` loses
 * them, and an album whose cover is one of them gets no cover. Items and
 * albums that name none of them are kept as they are (the same instances).
 */
internal fun withoutItems(items: List<ItemV2>, albums: List<Album>, gone: Set<ObjectId>): Pair<List<ItemV2>, List<Album>> {
    if (gone.isEmpty()) return items to albums
    val keptItems = items.filter { it.id !in gone }.map { item ->
        if (item.linkedIds.any { it in gone }) item.copy(linkedIds = item.linkedIds.filter { it !in gone }) else item
    }
    val keptAlbums = albums.map { if (it.coverItemId != null && it.coverItemId in gone) it.copy(coverItemId = null) else it }
    return keptItems to keptAlbums
}

/** What [writeVaultFiles] wrote: the header, the manifest it sealed and the first commit. */
internal class VaultFiles(val header: HeaderV2, val manifest: ManifestV2, val commit: Commit)

/**
 * The fixed files of a single-area v2 vault in [stage], whose containers are
 * already there: the header with this phone's unlock and recovery slots (the
 * other slots random), the index sealing [manifestFor]'s manifest, the
 * anchor, the lockout file and `inbox.pub`, each with the fixed mtime, then
 * every container folder and [stage] fsynced. [buildNewVault] uses it with a
 * new `vault_id` and VMK; a join (§26.12) with the set's. Draws in the order
 * [buildNewVault] always has: the slot table, the two slots, whatever
 * [manifestFor] draws, the index record, the anchor. [keys] and the
 * manifest stay the caller's.
 */
internal fun writeVaultFiles(
    fs: VaultFileSystem,
    random: (Int) -> ByteArray,
    stage: PathsV2,
    keys: AreaKeys,
    vaultId: ByteArray,
    unlockSalt: ByteArray,
    recoverySalt: ByteArray,
    phrase: RecoveryPhrase,
    secret: ByteArray,
    hardwareSecret: HardwareSecret,
    unlockParameters: Argon2idParameters,
    recoveryParameters: Argon2idParameters,
    attempts: ByteArray,
    manifestFor: (HeaderV2) -> ManifestV2,
): VaultFiles {
    val area = keys.area
    val table = ByteArray(HeaderV2.TABLE_BYTES)
    for (s in 0 until V2.SLOT_COUNT) SlotsV2.random(random).copyInto(table, s * V2.SLOT_BYTES)
    val unlockKey = UnlockPath.deriveUnlockKey(secret, vaultId, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit, hardwareSecret)
    try {
        val i = SlotTable.index(area, SlotRole.UNLOCK)
        SlotsV2.sealA(unlockKey, SlotPayload(keys.copyVmk(), area, false), V2.slotAd(vaultId, i, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit), random)
            .copyInto(table, i * V2.SLOT_BYTES)
    } finally {
        unlockKey.close()
    }
    val recoveryKey = phrase.deriveRecoveryKey(recoverySalt, recoveryParameters)
    try {
        val i = SlotTable.index(area, SlotRole.RECOVERY)
        SlotsV2.sealA(recoveryKey, SlotPayload(keys.copyVmk(), area, false), V2.slotAd(vaultId, i, recoverySalt, recoveryParameters.opsLimit, recoveryParameters.memLimit), random)
            .copyInto(table, i * V2.SLOT_BYTES)
    } finally {
        recoveryKey.close()
    }
    val header = HeaderV2(vaultId, unlockSalt, recoverySalt, unlockParameters, recoveryParameters, table)
    val manifest = manifestFor(header)
    val record = IndexFileV2.sealRecord(manifest, area, keys.indexKey, vaultId, random)
    val commit = Commit(manifest.generation, record.hash(), AnchorV2.headerHash(header, area))
    val anchor = AnchorV2.sealRecord(VaultStateRecord(commit, null), area, keys.stateKey, vaultId, random)

    fs.writeDurably(stage.header, header.encode())
    fs.writeDurably(stage.index, IndexFileV2.write(null, area, record, random = random))
    fs.writeDurably(stage.state, AnchorV2.write(null, mapOf(area to anchor), random))
    fs.writeDurably(stage.attempts, attempts)
    fs.writeDurably(stage.inboxPub, keys.inbox.publicKey)
    for (p in listOf(stage.header, stage.index, stage.state, stage.attempts, stage.inboxPub) + stage.containerDirs() + stage.base) {
        fs.setModifiedTime(p, PathsV2.FIXED_MTIME)
    }
    for (dir in stage.containerDirs()) fs.syncDirectory(dir)
    fs.syncDirectory(stage.base)
    return VaultFiles(header, manifest, commit)
}
