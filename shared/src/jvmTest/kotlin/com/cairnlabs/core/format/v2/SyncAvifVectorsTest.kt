package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * `testvectors/sync-avif/` (§26.10.1, approved by Owner 2026-12-24): one device's records and index when a Saver copy
 * is an AVIF. Beside `sync/`, which does not change. The files are what [generate] makes, from one seed; every
 * implementation must open them under sub-key 7 of the VMK below and read back the values in the README.
 */
class SyncAvifVectorsTest {

    private val root = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "sync-avif")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Generated(val files: Map<String, ByteArray>, val facts: Map<String, String>)

    private fun generate(): Generated {
        val s = SyncVectors.Stream(SEED, 1024)
        val vmk = SecretBytes.adopt(s.next(32))
        val vaultId = s.next(16)
        val setId = ObjectId.of(s.next(16))
        val dev = ObjectId.of(s.next(16))
        val a = ObjectId.of(s.next(16)); val at = ObjectId.of(s.next(16)); val ac = ObjectId.of(s.next(16))
        val b = ObjectId.of(s.next(16)); val bt = ObjectId.of(s.next(16)); val bc = ObjectId.of(s.next(16))
        val itemA = SyncVectors.itemA(a, at, ObjectId.of(ByteArray(16))).copy(albumIds = emptyList())
        val itemB = SyncVectors.itemB(b, bt)
        val copyA = DriveCopy(ac, SyncMeta.QUALITY_SAVER, 310_000, 2048, 1536, DriveCopy.AVIF)
        val copyB = DriveCopy(bc, SyncMeta.QUALITY_SAVER, 520_000, 1536, 2048, DriveCopy.JPEG)
        val clock = 1_766_100_000_000L shl 16
        val meta = SyncMeta(
            items = listOf(ItemMeta(a, driveCopy = copyA), ItemMeta(b, driveCopy = copyB)),
            backupQuality = SyncMeta.QUALITY_SAVER, backupQualityClock = clock,
        )
        val files = LinkedHashMap<String, ByteArray>()
        val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
        try {
            files["info"] = DeviceRecordV1.sealInfo(SyncDevice("Pixel 9", SyncDevice.ANDROID, 1_766_000_100_000, 1_766_100_900_000, 0, readsAvif = true), key, vaultId, 0, dev, 2, s::next)
            files["snap"] = DeviceRecordV1.sealSnapshot(ManifestV2(5, listOf(itemA, itemB)), meta, key, vaultId, 0, dev, 2, s::next)
            files["log/0000000000000001"] = DeviceRecordV1.sealChange(SyncChange(listOf(SyncOp.putItem(itemA, clock + 1, ItemMeta(a, driveCopy = copyA)))), key, vaultId, 0, dev, 1, s::next)
            files["log/0000000000000002"] = DeviceRecordV1.sealChange(SyncChange(listOf(SyncOp.putItem(itemB, clock + 2, ItemMeta(b, driveCopy = copyB)))), key, vaultId, 0, dev, 2, s::next)
            // The index's plain Manifest message (sealed as usual on a phone): schema 10, as it names an AVIF copy.
            val state = SyncState(deviceId = dev, setId = setId, nextN = 3, clock = clock + 2, meta = meta, avifCopies = true)
            files["index-manifest.bin"] = ManifestV2Codec.encode(ManifestV2(5, listOf(itemA, itemB), sync = state))
        } finally {
            key.close()
        }
        val facts = linkedMapOf(
            "vmk" to SyncVectors.hex(vmk.copyToUnmanagedByteArray()),
            "vault_id" to SyncVectors.hex(vaultId),
            "set_id" to setId.toHex(),
            "device" to dev.toHex(),
            "item_a" to a.toHex(), "copy_a" to ac.toHex(),
            "item_b" to b.toHex(), "copy_b" to bc.toHex(),
        )
        vmk.close()
        return Generated(files, facts)
    }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val g = generate()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            root.walkTopDown().filter { it.isFile && it.name != "README.md" }.forEach { it.delete() }
            for ((name, b) in g.files) File(root, name).apply { parentFile.mkdirs() }.writeBytes(b)
            println(g.facts.entries.joinToString("\n") { "${it.key} = ${it.value}" })
            for (name in g.files.keys.sorted()) println("${sha256(File(root, name).readBytes())}  $name")
            return
        }
        assertEquals(FACTS, g.facts)
        val committed = root.walkTopDown().filter { it.isFile && it.name != "README.md" }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(g.files.keys, committed, "the set of files")
        for ((name, b) in g.files) {
            val file = File(root, name)
            if (!file.exists()) fail("$name is missing; run with VAULT_REGENERATE_VECTORS=1")
            assertContentEquals(b, file.readBytes(), "$name differs from what the generator produces")
        }
    }

    @Test
    fun everyFileReadsBackAsTheReadmeSays() {
        fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        fun bytes(name: String) = File(root, name).readBytes()
        val vaultId = unhex(FACTS.getValue("vault_id"))
        val dev = ObjectId.of(unhex(FACTS.getValue("device")))
        val vmk = SecretBytes.of(unhex(FACTS.getValue("vmk")))
        val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
        try {
            // Header bytes 4 and 5: version 1 for info and the JPEG change, 2 for the snapshot and the AVIF change.
            assertContentEquals(byteArrayOf(1, 1), bytes("info").copyOfRange(4, 6))
            assertContentEquals(byteArrayOf(2, 2), bytes("snap").copyOfRange(4, 6))
            assertContentEquals(byteArrayOf(2, 2), bytes("log/0000000000000001").copyOfRange(4, 6))
            assertContentEquals(byteArrayOf(1, 1), bytes("log/0000000000000002").copyOfRange(4, 6))

            assertTrue(DeviceRecordV1.openInfo(bytes("info"), key, vaultId, 0, dev).second.readsAvif)
            DeviceRecordV1.openSnapshot(bytes("snap"), key, vaultId, 0, dev).second.use { snap ->
                val copies = snap.meta.items.associate { it.id.toHex() to it.driveCopy!! }
                assertEquals(DriveCopy.AVIF, copies.getValue(FACTS.getValue("item_a")).format)
                assertEquals(FACTS.getValue("copy_a"), copies.getValue(FACTS.getValue("item_a")).id.toHex())
                assertEquals(DriveCopy.JPEG, copies.getValue(FACTS.getValue("item_b")).format)
            }
            val c1 = DeviceRecordV1.openChange(bytes("log/0000000000000001"), key, vaultId, 0, dev, 1).ops.single()
            assertEquals(DriveCopy.AVIF, c1.meta!!.driveCopy!!.format)
            val c2 = DeviceRecordV1.openChange(bytes("log/0000000000000002"), key, vaultId, 0, dev, 2).ops.single()
            assertEquals(DriveCopy.JPEG, c2.meta!!.driveCopy!!.format)

            val index = bytes("index-manifest.bin")
            assertContentEquals(byteArrayOf(0x08, 10), index.copyOfRange(0, 2), "schema_version 10")
            val m = ManifestV2Codec.decode(index)
            assertTrue(m.sync!!.avifCopies)
            assertTrue(m.sync!!.meta.hasAvifCopy)
        } finally {
            key.close()
            vmk.close()
        }
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        const val SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/avif/r"

        /** Filled in from the generator's own output (testvectors/sync-avif/README.md). */
        val FACTS: Map<String, String> = linkedMapOf(
            "vmk" to "5222e335ff308653f5ec0b032317edd4b1a62e15e78b5e2c983bee593d29063f",
            "vault_id" to "798c0904d93bb4eda4d1922056615ab5",
            "set_id" to "a2d1a948ba17de53be00b0003d5e3321",
            "device" to "241c81bbe5ec6eb332238d7018c5ce8d",
            "item_a" to "ba51daa58bcdc71e4b5f265ce9f0f1be",
            "copy_a" to "b4d478895b3d815d2ad2b86835ff5298",
            "item_b" to "7d5432d6f7737fa7f604f3284c3af10f",
            "copy_b" to "9a01dcd0ae4ba05f0c50caf9b2b45752",
        )
    }
}
