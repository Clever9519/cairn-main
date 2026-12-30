@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType

/**
 * The Protocol Buffers messages of §26.4 and §26.5, with the same rules as
 * the index (§8.3): proto3 defaults not written, unknown fields skipped. The
 * Item, Album and AreaSettings messages are the index's own
 * ([ManifestV2Codec]), so an item in a change is byte for byte an item in an
 * index.
 */
internal object SyncWire {

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    // ---- Messages ---------------------------------------------------------

    @Serializable
    class Mark(@ProtoNumber(1) val deviceId: ByteArray? = null, @ProtoNumber(2) val upto: Long = 0)

    @Serializable
    class FieldClockW(@ProtoNumber(1) val field: Long = 0, @ProtoNumber(2) val clock: Long = 0)

    @Serializable
    class AlbumClockW(
        @ProtoNumber(1) val albumId: ByteArray? = null,
        @ProtoNumber(2) val clock: Long = 0,
        @ProtoNumber(3) val removed: Boolean = false,
    )

    @Serializable
    class TombstoneW(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val clock: Long = 0,
        @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val at: Long = 0,
    )

    @Serializable
    class DriveCopyW(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val level: Long = 0,
        @ProtoNumber(3) val plaintextSize: Long = 0,
        @ProtoNumber(4) val width: Long = 0,
        @ProtoNumber(5) val height: Long = 0,
        // §26.10.1: absent (0) or 1 JPEG, 2 AVIF. A JPEG copy is written without it, as before.
        @ProtoNumber(6) val format: Long = 0,
    )

    @Serializable
    class ItemMetaW(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val clocks: List<FieldClockW> = emptyList(),
        @ProtoNumber(3) val albumClocks: List<AlbumClockW> = emptyList(),
        @ProtoNumber(4) val supersedes: ByteArray? = null,
        @ProtoNumber(5) val driveCopy: DriveCopyW? = null,
    )

    @Serializable
    class AlbumMetaW(
        @ProtoNumber(1) val albumId: ByteArray? = null,
        @ProtoNumber(2) val clock: Long = 0,
        @ProtoNumber(3) val removed: Long = 0,
    )

    @Serializable
    class Meta(
        @ProtoNumber(1) val items: List<ItemMetaW> = emptyList(),
        @ProtoNumber(2) val purged: List<TombstoneW> = emptyList(),
        @ProtoNumber(3) val albums: List<AlbumMetaW> = emptyList(),
        @ProtoNumber(4) val settingsClocks: List<FieldClockW> = emptyList(),
        @ProtoNumber(5) val backupQuality: Long = 0,
        @ProtoNumber(6) val backupQualityClock: Long = 0,
    )

    @Serializable
    class State(
        @ProtoNumber(1) val deviceId: ByteArray? = null,
        @ProtoNumber(2) val setId: ByteArray? = null,
        @ProtoNumber(3) val nextN: Long = 0,
        @ProtoNumber(4) val seen: List<Mark> = emptyList(),
        @ProtoNumber(5) val revoked: List<Mark> = emptyList(),
        @ProtoNumber(6) val heldDeletes: ByteArray? = null,
        @ProtoNumber(7) val clock: Long = 0,
        @ProtoNumber(8) val meta: Meta? = null,
        @ProtoNumber(9) val contentAbsent: List<ByteArray> = emptyList(),
        @ProtoNumber(10) val pending: ByteArray? = null,
        @ProtoNumber(11) val removals: List<RemovalW> = emptyList(),
        @ProtoNumber(12) val avifCopies: Boolean = false,
        @ProtoNumber(13) val copiesCheckedFrom: Long = 0,
    )

    @Serializable
    class RemovalW(@ProtoNumber(1) val n: Long = 0, @ProtoNumber(2) val pieceId: ByteArray? = null, @ProtoNumber(3) val kind: Long = 0)

