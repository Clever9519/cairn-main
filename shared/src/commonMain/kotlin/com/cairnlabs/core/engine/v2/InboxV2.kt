package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.InboxMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.VaultFileSystem

/** What a capture made while locked knows about itself (§6.2 kind 2 payload). */
data class InboxCapture(
    val mediaType: Long,
    val mimeType: String,
    val source: Long,
    val createdAt: Long,
    val width: Long = 0,
    val height: Long = 0,
    val durationMs: Long = 0,
    val originalName: String = "",
)

/**
 * The locked inbox's writer (spec v2 §14.2): the camera or the share sheet
 * saves into the vault **without unlocking it**. It needs only `vault_id`
 * and `inbox.pub`, both in the clear; what it writes can be read by no one
 * until the area holding the key unlocks. The thumbnail is written first
 * (a placeholder for null), then the item; each in `tmp/` and renamed into
 * `inbox/`. A capture exists once its blob does.
 */
class InboxWriterV2(
    private val fs: VaultFileSystem,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    base: String = PathsV2.LIVE,
) {
    private val paths = PathsV2(base)

    /** A vault exists here (its header does). Reads nothing but that name (P17.2). */
    fun vaultExists(): Boolean = runCatching { fs.exists(paths.header) }.getOrDefault(false)

    /**
     * A capture can be sealed now: a vault exists and `inbox.pub` is 32 bytes (§14.2). Looks only at
     * those two files (P17.2: the locked camera says "Set up the vault first" otherwise). [save] still
     * checks again, since a wipe can come between.
     */
    fun available(): Boolean = runCatching {
        fs.exists(paths.header) && fs.exists(paths.inboxPub) && fs.size(paths.inboxPub) == VaultCrypto.BOX_PUBLIC_KEY_BYTES.toLong()
    }.getOrDefault(false)

    /** How many captures wait in `inbox/`, by the names of its blobs: nothing is read (P17.5 fix round I2). 0 if it cannot be listed. */
    fun waitingBlobs(): Int = runCatching { fs.list(paths.inbox).count { it.endsWith(".blob") } }.getOrDefault(0)

    /**
     * `inbox.pub` as it is now (32 bytes, a copy the caller owns), or null when it is missing or not 32 bytes. Reads that file
     * only. The intruder photo (P17.4 fix round I1) reads it once when it starts and seals to that key later, so an unlock
     * in between cannot send the photo to another area.
     */
    fun currentKey(): ByteArray? = runCatching {
        if (fs.exists(paths.inboxPub)) fs.readBytes(paths.inboxPub).takeIf { it.size == VaultCrypto.BOX_PUBLIC_KEY_BYTES } else null
    }.getOrNull()

    /**
     * @param thumbnail at most 65,520 bytes, or null for a placeholder. The caller wipes it.
     * @param key the 32-byte public key to seal to, from [currentKey] at an earlier time; null reads `inbox.pub` now.
     * @throws InboxUnavailableException if there is no key, `inbox.pub` is missing or it is not 32 bytes: nothing is written.
     */
    fun save(capture: InboxCapture, content: ByteSource, thumbnail: ByteArray?, key: ByteArray? = null): ObjectId {
        thumbnail?.let { require(it.size <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" } }
        val publicKey = key?.copyOf() ?: if (fs.exists(paths.inboxPub)) fs.readBytes(paths.inboxPub) else null
        if (publicKey == null || publicKey.size != VaultCrypto.BOX_PUBLIC_KEY_BYTES) throw InboxUnavailableException()
        val vaultId = HeaderV2.decode(fs.readBytes(paths.header)).vaultId
        // The area is in no chunk's associated data (W-9) and a kind 2 region binds none: any number will do here.
        val context = ContainerContext.Vault(vaultId, 0)

        val thumbId = ObjectId.random(random)
        writeThumbnail(publicKey, context, thumbId, thumbnail)
        val id = ObjectId.random(random)
        val sha = VaultCrypto.streamingSha256()
        // The metadata is sealed in the key region, which is written last (§6.4), so the hash can be in it.
        val buffered = Buffered(content, sha)
        write(ItemKind.BLOB, id, paths.inboxBlob(id)) { tmp ->
            val w = ContainerV2Writer(tmp, ItemKind.BLOB, context, id.toByteArray(), KeyRegionSealer.Inbox(publicKey) {
                InboxMeta(capture.mediaType, capture.source, capture.createdAt, capture.width, capture.height,
                    capture.durationMs, thumbId, buffered.digest, capture.mimeType, capture.originalName)
            }, random)
            try {
                val chunk = ByteArray(ContainerV2.CHUNK_SIZE)
                try {
                    while (true) {
                        val n = buffered.read(chunk)
                        if (n < 0) break
                        w.write(chunk, 0, n)
                    }
                } finally {
                    VaultCrypto.wipe(chunk)
                }
                buffered.finish()
                w.finish()
            } finally {
                w.close()
            }
        }
        fs.syncDirectory(paths.inbox)
        return id
    }

    /**
     * P23.4: a capture whose content is written while it is being made, a sound recording from the locked recorder
     * ([InboxDraftV2]). Reads `inbox.pub` (or takes [key]) and `vault_id` now, and opens the blob in `tmp/`; nothing
     * reaches `inbox/` until [InboxDraftV2.commit].
     *
     * @param key the 32-byte public key to seal to, from [currentKey] at an earlier time; null reads `inbox.pub` now.
     * @throws InboxUnavailableException if there is no key, `inbox.pub` is missing or it is not 32 bytes: nothing is written.
     */
    fun begin(key: ByteArray? = null): InboxDraftV2 {
        val publicKey = key?.copyOf() ?: if (fs.exists(paths.inboxPub)) fs.readBytes(paths.inboxPub) else null
        if (publicKey == null || publicKey.size != VaultCrypto.BOX_PUBLIC_KEY_BYTES) throw InboxUnavailableException()
        val vaultId = HeaderV2.decode(fs.readBytes(paths.header)).vaultId
        // As in save(): the area is in no chunk's associated data (W-9) and a kind 2 region binds none.
        return InboxDraftV2.open(this, fs, paths, publicKey, ContainerContext.Vault(vaultId, 0), random)
    }

    /** §14.2: the thumbnail container (a placeholder for null), sealed to [publicKey], written in `tmp/` and renamed into `inbox/`. */
    internal fun writeThumbnail(publicKey: ByteArray, context: ContainerContext.Vault, thumbId: ObjectId, thumbnail: ByteArray?) {
        write(ItemKind.THUMBNAIL, thumbId, paths.inboxThumb(thumbId)) { tmp ->
            ContainerV2Writer(tmp, ItemKind.THUMBNAIL, context, thumbId.toByteArray(), KeyRegionSealer.Inbox(publicKey, null), random).apply {
                try {
                    thumbnail?.let { write(it) }
                    finish()
                } finally {
                    close()
                }
            }
        }
    }

    private fun write(kind: ItemKind, id: ObjectId, finalPath: String, fill: (com.cairnlabs.core.io.FileSink) -> Unit) {
        val tmp = if (kind == ItemKind.BLOB) paths.tmpBlob(id) else paths.tmpThumb(id)
        try {
            fs.openWrite(tmp).use { sink ->
                fill(sink)
                sink.sync()
            }
        } catch (e: Throwable) {
            runCatching { fs.delete(tmp) }
            throw e
        }
        fs.rename(tmp, finalPath)
        fs.syncDirectory(paths.inbox)
        fs.setModifiedTime(finalPath, PathsV2.FIXED_MTIME)
    }

    /** Hashes what it reads; the digest is ready once the source is drained. */
    private class Buffered(private val source: ByteSource, private val sha: VaultCrypto.StreamingSha256) {
        var digest: ByteArray = ByteArray(32)
            private set

        fun read(into: ByteArray): Int {
            val n = source.read(into)
            if (n > 0) sha.update(into, 0, n)
            return n
        }

        fun finish() {
            digest = sha.finish()
        }
    }
}

/** A capture could not be saved while locked: `inbox.pub` is missing or wrong (§14.2). Nothing was written. */
class InboxUnavailableException internal constructor() :
    Exception("This can't be saved while the vault is locked. Unlock it first.")

/**
 * Fold-in (spec v2 §14.4), run at every unlock by [UnlockedVaultV2]: finish
 * any fold a crash cut short, fold every waiting capture this area can open
 * (its own, and a parent's decoys'), then empty `inbox/`.
 */
internal class FoldIn(private val vault: UnlockedVaultV2, private val fs: VaultFileSystem) {
    private val paths = vault.paths

    fun run() {
        finishPending()
        foldWaiting()
        emptyInbox()
    }

    /**
     * §14.4 step 2.2 onwards for every entry that still holds `pending_fold`.
     *
     * **A capture another area took in first is let go** (clarification after
     * the freeze, found by the vectors): between this area's commit and its
     * rewrap, another area holding the sealing key (the decoy, for a capture
     * sealed to it) may unlock and fold the same file. If the file no longer
     * opens as kind 2 under a key this area holds, nor as kind 1 under its own,
     * the entry is dropped and the file left alone, so a capture ends in
     * exactly one area and nobody's key region is overwritten.
     */
    private fun finishPending() {
        val pending = vault.manifest.items.filter { it.pendingFold != null }
        if (pending.isEmpty()) return
        val pairs = pairs()
        val lost = mutableSetOf<ObjectId>()
        try {
            for (item in pending) {
                if (stillOurs(item, pairs)) rewrapAndMove(item) else lost += item.id
            }
        } finally {
            for (p in pairs) if (p !== vault.keys.inbox) p.close()
        }
        vault.commitIndex(vault.manifest.copy(
            generation = vault.manifest.generation + 1,
            items = vault.manifest.items.filter { it.id !in lost }.map { if (it.pendingFold != null) it.copy(pendingFold = null) else it },
        ))
        // P17.2, plan E7: a fold a crash cut short is still news to the owner, who never saw it.
        // P17.5 (E7, DECISIONS P17.2 29): the card counts only items Photos or Files show, never the hidden history.
        vault.foldedIn += pending.count { it.id !in lost && !it.isHistoryItem }
        vault.foldedInIds += pending.map { it.id }.filter { it !in lost }
    }

    private fun stillOurs(item: ItemV2, pairs: List<VaultCrypto.BoxKeyPair>): Boolean {
        val path = listOf(paths.inboxBlob(item.id), paths.blob(item.id)).firstOrNull { fs.exists(it) } ?: return false
        if (vault.opensAsKind1(path, ItemKind.BLOB, item.id)) return true
        val region = vault.keyRegionOf(path) ?: return false
        return pairs.any { pair ->
            try {
                ContainerV2.openKeyRegion(region, KeyRegionOpener.Inbox(pair), ItemKind.BLOB, ContainerContext.Vault(vault.vaultId, vault.area), item.id.toByteArray()).close()
                true
            } catch (e: VaultTamperedException) {
                false
            }
        }
    }

    private fun rewrapAndMove(item: ItemV2) {
        val fold = item.pendingFold!!.copyToUnmanagedByteArray()
        try {
            move(ItemKind.BLOB, item.id, fold, 0)
            move(ItemKind.THUMBNAIL, item.thumbId, fold, 40)
        } finally {
            VaultCrypto.wipe(fold)
        }
        fs.syncDirectory(paths.files)
        fs.syncDirectory(paths.thumbs)
        fs.syncDirectory(paths.inbox)
    }

    /** Rewraps one container under the area's own key (unless its key is all zeros: already the area's) and moves it out of `inbox/`. */
    private fun move(kind: ItemKind, id: ObjectId, fold: ByteArray, at: Int) {
        val inboxPath = if (kind == ItemKind.BLOB) paths.inboxBlob(id) else paths.inboxThumb(id)
        val finalPath = if (kind == ItemKind.BLOB) paths.blob(id) else paths.thumb(id)
        val path = if (fs.exists(inboxPath)) inboxPath else finalPath
        if (!fs.exists(path)) return // already moved and renamed by an earlier, cut-short run
        val key = fold.copyOfRange(at, at + 32)
        if (key.any { it != 0.toByte() }) {
            val contentKey = SecretBytes.adopt(key)
            try {
                val region = ContainerV2.sealKeyRegion(
                    KeyRegionSealer.Wrapped(vault.keys.wrappingKeyFor(kind)), kind,
                    ContainerContext.Vault(vault.vaultId, vault.area), id.toByteArray(),
                    contentKey, VaultCrypto.readU64(fold, at + 32), vault.random,
                )
                fs.overwriteDurably(path, ContainerV2.OFFSET_KEY_REGION.toLong(), region)
            } finally {
                contentKey.close()
            }
        } else {
            VaultCrypto.wipe(key)
        }
        if (path == inboxPath) {
            fs.rename(inboxPath, finalPath)
            fs.setModifiedTime(finalPath, PathsV2.FIXED_MTIME)
        }
    }

    /** Every key pair this area may fold with: its own, then its decoys', then theirs (§14.4 step 1). */
    private fun pairs(): List<VaultCrypto.BoxKeyPair> {
        val out = mutableListOf(vault.keys.inbox)
        val index = IndexFileV2.parse(fs.readBytes(paths.index))
        fun walk(children: List<com.cairnlabs.core.format.v2.ChildArea>, depth: Int) {
            if (depth > 2) return
            for (child in children) {
                out += AreaKeys.inboxPairOf(child.vmk)
                val indexKey = VaultCrypto.deriveSubKey(child.vmk, VaultCrypto.SubKey.INDEX)
                try {
                    IndexFileV2.openRecord(index.record(child.area), child.area, indexKey, vault.vaultId).use { walk(it.manifest.children, depth + 1) }
                } catch (e: VaultTamperedException) {
                    // A child whose index does not open has nothing to give.
                } finally {
                    indexKey.close()
                }
            }
        }
        walk(vault.manifest.children, 1)
        return out
    }

    private class Found(val path: String, val id: ObjectId, val pair: VaultCrypto.BoxKeyPair, val region: com.cairnlabs.core.format.v2.OpenedKeyRegion)

    /** §14.4 steps 1 and 2: find, then one commit with `pending_fold`, then rewrap and move, then one commit without. */
    private fun foldWaiting() {
        val pairs = pairs()
        val own = pairs.first()
        try {
            val named = vault.manifest.items.flatMap { listOf(it.id, it.thumbId) }.toHashSet()
            vault.manifest.smart?.shards?.forEach { named += it.id } // §27.4: listed, so not a capture
            val found = mutableListOf<Found>()
            val candidates = fs.list(paths.inbox).filter { it.endsWith(".blob") }.map { "${paths.inbox}/$it" } +
                fs.list(paths.files).filter { it.endsWith(".blob") }.map { "${paths.files}/$it" }
            for (path in candidates) {
                val id = vault.idFromName(path.substringAfterLast('/'), ItemKind.BLOB) ?: continue
                if (id in named) continue
                val region = vault.keyRegionOf(path) ?: continue
                for (pair in pairs) {
                    try {
                        val opened = ContainerV2.openKeyRegion(region, KeyRegionOpener.Inbox(pair), ItemKind.BLOB, ContainerContext.Vault(vault.vaultId, vault.area), id.toByteArray())
                        found += Found(path, id, pair, opened)
                        break
                    } catch (e: VaultTamperedException) {
                        // Not sealed to this key.
                    }
                }
            }
            if (found.isNotEmpty()) {
                val entries = found.map { f -> entryFor(f) }
                vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, items = vault.manifest.items + entries))
                for (entry in entries) rewrapAndMove(entry)
                vault.commitIndex(vault.manifest.copy(
                    generation = vault.manifest.generation + 1,
                    items = vault.manifest.items.map { if (it.pendingFold != null) it.copy(pendingFold = null) else it },
                ))
                found.forEach { it.region.close() }
                // P17.2, plan E7: Photos says how many came in while locked.
                // P17.5: wrong-guess events are not "added while locked" (they are hidden, spec §23).
                vault.foldedIn += entries.count { !it.isHistoryItem }
                vault.foldedInIds += found.map { it.id }
            }
            dropOrphanThumbnails(pairs)
        } finally {
            for (p in pairs) if (p !== own) p.close()
        }
    }

    /** The index entry for a waiting capture, from its kind 2 payload, with both keys in `pending_fold`. */
    private fun entryFor(f: Found): ItemV2 {
        val meta = f.region.meta!!
        val thumbFold = ByteArray(40)
        var thumbId = meta.thumbId
        val thumbPath = listOf(paths.inboxThumb(thumbId), paths.thumb(thumbId)).firstOrNull { fs.exists(it) }
        val thumbRegion = thumbPath?.let { vault.keyRegionOf(it) }?.let { r ->
            try {
                ContainerV2.openKeyRegion(r, KeyRegionOpener.Inbox(f.pair), ItemKind.THUMBNAIL, ContainerContext.Vault(vault.vaultId, vault.area), thumbId.toByteArray())
            } catch (e: VaultTamperedException) {
                null
            }
        }
        if (thumbRegion != null) {
            thumbRegion.contentKey.use { it.copyInto(thumbFold, 0) }
            VaultCrypto.u64(thumbRegion.trueLength).copyInto(thumbFold, 32)
            thumbRegion.close()
        } else {
            // §14.4: a blob whose thumbnail is missing gets a placeholder, already the area's own (a zero key in pending_fold).
            thumbId = ObjectId.random(vault.random)
            vault.writeContainer(ItemKind.THUMBNAIL, thumbId, paths.tmpThumb(thumbId), paths.thumb(thumbId)) { }
            fs.syncDirectory(paths.thumbs)
        }
        val fold = ByteArray(ItemV2.PENDING_FOLD_BYTES)
        f.region.contentKey.use { it.copyInto(fold, 0) }
        VaultCrypto.u64(f.region.trueLength).copyInto(fold, 32)
        thumbFold.copyInto(fold, 40)
        VaultCrypto.wipe(thumbFold)
        return ItemV2(
            id = f.id, thumbId = thumbId, mediaType = meta.mediaType, mimeType = meta.mimeType,
            plaintextSize = f.region.trueLength, createdAt = meta.createdAt, addedAt = meta.createdAt,
            width = meta.width, height = meta.height, durationMs = meta.durationMs,
            originalName = meta.originalName, captureSha256 = meta.captureSha256, source = meta.source,
            pendingFold = SecretBytes.adopt(fold),
        )
    }

    /** §12 rule 3: a kind 2 thumbnail this area can open that no capture names is an orphan of a capture cut short. */
    private fun dropOrphanThumbnails(pairs: List<VaultCrypto.BoxKeyPair>) {
        val named = vault.manifest.items.mapTo(HashSet()) { it.thumbId }
        // Every capture this area could open has been folded by now, so a thumbnail sealed to one of its keys that no entry names has lost its blob.
        for (dir in listOf(paths.thumbs, paths.inbox)) {
            for (name in fs.list(dir).filter { it.endsWith(".thumb") }) {
                val id = vault.idFromName(name, ItemKind.THUMBNAIL) ?: continue
                if (id in named) continue
                val region = vault.keyRegionOf("$dir/$name") ?: continue
                val mine = pairs.any { pair ->
                    try {
                        ContainerV2.openKeyRegion(region, KeyRegionOpener.Inbox(pair), ItemKind.THUMBNAIL, ContainerContext.Vault(vault.vaultId, vault.area), id.toByteArray()).close()
                        true
                    } catch (e: VaultTamperedException) {
                        false
                    }
                }
                if (mine) vault.destroy("$dir/$name")
            }
        }
    }

    /** §14.4 step 3: whatever is left opens under no key this area holds; it moves, as it is, out of `inbox/`. */
    private fun emptyInbox() {
        val left = fs.list(paths.inbox)
        if (left.isEmpty()) return
        for (name in left) {
            val to = when {
                name.endsWith(".blob") -> "${paths.files}/$name"
                name.endsWith(".thumb") -> "${paths.thumbs}/$name"
                else -> null
            }
            if (to == null) fs.delete("${paths.inbox}/$name") else fs.rename("${paths.inbox}/$name", to)
        }
        fs.syncDirectory(paths.inbox)
        fs.syncDirectory(paths.files)
        fs.syncDirectory(paths.thumbs)
    }
}
