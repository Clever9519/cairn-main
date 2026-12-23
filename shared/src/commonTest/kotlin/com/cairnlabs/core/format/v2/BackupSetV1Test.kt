package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.RandomAccessSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The backup set (§24): its head, written and read back, and its pieces. */
class BackupSetV1Test {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val ops = VaultCrypto.OPSLIMIT_MIN
    private val mem = VaultCrypto.MEMLIMIT_MIN
    private val createdAt = 1_763_200_000_000L

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun phrase(fill: Int) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it + fill).toByte() })
    private fun content(n: Int, s: Int) = ByteArray(n) { (it * s + 1).toByte() }

    private class Built(
        val head: ByteArray,
        val pieces: Map<String, ByteArray>,
        val contents: List<ByteArray>,
        val items: List<ItemV2>,
        val slot: BackupSlotRecord,
        val setId: ByteArray,
        val sealedIndexSize: Int,
        /** Test only: `backup_info_key`, to re-seal the info record. */
        val infoKey: ByteArray,
        /** Test only: `index_key`, to read the head as its own area would. */
        val indexKey: ByteArray,
    )

    private fun buildSet(
        area: Int,
        items: Int,
        phrase: RecoveryPhrase,
        generation: Long = 7,
        size: (Int) -> Int = { n -> 1_000 + n * 70_000 },
    ): Built {
        val vmk = SecretBytes.random(32)
        val ctx = ContainerContext.Vault(vaultId, area)
        val fileKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.FILE)
        val thumbKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.THUMB)
        val list = mutableListOf<ItemV2>()
        val pieces = mutableMapOf<String, ByteArray>()
        val contents = mutableListOf<ByteArray>()
        repeat(items) { n ->
            val id = ObjectId.random()
            val thumb = ObjectId.random()
            val data = content(size(n), n + 3)
            contents += data
            list += ItemV2(id, thumb, ItemV2.MEDIA_PHOTO, "image/jpeg", data.size.toLong(), 1, 2)
            pieces[BackupSetV1.pieceName(id, ItemKind.BLOB)] = MemorySink().also { s ->
                ContainerV2Writer(s, ItemKind.BLOB, ctx, id.toByteArray(), KeyRegionSealer.Wrapped(fileKey)).apply { write(data); finish() }
            }.toByteArray()
            pieces[BackupSetV1.pieceName(thumb, ItemKind.THUMBNAIL)] = MemorySink().also { s ->
                ContainerV2Writer(s, ItemKind.THUMBNAIL, ctx, thumb.toByteArray(), KeyRegionSealer.Wrapped(thumbKey)).apply { write(content(500, n)); finish() }
            }.toByteArray()
        }
        val slot = BackupV2.makeBackupSlot(phrase, vmk, area, ops, mem)
        val manifest = ManifestV2(4, list, backupSlot = slot)
        val indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
        // A sealed record's size depends only on the manifest, so this one gives the head's.
        val sealedIndexSize = IndexFileV2.sealRecord(manifest, area, indexKey, vaultId).size
        val setId = VaultCrypto.randomBytes(16)
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        val head = BackupSetV1.writeHead(manifest, area, indexKey, info, vaultId, setId, generation, createdAt)
        val built = Built(
            head, pieces, contents, list, slot, setId, sealedIndexSize,
            info.copyToUnmanagedByteArray(), indexKey.copyToUnmanagedByteArray(),
        )
        listOf(info, indexKey, fileKey, thumbKey, vmk).forEach { it.close() }
        return built
    }

    /** Rewrites the trailer's `total_bytes` and hash, as a forger would. */
    private fun retrail(bytes: ByteArray): ByteArray {
        VaultCrypto.u64(bytes.size.toLong()).copyInto(bytes, bytes.size - 40)
        VaultCrypto.hash(bytes.copyOf(bytes.size - 32)).copyInto(bytes, bytes.size - 32)
        return bytes
    }

    private fun read(r: ContainerV2Reader): ByteArray = r.use { MemorySink().also { s -> it.readAll(s) }.toByteArray() }

    @Test
    fun aSetOpensWithItsPhraseAndEveryPieceReadsBack() {
        val p = phrase(1)
        val built = buildSet(area = 2, items = 3, phrase = p)
        assertTrue(BackupSetV1.verify(MemorySource(built.head)))
        OpenedBackupSet.open(MemorySource(built.head), p, expectedSetId = built.setId).use { s ->
            assertEquals(2, s.area)
            assertContentEquals(vaultId, s.vaultId)
            assertContentEquals(built.setId, s.setId)
            assertEquals(7, s.generation)
            assertEquals(createdAt, s.createdAt)
            assertEquals(3, s.manifest.items.size)
            val names = built.items.flatMap { listOf("${it.id.toHex()}.blob", "${it.thumbId.toHex()}.thumb") }
            assertEquals(names, s.pieceNames())
            for (i in 0 until 3) {
                val item = built.items[i]
                assertContentEquals(built.contents[i], read(s.openItem(i, MemorySource(built.pieces.getValue("${item.id.toHex()}.blob")))))
                assertContentEquals(content(500, i), read(s.openThumbnail(i, MemorySource(built.pieces.getValue("${item.thumbId.toHex()}.thumb")))))
            }
        }
        assertEquals(built.setId.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }, BackupSetV1.folderName(built.setId))
    }

    @Test
    fun theHeadHasTheLayoutOfSpec24() {
        val built = buildSet(area = 1, items = 1, phrase = phrase(1))
        val h = built.head
        assertContentEquals("VBS".encodeToByteArray(), h.copyOf(3))
        assertEquals(1, h[3].toInt())
        assertEquals(1, h[4].toInt())
        assertEquals(56L, VaultCrypto.readU32(h, 8))
        assertContentEquals(built.slot.slot, h.copyOfRange(56, 184))
        val length = V2.indexRecordLength(built.sealedIndexSize.toLong())
        assertEquals(length, VaultCrypto.readU64(h, 312))
        assertEquals(320 + length + 46, h.size.toLong())
        val trailer = h.copyOfRange(h.size - 46, h.size)
        assertContentEquals("VBSEND".encodeToByteArray(), trailer.copyOf(6))
        assertEquals(h.size.toLong(), VaultCrypto.readU64(trailer, 6))

        // The info record's plaintext, field by field (§24.1).
        val k = SecretBytes.of(built.infoKey)
        val info = VaultCrypto.open(k, h.copyOfRange(184, 208), h.copyOfRange(208, 312), V2.backupSetInfoAd())
        k.close()
        assertEquals(88, info.size)
        assertContentEquals(vaultId, info.copyOfRange(0, 16))
        assertContentEquals(built.setId, info.copyOfRange(16, 32))
        assertEquals(7L, VaultCrypto.readU64(info, 32))
        assertEquals(createdAt, VaultCrypto.readU64(info, 40))
        assertEquals(1L, VaultCrypto.readU32(info, 48))
        assertContentEquals(ByteArray(4), info.copyOfRange(52, 56))
        assertContentEquals(VaultCrypto.hash(h.copyOfRange(320, 320 + length.toInt())), info.copyOfRange(56, 88))
    }

    /** writeHead's arguments for area 0, so each guard test changes one. */
    private class HeadArgs(val manifest: ManifestV2, val indexKey: SecretBytes, val infoKey: SecretBytes)

    private fun headArgs(
        vmk: SecretBytes = SecretBytes.random(32),
        items: List<ItemV2> = emptyList(),
        children: List<ChildArea> = emptyList(),
    ): HeadArgs {
        val slot = BackupV2.makeBackupSlot(phrase(1), vmk, 0, ops, mem)
        val args = HeadArgs(
            ManifestV2(4, items, children = children, backupSlot = slot),
            VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX),
            VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO),
        )
        vmk.close()
        return args
    }

    /** Runs [block] with [a], then wipes its keys. */
    private fun withKeys(a: HeadArgs, block: (HeadArgs) -> Unit) {
        try {
            block(a)
        } finally {
            a.indexKey.close()
            a.infoKey.close()
        }
    }

    private fun HeadArgs.write(
        vaultId: ByteArray = this@BackupSetV1Test.vaultId,
        setId: ByteArray = ByteArray(16),
        generation: Long = 1,
        manifest: ManifestV2 = this.manifest,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray = BackupSetV1.writeHead(manifest, 0, indexKey, infoKey, vaultId, setId, generation, createdAt, random)

    /** A random source that fails the test if anything is drawn. */
    private val noDraw: (Int) -> ByteArray = { throw AssertionError("drew $it random bytes before refusing") }

    @Test
    fun writeHeadRefusesAWrongLengthVaultIdOrSetId() = withKeys(headArgs()) { a ->
        assertFailsWith<IllegalArgumentException> { a.write(vaultId = ByteArray(15), random = noDraw) }
        assertFailsWith<IllegalArgumentException> { a.write(setId = ByteArray(17), random = noDraw) }
    }

    @Test
    fun writeHeadRefusesAGenerationBelowOne() = withKeys(headArgs()) { a ->
        for (g in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("generation $g") { a.write(generation = g, random = noDraw) }
        }
        // 1 is the first generation and is written.
        assertTrue(BackupSetV1.verify(MemorySource(a.write(generation = 1))))
    }

    @Test
    fun writeHeadLeavesTheDecoysKeyOut() {
        // What writeHead exists to guarantee: a child's VMK never reaches a head,
        // even when the caller passes the area's whole manifest.
        val child = ChildArea(1, SecretBytes.of(ByteArray(32) { 0x5A }), duressSet = true, state = ChildArea.STATE_IN_USE)
        withKeys(headArgs(children = listOf(child))) { a ->
            val head = a.write()
            assertEquals(1, a.manifest.children.size, "the caller's manifest is not changed")
            val length = VaultCrypto.readU64(head, BackupSetV1.OFFSET_INDEX_LENGTH).toInt()
            val record = head.copyOfRange(BackupSetV1.OFFSET_INDEX, BackupSetV1.OFFSET_INDEX + length)
            IndexFileV2.openRecord(record, 0, a.indexKey, vaultId).manifest.use { assertTrue(it.children.isEmpty()) }
            OpenedBackupSet.open(MemorySource(head), phrase(1)).use { assertTrue(it.manifest.children.isEmpty()) }
        }
    }

    @Test
    fun writeHeadRefusesAnEntryStillBeingFolded() {
        // Its fold key would be sealed into the head (§15.3: no backup while anything is mid-fold).
        val folding = ItemV2(
            ObjectId.random(), ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", 1_000, 1, 2,
            pendingFold = SecretBytes.of(ByteArray(80) { 4 }),
        )
        withKeys(headArgs(items = listOf(folding))) { a ->
            assertFailsWith<IllegalArgumentException> { a.write(random = noDraw) }
        }
    }

    @Test
    fun writeHeadRefusesAManifestWithoutABackupSlot() = withKeys(headArgs()) { a ->
        assertFailsWith<IllegalArgumentException> { a.write(manifest = ManifestV2(4, emptyList()), random = noDraw) }
    }

    @Test
    fun writeHeadRefusesAnIndexTooLargeForTheReader() {
        // A record over Sections.MAX_INDEX_BYTES makes a head no reader opens. Sealing a
        // 64 MiB index in a unit test is too slow, so the guard writeHead calls is tested alone.
        BackupSetV1.requireHeadFits(Sections.MAX_INDEX_BYTES)
        assertFailsWith<IllegalArgumentException> { BackupSetV1.requireHeadFits(Sections.MAX_INDEX_BYTES + 1) }
    }

    @Test
    fun aWrongPhraseIsWrongRecoveryPhrase() {
        val built = buildSet(area = 0, items = 1, phrase = phrase(1))
        assertFailsWith<WrongRecoveryPhraseException> { OpenedBackupSet.open(MemorySource(built.head), phrase(2)) }
    }

    @Test
    fun aFlippedByteAnywhereInTheHeadIsRefused() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        for (at in listOf(10, 60, 200, 330, built.head.size - 1)) {
            val bytes = built.head.copyOf()
            bytes[at] = (bytes[at].toInt() xor 1).toByte()
            val e = assertFailsWith<DamagedV2Exception>("byte $at") { OpenedBackupSet.open(MemorySource(bytes), p) }
            assertEquals(DamagedV2Exception.Reason.WRONG_HASH, e.reason, "byte $at")
        }
    }

    @Test
    fun aCutOffHeadIsDamagedNotACrash() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        for (n in listOf(0, 55, 319, built.head.size - 1)) {
            assertFailsWith<DamagedV2Exception>("cut to $n") { OpenedBackupSet.open(MemorySource(built.head.copyOf(n)), p) }
        }
        val huge = built.head.copyOf()
        VaultCrypto.u64(Long.MAX_VALUE).copyInto(huge, BackupSetV1.OFFSET_INDEX_LENGTH)
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(MemorySource(retrail(huge)), p) }
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, e.reason)
        // A length within the bounds that does not match the file's size.
        val off = built.head.copyOf()
        VaultCrypto.u64(VaultCrypto.readU64(off, BackupSetV1.OFFSET_INDEX_LENGTH) * 2).copyInto(off, BackupSetV1.OFFSET_INDEX_LENGTH)
        val e2 = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(MemorySource(retrail(off)), p) }
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, e2.reason)
    }

    @Test
    fun anIndexRecordBelowTheFloorIsRefusedBeforeArgon2id() {
        // A forged head whose record is shorter than 524,288 bytes, its length and
        // trailer made to match: the size floor stops it before Argon2id, and
        // verify() refuses it unhashed (without the floor the head opens as far
        // as index_hash, which says WRONG_HASH).
        val p = phrase(1)
        val head = buildSet(area = 0, items = 1, phrase = p).head
        val length = V2.MIN_INDEX_RECORD_BYTES.toInt() - 1_024
        val bytes = head.copyOf(BackupSetV1.OFFSET_INDEX + length) + BackupSetV1.TRAILER_MAGIC + ByteArray(40)
        VaultCrypto.u64(length.toLong()).copyInto(bytes, BackupSetV1.OFFSET_INDEX_LENGTH)
        val forged = MemorySource(retrail(bytes))
        assertTrue(Sections.verify(forged, BackupSetV1.TRAILER_MAGIC), "its trailer is a good one")
        assertFalse(BackupSetV1.verify(forged))
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(forged, p) }
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, e.reason)
    }

    @Test
    fun anIndexRecordAboveTheCeilingIsRefusedBeforeItIsRead() {
        // A forged head one byte over Sections.MAX_INDEX_BYTES, its size and trailer
        // made to match, served lazily so the test allocates nothing big. The size
        // ceiling stops it before the record is allocated and Argon2id runs, and
        // verify() refuses it unhashed (without it: a 64 MiB read, Argon2id, then
        // WRONG_HASH).
        val p = phrase(1)
        val head = buildSet(area = 0, items = 1, phrase = p).head
        val prefix = head.copyOf(BackupSetV1.OFFSET_INDEX)
        VaultCrypto.u64(Sections.MAX_INDEX_BYTES + 1).copyInto(prefix, BackupSetV1.OFFSET_INDEX_LENGTH)
        val forged = LazyHead(prefix, Sections.MAX_INDEX_BYTES + 1)
        assertTrue(Sections.verify(forged, BackupSetV1.TRAILER_MAGIC), "its trailer is a good one")
        assertFalse(BackupSetV1.verify(forged))
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(forged, p) }
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, e.reason)
    }

    /** A source of [size] bytes that fails the test if any byte is read. */
    private class Unreadable(override val size: Long) : RandomAccessSource {
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) =
            throw AssertionError("read $length bytes at $position")
    }

    @Test
    fun aHeadOutsideTheSizeRangeIsNotHashed() {
        // A stray multi-gigabyte head.new, or one a byte outside either bound:
        // verify() and open() refuse it by its size alone, reading nothing.
        val p = phrase(1)
        for (size in listOf(0L, BackupSetV1.MIN_HEAD_BYTES - 1, BackupSetV1.MAX_HEAD_BYTES + 1, 5L shl 30, Long.MAX_VALUE)) {
            val source = Unreadable(size)
            assertFalse(BackupSetV1.verify(source), "size $size")
            val e = assertFailsWith<DamagedV2Exception>("size $size") { OpenedBackupSet.open(source, p) }
            assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, e.reason, "size $size")
            assertNull(BackupSetV1.chooseHead(null, source))
        }
        assertEquals(366L + 524_288, BackupSetV1.MIN_HEAD_BYTES)
        assertEquals(366L + 67_108_864, BackupSetV1.MAX_HEAD_BYTES)
        // A one-item head is the smallest there is, and verifies.
        val head = buildSet(area = 0, items = 1, phrase = p).head
        assertEquals(BackupSetV1.MIN_HEAD_BYTES, head.size.toLong())
        assertTrue(BackupSetV1.verify(MemorySource(head)))
    }

    /**
     * A head of [prefix] (header, slot, info, length), then [recordLength] zero
     * bytes, then a valid trailer, made up as it is read.
     */
    private class LazyHead(private val prefix: ByteArray, recordLength: Long) : RandomAccessSource {
        override val size: Long = prefix.size + recordLength + Sections.TRAILER_BYTES
        private val trailer: ByteArray
        private val recordEnd = prefix.size + recordLength

        init {
            val start = BackupSetV1.TRAILER_MAGIC + VaultCrypto.u64(size)
            val hash = VaultCrypto.streamingHash()
            hash.update(prefix)
            val zeros = ByteArray(1 shl 20)
            var left = recordLength
            while (left > 0) {
                val n = minOf(left, zeros.size.toLong()).toInt()
                hash.update(zeros, 0, n)
                left -= n
            }
            hash.update(start)
            trailer = start + hash.finish()
        }

        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            require(position >= 0 && position + length <= size)
            var at = position
            var o = offset
            val end = position + length
            while (at < end) {
                val n: Int
                when {
                    at < prefix.size -> {
                        n = minOf(end, prefix.size.toLong()).minus(at).toInt()
                        prefix.copyInto(into, o, at.toInt(), at.toInt() + n)
                    }
                    at < recordEnd -> {
                        n = (minOf(end, recordEnd) - at).toInt()
                        into.fill(0, o, o + n)
                    }
                    else -> {
                        n = (end - at).toInt()
                        trailer.copyInto(into, o, (at - recordEnd).toInt(), (at - recordEnd).toInt() + n)
                    }
                }
                at += n
                o += n
            }
        }
    }

    @Test
    fun aNewerSetVersionAsksForAnUpdate() {
        val p = phrase(1)
        val bytes = buildSet(area = 0, items = 1, phrase = p).head.copyOf()
        bytes[4] = 2
        VaultCrypto.u32(Crc32.of(bytes, 0, 48)).copyInto(bytes, 48)
        assertFailsWith<UnsupportedFormatVersionException> { OpenedBackupSet.open(MemorySource(retrail(bytes)), p) }
    }

    @Test
    fun aBackupFileAndAHeadAreNotMistakenForEachOther() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val vmk = SecretBytes.random(32)
        val slot = BackupV2.makeBackupSlot(p, vmk, 0, ops, mem)
        val index = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX).let { k ->
            IndexFileV2.sealRecord(ManifestV2(4, emptyList(), backupSlot = slot), 0, k, vaultId).also { k.close() }
        }
        val sink = MemorySink()
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        BackupV2Writer(sink, slot, info, vaultId, createdAt, 0, index).finish()
        info.close()
        vmk.close()
        val backup = MemorySource(sink.toByteArray())
        assertFalse(BackupSetV1.verify(backup))
        // Refused by its size (outside a head's range), its trailer or its magic: never opened as a head.
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(backup, p) }
        assertTrue(e.reason in setOf(DamagedV2Exception.Reason.BAD_LENGTH, DamagedV2Exception.Reason.BAD_MAGIC, DamagedV2Exception.Reason.WRONG_HASH), "${e.reason}")
        val e2 = assertFailsWith<DamagedV2Exception> { OpenedBackupV2.open(MemorySource(built.head), p) }
        assertEquals(DamagedV2Exception.Reason.BAD_MAGIC, e2.reason)
    }

    @Test
    fun aHeadInTheWrongSetFolderIsRefused() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(MemorySource(built.head), p, expectedSetId = ByteArray(16)) }
        assertEquals(DamagedV2Exception.Reason.BAD_LAYOUT, e.reason)
    }

    @Test
    fun aPieceRenamedToAnotherItemIsRefused() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 2, phrase = p, size = { 5_000 })
        val other = built.pieces.getValue("${built.items[1].id.toHex()}.blob")
        OpenedBackupSet.open(MemorySource(built.head), p).use { s ->
            val e = assertFailsWith<DamagedV2Exception> { s.openItem(0, MemorySource(other)) }
            assertEquals(DamagedV2Exception.Reason.WRONG_ITEM_ID, e.reason)
        }
    }

    @Test
    fun aPieceOfTheWrongSizeIsRefused() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val piece = built.pieces.getValue("${built.items[0].id.toHex()}.blob")
        val thumb = built.pieces.getValue("${built.items[0].thumbId.toHex()}.thumb")
        OpenedBackupSet.open(MemorySource(built.head), p).use { s ->
            val e = assertFailsWith<DamagedV2Exception> { s.openItem(0, MemorySource(piece.copyOf(piece.size - 1))) }
            assertEquals(DamagedV2Exception.Part.ITEM, e.part)
            assertEquals(DamagedV2Exception.Reason.WRONG_SIZE, e.reason)
            val e2 = assertFailsWith<DamagedV2Exception> { s.openThumbnail(0, MemorySource(thumb.copyOf(thumb.size - 1))) }
            assertEquals(DamagedV2Exception.Reason.WRONG_SIZE, e2.reason)
            // The size is checked before anything is read: garbage of the wrong size is WRONG_SIZE, not BAD_MAGIC.
            val e3 = assertFailsWith<DamagedV2Exception> { s.openItem(0, MemorySource(ByteArray(piece.size + 16))) }
            assertEquals(DamagedV2Exception.Reason.WRONG_SIZE, e3.reason)
        }
    }

    @Test
    fun anInboxSealedPieceDoesNotOpen() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val item = built.items[0]
        val good = built.pieces.getValue("${item.id.toHex()}.blob")
        val meta = InboxMeta(
            ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_SHARE_IN, 0, 0, 0, 0, ObjectId.of(ByteArray(16) { 9 }),
            ByteArray(32) { 3 }, "image/jpeg", "a.jpg",
        )
        val seed = SecretBytes.of(ByteArray(32) { (it + 7).toByte() })
        val inbox = VaultCrypto.boxSeedKeypair(seed)
        seed.close()
        val sealed = inbox.use { pair ->
            MemorySink().also { s ->
                ContainerV2Writer(s, ItemKind.BLOB, ContainerContext.Vault(vaultId, 0), item.id.toByteArray(), KeyRegionSealer.Inbox(pair.publicKey, meta))
                    .apply { write(built.contents[0]); finish() }
            }.toByteArray()
        }
        assertEquals(good.size, sealed.size, "same size as the real piece")
        OpenedBackupSet.open(MemorySource(built.head), p).use { s ->
            val e = assertFailsWith<VaultTamperedException> { s.openItem(0, MemorySource(sealed)) }
            assertFalse(e is DamagedV2Exception, "the kind 1 open fails; kind 2 is never tried")
        }
    }

    @Test
    fun chooseHeadPrefersACompleteHeadNew() {
        val p = phrase(1)
        val g1 = MemorySource(buildSet(area = 0, items = 1, phrase = p, generation = 1).head)
        val g2bytes = buildSet(area = 0, items = 1, phrase = p, generation = 2).head
        val g2 = MemorySource(g2bytes)
        assertSame(g2, BackupSetV1.chooseHead(g1, g2))
        assertSame(g2, BackupSetV1.chooseHead(null, g2))
        assertNull(BackupSetV1.chooseHead(null, null))
        OpenedBackupSet.open(BackupSetV1.chooseHead(g1, g2)!!, p).use { assertEquals(2, it.generation) }
    }

    @Test
    fun chooseHeadIgnoresAHalfWrittenHeadNew() {
        val p = phrase(1)
        val g1 = MemorySource(buildSet(area = 0, items = 1, phrase = p, generation = 1).head)
        val g2bytes = buildSet(area = 0, items = 1, phrase = p, generation = 2).head
        val half = MemorySource(g2bytes.copyOf(g2bytes.size / 2))
        assertSame(g1, BackupSetV1.chooseHead(g1, half))
        assertSame(g1, BackupSetV1.chooseHead(g1, null))
    }

    @Test
    fun theInfoRecordDomainIsItsOwn() {
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val bytes = built.head.copyOf()
        val at = BackupSetV1.OFFSET_INFO
        val nonce = bytes.copyOfRange(at, at + 24)
        val k = SecretBytes.of(built.infoKey)
        val plain = VaultCrypto.open(k, nonce, bytes.copyOfRange(at + 24, at + BackupSetV1.INFO_BYTES), V2.backupSetInfoAd())
        assertEquals(BackupSetV1.INFO_PLAIN_BYTES, plain.size)
        val resealed = VaultCrypto.seal(k, nonce, plain, V2.backupInfoAd())
        k.close()
        resealed.copyInto(bytes, at + 24)
        val e = assertFailsWith<VaultTamperedException> { OpenedBackupSet.open(MemorySource(retrail(bytes)), p) }
        assertFalse(e is DamagedV2Exception, "the info record does not open under backup v2's domain")
    }

    @Test
    fun aBackupFileInsideAHeadsSizeRangeIsRefusedByItsTrailer() {
        // P10.5 review: a .vault file whose size falls inside a head's range is refused
        // by its trailer (and, that forged, by its magic), not by the size floor.
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val vmk = SecretBytes.random(32)
        val slot = BackupV2.makeBackupSlot(p, vmk, 0, ops, mem)
        val index = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX).let { k ->
            IndexFileV2.sealRecord(ManifestV2(4, built.items, backupSlot = slot), 0, k, vaultId).also { k.close() }
        }
        val sink = MemorySink()
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        val item = built.items[0]
        BackupV2Writer(sink, slot, info, vaultId, createdAt, 1, index).apply {
            section(Sections.TYPE_BLOB, MemorySource(built.pieces.getValue(BackupSetV1.pieceName(item.id, ItemKind.BLOB))))
            section(Sections.TYPE_THUMBNAIL, MemorySource(built.pieces.getValue(BackupSetV1.pieceName(item.thumbId, ItemKind.THUMBNAIL))))
            finish()
        }
        info.close()
        vmk.close()
        val bytes = sink.toByteArray()
        assertTrue(bytes.size.toLong() in BackupSetV1.MIN_HEAD_BYTES..BackupSetV1.MAX_HEAD_BYTES, "size ${bytes.size}")
        assertTrue(BackupV2.verify(MemorySource(bytes)), "a good backup file")
        assertFalse(BackupSetV1.verify(MemorySource(bytes)))
        val e = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(MemorySource(bytes), p) }
        assertEquals(DamagedV2Exception.Reason.WRONG_HASH, e.reason)
        assertNull(readOwn(MemorySource(bytes), 0, built))
        // Its trailer forged to a head's: the trailer passes, the magic refuses it.
        val forged = bytes.copyOf()
        BackupSetV1.TRAILER_MAGIC.copyInto(forged, forged.size - Sections.TRAILER_BYTES)
        retrail(forged)
        assertTrue(BackupSetV1.verify(MemorySource(forged)), "its trailer is a good one")
        val e2 = assertFailsWith<DamagedV2Exception> { OpenedBackupSet.open(MemorySource(forged), p) }
        assertEquals(DamagedV2Exception.Reason.BAD_MAGIC, e2.reason)
        assertNull(readOwn(MemorySource(forged), 0, built))
    }

    @Test
    fun aHeadCutInsideTheSizeRangeIsRefused() {
        // P10.5 review: a head larger than the smallest (here padded by 8 KiB, its
        // length and trailer made to match), cut so it is still inside the size
        // range: refused by its trailer, not by the size floor.
        val p = phrase(1)
        val built = buildSet(area = 0, items = 1, phrase = p)
        val length = VaultCrypto.readU64(built.head, BackupSetV1.OFFSET_INDEX_LENGTH).toInt()
        val extra = 8_192
        val padded = built.head.copyOf(BackupSetV1.OFFSET_INDEX + length) + ByteArray(extra) + BackupSetV1.TRAILER_MAGIC + ByteArray(40)
        VaultCrypto.u64((length + extra).toLong()).copyInto(padded, BackupSetV1.OFFSET_INDEX_LENGTH)
        retrail(padded)
        assertTrue(BackupSetV1.verify(MemorySource(padded)), "a well-formed head, larger than the smallest")
        for (cut in listOf(1, 46, 4_096, extra)) {
            val bytes = padded.copyOf(padded.size - cut)
            assertTrue(bytes.size >= BackupSetV1.MIN_HEAD_BYTES, "cut $cut stays inside the range")
            assertFalse(BackupSetV1.verify(MemorySource(bytes)), "cut $cut")
            val e = assertFailsWith<DamagedV2Exception>("cut $cut") { OpenedBackupSet.open(MemorySource(bytes), p) }
            assertEquals(DamagedV2Exception.Reason.WRONG_HASH, e.reason, "cut $cut")
        }
    }

    /** [BackupSetV1.readOwnHead] with [keys]'s `index_key` and `backup_info_key`, wiped after. */
    private fun readOwn(head: RandomAccessSource, area: Int, keys: Built, vaultId: ByteArray = this.vaultId): OwnHead? {
        val indexKey = SecretBytes.of(keys.indexKey)
        val infoKey = SecretBytes.of(keys.infoKey)
        try {
            return BackupSetV1.readOwnHead(head, area, indexKey, infoKey, vaultId)
        } finally {
            indexKey.close()
            infoKey.close()
        }
    }

    @Test
    fun ownKeysReadTheirHead() {
        val built = buildSet(area = 2, items = 3, phrase = phrase(1))
        val own = assertNotNull(readOwn(MemorySource(built.head), 2, built))
        assertContentEquals(built.setId, own.setId)
        assertEquals(7L, own.generation)
        assertEquals(4L, own.indexGeneration, "the manifest's generation, not the head's")
    }

    @Test
    fun anotherAreasKeysGetNull() {
        // A decoy (another area, another VMK) on the phone where the owner set up backup.
        val p = phrase(1)
        val owner = buildSet(area = 0, items = 1, phrase = p)
        val decoy = buildSet(area = 1, items = 1, phrase = p)
        assertNull(readOwn(MemorySource(owner.head), 1, decoy))
        assertNull(readOwn(MemorySource(owner.head), 0, decoy))
        assertNull(readOwn(MemorySource(decoy.head), 0, owner))
        // The owner's keys under another area's number: the info opens, the index does not.
        assertNull(readOwn(MemorySource(owner.head), 1, owner))
        assertNotNull(readOwn(MemorySource(owner.head), 0, owner))
        assertNotNull(readOwn(MemorySource(decoy.head), 1, decoy))
    }

    @Test
    fun aHeadOfAnotherVaultGetsNull() {
        val built = buildSet(area = 0, items = 1, phrase = phrase(1))
        assertNull(readOwn(MemorySource(built.head), 0, built, vaultId = ByteArray(16) { 9 }))
        assertNull(readOwn(MemorySource(built.head), 0, built, vaultId = ByteArray(15)))
        // Its info record names another vault, sealed under these very keys.
        val other = resealInfo(built.head.copyOf(), built) { ByteArray(16) { 9 }.copyInto(it, 0) }
        assertNull(readOwn(MemorySource(retrail(other)), 0, built))
    }

    /** Opens the info record of [bytes] with [keys], lets [edit] change its plaintext, and seals it back. */
    private fun resealInfo(bytes: ByteArray, keys: Built, edit: (ByteArray) -> Unit): ByteArray {
        val at = BackupSetV1.OFFSET_INFO
        val k = SecretBytes.of(keys.infoKey)
        try {
            val nonce = bytes.copyOfRange(at, at + VaultCrypto.NONCE_BYTES)
            val plain = VaultCrypto.open(k, nonce, bytes.copyOfRange(at + VaultCrypto.NONCE_BYTES, at + BackupSetV1.INFO_BYTES), V2.backupSetInfoAd())
            edit(plain)
            VaultCrypto.seal(k, nonce, plain, V2.backupSetInfoAd()).copyInto(bytes, at + VaultCrypto.NONCE_BYTES)
        } finally {
            k.close()
        }
        return bytes
    }

    @Test
    fun aDamagedHeadGetsNullNotAThrow() {
        val built = buildSet(area = 0, items = 1, phrase = phrase(1))
        val head = built.head
        fun own(bytes: ByteArray) = readOwn(MemorySource(bytes), 0, built)
        fun flip(bytes: ByteArray, at: Int) = bytes.also { it[at] = (it[at].toInt() xor 1).toByte() }
        assertNotNull(own(head))

        // The trailer: a flipped byte anywhere, a cut, a size outside the range (nothing read).
        for (at in listOf(0, 10, 60, 200, 330, head.size - 1)) assertNull(own(flip(head.copyOf(), at)), "byte $at")
        for (n in listOf(0, 55, 319, head.size - 1)) assertNull(own(head.copyOf(n)), "cut to $n")
        for (size in listOf(0L, BackupSetV1.MIN_HEAD_BYTES - 1, BackupSetV1.MAX_HEAD_BYTES + 1, 5L shl 30)) {
            assertNull(readOwn(Unreadable(size), 0, built), "size $size")
        }

        // Past a trailer forged to match: the header, the slot, the lengths, and the
        // sealed parts: the info record, the index record or its filler (index_hash),
        // a record changed with the info resealed to match (the record does not open),
        // and an info with the wrong item count.
        val length = VaultCrypto.readU64(head, BackupSetV1.OFFSET_INDEX_LENGTH).toInt()
        fun record(bytes: ByteArray) = bytes.copyOfRange(BackupSetV1.OFFSET_INDEX, BackupSetV1.OFFSET_INDEX + length)
        val forgeries = mapOf(
            "magic" to head.copyOf().also { it[0] = 'X'.code.toByte() },
            "newer min_reader_version" to head.copyOf().also {
                it[4] = 2
                VaultCrypto.u32(Crc32.of(it, 0, 48)).copyInto(it, 48)
            },
            "slot" to flip(head.copyOf(), BackupSetV1.OFFSET_SLOT + 5),
            "huge length" to head.copyOf().also { VaultCrypto.u64(Long.MAX_VALUE).copyInto(it, BackupSetV1.OFFSET_INDEX_LENGTH) },
            "length not the size" to head.copyOf().also { VaultCrypto.u64(length * 2L).copyInto(it, BackupSetV1.OFFSET_INDEX_LENGTH) },
            "info" to flip(head.copyOf(), BackupSetV1.OFFSET_INFO + 30),
            "record" to flip(head.copyOf(), BackupSetV1.OFFSET_INDEX + 30),
            "filler" to flip(head.copyOf(), BackupSetV1.OFFSET_INDEX + length - 1),
            "record that does not open" to flip(head.copyOf(), BackupSetV1.OFFSET_INDEX + 30).let { b ->
                resealInfo(b, built) { VaultCrypto.hash(record(b)).copyInto(it, 56) }
            },
            "item count" to resealInfo(head.copyOf(), built) { VaultCrypto.u32(2).copyInto(it, 48) },
        )
        for ((name, bytes) in forgeries) {
            val forged = retrail(bytes)
            assertTrue(BackupSetV1.verify(MemorySource(forged)), "$name: its trailer is a good one")
            assertNull(own(forged), name)
        }
    }
}