    @Serializable
    class Op(
        @ProtoNumber(1) val kind: Long = 0,
        @ProtoNumber(2) val item: ManifestV2Codec.WireItem? = null,
        @ProtoNumber(3) val itemId: ByteArray? = null,
        @ProtoNumber(4) val album: ManifestV2Codec.WireAlbum? = null,
        @ProtoNumber(5) val albumId: ByteArray? = null,
        @ProtoNumber(6) val clock: Long = 0,
        @ProtoNumber(7) val settings: ManifestV2Codec.WireAreaSettings? = null,
        @ProtoNumber(8) val field: Long = 0,
        @ProtoNumber(9) val itemMeta: ItemMetaW? = null,
        @ProtoNumber(10) val backupQuality: Long = 0,
    )

    @Serializable
    class Change(@ProtoNumber(1) val ops: List<Op> = emptyList())

    @Serializable
    class Device(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val platform: Long = 0,
        @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val joinedAt: Long = 0,
        @ProtoNumber(4) @ProtoType(ProtoIntegerType.SIGNED) val lastSeen: Long = 0,
        @ProtoNumber(5) val headGeneration: Long = 0,
        @ProtoNumber(6) val readsAvif: Boolean = false,
        @ProtoNumber(7) val knowsBackupOnly: Boolean = false,
        @ProtoNumber(8) val reliesOn: Long = 0,
        @ProtoNumber(9) @ProtoType(ProtoIntegerType.SIGNED) val deletingAt: Long = 0,
    )

    @Serializable
    class Snapshot(@ProtoNumber(1) val manifest: ByteArray? = null, @ProtoNumber(2) val meta: Meta? = null)

    @Serializable
    class Seen(@ProtoNumber(1) val entries: List<Mark> = emptyList())

    @Serializable
    class Revoke(
        @ProtoNumber(1) val deviceId: ByteArray? = null,
        @ProtoNumber(2) val afterN: Long = 0,
        @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val at: Long = 0,
        @ProtoNumber(4) val reason: Long = 0,
    )

    // ---- Conversions ------------------------------------------------------

    private fun id(b: ByteArray?, what: String): ObjectId = ObjectId.of(requireNotNull(b) { "$what missing" })

    private fun mark(m: SyncMark) = Mark(m.deviceId.toByteArray(), m.upto)
    private fun markOf(w: Mark) = SyncMark(id(w.deviceId, "device_id"), w.upto)
    private fun fc(c: FieldClock) = FieldClockW(c.field.toLong(), c.clock)
    private fun fcOf(w: FieldClockW): FieldClock {
        require(w.field in 0..0xFFFF) { "field number out of range" }
        return FieldClock(w.field.toInt(), w.clock)
    }

    /** Also in the index's own `backup_only` (§8.4). §26.10.1: a JPEG is written without its `format`, as before. */
    fun driveCopy(c: DriveCopy) =
        DriveCopyW(c.id.toByteArray(), c.level.toLong(), c.plaintextSize, c.width, c.height, if (c.isAvif) DriveCopy.AVIF.toLong() else 0)
    fun driveCopyOf(w: DriveCopyW): DriveCopy {
        require(w.level in 2..3) { "copy level out of range" }
        require(w.format in 0..2) { "copy format out of range" }
        val format = if (w.format == DriveCopy.AVIF.toLong()) DriveCopy.AVIF else DriveCopy.JPEG
        return DriveCopy(id(w.id, "copy id"), w.level.toInt(), w.plaintextSize, w.width, w.height, format)
    }

    private fun itemMeta(i: ItemMeta) = ItemMetaW(
        i.id.toByteArray(), i.clocks.map(::fc),
        i.albumClocks.map { AlbumClockW(it.albumId.toByteArray(), it.clock, it.removed) },
        i.supersedes?.toByteArray(),
        i.driveCopy?.let(::driveCopy),
    )

    private fun itemMetaOf(i: ItemMetaW) = ItemMeta(
        id(i.id, "item id"), i.clocks.map(::fcOf),
        i.albumClocks.map { AlbumClock(id(it.albumId, "album id"), it.clock, it.removed) },
        i.supersedes?.takeIf { it.isNotEmpty() }?.let(ObjectId::of),
        i.driveCopy?.let(::driveCopyOf),
    )

