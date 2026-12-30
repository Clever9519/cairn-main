package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * `testvectors/backuponly/` (§8.4, §26.14): the files are what [BackupOnlyVectors] makes, and each opens, or is refused,
 * the way another implementation (the iPhone app) must do it, from the 12 words alone.
 */
class BackupOnlyVectorsTest {

    private val root = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "backuponly")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun bytes(path: String) = File(root, path).readBytes()
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun f(name: String) = FACTS.getValue(name)
    private fun oid(name: String) = ObjectId.of(unhex(f(name)))

    /** [block] with sub-key [sub] of the VMK that `keys` and the words give. */
    private fun <R> withKey(sub: VaultCrypto.SubKey, block: (SecretBytes) -> R): R =
        RecoveryPhrase.parse(f("phrase")).use { p ->
            SetKeysV2.open(bytes("keys"), p, unhex(f("set_id"))).use { o ->
                val key = VaultCrypto.deriveSubKey(o.vmk, sub)
                try {
                    block(key)
                } finally {
                    key.close()
                }
            }
        }

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val g = BackupOnlyVectors.generate()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            for ((name, b) in g.files) File(root, name).apply { parentFile.mkdirs() }.writeBytes(b)
            println(g.facts.entries.joinToString("\n") { "${it.key} = ${it.value}" })
            for (name in g.files.keys) println("${sha256(bytes(name))}  $name")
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
    fun keysIsVersion3AndOpensWithTheWordsAlone() {
        assertContentEquals(byteArrayOf(3, 3), bytes("keys").copyOfRange(3, 5))
        RecoveryPhrase.parse(f("phrase")).use { p ->
            SetKeysV2.open(bytes("keys"), p, unhex(f("set_id"))).use { o ->
                assertEquals(0, o.area)
                assertEquals(3, o.record.version)
                assertEquals(BackupOnlyVectors.CREATED_AT, o.record.createdAt)
                assertContentEquals(unhex(f("vault_id")), o.record.vaultId)
                assertContentEquals(unhex(f("vmk")), o.vmk.copyToUnmanagedByteArray())
                assertContentEquals(unhex(f("backup_salt")), o.backupSlot.salt)
            }
        }
    }

    /** The index with the list: every value, and nothing but the list and the schema number beside schema 8. */
    @Test
    fun theIndexNamesWhatIsOnlyInABackup() = withKey(VaultCrypto.SubKey.INDEX) { key ->
        val vaultId = unhex(f("vault_id"))
        val held = IndexFileV2.openRecord(bytes("index-11"), 0, key, vaultId).manifest
        val plain = IndexFileV2.openRecord(bytes("index-8"), 0, key, vaultId).manifest
        assertEquals(9, held.generation)
        assertEquals(2, held.backupOnly.size)
        val (drive, folder) = held.backupOnly
        assertEquals(1, drive.kind)
        assertEquals(oid("set_id"), drive.setId)
        assertEquals("owner@example.com", drive.place)
        assertEquals(listOf(HeldItem(oid("item_a")), HeldItem(oid("item_b"), DriveCopy(oid("copy_b"), 2, 950_000, 3464, 4618))), drive.items)
        assertEquals(2, folder.kind)
        assertEquals(oid("folder_set_id"), folder.setId)
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3ACairn", folder.place)
        assertEquals(listOf(HeldItem(oid("item_a"))), folder.items)
        assertEquals(1_766_600_200_000L shl 16, held.sync!!.copiesCheckedFrom)
        assertEquals(listOf(oid("item_b")), held.sync!!.contentAbsent)

        assertTrue(plain.backupOnly.isEmpty())
        assertEquals(8, plain.schemaVersion)
        val plainBytes = ManifestV2Codec.encode(plain)
        assertContentEquals(byteArrayOf(8, 8), plainBytes.copyOf(2))
        assertContentEquals(plainBytes, ManifestV2Codec.encode(held.copy(backupOnly = emptyList())), "the list gone: schema 8's bytes")
        val heldBytes = ManifestV2Codec.encode(held)
        assertContentEquals(byteArrayOf(8, 11), heldBytes.copyOf(2))
        assertContentEquals(plainBytes.copyOfRange(2, plainBytes.size), heldBytes.copyOfRange(2, plainBytes.size), "field 20 comes after all the others")
    }

    @Test
    fun infoAndTheVersion3SeenOpenAndTheSnapshotIsRefused() = withKey(VaultCrypto.SubKey.SYNC) { key ->
        val vaultId = unhex(f("vault_id"))
        val a = oid("device_a")
        val (n, info) = DeviceRecordV1.openInfo(bytes("info"), key, vaultId, 0, a)
        assertEquals(3, n)
        assertEquals("Pixel 9", info.name)
        assertEquals(true, info.knowsBackupOnly)
        assertEquals(2, info.reliesOn)
        assertEquals(1_766_600_950_000, info.deletingAt)

        assertContentEquals(byteArrayOf(4, 3, 3), bytes("seen").copyOfRange(3, 6))
        assertEquals(4L to listOf(SyncMark(oid("device_b"), 5)), DeviceRecordV1.openSeen(bytes("seen"), key, vaultId, 0, a))

        // It opens as a record: what is refused is what it holds.
        DeviceRecordV1.open(bytes(BackupOnlyVectors.REFUSED_SNAP), DeviceRecordV1.SNAP, a, key, vaultId, 0)
        assertFailsWith<DamagedV2Exception> { DeviceRecordV1.openSnapshot(bytes(BackupOnlyVectors.REFUSED_SNAP), key, vaultId, 0, a) }
        Unit
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        /** Filled in from the generator's own output (testvectors/backuponly/README.md). */
        val FACTS: Map<String, String> = linkedMapOf(
            "phrase" to "farm casino hamster baby below drastic kitten cabbage topic payment decide happy",
            "vmk" to "19b8f3e2b9e3d1c4f8677e1937ab89ca6736328c6f283d86bdd3df071dabc51f",
            "vault_id" to "2cbb5ddafab68496f02db1a768af7a3a",
            "set_id" to "3e046efd3b7166cb9cb11af7fcefd420",
            "folder_set_id" to "4d110213d23839d2796a7c02bb65e8aa",
            "device_a" to "aa4d507c353532fb50753bd05fb15d47",
            "device_b" to "ec1e7d2599ad0221b5fb10041a6a3bc9",
            "item_a" to "9bfe961e09d96d1c32dcb15d2d0689dd",
            "thumb_a" to "cd6f23286a403ffc04b32822393e20d6",
            "item_b" to "41d9692c22d2c309e8446b97fb533aef",
            "thumb_b" to "d10b1d73ac991bd491fc4d7a4ba6fe79",
            "copy_b" to "9c33f1a766ef4ea5ab34595459a4c672",
            "backup_salt" to "d8816f4b4f3d67a3d202ffa19cf48a27",
        )
    }
}
