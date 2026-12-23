package com.cairnlabs.core.engine.upgrade

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.UnlockedVault
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.NewVaultContents
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.buildNewVault
import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.format.DamagedBackupException
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem

/** A v1 item that could not be read; [UpgradeV1.run] can leave it out. */
class UnreadableItemException internal constructor(val itemId: ObjectId, cause: Throwable) :
    Exception("An item in the vault could not be read.", cause)

/**
 * The upgrade from a v1 vault to v2 (spec v2 §19, P14.7, folded in from
 * P14.6). The v1 vault is opened by the v1 engine as before; this builds the
 * v2 vault beside it and swaps the folders.
 *
 * **The v1 vault is not touched until the v2 one has opened with the secret
 * and its item count matches.** The order, each step durable before the next:
 * 1. the v2 vault built in `vault.upgrade/` ([buildNewVault]): the same item
 *    and album ids, every chunk re-encrypted with padding, v1 thumbnails
 *    padded to the fixed size (one over 65,520 bytes, or none, becomes a
 *    placeholder), the install's `camera` file in `AreaSettings.camera`, the
 *    wrong-guess count carried over, the fingerprint off;
 * 2. `vault.upgrade/` unlocked with [run]'s secret, its count checked;
 * 3. `vault/` renamed to `vault.v1/`, then `vault.upgrade/` to `vault/`;
 * 4. `vault.v1/`'s slot table overwritten, the folder deleted, then the
 *    `camera` file.
 *
 * [recover], at every launch, finishes or undoes whatever a crash left, by
 * which folders exist: a v1 vault and an upgrade folder means the upgrade
 * starts again; a v2 vault and `vault.v1/` means step 4 is finished.
 *
 * The same PIN or pattern and the same recovery phrase open the new vault;
 * the phrase is needed because the v2 vault's recovery and backup slots are
 * sealed under it (decision 4 of the P14.7 plan). The unlock and recovery
 * Argon2id parameters are the v1 header's: they were calibrated on this
 * phone.
 */
