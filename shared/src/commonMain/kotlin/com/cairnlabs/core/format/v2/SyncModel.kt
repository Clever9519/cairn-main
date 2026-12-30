package com.cairnlabs.core.format.v2

import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId

/**
 * The key-free sync data of §26 (P34): what a device keeps in its own index
 * ([SyncState], manifest field 18) and what devices exchange in records
 * ([SyncMeta], [SyncOp] and the rest). Nothing here is key material: a
 * snapshot or a change can hold no VMK, no fold key and no recovery words.
 *
 * Clocks are §26.6 hybrid logical clocks, `(ms << 16) | counter`, compared
 * as numbers and then by `device_id`; see [com.cairnlabs.core.sync.Hlc].
 */

/** `Mark` (§26.5): a device and a change number. */
data class SyncMark(val deviceId: ObjectId, val upto: Long) {
    init { require(upto >= 0) { "upto is a u64" } }
}

/** `FieldClock` (§26.5): the clock of one Item or AreaSettings field. */
/**
 * `Removal` (§26.5, §26.9): a piece on Drive that one of this device's purges
 * left unused. [n] is the change record that carried the purge; [thumb]
 * says `.thumb`, else `.blob` (an item's file or its photo copy).
 */
data class Removal(val n: Long, val pieceId: ObjectId, val thumb: Boolean) {
    val name: String get() = pieceId.toHex() + if (thumb) ".thumb" else ".blob"
}

data class FieldClock(val field: Int, val clock: Long)

/** `AlbumClock` (§26.5): one (item, album) pair. [removed] true = the item is out of the album at [clock]. */
data class AlbumClock(val albumId: ObjectId, val clock: Long, val removed: Boolean)

/** `Tombstone` (§26.5): an item purged at [clock], kept 180 days from [at] (ms), when a device learned of it (§26.8). */
data class Tombstone(val id: ObjectId, val clock: Long, val at: Long)

/**
 * `DriveCopy` (§26.10): the photo copy Drive holds in place of the original. [format] (field 6, §26.10.1): [JPEG], or
 * [AVIF] for a Saver copy made when every phone of the set reads AVIF copies.
 */
data class DriveCopy(val id: ObjectId, val level: Int, val plaintextSize: Long, val width: Long, val height: Long, val format: Int = JPEG) {
    init {
        require(level == SyncMeta.QUALITY_HIGH || level == SyncMeta.QUALITY_SAVER) { "a copy is High quality or Saver" }
        require(format == JPEG || (format == AVIF && level == SyncMeta.QUALITY_SAVER)) { "an AVIF copy is a Saver copy" }
    }

    val isAvif: Boolean get() = format == AVIF

    companion object {
        const val JPEG = 1
        const val AVIF = 2
    }
}

/** `ItemMeta` (§26.5). A field with no [clocks] entry counts as clock 0 (§26.8). */
data class ItemMeta(
    val id: ObjectId,
    val clocks: List<FieldClock> = emptyList(),
    val albumClocks: List<AlbumClock> = emptyList(),
    val supersedes: ObjectId? = null,
    val driveCopy: DriveCopy? = null,
) {
    fun clockOf(field: Int): Long = clocks.firstOrNull { it.field == field }?.clock ?: 0L
    fun albumClockOf(albumId: ObjectId): AlbumClock? = albumClocks.firstOrNull { it.albumId == albumId }
}

/** `AlbumMeta` (§26.5): [removed] is the clock of a removal, 0 = present. */
data class AlbumMeta(val albumId: ObjectId, val clock: Long, val removed: Long = 0)

