package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.SeekableSink

/**
 * Where a container lives, which fixes its associated data (§8.2, §8.3, §18).
 * A vault container binds `vault_id`, and its kind 1 key region the area; a
 * share file's binds `share_id` under the share domains and has no area.
 */
sealed class ContainerContext {
    abstract val id: ByteArray

    class Vault(vaultId: ByteArray, val area: Int) : ContainerContext() {
        private val idBytes = vaultId.copyOf()
        override val id: ByteArray get() = idBytes.copyOf()
        init {
            require(idBytes.size == 16) { "vault_id must be 16 bytes" }
            require(area in 0 until V2.AREA_COUNT) { "area must be 0..2" }
        }
    }

    class Share(shareId: ByteArray) : ContainerContext() {
        private val idBytes = shareId.copyOf()
        override val id: ByteArray get() = idBytes.copyOf()
        init { require(idBytes.size == 16) { "share_id must be 16 bytes" } }
    }

    /** Kind 1 associated data: `domain || vault_id || u8(area) || item_id`, or `domain || share_id || item_id`. */
    internal fun keyAd(kind: ItemKind, itemId: ByteArray): ByteArray = when (this) {
        is Vault -> V2.ascii(if (kind == ItemKind.BLOB) V2.D_FILE_KEY else V2.D_THUMB_KEY) + id + V2.u8(area) + itemId
        is Share -> V2.ascii(if (kind == ItemKind.BLOB) V2.D_SHARE_FILE_KEY else V2.D_SHARE_THUMB_KEY) + id + itemId
    }

    /** Chunk associated data (§8.3): v1's shape under the v2 domains, **no area byte** (W-9). */
    internal fun chunkAd(kind: ItemKind, itemId: ByteArray, index: Long, isLast: Boolean): ByteArray {
        val domain = when (this) {
            is Vault -> if (kind == ItemKind.BLOB) V2.D_BLOB else V2.D_THUMB
            is Share -> if (kind == ItemKind.BLOB) V2.D_SHARE_BLOB else V2.D_SHARE_THUMB
        }
        return V2.ascii(domain) + id + itemId + VaultCrypto.u64(index) +
            byteArrayOf(if (isLast) 1 else 0) + VaultCrypto.u32(ContainerV2.CHUNK_SIZE.toLong())
    }
}

/**
 * What a capture made while locked carries for the index (§8.2, kind 2
 * payload). Not secret in itself; it travels sealed.
 */
data class InboxMeta(
    val mediaType: Long,
    val source: Long,
    val createdAt: Long,
    val width: Long,
    val height: Long,
    val durationMs: Long,
    val thumbId: ObjectId,
    val captureSha256: ByteArray,
    val mimeType: String,
    val originalName: String,
) {
    init {
        require(captureSha256.size == 32) { "capture_sha256 is 32 bytes" }
        require(mimeType.encodeToByteArray().size <= 127) { "MIME type is at most 127 UTF-8 bytes" }
        require(originalName.encodeToByteArray().size <= 255) { "name is at most 255 UTF-8 bytes" }
    }
}

/** How a key region is written (§8.2). */
sealed class KeyRegionSealer {
    /** Kind 1: wrapped by the area's (or the share's) `file_key` or `thumb_key`. The caller owns the key. */
    class Wrapped(val wrappingKey: SecretBytes) : KeyRegionSealer()

    /**
     * Kind 2: sealed to the inbox public key (§16.2). The metadata is asked
     * for when the key region is written, after the content (§6.4), so it may
     * carry the content's hash. It is null for a thumbnail.
     */
    class Inbox(publicKey: ByteArray, private val metaProvider: () -> InboxMeta?) : KeyRegionSealer() {
        constructor(publicKey: ByteArray, meta: InboxMeta?) : this(publicKey, { meta })

        private val pk = publicKey.copyOf()
        val publicKey: ByteArray get() = pk.copyOf()
        val meta: InboxMeta? get() = metaProvider()
        init { require(pk.size == VaultCrypto.BOX_PUBLIC_KEY_BYTES) { "inbox public key is 32 bytes" } }
    }
}

/** How a key region is opened (§8.2). The caller owns both keys. */
sealed class KeyRegionOpener {
    class Wrapped(val wrappingKey: SecretBytes) : KeyRegionOpener()
    class Inbox(val keyPair: VaultCrypto.BoxKeyPair) : KeyRegionOpener()
}

