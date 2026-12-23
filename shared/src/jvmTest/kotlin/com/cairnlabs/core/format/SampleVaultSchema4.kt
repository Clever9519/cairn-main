package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Builds `testvectors/schema4/sample.vault` (docs/VAULT_FORMAT.md §12): the
 * fourth test vector, made in P16.5 when manifest schema 4 added
 * `media_type` 4 = FILE and the item fields `original_name` (16), `source`
 * (25) and `page_count` (26). The first three vectors are kept exactly as
 * they were.
 *
 * The contents are real files, stored as they came in: a one-page PDF and a
 * UTF-8 text file. Random values come from `randombytes_buf_deterministic` in
 * the order testvectors/schema4/README.md lists.
 */
internal object SampleVaultSchema4 {

    const val RANDOM_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/rng/4"

    const val RECOVERY_OPSLIMIT = 1L
    const val RECOVERY_MEMLIMIT = 8192L
    const val RECOVERY_SLOT_INDEX = 4
    const val BACKUP_CREATED_AT = 1_763_164_800_000L
    const val GENERATION = 1L
    const val SCHEMA_VERSION = 4L

    /** En dash on purpose: the name must round-trip as UTF-8. */
    const val PDF_NAME = "Lease – 2026.pdf"
    const val TEXT_NAME = "Café list.txt"

    /** A genuinely valid one-page PDF, 580 bytes; the test checks its xref offsets and `startxref`. */
    val PDF: ByteArray = listOf(
        "%PDF-1.4",
        "1 0 obj", "<< /Type /Catalog /Pages 2 0 R >>", "endobj",
        "2 0 obj", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "endobj",
        "3 0 obj",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        "endobj",
        "4 0 obj", "<< /Length 36 >>", "stream", "BT /F1 18 Tf 20 100 Td (Lease) Tj ET", "endstream", "endobj",
        "5 0 obj", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>", "endobj",
        "xref", "0 6",
        "0000000000 65535 f ",
        "0000000009 00000 n ",
        "0000000058 00000 n ",
        "0000000115 00000 n ",
        "0000000241 00000 n ",
        "0000000327 00000 n ",
        "trailer", "<< /Size 6 /Root 1 0 R >>",
        "startxref", "397",
        "%%EOF",
    ).joinToString("\n", postfix = "\n").encodeToByteArray()

    val TEXT: ByteArray = "Milk\nBread 🙂\n".encodeToByteArray()

    fun generate(): SampleVault.Generated {
        VaultCrypto.initialize()
        val random = Stream(RANDOM_SEED, 4096)

        // Consumption order, part 1 (README): identifiers and recovery inputs.
        val vaultId = random.next(16)
        val recoverySalt = random.next(16)
        val recoveryEntropy = random.next(16)
        val pdfId = ObjectId.of(random.next(16))
        val textId = ObjectId.of(random.next(16))

        val items = listOf(
            ItemSpec(
                id = pdfId, thumbId = null, content = PDF, thumbnail = null,
                mediaType = ManifestItem.MEDIA_FILE, mimeType = "application/pdf",
                createdAt = 1_763_090_000_000, addedAt = 1_763_100_000_000,
                originalName = PDF_NAME, source = ManifestItem.SOURCE_IMPORT, pageCount = 1,
            ),
            ItemSpec(
                id = textId, thumbId = null, content = TEXT, thumbnail = null,
                mediaType = ManifestItem.MEDIA_FILE, mimeType = "text/plain",
                createdAt = 1_763_090_500_000, addedAt = 1_763_100_500_000,
                originalName = TEXT_NAME, source = ManifestItem.SOURCE_IMPORT, pageCount = 0,
            ),
        )

        // Consumption order, part 2: everything buildBackup draws.
        val built = buildBackup(
            BackupSpec(
                vaultId = vaultId, recoveryEntropy = recoveryEntropy, recoverySalt = recoverySalt,
                recoveryOpsLimit = RECOVERY_OPSLIMIT, recoveryMemLimit = RECOVERY_MEMLIMIT,
                recoverySlotIndex = RECOVERY_SLOT_INDEX, createdAt = BACKUP_CREATED_AT,
                generation = GENERATION, items = items, albums = emptyList(),
                schemaVersion = SCHEMA_VERSION,
            ),
            random = random::next,
        )
        return SampleVault.Generated(
            vault = built.bytes,
            phrase = built.phrase,
            manifest = built.manifest,
            expected = linkedMapOf(
                "lease.pdf" to PDF,
                "cafe-list.txt" to TEXT,
                "manifest.json" to SampleVault.manifestJson(built.manifest).encodeToByteArray(),
            ),
        )
    }

    private class Stream(seed: String, total: Int) {
        private val bytes = VaultCrypto.randomBytesDeterministic(total, seed.encodeToByteArray().also {
            check(it.size == 32) { "seed must be 32 bytes" }
        })
        private var position = 0

        fun next(n: Int): ByteArray {
            check(position + n <= bytes.size) { "seeded stream exhausted" }
            return bytes.copyOfRange(position, position + n).also { position += n }
        }
    }
}