/** `SyncMeta` (§26.5): shared, in every snapshot and in this device's [SyncState]. */
data class SyncMeta(
    val items: List<ItemMeta> = emptyList(),
    val purged: List<Tombstone> = emptyList(),
    val albums: List<AlbumMeta> = emptyList(),
    val settingsClocks: List<FieldClock> = emptyList(),
    val backupQuality: Int = QUALITY_ORIGINAL,
    val backupQualityClock: Long = 0,
) {
    /** Asked of every item of a vault in many places. Memory only; the first entry of an id counts. */
    private val byItem: Map<ObjectId, ItemMeta> by lazy { HashMap<ObjectId, ItemMeta>(items.size * 2).also { all -> for (m in items) if (m.id !in all) all[m.id] = m } }

    fun item(id: ObjectId): ItemMeta? = byItem[id]
    fun album(id: ObjectId): AlbumMeta? = albums.firstOrNull { it.albumId == id }
    fun tombstone(id: ObjectId): Tombstone? = purged.firstOrNull { it.id == id }
    private val byPurged: Set<ObjectId> by lazy { purged.mapTo(HashSet()) { it.id } }

    /** Whether a phone deleted [id] for good once: the item may be back since (§26.8). Asked of every photo in many places. */
    fun isPurged(id: ObjectId): Boolean = id in byPurged
    fun settingsClockOf(field: Int): Long = settingsClocks.firstOrNull { it.field == field }?.clock ?: 0L

    /** §26.10.1: a record or index that holds this has an AVIF copy, so an older app must not read it. */
    val hasAvifCopy: Boolean get() = items.any { it.driveCopy?.isAvif == true }

    /** 0 and 1 both mean Original (§26.5). */
    val quality: Int get() = if (backupQuality == QUALITY_HIGH || backupQuality == QUALITY_SAVER) backupQuality else QUALITY_ORIGINAL

    companion object {
        const val QUALITY_ORIGINAL = 1
        const val QUALITY_HIGH = 2
        const val QUALITY_SAVER = 3
    }
}

/**
 * `SyncState` (§26.5): this device's place in a v2 set. Sealed with the rest
 * of the index; key-free. [heldDeletes] and [pending] are encoded
 * `SyncChange` messages ([SyncChange]).
 */
