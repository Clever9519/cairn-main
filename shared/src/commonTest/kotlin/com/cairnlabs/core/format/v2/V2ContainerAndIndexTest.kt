package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The v2 container (§8, §9), the schema 5 manifest (§10.3) and the `index` file (§10). */
class V2ContainerAndIndexTest {

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val itemId = ByteArray(16) { (it + 200).toByte() }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun key(fill: Int) = SecretBytes.of(ByteArray(32) { (it + fill).toByte() })
    private fun content(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }

    private fun pair(fill: Int): VaultCrypto.BoxKeyPair {
        val s = key(fill)
        try {
            return VaultCrypto.boxSeedKeypair(s)
        } finally {
            s.close()
        }
    }

    private fun write(kind: ItemKind, ctx: ContainerContext, sealer: KeyRegionSealer, data: ByteArray): ByteArray {
        val sink = MemorySink()
        ContainerV2Writer(sink, kind, ctx, itemId, sealer).apply { write(data); finish() }
        return sink.toByteArray()
    }

    private fun read(bytes: ByteArray, kind: ItemKind, ctx: ContainerContext, opener: KeyRegionOpener): ByteArray =
        ContainerV2Reader.open(MemorySource(bytes), kind, ctx, itemId, opener).use { r ->
            MemorySink().also { r.readAll(it) }.toByteArray()
        }

    // ---- Containers -------------------------------------------------------

    @Test
    fun itemsArePaddedAndReadBackExactly() {
        val ctx = ContainerContext.Vault(vaultId, 1)
        for (n in listOf(0, 1, 300, 65_535, 65_536, 65_537, 200_000)) {
            val data = content(n)
            val bytes = write(ItemKind.BLOB, ctx, KeyRegionSealer.Wrapped(key(2)), data)
            assertEquals(ContainerV2.containerSize(ItemKind.BLOB, n.toLong()), bytes.size.toLong(), "size for $n")
            assertTrue(bytes.size >= 608 + 65_536 + 16, "at least the 64 KiB minimum")
            assertContentEquals(data, read(bytes, ItemKind.BLOB, ctx, KeyRegionOpener.Wrapped(key(2))), "item of $n")
        }
    }

    @Test
    fun everyThumbnailIsTheSameSizeAndAPlaceholderIsEmpty() {
        val ctx = ContainerContext.Vault(vaultId, 0)
        for (n in listOf(0, 3_000, 65_520)) {
            val bytes = write(ItemKind.THUMBNAIL, ctx, KeyRegionSealer.Wrapped(key(3)), content(n))
            assertEquals(608 + 65_536, bytes.size)
            assertEquals(n, read(bytes, ItemKind.THUMBNAIL, ctx, KeyRegionOpener.Wrapped(key(3))).size)
        }
        assertFailsWith<IllegalArgumentException> {
            ContainerV2Writer(MemorySink(), ItemKind.THUMBNAIL, ctx, itemId, KeyRegionSealer.Wrapped(key(3))).write(content(65_521))
        }
    }

    @Test
    fun theAreaIsBoundInTheKeyRegionNotInTheChunks() {
        val bytes = write(ItemKind.BLOB, ContainerContext.Vault(vaultId, 1), KeyRegionSealer.Wrapped(key(2)), content(10))
        assertFailsWith<VaultTamperedException> {
            read(bytes, ItemKind.BLOB, ContainerContext.Vault(vaultId, 2), KeyRegionOpener.Wrapped(key(2)))
        }
        assertFailsWith<VaultTamperedException> {
            read(bytes, ItemKind.THUMBNAIL, ContainerContext.Vault(vaultId, 1), KeyRegionOpener.Wrapped(key(2)))
        }
    }

    @Test
    fun aShareContainerNeverOpensAsAVaultContainer() {
        val bytes = write(ItemKind.BLOB, ContainerContext.Share(vaultId), KeyRegionSealer.Wrapped(key(2)), content(10))
        assertContentEquals(content(10), read(bytes, ItemKind.BLOB, ContainerContext.Share(vaultId), KeyRegionOpener.Wrapped(key(2))))
        for (area in 0..2) {
            assertFailsWith<VaultTamperedException> {
                read(bytes, ItemKind.BLOB, ContainerContext.Vault(vaultId, area), KeyRegionOpener.Wrapped(key(2)))
            }
        }
    }

