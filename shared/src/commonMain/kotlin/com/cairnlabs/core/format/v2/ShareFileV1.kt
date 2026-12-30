@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.RandomAccessSource
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoPacked
import kotlinx.serialization.protobuf.ProtoType

/**
 * What a share file lists (§18). Items carry only what another vault needs
 * to show them: never album ids, dates of deletion, links, capture hashes,
 * sources or anything that would match the sender's vault.
 */
class ShareIndex(val createdAt: Long, val items: List<ItemV2>, val albumName: String = "")

/**
 * The share file, `*.vshare`, version 1 (§18).
 *
 * ```
 * 0    72   header (below)
 * 72   88   key slot: nonce(24) || sealed(share_key 32 || reserved 16)(64),
 *           under Argon2id(phrase entropy, share_salt), AD "vault/sharekey/v1" || share_id || salt || u32 ops || u64 mem
 * 160  8    u64 index_region_length
 * 168  …    head_nonce(24) || sealed(head 16)(32) || body_nonce(24) || sealed(ShareIndex) || random filler,
 *           head = u32 body_ct_length || 12 reserved; padded to padme(max(length, 4096))
 *      …    sections, end marker, trailer "VSHEND", as the backup's (§17)
 * ```
 *
 * Header:
 * ```
 * 0  3  magic "VSH"            32  4  share_opslimit (u32)
 * 3  1  share_version = 1      36  4  reserved2
 * 4  1  min_reader_version = 1 40  8  share_memlimit (u64)
 * 5  3  reserved               48 16  share_id
 * 8  4  header_length = 72     64  4  prefix_crc32 over bytes 0–63
 * 12 2  kdf_algorithm_id = 1   68  4  reserved3
 * 14 2  reserved1
 * 16 16 share_salt
 * ```
 *
 * `share_id` is fresh per file and links to nothing. The index is sealed
 * under sub-key 1 of `share_key` (context `"vaultshr"`), item content keys
 * under 2, thumbnail keys under 3. Containers are v2 containers under the
 * share domains with `share_id` where `vault_id` stands and no area byte.
 */
object ShareFileV1 {
    const val HEADER_BYTES = 72
    const val OFFSET_SLOT = 72
    const val SLOT_BYTES = 88
    const val OFFSET_INDEX_LENGTH = 160
    const val OFFSET_INDEX = 168
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x53, 0x48) // "VSH"
    val TRAILER_MAGIC: ByteArray = "VSHEND".encodeToByteArray()
    const val SCHEMA_VERSION = 1L

    fun verify(source: RandomAccessSource): Boolean = Sections.verify(source, TRAILER_MAGIC)

    // ---- ShareIndex wire (§18) --------------------------------------------

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    @Serializable
    private class WireIndex(
        @ProtoNumber(1) val schemaVersion: Long = 0,
        @ProtoNumber(2) @ProtoType(ProtoIntegerType.SIGNED) val createdAt: Long = 0,
        @ProtoNumber(3) val items: List<WireItem> = emptyList(),
        @ProtoNumber(4) val albumName: String = "",
    )

    /** Item fields as manifest schema 5 numbers them (§10.3); only these are written. */
    @Serializable
    private class WireItem(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val thumbId: ByteArray? = null,
        @ProtoNumber(3) val mediaType: Long = 0,
        @ProtoNumber(4) val mimeType: String = "",
        @ProtoNumber(5) val plaintextSize: Long = 0,
        @ProtoNumber(6) @ProtoType(ProtoIntegerType.SIGNED) val createdAt: Long = 0,
        @ProtoNumber(8) val width: Long = 0,
        @ProtoNumber(9) val height: Long = 0,
        @ProtoNumber(10) val durationMs: Long = 0,
        @ProtoNumber(15) val caption: String = "",
        @ProtoNumber(16) val originalName: String = "",
        @ProtoNumber(20) @ProtoPacked val marksMs: List<Long> = emptyList(),
        @ProtoNumber(21) val title: String = "",
        @ProtoNumber(22) val preview: String = "",
        @ProtoNumber(23) val noteKind: Long = 0,
        @ProtoNumber(24) @ProtoType(ProtoIntegerType.SIGNED) val journalDay: Int = 0,
        @ProtoNumber(26) val pageCount: Long = 0,
    )

    internal fun encodeIndex(index: ShareIndex): ByteArray = protoBuf.encodeToByteArray(
        WireIndex.serializer(),
        WireIndex(
            SCHEMA_VERSION, index.createdAt,
            index.items.map { i ->
                WireItem(
                    i.id.toByteArray(), i.thumbId.toByteArray(), i.mediaType, i.mimeType, i.plaintextSize, i.createdAt,
                    i.width, i.height, i.durationMs, i.caption, i.originalName, i.marksMs, i.title, i.preview,
                    i.noteKind, i.journalDay, i.pageCount,
                )
            },
            index.albumName,
        ),
    )

    internal fun decodeIndex(bytes: ByteArray): ShareIndex {
        val w = try {
            protoBuf.decodeFromByteArray(WireIndex.serializer(), bytes)
        } catch (e: SerializationException) {
            throw MalformedManifestException()
        } catch (e: IllegalArgumentException) {
            throw MalformedManifestException()
        } catch (e: IndexOutOfBoundsException) {
            throw MalformedManifestException()
        }
        return try {
            ShareIndex(
                w.createdAt,
                w.items.map { i ->
                    ItemV2(
                        id = ObjectId.of(requireNotNull(i.id)), thumbId = ObjectId.of(requireNotNull(i.thumbId)),
                        mediaType = i.mediaType, mimeType = i.mimeType, plaintextSize = i.plaintextSize,
                        createdAt = i.createdAt, addedAt = 0, width = i.width, height = i.height,
                        durationMs = i.durationMs, caption = i.caption, originalName = i.originalName,
                        marksMs = i.marksMs, title = i.title, preview = i.preview, noteKind = i.noteKind,
                        journalDay = i.journalDay, pageCount = i.pageCount,
                    )
                },
                w.albumName,
            )
        } catch (e: IllegalArgumentException) {
            throw MalformedManifestException()
        }
    }
}