class SyncState(
    val deviceId: ObjectId,
    val setId: ObjectId,
    val nextN: Long = 1,
    val seen: List<SyncMark> = emptyList(),
    val revoked: List<SyncMark> = emptyList(),
    val heldDeletes: SyncChange? = null,
    val clock: Long = 0,
    val meta: SyncMeta = SyncMeta(),
    val contentAbsent: List<ObjectId> = emptyList(),
    val pending: SyncChange? = null,
    /** §26.9: pieces this device's own purges made unused, each with the change number that carried the purge. */
    val removals: List<Removal> = emptyList(),
    /**
     * §26.5: the clock from which on a photo copy was compared with Drive's fingerprint before its file left this phone. A
     * copy with an older clock never was. 0: none was yet.
     */
    val copiesCheckedFrom: Long = 0,
    /**
     * §26.10.1: every other device of the set said, in its `info` at this device's last read, that it reads AVIF copies,
     * so a new Saver copy may be one. False until a read shows it, and again whenever one does not.
     */
    val avifCopies: Boolean = false,
    /**
     * §26.8: the index was lost, and the first merge since did not hear everything, for a record could not be read. Until a merge does, every delete waits for
     * the owner, who may have been asked about it before. Kept as a mark for this very device in the `seen` of the index, never in [seen].
     */
    val asksFirst: Boolean = false,
) {
    init { require(nextN >= 1) { "change numbers start at 1" } }

    /**
     * Another phone revoked this one (§26.7): it is in no set, but what it knows stays, above all [meta], which names
     * the Drive copies some photos are read from. Kept as a mark for this very device in [revoked].
     */
    val takenOver: Boolean get() = revokedAfter(deviceId) != null

    /** [takenOver], and the owner has not read the notice yet. */
    val takenOverUnread: Boolean get() = revokedAfter(deviceId) == 0L

    /**
     * This state once this device was revoked: nothing more to send. [read]: the owner saw the notice. [heldDeletes] stay: no one has
     * answered for them, and once this phone joins again it reads the same deletes from the start, when they may no longer be many.
     */
    fun asTakenOver(read: Boolean): SyncState = copy(
        revoked = revoked.filter { it.deviceId != deviceId } + SyncMark(deviceId, if (read) 1 else 0),
        pending = null, removals = emptyList(),
    )

    fun seenFrom(device: ObjectId): Long = seen.firstOrNull { it.deviceId == device }?.upto ?: 0L
    fun revokedAfter(device: ObjectId): Long? = revoked.firstOrNull { it.deviceId == device }?.upto

    /**
     * §26.12: this phone joined with "use only this phone", and what it marked as [revoked] then is not known to be removed on the set yet. Only the index that
     * the join itself wrote says so: this phone has no change number behind it, and the first thing it does on the set is to remove them, which uses one. A join
     * that has nobody to remove but knows of a removal starts one number higher. Those that were removed before the join may be among them, which costs nothing:
     * the set says so already.
     */
    val removalsOwed: List<SyncMark> get() = if (nextN == 1L && copiesCheckedFrom == 0L) revoked.filter { it.deviceId != deviceId } else emptyList()

    /**
     * This state where what it knows of removals is owed to nobody: they were made on another account, or before this phone joined, and the owner is asked about those
     * (§26.7). One number higher where they would look owed ([removalsOwed]), as for a join that has nobody to remove.
     */
    fun owingNothing(): SyncState = if (removalsOwed.isEmpty()) this else copy(nextN = nextN + 1)

    /** No sync of this phone got as far as its merge. One that knew of removals before it came to the set starts at 2 ([owingNothing]), and is as new as any. */
    val isNew: Boolean get() = seen.isEmpty() && copiesCheckedFrom == 0L && (nextN == 1L || nextN == 2L && revoked.any { it.deviceId != deviceId })

    /** This state, made of [before] by dropping a mark: where the last one goes, what was new starts at 1 like any other, or it would read as one that has synced. */
    fun asNewAs(before: SyncState): SyncState = if (before.isNew && !isNew) copy(nextN = 1) else this

    fun copy(
        nextN: Long = this.nextN,
        seen: List<SyncMark> = this.seen,
        revoked: List<SyncMark> = this.revoked,
        heldDeletes: SyncChange? = this.heldDeletes,
        clock: Long = this.clock,
        meta: SyncMeta = this.meta,
        contentAbsent: List<ObjectId> = this.contentAbsent,
        pending: SyncChange? = this.pending,
        removals: List<Removal> = this.removals,
        copiesCheckedFrom: Long = this.copiesCheckedFrom,
        avifCopies: Boolean = this.avifCopies,
        asksFirst: Boolean = this.asksFirst,
    ) = SyncState(deviceId, setId, nextN, seen, revoked, heldDeletes, clock, meta, contentAbsent, pending, removals, copiesCheckedFrom, avifCopies, asksFirst)

    override fun equals(other: Any?): Boolean = other is SyncState && deviceId == other.deviceId && setId == other.setId &&
        nextN == other.nextN && seen == other.seen && revoked == other.revoked && heldDeletes == other.heldDeletes &&
        clock == other.clock && meta == other.meta && contentAbsent == other.contentAbsent && pending == other.pending &&
        removals == other.removals && copiesCheckedFrom == other.copiesCheckedFrom && avifCopies == other.avifCopies && asksFirst == other.asksFirst

    override fun hashCode(): Int = deviceId.hashCode() * 31 + nextN.hashCode()
}

/**
 * One `SyncOp` (§26.4). Exactly the fields its [kind] uses are set:
 *
 * | kind | uses |
 * |---:|---|
 * | 1 put item | [item], [clock] |
 * | 2 set fields | [item] (the new values), [fields], [clock] |
 * | 3 purge | [itemId], [clock] |
 * | 4 put album | [album], [clock] |
 * | 5 remove album | [albumId], [clock] |
 * | 6 album add, 7 album remove | [itemId], [albumId], [clock] |
 * | 8 settings | [settings], [fields], [clock] |
 * | 9 backup quality | [quality], [clock] |
 *
 * On the wire, kinds 2 and 8 with several fields are written as one op per
 * field (§26.4); [fields] collects them back when read. [item] never holds
 * `pending_fold`.
 */
