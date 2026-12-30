package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.6g: a vault restored from a backup set (§24.7, plan decisions 6 and 7). */
class RestoreFromSetTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bodies = listOf(content(150_000, 1), content(400, 2), content(9_000, 3))
    private val thumbs = listOf(content(2_000, 4), content(300, 5), content(700, 6))
    private val newPin = "5555".encodeToByteArray()

    /** The owner's set, copied into [sets] under [folder]; [items] as the owner's index holds them. */
    private class Made(
        val sets: MemoryFileSystem,
        val folder: String,
        val bundle: SealedBundle,
        val items: List<ItemV2>,
        val vaultId: ByteArray,
        val vaultFs: MemoryFileSystem,
    ) {
        fun path(name: String) = "$folder/$name"
        fun blob(i: Int) = path(BackupSetV1.pieceName(items[i].id, ItemKind.BLOB))
        fun thumb(i: Int) = path(BackupSetV1.pieceName(items[i].thumbId, ItemKind.THUMBNAIL))
    }

    /**
     * An owner with three items, an album with item 1 as its cover, and a
     * decoy; its set made by [BackupSets.startSet], the head and every piece
     * copied into a folder named by the set id.
     */
    private fun made(timersAt: Long? = null, phrase: () -> RecoveryPhrase = TestVaultsV2::phrase): Made {
        val fs = MemoryFileSystem()
        phrase().use { p -> VaultStoreV2(fs).create(TestVaultsV2.pin, p, hardware, TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS) }.use { v ->
            val added = bodies.indices.map { v.addItem(photo(1_700_000_000_000L + it), source(bodies[it]), thumbs[it]) }
            val album = v.createAlbum("Été", 1)
            v.addToAlbum(album.id, listOf(added[1].id))
            v.setAlbumCover(album.id, added[1].id)
            if (timersAt != null) v.setDeleteAfter(added.map { it.id }, timersAt)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
        }
        return TestVaultsV2.open(fs).use { v ->
            assertTrue(v.manifest.children.isNotEmpty(), "the owner has a decoy")
            val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            val sets = MemoryFileSystem()
            val folder = "sets/" + BackupSetV1.folderName(bundle.setId)
            sets.createDirectories(folder)
            sets.writeDurably("$folder/${BackupSetV1.HEAD}", bundle.head)
            for (piece in bundle.pieces) {
                val dir = if (piece.name.endsWith(".thumb")) "vault/thumbs" else "vault/files"
                sets.writeDurably("$folder/${piece.name}", fs.readBytes("$dir/${piece.name}"))
            }
            Made(sets, folder, bundle, v.manifest.items, v.vaultId, fs)
        }
    }

    private fun restore(source: BackupSetSource, phrase: RecoveryPhrase = TestVaultsV2.phrase(), into: MemoryFileSystem = MemoryFileSystem()): RestoredFromSet =
        phrase.use { p -> VaultStoreV2(into).restoreFromSet(source, p, newPin, hardware, TestVaultsV2.PARAMETERS) }

    private fun restore(m: Made, into: MemoryFileSystem = MemoryFileSystem()) = restore(FolderSetSource(m.sets, m.folder), into = into)

    private fun flip(fs: MemoryFileSystem, path: String, at: Int) {
        val bytes = fs.readBytes(path)
        bytes[at] = (bytes[at].toInt() xor 0x01).toByte()
        fs.writeDurably(path, bytes)
    }

    @Test
    fun aWholeSetRestoresEverythingButTheDecoy() {
        val m = made()
        val fs = MemoryFileSystem()
        val counted = Counting(FolderSetSource(m.sets, m.folder))
        val r = restore(counted, into = fs)
        r.vault.use { v ->
            assertEquals(3, r.restored)
            assertEquals(0, r.leftOut)
            assertFalse(v.vaultId.contentEquals(m.vaultId), "a fresh vault_id")
            assertEquals(m.items.map { it.id }, v.manifest.items.map { it.id }, "the ids are kept")
            for ((i, item) in v.manifest.items.withIndex()) {
                assertContentEquals(bodies[i], TestVaultsV2.readAll(v, item), "item $i")
                assertContentEquals(thumbs[i], v.readThumbnail(item.id), "thumbnail $i")
            }
            assertTrue(v.manifest.children.isEmpty(), "no decoy in a restore")
            assertEquals(m.items[1].id, v.manifest.albums.single().coverItemId)
            assertEquals((0..2).filter { it != v.area }, v.manifest.freeAreas)
            assertEquals(77L, v.manifest.lastBackupAt, "the head's created_at, as restoreFromBackup")
            assertEquals(77L, r.backupCreatedAt, "P12.3b K8: the head's date, for the last page")
        }
        assertEquals(counted.opened, counted.closed, "every head and piece is closed")
        assertEquals(1 + 2 * 2 * 3, counted.opened, "the head, and each piece twice")
        TestVaultsV2.open(fs, newPin).close()
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, TestVaultsV2.otherPin) }
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).close() }
    }

    @Test
    fun aMissingPieceLeavesItsItemOutAndClearsTheCover() {
        val m = made()
        m.sets.delete(m.thumb(1))
        val fs = MemoryFileSystem()
        val r = restore(m, fs)
        r.vault.use { v ->
            assertEquals(listOf(m.items[0].id, m.items[2].id), v.manifest.items.map { it.id })
            assertNull(v.manifest.albums.single().coverItemId)
            assertEquals(2, r.restored)
            assertEquals(1, r.leftOut)
            assertEquals(listOf(m.items[1].id), r.leftOutIds)
            assertContentEquals(bodies[0], TestVaultsV2.readAll(v, v.manifest.items[0]))
            assertContentEquals(bodies[2], TestVaultsV2.readAll(v, v.manifest.items[1]))
        }
        assertEquals(2, fs.list("vault/files").size, "item 1's blob, written before its thumbnail failed, is gone")
        assertEquals(2, fs.list("vault/thumbs").size)
    }

    /** P12.1b review: the restore card counts the passed timers of the items restored, not of the ones left out. */
    @Test
    fun anItemLeftOutIsNotCountedAmongThePassedTimers() {
        val now = 1_800_000_000_000L
        val m = made(timersAt = now - RESTORE_TIMER_GRACE_MS)
        m.sets.delete(m.thumb(1))
        val r = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(
                FolderSetSource(m.sets, m.folder), p, newPin, hardware, TestVaultsV2.PARAMETERS, postponeTimersAt = now,
            )
        }
        r.vault.use { v ->
            assertEquals(1, r.leftOut)
            assertEquals(2, r.postponedTimers, "the two restored items, not the one left out")
            assertEquals(listOf(now + RESTORE_TIMER_GRACE_MS, now + RESTORE_TIMER_GRACE_MS), v.manifest.items.map { it.deleteAfter })
        }
    }

    @Test
    fun aDamagedPieceLeavesOnlyItsItemOut() {
        // Review Focus 5: one byte flipped inside item 2's first chunk.
        val m = made()
        flip(m.sets, m.blob(2), 608 + 100)
        val fs = MemoryFileSystem()
        val r = restore(m, fs)
        r.vault.use { v ->
            assertEquals(listOf(m.items[0].id, m.items[1].id), v.manifest.items.map { it.id })
            assertEquals(2, r.restored)
            assertEquals(1, r.leftOut)
            assertContentEquals(bodies[0], TestVaultsV2.readAll(v, v.manifest.items[0]))
            assertContentEquals(bodies[1], TestVaultsV2.readAll(v, v.manifest.items[1]))
            assertContentEquals(thumbs[1], v.readThumbnail(m.items[1].id))
            assertEquals(m.items[1].id, v.manifest.albums.single().coverItemId, "the cover names a kept item")
        }
        assertEquals(2, fs.list("vault/files").size)
        assertFalse(fs.allFiles().any { "tmp" in it }, "the discard pass wrote nothing")
    }

    @Test
    fun aPieceThatFailsOnlyTheSecondPassIsLeftOut() {
        // Ruling R2: the first pass reads good bytes, the second gets a flipped byte.
        val m = made()
        val good = FolderSetSource(m.sets, m.folder)
        val changed = BackupSetV1.pieceName(m.items[0].id, ItemKind.BLOB)
        var reads = 0
        val changing = object : BackupSetSource by good {
            override fun openPiece(name: String): FileSource? {
                val piece = good.openPiece(name) ?: return null
                if (name != changed || ++reads < 2) return piece
                val bytes = ByteArray(piece.size.toInt()).also { piece.readFully(0, it, 0, it.size) }
                piece.close()
                // In the second chunk, so the second pass has already streamed the first into the new container.
                val at = 608 + 65_536 + 16 + 100
                bytes[at] = (bytes[at].toInt() xor 0x40).toByte()
                return Bytes(bytes)
            }
        }
        val fs = MemoryFileSystem()
        val r = restore(changing, into = fs)
        r.vault.use { v ->
            assertEquals(listOf(m.items[1].id, m.items[2].id), v.manifest.items.map { it.id })
            assertEquals(1, r.leftOut)
        }
        assertEquals(2, reads, "read once whole, then again to stream")
        assertEquals(2, fs.list("vault/files").size, "the part-written container is gone")
    }

    @Test
    fun aPieceTheSourceCannotReadAbortsTheRestore() {
        // Ruling R1: only a fault in the piece's bytes skips; an I/O error is not one.
        val m = made()
        val good = FolderSetSource(m.sets, m.folder)
        val failing = object : BackupSetSource by good {
            override fun openPiece(name: String): FileSource? =
                if (name.endsWith(".thumb")) throw IllegalStateException("the disk went away") else good.openPiece(name)
        }
        val fs = MemoryFileSystem()
        assertFailsWith<IllegalStateException> { restore(failing, into = fs) }
        assertFalse(fs.exists("vault"), "no vault")
    }

    @Test
    fun aHeadNewThatVerifiesButDoesNotOpenFallsBackToHead() {
        val m = made()
        // This set's own head, its info record re-sealed under a random key: the slot opens, the info does not.
        val bytes = m.bundle.head.copyOf()
        val at = BackupSetV1.OFFSET_INFO
        val nonce = bytes.copyOfRange(at, at + VaultCrypto.NONCE_BYTES)
        val k = SecretBytes.random(32)
        val sealed = VaultCrypto.seal(k, nonce, ByteArray(BackupSetV1.INFO_PLAIN_BYTES), V2.backupSetInfoAd())
        k.close()
        assertEquals(BackupSetV1.INFO_BYTES - VaultCrypto.NONCE_BYTES, sealed.size)
        sealed.copyInto(bytes, at + VaultCrypto.NONCE_BYTES)
        VaultCrypto.u64(bytes.size.toLong()).copyInto(bytes, bytes.size - 40)
        VaultCrypto.hash(bytes.copyOf(bytes.size - 32)).copyInto(bytes, bytes.size - 32)
        assertTrue(BackupSetV1.verify(MemorySource(bytes)), "head.new verifies")
        val e = assertFailsWith<VaultTamperedException> { TestVaultsV2.phrase().use { p -> OpenedBackupSet.open(MemorySource(bytes), p) } }
        assertFalse(e is DamagedV2Exception, "the slot opened; the info did not")
        m.sets.writeDurably(m.path(BackupSetV1.HEAD_NEW), bytes)

        val r = restore(m)
        r.vault.use { v ->
            assertEquals(m.items.map { it.id }, v.manifest.items.map { it.id })
            assertEquals(3, r.restored)
        }
    }

    @Test
    fun aHeadNewWhoseIndexOpensButDoesNotDecodeFallsBackToHead() {
        val m = made()
        val garbage = byteArrayOf(0x0A, 0x40) // field 1 naming 64 bytes that are not there
        assertFailsWith<MalformedManifestException> { ManifestV2Codec.decode(garbage) }
        val bytes = TestVaultsV2.open(m.vaultFs).use { v -> withUndecodableIndex(m.bundle.head, v, garbage) }
        assertTrue(BackupSetV1.verify(MemorySource(bytes)), "head.new verifies")
        assertFailsWith<MalformedManifestException> { TestVaultsV2.phrase().use { p -> OpenedBackupSet.open(MemorySource(bytes), p) } }
        m.sets.writeDurably(m.path(BackupSetV1.HEAD_NEW), bytes)

        val r = restore(m)
        r.vault.use { v ->
            assertEquals(m.items.map { it.id }, v.manifest.items.map { it.id })
            assertEquals(3, r.restored)
        }
    }

    /**
     * [head] with its index record replaced by [body] sealed under the area's
     * own index key, and its info record re-sealed to name that record's hash:
     * the slot, the info and the index all open, and the index does not decode.
     */
    private fun withUndecodableIndex(head: ByteArray, v: UnlockedVaultV2, body: ByteArray): ByteArray {
        val bytes = head.copyOf()
        val recordLength = VaultCrypto.readU64(bytes, BackupSetV1.OFFSET_INDEX_LENGTH).toInt()
        val generation = 1L
        val headNonce = VaultCrypto.randomBytes(VaultCrypto.NONCE_BYTES)
        val bodyNonce = VaultCrypto.randomBytes(VaultCrypto.NONCE_BYTES)
        val sealedBody = VaultCrypto.seal(v.keys.indexKey, bodyNonce, body, V2.indexBodyAd(v.vaultId, v.area, generation))
        val indexHead = VaultCrypto.u32(sealedBody.size.toLong()) + VaultCrypto.u64(generation) + ByteArray(4)
        val sealedHead = VaultCrypto.seal(v.keys.indexKey, headNonce, indexHead, V2.indexHeadAd(v.vaultId, v.area))
        val sealed = headNonce + sealedHead + bodyNonce + sealedBody
        val record = sealed + VaultCrypto.randomBytes(recordLength - sealed.size)
        record.copyInto(bytes, BackupSetV1.OFFSET_INDEX)

        val at = BackupSetV1.OFFSET_INFO
        val infoKey = v.keys.backupInfoKey
        val info = VaultCrypto.open(
            infoKey, bytes.copyOfRange(at, at + VaultCrypto.NONCE_BYTES), bytes.copyOfRange(at + VaultCrypto.NONCE_BYTES, at + BackupSetV1.INFO_BYTES),
            V2.backupSetInfoAd(),
        )
        VaultCrypto.hash(record).copyInto(info, 56)
        val nonce = VaultCrypto.randomBytes(VaultCrypto.NONCE_BYTES)
        (nonce + VaultCrypto.seal(infoKey, nonce, info, V2.backupSetInfoAd())).copyInto(bytes, at)
        VaultCrypto.hash(bytes.copyOf(bytes.size - 32)).copyInto(bytes, bytes.size - 32)
        return bytes
    }

    @Test
    fun aWrongPhraseStopsAtOnce() {
        val m = made()
        assertFailsWith<WrongCredentialException> { restore(FolderSetSource(m.sets, m.folder), TestVaultsV2.otherPhrase()) }

        // Another vault's head as head.new: it verifies, and its slot does not open with this
        // phrase. That is a wrong phrase, never a reason to try head.
        val other = made { RecoveryPhrase.fromEntropy(ByteArray(16) { 42 }) }
        m.sets.writeDurably(m.path(BackupSetV1.HEAD_NEW), other.bundle.head)
        val fs = MemoryFileSystem()
        assertFailsWith<WrongCredentialException> { restore(FolderSetSource(m.sets, m.folder), into = fs) }
        assertFalse(fs.exists("vault"))
    }

    @Test
    fun noHeadIsDamaged() {
        val m = made()
        m.sets.delete(m.path(BackupSetV1.HEAD))
        val e = assertFailsWith<DamagedV2Exception> { restore(m) }
        assertEquals(DamagedV2Exception.Part.BACKUP, e.part)
        assertEquals(DamagedV2Exception.Reason.TRUNCATED, e.reason)
    }

    @Test
    fun aDamagedOnlyHeadIsReportedAndAnExistingVaultIsRefused() {
        val m = made()
        flip(m.sets, m.path(BackupSetV1.HEAD), 400)
        assertFailsWith<DamagedV2Exception> { restore(m) }

        val existing = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        assertFailsWith<VaultAlreadyExistsException> { restore(made(), existing) }
    }

    @Test
    fun aFolderSourceListsAVerifiedHeadNewFirstAndReadsTheSetIdFromItsName() {
        val m = made()
        val source = FolderSetSource(m.sets, m.folder)
        assertContentEquals(m.bundle.setId, source.setId)
        assertEquals(listOf(m.bundle.head.size.toLong()), source.heads().map { it.size.also { _ -> (it as FileSource).close() } })

        m.sets.writeDurably(m.path(BackupSetV1.HEAD_NEW), m.bundle.head.copyOf(m.bundle.head.size - 1))
        assertEquals(1, source.heads().onEach { (it as FileSource).close() }.size, "a head.new that fails its trailer is ignored")
        m.sets.writeDurably(m.path(BackupSetV1.HEAD_NEW), m.bundle.head)
        assertEquals(2, source.heads().onEach { (it as FileSource).close() }.size, "a head.new that verifies comes first")

        m.sets.delete(m.path(BackupSetV1.HEAD))
        m.sets.delete(m.path(BackupSetV1.HEAD_NEW))
        assertTrue(source.heads().isEmpty())
        assertNull(source.openPiece("0".repeat(32) + ".blob"), "a missing piece")
        assertFailsWith<IllegalArgumentException> { source.openPiece("../" + BackupSetV1.pieceName(m.items[0].id, ItemKind.BLOB)) }

        assertNull(FolderSetSource(m.sets, "sets/not-a-set").setId)
        assertNull(FolderSetSource(m.sets, "sets/" + BackupSetV1.folderName(m.bundle.setId).uppercase()).setId)
    }

    /** A source that counts what it opens and closes. */
    private class Counting(private val inner: BackupSetSource) : BackupSetSource {
        var opened = 0
        var closed = 0
        override val setId: ByteArray? get() = inner.setId
        override fun heads(): List<RandomAccessSource> = inner.heads().map { counted(it as FileSource) }
        override fun openPiece(name: String): FileSource? = inner.openPiece(name)?.let(::counted)
        private fun counted(f: FileSource): FileSource {
            opened++
            return object : FileSource by f {
                override fun close() {
                    closed++
                    f.close()
                }
            }
        }
    }

    private class Bytes(private val bytes: ByteArray) : FileSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
        }
        override fun close() {}
    }
}
