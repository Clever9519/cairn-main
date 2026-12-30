package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.BiometricSlot
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemContainerFormat
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.ItemContainerWriter
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultKeys
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.BackupFormat
import com.cairnlabs.core.format.BackupHeader
import com.cairnlabs.core.format.BackupWriter
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.format.Manifest
import com.cairnlabs.core.format.ManifestContainer
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultStateCodec
import com.cairnlabs.core.format.VaultStateRecord
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem

/** What the caller knows about a new item. The engine fills in ids and size. */
data class NewItem(
    val mediaType: Long,
    val mimeType: String,
    val createdAt: Long,
    val addedAt: Long,
    val width: Long = 0,
    val height: Long = 0,
    val durationMs: Long = 0,
    val modifiedOnImport: Boolean = false,
    /** P18.3: a note's title, preview and kind, kept in the index (§6.3). */
    val title: String = "",
    val preview: String = "",
    val noteKind: Long = 0,
    /** P16.5: a file's name, where it came from and its page count, kept in the index (§6.3). */
    val originalName: String = "",
    val source: Long = 0,
    val pageCount: Long = 0,
)

/**
 * An item's content, open for reading. Close it to wipe its content key.
 * Locking the vault closes every open item too, so a viewer left open never
 * keeps a key past the lock (CLAUDE.md rule 2).
 */
class OpenedItem internal constructor(
    val reader: ItemContainerReader,
    private val source: FileSource,
    private val onClose: (OpenedItem) -> Unit,
) : AutoCloseable {
    private val guard = com.cairnlabs.core.crypto.UseGuard()
    private var closed = false
    private val closeListeners = ArrayList<() -> Unit>()

    /**
     * Runs [listener] once when this item closes, by its owner or by the
     * vault's lock (at once if it already has). For anything that keeps
     * plaintext read from it, such as [com.cairnlabs.core.media.DecryptingReader]'s
     * current chunk (P6.4), so that is wiped at the lock too.
     */
    fun addCloseListener(listener: () -> Unit) {
        val now = guard.exclusive {
            if (closed) true else {
                closeListeners += listener
                false
            }
        }
        if (now) listener()
    }

    /** Idempotent. */
    override fun close() {
        val listeners = guard.exclusive {
            if (closed) {
                null
            } else {
                closed = true
                closeListeners.toList().also { closeListeners.clear() }
            }
        } ?: return
        try {
            reader.close()
        } finally {
            source.close()
            onClose(this)
            for (listener in listeners) runCatching { listener() }
        }
    }
}

/**
 * An item written while it is being made (P18.1): a sound recording is
 * encrypted chunk by chunk as it is recorded, so it never touches storage
 * unencrypted, and its length is not known until it ends.
 *
 * Made by [UnlockedVault.beginItem]. [write] appends plaintext from any one
 * thread at a time; [commit] finishes the container and adds the item to the
 * manifest; [discard] throws it away. Until [commit] the container sits in
 * `tmp/` under the item's own name, encrypted, and **no change lock is
 * held**, so imports, deletes and other changes go on while it is written.
 * Only the commit's last step, moving the file into `files/` and writing the
 * manifest, takes the lock, and briefly.
 *
 * **A lock wipes it** (CLAUDE.md rule 2): [UnlockedVault.lock] waits for a
 * [write] in flight, wipes the container's content key and the plaintext
 * buffered in it, and deletes the file. Every later call then throws
 * [VaultLockedException]. A crash leaves the file in `tmp/`, which the
 * launch sweep empties (§9).
 */
class ItemDraft internal constructor(
    private val owner: UnlockedVault,
    /** The item's id, fixed now: it is in every chunk's associated data. */
    val id: ObjectId,
    private val tmpPath: String,
    private val sink: com.cairnlabs.core.io.FileSink,
    private val writer: ItemContainerWriter,
    private val delete: (String) -> Unit,
) : AutoCloseable {
    private val guard = UseGuard()
    private var state = State.OPEN

    private enum class State { OPEN, COMMITTING, COMMITTED, GONE }

    /** Plaintext bytes written so far. */
    var length: Long = 0
        private set

    /**
     * Appends plaintext. The container keeps at most one 64 KiB chunk of it
     * in memory; full chunks are sealed and written at once.
     *
     * @throws VaultLockedException if the vault locked, or this draft was discarded.
     */
    fun write(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size): Unit = guard.exclusive {
        if (state != State.OPEN || owner.isLocked) throw VaultLockedException()
        try {
            writer.write(bytes, offset, count)
        } catch (e: Exception) {
            dropLocked()
            throw e
        }
        length += count
    }

    /**
     * Seals the last chunk, makes the container durable, moves it into
     * `files/` and adds the item to the manifest in one commit (§7.2), with
     * [thumbnail] (at most one 64 KiB chunk, or null) as its thumbnail. The
     * caller wipes [thumbnail]. A failure here, a lock included, leaves no
     * item: what was written is deleted, or swept as an orphan (§9).
     */
    fun commit(item: NewItem, thumbnail: ByteArray?): ManifestItem {
        thumbnail?.let { require(it.size <= ItemContainerFormat.CHUNK_SIZE) { "a thumbnail is one 64 KiB chunk at most" } }
        val size = guard.exclusive {
            if (state != State.OPEN || owner.isLocked) throw VaultLockedException()
            try {
                val finished = writer.finish()
                sink.sync()
                sink.close()
                state = State.COMMITTING
                finished
            } catch (e: Exception) {
                dropLocked()
                throw e
            }
        }
        try {
            val entry = owner.commitDraft(this, tmpPath, size, item, thumbnail)
            guard.exclusive { state = State.COMMITTED }
            return entry
        } catch (e: Exception) {
            guard.exclusive { state = State.GONE }
            runCatching { delete(tmpPath) }
            throw e
        } finally {
            owner.forgetDraft(this)
        }
    }

    /** Throws the draft away: key and buffer wiped, file deleted. Idempotent; a committed draft is left alone. */
    fun discard() {
        guard.exclusive { if (state == State.OPEN) dropLocked() }
        owner.forgetDraft(this)
    }

    /** Same as [discard]. */
    override fun close() = discard()

    /** [UnlockedVault.lock]: as [discard], waiting for a [write] in flight. A commit already under way fails on its own. */
    internal fun dropForLock(): Unit = guard.exclusive { if (state == State.OPEN) dropLocked() }

    /** Under [guard]. */
    private fun dropLocked() {
        state = State.GONE
        writer.close()
        runCatching { sink.close() }
        runCatching { delete(tmpPath) }
    }
}

