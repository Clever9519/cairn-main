package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.Crc32
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The permanent test-vector check of docs/VAULT_FORMAT.md §12.
 *
 * `testvectors/sample.vault` must open with its recovery phrase and reproduce
 * every expected byte, and the generator must reproduce every committed file
 * exactly. Changing any byte of `sample.vault` must make a test here fail.
 *
 * To regenerate on purpose (a §15 format event):
 * `VAULT_REGENERATE_VECTORS=1 ./gradlew :shared:jvmTest`.
 */
class SampleVaultTest {

    /**
     * Written out here, not taken from the generator, so a change to the
     * generator's entropy cannot silently pass. Also in testvectors/README.md.
     */
    private val phrase = PHRASE

    private val dir = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun committed(name: String) = File(dir, name).readBytes()
    private fun vault() = committed("sample.vault")

    private fun open(bytes: ByteArray): OpenedBackup =
        RecoveryPhrase.parse(phrase).use { BackupReader.open(MemorySource(bytes), it, enforceArgon2idFloor = false) }

    private fun readAll(reader: ItemContainerReader) = reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val generated = SampleVault.generate()
        val files = mapOf("sample.vault" to generated.vault) + generated.expected.mapKeys { "expected/${it.key}" }
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            for ((name, bytes) in files) File(dir, name).apply { parentFile.mkdirs() }.writeBytes(bytes)
            println("Regenerated ${files.size} test-vector files in $dir; phrase: ${generated.phrase}")
            return
        }
        assertEquals(phrase, generated.phrase, "the generator's phrase changed")
        for ((name, bytes) in files) {
            val file = File(dir, name)
            if (!file.exists()) fail("$name is missing; run with VAULT_REGENERATE_VECTORS=1 to create it")
            assertContentEquals(bytes, file.readBytes(), "$name differs from what the generator produces")
        }
    }

    @Test
    fun verifiesWithoutAnyKey() = assertTrue(BackupReader.verify(MemorySource(vault())))

    /** The core promise: open with the phrase, reproduce every expected byte. */
    @Test
    fun opensWithItsPhraseAndReproducesEveryExpectedByte() {
        open(vault()).use { backup ->
            assertTrue(backup.isComplete)
            assertEquals(SampleVault.RECOVERY_SLOT_INDEX, backup.header.recoverySlotIndex)
            val m = backup.manifest
            assertEquals(1L, m.schemaVersion)
            assertEquals(1L, m.generation)
            assertEquals(listOf("image/jpeg", "image/heic", "video/mp4"), m.items.map { it.mimeType })
            assertEquals(listOf(40_000L, 65_536L, 200_000L), m.items.map { it.plaintextSize })
            assertEquals(-86_400_000L, m.items[1].createdAt)
            assertEquals(null, m.items[1].thumbId)
            assertEquals("Été 🌅 2026", m.albums.single().name)
            assertEquals(m.items[2].id, m.albums.single().coverItemId)
            assertEquals(String(committed("expected/manifest.json"), Charsets.UTF_8), SampleVault.manifestJson(m))

            val (photoA, photoB, video) = m.items
            assertContentEquals(committed("expected/photo-a.bin"), readAll(backup.openBlob(photoA)))
            assertContentEquals(committed("expected/photo-a.thumb.bin"), readAll(backup.openThumbnail(photoA)!!))
            assertContentEquals(committed("expected/photo-b.bin"), readAll(backup.openBlob(photoB)))
            assertContentEquals(committed("expected/video.bin"), readAll(backup.openBlob(video)))
            assertContentEquals(committed("expected/video.thumb.bin"), readAll(backup.openThumbnail(video)!!))
        }
    }

    @Test
    fun wrongPhraseDoesNotOpenIt() {
        val wrong = RecoveryPhrase.generate().use { it.words().joinToString(" ") }
        RecoveryPhrase.parse(wrong).use { p ->
            assertFailsWith<WrongRecoveryPhraseException> {
                BackupReader.open(MemorySource(vault()), p, enforceArgon2idFloor = false)
            }
        }
    }

    /** The production path refuses the vector's below-floor parameters, as §12 requires. */
    @Test
    fun productionReaderRefusesTheVectorsParameters() {
        RecoveryPhrase.parse(phrase).use { p ->
            val e = assertFailsWith<DamagedBackupException> { BackupReader.open(MemorySource(vault()), p) }
            assertEquals(DamagedBackupException.Reason.PARAMETERS_OUT_OF_BOUNDS, e.reason)
        }
    }

    /** Any change, anywhere, makes [BackupReader.verify] fail. */
    @Test
    fun anyByteChangeFailsVerification() {
        val v = vault()
        for (position in (0 until v.size step 509) + listOf(v.size - 1)) {
            val flipped = v.copyOf().also { it[position] = (it[position].toInt() xor 0x01).toByte() }
            assertTrue(!BackupReader.verify(MemorySource(flipped)), "byte $position")
        }
    }

    /**
     * Stronger than the trailer: with the header CRC recomputed after each change
     * (and [BackupReader.open] never consults the trailer hash), every byte of
     * every structure must still be caught when the backup is opened and read in
     * full. Every header and framing byte is tried; chunk contents are sampled,
     * since one AEAD covers each chunk whole. The exceptions are the bytes no key
     * covers by design:
     * version and reserved fields readers ignore (§0), the backup's `created_at`
     * (display only), and slot padding (random by design, §2.2).
     */
    @Test
    fun everyStructuralByteIsAuthenticatedEvenWithTheTrailerRecomputed() {
        val v = vault()
        val ignored = mutableSetOf<Int>()
        ignored += listOf(3, 5, 6, 7) + (52..55) + (64..71) + (76..79) // backup header
        ignored += (80 + 72 until 80 + 128) // recovery slot padding
        val manifestAt = 216
        val manifestLength = VaultCrypto.readU64(v, 208).toInt()
        ignored += listOf(5, 6, 7).map { manifestAt + it } // manifest reserved
        val positions = mutableListOf<Int>()
        // CRC bytes (72..75) are recomputed, so flipping them proves nothing.
        // Every opslimit byte is included: since the §2.1 ceiling of 64 passes,
        // a flipped high bit is refused at once instead of running Argon2id for
        // millions of passes (which is how this test found the gap).
        positions += (0 until 72) + (76 until manifestAt + manifestLength)

        var p = manifestAt + manifestLength
        while (v[p].toInt() != 0) {
            val length = VaultCrypto.readU64(v, p + 17).toInt()
            val container = p + 25
            positions += (p until container) // section header
            positions += (container until container + 128) // container header
            positions += (container + 128 until container + length step 2039)
            positions += container + length - 1
            // blob_version, reserved, and min_reader_version 1 -> 0 (still readable).
            ignored += listOf(3, 4, 5, 6, 7, 44, 45, 46, 47).map { container + it }
            p = container + length
        }
        positions += (p until p + 25) // end marker

        for (position in positions) {
            val changed = v.copyOf().also { it[position] = (it[position].toInt() xor 0x01).toByte() }.withFixedCrc()
            val outcome = runCatching { open(changed).use { b -> readEverything(b) } }
            if (position in ignored) {
                assertTrue(outcome.isSuccess, "byte $position should be ignored: ${outcome.exceptionOrNull()}")
            } else if (position == 4 || position == manifestAt + 4) {
                // min_reader_version 1 -> 0 still reads; that is correct.
                assertTrue(outcome.isSuccess, "byte $position")
            } else {
                assertTrue(outcome.isFailure, "byte $position was accepted")
            }
        }
    }

    private fun readEverything(backup: OpenedBackup) {
        check(backup.isComplete && backup.missingThumbnails.isEmpty())
        for (item in backup.manifest.items) {
            readAll(backup.openBlob(item))
            backup.openThumbnail(item)?.let { readAll(it) }
        }
    }

    /** Recomputes the header CRC in place, so a header edit is not caught as mere corruption. */
    private fun ByteArray.withFixedCrc(): ByteArray = also { VaultCrypto.u32(Crc32.of(it, 0, 72)).copyInto(it, 72) }

    private companion object {
        const val PHRASE = "always garage good situate never caution oyster weekend unfair female race place"
    }
}