/** An opened key region: the content key (owned; [close] wipes it), the sealed length, and kind 2's metadata. */
class OpenedKeyRegion internal constructor(
    val contentKey: SecretBytes,
    val trueLength: Long,
    val meta: InboxMeta?,
    val kind: Int,
) : AutoCloseable {
    override fun close() = contentKey.close()
}

/**
 * The item container, `blob_version` 2 (§8.1):
 *
 * ```
 * 0   3   magic "VLB"            24  16 nonce_prefix
 * 3   1   blob_version = 2       40   4 chunk_size = 65536
 * 4   1   min_reader_version = 2 44   4 reserved2
 * 5   3   reserved               48 560 key_region
 * 8  16   item_id               608   …  chunks over the padded plaintext
 * ```
 *
 * Thumbnails use the same container (§9) with exactly one chunk of 65,520
 * plaintext bytes, so every `.thumb` is 608 + 65,536 bytes.
 */
object ContainerV2 {

    const val HEADER_BYTES = 608
    const val CHUNK_SIZE = 65_536
    const val SEALED_CHUNK_BYTES = CHUNK_SIZE + VaultCrypto.TAG_BYTES
    const val OFFSET_ITEM_ID = 8
    const val OFFSET_NONCE_PREFIX = 24
    const val OFFSET_CHUNK_SIZE = 40

