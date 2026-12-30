@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType

/**
 * The manifest's protobuf wire format, exactly the schema table in
 * docs/VAULT_FORMAT.md §6.3. Field numbers here are permanent.
 *
 * The wire classes are private and separate from [Manifest] so that the wire
 * rules stay in one place:
 *
 * - **Every field has a default and defaults are not written** (proto3). Optional
 *   ids are nullable rather than empty arrays, because kotlinx compares a
 *   `ByteArray` default by reference and would otherwise write empty bytes.
 * - **Properties are declared in field-number order**, which is the order
 *   kotlinx writes them in.
 * - **Unsigned types are `Long`** with plain varint encoding, which is the same
 *   bytes as `uint32`/`uint64` for every value in range.
 * - **`media_type` is a number, not an enum**, so a value from a newer app does
 *   not make the whole manifest unreadable.
 * - Unknown fields are skipped by kotlinx on decode.
 */
object ManifestCodec {

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    fun encode(manifest: Manifest): ByteArray = protoBuf.encodeToByteArray(WireManifest.serializer(), manifest.toWire())

    /** @throws MalformedManifestException for bytes that do not decode to a valid manifest. */
    fun decode(bytes: ByteArray): Manifest {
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
            throw MalformedManifestException()
        }
    }

    @Serializable
    private class WireManifest(
        @ProtoNumber(1) val schemaVersion: Long = 0,
        @ProtoNumber(2) val generation: Long = 0,
        @ProtoNumber(3) val items: List<WireItem> = emptyList(),
        @ProtoNumber(4) val albums: List<WireAlbum> = emptyList(),
    )

    @Serializable
    private class WireItem(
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
        // 13–15 and 17–20 are taken in the v2 draft (§10.3) and left free here. P16.5, schema 4:
        @ProtoNumber(16) val originalName: String = "",
        // P18.3, schema 3:
        @ProtoNumber(21) val title: String = "",
        @ProtoNumber(22) val preview: String = "",
        @ProtoNumber(23) val noteKind: Long = 0,
        // 24 is left free. P16.5, schema 4:
        @ProtoNumber(25) val source: Long = 0,
        @ProtoNumber(26) val pageCount: Long = 0,
    )

    @Serializable
    private class WireAlbum(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val createdAt: Long = 0,
        @ProtoNumber(4) val coverItemId: ByteArray? = null,
    )

    private fun Manifest.toWire() = WireManifest(
        schemaVersion = schemaVersion,
        generation = generation,
        items = items.map { item ->
            WireItem(
                id = item.id.toByteArray(),
                thumbId = item.thumbId?.toByteArray(),
                mediaType = item.mediaType,
                mimeType = item.mimeType,
                plaintextSize = item.plaintextSize,
                createdAt = item.createdAt,
                addedAt = item.addedAt,
                width = item.width,
                height = item.height,
                durationMs = item.durationMs,
                albumIds = item.albumIds.map { it.toByteArray() },
                modifiedOnImport = item.modifiedOnImport,
                title = item.title,
                preview = item.preview,
                noteKind = item.noteKind,
                originalName = item.originalName,
                source = item.source,
                pageCount = item.pageCount,
            )
        },
        albums = albums.map { album ->
            WireAlbum(
                id = album.id.toByteArray(),
                name = album.name,
                createdAt = album.createdAt,
                coverItemId = album.coverItemId?.toByteArray(),
            )
        },
    )

    /** Validates as it converts: ids exactly 16 bytes, unsigned values in range. */
    private fun WireManifest.toManifest() = Manifest(
        schemaVersion = schemaVersion,
        generation = generation,
        items = items.map { w ->
            ManifestItem(
                id = ObjectId.of(requireNotNull(w.id) { "item without id" }),
                thumbId = w.thumbId?.takeIf { it.isNotEmpty() }?.let(ObjectId::of),
                mediaType = w.mediaType,
                mimeType = w.mimeType,
                plaintextSize = w.plaintextSize,
                createdAt = w.createdAt,
                addedAt = w.addedAt,
                width = w.width,
                height = w.height,
                durationMs = w.durationMs,
                albumIds = w.albumIds.map(ObjectId::of),
                modifiedOnImport = w.modifiedOnImport,
                title = w.title,
                preview = w.preview,
                noteKind = w.noteKind,
                originalName = w.originalName,
                source = w.source,
                pageCount = w.pageCount,
            )
        },
        albums = albums.map { w ->
            Album(
                id = ObjectId.of(requireNotNull(w.id) { "album without id" }),
                name = w.name,
                createdAt = w.createdAt,
                coverItemId = w.coverItemId?.takeIf { it.isNotEmpty() }?.let(ObjectId::of),
            )
        },
    )
}

/** The decrypted manifest is not a valid §6.3 manifest. */
class MalformedManifestException internal constructor() :
    Exception("The vault index is damaged and cannot be read.")