    fun meta(m: SyncMeta) = Meta(
        items = m.items.map(::itemMeta),
        purged = m.purged.map { TombstoneW(it.id.toByteArray(), it.clock, it.at) },
        albums = m.albums.map { AlbumMetaW(it.albumId.toByteArray(), it.clock, it.removed) },
        settingsClocks = m.settingsClocks.map(::fc),
        backupQuality = m.backupQuality.toLong(),
        backupQualityClock = m.backupQualityClock,
    )

    fun metaOf(w: Meta) = SyncMeta(
        items = w.items.map(::itemMetaOf),
        purged = w.purged.map { Tombstone(id(it.id, "item id"), it.clock, it.at) },
        albums = w.albums.map { AlbumMeta(id(it.albumId, "album id"), it.clock, it.removed) },
        settingsClocks = w.settingsClocks.map(::fcOf),
        backupQuality = w.backupQuality.coerceIn(0, 0xFFFF).toInt(),
        backupQualityClock = w.backupQualityClock,
    )

    fun state(s: SyncState) = State(
        deviceId = s.deviceId.toByteArray(), setId = s.setId.toByteArray(), nextN = s.nextN,
        seen = s.seen.map(::mark) + if (s.asksFirst) listOf(Mark(s.deviceId.toByteArray(), 0)) else emptyList(), revoked = s.revoked.map(::mark),
        heldDeletes = s.heldDeletes?.let { encodeChange(it) }, clock = s.clock, meta = meta(s.meta),
        contentAbsent = s.contentAbsent.map { it.toByteArray() }, pending = s.pending?.let { encodeChange(it) },
        removals = s.removals.map { RemovalW(it.n, it.pieceId.toByteArray(), if (it.thumb) 2 else 1) },
        copiesCheckedFrom = s.copiesCheckedFrom,
        avifCopies = s.avifCopies,
    )

    fun stateOf(w: State) = SyncState(
        deviceId = id(w.deviceId, "device_id"), setId = id(w.setId, "set_id"), nextN = w.nextN.coerceAtLeast(1),
        seen = w.seen.map(::markOf).filter { it.deviceId != id(w.deviceId, "device_id") }, revoked = w.revoked.map(::markOf),
        heldDeletes = w.heldDeletes?.takeIf { it.isNotEmpty() }?.let { decodeChange(it) },
        clock = w.clock, meta = w.meta?.let(::metaOf) ?: SyncMeta(),
        contentAbsent = w.contentAbsent.map(ObjectId::of),
        pending = w.pending?.takeIf { it.isNotEmpty() }?.let { decodeChange(it) },
        // §26.5: an entry of an unknown kind, or with no 16-byte id, is skipped.
        removals = w.removals.filter { (it.kind == 1L || it.kind == 2L) && it.pieceId?.size == ObjectId.BYTES }
            .map { Removal(it.n, ObjectId.of(it.pieceId!!), it.kind == 2L) },
        copiesCheckedFrom = w.copiesCheckedFrom,
        avifCopies = w.avifCopies,
        asksFirst = w.seen.any { it.deviceId.contentEquals(w.deviceId) },
    )

    /** §26.4: one wire op per field for kinds 2 and 8. */
    fun change(c: SyncChange): Change = Change(
        c.ops.flatMap { op ->
            when (op.kind) {
                SyncOp.PUT_ITEM -> listOf(
                    Op(kind = 1, item = ManifestV2Codec.itemWire(op.item!!) { it != ItemFields.PENDING_FOLD }, clock = op.clock, itemMeta = op.meta?.let(::itemMeta)),
                )
                SyncOp.QUALITY -> listOf(Op(kind = 9, clock = op.clock, backupQuality = op.quality.toLong()))
                SyncOp.SET_FIELDS -> op.fields.map { f ->
                    val item = op.item!!
                    Op(kind = 2, item = ManifestV2Codec.itemWire(item) { it == f }, clock = op.clock, field = f.toLong())
                }
                SyncOp.PURGE -> listOf(Op(kind = 3, itemId = op.itemId!!.toByteArray(), clock = op.clock))
                SyncOp.PUT_ALBUM -> listOf(Op(kind = 4, album = ManifestV2Codec.albumWire(op.album!!), clock = op.clock))
                SyncOp.REMOVE_ALBUM -> listOf(Op(kind = 5, albumId = op.albumId!!.toByteArray(), clock = op.clock))
                SyncOp.ALBUM_ADD, SyncOp.ALBUM_REMOVE ->
                    listOf(Op(kind = op.kind.toLong(), itemId = op.itemId!!.toByteArray(), albumId = op.albumId!!.toByteArray(), clock = op.clock))
                SyncOp.SETTINGS -> op.fields.map { f ->
                    Op(kind = 8, settings = ManifestV2Codec.settingsWire(op.settings!!), clock = op.clock, field = f.toLong())
                }
                else -> emptyList()
            }
        },
    )