    /** The key region: overwritten with random bytes before a container is unlinked (v1 §9.1). */
    const val OFFSET_KEY_REGION = 48
    const val KEY_REGION_BYTES = 560
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x42) // "VLB"

    /** Kind 1: `key_nonce(24) || sealed(payload 48)(64) || random(472)`. */
    private const val KIND1_PAYLOAD = 48
    private const val KIND1_FILLER = KEY_REGION_BYTES - VaultCrypto.NONCE_BYTES - KIND1_PAYLOAD - VaultCrypto.TAG_BYTES

    /** Kind 2: `crypto_box_seal(payload 512)`. */
    const val KIND2_PAYLOAD = KEY_REGION_BYTES - VaultCrypto.SEALED_BOX_OVERHEAD

    /** Stored plaintext length: Padmé for an item, the fixed 65,520 for a thumbnail. */
    fun paddedLength(kind: ItemKind, trueLength: Long): Long =
        if (kind == ItemKind.THUMBNAIL) V2.THUMB_PLAINTEXT_BYTES.toLong() else V2.paddedItemLength(trueLength)

    /** v1 §5.2's count, over the padded length. */
    fun chunkCount(padded: Long): Long = if (padded == 0L) 1 else (padded + CHUNK_SIZE - 1) / CHUNK_SIZE

    fun containerSize(kind: ItemKind, trueLength: Long): Long {
        val p = paddedLength(kind, trueLength)
        return HEADER_BYTES + p + VaultCrypto.TAG_BYTES * chunkCount(p)
    }

    // ---- Key region --------------------------------------------------------

    internal fun sealKeyRegion(
        sealer: KeyRegionSealer,
        kind: ItemKind,
        context: ContainerContext,
        itemId: ByteArray,
        contentKey: SecretBytes,
        trueLength: Long,
        random: (Int) -> ByteArray,
    ): ByteArray = when (sealer) {
        is KeyRegionSealer.Wrapped -> {
            val plain = ByteArray(KIND1_PAYLOAD)
            try {
                contentKey.use { it.copyInto(plain, 0) }
                VaultCrypto.u64(trueLength).copyInto(plain, 32)
                val nonce = random(VaultCrypto.NONCE_BYTES)
                val sealed = VaultCrypto.seal(sealer.wrappingKey, nonce, plain, context.keyAd(kind, itemId))
                nonce + sealed + random(KIND1_FILLER)
            } finally {
                VaultCrypto.wipe(plain)
            }
        }
        is KeyRegionSealer.Inbox -> {
            require(context is ContainerContext.Vault) { "a share file has no inbox" }
            val meta = sealer.meta
            require((kind == ItemKind.BLOB) == (meta != null)) { "an item carries metadata; a thumbnail does not" }
            val plain = ByteArray(KIND2_PAYLOAD)
            try {
                contentKey.use { it.copyInto(plain, 0) }
                VaultCrypto.u64(trueLength).copyInto(plain, 32)
                meta?.let { m ->
                    VaultCrypto.u32(m.mediaType).copyInto(plain, 40)
                    VaultCrypto.u32(m.source).copyInto(plain, 44)
                    VaultCrypto.i64(m.createdAt).copyInto(plain, 48)
                    VaultCrypto.u32(m.width).copyInto(plain, 56)
                    VaultCrypto.u32(m.height).copyInto(plain, 60)
                    VaultCrypto.u32(m.durationMs).copyInto(plain, 64)
                    m.thumbId.toByteArray().copyInto(plain, 68)
                    m.captureSha256.copyInto(plain, 84)
                    lengthPrefixed(m.mimeType, 127).copyInto(plain, 116)
                    lengthPrefixed(m.originalName, 255).copyInto(plain, 244)
                }
                VaultCrypto.boxSeal(plain, sealer.publicKey)
            } finally {
                VaultCrypto.wipe(plain)
            }
        }
    }.also { check(it.size == KEY_REGION_BYTES) }

    private fun lengthPrefixed(s: String, max: Int): ByteArray {
        val utf8 = s.encodeToByteArray()
        require(utf8.size <= max)
        val out = ByteArray(1 + max)
        out[0] = utf8.size.toByte()
        utf8.copyInto(out, 1)
        return out
    }

    private fun readLengthPrefixed(b: ByteArray, at: Int, max: Int): String? {
        val n = b[at].toInt() and 0xFF
        if (n > max) return null
        return b.copyOfRange(at + 1, at + 1 + n).decodeToString(throwOnInvalidSequence = true)
    }

    /**
     * Opens [region] with [opener] (§8.2). Kind 1 needs the area's key and
     * associated data; kind 2 is a sealed box. **Who may try kind 2 is the
     * caller's rule** (W-10): only for a file in `inbox/` or a container no
     * index names, never for a named one or one in a backup.
     *
     * @throws VaultTamperedException if it does not open, or its payload is malformed.
     */
    fun openKeyRegion(
        region: ByteArray,
        opener: KeyRegionOpener,
        kind: ItemKind,
        context: ContainerContext,
        itemId: ByteArray,
    ): OpenedKeyRegion {
        require(region.size == KEY_REGION_BYTES) { "a key region is 560 bytes" }
        when (opener) {
            is KeyRegionOpener.Wrapped -> {
                val plain = VaultCrypto.open(
                    opener.wrappingKey,
                    region.copyOfRange(0, VaultCrypto.NONCE_BYTES),
                    region.copyOfRange(VaultCrypto.NONCE_BYTES, VaultCrypto.NONCE_BYTES + KIND1_PAYLOAD + VaultCrypto.TAG_BYTES),
                    context.keyAd(kind, itemId),
                )
                try {
                    val length = VaultCrypto.readU64(plain, 32)
                    if (length < 0) throw VaultTamperedException()
                    return OpenedKeyRegion(SecretBytes.adopt(plain.copyOfRange(0, 32)), length, null, kind = 1)
                } finally {
                    VaultCrypto.wipe(plain)
                }
            }
            is KeyRegionOpener.Inbox -> {
                val opened = VaultCrypto.boxSealOpen(region, opener.keyPair)
                try {
                    return opened.use { plain ->
                        val length = VaultCrypto.readU64(plain, 32)
                        if (length < 0) throw VaultTamperedException()
                        val meta = if (kind == ItemKind.BLOB) readMeta(plain) ?: throw VaultTamperedException() else null
                        OpenedKeyRegion(SecretBytes.adopt(plain.copyOfRange(0, 32)), length, meta, kind = 2)
                    }
                } finally {
                    opened.close()
                }
            }
        }
    }

    private fun readMeta(p: ByteArray): InboxMeta? = try {
        InboxMeta(
            mediaType = VaultCrypto.readU32(p, 40),
            source = VaultCrypto.readU32(p, 44),
            createdAt = VaultCrypto.readU64(p, 48),
            width = VaultCrypto.readU32(p, 56),
            height = VaultCrypto.readU32(p, 60),
            durationMs = VaultCrypto.readU32(p, 64),
            thumbId = ObjectId.of(p.copyOfRange(68, 84)),
            captureSha256 = p.copyOfRange(84, 116),
            mimeType = readLengthPrefixed(p, 116, 127) ?: return null,
            originalName = readLengthPrefixed(p, 244, 255) ?: return null,
        )
    } catch (e: CharacterCodingException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * Replaces a container's key region (§16.4 step 2.2, the fold): the same
     * content key and length, now kind 1 under the area's own key. The chunks
     * are not touched. The caller fsyncs.
     */
    fun rewrapKeyRegion(
        sink: SeekableSink,
        kind: ItemKind,
        context: ContainerContext.Vault,
        itemId: ByteArray,
        contentKey: SecretBytes,
        trueLength: Long,
        wrappingKey: SecretBytes,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ) {
        val region = sealKeyRegion(KeyRegionSealer.Wrapped(wrappingKey), kind, context, itemId, contentKey, trueLength, random)
        sink.writeAt(OFFSET_KEY_REGION.toLong(), region)
    }
}

