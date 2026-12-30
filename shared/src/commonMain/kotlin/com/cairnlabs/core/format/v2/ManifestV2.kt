@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoPacked
import kotlinx.serialization.protobuf.ProtoType

/**
 * One item in an area's index, manifest schema 5 (§10.3). Fields 1–12, 16,
 * 21–23, 25 and 26 mean what v1 §6.3 says; the rest are new in v2.
 *
 * [pendingFold] is key material (two content keys) and is owned here.
 */
class ItemV2(
    val id: ObjectId,
    /** Every v2 item has a thumbnail container (§9), a placeholder if it has no picture. */
    val thumbId: ObjectId,
    val mediaType: Long,
    val mimeType: String,
    /** The item's true length, checked against its container's sealed `true_length` (§8.4). */
    val plaintextSize: Long,
    val createdAt: Long,
    val addedAt: Long,
    val width: Long = 0,
    val height: Long = 0,
    val durationMs: Long = 0,
    val albumIds: List<ObjectId> = emptyList(),
    val modifiedOnImport: Boolean = false,
    val deletedAt: Long = 0,
    val favourite: Boolean = false,
    val caption: String = "",
    val originalName: String = "",
    captureSha256: ByteArray? = null,
    val deleteAfter: Long = 0,
    val linkedIds: List<ObjectId> = emptyList(),
    val marksMs: List<Long> = emptyList(),
    val title: String = "",
    val preview: String = "",
    val noteKind: Long = 0,
    val journalDay: Int = 0,
    val source: Long = 0,
    val pageCount: Long = 0,
    val pendingFold: SecretBytes? = null,
) {
    /**
     * One of the app's own history items (P17.5, plan E5; spec §23, "Additions after the freeze"): a wrong-guess
     * event that waits for the next unlock, or the one history item they are merged into. Made by the inbox
     * itself (`source` 7), `media_type` 4, and one of two MIME types. **Hidden everywhere**: Files, search,
     * Storage, Recently deleted, share and the backup reminder all read [com.cairnlabs.core.engine.v2.UnlockedVaultV2.items]
     * and `recentlyDeleted`, which leave these out. A user's own file never has `source` 7.
     */
    val isHistoryItem: Boolean get() = isHistoryMade(mediaType, source, mimeType)

    /** Whether an auto-delete timer is set (P18.9): [deleteAfter] is a time in ms, 0 = none. A hidden history item never has one. */
    val hasTimer: Boolean get() = deleteAfter > 0L && !isHistoryItem

    /**
     * Whether its timer has run out at [now] (P18.9): a timer is set, the item is not already in Recently deleted
     * (its own 30 days apply there) and [now] has reached it. Wall-clock: a clock set back never makes it due early;
     * one set forward does (accepted, DECISIONS "P18.9").
     */
    fun isTimerDue(now: Long): Boolean = hasTimer && deletedAt == 0L && now >= deleteAfter

    private val sha = captureSha256?.copyOf()
    val captureSha256: ByteArray? get() = sha?.copyOf()

    init {
        require(plaintextSize >= 0) { "plaintext_size out of range" }
        for (v in listOf(mediaType, width, height, durationMs, noteKind, source, pageCount) + marksMs) {
            require(v in 0..UINT32_MAX) { "uint32 field out of range" }
        }
        require(sha == null || sha.size == 32) { "capture_sha256 is 32 bytes" }
        require(pendingFold == null || pendingFold.size == PENDING_FOLD_BYTES) { "pending_fold is 80 bytes" }
    }

    /** The same item with some fields changed. [pendingFold] is shared, not copied: whoever drops it closes it. */
    fun copy(
        thumbId: ObjectId = this.thumbId,
        mimeType: String = this.mimeType,
        createdAt: Long = this.createdAt,
        width: Long = this.width,
        height: Long = this.height,
        durationMs: Long = this.durationMs,
        albumIds: List<ObjectId> = this.albumIds,
        deletedAt: Long = this.deletedAt,
        favourite: Boolean = this.favourite,
        caption: String = this.caption,
        originalName: String = this.originalName,
        deleteAfter: Long = this.deleteAfter,
        linkedIds: List<ObjectId> = this.linkedIds,
        marksMs: List<Long> = this.marksMs,
        title: String = this.title,
        preview: String = this.preview,
        noteKind: Long = this.noteKind,
        journalDay: Int = this.journalDay,
        pageCount: Long = this.pageCount,
        pendingFold: SecretBytes? = this.pendingFold,
        // P17.3 fix round: the pass after a fold-in sets these (UnlockedVaultV2.setFoldedFacts). Last, so no call changes.
        addedAt: Long = this.addedAt,
        modifiedOnImport: Boolean = this.modifiedOnImport,
    ) = ItemV2(
        id, thumbId, mediaType, mimeType, plaintextSize, createdAt, addedAt, width, height, durationMs, albumIds,
        modifiedOnImport, deletedAt, favourite, caption, originalName, sha, deleteAfter, linkedIds, marksMs, title,
        preview, noteKind, journalDay, source, pageCount, pendingFold,
    )

    companion object {
        const val MEDIA_PHOTO = 1L
        const val MEDIA_VIDEO = 2L
        const val MEDIA_AUDIO = 3L
        const val MEDIA_FILE = 4L
        const val MEDIA_NOTE = 5L

        /** A note's `preview`: its first 200 characters (v1 D8a, kept in schema 5). */
        const val NOTE_PREVIEW_CHARS = 200

        const val SOURCE_VAULT_CAMERA = 1L
        const val SOURCE_PHONE_CAMERA = 2L
        const val SOURCE_IMPORT = 3L
        const val SOURCE_SHARE_IN = 4L
        const val SOURCE_SCANNER = 5L
        const val SOURCE_RECORDER = 6L
        const val SOURCE_INBOX = 7L

        /** P17.5 (spec §23): a wrong guess made while locked, written through the inbox. */
        const val MIME_EVENT = "application/x-vault-event"

        /** P17.5 (spec §23): the one hidden item holding an area's unlock history. */
        const val MIME_HISTORY = "application/x-vault-history"

        /** [isHistoryItem], from the three fields a kind 2 payload also carries. */
        fun isHistoryMade(mediaType: Long, source: Long, mimeType: String): Boolean =
            mediaType == MEDIA_FILE && source == SOURCE_INBOX && (mimeType == MIME_EVENT || mimeType == MIME_HISTORY)

        /** Item key 32, item true length u64, thumbnail key 32, thumbnail true length u64 (§16.4). */
        const val PENDING_FOLD_BYTES = 80
        internal const val UINT32_MAX = 0xFFFF_FFFFL
    }
}

