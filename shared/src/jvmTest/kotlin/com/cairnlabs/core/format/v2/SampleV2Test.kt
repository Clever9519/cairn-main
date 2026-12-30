package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import java.io.File
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The format v2 test vectors (docs/VAULT_FORMAT.md §12, v2 §22), in
 * `testvectors/v2/`. Each test opens a vector the way an implementation must,
 * from the README's secrets alone.
 *
 * To regenerate on purpose (a §15 format event):
 * `VAULT_REGENERATE_VECTORS=1 ./gradlew :shared:jvmTest --tests '*SampleV2Test'`.
 */
class SampleV2Test {

    private val root = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "v2")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun bytes(path: String) = File(root, path).readBytes()
    private fun expected(name: String) = bytes("expected/$name")
    private fun ContainerV2Reader.all(): ByteArray = use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ---- The files are what the generator makes ---------------------------

    @Test
    fun generatorReproducesEveryCommittedFile() {
        val g = SampleV2.generate()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") {
            root.deleteRecursively()
            for ((name, b) in g.files) File(root, name).apply { parentFile.mkdirs() }.writeBytes(b)
            println("Regenerated ${g.files.size} v2 test-vector files in $root")
            println(g.facts.entries.joinToString("\n") { "${it.key} = ${it.value}" })
            for (name in g.files.keys.sorted()) println("${sha256(File(root, name))}  $name")
            return
        }
        assertEquals(FACTS, g.facts.filterKeys { it in FACTS })
        val committed = root.walkTopDown().filter { it.isFile && it.name != "README.md" }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(g.files.keys, committed, "the set of files")
        for ((name, b) in g.files) {
            val f = File(root, name)
            if (!f.exists()) fail("$name is missing; run with VAULT_REGENERATE_VECTORS=1")
            if (name in g.nonReproducible) {
                assertEquals(b.size, f.readBytes().size, "$name: a sealed box changes its bytes, never its size")
            } else {
                assertContentEquals(b, f.readBytes(), "$name differs from what the generator produces")
            }
        }
    }

    // ---- The vault directory -------------------------------------------------

    private val header by lazy { HeaderV2.decode(bytes("vault/vault.hdr")) }
    private val owner get() = FACTS.getValue("owner_area").toInt()
    private val decoy get() = FACTS.getValue("decoy_area").toInt()
    private val spare get() = FACTS.getValue("spare_area").toInt()

    private fun unlock(pin: String): SlotsV2.TrialResult {
        val key = SampleV2.unlockKey(pin, header)
        try {
            return SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.unlockSalt,
                header.unlockParameters.opsLimit, header.unlockParameters.memLimit, SlotsV2.Path.UNLOCK)
        } finally {
            key.close()
        }
    }

    private fun recover(phrase: String): SlotsV2.TrialResult {
        val key = RecoveryPhrase.parse(phrase).use { it.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters) }
        try {
            return SlotsV2.tryAll(key, header.slotTable, header.vaultId, header.recoverySalt,
                header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, SlotsV2.Path.RECOVERY)
        } finally {
            key.close()
        }
    }

    /** Opens [area] with [vmk] as §6.4 step 5 does: its anchor, then its index record, checked against each other. */
    private fun openArea(area: Int, vmk: SecretBytes): ManifestV2 {
        val stateKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.STATE)
        val indexKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
        try {
            val anchor = AnchorV2.openRecord(bytes("vault/vault.state"), area, stateKey, header.vaultId)
            val opened = IndexFileV2.openRecord(IndexFileV2.parse(bytes("vault/index")).record(area), area, indexKey, header.vaultId)
            assertTrue(anchor.committed.matches(AnchorV2.indexHash(opened.sealed), AnchorV2.headerHash(header, area)), "anchor of area $area")
            assertEquals(anchor.committed.generation, opened.manifest.generation)
            assertNull(anchor.pending)
            return opened.manifest
        } finally {
            stateKey.close()
            indexKey.close()
        }
    }

    private fun readNamed(area: Int, vmk: SecretBytes, kind: ItemKind, id: String, dir: String = if (kind == ItemKind.BLOB) "files" else "thumbs"): ByteArray {
        val ext = if (kind == ItemKind.BLOB) "blob" else "thumb"
        val key = VaultCrypto.deriveSubKey(vmk, kind.wrappingSubKey)
        try {
            return ContainerV2Reader.open(
                MemorySource(bytes("vault/$dir/$id.$ext")), kind, ContainerContext.Vault(header.vaultId, area), unhex(id), KeyRegionOpener.Wrapped(key),
            ).all()
        } finally {
            key.close()
        }
    }

    @Test
    fun theOwnersPinOpensTheOwnersAreaAndEverythingInIt() {
        unlock(SampleV2.OWNER_PIN).use { r ->
            assertEquals(1, r.opened.size)
            assertTrue(r.damaged.isEmpty())
            val slot = r.opened.single()
            assertEquals(SlotTable.index(owner, SlotRole.UNLOCK), slot.index)
            assertEquals(owner, slot.payload.area)
            openArea(owner, slot.payload.vmk).use { m ->
                assertEquals(String(bytes("owner-manifest.json"), Charsets.UTF_8), SampleV2.json(m))
                assertEquals(7, m.schemaVersion)
                // P19.1: the owner's index keeps its own 12 words, marked saved.
                RecoveryPhrase.fromIndex(m.recoveryEntropy!!).use { assertEquals(FACTS.getValue("owner_phrase"), it.words().joinToString(" ")) }
                assertFalse(m.wordsNotSaved)
                assertEquals(emptyList(), m.freeAreas, "the owner handed its last free area to the decoy (§5)")
                val names = listOf("photo-a", "photo-b", "video", "note", "recording", "lease", "folded")
                for ((item, name) in m.items.take(7).zip(names)) {
                    val content = readNamed(owner, slot.payload.vmk, ItemKind.BLOB, item.id.toHex())
                    assertContentEquals(expected(if (name == "lease") "lease.pdf" else "$name.bin"), content, name)
                    assertEquals(item.plaintextSize, content.size.toLong())
                    val thumb = readNamed(owner, slot.payload.vmk, ItemKind.THUMBNAIL, item.thumbId.toHex())
                    if (name in listOf("note", "recording", "lease")) assertEquals(0, thumb.size, "$name has a placeholder")
                    else assertContentEquals(expected("$name.thumb.bin"), thumb)
                }
                assertEquals(listOf(SampleV2.ALBUM_NAME to false, SampleV2.FOLDER_NAME to true), m.albums.map { it.name to it.forFiles })
                // P20.4: the folder holds the lease, a file.
                assertEquals(listOf(SampleV2.FOLDER_ID), m.items[5].albumIds)
                assertEquals(decoy, m.children.single().area)
                assertTrue(m.children.single().duressSet)
            }
        }
    }

    /** §16.4: the capture cut short is finished from `pending_fold`; the waiting ones fold by the right key. */
    @Test
    fun theOwnerFinishesTheFoldAndFoldsBothWaitingCaptures() {
        unlock(SampleV2.OWNER_PIN).use { r ->
            val vmk = r.opened.single().payload.vmk
            openArea(owner, vmk).use { m ->
                val pending = m.items.last()
                val fold = assertNotNull(pending.pendingFold).copyToUnmanagedByteArray()
                val ctx = ContainerContext.Vault(header.vaultId, owner)
                for ((kind, at) in listOf(ItemKind.BLOB to 0, ItemKind.THUMBNAIL to 40)) {
                    val id = if (kind == ItemKind.BLOB) pending.id else pending.thumbId
                    val ext = if (kind == ItemKind.BLOB) "blob" else "thumb"
                    val sink = MemorySink().also { val b = bytes("vault/inbox/${id.toHex()}.$ext"); it.write(b, 0, b.size) }
                    val wrap = VaultCrypto.deriveSubKey(vmk, kind.wrappingSubKey)
                    ContainerV2.rewrapKeyRegion(sink, kind, ctx, id.toByteArray(), SecretBytes.of(fold.copyOfRange(at, at + 32)),
                        VaultCrypto.readU64(fold, at + 32), wrap)
                    val got = ContainerV2Reader.open(MemorySource(sink.toByteArray()), kind, ctx, id.toByteArray(), KeyRegionOpener.Wrapped(wrap)).all()
                    assertContentEquals(expected(if (kind == ItemKind.BLOB) "pending.bin" else "pending.thumb.bin"), got)
                    wrap.close()
                }
                // The capture sealed to the owner's own key, and the one sealed to the decoy's (the parent's job).
                val decoyVmk = m.children.single().vmk
                val ownPair = SampleV2.inboxPair(vmk)
                val decoyPair = SampleV2.inboxPair(decoyVmk)
                assertContentEquals(ownPair.publicKey, bytes("vault/inbox.pub"), "the owner was unlocked last")
                val inbox = File(root, "vault/inbox").listFiles()!!.filter { it.name.endsWith(".blob") }
                val opened = mutableMapOf<String, ByteArray>()
                for (f in inbox) {
                    val id = unhex(f.name.removeSuffix(".blob"))
                    if (pending.id.toHex() == f.name.removeSuffix(".blob")) continue
                    for ((label, pair) in listOf("own" to ownPair, "decoy" to decoyPair)) {
                        val reader = try {
                            ContainerV2Reader.open(MemorySource(f.readBytes()), ItemKind.BLOB, ContainerContext.Vault(header.vaultId, owner), id, KeyRegionOpener.Inbox(pair))
                        } catch (e: VaultTamperedException) {
                            continue
                        }
                        val meta = assertNotNull(reader.meta)
                        assertEquals(2, reader.keyRegionKind)
                        val thumb = ContainerV2Reader.open(
                            MemorySource(bytes("vault/inbox/${meta.thumbId.toHex()}.thumb")), ItemKind.THUMBNAIL,
                            ContainerContext.Vault(header.vaultId, owner), meta.thumbId.toByteArray(), KeyRegionOpener.Inbox(pair),
                        ).all()
                        opened[label] = reader.all()
                        assertContentEquals(expected("inbox-$label.thumb.bin"), thumb)
                        assertContentEquals(VaultCrypto.sha256(opened.getValue(label)), meta.captureSha256)
                        if (label == "decoy") assertEquals("Notes from the call.txt", meta.originalName)
                    }
                }
                assertContentEquals(expected("inbox-own.bin"), opened["own"])
                assertContentEquals(expected("inbox-decoy.bin"), opened["decoy"])
                ownPair.close()
                decoyPair.close()
            }
        }
    }

    @Test
    fun theDecoyPinOpensTheDecoyAloneAndTheDuressPinOpensItWithTheFlag() {
        unlock(SampleV2.DECOY_PIN).use { r ->
            val slot = r.opened.single()
            assertEquals(SlotTable.index(decoy, SlotRole.UNLOCK), slot.index)
            assertTrue(!slot.payload.duress)
            openArea(decoy, slot.payload.vmk).use { m ->
                assertEquals(String(bytes("decoy-manifest.json"), Charsets.UTF_8), SampleV2.json(m))
                assertEquals(listOf(spare), m.freeAreas, "the decoy can set up a decoy of its own (V-3)")
                assertTrue(m.children.isEmpty())
                val item = m.items.single()
                assertContentEquals(expected("decoy-photo.bin"), readNamed(decoy, slot.payload.vmk, ItemKind.BLOB, item.id.toHex()))
                // Nothing of the owner's opens under the decoy's keys (§14 rule 4: it is left alone).
                val ownerBlob = File(root, "vault/files").listFiles()!!.first { it.name != "${item.id.toHex()}.blob" }
                val fileKey = VaultCrypto.deriveSubKey(slot.payload.vmk, VaultCrypto.SubKey.FILE)
                assertFailsWith<VaultTamperedException> {
                    ContainerV2Reader.open(MemorySource(ownerBlob.readBytes()), ItemKind.BLOB, ContainerContext.Vault(header.vaultId, decoy), null, KeyRegionOpener.Wrapped(fileKey))
                }
                fileKey.close()
            }
        }
        unlock(SampleV2.DURESS_PIN).use { r ->
            val slot = r.opened.single()
            assertEquals(SlotTable.index(decoy, SlotRole.DURESS), slot.index)
            assertEquals(decoy, slot.payload.area)
            assertTrue(slot.payload.duress)
        }
    }

    @Test
    fun eachPhraseOpensItsAreasRecoveryPlaceAndAWrongPinOpensNothing() {
        recover(FACTS.getValue("owner_phrase")).use { assertEquals(SlotTable.index(owner, SlotRole.RECOVERY), it.opened.single().index) }
        recover(FACTS.getValue("decoy_phrase")).use { assertEquals(SlotTable.index(decoy, SlotRole.RECOVERY), it.opened.single().index) }
        unlock("0000").use { assertTrue(it.opened.isEmpty() && it.damaged.isEmpty()) }
        for (i in 0 until 16) assertTrue(SlotsV2.isIntact(header.slot(i)), "slot $i has a valid CRC, used or not")
    }

    @Test
    fun theFilesShowNothingOfTheAreas() {
        val files = File(root, "vault/files").list()!!.size
        val thumbs = File(root, "vault/thumbs").listFiles()!!
        assertEquals(files, thumbs.size, "every item has a thumbnail file (§9)")
        for (t in thumbs + File(root, "vault/inbox").listFiles()!!.filter { it.name.endsWith(".thumb") }) {
            assertEquals(608 + 65_536L, t.length(), "${t.name}: every thumbnail is one size")
        }
        val index = IndexFileV2.parse(bytes("vault/index"))
        assertEquals(524_288, index.recordLength)
        assertEquals(2144, bytes("vault/vault.hdr").size)
        assertEquals(776, bytes("vault/vault.state").size)
        assertEquals(0L, AttemptsV2.failedAttempts(bytes("vault/vault.attempts")))
        assertEquals(32, bytes("vault/inbox.pub").size)
    }

    // ---- Backups --------------------------------------------------------------

    @Test
    fun theOwnersBackupOpensWithItsPhraseAndHoldsNoDecoy() {
        val source = MemorySource(bytes("backup/sample.vault"))
        assertTrue(BackupV2.verify(source))
        RecoveryPhrase.parse(FACTS.getValue("owner_phrase")).use { p ->
            OpenedBackupV2.open(source, p).use { b ->
                assertEquals(owner, b.area)
                assertEquals(FACTS.getValue("vault_id"), SampleV2.hex(b.vaultId))
                assertEquals(SampleV2.BACKUP_CREATED_AT, b.createdAt)
                assertEquals(String(bytes("backup/manifest.json"), Charsets.UTF_8), SampleV2.json(b.manifest))
                assertTrue(b.manifest.children.isEmpty(), "a backup carries no children (§17)")
                assertTrue(b.manifest.items.none { it.pendingFold != null })
                val names = listOf("photo-a", "photo-b", "video", "note", "recording", "lease", "folded")
                for ((i, name) in names.withIndex()) {
                    assertContentEquals(expected(if (name == "lease") "lease.pdf" else "$name.bin"), b.openItem(i).all(), name)
                }
                assertContentEquals(expected("video.thumb.bin"), b.openThumbnail(2).all())
            }
        }
        RecoveryPhrase.parse(FACTS.getValue("decoy_phrase")).use { p ->
            assertFailsWith<com.cairnlabs.core.format.WrongRecoveryPhraseException> { OpenedBackupV2.open(source, p) }
        }
    }

    @Test
    fun theDecoysBackupOpensWithTheDecoysPhrase() {
        RecoveryPhrase.parse(FACTS.getValue("decoy_phrase")).use { p ->
            OpenedBackupV2.open(MemorySource(bytes("decoy-backup/sample.vault")), p).use { b ->
                assertEquals(decoy, b.area)
                assertContentEquals(expected("decoy-photo.bin"), b.openItem(0).all())
                assertContentEquals(expected("decoy-photo.thumb.bin"), b.openThumbnail(0).all())
            }
        }
    }

    // ---- Backup set (§24) -----------------------------------------------------

    @Test
    fun theOwnersBackupSetOpensWithItsPhrase() {
        val setId = FACTS.getValue("set_id")
        val folder = "backupset/$setId"
        val headFile = File(root, "$folder/head")
        if (!headFile.exists()) fail("$folder/head is missing; run with VAULT_REGENERATE_VECTORS=1")
        val head = MemorySource(headFile.readBytes())
        assertTrue(BackupSetV1.verify(head))
        assertTrue(BackupSetV1.chooseHead(head, null) === head, "with only head, head is the head (§24.6)")
        RecoveryPhrase.parse(FACTS.getValue("owner_phrase")).use { p ->
            OpenedBackupSet.open(head, p, expectedSetId = unhex(setId)).use { s ->
                assertEquals(owner, s.area)
                assertEquals(FACTS.getValue("vault_id"), SampleV2.hex(s.vaultId))
                assertEquals(setId, SampleV2.hex(s.setId))
                assertEquals(setId, BackupSetV1.folderName(s.setId))
                assertEquals(1L, s.generation)
                assertEquals(1_763_300_000_000L, s.createdAt)
                assertEquals(String(bytes("backupset/manifest.json"), Charsets.UTF_8), SampleV2.json(s.manifest))
                assertTrue(s.manifest.children.isEmpty(), "a backup set carries no children (§24.3)")
                val pieces = s.pieceNames()
                assertEquals(14, pieces.size)
                assertEquals((pieces + BackupSetV1.HEAD).toSet(), File(root, folder).list()!!.toSet(), "the set folder holds the head and its pieces")
                val names = listOf("photo-a", "photo-b", "video", "note", "recording", "lease", "folded")
                for ((i, name) in names.withIndex()) {
                    val item = s.manifest.items[i]
                    val blob = bytes("$folder/${item.id.toHex()}.blob")
                    val thumb = bytes("$folder/${item.thumbId.toHex()}.thumb")
                    assertContentEquals(bytes("vault/files/${item.id.toHex()}.blob"), blob, "$name: the piece is the container on disk")
                    assertContentEquals(bytes("vault/thumbs/${item.thumbId.toHex()}.thumb"), thumb, "$name: the thumbnail piece is the container on disk")
                    assertContentEquals(expected(if (name == "lease") "lease.pdf" else "$name.bin"), s.openItem(i, MemorySource(blob)).all(), name)
                    val thumbPlain = s.openThumbnail(i, MemorySource(thumb)).all()
                    if (name in listOf("note", "recording", "lease")) assertEquals(0, thumbPlain.size, "$name has a placeholder")
                    else assertContentEquals(expected("$name.thumb.bin"), thumbPlain, "$name thumbnail")
                }
            }
        }
    }

    // ---- Share file, large index, Padmé ------------------------------------

    @Test
    fun theShareFileOpensWithItsPhraseAndMatchesNothingInTheVault() {
        val bytes = bytes("share/sample.vshare")
        assertTrue(ShareFileV1.verify(MemorySource(bytes)))
        RecoveryPhrase.parse(FACTS.getValue("share_phrase")).use { p ->
            OpenedShareFile.open(MemorySource(bytes), p).use { s ->
                assertEquals("For the landlord", s.index.albumName)
                assertContentEquals(expected("photo-a.bin"), s.openItem(0).all())
                assertContentEquals(expected("photo-a.thumb.bin"), s.openThumbnail(0).all())
                assertContentEquals(expected("lease.pdf"), s.openItem(1).all())
                assertEquals("Lease – 2026.pdf", s.index.items[1].originalName)
            }
        }
        val vaultId = unhex(FACTS.getValue("vault_id"))
        assertTrue(bytes.toList().windowed(16).none { it == vaultId.toList() }, "no vault id in a share file (R13)")
    }

    @Test
    fun theLargeIndexGrewPastTheMinimum() {
        val p = IndexFileV2.parse(bytes("large-index/index"))
        val needed = FACTS.getValue("big_needed").toLong()
        assertTrue(needed > V2.MIN_INDEX_RECORD_BYTES)
        assertEquals(V2.indexRecordLength(needed), p.recordLength.toLong())
        val vmk = SecretBytes.of(unhex(FACTS.getValue("big_vmk")))
        val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
        IndexFileV2.openRecord(p.record(1), 1, key, unhex(FACTS.getValue("big_vault_id"))).use {
            assertEquals(SampleV2.BIG_ITEMS, it.manifest.items.size)
            assertEquals(needed, it.sealed.size.toLong())
        }
        listOf(key, vmk).forEach { it.close() }
    }

    @Test
    fun padmeTable() {
        for (line in String(bytes("padme.txt"), Charsets.UTF_8).lines().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val (t, padded, padme) = line.split(" ").map { it.toLong() }
            assertEquals(padded, V2.paddedItemLength(t), "item $t")
            assertEquals(padme, V2.padme(t), "padme $t")
        }
    }

    @Test
    fun theV1VectorsAreUntouched() {
        val r = root.parentFile
        assertEquals("52873345fdb05e6e958fd49798d2ec5812cc5919a10df1b96fbf207b7ed9fe42", sha256(File(r, "sample.vault")))
        assertEquals("11c0269a6717dd5c9a8946ef9efd55c6758154e42cf502de0a44562f558ae5f5", sha256(File(r, "schema4/sample.vault")))
    }

    private fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** Also in testvectors/v2/README.md: what an implementation needs to open the vectors. */
        val FACTS: Map<String, String> = mapOf(
            "vault_id" to "34cad4c9d8882b158c2dff94febe6068",
            "owner_area" to "0",
            "decoy_area" to "1",
            "spare_area" to "2",
            "owner_phrase" to "average artist walnut raw ladder crime quote exact beyond shrimp pen tide",
            "decoy_phrase" to "surface catalog reopen sea size snow position essence split recycle lobster just",
            "owner_inbox_pk" to "46526624c3b59c3e4006ad9f53929061804b24ccc457cd7fe9fa971777a64604",
            "decoy_inbox_pk" to "946b3c882caae56255eee0ecb2d9e11d993e883d5f495d0da573381b39b41531",
            "share_phrase" to "enter vacuum coral sort tired rare machine upset proof one style wolf",
            "share_id" to "3ec309f41abc56b93e867d6b1c3c46a1",
            "big_vault_id" to "f5afd0843ffcec8c23f8e00c9939f995",
            "big_vmk" to "1e4ab7d55b9dcf45cd3a77d7ab27b7b85c5c8ebb89bea25e83a8a866e4aa9621",
            "big_needed" to "667180",
            "set_id" to "c87990606459d6f9d3e9435bb2525b55",
        )
    }
}