class UpgradeV1(
    private val fs: VaultFileSystem,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    private fun header(): VaultHeader = VaultHeader.decode(fs.readBytes("$LIVE/vault.hdr"))

    /** True when [phrase] opens the v1 vault's recovery slot. Writes nothing; the phrase is never delayed. */
    fun checkPhrase(phrase: RecoveryPhrase): Boolean {
        val h = header()
        val key = phrase.deriveRecoveryKey(h.recoverySalt, h.recoveryParameters)
        val found = try {
            KeySlots.findSlot(key, h.slotTable, h.vaultId, h.recoverySalt, h.recoveryParameters.opsLimit, h.recoveryParameters.memLimit)
        } finally {
            key.close()
        }
        found?.vmk?.close()
        return found != null
    }

    /** Bytes the v2 vault needs beside the v1 one. */
    fun spaceNeeded(v1: UnlockedVault): Long = contents(v1, emptySet()).spaceNeeded()

    /** Bytes free now. */
    fun spaceAvailable(): Long = fs.usableSpace()

    /**
     * Items that cannot be read: each one's container opened (its header and
     * key region), and its first and last chunks decrypted. Quick, not a full
     * read; a later chunk that fails stops [run] with [UnreadableItemException].
     */
    fun unreadable(v1: UnlockedVault): List<ObjectId> = v1.manifest.items.filter { item ->
        if (!fs.exists(blobPath(item.id))) return@filter true
        try {
            v1.openItem(item.id).use { opened ->
                val r = opened.reader
                if (r.chunkCount > 0) {
                    VaultCrypto.wipe(r.readChunk(0))
                    VaultCrypto.wipe(r.readChunk(r.chunkCount - 1))
                }
            }
            false
        } catch (e: VaultTamperedException) {
            true
        }
    }.map { it.id }

    private fun blobPath(id: ObjectId) = "$LIVE/files/${id.toHex()}.blob"
    private fun thumbPath(id: ObjectId) = "$LIVE/thumbs/${id.toHex()}.thumb"

    /**
     * Builds, checks and swaps in the v2 vault, then destroys the v1 one, and
     * returns the v2 vault unlocked. [v1] is locked once everything is read
     * from it. Items in [leaveOut] are not carried over (the user agreed).
     *
     * @throws WrongCredentialException if [phrase] does not open the v1 vault; nothing is written.
     * @throws com.cairnlabs.core.engine.InsufficientSpaceException before anything is written.
     * @throws UnreadableItemException if an item fails mid-way; `vault.upgrade/` is deleted and `vault/` is still v1.
     */
    fun run(
        v1: UnlockedVault,
        secret: ByteArray,
        phrase: RecoveryPhrase,
        hardwareSecret: HardwareSecret,
        leaveOut: Set<ObjectId> = emptySet(),
        /**
         * True when [phrase] is a new one the owner just wrote down, because
         * they no longer have theirs: then it is not checked against the old
         * vault (the pattern or PIN that opened [v1] proved who they are).
         */
        newPhrase: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): UnlockedVaultV2 {
        check(VaultFolder.detect(fs) == VaultFolder.V1) { "there is no v1 vault to upgrade" }
        if (!newPhrase && !checkPhrase(phrase)) throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
        val h = header()
        val contents = contents(v1, leaveOut)
        val attempts = when (val s = VaultAttemptsCodec.decode(if (fs.exists("$LIVE/vault.attempts")) fs.readBytes("$LIVE/vault.attempts") else null)) {
            is com.cairnlabs.core.format.AttemptsState.Known -> AttemptsV2.encode(s)
            else -> AttemptsV2.encode(0)
        }
        val store = VaultStoreV2(fs, random)
        val built = try {
            buildNewVault(
                fs, random, store.randomArea(), UPGRADE, contents, phrase, secret, hardwareSecret,
                h.unlockParameters, h.recoveryParameters, attempts, onProgress,
            )
        } catch (e: Throwable) {
            fs.deleteRecursively(UPGRADE)
            throw e
        }
        try {
            // Step 2: it opens with the secret, and holds every item.
            VaultStoreV2(fs, random, UPGRADE).unlock(secret, hardwareSecret).use { check ->
                check(check.manifest.items.size == contents.items.size) { "the upgraded vault does not hold every item" }
            }
            v1.lock()
            // Step 3.
            fs.rename(LIVE, VaultEraser.UPGRADED_FROM)
            fs.syncDirectory(ROOT)
            fs.rename(UPGRADE, LIVE)
            fs.syncDirectory(ROOT)
            // Step 4.
            finishSwap(fs, random)
            return store.openBuilt(built.keys, built.header)
        } catch (e: Throwable) {
            built.keys.close()
            if (VaultFolder.detect(fs) == VaultFolder.V1) fs.deleteRecursively(UPGRADE)
            throw e
        }
    }

    /** The v1 manifest as v2 contents. */
    private fun contents(v1: UnlockedVault, leaveOut: Set<ObjectId>): NewVaultContents {
        val m = v1.manifest
        val v1Items = m.items.filter { it.id !in leaveOut }
        val items = v1Items.map { toV2(it) }
        return NewVaultContents(
            generation = m.generation,
            items = items,
            albums = m.albums.map { if (it.coverItemId in leaveOut) it.copy(coverItemId = null) else it },
            areaSettings = cameraFile(fs)?.let { AreaSettings(camera = it) },
            lastBackupAt = 0,
            writeItem = { i, sink ->
                val item = v1Items[i]
                if (!fs.exists(blobPath(item.id))) throw UnreadableItemException(item.id, IllegalStateException("missing"))
                try {
                    v1.openItem(item.id).use { it.reader.readAll(sink) }
                } catch (e: VaultTamperedException) {
                    throw UnreadableItemException(item.id, e)
                }
            },
            writeThumbnail = { i, sink ->
                // Only damage makes a placeholder; a read error stops the upgrade like any other.
                val thumbId = v1Items[i].thumbId
                val thumbnail = if (thumbId == null || !fs.exists(thumbPath(thumbId))) {
                    null
                } else {
                    try {
                        v1.readThumbnail(v1Items[i].id)
                    } catch (e: VaultTamperedException) {
                        null
                    }
                }
                writeThumbnail(thumbnail, sink)
            },
        )
    }

    companion object {
        private const val LIVE = VaultFolder.LIVE
        private const val UPGRADE = VaultEraser.UPGRADE
        private const val ROOT = ""

        /** The install's camera settings, 20 bytes, if a valid file exists (spec v2 §17). */
        private fun cameraFile(fs: VaultFileSystem): ByteArray? {
            val path = com.cairnlabs.core.settings.CameraSettingsStore.PATH
            if (!fs.exists(path)) return null
            val bytes = fs.readBytes(path)
            return bytes.takeIf { it.size == AreaSettings.CAMERA_BYTES }
        }

        /** A v1 item as a v2 entry: every field kept; a missing thumbnail gets an id for its placeholder. */
        internal fun toV2(item: ManifestItem, random: (Int) -> ByteArray = VaultCrypto::randomBytes): ItemV2 = ItemV2(
            id = item.id,
            thumbId = item.thumbId ?: ObjectId.random(random),
            mediaType = item.mediaType,
            mimeType = item.mimeType,
            plaintextSize = item.plaintextSize,
            createdAt = item.createdAt,
            addedAt = item.addedAt,
            width = item.width,
            height = item.height,
            durationMs = item.durationMs,
            albumIds = item.albumIds,
            modifiedOnImport = item.modifiedOnImport,
            originalName = item.originalName,
            title = item.title,
            preview = item.preview,
            noteKind = item.noteKind,
            source = item.source,
            pageCount = item.pageCount,
        )

        /** A v1 thumbnail into a v2 one: as is, or nothing (a placeholder) when absent or over 65,520 bytes. Wipes it. */
        internal fun writeThumbnail(thumbnail: ByteArray?, sink: ByteSink) {
            if (thumbnail == null) return
            try {
                if (thumbnail.size <= V2.THUMB_PLAINTEXT_BYTES) sink.write(thumbnail, 0, thumbnail.size)
            } finally {
                VaultCrypto.wipe(thumbnail)
            }
        }

        /** Step 4: the v1 vault's slot table overwritten, its folder deleted, then the `camera` file. */
        private fun finishSwap(fs: VaultFileSystem, random: (Int) -> ByteArray) {
            VaultEraser.destroySlotTable(fs, VaultEraser.UPGRADED_FROM, random)
            fs.deleteRecursively(VaultEraser.UPGRADED_FROM)
            fs.syncDirectory(ROOT)
            com.cairnlabs.core.settings.CameraSettingsStore(fs).delete()
        }

        /**
         * At every launch, before either engine's sweep: finishes or undoes an
         * upgrade a crash cut short, by which folders exist (see the class).
         * Needs no key.
         */
        fun recover(fs: VaultFileSystem, random: (Int) -> ByteArray = VaultCrypto::randomBytes) {
            val hasOld = fs.isDirectory(VaultEraser.UPGRADED_FROM)
            val hasNew = fs.isDirectory(UPGRADE)
            when (VaultFolder.detect(fs)) {
                VaultFolder.V1 -> if (hasNew) {
                    // Cut short before the swap: the v1 vault is whole; start again next time.
                    VaultEraser.destroySlotTable(fs, UPGRADE, random)
                    fs.deleteRecursively(UPGRADE)
                    fs.syncDirectory(ROOT)
                }
                VaultFolder.V2 -> {
                    if (hasOld) finishSwap(fs, random)
                    else if (fs.exists(com.cairnlabs.core.settings.CameraSettingsStore.PATH)) com.cairnlabs.core.settings.CameraSettingsStore(fs).delete()
                }
                VaultFolder.NONE -> when {
                    // Between the two renames: the checked v2 vault goes into place.
                    hasOld && hasNew -> {
                        if (fs.isDirectory(LIVE)) fs.deleteRecursively(LIVE)
                        fs.rename(UPGRADE, LIVE)
                        fs.syncDirectory(ROOT)
                        finishSwap(fs, random)
                    }
                    // Only the old one: put it back.
                    hasOld -> {
                        if (fs.isDirectory(LIVE)) fs.deleteRecursively(LIVE)
                        fs.rename(VaultEraser.UPGRADED_FROM, LIVE)
                        fs.syncDirectory(ROOT)
                    }
                    else -> {}
                }
            }
        }

        /** The launch sweep for whichever vault is here: [recover], then the right engine's sweep. */
        fun launchSweep(fs: VaultFileSystem) {
            recover(fs)
            when (VaultFolder.detect(fs)) {
                VaultFolder.V1 -> com.cairnlabs.core.engine.VaultStore(fs).launchSweep()
                VaultFolder.V2 -> VaultStoreV2(fs).launchSweep()
                VaultFolder.NONE -> {
                    fs.deleteRecursively(VaultEraser.UPGRADE)
                    VaultStoreV2(fs).launchSweep()
                }
            }
        }
    }
}