/** `AreaSettings` (§10.3). [camera] is the v1 `camera` file's 20 bytes, carried as they are (§19). */
class AreaSettings(camera: ByteArray? = null, val gallerySort: Long = 0, val galleryFilter: Long = 0, val backupReminderDays: Long = 0) {
    private val cam = camera?.copyOf()
    val camera: ByteArray? get() = cam?.copyOf()
    init { require(cam == null || cam.size == CAMERA_BYTES) { "camera settings are 20 bytes" } }
    companion object { const val CAMERA_BYTES = 20 }
}

/** `ChildArea` (§10.3): a decoy this area set up. [vmk] is owned here. */
class ChildArea(val area: Int, val vmk: SecretBytes, val duressSet: Boolean, val state: Long) {
    init {
        require(area in 0 until V2.AREA_COUNT) { "area must be 0..2" }
        require(vmk.size == VaultCrypto.KEY_BYTES) { "a child's VMK is 32 bytes" }
        require(state in STATE_SETTING_UP..STATE_DELETING) { "child state must be 1..3" }
    }
    companion object {
        const val STATE_SETTING_UP = 1L
        const val STATE_IN_USE = 2L
        const val STATE_DELETING = 3L
    }
}

/** `BackupSlot` (§10.3, §17): copied into every backup of this area. */
class BackupSlotRecord(salt: ByteArray, val opsLimit: Long, val memLimit: Long, slot: ByteArray) {
    private val saltBytes = salt.copyOf()
    private val slotBytes = slot.copyOf()
    val salt: ByteArray get() = saltBytes.copyOf()
    val slot: ByteArray get() = slotBytes.copyOf()
    init {
        require(saltBytes.size == 16) { "backup_salt is 16 bytes" }
        require(slotBytes.size == V2.SLOT_BYTES) { "the backup slot is 128 bytes" }
    }
}

/** `HeldItem` (§8.4): an item whose content a backup holds. [copy] is the smaller copy that is there; null, the original. */
data class HeldItem(val id: ObjectId, val copy: DriveCopy? = null)

