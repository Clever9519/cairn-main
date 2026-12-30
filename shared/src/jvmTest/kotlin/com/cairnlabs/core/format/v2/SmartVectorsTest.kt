package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.MemorySink
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `testvectors/smart/` (§27.6): the files are what [SmartVectors] makes, and each opens from the area's key alone. */
class SmartVectorsTest {

    private val root = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun bytes(path: String) = File(root, path).readBytes()
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun f(name: String) = FACTS.getValue(name)
    private fun oid(name: String) = ObjectId.of(unhex(f(name)))

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val g = SmartVectors.generate()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            root.walkTopDown().filter { it.isFile && it.name != "README.md" }.forEach { it.delete() }
            for ((name, b) in g.files) File(root, name).apply { parentFile.mkdirs() }.writeBytes(b)
            println(g.facts.entries.joinToString("\n") { "FACT \"${it.key}\" to \"${it.value}\"," })
            for (name in g.files.keys.sorted()) println("SHA ${sha256(bytes(name))}  $name")
            return
        }
        assertEquals(FACTS, g.facts)
        val committed = root.walkTopDown().filter { it.isFile && it.name != "README.md" }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(g.files.keys, committed, "the set of files")
        for ((name, b) in g.files) assertContentEquals(b, bytes(name), "$name differs from what the generator produces")
    }

    private val shards get() = listOf(
        SmartShard(oid("text_shard"), oid("text_thumb"), 1, SmartVectors.TEXT_MODEL, 0, 2),
        SmartShard(oid("vector_shard"), oid("vector_thumb"), 2, SmartVectors.VECTOR_MODEL, 3, 1),
    )

    private fun <T> withKey(which: VaultCrypto.SubKey, block: (SecretBytes) -> T): T {
        val vmk = SecretBytes.of(unhex(f("vmk")))
        val key = VaultCrypto.deriveSubKey(vmk, which)
        try { return block(key) } finally { key.close(); vmk.close() }
    }

    @Test
    fun theRecordOpensAsSchemaNine() {
        withKey(VaultCrypto.SubKey.INDEX) { key ->
            IndexFileV2.openRecord(bytes("record"), SmartVectors.AREA, key, unhex(f("vault_id"))).use { o ->
                assertEquals(12, o.manifest.generation)
                assertEquals(listOf(oid("item_a"), oid("item_b")), o.manifest.items.map { it.id })
                assertEquals(SmartState(shards, memoriesOff = true, contentGeneration = 9), o.manifest.smart)
                assertContentEquals(bytes("manifest-schema9.bin"), ManifestV2Codec.encode(o.manifest))
                assertContentEquals(bytes("manifest-schema7.bin"), ManifestV2Codec.encode(o.manifest.copy(smart = null)))
            }
        }
        assertEquals(listOf<Byte>(8, 9), bytes("manifest-schema9.bin").take(2))
        assertEquals(listOf<Byte>(8, 7), bytes("manifest-schema7.bin").take(2))
        assertNull(ManifestV2Codec.decode(bytes("manifest-schema7.bin")).use { it.smart })
    }

    @Test
    fun theShardsOpenUnderTheKeysOfFilesAndThumbnails() {
        fun open(kind: ItemKind, path: String, id: ObjectId): ByteArray = withKey(kind.wrappingSubKey) { key ->
            val context = ContainerContext.Vault(unhex(f("vault_id")), SmartVectors.AREA)
            ContainerV2Reader.open(MemorySource(bytes(path)), kind, context, id.toByteArray(), KeyRegionOpener.Wrapped(key)).use { r ->
                MemorySink().also { r.readAll(it) }.toByteArray()
            }
        }
        val bodies = shards.map { assertNotNull(SmartShardCodec.decode(open(ItemKind.BLOB, "files/${it.id.toHex()}.blob", it.id), it)) }
        assertEquals(listOf(oid("item_a"), oid("item_b")), bodies[0].entries.map { it.itemId })
        assertEquals(SmartVectors.WORDS, bodies[0].entries[0].data.decodeToString())
        assertEquals(0, bodies[0].entries[1].data.size)
        assertContentEquals(SmartVectors.VECTOR, bodies[1].entries.single().data)
        for (s in shards) assertEquals(0, open(ItemKind.THUMBNAIL, "thumbs/${s.thumbId.toHex()}.thumb", s.thumbId).size)
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        /** Filled in from the generator's own output (testvectors/smart/README.md). */
        val FACTS: Map<String, String> = linkedMapOf(
            "vmk" to "6345d312e4cd9280836d2e8ed28381714b36911ba4c5b93573d3f2725dee75f4",
            "vault_id" to "4691b555024c2537596a4d43e389756a",
            "item_a" to "cf59be8fb46e7143ad85b6559987babb",
            "item_b" to "50b924476589c8395e56add5a5330e78",
            "text_shard" to "9fc380bc511222204ceca6374c1fdcd9",
            "text_thumb" to "6113002d5d9254fc93c681f304e6dd0a",
            "vector_shard" to "08b7e16998886b1d395008b02fa95b4d",
            "vector_thumb" to "89f75564e26b4daae547c428f732f186",
        )
    }
}
