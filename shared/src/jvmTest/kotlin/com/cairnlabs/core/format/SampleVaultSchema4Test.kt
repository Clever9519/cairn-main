package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The fourth permanent test vector (docs/VAULT_FORMAT.md §12): manifest
 * schema 4, a PDF and a text file (P16.5).
 *
 * To regenerate on purpose (a §15 format event):
 * `VAULT_REGENERATE_VECTORS=1 ./gradlew :shared:jvmTest`.
 */
class SampleVaultSchema4Test {

    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
    private val dir = File(root, "schema4")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun committed(name: String) = File(dir, name).readBytes()
    private fun vault() = committed("sample.vault")

    private fun open(bytes: ByteArray): OpenedBackup =
        RecoveryPhrase.parse(PHRASE).use { BackupReader.open(MemorySource(bytes), it, enforceArgon2idFloor = false) }

    private fun readAll(reader: ItemContainerReader) = reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    private fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val generated = SampleVaultSchema4.generate()
        val files = mapOf("sample.vault" to generated.vault) + generated.expected.mapKeys { "expected/${it.key}" }
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            for ((name, bytes) in files) File(dir, name).apply { parentFile.mkdirs() }.writeBytes(bytes)
            println("Regenerated ${files.size} schema-4 test-vector files in $dir; phrase: ${generated.phrase}")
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
    fun opensAndBothFilesReadBackFieldByField() {
        open(vault()).use { backup ->
            assertTrue(backup.isComplete)
            val m = backup.manifest
            assertEquals(4L, m.schemaVersion)
            assertEquals(listOf(ManifestItem.MEDIA_FILE, ManifestItem.MEDIA_FILE), m.items.map { it.mediaType })
            assertEquals(listOf("Lease – 2026.pdf", "Café list.txt"), m.items.map { it.originalName })
            assertEquals(listOf("application/pdf", "text/plain"), m.items.map { it.mimeType })
            assertEquals(listOf(ManifestItem.SOURCE_IMPORT, ManifestItem.SOURCE_IMPORT), m.items.map { it.source })
            assertEquals(listOf(1L, 0L), m.items.map { it.pageCount })
            assertEquals(String(committed("expected/manifest.json"), Charsets.UTF_8), SampleVault.manifestJson(m))

            val (pdf, text) = m.items
            val pdfBytes = readAll(backup.openBlob(pdf))
            assertContentEquals(committed("expected/lease.pdf"), pdfBytes)
            assertEquals(pdfBytes.size.toLong(), pdf.plaintextSize)
            val textBytes = readAll(backup.openBlob(text))
            assertContentEquals(committed("expected/cafe-list.txt"), textBytes)
            assertEquals("Milk\nBread 🙂\n", String(textBytes, Charsets.UTF_8))
        }
    }

    /** Later tasks may open this with Android's PdfRenderer, so it has to be a real PDF. */
    @Test
    fun thePdfIsWellFormedWithCorrectXrefOffsets() {
        val bytes = committed("expected/lease.pdf")
        val s = String(bytes, Charsets.ISO_8859_1)
        assertTrue(bytes.size <= 600, "${bytes.size} bytes")
        assertTrue(s.startsWith("%PDF-1.4\n") && s.endsWith("\n%%EOF\n"))
        val xref = s.indexOf("\nxref\n") + 1
        assertEquals(xref, Regex("startxref\n(\\d+)\n").find(s)!!.groupValues[1].toInt())
        val entries = Regex("(\\d{10}) (\\d{5}) ([nf]) \n").findAll(s.substring(xref)).toList()
        assertEquals(6, entries.size)
        for (n in 1..5) {
            val offset = entries[n].groupValues[1].toInt()
            assertTrue(s.startsWith("$n 0 obj\n", offset), "xref entry $n points at $offset")
        }
        assertContentEquals(SampleVaultSchema4.PDF, bytes)
    }

    @Test
    fun theEarlierVectorsAreByteIdenticalToBefore() {
        assertEquals("52873345fdb05e6e958fd49798d2ec5812cc5919a10df1b96fbf207b7ed9fe42", sha256(File(root, "sample.vault")))
        assertEquals("daa2b97a185bfc33d024be814bedacf75d33442b8b03d2f05b2fc49d3c343dd5", sha256(File(root, "schema2/sample.vault")))
        assertEquals("e368b2a926324f5d30e75d4d98e24db99b5c1865545a51baba039313359cba58", sha256(File(root, "schema3/sample.vault")))
    }

    private companion object {
        /** Also in testvectors/schema4/README.md. */
        const val PHRASE = "midnight rifle rocket jar lend chat idea cycle hidden crouch song cat"
    }
}