/**
 * `BackupHold` (§8.4): the items whose full file is not on this phone, and rightly so, because this one backup holds it.
 *
 * [kind] is a number, not a closed set: one this version does not know is kept as it is and means "held somewhere this
 * version cannot reach", never "lost". No item is in a hold twice.
 */
data class BackupHold(
    val kind: Long,
    /** The backup set's id. */
    val setId: ObjectId,
    /** Where that set is: the account's email, or the folder's address. Null: not known, so it is never "the current backup". */
    val place: String?,
    val items: List<HeldItem>,
) {
    init {
        require(kind in 1..ItemV2.UINT32_MAX) { "a hold has a kind" }
        require(place == null || place.isNotEmpty()) { "an unknown place is null" }
        require(items.distinctBy { it.id }.size == items.size) { "an item is in a hold once" }
    }

    /** Leaves out [place], an email or a folder's address. */
    override fun toString(): String = "BackupHold(kind=$kind, items=${items.size})"

    companion object {
        const val DRIVE = 1L
        const val FOLDER = 2L

        /** Kept for iCloud on iPhone; nothing writes it yet. */
        const val ICLOUD = 3L
    }
}

/**
 * An area's index, manifest schema 6 (§10.3; 6 adds the recovery words, P19.1). Holds key material in
 * [children] and in items' `pending_fold`; [close] wipes it.
 */
