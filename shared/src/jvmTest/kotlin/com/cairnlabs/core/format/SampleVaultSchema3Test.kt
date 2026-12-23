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
 * The third permanent test vector (docs/VAULT_FORMAT.md §12): manifest
 * schema 3, two notes, and the note payload's own bytes (§6.5, P18.3).
 *
 * To regenerate on purpose (a §15 format event):
 * `VAULT_REGENERATE_VECTORS=1 ./gradlew :shared:jvmTest`.
 */
class SampleVaultSchema3Test {

    private val dir = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"), "schema3")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun committed(name: String) = File(dir, name).readBytes()
    private fun vault() = committed("sample.vault")

    private fun open(bytes: ByteArray): OpenedBackup =
        RecoveryPhrase.parse(PHRASE).use { BackupReader.open(MemorySource(bytes), it, enforceArgon2idFloor = false) }

    private fun readAll(reader: ItemContainerReader) = reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val generated = SampleVaultSchema3.generate()
        val files = mapOf("sample.vault" to generated.vault) + generated.expected.mapKeys { "expected/${it.key}" }
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            for ((name, bytes) in files) File(dir, name).apply { parentFile.mkdirs() }.writeBytes(bytes)
            println("Regenerated ${files.size} schema-3 test-vector files in $dir; phrase: ${generated.phrase}")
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
    fun opensAndBothNotesReadBackField_by_field() {
        open(vault()).use { backup ->
            assertTrue(backup.isComplete)
            val m = backup.manifest
            assertEquals(3L, m.schemaVersion)
            assertEquals(listOf(ManifestItem.MEDIA_NOTE, ManifestItem.MEDIA_NOTE), m.items.map { it.mediaType })
            assertEquals(listOf(NoteKind.TEXT, NoteKind.CHECKLIST), m.items.map { it.noteKind })
            assertEquals("Café \"door\" code", m.items[0].title)
            assertEquals("Front door: 4417\nGate: ask Priya 🙂", m.items[0].preview)
            assertEquals("☑ Passport\n☐ Insurance card", m.items[1].preview)
            assertEquals(String(committed("expected/manifest.json"), Charsets.UTF_8), SampleVault.manifestJson(m))

            val (text, checklist) = m.items
            val textBytes = readAll(backup.openBlob(text))
            assertContentEquals(committed("expected/note-text.bin"), textBytes)
            assertEquals(SampleVaultSchema3.TEXT_NOTE, NotePayloadCodec.decode(textBytes))
            val checklistBytes = readAll(backup.openBlob(checklist))
            assertContentEquals(committed("expected/note-checklist.bin"), checklistBytes)
            assertEquals(SampleVaultSchema3.CHECKLIST_NOTE, NotePayloadCodec.decode(checklistBytes))
        }
    }

    /** §6.5's table on the wire, byte by byte, for the checklist note. */
    @Test
    fun theChecklistPayloadIsTheSpecsWireBytes() {
        val bytes = committed("expected/note-checklist.bin")
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        val title = "Before the trip".encodeToByteArray()
        val row1 = b(0x0A, 8) + "Passport".encodeToByteArray() + b(0x10, 0x01) // 1 text, 2 done = true
        val row2 = b(0x0A, 14) + "Insurance card".encodeToByteArray() // done = false is not written
        val expected = b(0x08, 0x02) + //                                 1 kind = 2 (checklist)
            b(0x12, title.size) + title + //                              2 title
            b(0x22, row1.size) + row1 + b(0x22, row2.size) + row2 + //     4 checklist, twice
            b(0x40) + VaultCryptoVarint.zigzag(1_763_100_500_000) //       8 edited_at, sint64
        assertContentEquals(expected, bytes)
    }

    private object VaultCryptoVarint {
        fun zigzag(v: Long): ByteArray {
            var z = (v shl 1) xor (v shr 63)
            val out = ArrayList<Byte>()
            while (true) {
                if (z and 0x7FL.inv() == 0L) {
                    out += z.toByte()
                    return out.toByteArray()
                }
                out += ((z and 0x7F) or 0x80).toByte()
                z = z ushr 7
            }
        }
    }

    private companion object {
        /** Also in testvectors/schema3/README.md. */
        const val PHRASE = "giraffe tip equip reunion rubber curious sport scheme swift true tennis wait"
    }
}