class SyncOp private constructor(
    val kind: Int,
    val clock: Long,
    val item: ItemV2? = null,
    val itemId: ObjectId? = null,
    val album: Album? = null,
    val albumId: ObjectId? = null,
    val settings: AreaSettings? = null,
    val fields: List<Int> = emptyList(),
    /** Kind 1 only: the item's `supersedes` and `drive_copy` (§26.4 field 9); its clocks are not used. */
    val meta: ItemMeta? = null,
    /** Kind 9 only: the new `backup_quality` (§26.4 field 10). */
    val quality: Int = 0,
) {
    init {
        require(clock > 0) { "an op has a clock" }
        require(item?.pendingFold == null) { "no fold key goes into a change" }
        require(meta == null || (kind == PUT_ITEM && meta.id == item?.id)) { "item meta rides only with a put item of that item" }
    }

    /** The item an op concerns, whatever its kind; null for album and settings ops. */
    val targetItem: ObjectId? get() = item?.id ?: itemId

    override fun equals(other: Any?): Boolean = other is SyncOp && kind == other.kind && clock == other.clock &&
        targetItem == other.targetItem && album == other.album && albumId == other.albumId && fields == other.fields &&
        (item == null) == (other.item == null) && (settings == null) == (other.settings == null) &&
        meta?.supersedes == other.meta?.supersedes && meta?.driveCopy == other.meta?.driveCopy && quality == other.quality

    override fun hashCode(): Int = kind * 31 + clock.hashCode()

    override fun toString(): String = "SyncOp(kind=$kind, clock=$clock, item=$targetItem, album=${album?.id ?: albumId}, fields=$fields)"

    companion object {
        const val PUT_ITEM = 1
        const val SET_FIELDS = 2
        const val PURGE = 3
        const val PUT_ALBUM = 4
        const val REMOVE_ALBUM = 5
        const val ALBUM_ADD = 6
        const val ALBUM_REMOVE = 7
        const val SETTINGS = 8
        const val QUALITY = 9

        /** [meta] carries only `supersedes` and `drive_copy`; null when the item has neither. */
        fun putItem(item: ItemV2, clock: Long, meta: ItemMeta? = null) = SyncOp(
            PUT_ITEM, clock, item = item,
            meta = meta?.takeIf { it.supersedes != null || it.driveCopy != null }?.let { ItemMeta(it.id, supersedes = it.supersedes, driveCopy = it.driveCopy) },
        )
        fun setFields(item: ItemV2, fields: List<Int>, clock: Long): SyncOp {
            require(fields.isNotEmpty() && fields.all { it in ItemFields.MUTABLE }) { "only mutable Item fields are set" }
            return SyncOp(SET_FIELDS, clock, item = item, fields = fields.distinct().sorted())
        }
        fun purge(itemId: ObjectId, clock: Long) = SyncOp(PURGE, clock, itemId = itemId)
        fun putAlbum(album: Album, clock: Long) = SyncOp(PUT_ALBUM, clock, album = album)
        fun removeAlbum(albumId: ObjectId, clock: Long) = SyncOp(REMOVE_ALBUM, clock, albumId = albumId)
        fun albumAdd(itemId: ObjectId, albumId: ObjectId, clock: Long) = SyncOp(ALBUM_ADD, clock, itemId = itemId, albumId = albumId)
        fun albumRemove(itemId: ObjectId, albumId: ObjectId, clock: Long) = SyncOp(ALBUM_REMOVE, clock, itemId = itemId, albumId = albumId)
        fun settings(settings: AreaSettings, fields: List<Int>, clock: Long): SyncOp {
            require(fields.isNotEmpty() && fields.all { it in SettingsFields.ALL }) { "AreaSettings fields only" }
            return SyncOp(SETTINGS, clock, settings = settings, fields = fields.distinct().sorted())
        }
        fun quality(level: Int, clock: Long): SyncOp {
            require(level in SyncMeta.QUALITY_ORIGINAL..SyncMeta.QUALITY_SAVER) { "quality is 1, 2 or 3" }
            return SyncOp(QUALITY, clock, quality = level)
        }
    }
}

/** `SyncChange` (§26.4): the ops of one commit, in order. */
data class SyncChange(val ops: List<SyncOp>) {
    /** §26.10.1: an op names an AVIF copy, so the record is for readers of version 2. */
    val hasAvifCopy: Boolean get() = ops.any { it.meta?.driveCopy?.isAvif == true }
}

