package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.DamagedBackupException.Reason
import com.cairnlabs.core.io.Crc32
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The backup file of docs/VAULT_FORMAT.md §10: writer, keyless verify, and open with the phrase. */
class BackupTest {

    // The fields below draw random ids from libsodium when the class is
    // constructed, which is before @BeforeTest runs. Without this, the class
    // passed only when an earlier test in the same process had loaded
    // libsodium, and failed when run on its own.
    init {
        VaultCrypto.initialize()
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val chunk = 65_536
    private val photo = ItemSpec(ObjectId.random(), ObjectId.random(), Random(1).nextBytes(5000), Random(2).nextBytes(700))
    private val video = ItemSpec(
        ObjectId.random(), ObjectId.random(), Random(3).nextBytes(2 * chunk + 10), Random(4).nextBytes(900),
        mediaType = ManifestItem.MEDIA_VIDEO, mimeType = "video/mp4", durationMs = 1234,
    )
    private val noThumb = ItemSpec(ObjectId.random(), null, Random(5).nextBytes(chunk), null)
    private val album = Album(ObjectId.random(), "Trip", 10, video.id)

    private fun spec(
        slotIndex: Int = 1,
        ops: Long = 2,
        mem: Long = VaultCrypto.MEMLIMIT_MIN,
        omitBlobs: Set<ObjectId> = emptySet(),
        omitThumbs: Set<ObjectId> = emptySet(),
        entropy: ByteArray = VaultCrypto.randomBytes(16),
    ) = BackupSpec(
        vaultId = VaultCrypto.randomBytes(16), recoveryEntropy = entropy,
        recoverySalt = VaultCrypto.randomBytes(16), recoveryOpsLimit = ops, recoveryMemLimit = mem,
        recoverySlotIndex = slotIndex, createdAt = 1_762_000_000_000, generation = 3,
        items = listOf(photo, video, noThumb), albums = listOf(album),
        omitBlobsOf = omitBlobs, omitThumbnailsOf = omitThumbs,
    )

    private fun open(bytes: ByteArray, phrase: String) =
        RecoveryPhrase.parse(phrase).use { BackupReader.open(MemorySource(bytes), it) }

    private fun readAll(reader: com.cairnlabs.core.crypto.ItemContainerReader): ByteArray =
        reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    /** Rewrites the header CRC and the trailer after an edit, so only the edit itself can be caught. */
    private fun ByteArray.resealed(): ByteArray {
        val b = copyOf()
        VaultCrypto.u32(Crc32.of(b, 0, 72)).copyInto(b, 72)
        val digest = VaultCrypto.hash(b.copyOf(b.size - 32))
        digest.copyInto(b, b.size - 32)
        return b
    }

    // ---- Round trip and layout -------------------------------------------------

    @Test
    fun backupRoundTripsEveryItemAndThumbnail() {
        val built = buildBackup(spec())
        assertTrue(BackupReader.verify(MemorySource(built.bytes)))
        open(built.bytes, built.phrase).use { backup ->
            assertEquals(built.manifest, backup.manifest)
            assertTrue(backup.isComplete)
            assertTrue(backup.missingThumbnails.isEmpty())
            for (spec in listOf(photo, video, noThumb)) {
                val item = backup.manifest.items.single { it.id == spec.id }
                assertContentEquals(spec.content, readAll(backup.openBlob(item)))
                val thumb = backup.openThumbnail(item)
                if (spec.thumbnail == null) assertNull(thumb) else assertContentEquals(spec.thumbnail, readAll(thumb!!))
            }
        }
    }

    @Test
    fun headerSlotManifestAndTrailerSitWhereTheSpecSays() {
        val s = spec(slotIndex = 5)
        val b = buildBackup(s).bytes
        assertContentEquals("VBK".encodeToByteArray(), b.copyOf(3))
        assertEquals(1, b[3].toInt())
        assertEquals(1, b[4].toInt())
        assertEquals(80L, VaultCrypto.readU32(b, 8))
        assertEquals(1L, VaultCrypto.readU32(b, 12) and 0xFFFF, "kdf_algorithm_id")
        assertEquals(5L, VaultCrypto.readU32(b, 14) and 0xFFFF, "recovery_slot_index")
        assertContentEquals(s.vaultId, b.copyOfRange(16, 32))
        assertContentEquals(s.recoverySalt, b.copyOfRange(32, 48))
        assertEquals(2L, VaultCrypto.readU32(b, 48))
        assertEquals(VaultCrypto.MEMLIMIT_MIN, VaultCrypto.readU64(b, 56))
        assertEquals(1_762_000_000_000L, VaultCrypto.readU64(b, 64))
        assertEquals(Crc32.of(b, 0, 72), VaultCrypto.readU32(b, 72))

        // Manifest length at 80 + 128, then the manifest container's magic.
        val manifestLength = VaultCrypto.readU64(b, 208).toInt()
        assertContentEquals("VLM".encodeToByteArray(), b.copyOfRange(216, 219))

        // First section: the photo's blob, a "VLB" container.
        val first = 216 + manifestLength
        assertEquals(1, b[first].toInt())
        assertContentEquals(photo.id.toByteArray(), b.copyOfRange(first + 1, first + 17))
        assertContentEquals("VLB".encodeToByteArray(), b.copyOfRange(first + 25, first + 28))

        // Trailer: magic, total length, BLAKE2b of everything before the hash.
        assertContentEquals("VBKEND".encodeToByteArray(), b.copyOfRange(b.size - 46, b.size - 40))
        assertEquals(b.size.toLong(), VaultCrypto.readU64(b, b.size - 40))
        assertContentEquals(VaultCrypto.hash(b.copyOf(b.size - 32)), b.copyOfRange(b.size - 32, b.size))
        // End marker right before the trailer.
        assertContentEquals(ByteArray(25), b.copyOfRange(b.size - 71, b.size - 46))
    }

    /** §10 as clarified: each item's blob then its thumbnail, in manifest order, ids = container ids. */
    @Test
    fun sectionsFollowManifestOrderBlobThenThumbnail() {
        val b = buildBackup(spec()).bytes
        var p = 216 + VaultCrypto.readU64(b, 208).toInt()
        val seen = mutableListOf<Pair<Int, ObjectId>>()
        while (b[p].toInt() != 0) {
            seen += (b[p].toInt() to ObjectId.of(b.copyOfRange(p + 1, p + 17)))
            p += 25 + VaultCrypto.readU64(b, p + 17).toInt()
        }
        assertEquals(
            listOf(1 to photo.id, 2 to photo.thumbId!!, 1 to video.id, 2 to video.thumbId!!, 1 to noThumb.id),
            seen,
        )
    }

    // ---- Keyless verification -------------------------------------------------

    @Test
    fun verifyCatchesAnyChangeTruncationOrExtension() {
        val b = buildBackup(spec()).bytes
        for (position in listOf(0, 10, 79, 80, 150, 210, 300, b.size / 2, b.size - 50, b.size - 40, b.size - 1)) {
            val flipped = b.copyOf().also { it[position] = (it[position].toInt() xor 1).toByte() }
            assertFalse(BackupReader.verify(MemorySource(flipped)), "byte $position")
        }
        assertFalse(BackupReader.verify(MemorySource(b.copyOf(b.size - 1))))
        assertFalse(BackupReader.verify(MemorySource(b + byteArrayOf(0))))
        assertFalse(BackupReader.verify(MemorySource(ByteArray(10))))
    }

    // ---- Opening with the phrase ------------------------------------------------

    @Test
    fun wrongPhraseIsReportedAsSuch() {
        val built = buildBackup(spec())
        val other = RecoveryPhrase.generate().use { it.words().joinToString(" ") }
        assertFailsWith<WrongRecoveryPhraseException> { open(built.bytes, other) }
    }

    /** §10: the index is in the slot's associated data, so a wrong one cannot open it. */
    @Test
    fun recoverySlotIndexMatters() {
        val built = buildBackup(spec(slotIndex = 5))
        val edited = built.bytes.copyOf().also { VaultCrypto.u16(1).copyInto(it, 14) }.resealed()
        assertFailsWith<WrongRecoveryPhraseException> { open(edited, built.phrase) }
    }

    @Test
    fun corruptHeaderIsDamageNotAWrongPhrase() {
        val built = buildBackup(spec())
        val flipped = built.bytes.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }
        assertEquals(Reason.BAD_CRC, assertFailsWith<DamagedBackupException> { open(flipped, built.phrase) }.reason)
    }

