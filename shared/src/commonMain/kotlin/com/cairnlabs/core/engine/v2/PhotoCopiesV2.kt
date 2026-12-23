package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.LocalRecord

/**
 * P34.6: the platform's half of photo quality. Worker thread. Makes a JPEG
 * of [item] with no metadata: [crop] of the oriented photo, its long side at
 * most [longEdge] (null: as it is), at JPEG [jpegQuality]. The caller wipes
 * the JPEG. Throws when the photo cannot be read or decoded.
 */
fun interface PhotoJpegMaker {
    fun jpeg(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, longEdge: Int?, jpegQuality: Int): EditedPhoto
}

/**
 * P35.26: the photos whose copy at a level was made and not kept, so that they go as they are. A level's answer does not
 * count for another. Any thread: what a reader sees is whole, and it never waits (a lock reads it). Ids only, in memory.
 */
internal class SkippedCopies {
    private val writes = UseGuard()

    @kotlin.concurrent.Volatile
    private var all: Set<Pair<ObjectId, Int>> = emptySet()

    fun has(id: ObjectId, quality: PhotoQuality): Boolean = (id to quality.level) in all

    fun add(id: ObjectId, quality: PhotoQuality): Unit = writes.exclusive { all = all + (id to quality.level) }
}

/**
 * §26.10, P34.6: the owner chose how photos go to Drive. Recorded as one op
 * for the set; nothing happens when this area is not attached to one.
 * Returns false when it was not recorded.
 */
fun UnlockedVaultV2.setDriveQuality(quality: PhotoQuality, nowMs: Long): Boolean = change {
    if (!mayUseDriveSync) return@change false
    val next = LocalRecord.setQuality(manifest, quality.level, nowMs) ?: return@change false
    if (next !== manifest) commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
    true
}

/**
 * §26.10, P34.6: brings this phone's photos to the set's quality before a
 * push. At High or Saver, a photo whose original is on this phone and has no
 * copy at that level gets one: a JPEG sealed as an item container under a
 * random copy id, `files/<copy_id>.blob`, named in its `drive_copy`. At
 * Original, copies this phone made are dropped, so the originals go. A copy
 * that would not be smaller than the original is not kept; that photo goes
 * as it is ([SkippedCopies] remembers it, so it is not tried at every sync).
 *
 * Each copy is made outside the change lock and committed one at a time, at
 * most [limit] per call. P35.26: two threads may be here at once, a sync's and the one that makes copies ahead: they take
 * turns photo by photo ([UnlockedVaultV2.driveCopyGuard]), and look again whether the next one still needs a copy. Returns how many copies changed. [only] (P35.23): no photo but these, for the copies made ahead
 * of a sync.
 */
fun UnlockedVaultV2.makeDriveCopies(
    maker: PhotoJpegMaker,
    nowMs: () -> Long,
    limit: Int = 25,
    only: Set<ObjectId>? = null,
): Int {
    if (!mayUseDriveSync) return 0
    val start = activeSync ?: return 0
    val skipped = driveCopySkipped
    val quality = PhotoQuality.of(start.meta.quality)
    var changed = 0

    if (quality == PhotoQuality.ORIGINAL) {
        // Drop every copy at once: the originals are pushed in their place.
        val had = start.meta.items.filter { it.driveCopy != null }
        val mine = had.filter { m -> manifest.items.any { it.id == m.id } && m.id !in start.contentAbsent && fsForSync.exists(paths.blob(m.id)) }
        if (mine.isEmpty()) return 0
        val gone = change {
            val s = activeSync ?: return@change emptyList()
            val drop = mine.mapNotNull { s.meta.item(it.id)?.takeIf { m -> m.driveCopy != null } }
            if (drop.isEmpty()) return@change emptyList()
            val next = LocalRecord.setCopies(manifest, drop.associate { it.id to ItemMeta(it.id, supersedes = it.supersedes, driveCopy = null) }, nowMs())
            commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
            drop.mapNotNull { it.driveCopy?.id }
        }
        // The local copy files go after the commit; the pieces on Drive stay for phones still reading them.
        val used = blobsInUse()
        for (id in gone) if (paths.blob(id) !in used) runCatching { destroy(paths.blob(id)) }
        return gone.size
    }

    val absent = start.contentAbsent.toHashSet()
    val have = start.meta.items.associateBy { it.id }
    val todo = manifest.items.filter { item ->
        (only == null || item.id in only) && wantsDriveCopy(item, quality, have[item.id]?.driveCopy, item.id in absent, skipped)
    }
    for (item in todo) {
        if (changed >= limit) break
        if (driveCopyGuard.exclusive { makeDriveCopy(maker, item, quality, skipped, nowMs) }) changed++
    }
    return changed
}