/** `SyncDevice` (§26.4). */
data class SyncDevice(
    val name: String,
    val platform: Int,
    val joinedAt: Long,
    val lastSeen: Long,
    val headGeneration: Long = 0,
    /** §26.14: this phone's app keeps to the rules for items that are only in the backup. False in every older app's `info`. */
    val knowsBackupOnly: Boolean = false,
    /** §26.14: how many items this phone has only in this set. Above 0, no other phone may delete the set. */
    val reliesOn: Long = 0,
    /** §26.14: this phone is about to delete the set, since this time (ms). 0: it is not. */
    val deletingAt: Long = 0,
    /** Field 6 (§26.10.1): this device reads AVIF photo copies. Absent, from an older app: it does not. */
    val readsAvif: Boolean = false,
) {
    init { require(reliesOn in 0..ItemV2.UINT32_MAX) { "relies_on is a uint32" } }

    companion object {
        const val ANDROID = 1
        const val IPHONE = 2
    }
}

/** `SyncRevoke` (§26.4). */
data class SyncRevoke(val deviceId: ObjectId, val afterN: Long, val at: Long, val reason: Int) {
    companion object {
        const val REPLACED_BY_RESTORE = 1
        const val REMOVED = 2
    }
}

/** `SyncSnapshot` (§26.4), opened: the shared part of a device's index and its [meta]. */
class SyncSnapshot(val manifest: ManifestV2, val meta: SyncMeta) : AutoCloseable {
    override fun close() = manifest.close()
}

/**
 * Item field numbers (§8.3, schema 7) as §26.8 merges them. [MUTABLE] fields
 * change through `set fields` and are merged one by one; the rest are fixed
 * when the item is made (a changed photo or note is a new item with a new id),
 * and `album_ids` (11) is merged per pair instead.
 */
object ItemFields {
    const val ID = 1
    const val THUMB_ID = 2
    const val MEDIA_TYPE = 3
    const val MIME_TYPE = 4
    const val PLAINTEXT_SIZE = 5
    const val CREATED_AT = 6
    const val ADDED_AT = 7
    const val WIDTH = 8
    const val HEIGHT = 9
    const val DURATION_MS = 10
    const val ALBUM_IDS = 11
    const val MODIFIED_ON_IMPORT = 12
    const val DELETED_AT = 13
    const val FAVOURITE = 14
    const val CAPTION = 15
    const val ORIGINAL_NAME = 16
    const val CAPTURE_SHA256 = 17
    const val DELETE_AFTER = 18
    const val LINKED_IDS = 19
    const val MARKS_MS = 20
    const val TITLE = 21
    const val PREVIEW = 22
    const val NOTE_KIND = 23
    const val JOURNAL_DAY = 24
    const val SOURCE = 25
    const val PAGE_COUNT = 26
    const val PENDING_FOLD = 27

    /**
     * Not an Item field: the `FieldClock` number under which [ItemMeta] keeps the clock of
     * its `drive_copy` (§26.5). Item fields start at 1, so 0 is free.
     */
    const val DRIVE_COPY_CLOCK = 0

    val MUTABLE: Set<Int> = setOf(
        THUMB_ID, MIME_TYPE, CREATED_AT, ADDED_AT, WIDTH, HEIGHT, DURATION_MS, MODIFIED_ON_IMPORT, DELETED_AT,
        FAVOURITE, CAPTION, ORIGINAL_NAME, DELETE_AFTER, LINKED_IDS, MARKS_MS, TITLE, PREVIEW, NOTE_KIND,
        JOURNAL_DAY, PAGE_COUNT,
    )