    @Test
    fun recoveryParametersOutsideTheBoundsAreRefused() {
        val entropy = VaultCrypto.randomBytes(16)
        val belowFloor = buildBackup(spec(ops = 1, mem = 8192, entropy = entropy))
        assertEquals(
            Reason.PARAMETERS_OUT_OF_BOUNDS,
            assertFailsWith<DamagedBackupException> { open(belowFloor.bytes, belowFloor.phrase) }.reason,
        )
        // The test-vector path accepts them.
        RecoveryPhrase.parse(belowFloor.phrase).use { phrase ->
            BackupReader.open(MemorySource(belowFloor.bytes), phrase, enforceArgon2idFloor = false).close()
        }
        val hugeMemory = buildBackup(spec()).bytes.copyOf().also { VaultCrypto.u64(1L shl 40).copyInto(it, 56) }.resealed()
        assertEquals(
            Reason.PARAMETERS_OUT_OF_BOUNDS,
            assertFailsWith<DamagedBackupException> { open(hugeMemory, belowFloor.phrase) }.reason,
        )
    }

    /**
     * §2.1's ceiling on passes. Refused on the production path and on the
     * test-vector path alike, before Argon2id runs: the u32 maximum would
     * otherwise hang the reader for days.
     */
    @Test
    fun opslimitAboveTheCeilingIsRefusedOnEveryPath() {
        val built = buildBackup(spec())
        for (ops in listOf(VaultCrypto.OPSLIMIT_MAX + 1, 0xFFFF_FFFFL)) {
            val hostile = built.bytes.copyOf().also { VaultCrypto.u32(ops).copyInto(it, 48) }.resealed()
            assertEquals(
                Reason.PARAMETERS_OUT_OF_BOUNDS,
                assertFailsWith<DamagedBackupException> { open(hostile, built.phrase) }.reason,
                "production path, ops $ops",
            )
            RecoveryPhrase.parse(built.phrase).use { phrase ->
                assertEquals(
                    Reason.PARAMETERS_OUT_OF_BOUNDS,
                    assertFailsWith<DamagedBackupException> {
                        BackupReader.open(MemorySource(hostile), phrase, enforceArgon2idFloor = false)
                    }.reason,
                    "test-vector path, ops $ops",
                )
            }
        }
        // 64 itself is allowed: it is what calibration may write.
        val atCeiling = buildBackup(spec(ops = VaultCrypto.OPSLIMIT_MAX))
        open(atCeiling.bytes, atCeiling.phrase).close()
    }