class ManifestV2(
    val generation: Long,
    val items: List<ItemV2>,
    val albums: List<Album> = emptyList(),
    val areaSettings: AreaSettings? = null,
    val children: List<ChildArea> = emptyList(),
    val lastBackupAt: Long = 0,
    val erasePending: Boolean = false,
    val freeAreas: List<Int> = emptyList(),
    fingerprintSlotHash: ByteArray? = null,
    val backupSlot: BackupSlotRecord? = null,
    val duressSpent: Boolean = false,
    /** P19.1 (schema 6): the area's 128-bit recovery-phrase entropy, so the 12 words can be shown later. Key material: wiped by [close]. */
    val recoveryEntropy: SecretBytes? = null,
    /** P19.1 (schema 6): the owner skipped saving the words. Written the "not" way round: absent means saved. */
    val wordsNotSaved: Boolean = false,
    schemaVersion: Long = V2.MANIFEST_SCHEMA_VERSION,
    /** P34 (schema 8, §26.5): this device's place in a v2 backup set. Key-free; absent until the area attaches to one. */
    val sync: SyncState? = null,
    backupOnly: List<BackupHold> = emptyList(),
    /** Schema 9 (§27.1): the smart index shards and the Memories switch. Key-free; absent until the area needs it. */
    val smart: SmartState? = null,
) : AutoCloseable {
    /**
     * Schema 11 (§8.4): the items that are only in a backup. Private to this phone: [sharedPart] and `withCopies` leave it
     * out, so no snapshot, head or backup file has it. A hold with no items says nothing and is dropped here, so none is
     * ever written. No two holds have the same kind, set and place.
     */
    val backupOnly: List<BackupHold> = backupOnly.filter { it.items.isNotEmpty() }

    /**
     * The schema this index was read with or made as, up to 8. A higher number says only which fields were there, so it is
     * not kept: [schemaToWrite] works it out from the fields. Kept, 11 would go into snapshots and backup files.
     */
    val schemaVersion: Long = when {
        schemaVersion <= V2.MANIFEST_SCHEMA_SYNC -> schemaVersion
        sync != null -> V2.MANIFEST_SCHEMA_SYNC
        else -> V2.MANIFEST_SCHEMA_VERSION
    }

    /**
     * The `schema_version` a write of this index gets. Always one this build writes (6 since P19.1): an older index read in
     * is written up. The highest number that applies: §8.4: 11 when it holds `backup_only`. §26.10.1: 10 while `sync` names
     * an AVIF copy. §27.1: 9 when it holds `smart`. §26.5: 8 when it holds `sync`; without any still 7, so no existing
     * vector changes.
     */
    internal val schemaToWrite: Long get() = when {
        backupOnly.isNotEmpty() -> V2.MANIFEST_SCHEMA_BACKUP_ONLY
        sync?.meta?.hasAvifCopy == true -> V2.MANIFEST_SCHEMA_AVIF
        smart?.isEmpty == false -> V2.MANIFEST_SCHEMA_SMART
        else -> maxOf(schemaVersion, if (sync != null) V2.MANIFEST_SCHEMA_SYNC else V2.MANIFEST_SCHEMA_VERSION)
    }

    private val fpHash = fingerprintSlotHash?.copyOf()
    val fingerprintSlotHash: ByteArray? get() = fpHash?.copyOf()

    init {
        require(generation >= 1) { "generation starts at 1" }
        require(schemaVersion >= 1) { "schema_version must be at least 1" }
        require(freeAreas.all { it in 0 until V2.AREA_COUNT }) { "free_areas holds area numbers" }
        require(fpHash == null || fpHash.size == 32) { "fingerprint_slot_hash is 32 bytes" }
        require(recoveryEntropy == null || recoveryEntropy.size == 16) { "recovery_entropy is 16 bytes" }
        require(this.backupOnly.distinctBy { Triple(it.kind, it.setId, it.place) }.size == this.backupOnly.size) { "one hold for each kind, set and place" }
    }

    override fun close() {
        children.forEach { it.vmk.close() }
        items.forEach { it.pendingFold?.close() }
        recoveryEntropy?.close()
    }

    /** The key material this index holds: children's VMKs and fold keys. */
    fun secrets(): List<SecretBytes> = children.map { it.vmk } + items.mapNotNull { it.pendingFold } + listOfNotNull(recoveryEntropy)

    /** The same index with some fields changed. Key material is shared, not copied. */
    fun copy(
        generation: Long = this.generation,
        items: List<ItemV2> = this.items,
        albums: List<Album> = this.albums,
        areaSettings: AreaSettings? = this.areaSettings,
        children: List<ChildArea> = this.children,
        lastBackupAt: Long = this.lastBackupAt,
        erasePending: Boolean = this.erasePending,
        freeAreas: List<Int> = this.freeAreas,
        fingerprintSlotHash: ByteArray? = this.fpHash,
        backupSlot: BackupSlotRecord? = this.backupSlot,
        duressSpent: Boolean = this.duressSpent,
        recoveryEntropy: SecretBytes? = this.recoveryEntropy,
        wordsNotSaved: Boolean = this.wordsNotSaved,
        schemaVersion: Long = this.schemaVersion,
        sync: SyncState? = this.sync,
        backupOnly: List<BackupHold> = this.backupOnly,
        smart: SmartState? = this.smart,
    ) = ManifestV2(
        generation, items, albums, areaSettings, children, lastBackupAt, erasePending, freeAreas,
        fingerprintSlotHash, backupSlot, duressSpent, recoveryEntropy, wordsNotSaved, schemaVersion, sync, backupOnly, smart,
    )

    /**
     * §27.4: the generation of the last commit that changed anything besides [smart]. Whoever asks "has this index moved
     * on since that backup" asks this, so that indexing photos never makes a new backup.
     */
    val contentGeneration: Long get() = smart?.contentGeneration?.takeIf { it > 0 } ?: generation

    /**
     * §26.4: the shared part of this index, as a `SyncSnapshot` holds it: `schema_version`,
     * `generation`, `items`, `albums` and `area_settings`, nothing else. Built here, from the
     * manifest, so no caller can put a child's VMK, a fold key, the words or `backup_only` into a snapshot.
     *
     * @throws IllegalArgumentException if an item is mid-fold (its fold key would go with it).
     */
    fun sharedPart(): ManifestV2 {
        require(items.none { it.pendingFold != null }) { "a snapshot is made only when nothing is mid-fold" }
        return ManifestV2(generation, items, albums, areaSettings, schemaVersion = schemaVersion)
    }

    /** §8.4: this index with no `backup_only` entry for an item it does not name. The same index when there is none. */
    internal fun withTidyHolds(): ManifestV2 {
        if (backupOnly.isEmpty()) return this
        val named = items.mapTo(HashSet()) { it.id }
        if (backupOnly.all { hold -> hold.items.all { it.id in named } }) return this
        return copy(backupOnly = backupOnly.map { hold -> hold.copy(items = hold.items.filter { it.id in named }) })
    }
}

/**
 * Schema 5's protobuf wire format (§10.3), the same rules as v1's
 * [com.cairnlabs.core.format.ManifestCodec]: proto3 defaults not written, fields in
 * number order, unsigned values as plain varints, unknown fields skipped.
 * Repeated `uint32` fields (`marks_ms`, `free_areas`) are **packed**, as
 * proto3 writes them.
 */
