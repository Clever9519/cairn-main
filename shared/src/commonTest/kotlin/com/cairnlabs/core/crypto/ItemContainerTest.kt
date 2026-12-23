package com.cairnlabs.core.crypto

import com.cairnlabs.core.crypto.DamagedContainerException.Reason
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

/**
 * The item container of docs/VAULT_FORMAT.md §5, including every reader
 * obligation of §5.3, which the spec requires P3.4 to test.
 */
class ItemContainerTest {

    private val chunk = ItemContainerFormat.CHUNK_SIZE
    private val f = ItemContainerFormat

    private lateinit var vaultId: ByteArray
    private lateinit var itemId: ByteArray
    private lateinit var fileKey: SecretBytes
    private lateinit var thumbKey: SecretBytes

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vaultId = VaultCrypto.randomBytes(16)
        itemId = VaultCrypto.randomBytes(16)
        fileKey = VaultCrypto.randomKey()
        thumbKey = VaultCrypto.randomKey()
    }

    @AfterTest
    fun tearDown() {
        fileKey.close()
        thumbKey.close()
    }

    // ---- Helpers -------------------------------------------------------------

    private fun keyFor(kind: ItemKind) = if (kind == ItemKind.BLOB) fileKey else thumbKey

    private fun seal(
        plaintext: ByteArray,
        kind: ItemKind = ItemKind.BLOB,
        item: ByteArray = itemId,
        vault: ByteArray = vaultId,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
        pieceSizes: (() -> Int)? = null,
    ): ByteArray {
        val sink = MemorySink()
        ItemContainerWriter(sink, kind, vault, item, keyFor(kind), random).use { writer ->
            if (pieceSizes == null) {
                writer.write(plaintext)
            } else {
                var at = 0
                while (at < plaintext.size) {
                    val n = minOf(pieceSizes(), plaintext.size - at)
                    writer.write(plaintext, at, n)
                    at += n
                }
            }
            assertEquals(plaintext.size.toLong(), writer.finish())
        }
        return sink.toByteArray()
    }

    private fun openReader(
        container: ByteArray,
        expectedLength: Long,
        kind: ItemKind = ItemKind.BLOB,
        item: ByteArray = itemId,
        vault: ByteArray = vaultId,
        key: SecretBytes = keyFor(kind),
    ) = ItemContainerReader.open(MemorySource(container), kind, vault, item, key, expectedLength)

    private fun unseal(
        container: ByteArray,
        expectedLength: Long,
        kind: ItemKind = ItemKind.BLOB,
        item: ByteArray = itemId,
        vault: ByteArray = vaultId,
        key: SecretBytes = keyFor(kind),
    ): ByteArray {
        val out = MemorySink()
        openReader(container, expectedLength, kind, item, vault, key).use { it.readAll(out) }
        return out.toByteArray()
    }

    private fun assertDamaged(reason: Reason, block: () -> Unit) {
        val e = assertFailsWith<DamagedContainerException> { block() }
        assertEquals(reason, e.reason)
    }

    /** A failed authentication, as opposed to a structural rejection. */
    private fun assertFailsToAuthenticate(block: () -> Unit) {
        val e = assertFailsWith<VaultTamperedException> { block() }
        assertFalse(e is DamagedContainerException, "expected an AEAD failure, got ${e.message}")
    }

    private fun chunkOffset(index: Int) = f.HEADER_BYTES + index * f.SEALED_CHUNK_BYTES

    private fun ByteArray.withU64At(offset: Int, value: Long) =
        copyOf().also { VaultCrypto.u64(value).copyInto(it, offset) }

    // ---- Layout and round trips -----------------------------------------------

    @Test
    fun chunkCountFollowsTheSpec() {
        assertEquals(1, f.chunkCount(0))
        assertEquals(1, f.chunkCount(1))
        assertEquals(1, f.chunkCount(chunk.toLong()))
        assertEquals(2, f.chunkCount(chunk + 1L))
        assertEquals(2, f.chunkCount(2L * chunk))
        assertEquals(3, f.chunkCount(2L * chunk + 1))
    }

    @Test
    fun roundTripsAtEveryBoundary() {
        val lengths = listOf(0, 1, 15, 16, 17, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 5, 1_000_003)
        for (length in lengths) {
            val plaintext = Random(length).nextBytes(length)
            val container = seal(plaintext)
            assertEquals(f.containerSize(length.toLong()), container.size.toLong(), "size for $length")
            assertContentEquals(plaintext, unseal(container, length.toLong()), "round trip for $length")
        }
    }

    @Test
    fun emptyItemIsOneEmptyChunk() {
        val container = seal(ByteArray(0))
        assertEquals(128 + 16, container.size)
        openReader(container, 0).use {
            assertEquals(1, it.chunkCount)
            assertEquals(0, it.chunkLength(0))
        }
    }

    @Test
    fun exactMultipleOfTheChunkSizeHasNoTrailingEmptyChunk() {
        val container = seal(ByteArray(2 * chunk))
        assertEquals(128 + 2 * (chunk + 16), container.size)
    }

    /** Where the writer cuts its input must not change a single output byte. */
    @Test
    fun writingInAnyPiecesGivesIdenticalBytes() {
        val plaintext = Random(7).nextBytes(3 * chunk + 1234)
        val whole = seal(plaintext, random = seededRandom(42))
        val pieces = Random(8)
        val split = seal(plaintext, random = seededRandom(42), pieceSizes = { pieces.nextInt(0, 9000) })
        val bytewise = seal(plaintext.copyOf(70_000), random = seededRandom(42), pieceSizes = { 1 })
        assertContentEquals(whole, split)
        assertContentEquals(seal(plaintext.copyOf(70_000), random = seededRandom(42)), bytewise)
    }

    /**
     * Reads the container by hand from the offsets in spec §5.1 and §5.2, without
     * the reader, so the layout is checked against the document and not against
     * the code that wrote it.
     */
    @Test
    fun layoutMatchesTheSpecByteForByte() {
        val plaintext = Random(3).nextBytes(chunk + 100)
        val c = seal(plaintext)

        assertContentEquals("VLB".encodeToByteArray(), c.copyOfRange(0, 3))
        assertEquals(1, c[3].toInt(), "blob_version")
        assertEquals(1, c[4].toInt(), "min_reader_version")
        assertContentEquals(ByteArray(3), c.copyOfRange(5, 8), "reserved")
        assertContentEquals(itemId, c.copyOfRange(8, 24), "item_id")
        assertContentEquals(byteArrayOf(0, 0, 1, 0), c.copyOfRange(40, 44), "chunk_size, little-endian 65536")
        assertContentEquals(ByteArray(4), c.copyOfRange(44, 48), "reserved2")
        assertEquals(chunk + 100L, VaultCrypto.readU64(c, 48), "plaintext_length")

        val contentKey = VaultCrypto.unwrapKey(
            wrappingKey = fileKey,
            nonce = c.copyOfRange(56, 80),
            wrapped = c.copyOfRange(80, 128),
            associatedData = "vault/filekey/v1".encodeToByteArray() + vaultId + itemId,
        )
        val prefix = c.copyOfRange(24, 40)
        for ((i, range) in listOf(128 until 128 + chunk + 16, 128 + chunk + 16 until c.size).withIndex()) {
            val isLast = i == 1
            val ad = "vault/blob/v1".encodeToByteArray() + vaultId + itemId +
                VaultCrypto.u64(i.toLong()) + byteArrayOf(if (isLast) 1 else 0) + byteArrayOf(0, 0, 1, 0)
            val opened = VaultCrypto.open(
                key = contentKey,
                nonce = prefix + VaultCrypto.u64(i.toLong()),
                ciphertextAndTag = c.copyOfRange(range.first, range.last + 1),
                associatedData = ad,
            )
            assertContentEquals(plaintext.copyOfRange(i * chunk, minOf((i + 1) * chunk, plaintext.size)), opened)
        }
        contentKey.close()
    }

    @Test
    fun associatedDataAndNonceBuildersMatchTheSpec() {
        val ad = VaultCrypto.chunkAssociatedData(ItemKind.THUMBNAIL, vaultId, itemId, 258, true, chunk)
        assertContentEquals(
            "vault/thumb/v1".encodeToByteArray() + vaultId + itemId +
                byteArrayOf(2, 1, 0, 0, 0, 0, 0, 0) + byteArrayOf(1) + byteArrayOf(0, 0, 1, 0),
            ad,
        )
        assertContentEquals(
            "vault/thumbkey/v1".encodeToByteArray() + vaultId + itemId,
            VaultCrypto.contentKeyAssociatedData(ItemKind.THUMBNAIL, vaultId, itemId),
        )
        val prefix = ByteArray(16) { it.toByte() }
        assertContentEquals(prefix + byteArrayOf(5, 0, 0, 0, 0, 0, 0, 0), VaultCrypto.chunkNonce(prefix, 5))
    }

    @Test
    fun readChunkGivesRandomAccess() {
        val plaintext = Random(11).nextBytes(3 * chunk + 777)
        openReader(seal(plaintext), plaintext.size.toLong()).use { r ->
            assertEquals(4, r.chunkCount)
            assertEquals(777, r.chunkLength(3))
            for (i in listOf(2, 0, 3, 1)) {
                assertContentEquals(
                    plaintext.copyOfRange(i * chunk, minOf((i + 1) * chunk, plaintext.size)),
                    r.readChunk(i),
                )
            }
            assertFailsWith<IllegalArgumentException> { r.readChunk(4) }
        }
    }

    @Test
    fun everyContainerUsesFreshRandomness() {
        val plaintext = ByteArray(1000)
        val a = seal(plaintext)
        val b = seal(plaintext)
        assertFalse(a.copyOfRange(24, 40).contentEquals(b.copyOfRange(24, 40)), "nonce_prefix")
        assertFalse(a.copyOfRange(56, 128).contentEquals(b.copyOfRange(56, 128)), "key_nonce and wrapped key")
        assertFalse(a.copyOfRange(128, a.size).contentEquals(b.copyOfRange(128, b.size)), "chunk")
    }

    // ---- Reader obligations, spec §5.3 ------------------------------------------

    /** Obligation 1: nothing may follow the chunk with `is_last = 1`. */
    @Test
    fun anythingAfterTheLastChunkIsRejected() {
        val plaintext = Random(1).nextBytes(chunk + 10)
        val c = seal(plaintext)
        val extraChunk = c + c.copyOfRange(chunkOffset(0), chunkOffset(1))
        assertDamaged(Reason.WRONG_SIZE) { unseal(extraChunk, plaintext.size.toLong()) }
        assertDamaged(Reason.WRONG_SIZE) { unseal(c + byteArrayOf(0), plaintext.size.toLong()) }
    }

    /** Obligation 2: a missing last chunk is truncation. */
    @Test
    fun truncationIsRejected() {
        val plaintext = Random(2).nextBytes(2 * chunk + 10)
        val c = seal(plaintext)
        val withoutLast = c.copyOf(chunkOffset(2))
        assertDamaged(Reason.WRONG_SIZE) { unseal(withoutLast, plaintext.size.toLong()) }
        assertDamaged(Reason.WRONG_SIZE) { unseal(c.copyOf(c.size - 1), plaintext.size.toLong()) }
    }

    /**
     * Obligation 2, the harder case: the attacker also rewrites the header length
     * and the manifest agrees. The structure is then consistent, and only the
     * last chunk's `is_last` in its associated data stops it.
     */
    @Test
    fun truncationWithAMatchingLengthStillFailsAuthentication() {
        val plaintext = Random(3).nextBytes(2 * chunk + 10)
        val shortLength = 2L * chunk
        val forged = seal(plaintext).copyOf(chunkOffset(2)).withU64At(48, shortLength)
        openReader(forged, shortLength).use { r ->
            assertContentEquals(plaintext.copyOf(chunk), r.readChunk(0), "earlier chunks still open")
            assertFailsToAuthenticate { r.readChunk(1) }
        }
    }

    /** Obligation 3: the header's length is checked against the manifest. */
    @Test
    fun lengthIsCrossCheckedAgainstTheManifest() {
        val plaintext = Random(4).nextBytes(5000)
        val c = seal(plaintext)
        assertDamaged(Reason.LENGTH_MISMATCH) { unseal(c, 4999) }
        assertDamaged(Reason.LENGTH_MISMATCH) { unseal(c.withU64At(48, 4999), 5000) }
        // 2⁶⁴ − 1: reads back negative and must not reach any size arithmetic.
        val huge = c.copyOf().also { ByteArray(8) { -1 }.copyInto(it, 48) }
        assertDamaged(Reason.LENGTH_MISMATCH) { unseal(huge, 5000) }
    }

    // ---- What the associated data guarantees, spec §5.2 -------------------------

    @Test
    fun reorderedOrDuplicatedChunksFail() {
        val plaintext = Random(5).nextBytes(2 * chunk + 10)
        val c = seal(plaintext)
        val first = c.copyOfRange(chunkOffset(0), chunkOffset(1))
        val second = c.copyOfRange(chunkOffset(1), chunkOffset(2))

        val swapped = c.copyOf().also {
            second.copyInto(it, chunkOffset(0))
            first.copyInto(it, chunkOffset(1))
        }
        assertFailsToAuthenticate { unseal(swapped, plaintext.size.toLong()) }

        val duplicated = c.copyOf().also { first.copyInto(it, chunkOffset(1)) }
        assertFailsToAuthenticate { unseal(duplicated, plaintext.size.toLong()) }
    }

    /**
     * Two containers made with the same "randomness" share a content key and
     * nonce prefix, so only `item_id` in the chunk associated data stops a chunk
     * moving between them.
     */
    @Test
    fun chunkCannotMoveToAnotherItem() {
        val plaintext = Random(6).nextBytes(1000)
        val otherItem = VaultCrypto.randomBytes(16)
        val a = seal(plaintext, random = seededRandom(9))
        val b = seal(plaintext, item = otherItem, random = seededRandom(9))
        assertContentEquals(plaintext, unseal(b, 1000, item = otherItem), "control: b is valid")
        val moved = a.copyOf().also { b.copyInto(it, 128, 128, b.size) }
        assertFailsToAuthenticate { unseal(moved, 1000) }
    }

    @Test
    fun chunkCannotMoveToAnotherVault() {
        val plaintext = Random(7).nextBytes(1000)
        val otherVault = VaultCrypto.randomBytes(16)
        val a = seal(plaintext, random = seededRandom(10))
        val b = seal(plaintext, vault = otherVault, random = seededRandom(10))
        val moved = a.copyOf().also { b.copyInto(it, 128, 128, b.size) }
        assertFailsToAuthenticate { unseal(moved, 1000) }
    }

    /** The domain string: a thumbnail chunk can never be opened as a file chunk. */
    @Test
    fun thumbnailChunkCannotBeOpenedAsABlobChunk() {
        val plaintext = Random(8).nextBytes(1000)
        val blob = seal(plaintext, random = seededRandom(11))
        val thumb = seal(plaintext, kind = ItemKind.THUMBNAIL, random = seededRandom(11))
        assertContentEquals(plaintext, unseal(thumb, 1000, kind = ItemKind.THUMBNAIL), "control")
        val moved = blob.copyOf().also { thumb.copyInto(it, 128, 128, thumb.size) }
        assertFailsToAuthenticate { unseal(moved, 1000) }
    }

    @Test
    fun wrongKeyOrVaultFailsAtTheContentKey() {
        val c = seal(ByteArray(100))
        assertFailsToAuthenticate { openReader(c, 100, key = thumbKey) }
        assertFailsToAuthenticate { openReader(c, 100, vault = VaultCrypto.randomBytes(16)) }
        assertFailsToAuthenticate { openReader(c, 100, kind = ItemKind.THUMBNAIL, key = fileKey) }
    }

    @Test
    fun editedHeaderFieldsAreRejected() {
        val c = seal(Random(9).nextBytes(chunk + 1))
        val length = chunk + 1L

        // Renaming the file to match an edited item_id still fails: item_id is in
        // the content key's associated data.
        val otherId = VaultCrypto.randomBytes(16)
        val renamed = c.copyOf().also { otherId.copyInto(it, 8) }
        assertDamaged(Reason.WRONG_ITEM_ID) { unseal(renamed, length) }
        assertFailsToAuthenticate { unseal(renamed, length, item = otherId) }

        val prefixEdited = c.copyOf().also { it[30] = (it[30] + 1).toByte() }
        assertFailsToAuthenticate { unseal(prefixEdited, length) }

        val chunkSizeEdited = c.copyOf().also { VaultCrypto.u32(32_768).copyInto(it, 40) }
        assertDamaged(Reason.BAD_CHUNK_SIZE) { unseal(chunkSizeEdited, length) }

        val magicEdited = c.copyOf().also { it[2] = 'X'.code.toByte() }
        assertDamaged(Reason.BAD_MAGIC) { unseal(magicEdited, length) }

        assertDamaged(Reason.TRUNCATED_HEADER) { unseal(c.copyOf(127), length) }
    }

    /** Spec §9.1: overwriting the 48-byte key field makes the item unrecoverable. */
    @Test
    fun overwritingTheKeyFieldDestroysTheItem() {
        val c = seal(ByteArray(5000))
        val f = ItemContainerFormat
        VaultCrypto.randomBytes(f.WRAPPED_CONTENT_KEY_BYTES).copyInto(c, f.OFFSET_WRAPPED_CONTENT_KEY)
        assertFailsToAuthenticate { openReader(c, 5000) }
    }

    /**
     * Every single-bit change to a container must be rejected, except in the
     * bytes spec §0 tells a reader to ignore: `blob_version` (3) and the reserved
     * bytes (5–7, 44–47). `min_reader_version` (4) may drop to 0 and still read;
     * raised, it asks for an update.
     */
    @Test
    fun everySingleBitFlipIsRejectedOutsideTheIgnoredBytes() {
        val plaintext = Random(10).nextBytes(100)
        val c = seal(plaintext)
        checkEveryBitFlip(c, plaintext, 0 until c.size)
    }

    /** The same, over every header bit of a two-chunk container. */
    @Test
    fun everyHeaderBitFlipIsRejectedOnAMultiChunkContainer() {
        val plaintext = Random(11).nextBytes(chunk + 500)
        val c = seal(plaintext)
        checkEveryBitFlip(c, plaintext, 0 until f.HEADER_BYTES)
    }

    private fun checkEveryBitFlip(container: ByteArray, plaintext: ByteArray, bytes: IntRange) {
        val ignored = setOf(3, 5, 6, 7, 44, 45, 46, 47)
        for (byte in bytes) {
            for (bit in 0 until 8) {
                val flipped = container.copyOf().also { it[byte] = (it[byte].toInt() xor (1 shl bit)).toByte() }
                val outcome = runCatching { unseal(flipped, plaintext.size.toLong()) }
                when {
                    byte in ignored ->
                        assertContentEquals(plaintext, outcome.getOrThrow(), "byte $byte bit $bit should be ignored")
                    byte == 4 -> {
                        val value = flipped[4].toInt() and 0xFF
                        if (value <= 1) {
                            assertContentEquals(plaintext, outcome.getOrThrow())
                        } else {
                            assertTrue(outcome.exceptionOrNull() is UnsupportedFormatVersionException, "byte 4 = $value")
                        }
                    }
                    else -> {
                        val error = outcome.exceptionOrNull()
                            ?: fail("byte $byte bit $bit was accepted")
                        assertTrue(error is VaultTamperedException, "byte $byte bit $bit: $error")
                    }
                }
            }
        }
    }

    // ---- Versions -----------------------------------------------------------------

    @Test
    fun newerMinReaderVersionAsksForAnUpdate() {
        val c = seal(ByteArray(10)).also { it[4] = 2 }
        val e = assertFailsWith<UnsupportedFormatVersionException> { unseal(c, 10) }
        assertEquals(2, e.requiredVersion)
        assertTrue(e.message!!.contains("Update"))
    }

    // ---- Thumbnails, spec §6.4 -----------------------------------------------------

    @Test
    fun thumbnailFillsAtMostOneChunk() {
        val full = Random(12).nextBytes(chunk)
        val c = seal(full, kind = ItemKind.THUMBNAIL)
        assertEquals(128 + chunk + 16, c.size)
        assertContentEquals(full, unseal(c, chunk.toLong(), kind = ItemKind.THUMBNAIL))
        assertFailsWith<IllegalArgumentException> { seal(ByteArray(chunk + 1), kind = ItemKind.THUMBNAIL) }
    }

    @Test
    fun readerRefusesAMultiChunkThumbnail() {
        val blob = seal(ByteArray(chunk + 1))
        assertDamaged(Reason.TOO_MANY_CHUNKS) {
            openReader(blob, chunk + 1L, kind = ItemKind.THUMBNAIL)
        }
    }

    // ---- Lifecycle ------------------------------------------------------------------

    @Test
    fun writerCannotBeUsedAfterFinishOrClose() {
        val writer = ItemContainerWriter.create(MemorySink(), ItemKind.BLOB, vaultId, itemId, fileKey)
        writer.write(ByteArray(10))
        writer.finish()
        assertFailsWith<IllegalStateException> { writer.write(ByteArray(1)) }
        assertFailsWith<IllegalStateException> { writer.finish() }
        writer.close() // idempotent

        val abandoned = ItemContainerWriter.create(MemorySink(), ItemKind.BLOB, vaultId, itemId, fileKey)
        abandoned.close()
        assertFailsWith<IllegalStateException> { abandoned.finish() }
    }

    @Test
    fun wrappingKeyStaysUsableForTheCaller() {
        seal(ByteArray(10))
        assertFalse(fileKey.isClosed, "the writer must not close the caller's file_key")
    }

    @Test
    fun readerCannotBeUsedAfterClose() {
        val reader = openReader(seal(ByteArray(10)), 10)
        reader.close()
        assertFailsWith<IllegalStateException> { reader.readChunk(0) }
    }

    // ---- Throughput baseline for P6 ---------------------------------------------------

    @Test
    fun throughputBaseline() {
        val size = 16 * 1024 * 1024
        val plaintext = Random(13).nextBytes(size)
        val start = TimeSource.Monotonic.markNow()
        val c = seal(plaintext)
        val sealed = start.elapsedNow()
        val back = unseal(c, size.toLong())
        val opened = start.elapsedNow() - sealed
        assertContentEquals(plaintext, back)
        fun rate(ms: Long) = if (ms == 0L) "n/a" else "${size / 1024 / 1024 * 1000 / ms} MiB/s"
        println(
            "Item container, 16 MiB: seal ${sealed.inWholeMilliseconds} ms (${rate(sealed.inWholeMilliseconds)}), " +
                "open ${opened.inWholeMilliseconds} ms (${rate(opened.inWholeMilliseconds)})",
        )
    }
}