    @Test
    fun newerBackupAsksForAnUpdate() {
        val built = buildBackup(spec())
        val newer = built.bytes.copyOf().also { it[4] = 2 }.resealed()
        assertFailsWith<UnsupportedFormatVersionException> { open(newer, built.phrase) }
    }

    @Test
    fun missingBlobsAndThumbnailsAreReportedNotHidden() {
        val built = buildBackup(spec(omitBlobs = setOf(video.id), omitThumbs = setOf(photo.id)))
        open(built.bytes, built.phrase).use { backup ->
            assertFalse(backup.isComplete)
            assertEquals(listOf(video.id), backup.missingBlobs)
            assertEquals(listOf(photo.id), backup.missingThumbnails)
            assertFailsWith<IllegalStateException> { backup.openBlob(backup.manifest.items.single { it.id == video.id }) }
        }
    }

    /** §10: a reader must skip unknown section types using the length field. */
    @Test
    fun unknownSectionTypesAreSkipped() {
        val built = buildBackup(spec())
        val b = built.bytes
        val insertAt = 216 + VaultCrypto.readU64(b, 208).toInt()
        val unknown = byteArrayOf(7) + ByteArray(16) { 9 } + VaultCrypto.u64(3) + byteArrayOf(1, 2, 3)
        val withUnknown = (b.copyOf(insertAt) + unknown + b.copyOfRange(insertAt, b.size)).fixTotal().resealed()
        assertTrue(BackupReader.verify(MemorySource(withUnknown)))
        open(withUnknown, built.phrase).use { backup ->
            assertTrue(backup.isComplete)
            assertContentEquals(photo.content, readAll(backup.openBlob(backup.manifest.items.first())))
        }
    }