object ManifestV2Codec {

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    /** The caller wipes the returned bytes: they may hold child VMKs and fold keys. */
    fun encode(m: ManifestV2): ByteArray {
        val wire = m.toWire()
        try {
            return protoBuf.encodeToByteArray(WireManifest.serializer(), wire)
        } finally {
            wire.children.forEach { it.vmk?.let(VaultCrypto::wipe) }
            wire.items.forEach { it.pendingFold?.let(VaultCrypto::wipe) }
            wire.recoveryEntropy?.let(VaultCrypto::wipe)
        }
    }

    /** @throws MalformedManifestException for bytes that do not decode to a valid schema 5 index. */
    fun decode(bytes: ByteArray): ManifestV2 {
        val wire = try {
            protoBuf.decodeFromByteArray(WireManifest.serializer(), bytes)
        } catch (e: SerializationException) {
            throw MalformedManifestException()
        } catch (e: IllegalArgumentException) {
            throw MalformedManifestException()
        } catch (e: IndexOutOfBoundsException) {
            throw MalformedManifestException()
        }
        return try {
            wire.toManifest()
        } catch (e: IllegalArgumentException) {
            wire.children.forEach { it.vmk?.let(VaultCrypto::wipe) }
            wire.items.forEach { it.pendingFold?.let(VaultCrypto::wipe) }
            wire.recoveryEntropy?.let(VaultCrypto::wipe)
            throw MalformedManifestException()
        }
    }

    @Serializable
    private class WireManifest(
        @ProtoNumber(1) val schemaVersion: Long = 0,
        @ProtoNumber(2) val generation: Long = 0,
        @ProtoNumber(3) val items: List<WireItem> = emptyList(),
        @ProtoNumber(4) val albums: List<WireAlbum> = emptyList(),
        @ProtoNumber(5) val areaSettings: WireAreaSettings? = null,
        @ProtoNumber(6) val children: List<WireChild> = emptyList(),
        // 7, 8, 9: not used (were own_slots, inbox_owner, inbox_pub in the draft); never reused.
        @ProtoNumber(10) @ProtoType(ProtoIntegerType.SIGNED) val lastBackupAt: Long = 0,
        @ProtoNumber(11) val erasePending: Boolean = false,
        @ProtoNumber(12) @ProtoPacked val freeAreas: List<Long> = emptyList(),
        @ProtoNumber(13) val fingerprintSlotHash: ByteArray? = null,
        @ProtoNumber(14) val backupSlot: WireBackupSlot? = null,
        @ProtoNumber(15) val duressSpent: Boolean = false,
        @ProtoNumber(16) val recoveryEntropy: ByteArray? = null,
        @ProtoNumber(17) val wordsNotSaved: Boolean = false,
        // P34 (schema 8, §26.5).
        @ProtoNumber(18) val sync: SyncWire.State? = null,
        // Schema 9, §27.1.
        @ProtoNumber(19) val smart: SmartWire.State? = null,
        // Schema 11, §8.4.
        @ProtoNumber(20) val backupOnly: List<WireHold> = emptyList(),
    )

    @Serializable
    private class WireHold(
        @ProtoNumber(1) val kind: Long = 0,
        @ProtoNumber(2) val setId: ByteArray? = null,
        @ProtoNumber(3) val place: String = "",
        @ProtoNumber(4) val items: List<WireHeld> = emptyList(),
    )

    @Serializable
    private class WireHeld(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val copy: SyncWire.DriveCopyW? = null,
    )