    /**
     * Reads the ops back, folding a run of kind 2 ops on one item (or kind 8
     * ops) with the same clock into one [SyncOp]. Unknown kinds are skipped
     * (§26.4), and so is a kind 2 or 8 op naming a field this app does not
     * merge.
     */
    fun changeOf(w: Change): SyncChange {
        val out = mutableListOf<SyncOp>()
        for (op in w.ops) {
            when (op.kind.toInt()) {
                SyncOp.PUT_ITEM -> {
                    val item = ManifestV2Codec.itemOf(requireNotNull(op.item) { "put item without item" })
                    require(item.pendingFold == null) { "a change never holds a fold key" }
                    val meta = op.itemMeta?.let(::itemMetaOf)?.takeIf { it.id == item.id }
                    out += SyncOp.putItem(item, op.clock, meta)
                }
                SyncOp.QUALITY -> if (op.backupQuality in 1L..3L) out += SyncOp.quality(op.backupQuality.toInt(), op.clock)
                SyncOp.SET_FIELDS -> {
                    val f = op.field.toInt()
                    if (op.field !in 1L..0xFFFFL || f !in ItemFields.MUTABLE) continue
                    val partial = ManifestV2Codec.itemOf(requireNotNull(op.item) { "set fields without item" }, partial = true)
                    require(partial.pendingFold == null) { "a change never holds a fold key" }
                    val last = out.lastOrNull()
                    if (last != null && last.kind == SyncOp.SET_FIELDS && last.clock == op.clock && last.item!!.id == partial.id) {
                        out[out.size - 1] = SyncOp.setFields(ItemFields.take(last.item!!, partial, f), last.fields + f, op.clock)
                    } else {
                        out += SyncOp.setFields(partial, listOf(f), op.clock)
                    }
                }
                SyncOp.PURGE -> out += SyncOp.purge(id(op.itemId, "item id"), op.clock)
                SyncOp.PUT_ALBUM -> out += SyncOp.putAlbum(ManifestV2Codec.albumOf(requireNotNull(op.album) { "put album without album" }), op.clock)
                SyncOp.REMOVE_ALBUM -> out += SyncOp.removeAlbum(id(op.albumId, "album id"), op.clock)
                SyncOp.ALBUM_ADD -> out += SyncOp.albumAdd(id(op.itemId, "item id"), id(op.albumId, "album id"), op.clock)
                SyncOp.ALBUM_REMOVE -> out += SyncOp.albumRemove(id(op.itemId, "item id"), id(op.albumId, "album id"), op.clock)
                SyncOp.SETTINGS -> {
                    val f = op.field.toInt()
                    if (op.field !in 1L..0xFFFFL || f !in SettingsFields.ALL) continue
                    val s = ManifestV2Codec.settingsOf(requireNotNull(op.settings) { "settings op without settings" })
                    val last = out.lastOrNull()
                    if (last != null && last.kind == SyncOp.SETTINGS && last.clock == op.clock) {
                        out[out.size - 1] = SyncOp.settings(SettingsFields.take(last.settings, s, f), last.fields + f, op.clock)
                    } else {
                        out += SyncOp.settings(SettingsFields.take(null, s, f), listOf(f), op.clock)
                    }
                }
                else -> Unit
            }
        }
        return SyncChange(out)
    }

