package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The second permanent test vector (docs/VAULT_FORMAT.md §12), for manifest
 * schema 2 and its AUDIO media type (P18.1). [SampleVaultTest] keeps the first.
 *
 * To regenerate on purpose (a §15 format event):
 * `VAULT_REGENERATE_VECTORS=1 ./gradlew :shared:jvmTest`.
 */
class SampleVaultSchema2Test {

    private val dir = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"), "schema2")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun committed(name: String) = File(dir, name).readBytes()
    private fun vault() = committed("sample.vault")

    private fun open(bytes: ByteArray): OpenedBackup =
        RecoveryPhrase.parse(PHRASE).use { BackupReader.open(MemorySource(bytes), it, enforceArgon2idFloor = false) }

    private fun readAll(reader: ItemContainerReader) = reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val generated = SampleVaultSchema2.generate()
        val files = mapOf("sample.vault" to generated.vault) + generated.expected.mapKeys { "expected/${it.key}" }
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            for ((name, bytes) in files) File(dir, name).apply { parentFile.mkdirs() }.writeBytes(bytes)
            println("Regenerated ${files.size} schema-2 test-vector files in $dir; phrase: ${generated.phrase}")
            return
        }
        assertEquals(PHRASE, generated.phrase, "the generator's phrase changed")
        for ((name, bytes) in files) {
            val file = File(dir, name)
            if (!file.exists()) fail("$name is missing; run with VAULT_REGENERATE_VECTORS=1 to create it")
            assertContentEquals(bytes, file.readBytes(), "$name differs from what the generator produces")
        }
    }

    @Test
    fun verifiesWithoutAnyKey() = assertTrue(BackupReader.verify(MemorySource(vault())))

    @Test
    fun opensWithItsPhraseAndReproducesEveryExpectedByte() {
        open(vault()).use { backup ->
            assertTrue(backup.isComplete)
            assertEquals(SampleVaultSchema2.RECOVERY_SLOT_INDEX, backup.header.recoverySlotIndex)
            val m = backup.manifest
            assertEquals(2L, m.schemaVersion)
            assertEquals(listOf(ManifestItem.MEDIA_PHOTO, ManifestItem.MEDIA_AUDIO), m.items.map { it.mediaType })
            assertEquals(listOf("image/jpeg", "audio/aac"), m.items.map { it.mimeType })
            assertEquals(61_250L, m.items[1].durationMs)
            assertEquals(null, m.items[0].thumbId)
            assertEquals(String(committed("expected/manifest.json"), Charsets.UTF_8), SampleVault.manifestJson(m))

            val (photo, audio) = m.items
            assertContentEquals(committed("expected/photo.bin"), readAll(backup.openBlob(photo)))
            assertContentEquals(committed("expected/audio.bin"), readAll(backup.openBlob(audio)))
            assertContentEquals(committed("expected/audio.thumb.bin"), readAll(backup.openThumbnail(audio)!!))
        }
    }

    /** Raw protobuf check: the manifest really carries field 3 = 3 for the recording, as the wire table says. */
    @Test
    fun theAudioItemIsMediaType3OnTheWire() {
        val m = open(vault()).use { it.manifest }
        val bytes = ManifestCodec.encode(m)
        assertEquals(m, ManifestCodec.decode(bytes))
        // Item field 3 (media_type), varint: tag 0x18, then 3.
        val audioItem = ManifestCodec.encode(m.copy(items = listOf(m.items[1])))
        assertTrue(audioItem.toList().windowed(2).any { it == listOf(0x18.toByte(), 3.toByte()) })
    }

    private companion object {
        /** Written out here, not taken from the generator; also in testvectors/schema2/README.md. */
        const val PHRASE = "aim club zoo gain cargo sort swing roof tomato book unfair tank"
    }
}