/**
 * An open vault: the keys are in memory until [lock].
 *
 * Every change follows docs/VAULT_FORMAT.md §9, and the manifest is always
 * the authority on what exists: an item's files are fully written before the
 * manifest names them, and the manifest drops an item before its files go.
 * Changes run one at a time.
 *
 * [lock] wipes the keys at once. An operation in flight then fails with
 * [VaultLockedException] at its next key use; whatever it half-wrote is
 * either in `tmp/` or an orphan, and the sweeps remove both.
 */
class UnlockedVault internal constructor(
    private val fs: VaultFileSystem,
    private val keys: VaultKeys,
    vaultId: ByteArray,
    headerHash: ByteArray,
    private var committed: Commit,
    manifest: Manifest,
    private val random: (Int) -> ByteArray,
) : AutoCloseable {

    private val vaultId = vaultId.copyOf()
    private var headerHash = headerHash.copyOf()
    private val paths = VaultPaths.live
    private val changes = UseGuard()
    private val openItemsGuard = UseGuard()
    private val openItems = mutableSetOf<OpenedItem>()
    /** Drafts being written (P18.1), under [openItemsGuard]: [lock] wipes each. */
    private val openDrafts = mutableSetOf<ItemDraft>()
    private val thumbnailCachesGuard = UseGuard()
    private val thumbnailCaches = mutableSetOf<VaultThumbnails<*>>()

    /** The current index. Immutable; replaced as a whole on every change. */
    var manifest: Manifest = manifest
        private set

    val isLocked: Boolean get() = keys.isClosed

    // ---- Add and delete -------------------------------------------------------

    /**
     * Adds an item: blob, then thumbnail, then the manifest under §7.2.
     * A crash before the manifest leaves orphans, never a broken vault.
     *
     * @param content streamed in 64 KiB chunks, so a large video never sits in memory.
     * @param thumbnail at most one chunk (64 KiB), or null for none.
     */
    fun addItem(item: NewItem, content: ByteSource, thumbnail: ByteArray?): ManifestItem = change {
        thumbnail?.let { require(it.size <= ItemContainerFormat.CHUNK_SIZE) { "a thumbnail is one 64 KiB chunk at most" } }
        val id = ObjectId.random(random)
        val size = writeBlob(id, content)
        recordNewItem(id, size, item, thumbnail)
    }

    /**
     * Replaces item [oldId] with a new item made from [content] **in one
     * manifest commit** (P18.3: an edited note is a new container, spec §6.5).
     * The new containers are written and made durable first; the commit then
     * names the new item where the old one was (keeping its albums); only then
     * is the old one's key destroyed and its files removed (§9.1). A crash
     * leaves the old item or the new one, never both and never neither, plus
     * orphans the sweep removes.
     *
     * @throws ItemNotFoundException if [oldId] is not in the vault; nothing is written.
     */
    fun replaceItem(oldId: ObjectId, item: NewItem, content: ByteSource, thumbnail: ByteArray?): ManifestItem = change {
        thumbnail?.let { require(it.size <= ItemContainerFormat.CHUNK_SIZE) { "a thumbnail is one 64 KiB chunk at most" } }
        val old = manifest.items.firstOrNull { it.id == oldId } ?: throw ItemNotFoundException()
        val id = ObjectId.random(random)
        val size = writeBlob(id, content)
        val entry = writeThumbnailAndDescribe(id, size, item, thumbnail).copy(albumIds = old.albumIds)
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id == oldId) entry else it },
                albums = manifest.albums.map { if (it.coverItemId == oldId) it.copy(coverItemId = id) else it },
            ),
        )
        for (cache in thumbnailCachesGuard.exclusive { thumbnailCaches.toList() }) cache.remove(oldId)
        destroy(paths.blob(oldId))
        old.thumbId?.let { destroy(paths.thumb(it)) }
        fs.setModifiedTime(paths.files, VaultPaths.FIXED_MTIME)
        fs.setModifiedTime(paths.thumbs, VaultPaths.FIXED_MTIME)
        entry
    }

    /** Streams [content] into a new blob container for [id], in `tmp/` then renamed into `files/`. Under the change lock. */
    private fun writeBlob(id: ObjectId, content: ByteSource): Long =
        writeContainer(ItemKind.BLOB, id, paths.tmpBlob(id), paths.blob(id)) { writer ->
            val buffer = ByteArray(ItemContainerFormat.CHUNK_SIZE)
            try {
                while (true) {
                    // The item's own content key lives in the writer, not in
                    // VaultKeys, so lock() alone would not stop a long add:
                    // check before every chunk, and the writer's close wipes it.
                    ensureUnlocked()
                    val n = content.read(buffer)
                    if (n < 0) break
                    writer.write(buffer, 0, n)
                }
            } finally {
                buffer.fill(0)
            }
        }

    /**
     * Starts an item whose content arrives over time (P18.1): see [ItemDraft].
     * No change lock is held while it is written.
     */
    fun beginItem(): ItemDraft {
        ensureUnlocked()
        val id = ObjectId.random(random)
        val tmpPath = paths.tmpBlob(id)
        val sink = fs.openWrite(tmpPath)
        val draft = try {
            val writer = whileUnlocked {
                ItemContainerWriter.create(sink, ItemKind.BLOB, vaultId, id.toByteArray(), keys.wrappingKeyFor(ItemKind.BLOB))
            }
            ItemDraft(this, id, tmpPath, sink, writer) { path -> fs.delete(path) }
        } catch (e: Exception) {
            runCatching { sink.close() }
            runCatching { fs.delete(tmpPath) }
            throw e
        }
        openItemsGuard.exclusive {
            // Checked under the guard lock() takes: a draft begun while the vault
            // locks is either wiped by lock() or refused here.
            if (keys.isClosed) {
                draft.dropForLock()
                throw VaultLockedException()
            }
            openDrafts.add(draft)
        }
        return draft
    }

    /** [ItemDraft.commit]'s last step, under the change lock: the finished container into `files/`, then the manifest. */
    internal fun commitDraft(draft: ItemDraft, tmpPath: String, size: Long, item: NewItem, thumbnail: ByteArray?): ManifestItem = change {
        val finalPath = paths.blob(draft.id)
        fs.rename(tmpPath, finalPath)
        fs.setModifiedTime(finalPath, VaultPaths.FIXED_MTIME)
        fs.setModifiedTime(paths.files, VaultPaths.FIXED_MTIME)
        recordNewItem(draft.id, size, item, thumbnail)
    }

    internal fun forgetDraft(draft: ItemDraft) {
        openItemsGuard.exclusive { openDrafts.remove(draft) }
    }

    /**
     * The end of an add, under the change lock, once the blob is in `files/`:
     * the thumbnail container, both folders made durable (§9), then the
     * manifest commit that names them.
     */
    private fun recordNewItem(id: ObjectId, size: Long, item: NewItem, thumbnail: ByteArray?): ManifestItem {
        val entry = writeThumbnailAndDescribe(id, size, item, thumbnail)
        commit(manifest.copy(generation = manifest.generation + 1, items = manifest.items + entry))
        return entry
    }

    /** The thumbnail container (if any), both folders made durable (§9), and the new item's index entry. */
    private fun writeThumbnailAndDescribe(id: ObjectId, size: Long, item: NewItem, thumbnail: ByteArray?): ManifestItem {
        val thumbId = thumbnail?.let { ObjectId.random(random) }
        if (thumbId != null) {
            writeContainer(ItemKind.THUMBNAIL, thumbId, paths.tmpThumb(thumbId), paths.thumb(thumbId)) { writer ->
                writer.write(thumbnail)
            }
        }
        // §9: the containers' names are durable before any manifest names them.
        fs.syncDirectory(paths.files)
        if (thumbId != null) fs.syncDirectory(paths.thumbs)

        return ManifestItem(
            id = id,
            thumbId = thumbId,
            mediaType = item.mediaType,
            mimeType = item.mimeType,
            plaintextSize = size,
            createdAt = item.createdAt,
            addedAt = item.addedAt,
            width = item.width,
            height = item.height,
            durationMs = item.durationMs,
            albumIds = emptyList(),
            modifiedOnImport = item.modifiedOnImport,
            title = item.title,
            preview = item.preview,
            noteKind = item.noteKind,
            originalName = item.originalName,
            source = item.source,
            pageCount = item.pageCount,
        )
    }

    /**
     * Deletes an item: the manifest first (§7.2), then each container's
     * 48-byte wrapped key is overwritten with random bytes and fsynced (§9.1),
     * then the files are removed. The overwrite is best effort on flash.
     */
    fun deleteItem(id: ObjectId): Unit = change {
        val entry = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items - entry,
                albums = manifest.albums.map { if (it.coverItemId == id) it.copy(coverItemId = null) else it },
            ),
        )
        for (cache in thumbnailCachesGuard.exclusive { thumbnailCaches.toList() }) cache.remove(id)
        destroy(paths.blob(id))
        entry.thumbId?.let { destroy(paths.thumb(it)) }
        fs.setModifiedTime(paths.files, VaultPaths.FIXED_MTIME)
        fs.setModifiedTime(paths.thumbs, VaultPaths.FIXED_MTIME)
    }

    /**
     * Gives item [id] a new thumbnail, replacing any it had (P4.6): for items
     * a repair left without one (§7.4), or whose thumbnail failed at import.
     *
     * The new container is written under a fresh thumbnail id and its folder
     * fsynced, the manifest is committed pointing at it (§7.2, one file), and
     * only then is the old thumbnail's key destroyed and its file removed
     * (§9.1). A crash leaves the old thumbnail or the new one, and an orphan
     * the sweep removes. Every cache drops its copy of the old one.
     *
     * @param thumbnail at most one chunk (64 KiB). The caller wipes it.
     */
    fun setThumbnail(id: ObjectId, thumbnail: ByteArray): Unit = change {
        require(thumbnail.size <= ItemContainerFormat.CHUNK_SIZE) { "a thumbnail is one 64 KiB chunk at most" }
        val entry = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        val thumbId = ObjectId.random(random)
        writeContainer(ItemKind.THUMBNAIL, thumbId, paths.tmpThumb(thumbId), paths.thumb(thumbId)) { writer ->
            writer.write(thumbnail)
        }
        fs.syncDirectory(paths.thumbs) // §9: its name is durable before the manifest names it
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id == id) it.copy(thumbId = thumbId) else it },
            ),
        )
        for (cache in thumbnailCachesGuard.exclusive { thumbnailCaches.toList() }) cache.remove(id)
        entry.thumbId?.let { destroy(paths.thumb(it)) }
        fs.setModifiedTime(paths.thumbs, VaultPaths.FIXED_MTIME)
    }

    /**
     * P16.5: gives an item (a file) a new name in the index: one manifest
     * commit, no other file touched, the content unchanged. The name is not
     * judged here.
     */
    fun renameItem(id: ObjectId, name: String): Unit = change {
        val entry = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        if (entry.originalName == name) return@change
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id == id) it.copy(originalName = name) else it },
            ),
        )
    }

    // ---- Albums (spec §6.3, P16.1) ------------------------------------------------
    //
    // Each change is one manifest commit (§7.2) and touches no other file, so a
    // crash leaves the old manifest or the new one. Names are not judged here:
    // the spec allows any UTF-8 string; the screens apply their own rules.

    /** A new, empty album with a fresh id and no cover. */
    fun createAlbum(name: String, createdAt: Long): Album = change {
        val album = Album(ObjectId.random(random), name, createdAt, coverItemId = null)
        commit(manifest.copy(generation = manifest.generation + 1, albums = manifest.albums + album))
        album
    }

    fun renameAlbum(id: ObjectId, name: String): Unit = change {
        val album = album(id)
        if (album.name == name) return@change
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                albums = manifest.albums.map { if (it.id == id) it.copy(name = name) else it },
            ),
        )
    }

    /** Drops the album and its id from every item. No item is deleted. */
    fun deleteAlbum(id: ObjectId): Unit = change {
        album(id)
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (id in it.albumIds) it.copy(albumIds = it.albumIds - id) else it },
                albums = manifest.albums.filter { it.id != id },
            ),
        )
    }

    /**
     * Puts [itemIds] into album [id] in one commit. All or nothing: an unknown
     * item throws before anything is written. Items already in it are left as
     * they are, and nothing is written if nothing would change.
     */
    fun addToAlbum(id: ObjectId, itemIds: Collection<ObjectId>): Unit = change {
        album(id)
        val wanted = requireItems(itemIds)
        if (manifest.items.none { it.id in wanted && id !in it.albumIds }) return@change
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in wanted && id !in it.albumIds) it.copy(albumIds = it.albumIds + id) else it },
            ),
        )
    }

    /**
     * Takes [itemIds] out of album [id] in one commit; the items stay in the
     * vault. Taking out the cover clears it. As [addToAlbum], all or nothing.
     */
    fun removeFromAlbum(id: ObjectId, itemIds: Collection<ObjectId>): Unit = change {
        val album = album(id)
        val unwanted = requireItems(itemIds)
        if (manifest.items.none { it.id in unwanted && id in it.albumIds }) return@change
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                items = manifest.items.map { if (it.id in unwanted) it.copy(albumIds = it.albumIds - id) else it },
                albums = if (album.coverItemId != null && album.coverItemId in unwanted) {
                    manifest.albums.map { if (it.id == id) it.copy(coverItemId = null) else it }
                } else {
                    manifest.albums
                },
            ),
        )
    }

    /** Makes [itemId], which must be in album [id], its cover; null goes back to the newest item. */
    fun setAlbumCover(id: ObjectId, itemId: ObjectId?): Unit = change {
        val album = album(id)
        if (itemId != null) {
            val item = manifest.items.firstOrNull { it.id == itemId } ?: throw ItemNotFoundException()
            require(id in item.albumIds) { "the cover must be in the album" }
        }
        if (album.coverItemId == itemId) return@change
        commit(
            manifest.copy(
                generation = manifest.generation + 1,
                albums = manifest.albums.map { if (it.id == id) it.copy(coverItemId = itemId) else it },
            ),
        )
    }

    private fun album(id: ObjectId): Album = manifest.albums.firstOrNull { it.id == id } ?: throw AlbumNotFoundException()

    private fun requireItems(ids: Collection<ObjectId>): Set<ObjectId> {
        val wanted = ids.toSet()
        val known = manifest.items.mapTo(HashSet()) { it.id }
        if (!known.containsAll(wanted)) throw ItemNotFoundException()
        return wanted
    }

    // ---- The biometric slot (spec §2.2 layout B) -------------------------------

    /**
     * Turns biometric unlock on: [seal] wraps the VMK with the platform's
     * per-use Keystore AES-GCM key, already authorised by a fingerprint, and
     * the result is written to slot [BiometricSlot.INDEX] by a header-only
     * commit (§7.2). [seal] gets the VMK and the slot's associated data; it
     * must not keep either.
     *
     * Order (P4.7): the platform makes the key and prompts *before* this is
     * called, so a crash can leave a key with no slot, never a slot with no
     * key the app knows about.
     */
    fun enableBiometric(seal: (vmk: SecretBytes, associatedData: ByteArray) -> BiometricSlot.Sealed): Unit = change {
        val associatedData = BiometricSlot.associatedData(vaultId)
        val sealed = keys.useVmk { vmk -> seal(vmk, associatedData) }
        replaceSlot(BiometricSlot.INDEX, BiometricSlot.encode(sealed, random))
    }

    /**
     * Turns biometric unlock off: slot [BiometricSlot.INDEX] becomes 128
     * random bytes, by a header-only commit. The platform deletes its key
     * *after* this returns.
     */
    fun disableBiometric(): Unit = change {
        replaceSlot(BiometricSlot.INDEX, KeySlots.unused(random))
    }

    /**
     * Changes the pattern or PIN (P5.4, spec §2.3): the same VMK, sealed in
     * slot [UNLOCK_SLOT_INDEX] under the unlock key of [newSecret], with the
     * header's own `unlock_salt` and parameters, written by a header-only
     * commit (§7.2). Nothing is re-encrypted, and every other slot is left as
     * it is. Spec §2.3: a copy of the old header still opens with the old
     * pattern; this protects against future access, not a copy already taken.
     *
     * Slow: one Argon2id and one device-key call. [newSecret] is spec §3.2's
     * encoding; the caller still owns it and wipes it.
     *
     * @throws RollbackDetectedException if the header on disk is not the one this vault opened with.
     */
    fun changeUnlockSecret(newSecret: ByteArray, hardwareSecret: HardwareSecret): Unit = change {
        val currentBytes = fs.readBytes(paths.header)
        if (!VaultCrypto.constantTimeEquals(VaultCrypto.hash(currentBytes), headerHash)) throw RollbackDetectedException()
        val header = VaultHeader.decode(currentBytes)
        val parameters = header.unlockParameters
        val unlockKey = UnlockPath.deriveUnlockKey(
            newSecret, vaultId, header.unlockSalt, parameters.opsLimit, parameters.memLimit, hardwareSecret,
        )
        val slot = try {
            keys.useVmk { vmk ->
                KeySlots.seal(
                    unlockKey, vmk, vaultId, UNLOCK_SLOT_INDEX, header.unlockSalt,
                    parameters.opsLimit, parameters.memLimit, random,
                )
            }
        } finally {
            unlockKey.close()
        }
        replaceSlot(UNLOCK_SLOT_INDEX, slot)
    }

    /** Rewrites one slot of the header on disk, which must be the one this vault opened with. */
    private fun replaceSlot(index: Int, slot: ByteArray) {
        val currentBytes = fs.readBytes(paths.header)
        if (!VaultCrypto.constantTimeEquals(VaultCrypto.hash(currentBytes), headerHash)) throw RollbackDetectedException()
        val current = VaultHeader.decode(currentBytes)
        val table = current.slotTable
        slot.copyInto(table, index * KeySlots.SLOT_BYTES)
        val next = VaultHeader(
            current.vaultId, current.unlockSalt, current.recoverySalt,
            current.unlockParameters, current.recoveryParameters, table,
        ).encode()
        commitHeader(next)
    }

    /**
     * Spec §7.2 for `vault.hdr` alone: new header into `tmp/` and fsynced;
     * pending = next; rename and fsync `vault/`; committed = next. The
     * manifest and its generation are untouched — only the header hash in
     * the anchor changes — since a commit changes one file. P5.4's pattern
     * change uses this too.
     */
    private fun commitHeader(headerBytes: ByteArray) {
        val nextHeaderHash = VaultCrypto.hash(headerBytes)
        val nextCommit = Commit(committed.generation, committed.manifestHash, nextHeaderHash)

        fs.writeDurably(paths.tmpHeader, headerBytes)                       // 1
        writeState(VaultStateRecord(committed, pending = nextCommit))        // 2
        fs.rename(paths.tmpHeader, paths.header)                             // 3
        fs.syncDirectory(paths.base)
        writeState(VaultStateRecord(nextCommit, pending = null))             // 4

        committed = nextCommit
        headerHash = nextHeaderHash
        for (path in listOf(paths.header, paths.state, paths.tmp, paths.base)) {
            fs.setModifiedTime(path, VaultPaths.FIXED_MTIME)
        }
    }

    // ---- Read ---------------------------------------------------------------

    /** Opens an item's content. The manifest's size is checked (§5.3 obligation 3). */
    fun openItem(id: ObjectId): OpenedItem {
        ensureUnlocked()
        val entry = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        val source = fs.openRead(paths.blob(id))
        try {
            val reader = whileUnlocked {
                ItemContainerReader.open(source, ItemKind.BLOB, vaultId, id.toByteArray(), keys.fileKey, entry.plaintextSize)
            }
            val opened = OpenedItem(reader, source) { closed -> openItemsGuard.exclusive { openItems.remove(closed) } }
            openItemsGuard.exclusive {
                if (keys.isClosed) {
                    opened.close()
                    throw VaultLockedException()
                }
                openItems.add(opened)
            }
            return opened
        } catch (e: Exception) {
            source.close()
            throw e
        }
    }

    /**
     * An item's thumbnail, decrypted, or null if it has none. The caller owns
     * and wipes the array. No manifest size exists for thumbnails; the single
     * sealed chunk fixes the length (§5.3, clarified in §16).
     */
    fun readThumbnail(id: ObjectId): ByteArray? {
        ensureUnlocked()
        val entry = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        val thumbId = entry.thumbId ?: return null
        return fs.openRead(paths.thumb(thumbId)).use { source ->
            whileUnlocked {
                ItemContainerReader.open(source, ItemKind.THUMBNAIL, vaultId, thumbId.toByteArray(), keys.thumbKey, null)
                    .use { it.readChunk(0) }
            }
        }
    }

    /**
     * A cache of decoded thumbnails for the gallery grid (P4.4). [decode]
     * turns a decrypted thumbnail into what the grid draws; [sizeOf] and
     * [wipe] measure and destroy one. [lock] wipes the keys and then closes
     * every cache made here, waiting for any block still using an entry.
     * Close a cache yourself when the screen that made it goes away.
     */
    fun <T : Any> thumbnails(
        maxBytes: Long,
        sizeOf: (T) -> Long,
        wipe: (T) -> Unit,
        decode: (ByteArray) -> T,
    ): VaultThumbnails<T> = register(maxBytes, sizeOf, wipe) { id ->
        val bytes = readThumbnail(id)
        if (bytes == null) {
            null
        } else {
            var decoded: T? = null
            try {
                decoded = decode(bytes)
                decoded
            } finally {
                if (decoded !== bytes) VaultCrypto.wipe(bytes)
            }
        }
    }

    /**
     * A cache of decoded full items for the photo viewer (P6.3), with the same
     * rules as [thumbnails]: deleting an item drops it, and [lock] wipes every
     * value at once, leased or not. [load] decrypts and decodes one item (it
     * owns and wipes whatever plaintext it makes on the way) or returns null.
     */
    fun <T : Any> decodedItems(
        maxBytes: Long,
        sizeOf: (T) -> Long,
        wipe: (T) -> Unit,
        load: (UnlockedVault, ManifestItem) -> T?,
    ): VaultThumbnails<T> = register(maxBytes, sizeOf, wipe) { id ->
        ensureUnlocked()
        val item = manifest.items.firstOrNull { it.id == id } ?: throw ItemNotFoundException()
        load(this, item)
    }

    private fun <T : Any> register(
        maxBytes: Long,
        sizeOf: (T) -> Long,
        wipe: (T) -> Unit,
        load: (ObjectId) -> T?,
    ): VaultThumbnails<T> {
        ensureUnlocked()
        val cache = VaultThumbnails({ isLocked }, ThumbnailCache(maxBytes, sizeOf, wipe), load) { closed ->
            thumbnailCachesGuard.exclusive { thumbnailCaches.remove(closed) }
        }
        thumbnailCachesGuard.exclusive {
            // Checked under the guard lock() takes, so a cache made while the
            // vault locks is either closed by lock() or refused here.
            if (keys.isClosed) {
                cache.closeForLock()
                throw VaultLockedException()
            }
            thumbnailCaches.add(cache)
        }
        return cache
    }

    /** A cache of the decrypted thumbnail bytes themselves, wiped with [VaultCrypto.wipe]. */
    fun thumbnailBytes(maxBytes: Long = DEFAULT_THUMBNAIL_CACHE_BYTES): VaultThumbnails<ByteArray> =
        thumbnails(maxBytes, sizeOf = { it.size.toLong() }, wipe = VaultCrypto::wipe, decode = { it })

    // ---- Backup (spec §10) ------------------------------------------------------

    /**
     * Writes the whole vault to [sink] as one `.vault` backup file and returns
     * its length in bytes.
     *
     * Nothing is decrypted: the manifest and every container are copied byte
     * for byte, so no plaintext exists during an export. It runs under the
     * change lock, so no item is added or deleted halfway through and the
     * backup is one consistent snapshot; that, and not any key, is why the
     * vault must be unlocked. Before writing a byte it checks that the files
     * on disk are the ones the vault opened with and that every item's
     * containers are present at the right size.
     *
     * The recovery slot is slot [RECOVERY_SLOT_INDEX]: the engine puts it there
     * whenever it creates or restores a vault, and the backup records the index.
     *
     * If writing fails part-way, the caller deletes what it wrote; a cut-off
     * backup also fails [verifyBackup], because its trailer is missing.
     *
     * @param createdAt milliseconds since the epoch, recorded in the backup header.
     * @throws DamagedVaultException if an item's file is missing or the wrong size.
     * @throws RollbackDetectedException if `vault.hdr` or `manifest` changed on disk since unlock.
     */
    fun exportBackup(sink: ByteSink, createdAt: Long): Long = change {
        val headerBytes = fs.readBytes(paths.header)
        val manifestBytes = fs.readBytes(paths.manifest)
        if (!committed.matches(VaultCrypto.hash(manifestBytes), VaultCrypto.hash(headerBytes)) ||
            !VaultCrypto.constantTimeEquals(VaultCrypto.hash(headerBytes), headerHash)
        ) {
            throw RollbackDetectedException()
        }
        for (item in manifest.items) {
            requireContainer(paths.blob(item.id), ItemContainerFormat.containerSize(item.plaintextSize))
            item.thumbId?.let { requireContainer(paths.thumb(it), expectedSize = null) }
        }

        val header = VaultHeader.decode(headerBytes)
        val recoverySlot = header.slotTable.copyOfRange(
            RECOVERY_SLOT_INDEX * KeySlots.SLOT_BYTES,
            (RECOVERY_SLOT_INDEX + 1) * KeySlots.SLOT_BYTES,
        )
        val backupHeader = BackupHeader(
            vaultId = vaultId,
            recoverySlotIndex = RECOVERY_SLOT_INDEX,
            recoverySalt = header.recoverySalt,
            recoveryOpsLimit = header.recoveryParameters.opsLimit,
            recoveryMemLimit = header.recoveryParameters.memLimit,
            createdAt = createdAt,
        )
        val writer = BackupWriter(sink, backupHeader, recoverySlot, manifestBytes)
        for (item in manifest.items) {
            fs.openRead(paths.blob(item.id)).use { writer.writeSection(BackupFormat.TYPE_BLOB, item.id, it) }
            item.thumbId?.let { thumbId ->
                fs.openRead(paths.thumb(thumbId)).use { writer.writeSection(BackupFormat.TYPE_THUMBNAIL, thumbId, it) }
            }
        }
        writer.finish()
    }

    private fun requireContainer(path: String, expectedSize: Long?) {
        if (!fs.exists(path)) throw DamagedVaultException(DamagedVaultException.Part.ITEM, DamagedVaultException.Reason.MISSING)
        val size = fs.size(path)
        if (size < ItemContainerFormat.HEADER_BYTES || (expectedSize != null && size != expectedSize)) {
            throw DamagedVaultException(DamagedVaultException.Part.ITEM, DamagedVaultException.Reason.BAD_LENGTH)
        }
    }

    // ---- Sweep and lock -------------------------------------------------------

    /**
     * The after-unlock half of the §9 sweep: every `.blob` and `.thumb` the
     * manifest does not name is an orphan from an interrupted add or delete.
     * Its wrapped key is destroyed first, as for a delete (§9.1), in case the
     * interrupted delete never got that far. Returns how many were removed.
     */
    fun sweepOrphans(): Int = change {
        val blobs = manifest.items.mapTo(HashSet()) { it.id }
        val thumbs = manifest.items.mapNotNullTo(HashSet()) { it.thumbId }
        var removed = 0
        for ((dir, known) in listOf(paths.files to blobs, paths.thumbs to thumbs)) {
            for (name in fs.list(dir)) {
                val id = VaultPaths.idFromFilename(name) ?: continue
                if (id !in known) {
                    destroy("$dir/$name")
                    removed++
                }
            }
        }
        removed
    }

    /**
     * Wipes every key now (CLAUDE.md rule 2): the vault's five, each open
     * item's content key, and each [ItemDraft]'s (its file is deleted too). Then wipes every thumbnail cache (P4.4). Idempotent.
     * Waits only for a key use in flight and for a thumbnail block in flight.
     */
    fun lock() {
        keys.close()
        val stillOpen = openItemsGuard.exclusive { openItems.toList() }
        for (item in stillOpen) runCatching { item.close() }
        val drafts = openItemsGuard.exclusive { openDrafts.toList().also { openDrafts.clear() } }
        for (draft in drafts) runCatching { draft.dropForLock() }
        val caches = thumbnailCachesGuard.exclusive { thumbnailCaches.toList().also { thumbnailCaches.clear() } }
        for (cache in caches) runCatching { cache.closeForLock() }
    }

    override fun close() = lock()

    // ---- Internals --------------------------------------------------------------

    private fun <R> change(block: () -> R): R = changes.exclusive {
        ensureUnlocked()
        whileUnlocked(block)
    }

    /** A key used after [lock] throws IllegalStateException; report it as locked. */
    private fun <R> whileUnlocked(block: () -> R): R =
        try {
            block()
        } catch (e: IllegalStateException) {
            if (keys.isClosed) throw VaultLockedException()
            throw e
        }

    private fun ensureUnlocked() {
        if (keys.isClosed) throw VaultLockedException()
    }

    /** Writes a whole container into `tmp/`, fsyncs it, renames it into place. Returns its plaintext length. */
    private fun writeContainer(
        kind: ItemKind,
        id: ObjectId,
        tmpPath: String,
        finalPath: String,
        fill: (ItemContainerWriter) -> Unit,
    ): Long {
        val length = try {
            fs.openWrite(tmpPath).use { sink ->
                val length = ItemContainerWriter.create(sink, kind, vaultId, id.toByteArray(), keys.wrappingKeyFor(kind))
                    .use { writer ->
                        fill(writer)
                        writer.finish()
                    }
                sink.sync()
                length
            }
        } catch (e: Exception) {
            // An ordinary failure (a bad source, a lock): tidy up. A real crash
            // runs nothing, and the launch sweep empties tmp/ instead.
            runCatching { fs.delete(tmpPath) }
            throw e
        }
        fs.rename(tmpPath, finalPath)
        fs.setModifiedTime(finalPath, VaultPaths.FIXED_MTIME)
        fs.setModifiedTime(finalPath.substringBeforeLast('/'), VaultPaths.FIXED_MTIME)
        return length
    }

    /**
     * Spec §7.2, all four steps, with `vault/` fsynced after each rename (§9):
     * the pending record must be on storage before the new manifest's name
     * is, and the new manifest's name before the committed record's, or a
     * power cut could leave a pair that matches neither record. After step 4
     * the change is durable, so a delete may then destroy the item's key.
     */
    private fun commit(proposed: Manifest) {
        // P18.1: a vault moves up to the current schema at its next change (§6.3).
        // Never down: a newer app's higher value is kept.
        val next = if (proposed.schemaVersion >= Manifest.SCHEMA_VERSION) proposed else proposed.copy(schemaVersion = Manifest.SCHEMA_VERSION)
        val manifestBytes = ManifestContainer.seal(next, keys.indexKey, vaultId, random)
        val nextCommit = Commit(next.generation, VaultCrypto.hash(manifestBytes), headerHash)

        fs.writeDurably(paths.tmpManifest, manifestBytes)                   // 1. new file into tmp/, fsynced
        writeState(VaultStateRecord(committed, pending = nextCommit))        // 2. pending = next
        fs.rename(paths.tmpManifest, paths.manifest)                         // 3. rename into place
        fs.syncDirectory(paths.base)
        writeState(VaultStateRecord(nextCommit, pending = null))             // 4. committed = next

        committed = nextCommit
        manifest = next
        for (path in listOf(paths.manifest, paths.state, paths.tmp, paths.base)) {
            fs.setModifiedTime(path, VaultPaths.FIXED_MTIME)
        }
    }

    private fun writeState(record: VaultStateRecord) {
        fs.writeDurably(paths.tmpState, VaultStateCodec.seal(record, keys.stateKey, vaultId, random))
        fs.rename(paths.tmpState, paths.state)
        fs.syncDirectory(paths.base)
    }

    /** §9.1: overwrite the wrapped key, fsync, then delete. */
    private fun destroy(path: String) {
        if (!fs.exists(path)) return
        if (fs.size(path) >= ItemContainerFormat.HEADER_BYTES) {
            fs.overwriteDurably(
                path,
                ItemContainerFormat.OFFSET_WRAPPED_CONTENT_KEY.toLong(),
                random(ItemContainerFormat.WRAPPED_CONTENT_KEY_BYTES),
            )
        }
        fs.delete(path)
    }

    companion object {
        /** Where the engine always puts the recovery slot (§2.2's v1 ordering). */
        const val RECOVERY_SLOT_INDEX = 1

        /** The pattern or PIN's slot (spec §2.2): written at creation, by a repair, and by [changeUnlockSecret]. */
        const val UNLOCK_SLOT_INDEX = 0

        /** 16 MiB: at least 256 thumbnails, since each is one 64 KiB chunk at most. */
        const val DEFAULT_THUMBNAIL_CACHE_BYTES = 16L * 1024 * 1024
    }
}
