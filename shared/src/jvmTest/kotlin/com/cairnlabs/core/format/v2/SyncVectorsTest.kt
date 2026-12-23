package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail

/**
 * `testvectors/sync/` (§26, P34.8): the files are what [SyncVectors] makes, and
 * each opens the way another implementation (the iPhone app) must open it,
 * from the 12 words alone.
 */
class SyncVectorsTest {

    private val root = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "sync")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun bytes(path: String) = File(root, path).readBytes()
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun oid(s: String) = ObjectId.of(unhex(s))
    private fun f(name: String) = FACTS.getValue(name)

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val g = SyncVectors.generate()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            root.walkTopDown().filter { it.isFile && it.name != "README.md" }.forEach { it.delete() }
            for ((name, b) in g.files) File(root, name).apply { parentFile.mkdirs() }.writeBytes(b)
            println(g.facts.entries.joinToString("\n") { "${it.key} = ${it.value}" })
            for (name in g.files.keys.sorted()) println("${sha256(bytes(name))}  $name")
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
    fun keysOpensWithTheWordsAlone() {
        RecoveryPhrase.parse(f("phrase")).use { p ->
            SetKeysV2.open(bytes("keys"), p, unhex(f("set_id"))).use { o ->
                assertEquals(0, o.area)
                assertContentEquals(unhex(f("vault_id")), o.record.vaultId)
                assertEquals(SyncVectors.CREATED_AT, o.record.createdAt)
                assertContentEquals(unhex(f("vmk")), o.vmk.copyToUnmanagedByteArray())
                assertContentEquals(unhex(f("backup_salt")), o.backupSlot.salt)
            }
        }
    }

    @Test
    fun deviceRecordsOpenUnderSubKey7() {
        val vaultId = unhex(f("vault_id"))
        val a = oid(f("device_a"))
        val b = oid(f("device_b"))
        val d = "d/${f("device_a")}"
        RecoveryPhrase.parse(f("phrase")).use { p ->
            SetKeysV2.open(bytes("keys"), p).use { o ->
                val key = VaultCrypto.deriveSubKey(o.vmk, VaultCrypto.SubKey.SYNC)
                try {
                    val (infoN, dev) = DeviceRecordV1.openInfo(bytes("$d/info"), key, vaultId, 0, a)
                    assertEquals(3, infoN)
                    assertEquals(SyncDevice("Pixel 9", SyncDevice.ANDROID, 1_766_000_100_000, 1_766_000_900_000, 4), dev)

                    val (snapN, snap) = DeviceRecordV1.openSnapshot(bytes("$d/snap"), key, vaultId, 0, a)
                    snap.use {
                        assertEquals(2, snapN)
                        assertEquals(4, it.manifest.generation)
                        assertEquals(listOf(f("item_a"), f("item_b")), it.manifest.items.map { i -> i.id.toHex() })
                        assertEquals("Lake", it.manifest.items[0].caption)
                        assertEquals(listOf(f("album")), it.manifest.albums.map { al -> al.id.toHex() })
                        assertEquals(SyncMeta.QUALITY_HIGH, it.meta.quality)
                    }

                    val change = DeviceRecordV1.openChange(bytes("$d/log/0000000000000003"), key, vaultId, 0, a, 3)
                    assertEquals(listOf(SyncOp.SET_FIELDS, SyncOp.PURGE), change.ops.map { it.kind })
                    assertEquals("Lake at dawn", change.ops[0].item!!.caption)
                    assertEquals(listOf(ItemFields.CAPTION), change.ops[0].fields)
                    assertEquals(oid(f("item_b")), change.ops[1].itemId)

                    assertEquals(3L to listOf(SyncMark(b, 5)), DeviceRecordV1.openSeen(bytes("$d/seen"), key, vaultId, 0, a))
                    assertEquals(
                        SyncRevoke(b, 5, 1_766_000_400_000, SyncRevoke.REMOVED),
                        DeviceRecordV1.openRevoke(bytes("$d/revoke/${f("device_b")}"), key, vaultId, 0, a),
                    )
                } finally {
                    key.close()
                }
            }
        }
        assertEquals(a, DeviceRecordV1.readRevokedHint(bytes("d/${f("device_b")}/revoked")))
        assertNull(DeviceRecordV1.readRevokedHint(bytes("$d/seen")))
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        /** Filled in from the generator's own output (testvectors/sync/README.md). */
        val FACTS: Map<String, String> = linkedMapOf(
            "phrase" to "daughter mirror daughter sand couch copy they time glide fragile trash ahead",
            "vmk" to "90b177cf41cd6a38e7d2b79bdd266dc81cad092e2ee8a90b6bd0e2dd3ad6f499",
            "vault_id" to "436d05773caaa7c967f31589ed943d90",
            "set_id" to "fd574b990733ab6dd1268555b151574e",
            "device_a" to "6edc19a5b19440f307b81e795b79fe92",
            "device_b" to "1e97ddca6f76eacd4834617eb0e3d2a7",
            "item_a" to "f3f1d2ad457a101a0fe20cbf2c326980",
            "item_b" to "977af10005b994316097cec73864f5cf",
            "album" to "35eaadac0331773da8293e53b6a6147c",
            "backup_salt" to "4bd24501312b86218fe573a856a5b0c7",
        )
    }
}