    @Test
    fun aLockedCaptureCarriesItsMetadataAndFoldsToKind1() {
        val ctx = ContainerContext.Vault(vaultId, 2)
        val meta = InboxMeta(
            ItemV2.MEDIA_FILE, ItemV2.SOURCE_SHARE_IN, -5, 0, 0, 0, ObjectId.of(ByteArray(16) { 9 }),
            ByteArray(32) { 3 }, "application/pdf", "Ação – ünïcode.pdf",
        )
        pair(7).use { inbox ->
            val bytes = write(ItemKind.BLOB, ctx, KeyRegionSealer.Inbox(inbox.publicKey, meta), content(5_000))
            assertFailsWith<VaultTamperedException> { read(bytes, ItemKind.BLOB, ctx, KeyRegionOpener.Wrapped(key(2))) }
            val region: OpenedKeyRegion
            ContainerV2Reader.open(MemorySource(bytes), ItemKind.BLOB, ctx, itemId, KeyRegionOpener.Inbox(inbox)).use { r ->
                assertEquals(2, r.keyRegionKind)
                assertEquals(meta, r.meta?.let { it.copy(captureSha256 = meta.captureSha256) })
                assertContentEquals(meta.captureSha256, r.meta!!.captureSha256)
                assertEquals(5_000, MemorySink().also { r.readAll(it) }.toByteArray().size)
            }
            // The fold (§16.4 step 2.2): same content key and length, kind 1 under the area's key.
            region = ContainerV2.openKeyRegion(
                bytes.copyOfRange(48, 608), KeyRegionOpener.Inbox(inbox), ItemKind.BLOB, ctx, itemId,
            )
            val sink = MemorySink().also { it.write(bytes, 0, bytes.size) }
            region.use { ContainerV2.rewrapKeyRegion(sink, ItemKind.BLOB, ctx, itemId, it.contentKey, it.trueLength, key(2)) }
            val folded = sink.toByteArray()
            assertContentEquals(bytes.copyOfRange(608, bytes.size), folded.copyOfRange(608, folded.size), "chunks untouched")
            assertContentEquals(content(5_000), read(folded, ItemKind.BLOB, ctx, KeyRegionOpener.Wrapped(key(2))))
            assertFailsWith<VaultTamperedException> { read(folded, ItemKind.BLOB, ctx, KeyRegionOpener.Inbox(inbox)) }
        }
    }

    @Test
    fun structuralFaultsAreRefused() {
        val ctx = ContainerContext.Vault(vaultId, 0)
        val good = write(ItemKind.BLOB, ctx, KeyRegionSealer.Wrapped(key(2)), content(100))
        fun reason(bytes: ByteArray, id: ByteArray = itemId) = assertFailsWith<DamagedV2Exception> {
            ContainerV2Reader.open(MemorySource(bytes), ItemKind.BLOB, ctx, id, KeyRegionOpener.Wrapped(key(2)))
        }.reason
        assertEquals(DamagedV2Exception.Reason.WRONG_SIZE, reason(good + byteArrayOf(0)))
        assertEquals(DamagedV2Exception.Reason.WRONG_ITEM_ID, reason(good, ByteArray(16)))
        assertEquals(DamagedV2Exception.Reason.BAD_MAGIC, reason(good.copyOf().also { it[0] = 0 }))
        val flipped = good.copyOf().also { it[700] = (it[700].toInt() xor 1).toByte() }
        assertFailsWith<VaultTamperedException> { read(flipped, ItemKind.BLOB, ctx, KeyRegionOpener.Wrapped(key(2))) }
    }

    // ---- Manifest, schema 6 (5 plus the recovery words, P19.1) -------------

