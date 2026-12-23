package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Builds `testvectors/schema3/sample.vault` (docs/VAULT_FORMAT.md §12): the
 * third test vector, made in P18.3 when manifest schema 3 added `media_type`
 * 5 = NOTE, the item fields `title`, `preview` and `note_kind`, and the note
 * payload (§6.5). The first two vectors are kept exactly as they were.
 *
 * Unlike the others, the items' contents are real: each is a [NotePayload]
 * as [NotePayloadCodec] encodes it, so the vector checks the payload's bytes
 * too. Random values come from `randombytes_buf_deterministic` in the order
 * testvectors/schema3/README.md lists.
 */
internal object SampleVaultSchema3 {

    const val RANDOM_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/rng/3"

    const val RECOVERY_OPSLIMIT = 1L
    const val RECOVERY_MEMLIMIT = 8192L
    const val RECOVERY_SLOT_INDEX = 4
    const val BACKUP_CREATED_AT = 1_763_164_800_000L
    const val GENERATION = 1L
    const val SCHEMA_VERSION = 3L

    /** Non-ASCII, a newline and a quote on purpose: UTF-8 and the JSON must round-trip. */
    val TEXT_NOTE = NotePayload(
        kind = NoteKind.TEXT,
        title = "Café \"door\" code",
        body = "Front door: 4417\nGate: ask Priya 🙂",
        editedAt = 1_763_100_000_000,
    )

    val CHECKLIST_NOTE = NotePayload(
        kind = NoteKind.CHECKLIST,
        title = "Before the trip",
        checklist = listOf(ChecklistEntry("Passport", done = true), ChecklistEntry("Insurance card", done = false)),
        editedAt = 1_763_100_500_000,
    )

    fun generate(): SampleVault.Generated {
        VaultCrypto.initialize()
        val random = Stream(RANDOM_SEED, 4096)

        // Consumption order, part 1 (README): identifiers and recovery inputs.
        val vaultId = random.next(16)
        val recoverySalt = random.next(16)
        val recoveryEntropy = random.next(16)
        val textId = ObjectId.of(random.next(16))
        val checklistId = ObjectId.of(random.next(16))

        val text = NotePayloadCodec.encode(TEXT_NOTE)
        val checklist = NotePayloadCodec.encode(CHECKLIST_NOTE)
        val items = listOf(
            ItemSpec(
                id = textId, thumbId = null, content = text, thumbnail = null,
                mediaType = ManifestItem.MEDIA_NOTE, mimeType = NotePayloadCodec.MIME_TYPE,
                createdAt = 1_763_090_000_000, addedAt = TEXT_NOTE.editedAt,
                title = TEXT_NOTE.title, preview = TEXT_NOTE.preview(), noteKind = NoteKind.TEXT,
            ),
            ItemSpec(
                id = checklistId, thumbId = null, content = checklist, thumbnail = null,
                mediaType = ManifestItem.MEDIA_NOTE, mimeType = NotePayloadCodec.MIME_TYPE,
                createdAt = 1_763_090_500_000, addedAt = CHECKLIST_NOTE.editedAt,
                title = CHECKLIST_NOTE.title, preview = CHECKLIST_NOTE.preview(), noteKind = NoteKind.CHECKLIST,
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
                "note-text.bin" to text,
                "note-checklist.bin" to checklist,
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