    // ---- Bytes ------------------------------------------------------------

    fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray = protoBuf.encodeToByteArray(serializer, value)

    /** @throws MalformedManifestException for bytes that do not decode, or decode to something invalid. */
    fun <T, R> decode(serializer: KSerializer<T>, bytes: ByteArray, convert: (T) -> R): R {
        val w = try {
            protoBuf.decodeFromByteArray(serializer, bytes)
        } catch (e: SerializationException) {
            throw MalformedManifestException()
        } catch (e: IllegalArgumentException) {
            throw MalformedManifestException()
        } catch (e: IndexOutOfBoundsException) {
            throw MalformedManifestException()
        }
        return try {
            convert(w)
        } catch (e: IllegalArgumentException) {
            throw MalformedManifestException()
        } catch (e: NullPointerException) {
            throw MalformedManifestException()
        }
    }

    fun encodeChange(c: SyncChange): ByteArray = encode(Change.serializer(), change(c))
    fun decodeChange(b: ByteArray): SyncChange = decode(Change.serializer(), b, ::changeOf)

    fun encodeDevice(d: SyncDevice): ByteArray =
        encode(Device.serializer(), Device(d.name, d.platform.toLong(), d.joinedAt, d.lastSeen, d.headGeneration, d.readsAvif, d.knowsBackupOnly, d.reliesOn, d.deletingAt))
    fun decodeDevice(b: ByteArray): SyncDevice = decode(Device.serializer(), b) {
        // A `relies_on` out of range is refused, never read as 0: an `info` that does not open counts as relying on the set.
        SyncDevice(it.name, it.platform.coerceIn(0, 0xFFFF).toInt(), it.joinedAt, it.lastSeen, it.headGeneration, it.knowsBackupOnly, it.reliesOn, it.deletingAt, it.readsAvif)
    }

    fun encodeSeen(marks: List<SyncMark>): ByteArray = encode(Seen.serializer(), Seen(marks.map(::mark)))
    fun decodeSeen(b: ByteArray): List<SyncMark> = decode(Seen.serializer(), b) { s -> s.entries.map(::markOf) }

    fun encodeRevoke(r: SyncRevoke): ByteArray =
        encode(Revoke.serializer(), Revoke(r.deviceId.toByteArray(), r.afterN, r.at, r.reason.toLong()))
    fun decodeRevoke(b: ByteArray): SyncRevoke = decode(Revoke.serializer(), b) {
        SyncRevoke(id(it.deviceId, "device_id"), it.afterN, it.at, it.reason.coerceIn(0, 0xFFFF).toInt())
    }

    /** §26.4: the snapshot body. [shared] must be [ManifestV2.sharedPart]'s output. The caller wipes nothing: no key material. */
    fun encodeSnapshot(shared: ManifestV2, meta: SyncMeta): ByteArray {
        val m = ManifestV2Codec.encode(shared)
        try {
            return encode(Snapshot.serializer(), Snapshot(m, meta(meta)))
        } finally {
            VaultCrypto.wipe(m)
        }
    }

    fun decodeSnapshot(b: ByteArray): SyncSnapshot {
        val w = decode(Snapshot.serializer(), b) { it }
        val manifest = ManifestV2Codec.decode(w.manifest ?: throw MalformedManifestException())
        // §26.4: a snapshot holds only the shared fields. Anything else is refused, not trusted.
        if (manifest.children.isNotEmpty() || manifest.recoveryEntropy != null || manifest.sync != null || manifest.smart != null ||
            manifest.backupSlot != null || manifest.backupOnly.isNotEmpty() || manifest.items.any { it.pendingFold != null }
        ) {
            manifest.close()
            throw MalformedManifestException()
        }
        val meta = try {
            metaOf(w.meta ?: Meta())
        } catch (e: IllegalArgumentException) {
            manifest.close()
            throw MalformedManifestException()
        }
        return SyncSnapshot(manifest, meta)
    }
}