    @Serializable
    internal class WireItem(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val thumbId: ByteArray? = null,
        @ProtoNumber(3) val mediaType: Long = 0,
        @ProtoNumber(4) val mimeType: String = "",
        @ProtoNumber(5) val plaintextSize: Long = 0,
        @ProtoNumber(6) @ProtoType(ProtoIntegerType.SIGNED) val createdAt: Long = 0,
        @ProtoNumber(7) @ProtoType(ProtoIntegerType.SIGNED) val addedAt: Long = 0,
        @ProtoNumber(8) val width: Long = 0,
        @ProtoNumber(9) val height: Long = 0,
        @ProtoNumber(10) val durationMs: Long = 0,
        @ProtoNumber(11) val albumIds: List<ByteArray> = emptyList(),
        @ProtoNumber(12) val modifiedOnImport: Boolean = false,
        @ProtoNumber(13) @ProtoType(ProtoIntegerType.SIGNED) val deletedAt: Long = 0,
        @ProtoNumber(14) val favourite: Boolean = false,
        @ProtoNumber(15) val caption: String = "",
        @ProtoNumber(16) val originalName: String = "",
        @ProtoNumber(17) val captureSha256: ByteArray? = null,
        @ProtoNumber(18) @ProtoType(ProtoIntegerType.SIGNED) val deleteAfter: Long = 0,
        @ProtoNumber(19) val linkedIds: List<ByteArray> = emptyList(),
        @ProtoNumber(20) @ProtoPacked val marksMs: List<Long> = emptyList(),
        @ProtoNumber(21) val title: String = "",
        @ProtoNumber(22) val preview: String = "",
        @ProtoNumber(23) val noteKind: Long = 0,
        @ProtoNumber(24) @ProtoType(ProtoIntegerType.SIGNED) val journalDay: Int = 0,
        @ProtoNumber(25) val source: Long = 0,
        @ProtoNumber(26) val pageCount: Long = 0,
        @ProtoNumber(27) val pendingFold: ByteArray? = null,
    )

    @Serializable
    internal class WireAlbum(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val createdAt: Long = 0,
        @ProtoNumber(4) val coverItemId: ByteArray? = null,
        // P20.4 (schema 7): a folder of the Files tab. Absent = an album.
        @ProtoNumber(5) val forFiles: Boolean = false,
    )

    @Serializable
    internal class WireAreaSettings(
        @ProtoNumber(1) val camera: ByteArray? = null,
        @ProtoNumber(2) val gallerySort: Long = 0,
        @ProtoNumber(3) val galleryFilter: Long = 0,
        @ProtoNumber(4) val backupReminderDays: Long = 0,
    )

    @Serializable
    private class WireChild(
        @ProtoNumber(1) val area: Long = 0,
        @ProtoNumber(2) val vmk: ByteArray? = null,
        // 3: not used (was slots).
        @ProtoNumber(4) val duressSet: Boolean = false,
        @ProtoNumber(5) val state: Long = 0,
    )

    @Serializable
    private class WireBackupSlot(
        @ProtoNumber(1) val salt: ByteArray? = null,
        @ProtoNumber(2) val opsLimit: Long = 0,
        @ProtoNumber(3) val memLimit: Long = 0,
        @ProtoNumber(4) val slot: ByteArray? = null,
    )

    private fun ManifestV2.toWire() = WireManifest(
        schemaVersion = schemaToWrite,
        generation = generation,
        items = items.map { itemWire(it) },
        albums = albums.map { albumWire(it) },
        areaSettings = areaSettings?.let { settingsWire(it) },
        children = children.map { WireChild(it.area.toLong(), it.vmk.copyToUnmanagedByteArray(), it.duressSet, it.state) },
        lastBackupAt = lastBackupAt,
        erasePending = erasePending,
        freeAreas = freeAreas.map { it.toLong() },
        fingerprintSlotHash = fingerprintSlotHash,
        backupSlot = backupSlot?.let { WireBackupSlot(it.salt, it.opsLimit, it.memLimit, it.slot) },
        duressSpent = duressSpent,
        recoveryEntropy = recoveryEntropy?.copyToUnmanagedByteArray(),
        wordsNotSaved = wordsNotSaved,
        sync = sync?.let { SyncWire.state(it) },
        backupOnly = backupOnly.map { h ->
            WireHold(h.kind, h.setId.toByteArray(), h.place.orEmpty(), h.items.map { WireHeld(it.id.toByteArray(), it.copy?.let(SyncWire::driveCopy)) })
        },
        smart = smart?.takeIf { !it.isEmpty }?.let { SmartWire.state(it) },
    )