/**
 * Writes one v2 container (§8). Call [write], then [finish], which pads with
 * zero bytes to the stored length, seals the last chunk, and **writes the key
 * region last** (§8.4, V-15), once the true length is known. Holds at most
 * one chunk of plaintext; the content key and buffer are wiped on [finish] or
 * [close]. Draws from [random]: content key (32), nonce prefix (16), then the
 * key region's own draws (kind 1: nonce 24, filler 472; kind 2: none).
 */
class ContainerV2Writer(
    private val sink: SeekableSink,
    private val kind: ItemKind,
    private val context: ContainerContext,
    itemId: ByteArray,
    private val sealer: KeyRegionSealer,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) : AutoCloseable {

    private val itemId = itemId.copyOf()
    private val contentKey: SecretBytes = SecretBytes.adopt(random(VaultCrypto.KEY_BYTES))
    private val noncePrefix: ByteArray
    private val buffer = ByteArray(ContainerV2.CHUNK_SIZE)
    private var buffered = 0
    private var chunkIndex = 0L
    private var total = 0L
    private var open = true

    init {
        require(this.itemId.size == 16) { "item_id must be 16 bytes" }
        try {
            noncePrefix = random(VaultCrypto.NONCE_PREFIX_BYTES)
            val h = ByteArray(ContainerV2.HEADER_BYTES)
            ContainerV2.MAGIC.copyInto(h, 0)
            h[3] = V2.BLOB_VERSION.toByte()
            h[4] = V2.BLOB_MIN_READER_VERSION.toByte()
            this.itemId.copyInto(h, ContainerV2.OFFSET_ITEM_ID)
            noncePrefix.copyInto(h, ContainerV2.OFFSET_NONCE_PREFIX)
            VaultCrypto.u32(ContainerV2.CHUNK_SIZE.toLong()).copyInto(h, ContainerV2.OFFSET_CHUNK_SIZE)
            // The key region stays zero until finish().
            sink.write(h, 0, h.size)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        check(open) { "container writer is closed" }
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "range out of bounds" }
        total += length
        if (kind == ItemKind.THUMBNAIL) require(total <= V2.THUMB_PLAINTEXT_BYTES) { "a thumbnail is at most 65,520 bytes" }
        feed(bytes, offset, length)
    }

    private fun feed(bytes: ByteArray, offset: Int, length: Int) {
        var p = offset
        var left = length
        while (left > 0) {
            if (buffered == buffer.size) sealBuffered(isLast = false)
            val n = minOf(left, buffer.size - buffered)
            bytes.copyInto(buffer, buffered, p, p + n)
            buffered += n
            p += n
            left -= n
        }
    }

    /** Pads, seals the last chunk, writes the key region. Returns the true length. */
    fun finish(): Long {
        check(open) { "container writer is closed" }
        try {
            var pad = ContainerV2.paddedLength(kind, total) - total
            val zeros = ByteArray(minOf(pad, ContainerV2.CHUNK_SIZE.toLong()).toInt())
            while (pad > 0) {
                val n = minOf(pad, zeros.size.toLong()).toInt()
                feed(zeros, 0, n)
                pad -= n
            }
            sealBuffered(isLast = true)
            val region = ContainerV2.sealKeyRegion(sealer, kind, context, itemId, contentKey, total, random)
            sink.writeAt(ContainerV2.OFFSET_KEY_REGION.toLong(), region)
            return total
        } finally {
            close()
        }
    }

    override fun close() {
        open = false
        contentKey.close()
        VaultCrypto.wipe(buffer)
    }

    private fun sealBuffered(isLast: Boolean) {
        val plain = if (buffered == buffer.size) buffer else buffer.copyOf(buffered)
        try {
            val sealed = VaultCrypto.seal(
                contentKey,
                VaultCrypto.chunkNonce(noncePrefix, chunkIndex),
                plain,
                context.chunkAd(kind, itemId, chunkIndex, isLast),
            )
            sink.write(sealed, 0, sealed.size)
        } finally {
            if (plain !== buffer) VaultCrypto.wipe(plain)
        }
        chunkIndex++
        buffered = 0
    }
}