    private fun richItem(n: Int) = ItemV2(
        id = ObjectId.of(ByteArray(16) { (n + it).toByte() }), thumbId = ObjectId.of(ByteArray(16) { (n + it + 50).toByte() }),
        mediaType = ItemV2.MEDIA_AUDIO, mimeType = "audio/aac", plaintextSize = 480_000, createdAt = -86_400_000,
        addedAt = 1_763_000_000_000, durationMs = 30_000, deletedAt = 1_763_100_000_000, favourite = true,
        caption = "a caption", originalName = "Memo.aac", captureSha256 = ByteArray(32) { 5 },
        deleteAfter = 1_800_000_000_000, linkedIds = listOf(ObjectId.of(ByteArray(16) { 1 })),
        marksMs = listOf(0, 1_500, 4_294_967_295), title = "Interview", journalDay = -3, source = ItemV2.SOURCE_RECORDER,
        pendingFold = SecretBytes.of(ByteArray(80) { 4 }),
    )

    @Test
    fun everySchema7FieldRoundTrips() {
        val m = ManifestV2(
            generation = 7, items = listOf(richItem(1)),
            albums = listOf(
                Album(ObjectId.of(ByteArray(16) { 8 }), "Été", 5, null),
                // P20.4 (schema 7): a folder of the Files tab.
                Album(ObjectId.of(ByteArray(16) { 7 }), "Papers", 6, null, forFiles = true),
            ),
            areaSettings = AreaSettings(ByteArray(20) { 1 }, 2, 3, 30),
            children = listOf(ChildArea(2, key(6), duressSet = true, state = ChildArea.STATE_IN_USE)),
            lastBackupAt = 99, erasePending = true, freeAreas = listOf(0, 2), fingerprintSlotHash = ByteArray(32) { 6 },
            backupSlot = BackupSlotRecord(ByteArray(16) { 1 }, 2, 19_922_944, ByteArray(128) { 2 }), duressSpent = true,
            recoveryEntropy = SecretBytes.of(ByteArray(16) { 9 }), wordsNotSaved = true,
        )
        val bytes = ManifestV2Codec.encode(m)
        ManifestV2Codec.decode(bytes).use { b ->
            assertEquals(7, b.schemaVersion)
            assertEquals(listOf(false, true), b.albums.map { it.forFiles })
            assertTrue(b.recoveryEntropy!!.contentEquals(SecretBytes.of(ByteArray(16) { 9 })))
            assertTrue(b.wordsNotSaved)
            assertContentEquals(bytes, ManifestV2Codec.encode(b), "a second encode is byte-identical")
            val i = b.items.single()
            assertEquals(listOf(0L, 1_500L, 4_294_967_295L), i.marksMs)
            assertEquals(-3, i.journalDay)
            assertTrue(i.pendingFold!!.contentEquals(SecretBytes.of(ByteArray(80) { 4 })))
            assertTrue(b.children.single().vmk.contentEquals(key(6)))
            assertEquals(listOf(0, 2), b.freeAreas)
            assertEquals(30, b.areaSettings!!.backupReminderDays)
            m.close()
        }
    }

    @Test
    fun aSchema5IndexReadsAsWordsSavedAndNoneKeptAndIsWrittenAsTheCurrentSchema() {
        // An index from before P19.1 has neither field: the owner typed the words back at setup.
        val old = ManifestV2(3, emptyList(), schemaVersion = 5)
        val bytes = ManifestV2Codec.encode(old)
        ManifestV2Codec.decode(bytes).use { b ->
            assertEquals(null, b.recoveryEntropy)
            assertEquals(false, b.wordsNotSaved)
            assertEquals(7, b.schemaVersion, "a write is always in the current schema")
        }
    }

    @Test
    fun closingTheManifestWipesTheRecoveryWords() {
        val m = ManifestV2(1, emptyList(), recoveryEntropy = SecretBytes.of(ByteArray(16) { 3 }))
        assertTrue(m.secrets().any { it === m.recoveryEntropy }, "it is key material the index holds")
        m.close()
        assertTrue(m.recoveryEntropy!!.isClosed)
    }

    @Test
    fun recoveryEntropyOfTheWrongLengthIsRefused() {
        assertFailsWith<IllegalArgumentException> { ManifestV2(1, emptyList(), recoveryEntropy = SecretBytes.of(ByteArray(15))) }
    }