    /**
     * An Item message (§8.3). [keep] picks the fields written besides `id`: a `set fields`
     * op (§26.4) writes only the fields it changes. The caller wipes `pendingFold`, if any.
     */
    internal fun itemWire(i: ItemV2, keep: (Int) -> Boolean = { true }): WireItem {
        fun <T> k(f: Int, v: T, d: T): T = if (keep(f)) v else d
        return WireItem(
            id = i.id.toByteArray(),
            thumbId = k(ItemFields.THUMB_ID, i.thumbId.toByteArray(), null),
            mediaType = k(ItemFields.MEDIA_TYPE, i.mediaType, 0L),
            mimeType = k(ItemFields.MIME_TYPE, i.mimeType, ""),
            plaintextSize = k(ItemFields.PLAINTEXT_SIZE, i.plaintextSize, 0L),
            createdAt = k(ItemFields.CREATED_AT, i.createdAt, 0L),
            addedAt = k(ItemFields.ADDED_AT, i.addedAt, 0L),
            width = k(ItemFields.WIDTH, i.width, 0L),
            height = k(ItemFields.HEIGHT, i.height, 0L),
            durationMs = k(ItemFields.DURATION_MS, i.durationMs, 0L),
            albumIds = k(ItemFields.ALBUM_IDS, i.albumIds.map { it.toByteArray() }, emptyList()),
            modifiedOnImport = k(ItemFields.MODIFIED_ON_IMPORT, i.modifiedOnImport, false),
            deletedAt = k(ItemFields.DELETED_AT, i.deletedAt, 0L),
            favourite = k(ItemFields.FAVOURITE, i.favourite, false),
            caption = k(ItemFields.CAPTION, i.caption, ""),
            originalName = k(ItemFields.ORIGINAL_NAME, i.originalName, ""),
            captureSha256 = k(ItemFields.CAPTURE_SHA256, i.captureSha256, null),
            deleteAfter = k(ItemFields.DELETE_AFTER, i.deleteAfter, 0L),
            linkedIds = k(ItemFields.LINKED_IDS, i.linkedIds.map { it.toByteArray() }, emptyList()),
            marksMs = k(ItemFields.MARKS_MS, i.marksMs, emptyList()),
            title = k(ItemFields.TITLE, i.title, ""),
            preview = k(ItemFields.PREVIEW, i.preview, ""),
            noteKind = k(ItemFields.NOTE_KIND, i.noteKind, 0L),
            journalDay = k(ItemFields.JOURNAL_DAY, i.journalDay, 0),
            source = k(ItemFields.SOURCE, i.source, 0L),
            pageCount = k(ItemFields.PAGE_COUNT, i.pageCount, 0L),
            pendingFold = if (keep(ItemFields.PENDING_FOLD)) i.pendingFold?.copyToUnmanagedByteArray() else null,
        )
    }

    /**
     * An item from its Item message. [partial] (a `set fields` op, §26.4) lets `thumb_id` be absent:
     * the id stands in for it, and the caller reads only the fields the op names.
     */
    internal fun itemOf(w: WireItem, partial: Boolean = false): ItemV2 {
        val id = ObjectId.of(requireNotNull(w.id) { "item without id" })
        val thumb = w.thumbId.nonEmpty()?.let(ObjectId::of)
            ?: if (partial) id else throw IllegalArgumentException("a v2 item always has a thumbnail")
        return ItemV2(
            id = id, thumbId = thumb,
            mediaType = w.mediaType, mimeType = w.mimeType, plaintextSize = w.plaintextSize,
            createdAt = w.createdAt, addedAt = w.addedAt, width = w.width, height = w.height,
            durationMs = w.durationMs, albumIds = w.albumIds.map(ObjectId::of),
            modifiedOnImport = w.modifiedOnImport, deletedAt = w.deletedAt, favourite = w.favourite,
            caption = w.caption, originalName = w.originalName, captureSha256 = w.captureSha256.nonEmpty(),
            deleteAfter = w.deleteAfter, linkedIds = w.linkedIds.map(ObjectId::of), marksMs = w.marksMs,
            title = w.title, preview = w.preview, noteKind = w.noteKind, journalDay = w.journalDay,
            source = w.source, pageCount = w.pageCount,
            pendingFold = w.pendingFold.nonEmpty()?.let { SecretBytes.adopt(it) },
        )
    }

    internal fun albumWire(a: Album) = WireAlbum(a.id.toByteArray(), a.name, a.createdAt, a.coverItemId?.toByteArray(), a.forFiles)

    internal fun albumOf(w: WireAlbum) = Album(
        ObjectId.of(requireNotNull(w.id) { "album without id" }), w.name, w.createdAt,
        w.coverItemId.nonEmpty()?.let(ObjectId::of),
        forFiles = w.forFiles,
    )

    internal fun settingsWire(s: AreaSettings) = WireAreaSettings(s.camera, s.gallerySort, s.galleryFilter, s.backupReminderDays)

