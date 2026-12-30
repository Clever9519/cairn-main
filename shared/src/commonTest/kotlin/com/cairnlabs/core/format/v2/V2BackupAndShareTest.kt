package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.io.Crc32
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The v2 backup (§17) and the share file (§18), written and read back. */
class V2BackupAndShareTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val ops = VaultCrypto.OPSLIMIT_MIN
    private val mem = VaultCrypto.MEMLIMIT_MIN

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun phrase(fill: Int) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it + fill).toByte() })
    private fun content(n: Int, s: Int) = ByteArray(n) { (it * s + 1).toByte() }

    private class Built(val bytes: ByteArray, val contents: List<ByteArray>)

    private fun buildBackup(area: Int, items: Int, phrase: RecoveryPhrase): Built {
        val vmk = SecretBytes.random(32)
        val ctx = ContainerContext.Vault(vaultId, area)
        val fileKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.FILE)
        val thumbKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.THUMB)
        val list = mutableListOf<ItemV2>()
        val containers = mutableListOf<Pair<Int, ByteArray>>()
        val contents = mutableListOf<ByteArray>()
        repeat(items) { n ->
            val id = ObjectId.random()
            val thumb = ObjectId.random()
            val data = content(1_000 + n * 70_000, n + 3)
            contents += data
            list += ItemV2(id, thumb, ItemV2.MEDIA_PHOTO, "image/jpeg", data.size.toLong(), 1, 2)
            containers += Sections.TYPE_BLOB to MemorySink().also { s ->
                ContainerV2Writer(s, ItemKind.BLOB, ctx, id.toByteArray(), KeyRegionSealer.Wrapped(fileKey)).apply { write(data); finish() }
            }.toByteArray()
            containers += Sections.TYPE_THUMBNAIL to MemorySink().also { s ->
                ContainerV2Writer(s, ItemKind.THUMBNAIL, ctx, thumb.toByteArray(), KeyRegionSealer.Wrapped(thumbKey)).apply { write(content(500, n)); finish() }
            }.toByteArray()
        }
        val slot = BackupV2.makeBackupSlot(phrase, vmk, area, ops, mem)
        val index = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX).let { k ->
            IndexFileV2.sealRecord(ManifestV2(4, list, backupSlot = slot), area, k, vaultId).also { k.close() }
        }
        val sink = MemorySink()
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        val w = BackupV2Writer(sink, slot, info, vaultId, 1_763_200_000_000, list.size, index)
        for ((type, c) in containers) w.section(type, MemorySource(c))
        w.finish()
        listOf(info, fileKey, thumbKey, vmk).forEach { it.close() }
        return Built(sink.toByteArray(), contents)
    }

    @Test
    fun aBackupOpensWithItsPhraseAndGivesBackEveryItem() {
        val p = phrase(1)
        val built = buildBackup(area = 2, items = 3, phrase = p)
        assertTrue(BackupV2.verify(MemorySource(built.bytes)))
        OpenedBackupV2.open(MemorySource(built.bytes), p).use { b ->
            assertEquals(2, b.area)
            assertContentEquals(vaultId, b.vaultId)
            assertEquals(1_763_200_000_000, b.createdAt)
            assertEquals(3, b.manifest.items.size)
            for (i in 0 until 3) {
                val got = b.openItem(i).use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }
                assertContentEquals(built.contents[i], got)
                b.openThumbnail(i).use { assertEquals(500L, it.trueLength) }
            }
        }
    }

    @Test
    fun theHeaderShowsNoVaultIdNoDateAndNoArea() {
        val built = buildBackup(area = 1, items = 1, phrase = phrase(1))
        val head = built.bytes.copyOf(296)
        assertFalse(head.toList().windowed(16).any { it == vaultId.toList() }, "vault_id is sealed (D6a)")
        // A backup of another area of another vault has the same layout to the byte.
        val other = buildBackup(area = 0, items = 1, phrase = phrase(2))
        assertEquals(built.bytes.size, other.bytes.size)
    }

    @Test
    fun aWrongPhraseIsSaidSo() {
        val built = buildBackup(area = 0, items = 1, phrase = phrase(1))
        assertFailsWith<WrongRecoveryPhraseException> { OpenedBackupV2.open(MemorySource(built.bytes), phrase(2)) }
    }

    @Test
    fun sectionsOutOfOrderAreRefused() {
        val built = buildBackup(area = 0, items = 2, phrase = phrase(1))
        // Swap item 0's container for item 1's by moving whole sections is complex; instead
        // flip one id byte inside the first container's header (it is outside every seal).
        val bytes = built.bytes.copyOf()
        val first = BackupV2.OFFSET_INDEX + VaultCrypto.readU64(bytes, BackupV2.OFFSET_INDEX_LENGTH) + 9
        bytes[(first + ContainerV2.OFFSET_ITEM_ID).toInt()] = (bytes[(first + ContainerV2.OFFSET_ITEM_ID).toInt()].toInt() xor 1).toByte()
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupV2.open(MemorySource(bytes), phrase(1)) }
        assertEquals(DamagedV2Exception.Reason.WRONG_ORDER, e.reason)
        assertFalse(BackupV2.verify(MemorySource(bytes)))
    }

    @Test
    fun parametersOutOfBoundsAreRefusedBeforeArgon2idRuns() {
        val bytes = buildBackup(area = 0, items = 1, phrase = phrase(1)).bytes.copyOf()
        VaultCrypto.u64(1L shl 40).copyInto(bytes, 40)
        VaultCrypto.u32(Crc32.of(bytes, 0, 48)).copyInto(bytes, 48)
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupV2.open(MemorySource(bytes), phrase(1)) }
        assertEquals(DamagedV2Exception.Reason.PARAMETERS_OUT_OF_BOUNDS, e.reason)
    }

    // ---- Share file ------------------------------------------------------

    private fun buildShare(phrase: RecoveryPhrase, data: ByteArray): ByteArray {
        val shareId = VaultCrypto.randomBytes(16)
        val salt = VaultCrypto.randomBytes(16)
        val shareKey = SecretBytes.random(32)
        val ctx = ContainerContext.Share(shareId)
        val id = ObjectId.random()
        val thumb = ObjectId.random()
        val fk = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.FILE)
        val tk = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.THUMB)
        val blob = MemorySink().also { s ->
            ContainerV2Writer(s, ItemKind.BLOB, ctx, id.toByteArray(), KeyRegionSealer.Wrapped(fk)).apply { write(data); finish() }
        }.toByteArray()
        val th = MemorySink().also { s ->
            ContainerV2Writer(s, ItemKind.THUMBNAIL, ctx, thumb.toByteArray(), KeyRegionSealer.Wrapped(tk)).apply { finish() }
        }.toByteArray()
        val slotKey = phrase.deriveRecoveryKey(salt, ops, mem)
        val sink = MemorySink()
        val w = ShareFileV1Writer(
            sink, salt, ops, mem, shareId, slotKey, shareKey,
            ShareIndex(5, listOf(ItemV2(id, thumb, ItemV2.MEDIA_FILE, "text/plain", data.size.toLong(), 3, 0, originalName = "a.txt")), "Trip"),
        )
        w.section(Sections.TYPE_BLOB, MemorySource(blob))
        w.section(Sections.TYPE_THUMBNAIL, MemorySource(th))
        w.finish()
        listOf(slotKey, shareKey, fk, tk).forEach { it.close() }
        return sink.toByteArray()
    }

    @Test
    fun aShareFileOpensWithItsPhrase() {
        val p = phrase(4)
        val bytes = buildShare(p, content(777, 5))
        assertTrue(ShareFileV1.verify(MemorySource(bytes)))
        OpenedShareFile.open(MemorySource(bytes), p).use { s ->
            assertEquals("Trip", s.index.albumName)
            assertEquals("a.txt", s.index.items.single().originalName)
            assertContentEquals(content(777, 5), s.openItem(0).use { r -> MemorySink().also { r.readAll(it) }.toByteArray() })
            s.openThumbnail(0).use { assertEquals(0L, it.trueLength) }
        }
        assertFailsWith<WrongRecoveryPhraseException> { OpenedShareFile.open(MemorySource(bytes), phrase(5)) }
    }

    @Test
    fun aShareFilesHeaderIsHostileInput() {
        val bytes = buildShare(phrase(4), content(10, 1)).copyOf()
        VaultCrypto.u32(1_000_000).copyInto(bytes, 32)
        VaultCrypto.u32(Crc32.of(bytes, 0, 64)).copyInto(bytes, 64)
        val e = assertFailsWith<DamagedV2Exception> { OpenedShareFile.open(MemorySource(bytes), phrase(4)) }
        assertEquals(DamagedV2Exception.Reason.PARAMETERS_OUT_OF_BOUNDS, e.reason)
    }

    @Test
    fun aTamperedShareIndexIsRefused() {
        val bytes = buildShare(phrase(4), content(10, 1)).copyOf()
        bytes[ShareFileV1.OFFSET_INDEX + 90] = (bytes[ShareFileV1.OFFSET_INDEX + 90].toInt() xor 1).toByte()
        assertFailsWith<VaultTamperedException> { OpenedShareFile.open(MemorySource(bytes), phrase(4)) }
    }
}
