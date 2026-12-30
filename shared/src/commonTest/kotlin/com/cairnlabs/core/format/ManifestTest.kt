package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The manifest codec (§6.3 wire schema) and its sealed container (§6.1). */
class ManifestTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun id(fill: Int) = ObjectId.of(ByteArray(16) { fill.toByte() })

    private fun item(
        id: ObjectId = id(1),
        mediaType: Long = ManifestItem.MEDIA_PHOTO,
        createdAt: Long = 0,
        albumIds: List<ObjectId> = emptyList(),
    ) = ManifestItem(
        id = id, thumbId = null, mediaType = mediaType, mimeType = "a", plaintextSize = 300,
        createdAt = createdAt, addedAt = 0, width = 0, height = 0, durationMs = 0,
        albumIds = albumIds, modifiedOnImport = false,
    )

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    // ---- Wire format ----------------------------------------------------------

    /**
     * The exact bytes, assembled by hand from the §6.3 table and the protobuf
     * encoding rules, not from the codec. This is what pins the schema for any
     * other implementation: field numbers, `sint64` zigzag for timestamps,
     * plain varints, defaults omitted, repeated `bytes` for album ids.
     */
    @Test
    fun encodesExactlyTheSpecWireBytes() {
        val manifest = Manifest(
            generation = 7,
            items = listOf(item(createdAt = -1, albumIds = listOf(id(2)))),
            albums = listOf(Album(id = id(2), name = "é", createdAt = 1, coverItemId = null)),
            schemaVersion = 1,
        )
        val ones = ByteArray(16) { 1 }
        val twos = ByteArray(16) { 2 }
        val itemBytes = bytes(0x0A, 0x10) + ones + // 1 id
            bytes(0x18, 0x01) + //                     3 media_type = 1
            bytes(0x22, 0x01, 0x61) + //               4 mime_type = "a"
            bytes(0x28, 0xAC, 0x02) + //               5 plaintext_size = 300
            bytes(0x30, 0x01) + //                     6 created_at = -1, zigzag 1
            bytes(0x5A, 0x10) + twos //                11 album_ids
        val albumBytes = bytes(0x0A, 0x10) + twos + // 1 id
            bytes(0x12, 0x02, 0xC3, 0xA9) + //         2 name = "é" in UTF-8
            bytes(0x18, 0x02) //                       3 created_at = 1, zigzag 2
        val expected = bytes(0x08, 0x01) + //          1 schema_version = 1
            bytes(0x10, 0x07) + //                     2 generation = 7
            bytes(0x1A, itemBytes.size) + itemBytes + // 3 items
            bytes(0x22, albumBytes.size) + albumBytes // 4 albums
        assertEquals(46, itemBytes.size)
        assertContentEquals(expected, ManifestCodec.encode(manifest))
        assertEquals(manifest, ManifestCodec.decode(expected))
    }

    @Test
    fun defaultsAreNotWritten() {
        assertContentEquals(bytes(0x08, 0x01, 0x10, 0x01), ManifestCodec.encode(Manifest(1, emptyList(), emptyList(), schemaVersion = 1)))
    }

    /** P18.1, P16.5: a new manifest is schema 4, and an AUDIO item is media_type 3 on the wire (§6.3). */
    @Test
    fun aNewManifestIsSchema4AndAudioIsMediaType3() {
        assertEquals(4L, Manifest.SCHEMA_VERSION)
        assertContentEquals(bytes(0x08, 0x04, 0x10, 0x01), ManifestCodec.encode(Manifest(1, emptyList(), emptyList())))
        val audio = item().copy(mediaType = ManifestItem.MEDIA_AUDIO, mimeType = "audio/aac", durationMs = 1500)
        val encoded = ManifestCodec.encode(Manifest(1, listOf(audio), emptyList()))
        assertTrue(encoded.toList().windowed(2).any { it == listOf(0x18.toByte(), 0x03.toByte()) })
        assertEquals(audio, ManifestCodec.decode(encoded).items.single())
    }

    @Test fun schemaIsFour() = assertEquals(4L, Manifest.SCHEMA_VERSION)

    /** P16.5: a file keeps its name, where it came from and its page count (§6.3, schema 4). */
    @Test
    fun aFileRoundTripsWithItsNameSourceAndPages() {
        val file = item().copy(
            mediaType = ManifestItem.MEDIA_FILE, mimeType = "application/pdf",
            originalName = "Lease – 2026.pdf", source = ManifestItem.SOURCE_IMPORT, pageCount = 3,
        )
        val back = ManifestCodec.decode(ManifestCodec.encode(Manifest(1, listOf(file), emptyList(), schemaVersion = 4)))
        assertEquals(file, back.items.single())
    }

    @Test
    fun theNewFieldsUseNumbers16_25_26() {
        val bytes = ManifestCodec.encode(Manifest(1, listOf(item().copy(originalName = "a", source = 3, pageCount = 2)), emptyList()))
        // tag bytes: field 16 LEN = 0x82 0x01, field 25 VARINT = 0xC8 0x01, field 26 VARINT = 0xD0 0x01
        for (tag in listOf(bytes(0x82, 0x01), bytes(0xC8, 0x01), bytes(0xD0, 0x01)))
            assertTrue(bytes.toList().windowed(2).any { it == tag.toList() }, "missing tag ${tag.toList()}")
    }

    @Test
    fun aPhotoWritesNoneOfTheNewFields() {
        // Defaults are omitted, so a photo's bytes are what they were before schema 4 (only schema_version differs).
        val photo = ManifestCodec.encode(Manifest(1, listOf(item()), emptyList(), schemaVersion = 1))
        val withDefaults = ManifestCodec.encode(Manifest(1, listOf(item().copy(originalName = "", source = 0, pageCount = 0)), emptyList(), schemaVersion = 1))
        assertContentEquals(photo, withDefaults)
        assertTrue(photo.none { it == 0x82.toByte() || it == 0xC8.toByte() || it == 0xD0.toByte() })
    }

    @Test
    fun theSourceAndPageCountAreUint32() {
        assertFailsWith<IllegalArgumentException> { item().copy(source = -1) }
        assertFailsWith<IllegalArgumentException> { item().copy(pageCount = 0x1_0000_0000L) }
    }

    /** P18.3: a note's title, preview and kind are fields 21, 22 and 23 (§6.3), and empty ones are not written. */
    @Test
    fun aNotesIndexFieldsAre21To23() {
        val note = item().copy(mediaType = ManifestItem.MEDIA_NOTE, mimeType = "a", title = "T", preview = "P", noteKind = 2)
        val encoded = ManifestCodec.encode(Manifest(1, listOf(note), emptyList(), schemaVersion = 3))
        val tail = bytes(0xAA, 0x01, 0x01, 0x54) + bytes(0xB2, 0x01, 0x01, 0x50) + bytes(0xB8, 0x01, 0x02) // tags 21, 22 (LEN) and 23 (VARINT)
        assertTrue(encoded.toList().windowed(tail.size).any { it == tail.toList() })
        assertEquals(note, ManifestCodec.decode(encoded).items.single())
        // A photo carries none of them, so a schema 1 item's bytes are unchanged.
        val photoBytes = ManifestCodec.encode(Manifest(1, listOf(item()), emptyList(), schemaVersion = 1))
        assertTrue(photoBytes.none { it == 0xAA.toByte() || it == 0xB2.toByte() || it == 0xB8.toByte() })
    }

    /** A schema from a newer app still reads, and so does an old one: schema_version is a record, not a gate. */
    @Test
    fun anySchemaOfOneOrMoreReads() {
        for (v in listOf(1L, 2L, 9L)) assertEquals(v, ManifestCodec.decode(ManifestCodec.encode(Manifest(1, emptyList(), emptyList(), v))).schemaVersion)
    }

    @Test
    fun fullManifestRoundTrips() {
        val manifest = Manifest(
            generation = 123_456_789_012L,
            items = listOf(
                ManifestItem(
                    id(1), id(9), ManifestItem.MEDIA_VIDEO, "video/mp4", 2_000_000_000_000L,
                    createdAt = -2_208_988_800_000L, addedAt = 1_762_000_000_000L,
                    width = 0xFFFF_FFFFL, height = 1080, durationMs = 4000,
                    albumIds = listOf(id(5), id(6)), modifiedOnImport = true,
                ),
                item(id = id(2)),
            ),
            albums = listOf(Album(id(5), "Été 🌅", 1, id(1)), Album(id(6), "", 0, null)),
        )
        assertEquals(manifest, ManifestCodec.decode(ManifestCodec.encode(manifest)))
    }

    /** §6.2: a later app can add fields this one ignores, at any level. */
    @Test
    fun unknownFieldsAreSkipped() {
        val base = ManifestCodec.encode(Manifest(3, listOf(item()), emptyList()))
        // Field 99 (varint 5) at the top level, appended.
        val topLevel = base + bytes(0x98, 0x06, 0x05)
        assertEquals(1, ManifestCodec.decode(topLevel).items.size)

        // Field 50 (length-delimited "xyz") inside the item.
        val itemBytes = ManifestCodec.encode(Manifest(3, listOf(item()), emptyList()))
            .let { it.copyOfRange(6, it.size) } // after schema, generation, item tag and length
        val extended = itemBytes + bytes(0x92, 0x03, 0x03, 0x78, 0x79, 0x7A)
        val withUnknownInItem = bytes(0x08, 0x01, 0x10, 0x03, 0x1A, extended.size) + extended
        assertEquals(item(), ManifestCodec.decode(withUnknownInItem).items.single())
    }

    @Test
    fun unknownMediaTypeIsKeptNotRejected() {
        val future = Manifest(1, listOf(item(mediaType = 3)), emptyList())
        assertEquals(3, ManifestCodec.decode(ManifestCodec.encode(future)).items.single().mediaType)
    }

    @Test
    fun malformedManifestsAreRejected() {
        // Item id of 15 bytes.
        val shortId = bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x11, 0x0A, 0x0F) + ByteArray(15)
        assertFailsWith<MalformedManifestException> { ManifestCodec.decode(shortId) }
        // schema_version missing (0).
        assertFailsWith<MalformedManifestException> { ManifestCodec.decode(bytes(0x10, 0x01)) }
        // generation missing (0).
        assertFailsWith<MalformedManifestException> { ManifestCodec.decode(bytes(0x08, 0x01)) }
        // Item without an id.
        assertFailsWith<MalformedManifestException> { ManifestCodec.decode(bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x00)) }
        // Truncated length-delimited field.
        assertFailsWith<MalformedManifestException> { ManifestCodec.decode(bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x40, 0x0A)) }
    }

    // ---- Container, §6.1 ---------------------------------------------------------

    private val vaultId = ByteArray(16) { (it + 50).toByte() }
    private val manifest = Manifest(4, listOf(item()), listOf(Album(id(7), "x", 0, null)))

    @Test
    fun containerRoundTripsWithTheSpecHeader() {
        val key = VaultCrypto.randomKey()
        val sealed = ManifestContainer.seal(manifest, key, vaultId)
        assertContentEquals("VLM".encodeToByteArray(), sealed.copyOf(3))
        assertEquals(1, sealed[3].toInt())
        assertEquals(1, sealed[4].toInt())
        assertContentEquals(ByteArray(3), sealed.copyOfRange(5, 8))
        assertEquals(4L, VaultCrypto.readU64(sealed, 8))
        assertEquals(40 + ManifestCodec.encode(manifest).size + 16, sealed.size)
        assertEquals(manifest, ManifestContainer.open(sealed, key, vaultId))
        key.close()
    }

    @Test
    fun everyWriteUsesAFreshNonce() {
        val key = VaultCrypto.randomKey()
        val a = ManifestContainer.seal(manifest, key, vaultId)
        val b = ManifestContainer.seal(manifest, key, vaultId)
        assertFalse(a.copyOfRange(16, 40).contentEquals(b.copyOfRange(16, 40)))
        key.close()
    }

    /** §6.1: an old manifest cannot be relabelled with a newer generation. */
    @Test
    fun generationIsAuthenticated() {
        val key = VaultCrypto.randomKey()
        val relabelled = ManifestContainer.seal(manifest, key, vaultId).also { VaultCrypto.u64(5).copyInto(it, 8) }
        assertTamperedNotDamaged { ManifestContainer.open(relabelled, key, vaultId) }

        val zero = ManifestContainer.seal(manifest, key, vaultId).also { VaultCrypto.u64(0).copyInto(it, 8) }
        assertEquals(
            DamagedManifestException.Reason.BAD_GENERATION,
            assertFailsWith<DamagedManifestException> { ManifestContainer.open(zero, key, vaultId) }.reason,
        )
        key.close()
    }

    @Test
    fun manifestVersionByteIsAuthenticated() {
        val key = VaultCrypto.randomKey()
        val edited = ManifestContainer.seal(manifest, key, vaultId).also { it[3] = 2 }
        assertTamperedNotDamaged { ManifestContainer.open(edited, key, vaultId) }
        key.close()
    }

    @Test
    fun structuralProblemsAndNewerVersionsAreReported() {
        val key = VaultCrypto.randomKey()
        val good = ManifestContainer.seal(manifest, key, vaultId)
        assertEquals(
            DamagedManifestException.Reason.BAD_MAGIC,
            assertFailsWith<DamagedManifestException> {
                ManifestContainer.open(good.copyOf().also { it[0] = 0 }, key, vaultId)
            }.reason,
        )
        assertEquals(
            DamagedManifestException.Reason.TRUNCATED,
            assertFailsWith<DamagedManifestException> { ManifestContainer.open(good.copyOf(55), key, vaultId) }.reason,
        )
        assertFailsWith<UnsupportedFormatVersionException> {
            ManifestContainer.open(good.copyOf().also { it[4] = 2 }, key, vaultId)
        }
        key.close()
    }

    @Test
    fun wrongKeyOrVaultFails() {
        val key = VaultCrypto.randomKey()
        val other = VaultCrypto.randomKey()
        val sealed = ManifestContainer.seal(manifest, key, vaultId)
        assertTamperedNotDamaged { ManifestContainer.open(sealed, other, vaultId) }
        assertTamperedNotDamaged { ManifestContainer.open(sealed, key, ByteArray(16)) }
        key.close()
        other.close()
    }

    @Test
    fun anyBitFlipInTheSealedPartFails() {
        val key = VaultCrypto.randomKey()
        val sealed = ManifestContainer.seal(manifest, key, vaultId)
        for (byte in 8 until sealed.size) {
            val flipped = sealed.copyOf().also { it[byte] = (it[byte].toInt() xor 0x10).toByte() }
            assertTrue(runCatching { ManifestContainer.open(flipped, key, vaultId) }.exceptionOrNull() is VaultTamperedException, "byte $byte")
        }
        key.close()
    }

    private fun assertTamperedNotDamaged(block: () -> Unit) {
        val e = assertFailsWith<VaultTamperedException> { block() }
        assertFalse(e is DamagedManifestException, "expected an AEAD failure, got ${e.message}")
    }
}