    internal fun settingsOf(w: WireAreaSettings) = AreaSettings(w.camera.nonEmpty(), w.gallerySort, w.galleryFilter, w.backupReminderDays)

    /** §26.6: one Item field as written (with the id), so a merge can settle two values with equal clocks bytewise. */
    internal fun itemFieldBytes(i: ItemV2, field: Int): ByteArray =
        protoBuf.encodeToByteArray(WireItem.serializer(), itemWire(i) { it == field })

    /** A whole Item message without `pending_fold`: the item as a snapshot or a `put item` carries it. */
    internal fun itemBytes(i: ItemV2): ByteArray =
        protoBuf.encodeToByteArray(WireItem.serializer(), itemWire(i) { it != ItemFields.PENDING_FOLD })

    /** §26.6: one AreaSettings field as written. */
    internal fun settingsFieldBytes(s: AreaSettings, field: Int): ByteArray =
        protoBuf.encodeToByteArray(WireAreaSettings.serializer(), settingsWire(SettingsFields.take(null, s, field)))

    /** An Album message, to settle two `put album` with equal clocks. */
    internal fun albumBytes(a: Album): ByteArray = protoBuf.encodeToByteArray(WireAlbum.serializer(), albumWire(a))

    private fun ByteArray?.nonEmpty(): ByteArray? = this?.takeIf { it.isNotEmpty() }

    /** Validates as it converts. Key material is adopted, not copied: the wire arrays become the only copies. */
    private fun WireManifest.toManifest() = ManifestV2(
        // §27.1: a 9 says only that `smart` is there, so it is not carried on: a backup of this index is a 7, as before.
        // §26.10.1: nor is a 10, which says only that `sync` names an AVIF copy.
        schemaVersion = when {
            schemaVersion != V2.MANIFEST_SCHEMA_SMART && schemaVersion != V2.MANIFEST_SCHEMA_AVIF -> schemaVersion
            sync != null -> V2.MANIFEST_SCHEMA_SYNC
            else -> V2.MANIFEST_SCHEMA_VERSION
        },
        generation = generation,
        items = items.map { itemOf(it) },
        albums = albums.map { albumOf(it) },
        areaSettings = areaSettings?.let { settingsOf(it) },
        children = children.map { w ->
            require(w.area in 0 until V2.AREA_COUNT) { "child area out of range" }
            ChildArea(w.area.toInt(), SecretBytes.adopt(requireNotNull(w.vmk) { "child without VMK" }), w.duressSet, w.state)
        },
        lastBackupAt = lastBackupAt,
        erasePending = erasePending,
        freeAreas = freeAreas.map {
            require(it in 0 until V2.AREA_COUNT) { "free area out of range" }
            it.toInt()
        },
        fingerprintSlotHash = fingerprintSlotHash.nonEmpty(),
        backupSlot = backupSlot?.let {
            BackupSlotRecord(requireNotNull(it.salt), it.opsLimit, it.memLimit, requireNotNull(it.slot))
        },
        duressSpent = duressSpent,
        recoveryEntropy = recoveryEntropy.nonEmpty()?.let { require(it.size == 16) { "recovery_entropy is 16 bytes" }; SecretBytes.adopt(it) },
        wordsNotSaved = wordsNotSaved,
        sync = sync?.let { SyncWire.stateOf(it) },
        backupOnly = backupOnly.map { h ->
            BackupHold(
                h.kind, ObjectId.of(requireNotNull(h.setId) { "hold without set_id" }), h.place.ifEmpty { null },
                h.items.map { HeldItem(ObjectId.of(requireNotNull(it.id) { "held item without id" }), it.copy?.let(SyncWire::driveCopyOf)) },
            )
        },
        smart = smart?.let { SmartWire.stateOf(it, generation, containerIds()) },
    )

    /** Every id the index uses for a container that is not a shard: items, thumbnails, photo copies (§26.10). */
    private fun WireManifest.containerIds(): Set<ObjectId> {
        val out = HashSet<ObjectId>(items.size * 2)
        fun add(b: ByteArray?) { if (b?.size == ObjectId.BYTES) out += ObjectId.of(b) }
        for (i in items) { add(i.id); add(i.thumbId) }
        for (m in sync?.meta?.items.orEmpty()) add(m.driveCopy?.id)
        return out
    }
}
