package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Builds `testvectors/sample.vault` (docs/VAULT_FORMAT.md §12) from fixed inputs.
 *
 * Every value the spec calls random comes from `randombytes_buf_deterministic`
 * with a stated seed, consumed in a fixed order that testvectors/README.md
 * lists. Item contents come from a second seed and are synthetic bytes, not
 * decodable media: the format does not look inside them.
 *
 * Changing anything here changes the committed vectors, which is a format event
 * (§15) — regenerate only on purpose.
 */
internal object SampleVault {

    /** 32 ASCII bytes each. */
    const val RANDOM_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/rng/1"
    const val CONTENT_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/data1"

    /** Far below the §2.1 floor on purpose, so the test is fast (§12). */
    const val RECOVERY_OPSLIMIT = 1L
    const val RECOVERY_MEMLIMIT = 8192L

    /** Not 1, v1's usual index, so an implementation that assumes 1 fails (§10). */
    const val RECOVERY_SLOT_INDEX = 5

    const val BACKUP_CREATED_AT = 1_762_732_800_000L
    const val GENERATION = 1L

    const val PHOTO_A_BYTES = 40_000 // one partial chunk
    const val PHOTO_A_THUMB_BYTES = 3_000
    const val PHOTO_B_BYTES = 65_536 // exactly one full chunk, no trailing empty chunk
    const val VIDEO_BYTES = 200_000 // three full chunks and a 3,392-byte tail
    const val VIDEO_THUMB_BYTES = 5_000

    const val ALBUM_NAME = "Été 🌅 2026" // non-ASCII on purpose: UTF-8 must round-trip

    class Generated(
        val vault: ByteArray,
        val phrase: String,
        val manifest: Manifest,
        /** Expected plaintexts by filename under testvectors/expected/. */
        val expected: Map<String, ByteArray>,
    )

    /** A seeded byte stream handed out in consecutive slices. */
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

    fun generate(): Generated {
        VaultCrypto.initialize()
        val random = Stream(RANDOM_SEED, 4096)
        val content = Stream(CONTENT_SEED, 1 shl 20)

        // Consumption order, part 1 (README): identifiers and recovery inputs.
        val vaultId = random.next(16)
        val recoverySalt = random.next(16)
        val recoveryEntropy = random.next(16)
        val photoAId = ObjectId.of(random.next(16))
        val photoBId = ObjectId.of(random.next(16))
        val videoId = ObjectId.of(random.next(16))
        val photoAThumbId = ObjectId.of(random.next(16))
        val videoThumbId = ObjectId.of(random.next(16))
        val albumId = ObjectId.of(random.next(16))

        val photoA = content.next(PHOTO_A_BYTES)
        val photoAThumb = content.next(PHOTO_A_THUMB_BYTES)
        val photoB = content.next(PHOTO_B_BYTES)
        val video = content.next(VIDEO_BYTES)
        val videoThumb = content.next(VIDEO_THUMB_BYTES)

        val items = listOf(
            ItemSpec(
                id = photoAId, thumbId = photoAThumbId, content = photoA, thumbnail = photoAThumb,
                mediaType = ManifestItem.MEDIA_PHOTO, mimeType = "image/jpeg",
                createdAt = 1_700_000_000_000, addedAt = 1_762_000_000_000,
                width = 4032, height = 3024, albumIds = listOf(albumId),
            ),
            ItemSpec(
                id = photoBId, thumbId = null, content = photoB, thumbnail = null,
                mediaType = ManifestItem.MEDIA_PHOTO, mimeType = "image/heic",
                createdAt = -86_400_000, // 1969-12-31: a negative sint64
                addedAt = 1_762_000_100_000, width = 3024, height = 4032, modifiedOnImport = true,
            ),
            ItemSpec(
                id = videoId, thumbId = videoThumbId, content = video, thumbnail = videoThumb,
                mediaType = ManifestItem.MEDIA_VIDEO, mimeType = "video/mp4",
                createdAt = 1_750_000_000_000, addedAt = 1_762_000_200_000,
                width = 1920, height = 1080, durationMs = 4000, albumIds = listOf(albumId),
            ),
        )
        val albums = listOf(Album(albumId, ALBUM_NAME, 1_762_000_300_000, videoId))

        // Consumption order, part 2: everything buildBackup draws (see its docs).
        val built = buildBackup(
            BackupSpec(
                vaultId = vaultId, recoveryEntropy = recoveryEntropy, recoverySalt = recoverySalt,
                recoveryOpsLimit = RECOVERY_OPSLIMIT, recoveryMemLimit = RECOVERY_MEMLIMIT,
                recoverySlotIndex = RECOVERY_SLOT_INDEX, createdAt = BACKUP_CREATED_AT,
                generation = GENERATION, items = items, albums = albums,
                schemaVersion = 1, // this vector predates schema 2 and is kept as it was (§15)
            ),
            random = random::next,
        )
        return Generated(
            vault = built.bytes,
            phrase = built.phrase,
            manifest = built.manifest,
            expected = linkedMapOf(
                "photo-a.bin" to photoA,
                "photo-a.thumb.bin" to photoAThumb,
                "photo-b.bin" to photoB,
                "video.bin" to video,
                "video.thumb.bin" to videoThumb,
                "manifest.json" to manifestJson(built.manifest).encodeToByteArray(),
            ),
        )
    }

    /**
     * The expected manifest as JSON, for another implementation to compare its
     * decoded manifest against. Field names are the spec's (§6.3); ids are
     * lowercase hex; absent optional ids are null.
     */
    fun manifestJson(m: Manifest): String {
        fun s(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        fun id(v: ObjectId?) = v?.let { s(it.toHex()) } ?: "null"
        val items = m.items.joinToString(",\n") { i ->
            """    {
      "id": ${id(i.id)},
      "thumb_id": ${id(i.thumbId)},
      "media_type": ${i.mediaType},
      "mime_type": ${s(i.mimeType)},
      "plaintext_size": ${i.plaintextSize},
      "created_at": ${i.createdAt},
      "added_at": ${i.addedAt},
      "width": ${i.width},
      "height": ${i.height},
      "duration_ms": ${i.durationMs},
      "album_ids": [${i.albumIds.joinToString(", ") { id(it) }}],
      "modified_on_import": ${i.modifiedOnImport}""" + (
                // Schema 3 (P18.3) fields, only in vectors made at schema 3 or later, so the first two stay as they were.
                if (m.schemaVersion >= 3) {
                    """,
      "title": ${s(i.title)},
      "preview": ${s(i.preview)},
      "note_kind": ${i.noteKind}"""
                } else {
                    ""
                }
                ) + (
                // Schema 4 (P16.5) fields, likewise only in vectors made at schema 4 or later.
                if (m.schemaVersion >= 4) {
                    """,
      "original_name": ${s(i.originalName)},
      "source": ${i.source},
      "page_count": ${i.pageCount}"""
                } else {
                    ""
                }
                ) + """
    }"""
        }
        val albums = m.albums.joinToString(",\n") { a ->
            """    {
      "id": ${id(a.id)},
      "name": ${s(a.name)},
      "created_at": ${a.createdAt},
      "cover_item_id": ${id(a.coverItemId)}
    }"""
        }
        return """{
  "schema_version": ${m.schemaVersion},
  "generation": ${m.generation},
  "items": [
$items
  ],
  "albums": [
$albums
  ]
}
"""
    }
}
