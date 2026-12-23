package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Builds `testvectors/schema2/sample.vault` (docs/VAULT_FORMAT.md §12): the
 * second test vector, made in P18.1 when manifest schema 2 added
 * `media_type` 3 = AUDIO. The first vector ([SampleVault]) is kept exactly as
 * it was, so both schemas stay tested (§15).
 *
 * Same rules as [SampleVault]: every random value from
 * `randombytes_buf_deterministic` with a stated seed, in the order
 * testvectors/schema2/README.md lists; contents synthetic. Changing anything
 * here changes the committed vectors, which is a format event.
 */
internal object SampleVaultSchema2 {

    /** 32 ASCII bytes each. */
    const val RANDOM_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/rng/2"
    const val CONTENT_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/sample.vault/data2"

    const val RECOVERY_OPSLIMIT = 1L
    const val RECOVERY_MEMLIMIT = 8192L

    /** Not 1 here either, for the same reason as the first vector (§10). */
    const val RECOVERY_SLOT_INDEX = 3

    const val BACKUP_CREATED_AT = 1_763_078_400_000L
    const val GENERATION = 1L
    const val SCHEMA_VERSION = 2L

    const val PHOTO_BYTES = 30_000 // one partial chunk
    const val AUDIO_BYTES = 100_000 // one full chunk and a 34,464-byte tail
    const val AUDIO_THUMB_BYTES = 2_000

    fun generate(): SampleVault.Generated {
        VaultCrypto.initialize()
        val random = Stream(RANDOM_SEED, 4096)
        val content = Stream(CONTENT_SEED, 1 shl 18)

        // Consumption order, part 1 (README): identifiers and recovery inputs.
        val vaultId = random.next(16)
        val recoverySalt = random.next(16)
        val recoveryEntropy = random.next(16)
        val photoId = ObjectId.of(random.next(16))
        val audioId = ObjectId.of(random.next(16))
        val audioThumbId = ObjectId.of(random.next(16))

        val photo = content.next(PHOTO_BYTES)
        val audio = content.next(AUDIO_BYTES)
        val audioThumb = content.next(AUDIO_THUMB_BYTES)

        val items = listOf(
            ItemSpec(
                id = photoId, thumbId = null, content = photo, thumbnail = null,
                mediaType = ManifestItem.MEDIA_PHOTO, mimeType = "image/jpeg",
                createdAt = 1_763_000_000_000, addedAt = 1_763_000_000_000, width = 1600, height = 1200,
            ),
            ItemSpec(
                id = audioId, thumbId = audioThumbId, content = audio, thumbnail = audioThumb,
                mediaType = ManifestItem.MEDIA_AUDIO, mimeType = "audio/aac",
                createdAt = 1_763_000_100_000, addedAt = 1_763_000_160_000, durationMs = 61_250,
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
                "photo.bin" to photo,
                "audio.bin" to audio,
                "audio.thumb.bin" to audioThumb,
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
