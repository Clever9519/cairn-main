package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.ItemContainerWriter
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultKeys

/** One item to put in a test backup. */
internal class ItemSpec(
    val id: ObjectId,
    val thumbId: ObjectId?,
    val content: ByteArray,
    val thumbnail: ByteArray?,
    val mediaType: Long = ManifestItem.MEDIA_PHOTO,
    val mimeType: String = "image/jpeg",
    val createdAt: Long = 0,
    val addedAt: Long = 0,
    val width: Long = 0,
    val height: Long = 0,
    val durationMs: Long = 0,
    val albumIds: List<ObjectId> = emptyList(),
    val modifiedOnImport: Boolean = false,
    val title: String = "",
    val preview: String = "",
    val noteKind: Long = 0,
    val originalName: String = "",
    val source: Long = 0,
    val pageCount: Long = 0,
) {
    fun toManifestItem() = ManifestItem(
        id = id, thumbId = thumbId, mediaType = mediaType, mimeType = mimeType,
        plaintextSize = content.size.toLong(), createdAt = createdAt, addedAt = addedAt,
        width = width, height = height, durationMs = durationMs, albumIds = albumIds,
        modifiedOnImport = modifiedOnImport, title = title, preview = preview, noteKind = noteKind,
        originalName = originalName, source = source, pageCount = pageCount,
    )
}

/** Everything that defines a test backup apart from the randomness consumed while building it. */
internal class BackupSpec(
    val vaultId: ByteArray,
    val recoveryEntropy: ByteArray,
    val recoverySalt: ByteArray,
    val recoveryOpsLimit: Long,
    val recoveryMemLimit: Long,
    val recoverySlotIndex: Int,
    val createdAt: Long,
    val generation: Long,
    val items: List<ItemSpec>,
    val albums: List<Album>,
    /** Leave these out of the sections, to test incomplete backups. */
    val omitBlobsOf: Set<ObjectId> = emptySet(),
    val omitThumbnailsOf: Set<ObjectId> = emptySet(),
    /** The manifest's `schema_version`; the first test vector pins 1 (§12). */
    val schemaVersion: Long = Manifest.SCHEMA_VERSION,
)

internal class BuiltBackup(val bytes: ByteArray, val manifest: Manifest, val phrase: String)

/**
 * Builds a complete backup exactly as the app will: new VMK, recovery slot,
 * sealed manifest, and each item's blob then thumbnail sealed in manifest order
 * and copied into the backup by [BackupWriter].
 *
 * [random] is consumed in this order, which the test-vector README documents:
 * VMK (32); recovery slot nonce (24) and padding (56); manifest nonce (24); then
 * for every container in backup order, content key (32), nonce prefix (16) and
 * key nonce (24).
 */
internal fun buildBackup(spec: BackupSpec, random: (Int) -> ByteArray = VaultCrypto::randomBytes): BuiltBackup {
    val phrase = RecoveryPhrase.fromEntropy(spec.recoveryEntropy)
    val keys = VaultKeys.create(random)
    try {
        val slot = phrase.deriveRecoveryKeyUnbounded(spec.recoverySalt, spec.recoveryOpsLimit, spec.recoveryMemLimit)
            .let { recoveryKey ->
                try {
                    keys.useVmk { vmk ->
                        KeySlots.seal(
                            recoveryKey, vmk, spec.vaultId, spec.recoverySlotIndex, spec.recoverySalt,
                            spec.recoveryOpsLimit, spec.recoveryMemLimit, random,
                        )
                    }
                } finally {
                    recoveryKey.close()
                }
            }
        val manifest = Manifest(spec.generation, spec.items.map { it.toManifestItem() }, spec.albums, spec.schemaVersion)
        val manifestContainer = ManifestContainer.seal(manifest, keys.indexKey, spec.vaultId, random)

        val out = MemorySink()
        val header = BackupHeader(
            vaultId = spec.vaultId,
            recoverySlotIndex = spec.recoverySlotIndex,
            recoverySalt = spec.recoverySalt,
            recoveryOpsLimit = spec.recoveryOpsLimit,
            recoveryMemLimit = spec.recoveryMemLimit,
            createdAt = spec.createdAt,
        )
        val writer = BackupWriter(out, header, slot, manifestContainer)
        for (item in spec.items) {
            val blob = sealContainer(ItemKind.BLOB, spec.vaultId, item.id, item.content, keys, random)
            if (item.id !in spec.omitBlobsOf) writer.writeSection(BackupFormat.TYPE_BLOB, item.id, MemorySource(blob))
            val thumbId = item.thumbId
            if (thumbId != null && item.thumbnail != null) {
                val thumb = sealContainer(ItemKind.THUMBNAIL, spec.vaultId, thumbId, item.thumbnail, keys, random)
                if (item.id !in spec.omitThumbnailsOf) {
                    writer.writeSection(BackupFormat.TYPE_THUMBNAIL, thumbId, MemorySource(thumb))
                }
            }
        }
        writer.finish()
        return BuiltBackup(out.toByteArray(), manifest, phrase.words().joinToString(" "))
    } finally {
        keys.close()
        phrase.close()
    }
}

private fun sealContainer(
    kind: ItemKind,
    vaultId: ByteArray,
    id: ObjectId,
    content: ByteArray,
    keys: VaultKeys,
    random: (Int) -> ByteArray,
): ByteArray {
    val sink = MemorySink()
    ItemContainerWriter(sink, kind, vaultId, id.toByteArray(), keys.wrappingKeyFor(kind), random).use {
        it.write(content)
        it.finish()
    }
    return sink.toByteArray()
}