/**
 * Reads one v2 container (§8.4). [open] checks the header, opens the key
 * region, and checks the file is exactly the size the sealed length implies;
 * [readAll] opens every chunk and returns only the first `true_length` bytes.
 */
class ContainerV2Reader private constructor(
    private val source: RandomAccessSource,
    private val kind: ItemKind,
    private val context: ContainerContext,
    private val itemId: ByteArray,
    private val noncePrefix: ByteArray,
    private val region: OpenedKeyRegion,
) : AutoCloseable {

    val trueLength: Long get() = region.trueLength
    val meta: InboxMeta? get() = region.meta

    /** 1 or 2 (§8.2): which kind the key region opened as. */
    val keyRegionKind: Int get() = region.kind
    private val padded = ContainerV2.paddedLength(kind, region.trueLength)
    private val chunks = ContainerV2.chunkCount(padded)

    /**
     * Opens every chunk in order, writing only the first `true_length` bytes
     * to [sink]; the padding is opened (so it is authenticated) but never
     * returned (§8.4). Returns the bytes written.
     */
    fun readAll(sink: ByteSink): Long {
        var opened = 0L
        var written = 0L
        for (i in 0 until chunks) {
            val len = if (i < chunks - 1) ContainerV2.CHUNK_SIZE else (padded - i * ContainerV2.CHUNK_SIZE).toInt()
            val sealed = ByteArray(len + VaultCrypto.TAG_BYTES)
            source.readFully(ContainerV2.HEADER_BYTES + i * ContainerV2.SEALED_CHUNK_BYTES, sealed, 0, sealed.size)
            val plain = region.contentKey.let {
                VaultCrypto.open(it, VaultCrypto.chunkNonce(noncePrefix, i), sealed, context.chunkAd(kind, itemId, i, i == chunks - 1))
            }
            try {
                opened += plain.size
                val keep = minOf(plain.size.toLong(), trueLength - written).toInt()
                if (keep > 0) sink.write(plain, 0, keep)
                written += keep
            } finally {
                VaultCrypto.wipe(plain)
            }
        }
        check(opened == padded && written == trueLength) { "chunks did not add up to the sealed lengths" }
        return written
    }

    /**
     * Chunk [index] of the true content alone, for random access (a video
     * player seeking, P6.4): decrypted and authenticated, cut at
     * `true_length`, so padding is never returned. [index] runs over the
     * chunks that hold content, `0 until contentChunks`. The caller wipes it.
     */
    fun readChunk(index: Int): ByteArray {
        require(index in 0 until contentChunks) { "chunk $index out of range 0 until $contentChunks" }
        val i = index.toLong()
        val len = if (i < chunks - 1) ContainerV2.CHUNK_SIZE else (padded - i * ContainerV2.CHUNK_SIZE).toInt()
        val sealed = ByteArray(len + VaultCrypto.TAG_BYTES)
        source.readFully(ContainerV2.HEADER_BYTES + i * ContainerV2.SEALED_CHUNK_BYTES, sealed, 0, sealed.size)
        val plain = VaultCrypto.open(region.contentKey, VaultCrypto.chunkNonce(noncePrefix, i), sealed, context.chunkAd(kind, itemId, i, i == chunks - 1))
        val keep = minOf(plain.size.toLong(), trueLength - index.toLong() * ContainerV2.CHUNK_SIZE).toInt()
        if (keep == plain.size) return plain
        return plain.copyOf(keep).also { VaultCrypto.wipe(plain) }
    }

    /**
     * Whether [sealed] is stored chunk [index] of this container, the padding's included: as in [readAll], it opens only as this item's, at
     * this place, and as the last one only if it is. For a file that arrives in parts (step 6), before the part is written. Nothing of it is returned.
     */
    fun opensAs(index: Int, sealed: ByteArray): Boolean {
        require(index in 0 until chunks) { "no such chunk" }
        val i = index.toLong()
        val plain = try {
            VaultCrypto.open(region.contentKey, VaultCrypto.chunkNonce(noncePrefix, i), sealed, context.chunkAd(kind, itemId, i, i == chunks - 1))
        } catch (e: VaultTamperedException) {
            return false
        }
        val length = plain.size
        VaultCrypto.wipe(plain)
        return length == if (i < chunks - 1) ContainerV2.CHUNK_SIZE else (padded - i * ContainerV2.CHUNK_SIZE).toInt()
    }

    /** How many chunks hold content: the true length in 64 KiB chunks, rounded up. */
    val contentChunks: Int get() = ((trueLength + ContainerV2.CHUNK_SIZE - 1) / ContainerV2.CHUNK_SIZE).toInt()

    override fun close() = region.close()

    companion object {
        /**
         * @param expectedItemId the id the index names (the filename); null only
         *   while folding an unnamed container, whose own id is then trusted.
         * @throws DamagedV2Exception for a structural fault.
         * @throws VaultTamperedException if the key region or a chunk does not open.
         * @throws UnsupportedFormatVersionException if a newer app wrote it.
         */
        fun open(
            source: RandomAccessSource,
            kind: ItemKind,
            context: ContainerContext,
            expectedItemId: ByteArray?,
            opener: KeyRegionOpener,
        ): ContainerV2Reader {
            fun bad(r: Reason): Nothing = damaged(Part.ITEM, r)
            if (source.size < ContainerV2.HEADER_BYTES) bad(Reason.TRUNCATED)
            val h = ByteArray(ContainerV2.HEADER_BYTES)
            source.readFully(0, h, 0, h.size)
            if (!h.copyOf(3).contentEquals(ContainerV2.MAGIC)) bad(Reason.BAD_MAGIC)
            val minReader = h[4].toInt() and 0xFF
            if (minReader < V2.BLOB_MIN_READER_VERSION) bad(Reason.BAD_VERSION)
            if (minReader > V2.BLOB_MIN_READER_VERSION) {
                throw UnsupportedFormatVersionException(minReader, V2.BLOB_MIN_READER_VERSION)
            }
            val itemId = h.copyOfRange(ContainerV2.OFFSET_ITEM_ID, ContainerV2.OFFSET_ITEM_ID + 16)
            if (expectedItemId != null && !itemId.contentEquals(expectedItemId)) bad(Reason.WRONG_ITEM_ID)
            if (VaultCrypto.readU32(h, ContainerV2.OFFSET_CHUNK_SIZE) != ContainerV2.CHUNK_SIZE.toLong()) bad(Reason.BAD_LAYOUT)
            val region = ContainerV2.openKeyRegion(
                h.copyOfRange(ContainerV2.OFFSET_KEY_REGION, ContainerV2.OFFSET_KEY_REGION + ContainerV2.KEY_REGION_BYTES),
                opener, kind, context, itemId,
            )
            try {
                if (kind == ItemKind.THUMBNAIL && region.trueLength > V2.THUMB_PLAINTEXT_BYTES) bad(Reason.WRONG_SIZE)
                if (region.trueLength > MAX_TRUE_LENGTH) bad(Reason.WRONG_SIZE)
                if (source.size != ContainerV2.containerSize(kind, region.trueLength)) bad(Reason.WRONG_SIZE)
            } catch (e: Throwable) {
                region.close()
                throw e
            }
            return ContainerV2Reader(
                source, kind, context, itemId,
                h.copyOfRange(ContainerV2.OFFSET_NONCE_PREFIX, ContainerV2.OFFSET_NONCE_PREFIX + 16), region,
            )
        }

        /** Chunk indices stay within an Int, as v1: far beyond any phone. */
        private const val MAX_TRUE_LENGTH: Long = (Int.MAX_VALUE.toLong() - 1) * ContainerV2.CHUNK_SIZE
    }
}