    @Test
    fun repeatedUint32FieldsArePacked() {
        val m = ManifestV2(1, emptyList(), freeAreas = listOf(1, 2))
        // field 12, wire type 2 (length-delimited): tag 0x62, length 2, then 1, 2.
        val bytes = ManifestV2Codec.encode(m)
        assertTrue(bytes.toList().windowed(4).any { it == listOf<Byte>(0x62, 2, 1, 2) }, bytes.joinToString { it.toString() })
    }

    @Test
    fun closingTheManifestWipesItsKeys() {
        val m = ManifestV2(1, listOf(richItem(1)), children = listOf(ChildArea(1, key(6), false, 2)))
        m.close()
        assertTrue(m.children.single().vmk.isClosed)
        assertTrue(m.items.single().pendingFold!!.isClosed)
    }

    // ---- The index file -----------------------------------------------------

    private fun sealed(area: Int, items: Int, k: SecretBytes) =
        IndexFileV2.sealRecord(
            ManifestV2(1, List(items) { n -> ItemV2(ObjectId.of(ByteArray(16) { (n * 7 + it).toByte() }), ObjectId.of(ByteArray(16) { (n * 3 + it).toByte() }), 5, "application/x-note", 10, 0, 0, preview = "p".repeat(150)) }),
            area, k, vaultId,
        )

    @Test
    fun anIndexHasThreeRecordsOfTheSameLengthAndOpensPerArea() {
        val file = IndexFileV2.write(null, 1, sealed(1, 3, key(1)))
        assertEquals(16 + 3 * 524_288, file.size)
        val parsed = IndexFileV2.parse(file)
        IndexFileV2.openRecord(parsed.record(1), 1, key(1), vaultId).use { assertEquals(3, it.manifest.items.size) }
        assertFailsWith<VaultTamperedException> { IndexFileV2.openRecord(parsed.record(0), 0, key(1), vaultId) }
        assertFailsWith<VaultTamperedException> { IndexFileV2.openRecord(parsed.record(1), 2, key(1), vaultId) }
    }

    @Test
    fun aCommitCopiesTheOtherRecordsAndTheLengthOnlyGrows() {
        val first = IndexFileV2.write(null, 0, sealed(0, 1, key(1)))
        val big = sealed(2, 3_500, key(2))
        assertTrue(big.size > 524_288, "${big.size}")
        val grown = IndexFileV2.write(IndexFileV2.parse(first), 2, big)
        val p = IndexFileV2.parse(grown)
        assertEquals(V2.indexRecordLength(big.size.toLong()).toInt(), p.recordLength)
        assertContentEquals(IndexFileV2.parse(first).record(0), p.record(0).copyOf(524_288), "area 0 copied byte for byte")
        IndexFileV2.openRecord(p.record(0), 0, key(1), vaultId).close()
        // Area 0 writes again: the record stays at the grown length.
        val again = IndexFileV2.parse(IndexFileV2.write(p, 0, sealed(0, 2, key(1))))
        assertEquals(p.recordLength, again.recordLength)
        assertContentEquals(p.record(2), again.record(2))
        // The duress erase shrinks it to the writer's need, everything else random.
        val shrunk = IndexFileV2.parse(IndexFileV2.write(again, 0, sealed(0, 2, key(1)), shrink = true))
        assertEquals(524_288, shrunk.recordLength)
        assertFailsWith<VaultTamperedException> { IndexFileV2.openRecord(shrunk.record(2), 2, key(2), vaultId) }
    }

    @Test
    fun theIndexParseChecks() {
        val good = IndexFileV2.write(null, 0, sealed(0, 1, key(1)))
        fun reason(b: ByteArray) = assertFailsWith<DamagedV2Exception> { IndexFileV2.parse(b) }.reason
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, reason(good.copyOf(good.size - 1)))
        assertEquals(DamagedV2Exception.Reason.BAD_LAYOUT, reason(good.copyOf().also { it[8] = 2 }))
        assertEquals(DamagedV2Exception.Reason.BAD_LENGTH, reason(good.copyOf().also { VaultCrypto.u32(4096).copyInto(it, 12) }))
    }
}