/**
 * Writes a share file (§18). Every container added with [section] must
 * already be re-encrypted for this file: fresh ids, `share_id`, the share
 * sub-keys ([ContainerContext.Share]), padded as §8, with location and camera
 * data removed first. Draws: index head nonce (24), body nonce (24), the
 * index filler, then the key slot's nonce (24).
 */
class ShareFileV1Writer(
    sink: ByteSink,
    shareSalt: ByteArray,
    ops: Long,
    mem: Long,
    shareId: ByteArray,
    /** Argon2id of the share phrase with [shareSalt]; the caller owns it. */
    slotKey: SecretBytes,
    shareKey: SecretBytes,
    index: ShareIndex,
    random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    private val out = Sections.Writer(sink, ShareFileV1.TRAILER_MAGIC)

    init {
        require(shareSalt.size == 16 && shareId.size == 16)
        val h = ByteArray(ShareFileV1.HEADER_BYTES)
        ShareFileV1.MAGIC.copyInto(h, 0)
        h[3] = V2.SHARE_VERSION.toByte()
        h[4] = V2.SHARE_MIN_READER_VERSION.toByte()
        VaultCrypto.u32(ShareFileV1.HEADER_BYTES.toLong()).copyInto(h, 8)
        VaultCrypto.u16(VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID).copyInto(h, 12)
        shareSalt.copyInto(h, 16)
        VaultCrypto.u32(ops).copyInto(h, 32)
        VaultCrypto.u64(mem).copyInto(h, 40)
        shareId.copyInto(h, 48)
        VaultCrypto.u32(Crc32.of(h, 0, 64)).copyInto(h, 64)

        val body = ShareFileV1.encodeIndex(index)
        val indexKey = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.INDEX)
        val region = try {
            val headNonce = random(24)
            val bodyNonce = random(24)
            val sealedBody = VaultCrypto.seal(indexKey, bodyNonce, body, V2.shareIndexBodyAd(shareId))
            val head = VaultCrypto.u32(sealedBody.size.toLong()) + ByteArray(12)
            val sealed = headNonce + VaultCrypto.seal(indexKey, headNonce, head, V2.shareIndexHeadAd(shareId)) + bodyNonce + sealedBody
            sealed + random((V2.padme(maxOf(sealed.size.toLong(), V2.MIN_SHARE_INDEX_BYTES)) - sealed.size).toInt())
        } finally {
            indexKey.close()
            VaultCrypto.wipe(body)
        }
        val plainSlot = ByteArray(48)
        val slot = try {
            shareKey.use { it.copyInto(plainSlot, 0) }
            val nonce = random(24)
            nonce + VaultCrypto.seal(slotKey, nonce, plainSlot, V2.shareKeyAd(shareId, shareSalt, ops, mem))
        } finally {
            VaultCrypto.wipe(plainSlot)
        }
        out.emit(h)
        out.emit(slot)
        out.emit(VaultCrypto.u64(region.size.toLong()))
        out.emit(region)
    }

    fun section(type: Int, container: RandomAccessSource) = out.section(type, container)

    fun finish(): Long = out.finish()
}