    /** [target] with field [field] taken from [from]. */
    fun take(target: ItemV2, from: ItemV2, field: Int): ItemV2 = when (field) {
        THUMB_ID -> target.copy(thumbId = from.thumbId)
        MIME_TYPE -> target.copy(mimeType = from.mimeType)
        CREATED_AT -> target.copy(createdAt = from.createdAt)
        ADDED_AT -> target.copy(addedAt = from.addedAt)
        WIDTH -> target.copy(width = from.width)
        HEIGHT -> target.copy(height = from.height)
        DURATION_MS -> target.copy(durationMs = from.durationMs)
        MODIFIED_ON_IMPORT -> target.copy(modifiedOnImport = from.modifiedOnImport)
        DELETED_AT -> target.copy(deletedAt = from.deletedAt)
        FAVOURITE -> target.copy(favourite = from.favourite)
        CAPTION -> target.copy(caption = from.caption)
        ORIGINAL_NAME -> target.copy(originalName = from.originalName)
        DELETE_AFTER -> target.copy(deleteAfter = from.deleteAfter)
        LINKED_IDS -> target.copy(linkedIds = from.linkedIds)
        MARKS_MS -> target.copy(marksMs = from.marksMs)
        TITLE -> target.copy(title = from.title)
        PREVIEW -> target.copy(preview = from.preview)
        NOTE_KIND -> target.copy(noteKind = from.noteKind)
        JOURNAL_DAY -> target.copy(journalDay = from.journalDay)
        PAGE_COUNT -> target.copy(pageCount = from.pageCount)
        else -> throw IllegalArgumentException("field $field is not merged one by one")
    }

    /** The [MUTABLE] fields where [a] and [b] differ. */
    fun changed(a: ItemV2, b: ItemV2): List<Int> = MUTABLE.filter { valueOf(a, it) != valueOf(b, it) }.sorted()

    private fun valueOf(i: ItemV2, field: Int): Any? = when (field) {
        THUMB_ID -> i.thumbId
        MIME_TYPE -> i.mimeType
        CREATED_AT -> i.createdAt
        ADDED_AT -> i.addedAt
        WIDTH -> i.width
        HEIGHT -> i.height
        DURATION_MS -> i.durationMs
        MODIFIED_ON_IMPORT -> i.modifiedOnImport
        DELETED_AT -> i.deletedAt
        FAVOURITE -> i.favourite
        CAPTION -> i.caption
        ORIGINAL_NAME -> i.originalName
        DELETE_AFTER -> i.deleteAfter
        LINKED_IDS -> i.linkedIds
        MARKS_MS -> i.marksMs
        TITLE -> i.title
        PREVIEW -> i.preview
        NOTE_KIND -> i.noteKind
        JOURNAL_DAY -> i.journalDay
        PAGE_COUNT -> i.pageCount
        else -> throw IllegalArgumentException("field $field is not merged one by one")
    }
}

/** AreaSettings field numbers (§10.3) as `settings` ops name them. */
object SettingsFields {
    const val CAMERA = 1
    const val GALLERY_SORT = 2
    const val GALLERY_FILTER = 3
    const val BACKUP_REMINDER_DAYS = 4
    val ALL: Set<Int> = setOf(CAMERA, GALLERY_SORT, GALLERY_FILTER, BACKUP_REMINDER_DAYS)

    fun take(target: AreaSettings?, from: AreaSettings, field: Int): AreaSettings {
        val t = target ?: AreaSettings()
        return when (field) {
            CAMERA -> AreaSettings(from.camera, t.gallerySort, t.galleryFilter, t.backupReminderDays)
            GALLERY_SORT -> AreaSettings(t.camera, from.gallerySort, t.galleryFilter, t.backupReminderDays)
            GALLERY_FILTER -> AreaSettings(t.camera, t.gallerySort, from.galleryFilter, t.backupReminderDays)
            BACKUP_REMINDER_DAYS -> AreaSettings(t.camera, t.gallerySort, t.galleryFilter, from.backupReminderDays)
            else -> throw IllegalArgumentException("unknown AreaSettings field $field")
        }
    }

    fun changed(a: AreaSettings?, b: AreaSettings?): List<Int> {
        val x = a ?: AreaSettings()
        val y = b ?: AreaSettings()
        return buildList {
            if (!(x.camera ?: ByteArray(0)).contentEquals(y.camera ?: ByteArray(0))) add(CAMERA)
            if (x.gallerySort != y.gallerySort) add(GALLERY_SORT)
            if (x.galleryFilter != y.galleryFilter) add(GALLERY_FILTER)
            if (x.backupReminderDays != y.backupReminderDays) add(BACKUP_REMINDER_DAYS)
        }
    }
}
