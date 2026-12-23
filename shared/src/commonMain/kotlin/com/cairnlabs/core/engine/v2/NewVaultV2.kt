package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.InsufficientSpaceException
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.VaultFileSystem

/**
 * What goes into a new single-area v2 vault built from another source: a v2
 * backup (§15.4), a v1 backup, or a v1 vault being upgraded (§19, P14.7).
 * [items] keep their ids and thumbnail ids (albums and links name them).
 * [writeItem] and [writeThumbnail] stream item `i`'s plaintext into the sink;
 * a thumbnail writer that writes nothing makes a placeholder. Each wipes
 * whatever plaintext it buffers. Either may throw [SkipItemException], even
 * part-way through, to leave item `i` out of the new vault.
 */
internal class NewVaultContents(
    val generation: Long,
    val items: List<ItemV2>,
    val albums: List<Album>,
    val areaSettings: AreaSettings?,
    val lastBackupAt: Long,
    val writeItem: (index: Int, sink: ByteSink) -> Unit,
    val writeThumbnail: (index: Int, sink: ByteSink) -> Unit,
) {
    /** Bytes the new vault needs, its containers and the fixed files. */
    fun spaceNeeded(): Long = items.sumOf {
        ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) + ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)
    } + HeaderV2.SIZE + 3L * V2.MIN_INDEX_RECORD_BYTES
}

/**
 * Thrown by [NewVaultContents.writeItem] or [NewVaultContents.writeThumbnail]
 * when that item's piece is missing or damaged: [buildNewVault] leaves the
 * item out and carries on, instead of failing the whole vault.
 */
internal class SkipItemException : Exception("the item's piece is missing or damaged")

/**
 * A vault [buildNewVault] left in its folder, not yet renamed or opened. The
 * caller owns [keys]. [leftOut] is how many items were skipped because their
 * piece was missing or damaged ([SkipItemException]).
 */
internal class BuiltVault(val keys: AreaKeys, val header: HeaderV2, val manifest: ManifestV2, val commit: Commit, val leftOut: Int)

/**
 * Builds a whole v2 vault in [stageBase] (deleted first): a fresh `vault_id`,
 * the area at random and the other two unused, every chunk encrypted under
 * the new keys with padding, the unlock and recovery slots, a new backup
 * slot, the index, the anchor, the lockout file and `inbox.pub`, every file
 * and folder fsynced. **It is not renamed into place**: the caller does that
 * when it is safe to (a restore at once, an upgrade after checking it).
 *
 * @param attempts the `vault.attempts` bytes to start with (version 3).
 * @throws InsufficientSpaceException before writing anything, if it would not fit.
 * @throws IllegalArgumentException if an item's content is not [ItemV2.plaintextSize] bytes long.
 */
internal fun buildNewVault(
    fs: VaultFileSystem,
    random: (Int) -> ByteArray,
    area: Int,
    stageBase: String,
    contents: NewVaultContents,
    phrase: RecoveryPhrase,
    secret: ByteArray,
    hardwareSecret: HardwareSecret,
    unlockParameters: Argon2idParameters,
    recoveryParameters: Argon2idParameters,
    attempts: ByteArray,
    onProgress: (done: Int, total: Int) -> Unit,
): BuiltVault {
    val needed = contents.spaceNeeded()
    val available = fs.usableSpace()
    if (needed > available) throw InsufficientSpaceException(needed, available)

    val stage = PathsV2(stageBase)
    fs.deleteRecursively(stage.base)
    for (dir in stage.containerDirs()) fs.createDirectories(dir)
    val vaultId = random(16)
    val unlockSalt = random(16)
    val recoverySalt = random(16)
    val keys = AreaKeys(SecretBytes.adopt(random(32)), area)
    try {
        val ctx = ContainerContext.Vault(vaultId, area)
        val gone = mutableSetOf<ObjectId>()
        for ((i, item) in contents.items.withIndex()) {
            try {
                for (kind in listOf(ItemKind.BLOB, ItemKind.THUMBNAIL)) {
                    val id = if (kind == ItemKind.BLOB) item.id else item.thumbId
                    val tmp = if (kind == ItemKind.BLOB) stage.tmpBlob(id) else stage.tmpThumb(id)
                    val written = fs.openWrite(tmp).use { sink ->
                        val w = ContainerV2Writer(sink, kind, ctx, id.toByteArray(), KeyRegionSealer.Wrapped(keys.wrappingKeyFor(kind)), random)
                        val n = try {
                            val into = ByteSink { bytes, off, len -> w.write(bytes, off, len) }
                            if (kind == ItemKind.BLOB) contents.writeItem(i, into) else contents.writeThumbnail(i, into)
                            w.finish()
                        } finally {
                            w.close()
                        }
                        sink.sync()
                        n
                    }
                    if (kind == ItemKind.BLOB) require(written == item.plaintextSize) { "an item's content is not the length its entry says" }
                    fs.rename(tmp, if (kind == ItemKind.BLOB) stage.blob(id) else stage.thumb(id))
                }
            } catch (e: SkipItemException) {
                // Its piece is bad: leave the item out. Whatever was written for it goes,
                // a part-written tmp file and, if the thumbnail threw, the item's container.
                for (p in listOf(stage.tmpBlob(item.id), stage.blob(item.id), stage.tmpThumb(item.thumbId), stage.thumb(item.thumbId))) {
                    fs.delete(p)
                }
                gone += item.id
            }
            onProgress(i + 1, contents.items.size)
        }
        val (items, albums) = withoutItems(contents.items, contents.albums, gone)

        val written = writeVaultFiles(
            fs, random, stage, keys, vaultId, unlockSalt, recoverySalt, phrase, secret, hardwareSecret,
            unlockParameters, recoveryParameters, attempts,
        ) {
            val backupSlot = keys.useVmk { BackupV2.makeBackupSlot(phrase, it, area, recoveryParameters.opsLimit, recoveryParameters.memLimit, random) }
            ManifestV2(
                generation = contents.generation,
                items = items,
                albums = albums,
                areaSettings = contents.areaSettings,
                lastBackupAt = contents.lastBackupAt,
                freeAreas = (0 until V2.AREA_COUNT).filter { it != area },
                backupSlot = backupSlot,
                // P19.1: the phrase was typed (a restore, an upgrade), so it is kept and counts as saved.
                recoveryEntropy = phrase.entropyForIndex(),
            )
        }
        val header = written.header
        val manifest = written.manifest
        val commit = written.commit
        // P19.1: the words are sealed in the index now; every caller reopens the vault from disk, so this copy goes.
        manifest.recoveryEntropy?.close()
        return BuiltVault(keys, header, manifest, commit, leftOut = gone.size)
    } catch (e: Throwable) {
        keys.close()
        throw e
    }
}