/** One photo's copy, under [UnlockedVaultV2.driveCopyGuard]. False if it needs none by now, or the copy is not kept. */
private fun UnlockedVaultV2.makeDriveCopy(maker: PhotoJpegMaker, item: ItemV2, quality: PhotoQuality, skipped: SkippedCopies, nowMs: () -> Long): Boolean {
    ensureUnlocked()
    if (skipped.has(item.id, quality) || activeSync?.meta?.item(item.id)?.driveCopy?.level == quality.level) return false
    if (!fsForSync.exists(paths.blob(item.id))) return false
    val made = try {
        maker.jpeg(this, item, NormRect.FULL, quality.longEdgeFor(item.width.toInt(), item.height.toInt()), quality.jpegQuality)
    } catch (e: Exception) {
        if (e is VaultLockedException) throw e
        skipped.add(item.id, quality)
        return false
    }
    try {
        if (made.jpeg.size.toLong() >= item.plaintextSize) {
            skipped.add(item.id, quality)
            return false
        }
        val copyId = ObjectId.random(random)
        var old: ObjectId? = null
        val kept = change {
            val s = activeSync ?: return@change false
            // The owner may have deleted it, or changed the level, while it was being made.
            if (manifest.items.none { it.id == item.id } || s.meta.quality != quality.level) return@change false
            var at = 0
            val (_, sha) = writeBlob(copyId, ByteSource { into ->
                if (at >= made.jpeg.size) -1 else {
                    val n = minOf(into.size, made.jpeg.size - at)
                    made.jpeg.copyInto(into, 0, at, at + n)
                    at += n
                    n
                }
            })
            VaultCrypto.wipe(sha)
            fsForSync.syncDirectory(paths.files)
            val cur = s.meta.item(item.id)
            val copy = DriveCopy(copyId, quality.level, made.jpeg.size.toLong(), made.width.toLong(), made.height.toLong())
            val next = LocalRecord.setCopies(manifest, mapOf(item.id to ItemMeta(item.id, supersedes = cur?.supersedes, driveCopy = copy)), nowMs())
            commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
            old = cur?.driveCopy?.id
            true
        }
        if (!kept) return false
        // The copy at the old level goes from this phone; its piece on Drive stays for phones still reading it.
        old?.let { if (paths.blob(it) !in blobsInUse()) runCatching { destroy(paths.blob(it)) } }
        return true
    } finally {
        VaultCrypto.wipe(made.jpeg)
        made.thumbnail?.let { VaultCrypto.wipe(it) }
    }
}

/**
 * §26.10: this item with [copy]'s bytes as its content, under [id]: a JPEG of the copy's size, its name ending in
 * `.jpg` when the original was another type, and no `capture_sha256`, which is the original's. Everything else is kept.
 */
internal fun ItemV2.asCopy(id: ObjectId, copy: DriveCopy, linkedIds: List<ObjectId> = this.linkedIds): ItemV2 {
    val jpeg = mimeType.lowercase() in setOf("image/jpeg", "image/jpg")
    val name = when {
        jpeg || originalName.isBlank() -> originalName
        originalName.substringAfterLast('.', "").lowercase() in setOf("heic", "heif", "webp") -> originalName.substringBeforeLast('.') + ".jpg"
        else -> "$originalName.jpg"
    }
    return ItemV2(
        id, thumbId, mediaType, "image/jpeg", copy.plaintextSize, createdAt, addedAt, copy.width, copy.height, durationMs, albumIds,
        modifiedOnImport, deletedAt, favourite, caption, name, null, deleteAfter, linkedIds, marksMs, title,
        preview, noteKind, journalDay, source, pageCount, pendingFold,
    )
}

/**
 * [from] (this vault's index) for a backup that names each item by its own container: a `.vault` file (§15) or the
 * folder's set (§24). An item this phone holds only as its Drive copy goes in as that copy ([withCopies]).
 */
internal fun UnlockedVaultV2.manifestForBackup(from: ManifestV2 = manifest): ManifestV2 =
    from.withCopies(copiesHeld(from))

/** §26.10: the Drive copy of every photo of this index that has one, by the photo's id. */
internal fun ManifestV2.driveCopies(): Map<ObjectId, DriveCopy> =
    sync?.meta?.items.orEmpty().mapNotNull { m -> m.driveCopy?.let { m.id to it } }.toMap()

/** [standIn] for a whole index: one listing of `files/` and no scan per item, since a lock seals with it (rule 5). */
private fun UnlockedVaultV2.copiesHeld(from: ManifestV2): Map<ObjectId, DriveCopy> {
    val s = from.sync ?: return emptyMap()
    if (s.contentAbsent.isEmpty()) return emptyMap()
    val absent = s.contentAbsent.toHashSet()
    val here = fsForSync.list(paths.files).toHashSet()
    fun isHere(id: ObjectId) = paths.blob(id).substringAfterLast('/') in here
    val out = HashMap<ObjectId, DriveCopy>(absent.size * 2)
    for (m in s.meta.items) {
        val copy = m.driveCopy ?: continue
        if (m.id in absent && !isHere(m.id) && isHere(copy.id)) out[m.id] = copy
    }
    return out
}

/**
 * This index with each item of [copies] as that copy, under the copy's id, with links and album covers following.
 * `sync` is left out: it is one phone's place in a set, and a restore makes a new vault that is in none.
 */
internal fun ManifestV2.withCopies(copies: Map<ObjectId, DriveCopy>): ManifestV2 {
    if (copies.isEmpty()) return copy(sync = null)
    fun now(id: ObjectId) = copies[id]?.id ?: id
    return copy(
        items = items.map { item ->
            val links = if (item.linkedIds.any { it in copies }) item.linkedIds.map(::now) else item.linkedIds
            copies[item.id]?.let { item.asCopy(it.id, it, links) } ?: if (links === item.linkedIds) item else item.copy(linkedIds = links)
        },
        albums = albums.map { a -> a.coverItemId?.takeIf { it in copies }?.let { a.copy(coverItemId = now(it)) } ?: a },
        sync = null,
    )
}
