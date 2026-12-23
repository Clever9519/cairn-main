package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemContainerFormat
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.ItemContainerWriter
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultKeys
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.ManifestContainer
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.OpenedBackup
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.format.VaultStateCodec
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem

/** A finished restore: the new vault, unlocked, and anything a partial restore left out. */
class RestoreResult internal constructor(
    val vault: UnlockedVault,
    /** Items left out because their blob was missing or would not open. Empty unless partial. */
    val skippedItems: List<ObjectId>,
    /** Items restored without their thumbnail, which was missing or would not open. Empty unless partial. */
    val itemsWithoutThumbnail: List<ObjectId>,
)

/**
 * The backup is not whole, so a full restore was refused before anything was
 * written (spec §10). The app can show these lists and, if the user agrees,
 * restore again with `allowPartial = true` to keep only what is readable.
 */
class IncompleteBackupException internal constructor(
    /** False if the trailer's hash did not match: some bytes rotted or were cut off. */
    val trailerVerified: Boolean,
    val missingItems: List<ObjectId>,
    val missingThumbnails: List<ObjectId>,
    /** Items whose content did not open although the file framed correctly. */
    val damagedItems: List<ObjectId> = emptyList(),
) : Exception(
    "This backup is incomplete or damaged: " +
        "${missingItems.size + damagedItems.size} item(s) and ${missingThumbnails.size} thumbnail(s) cannot be restored" +
        (if (trailerVerified) "." else ", and the file does not verify."),
)

/** Not enough free space to restore; nothing was written. */
class InsufficientSpaceException internal constructor(val neededBytes: Long, val availableBytes: Long) :
    Exception("Not enough free space to restore: about ${neededBytes / 1_048_576} MB needed, ${availableBytes / 1_048_576} MB free.")

/**
 * Restore, docs/VAULT_FORMAT.md §10 (corrected in P4.3, §16).
 *
 * The backup is opened with the recovery phrase, and a new vault is built in
 * `vault.new/` and renamed to `vault/`, exactly as creation does, so a crash
 * leaves no vault or a whole one. The new vault gets a **fresh `vault_id`**,
 * so every chunk of every item is re-encrypted under it with a fresh content
 * key: `vault_id` is in every chunk's associated data (§5.2). Plaintext exists
 * only in memory, one 64 KiB chunk at a time, and is wiped after each.
 *
 * Kept: item ids, thumbnail ids, the manifest's contents, the VMK, and the
 * recovery phrase (the recovery slot is re-wrapped under the backup's salt and
 * parameters). New: `vault_id`, the unlock slot from this phone's hardware
 * secret and the new pattern, every container, and generation 1.
 */
internal class VaultRestore(private val fs: VaultFileSystem, private val random: (Int) -> ByteArray) {

    fun run(
        backup: RandomAccessSource,
        phrase: RecoveryPhrase,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        allowPartial: Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ): RestoreResult {
        if (fs.exists(VaultPaths.LIVE)) throw VaultAlreadyExistsException()

        val trailerVerified = BackupReader.verify(backup)
        val opened = try {
            BackupReader.open(backup, phrase)
        } catch (e: WrongRecoveryPhraseException) {
            throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
        }
        opened.use { return restoreFrom(it, trailerVerified, phrase, newPattern, hardwareSecret, unlockParameters, allowPartial, onProgress) }
    }