/** A share file opened with its phrase. [close] wipes `share_key`. */
class OpenedShareFile internal constructor(
    private val source: RandomAccessSource,
    shareId: ByteArray,
    val index: ShareIndex,
    private val shareKey: SecretBytes,
    private val sections: List<Sections.Found>,
) : AutoCloseable {
    private val id = shareId.copyOf()
    val shareId: ByteArray get() = id.copyOf()

    fun openItem(i: Int): ContainerV2Reader = open(i, ItemKind.BLOB)
    fun openThumbnail(i: Int): ContainerV2Reader = open(i, ItemKind.THUMBNAIL)

    private fun open(i: Int, kind: ItemKind): ContainerV2Reader {
        val item = index.items[i]
        val f = sections[i * 2 + if (kind == ItemKind.BLOB) 0 else 1]
        val sub = if (kind == ItemKind.BLOB) VaultCrypto.ShareSubKey.FILE else VaultCrypto.ShareSubKey.THUMB
        val key = VaultCrypto.deriveShareSubKey(shareKey, sub)
        try {
            val r = ContainerV2Reader.open(
                SourceSlice(source, f.offset, f.length), kind, ContainerContext.Share(id),
                (if (kind == ItemKind.BLOB) item.id else item.thumbId).toByteArray(), KeyRegionOpener.Wrapped(key),
            )
            if (kind == ItemKind.BLOB && r.trueLength != item.plaintextSize) {
                r.close()
                damaged(Part.SHARE, Reason.WRONG_SIZE)
            }
            return r
        } finally {
            key.close()
        }
    }

    override fun close() = shareKey.close()

    companion object {
        /**
         * The header is hostile input (V-22): the Argon2id bounds are enforced
         * before Argon2id runs, as for a vault header.
         *
         * @throws DamagedV2Exception, [WrongRecoveryPhraseException],
         *   [VaultTamperedException], [UnsupportedFormatVersionException].
         */
        fun open(source: RandomAccessSource, phrase: RecoveryPhrase): OpenedShareFile {
            val part = Part.SHARE
            fun bad(r: Reason): Nothing = damaged(part, r)
            val h = Sections.readExactly(source, 0, ShareFileV1.HEADER_BYTES, part)
            if (!h.copyOf(3).contentEquals(ShareFileV1.MAGIC)) bad(Reason.BAD_MAGIC)
            if (VaultCrypto.readU32(h, 64) != Crc32.of(h, 0, 64)) bad(Reason.BAD_CHECKSUM)
            val minReader = h[4].toInt() and 0xFF
            if (minReader < V2.SHARE_MIN_READER_VERSION) bad(Reason.BAD_VERSION)
            if (minReader > V2.SHARE_MIN_READER_VERSION) throw UnsupportedFormatVersionException(minReader, V2.SHARE_MIN_READER_VERSION)
            if (VaultCrypto.readU32(h, 8) != ShareFileV1.HEADER_BYTES.toLong()) bad(Reason.BAD_LENGTH)
            if (HeaderV2.u16(h, 12) != VaultCrypto.KDF_ALGORITHM_ID_ARGON2ID) bad(Reason.BAD_LAYOUT)
            val salt = h.copyOfRange(16, 32)
            val ops = VaultCrypto.readU32(h, 32)
            val mem = VaultCrypto.readU64(h, 40)
            val shareId = h.copyOfRange(48, 64)
            HeaderV2.bounded(ops, mem) ?: bad(Reason.PARAMETERS_OUT_OF_BOUNDS)

            val slot = Sections.readExactly(source, ShareFileV1.OFFSET_SLOT.toLong(), ShareFileV1.SLOT_BYTES, part)
            val regionLength = VaultCrypto.readU64(Sections.readExactly(source, ShareFileV1.OFFSET_INDEX_LENGTH.toLong(), 8, part), 0)
            if (regionLength < V2.MIN_SHARE_INDEX_BYTES || regionLength > Sections.MAX_INDEX_BYTES) bad(Reason.BAD_LENGTH)
            val region = Sections.readExactly(source, ShareFileV1.OFFSET_INDEX.toLong(), regionLength.toInt(), part)
            val found = Sections.scan(source, ShareFileV1.OFFSET_INDEX + regionLength, part, ShareFileV1.TRAILER_MAGIC)

            val key = phrase.deriveRecoveryKey(salt, ops, mem)
            val opened = try {
                VaultCrypto.open(key, slot.copyOfRange(0, 24), slot.copyOfRange(24, ShareFileV1.SLOT_BYTES), V2.shareKeyAd(shareId, salt, ops, mem))
            } catch (e: VaultTamperedException) {
                throw WrongRecoveryPhraseException()
            } finally {
                key.close()
            }
            val shareKey = SecretBytes.adopt(opened.copyOfRange(0, 32))
            VaultCrypto.wipe(opened)
            try {
                val indexKey = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.INDEX)
                val index = try {
                    val head = VaultCrypto.open(indexKey, region.copyOfRange(0, 24), region.copyOfRange(24, 56), V2.shareIndexHeadAd(shareId))
                    val bodyLength = VaultCrypto.readU32(head, 0)
                    if (bodyLength < 16 || 80 + bodyLength > region.size) bad(Reason.BAD_LENGTH)
                    val body = VaultCrypto.open(
                        indexKey, region.copyOfRange(56, 80), region.copyOfRange(80, 80 + bodyLength.toInt()),
                        V2.shareIndexBodyAd(shareId),
                    )
                    try {
                        ShareFileV1.decodeIndex(body)
                    } finally {
                        VaultCrypto.wipe(body)
                    }
                } finally {
                    indexKey.close()
                }
                val expected = index.items.flatMap {
                    listOf(Sections.TYPE_BLOB to it.id.toByteArray(), Sections.TYPE_THUMBNAIL to it.thumbId.toByteArray())
                }
                Sections.matchInOrder(source, found, expected, part)
                return OpenedShareFile(source, shareId, index, shareKey, found)
            } catch (e: Throwable) {
                shareKey.close()
                throw e
            }
        }
    }
}