    @Test
    fun brokenFramingIsDamage() {
        val built = buildBackup(spec())
        val b = built.bytes
        val first = 216 + VaultCrypto.readU64(b, 208).toInt()

        val overrun = b.copyOf().also { VaultCrypto.u64(Long.MAX_VALUE / 2).copyInto(it, first + 17) }.resealed()
        assertEquals(Reason.BAD_SECTION, assertFailsWith<DamagedBackupException> { open(overrun, built.phrase) }.reason)

        val badEnd = b.copyOf().also { it[it.size - 70] = 1 }.resealed() // a byte of the end marker's id
        assertEquals(Reason.BAD_SECTION, assertFailsWith<DamagedBackupException> { open(badEnd, built.phrase) }.reason)

        val sectionLength = 25 + VaultCrypto.readU64(b, first + 17).toInt()
        val duplicated = (b.copyOf(first + sectionLength) + b.copyOfRange(first, b.size)).fixTotal().resealed()
        assertEquals(Reason.DUPLICATE_SECTION, assertFailsWith<DamagedBackupException> { open(duplicated, built.phrase) }.reason)

        val badManifestLength = b.copyOf().also { VaultCrypto.u64(1L shl 40).copyInto(it, 208) }.resealed()
        assertEquals(Reason.BAD_MANIFEST_LENGTH, assertFailsWith<DamagedBackupException> { open(badManifestLength, built.phrase) }.reason)

        val badTrailer = b.copyOf().also { VaultCrypto.u64(5).copyInto(it, it.size - 40) }
        assertEquals(Reason.BAD_TRAILER, assertFailsWith<DamagedBackupException> { open(badTrailer, built.phrase) }.reason)
    }

    /** A section's bytes are authenticated when read even if the trailer was recomputed. */
    @Test
    fun tamperedSectionFailsWhenRead() {
        val built = buildBackup(spec())
        val b = built.bytes
        val first = 216 + VaultCrypto.readU64(b, 208).toInt()
        val tampered = b.copyOf().also { it[first + 25 + 200] = (it[first + 25 + 200].toInt() xor 1).toByte() }.resealed()
        open(tampered, built.phrase).use { backup ->
            assertFailsWith<VaultTamperedException> { readAll(backup.openBlob(backup.manifest.items.first())) }
        }
    }

    @Test
    fun closingTheBackupWipesTheKeys() {
        val built = buildBackup(spec())
        val backup = open(built.bytes, built.phrase)
        backup.close()
        assertTrue(backup.keys.isClosed)
    }

    /** Updates `total_bytes` after an insertion. */
    private fun ByteArray.fixTotal(): ByteArray = copyOf().also { VaultCrypto.u64(size.toLong()).copyInto(it, size - 40) }
}
