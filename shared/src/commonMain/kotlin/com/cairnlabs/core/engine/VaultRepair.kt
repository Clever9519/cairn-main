package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemContainerFormat
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultKeys
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.Manifest
import com.cairnlabs.core.format.ManifestContainer
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.SalvagedHeader
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.format.VaultStateCodec
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.io.VaultFileSystem

/** A finished repair: the vault, unlocked with the new pattern, and what changed. */
class RepairResult internal constructor(
    val vault: UnlockedVault,
    /** Items that were not in the index (or the index was unreadable) and were taken back in. */
    val adoptedItems: List<ObjectId>,
    /** Items or files that would not open and were left out, with the user's consent. */
    val droppedItems: List<ObjectId>,
    /** Items kept whose thumbnail would not open; P4.6 can make new ones. */
    val itemsWithoutThumbnail: List<ObjectId>,
    /** True if the index itself would not open and was rebuilt from the item files. */
    val rebuiltIndex: Boolean,
)

/**
 * Repair with the recovery phrase, docs/VAULT_FORMAT.md §7.4 (finding N-2 of
 * the second review).
 *
 * Opens the vault with the recovery phrase however damaged `vault.state`,
 * `vault.hdr` or `manifest` are, as long as the recovery slot survives, and
 * rebuilds those three files in place. Nothing is re-encrypted: the VMK and
 * `vault_id` stay, so every container stays valid.
 *
 * 1. Read the header leniently ([VaultHeader.salvage]), still enforcing the
 *    Argon2id bounds, and find the recovery slot.
 * 2. Open the index, or note that it will not open.
 * 3. Check every item the index names (wrapped key, last chunk; thumbnail),
 *    and adopt every other `.blob` that opens under this vault's keys —
 *    otherwise the orphan sweep would delete items an older index forgot.
 * 4. Stop, writing nothing, if any item will not open and the user has not
 *    agreed to leave it out.
 * 5. Write a new index, a new header (fresh unlock slot for [newPattern],
 *    recovery slot re-sealed, the rest random) and a new `vault.state`, in
 *    that order, each tmp → fsync → rename → fsync `vault/`; then reset the
 *    lockout counter.
 *
 * **Re-runnable after a crash at any point.** The VMK never changes, so
 * whichever header is on disk, old or new, the recovery slot in it still
 * opens, and any mix of old and new files is refused by a normal open and
 * accepted by a second repair.
 */