    private fun restoreFrom(
        opened: OpenedBackup,
        trailerVerified: Boolean,
        phrase: RecoveryPhrase,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        allowPartial: Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ): RestoreResult {
        val missing = opened.missingBlobs
        val missingThumbs = opened.missingThumbnails
        if (!allowPartial && (!trailerVerified || missing.isNotEmpty() || missingThumbs.isNotEmpty())) {
            throw IncompleteBackupException(trailerVerified, missing, missingThumbs)
        }

        val toRestore = opened.manifest.items.filter { it.id !in missing }
        val needed = toRestore.sumOf { item ->
            ItemContainerFormat.containerSize(item.plaintextSize) + (if (item.thumbId != null) MAX_THUMB_CONTAINER else 0)
        } + SPACE_MARGIN
        val available = fs.usableSpace()
        if (needed > available) throw InsufficientSpaceException(needed, available)

        val stage = VaultPaths.staging
        val newVaultId = random(VaultCrypto.VAULT_ID_BYTES)
        val keys = opened.keys.useVmk { vmk -> vmk.use { VaultKeys.fromVmk(SecretBytes.of(it)) } }
        try {
            fs.deleteRecursively(VaultPaths.STAGING)
            fs.createDirectories(stage.files)
            fs.createDirectories(stage.thumbs)
            fs.createDirectories(stage.tmp)

            val skipped = missing.toMutableList()
            val withoutThumb = mutableListOf<ObjectId>()
            val restored = mutableListOf<ManifestItem>()
            toRestore.forEachIndexed { index, item ->
                val blobOk = copyContainer(
                    open = { opened.openBlob(item) },
                    kind = ItemKind.BLOB,
                    id = item.id,
                    path = stage.blob(item.id),
                    newVaultId = newVaultId,
                    keys = keys,
                    allowPartial = allowPartial,
                    trailerVerified = trailerVerified,
                )
                if (!blobOk) {
                    skipped += item.id
                } else {
                    var kept = item
                    val thumbId = item.thumbId
                    if (thumbId != null) {
                        val thumbOk = item.id !in missingThumbs && copyContainer(
                            open = { opened.openThumbnail(item)!! },
                            kind = ItemKind.THUMBNAIL,
                            id = thumbId,
                            path = stage.thumb(thumbId),
                            newVaultId = newVaultId,
                            keys = keys,
                            allowPartial = allowPartial,
                            trailerVerified = trailerVerified,
                        )
                        if (!thumbOk) {
                            kept = item.copy(thumbId = null)
                            withoutThumb += item.id
                        }
                    }
                    restored += kept
                }
                onProgress(index + 1, toRestore.size)
            }

            val skippedSet = skipped.toSet()
            val manifest = opened.manifest.copy(
                generation = 1,
                items = restored,
                albums = opened.manifest.albums.map {
                    if (it.coverItemId != null && it.coverItemId in skippedSet) it.copy(coverItemId = null) else it
                },
            )

            val unlockSalt = random(VaultCrypto.SALT_BYTES)
            val recoverySalt = opened.header.recoverySalt
            val recoveryParameters = Argon2idParameters(opened.header.recoveryOpsLimit, opened.header.recoveryMemLimit)
            val table = ByteArray(KeySlots.TABLE_BYTES)
            sealSlot(
                table, 0, keys, newVaultId, unlockSalt, unlockParameters,
                UnlockPath.deriveUnlockKey(newPattern, newVaultId, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit, hardwareSecret),
            )
            sealSlot(
                table, UnlockedVault.RECOVERY_SLOT_INDEX, keys, newVaultId, recoverySalt, recoveryParameters,
                phrase.deriveRecoveryKey(recoverySalt, recoveryParameters),
            )
            for (i in 2 until KeySlots.SLOT_COUNT) KeySlots.unused(random).copyInto(table, i * KeySlots.SLOT_BYTES)

            val headerBytes = VaultHeader(newVaultId, unlockSalt, recoverySalt, unlockParameters, recoveryParameters, table).encode()
            val manifestBytes = ManifestContainer.seal(manifest, keys.indexKey, newVaultId, random)
            val commit = Commit(1, VaultCrypto.hash(manifestBytes), VaultCrypto.hash(headerBytes))
            fs.writeDurably(stage.header, headerBytes)
            fs.writeDurably(stage.manifest, manifestBytes)
            fs.writeDurably(stage.state, VaultStateCodec.seal(VaultStateRecord(commit, null), keys.stateKey, newVaultId, random))
            fs.writeDurably(stage.attempts, VaultAttemptsCodec.encode(VaultAttemptsCodec.ZERO))
            for (path in fs.list(stage.files).map { "${stage.files}/$it" } + fs.list(stage.thumbs).map { "${stage.thumbs}/$it" } +
                listOf(stage.header, stage.manifest, stage.state, stage.attempts, stage.files, stage.thumbs, stage.tmp, stage.base)
            ) {
                fs.setModifiedTime(path, VaultPaths.FIXED_MTIME)
            }
            // §9, as in creation: every name inside vault.new/ is durable before
            // the rename, and the rename before the restore reports success.
            fs.syncDirectory(stage.files)
            fs.syncDirectory(stage.thumbs)
            fs.syncDirectory(stage.base)
            fs.rename(VaultPaths.STAGING, VaultPaths.LIVE)
            fs.syncDirectory(VaultPaths.ROOT)

            val vault = UnlockedVault(fs, keys, newVaultId, VaultCrypto.hash(headerBytes), commit, manifest, random)
            return RestoreResult(vault, skipped, withoutThumb)
        } catch (e: Exception) {
            keys.close()
            // An ordinary failure: leave no half-built vault behind. After a
            // real crash the launch sweep removes vault.new/ instead.
            runCatching { fs.deleteRecursively(VaultPaths.STAGING) }
            throw e
        }
    }

