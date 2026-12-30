package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.crypto.MemorySink

/**
 * Builds every file under `testvectors/smart/` (docs/VAULT_FORMAT.md §27.6) from one fixed seed: an index record in
 * schema 9 that lists two shards, the shards' containers and placeholders, and the two manifests as plain bytes. Every
 * byte comes from the seeded stream, in the order testvectors/smart/README.md gives.
 */
internal object SmartVectors {

    const val SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/smart1"
    const val AREA = 1
    const val TEXT_MODEL = "example-text-1"
    const val VECTOR_MODEL = "example-vectors-1"
    const val WORDS = "BOARDING PASS\nGate 14"
    val VECTOR = ByteArray(64) { (it * 3).toByte() }

    class Generated(val files: Map<String, ByteArray>, val facts: Map<String, String>)

    fun generate(): Generated {
        val s = SyncVectors.Stream(SEED, 4096)
        val hex = SyncVectors::hex
        val vmk = SecretBytes.adopt(s.next(32))
        val vaultId = s.next(16)
        fun id() = ObjectId.of(s.next(16))
        val a = id(); val at = id(); val b = id(); val bt = id()
        val text = id(); val textThumb = id(); val vectors = id(); val vectorsThumb = id()
        val files = LinkedHashMap<String, ByteArray>()
        try {
            val shards = listOf(
                SmartShard(text, textThumb, SmartShard.KIND_TEXT, TEXT_MODEL, 0, 2),
                SmartShard(vectors, vectorsThumb, SmartShard.KIND_IMAGE_VECTORS, VECTOR_MODEL, 3, 1),
            )
            // Item B has no words: an entry with no data says that it was looked at.
            val bodies = listOf(
                SmartShardBody(shards[0].kind, TEXT_MODEL, 0, listOf(SmartEntry(a, WORDS.encodeToByteArray()), SmartEntry(b, ByteArray(0)))),
                SmartShardBody(shards[1].kind, VECTOR_MODEL, 3, listOf(SmartEntry(a, VECTOR.copyOf()))),
            )
            fun container(kind: ItemKind, of: ObjectId, data: ByteArray): ByteArray {
                val key = VaultCrypto.deriveSubKey(vmk, kind.wrappingSubKey)
                val sink = MemorySink()
                ContainerV2Writer(sink, kind, ContainerContext.Vault(vaultId, AREA), of.toByteArray(), KeyRegionSealer.Wrapped(key), s::next)
                    .use { w -> w.write(data); w.finish() }
                key.close()
                return sink.toByteArray()
            }
            for ((shard, body) in shards.zip(bodies)) {
                files["files/${shard.id.toHex()}.blob"] = container(ItemKind.BLOB, shard.id, SmartShardCodec.encode(body))
                files["thumbs/${shard.thumbId.toHex()}.thumb"] = container(ItemKind.THUMBNAIL, shard.thumbId, ByteArray(0))
            }

            val items = listOf(SyncVectors.itemA(a, at, id()).copy(albumIds = emptyList()), SyncVectors.itemB(b, bt))
            val manifest = ManifestV2(12, items, smart = SmartState(shards, memoriesOff = true, contentGeneration = 9))
            files["manifest-schema9.bin"] = ManifestV2Codec.encode(manifest)
            files["manifest-schema7.bin"] = ManifestV2Codec.encode(manifest.copy(smart = null))
            val indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
            files["record"] = IndexFileV2.sealRecord(manifest, AREA, indexKey, vaultId, s::next).bytes
            indexKey.close()

            val facts = linkedMapOf(
                "vmk" to hex(vmk.copyToUnmanagedByteArray()),
                "vault_id" to hex(vaultId),
                "item_a" to a.toHex(),
                "item_b" to b.toHex(),
                "text_shard" to text.toHex(),
                "text_thumb" to textThumb.toHex(),
                "vector_shard" to vectors.toHex(),
                "vector_thumb" to vectorsThumb.toHex(),
            )
            return Generated(files, facts)
        } finally {
            vmk.close()
        }
    }
}