/**
 * Restores a **v1** backup into a new v2 vault (spec v2 §19: a v2 app reads
 * v1 backups for ever): v1's items and albums, re-encrypted with padding, as
 * the upgrade maps them. Built in `vault.new/` and renamed, as a v2 restore.
 *
 * @throws com.cairnlabs.core.engine.VaultAlreadyExistsException if a vault exists.
 * @throws WrongCredentialException if the phrase does not open the backup.
 * @throws com.cairnlabs.core.engine.IncompleteBackupException if items are missing or the file does not
 *   verify, unless [allowPartial]; or if an item fails to decrypt, naming it, so it can be put in [leaveOut].
 * @throws DamagedBackupException if the file is not a v1 backup at all.
 */
fun VaultStoreV2.restoreFromV1Backup(
    backup: RandomAccessSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    allowPartial: Boolean = false,
    leaveOut: Set<ObjectId> = emptySet(),
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
): UnlockedVaultV2 = restoreFromV1Backup(backup, phrase, newSecret, hardwareSecret, parameters, allowPartial, leaveOut, onProgress, enforceArgon2idFloor = true).vault

/** As the public one; [enforceArgon2idFloor] false only for the frozen v1 vectors, made below the floor. */
internal fun VaultStoreV2.restoreFromV1Backup(
    backup: RandomAccessSource,
    phrase: RecoveryPhrase,
    newSecret: ByteArray,
    hardwareSecret: HardwareSecret,
    parameters: Argon2idParameters,
    allowPartial: Boolean,
    leaveOut: Set<ObjectId>,
    onProgress: (done: Int, total: Int) -> Unit,
    enforceArgon2idFloor: Boolean,
): RestoreResultV2 {
    val fs = fsForRepair
    if (fs.exists(VaultFolder.LIVE)) throw com.cairnlabs.core.engine.VaultAlreadyExistsException()
    val verified = BackupReader.verify(backup)
    val opened = try {
        BackupReader.open(backup, phrase, enforceArgon2idFloor)
    } catch (e: WrongRecoveryPhraseException) {
        throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
    }
    opened.use { b ->
        val missing = b.missingBlobs
        if (!allowPartial && (!verified || missing.isNotEmpty() || b.missingThumbnails.isNotEmpty())) {
            throw com.cairnlabs.core.engine.IncompleteBackupException(verified, missing, b.missingThumbnails)
        }
        val items = b.manifest.items.filter { it.id !in missing && it.id !in leaveOut }
        val gone = missing.toSet() + leaveOut
        val contents = NewVaultContents(
            generation = b.manifest.generation,
            items = items.map { UpgradeV1.toV2(it) },
            albums = b.manifest.albums.map { if (it.coverItemId in gone) it.copy(coverItemId = null) else it },
            areaSettings = null,
            lastBackupAt = 0,
            writeItem = { i, sink ->
                try {
                    b.openBlob(items[i]).readAll(sink)
                } catch (e: Exception) {
                    throw com.cairnlabs.core.engine.IncompleteBackupException(verified, missing, b.missingThumbnails, damagedItems = listOf(items[i].id))
                }
            },
            writeThumbnail = { i, sink ->
                val thumbnail = runCatching { b.openThumbnail(items[i])?.let { r: ItemContainerReader -> r.readChunk(0) } }.getOrNull()
                UpgradeV1.writeThumbnail(thumbnail, sink)
            },
        )
        val built = try {
            buildNewVault(
                fs, randomForRepair, randomArea(), com.cairnlabs.core.engine.v2.PathsV2.STAGING, contents, phrase, newSecret,
                hardwareSecret, parameters, parameters, AttemptsV2.encode(0), onProgress,
            )
        } catch (e: Throwable) {
            fs.deleteRecursively(com.cairnlabs.core.engine.v2.PathsV2.STAGING)
            throw e
        }
        try {
            fs.rename(com.cairnlabs.core.engine.v2.PathsV2.STAGING, VaultFolder.LIVE)
            fs.syncDirectory("")
            val vault = openBuilt(built.keys, built.header)
            val kept = items.mapTo(HashSet()) { it.id }
            return RestoreResultV2(vault, gone.toList(), b.missingThumbnails.filter { it in kept })
        } catch (e: Throwable) {
            built.keys.close()
            throw e
        }
    }
}