internal class VaultRepair(
    private val fs: VaultFileSystem,
    private val random: (Int) -> ByteArray,
) {
    private val paths = VaultPaths.live

    fun run(
        phrase: RecoveryPhrase,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        dropUnreadable: Boolean,
        now: Long,
    ): RepairResult {
        if (!fs.isDirectory(VaultPaths.LIVE)) throw VaultNotFoundException()
        if (!fs.exists(paths.header) || fs.isDirectory(paths.header)) {
            throw VaultUnrepairableException(VaultUnrepairableException.Reason.HEADER_MISSING)
        }
        val salvaged = try {
            VaultHeader.salvage(fs.readBytes(paths.header))
        } catch (e: DamagedVaultException) {
            throw VaultUnrepairableException(
                if (e.reason == DamagedVaultException.Reason.PARAMETERS_OUT_OF_BOUNDS) {
                    VaultUnrepairableException.Reason.PARAMETERS_OUT_OF_BOUNDS
                } else {
                    VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED
                },
            )
        }
        val vaultId = salvaged.vaultId

        val recoveryKey = phrase.deriveRecoveryKey(salvaged.recoverySalt, salvaged.recoveryParameters)
        try {
            val found = KeySlots.findSlot(
                recoveryKey, salvaged.slotTable, vaultId, salvaged.recoverySalt,
                salvaged.recoveryParameters.opsLimit, salvaged.recoveryParameters.memLimit,
            ) ?: if (salvaged.intact) {
                throw WrongCredentialException(WrongCredentialException.Credential.RECOVERY_PHRASE)
            } else {
                throw VaultUnrepairableException(VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED)
            }
            val keys = VaultKeys.fromVmk(found.vmk)
            try {
                return rebuild(keys, vaultId, salvaged, recoveryKey, newPattern, hardwareSecret, unlockParameters, dropUnreadable, now)
            } catch (e: Exception) {
                keys.close()
                throw e
            }
        } finally {
            recoveryKey.close()
        }
    }

    private fun rebuild(
        keys: VaultKeys,
        vaultId: ByteArray,
        salvaged: SalvagedHeader,
        recoveryKey: SecretBytes,
        newPattern: ByteArray,
        hardwareSecret: HardwareSecret,
        unlockParameters: Argon2idParameters,
        dropUnreadable: Boolean,
        now: Long,
    ): RepairResult {
        val (oldManifest, oldManifestGeneration) = readManifest(keys, vaultId)

        // ---- Check what the index names, and adopt what it does not -----------
        val unreadable = mutableListOf<ObjectId>()
        val withoutThumb = mutableListOf<ObjectId>()
        val kept = mutableListOf<ManifestItem>()
        for (item in oldManifest?.items.orEmpty()) {
            if (!blobOpens(keys, vaultId, item.id, item.plaintextSize)) {
                unreadable += item.id
                continue
            }
            val thumbId = item.thumbId
            if (thumbId != null && !thumbnailOpens(keys, vaultId, thumbId)) {
                withoutThumb += item.id
                kept += item.copy(thumbId = null)
            } else {
                kept += item
            }
        }
        val named = oldManifest?.items.orEmpty().mapTo(HashSet()) { it.id }
        val adopted = mutableListOf<ManifestItem>()
        for (name in fs.list(paths.files)) {
            val id = VaultPaths.idFromFilename(name) ?: continue
            if (!name.endsWith(VaultPaths.BLOB_SUFFIX) || id in named) continue
            val entry = adopt(keys, vaultId, id, now)
            if (entry == null) unreadable += id else adopted += entry
        }
        if (unreadable.isNotEmpty() && !dropUnreadable) throw RepairNeedsConsentException(unreadable.toList())

        // ---- The new index ------------------------------------------------------
        val keptIds = kept.mapTo(HashSet()) { it.id }
        val manifest = Manifest(
            generation = nextGeneration(oldManifest?.generation ?: oldManifestGeneration),
            items = kept + adopted,
            albums = oldManifest?.albums.orEmpty().map {
                if (it.coverItemId != null && it.coverItemId !in keptIds) it.copy(coverItemId = null) else it
            },
        )
        val manifestBytes = ManifestContainer.seal(manifest, keys.indexKey, vaultId, random)

        // ---- The new header -----------------------------------------------------
        val unlockSalt = random(VaultCrypto.SALT_BYTES)
        val table = ByteArray(KeySlots.TABLE_BYTES)
        val unlockKey = UnlockPath.deriveUnlockKey(
            newPattern, vaultId, unlockSalt, unlockParameters.opsLimit, unlockParameters.memLimit, hardwareSecret,
        )
        try {
            seal(table, 0, unlockKey, keys, vaultId, unlockSalt, unlockParameters)
        } finally {
            unlockKey.close()
        }
        seal(table, UnlockedVault.RECOVERY_SLOT_INDEX, recoveryKey, keys, vaultId, salvaged.recoverySalt, salvaged.recoveryParameters)
        for (i in 2 until KeySlots.SLOT_COUNT) KeySlots.unused(random).copyInto(table, i * KeySlots.SLOT_BYTES)
        val headerBytes = VaultHeader(
            vaultId, unlockSalt, salvaged.recoverySalt, unlockParameters, salvaged.recoveryParameters, table,
        ).encode()
        val commit = Commit(manifest.generation, VaultCrypto.hash(manifestBytes), VaultCrypto.hash(headerBytes))
        val stateBytes = VaultStateCodec.seal(VaultStateRecord(commit, pending = null), keys.stateKey, vaultId, random)

        // ---- Write: index, header, anchor, each durable before the next --------
        fs.createDirectories(paths.tmp)
        replace(paths.tmpManifest, paths.manifest, manifestBytes)
        replace(paths.tmpHeader, paths.header, headerBytes)
        replace(paths.tmpState, paths.state, stateBytes)
        replace(paths.tmpAttempts, paths.attempts, VaultAttemptsCodec.encode(VaultAttemptsCodec.ZERO))
        for (path in listOf(paths.manifest, paths.header, paths.state, paths.attempts, paths.tmp, paths.base)) {
            fs.setModifiedTime(path, VaultPaths.FIXED_MTIME)
        }

        return RepairResult(
            vault = UnlockedVault(fs, keys, vaultId, VaultCrypto.hash(headerBytes), commit, manifest, random),
            adoptedItems = adopted.map { it.id },
            droppedItems = unreadable.toList(),
            itemsWithoutThumbnail = withoutThumb.toList(),
            rebuiltIndex = oldManifest == null,
        )
    }

    /** The index if it opens, else null; and its clear generation number either way, if readable. */
    private fun readManifest(keys: VaultKeys, vaultId: ByteArray): Pair<Manifest?, Long> {
        if (!fs.exists(paths.manifest) || fs.isDirectory(paths.manifest)) return null to 0
        val bytes = fs.readBytes(paths.manifest)
        val clearGeneration = if (bytes.size >= 16) VaultCrypto.readU64(bytes, 8) else 0
        return try {
            ManifestContainer.open(bytes, keys.indexKey, vaultId) to clearGeneration
        } catch (e: UnsupportedFormatVersionException) {
            throw e // a newer app's index is not damage; never rebuild over it
        } catch (e: VaultTamperedException) {
            null to clearGeneration
        }
    }

    /** One past the old generation; 1 if the old one is unknown or absurd. Only `vault.state` relies on it. */
    private fun nextGeneration(old: Long): Long = if (old in 1 until (1L shl 62)) old + 1 else 1

    private fun blobOpens(keys: VaultKeys, vaultId: ByteArray, id: ObjectId, size: Long): Boolean =
        opens(ItemKind.BLOB, keys, vaultId, id, size) { true }

    private fun thumbnailOpens(keys: VaultKeys, vaultId: ByteArray, id: ObjectId): Boolean =
        opens(ItemKind.THUMBNAIL, keys, vaultId, id, null) { true }

    /**
     * A `.blob` the index does not name, made an item again if it opens under
     * this vault's keys. Its length is taken from its header and proved by its
     * last chunk, which only opens at the right index with `is_last = 1`
     * (§5.3). Type from its first bytes; dates and dimensions unknown.
     */
    private fun adopt(keys: VaultKeys, vaultId: ByteArray, id: ObjectId, now: Long): ManifestItem? {
        val path = paths.blob(id)
        if (fs.size(path) < ItemContainerFormat.HEADER_BYTES) return null
        val header = ByteArray(ItemContainerFormat.HEADER_BYTES)
        fs.openRead(path).use { it.readFully(0, header, 0, header.size) }
        val length = VaultCrypto.readU64(header, ItemContainerFormat.OFFSET_PLAINTEXT_LENGTH)
        if (length < 0) return null
        var guess: MediaSniffer.Guess? = null
        val ok = opens(ItemKind.BLOB, keys, vaultId, id, length) { reader ->
            val first = reader.readChunk(0)
            try {
                guess = MediaSniffer.sniff(first.copyOf(minOf(first.size, 32)))
            } finally {
                VaultCrypto.wipe(first)
            }
            true
        }
        if (!ok) return null
        val g = guess ?: return null
        return ManifestItem(
            id = id,
            thumbId = null,
            mediaType = g.mediaType,
            mimeType = g.mimeType,
            plaintextSize = length,
            createdAt = 0,
            addedAt = now,
            width = 0,
            height = 0,
            durationMs = 0,
            albumIds = emptyList(),
            modifiedOnImport = false,
        )
    }

    /**
     * True if the container opens: its wrapped key unwraps under this vault's
     * keys and its last chunk authenticates, then [also] passes. Any failure
     * to open is false; nothing else is caught.
     */
    private fun opens(
        kind: ItemKind,
        keys: VaultKeys,
        vaultId: ByteArray,
        id: ObjectId,
        size: Long?,
        also: (ItemContainerReader) -> Boolean,
    ): Boolean {
        val path = if (kind == ItemKind.BLOB) paths.blob(id) else paths.thumb(id)
        if (!fs.exists(path) || fs.isDirectory(path)) return false
        return try {
            fs.openRead(path).use { source ->
                ItemContainerReader.open(source, kind, vaultId, id.toByteArray(), keys.wrappingKeyFor(kind), size).use { reader ->
                    val last = reader.readChunk(reader.chunkCount - 1)
                    VaultCrypto.wipe(last)
                    also(reader)
                }
            }
        } catch (e: VaultTamperedException) {
            false
        }
    }

    private fun seal(
        table: ByteArray,
        index: Int,
        wrappingKey: SecretBytes,
        keys: VaultKeys,
        vaultId: ByteArray,
        salt: ByteArray,
        parameters: Argon2idParameters,
    ) {
        keys.useVmk { vmk ->
            KeySlots.seal(wrappingKey, vmk, vaultId, index, salt, parameters.opsLimit, parameters.memLimit, random)
        }.copyInto(table, index * KeySlots.SLOT_BYTES)
    }

    /** tmp → fsync → rename → fsync `vault/` (§9): durable before the next file is touched. */
    private fun replace(tmp: String, target: String, bytes: ByteArray) {
        fs.writeDurably(tmp, bytes)
        fs.rename(tmp, target)
        fs.syncDirectory(paths.base)
    }
}