    /**
     * Re-encrypts one container from the backup into [path] under [newVaultId]
     * with a fresh content key, one chunk at a time, and fsyncs it. Returns
     * false if it would not open and a partial restore is allowed; otherwise
     * a damaged container stops the restore.
     */
    private fun copyContainer(
        open: () -> ItemContainerReader,
        kind: ItemKind,
        id: ObjectId,
        path: String,
        newVaultId: ByteArray,
        keys: VaultKeys,
        allowPartial: Boolean,
        trailerVerified: Boolean,
    ): Boolean {
        try {
            open().use { reader ->
                fs.openWrite(path).use { sink ->
                    ItemContainerWriter.create(sink, kind, newVaultId, id.toByteArray(), keys.wrappingKeyFor(kind)).use { writer ->
                        for (i in 0 until reader.chunkCount) {
                            val chunk = reader.readChunk(i)
                            try {
                                writer.write(chunk)
                            } finally {
                                VaultCrypto.wipe(chunk)
                            }
                        }
                        writer.finish()
                    }
                    sink.sync()
                }
            }
            return true
        } catch (e: VaultTamperedException) {
            runCatching { fs.delete(path) }
            if (!allowPartial) {
                throw IncompleteBackupException(
                    trailerVerified = trailerVerified,
                    missingItems = emptyList(),
                    missingThumbnails = emptyList(),
                    damagedItems = listOf(id),
                )
            }
            return false
        }
    }

    private fun sealSlot(
        table: ByteArray,
        index: Int,
        keys: VaultKeys,
        vaultId: ByteArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
        wrappingKey: SecretBytes,
    ) {
        try {
            keys.useVmk { vmk ->
                KeySlots.seal(wrappingKey, vmk, vaultId, index, salt, parameters.opsLimit, parameters.memLimit, random)
            }.copyInto(table, index * KeySlots.SLOT_BYTES)
        } finally {
            wrappingKey.close()
        }
    }

    private companion object {
        /** One chunk, the tag and the container header: a thumbnail's largest possible size. */
        const val MAX_THUMB_CONTAINER = ItemContainerFormat.HEADER_BYTES + ItemContainerFormat.CHUNK_SIZE + VaultCrypto.TAG_BYTES.toLong()

        /** Headroom for the manifest, the small files, and the filesystem's own overhead. */
        const val SPACE_MARGIN = 32L * 1024 * 1024
    }
}
