package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Writer
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.KeyRegionSealer
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P14.5a: the v2 store, unlock, items and sweep (spec v2 §2–§12). */
class EngineV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun aNewVaultHasThreeAreasAndOnlyTheOwnersOpens() {
        val fs = MemoryFileSystem()
        val area = TestVaultsV2.create(fs).use { v ->
            assertEquals(listOf(0, 1, 2).filter { it != v.area }, v.manifest.freeAreas)
            assertTrue(v.manifest.backupSlot != null)
            v.area
        }
        assertEquals(2144, fs.size("vault/vault.hdr").toInt())
        assertEquals(16 + 3 * 524_288, fs.size("vault/index").toInt())
        assertEquals(776, fs.size("vault/vault.state").toInt())
        assertEquals(32, fs.size("vault/inbox.pub").toInt())
        for (dir in listOf("files", "thumbs", "inbox", "tmp")) assertTrue(fs.isDirectory("vault/$dir"), dir)
        val header = HeaderV2.decode(fs.readBytes("vault/vault.hdr"))
        for (i in 0 until 16) assertTrue(SlotsV2.isIntact(header.slot(i)), "slot $i")
        TestVaultsV2.open(fs).use { assertEquals(area, it.area) }
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).use { assertEquals(area, it.area) } }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, TestVaultsV2.wrongPin) }
        TestVaultsV2.otherPhrase().use { p -> assertFailsWith<WrongCredentialException> { VaultStoreV2(fs).unlockWithPhrase(p) } }
        assertFailsWith<VaultAlreadyExistsException> { TestVaultsV2.create(fs) }
    }

    @Test
    fun theOwnersAreaIsRandomAndUnbiased() {
        var calls = 0
        val store = VaultStoreV2(MemoryFileSystem(), random = { n -> if (calls++ < 3) ByteArray(n) { -1 } else ByteArray(n) { 7 } })
        assertEquals(7 % 3, store.randomArea(), "a 255 byte is drawn again")
        assertEquals(4, calls)
        val seen = (0 until 200).map { VaultStoreV2(MemoryFileSystem()).randomArea() }.toSet()
        assertEquals(setOf(0, 1, 2), seen)
    }

    @Test
    fun itemsArePaddedEveryItemHasAThumbnailAndTheHashIsComputed() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val bytes = content(100_000)
            val photo = v.addItem(photo(), source(bytes), thumbnail = content(3_000, 2))
            val note = v.addItem(TestVaultsV2.note(), source(content(300, 3)), thumbnail = null)
            assertContentEquals(VaultCrypto.sha256(bytes), photo.captureSha256)
            assertContentEquals(bytes, TestVaultsV2.readAll(v, photo))
            assertContentEquals(content(3_000, 2), v.readThumbnail(photo.id))
            assertEquals(0, v.readThumbnail(note.id).size, "a placeholder")
            assertEquals(ContainerV2.containerSize(ItemKind.BLOB, 300), fs.size("vault/files/${note.id.toHex()}.blob"))
            assertEquals(608 + 65_536L, fs.size("vault/thumbs/${note.thumbId.toHex()}.thumb"))
            assertEquals(fs.list("vault/files").size, fs.list("vault/thumbs").size)
        }
        TestVaultsV2.open(fs).use { assertEquals(2, it.manifest.items.size) }
    }

    @Test
    fun aFolderHoldsOnlyFilesAndAnAlbumNeverAFile() {
        // P20.4 (schema 7): Album field 5 marks a folder of the Files tab.
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val pic = v.addItem(photo(), source(content(10)), null)
            val doc = v.addItem(
                NewItemV2(com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE, "application/pdf", 0, 0, originalName = "a.pdf"),
                source(content(20)), null,
            )
            val folder = v.createAlbum("Papers", 1, forFiles = true)
            val album = v.createAlbum("Été", 2)
            assertFailsWith<IllegalArgumentException> { v.addToAlbum(folder.id, listOf(pic.id)) }
            assertFailsWith<IllegalArgumentException> { v.addToAlbum(album.id, listOf(doc.id)) }
            assertFailsWith<IllegalArgumentException> { v.addToAlbum(folder.id, listOf(doc.id, pic.id)) }
            v.addToAlbum(folder.id, listOf(doc.id))
            v.addToAlbum(album.id, listOf(pic.id))
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(7, v.manifest.schemaVersion)
            assertEquals(listOf("Papers" to true, "Été" to false), v.manifest.albums.map { it.name to it.forFiles })
            val folderId = v.manifest.albums.first().id
            val doc = v.manifest.items.single { it.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE }
            assertEquals(listOf(folderId), doc.albumIds)
            v.deleteAlbum(folderId)
            assertTrue(v.manifest.items.any { it.id == doc.id }, "deleting a folder keeps its files")
        }
    }

    @Test
    fun theNewFieldsAreKeptAndAReplaceKeepsAlbumsAndLinks() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = v.addItem(photo(), source(content(10)), null)
            val b = v.addItem(photo(), source(content(20)), null)
            val entry = v.addItem(TestVaultsV2.note(), source(content(30)), null)
            v.setFavourite(a.id, true)
            v.setCaption(a.id, "pier")
            v.setDeletedAt(b.id, 123)
            v.setDeleteAfter(a.id, 456)
            v.setMarks(entry.id, listOf(1, 2))
            v.setLinks(entry.id, listOf(a.id, b.id))
            assertFailsWith<ItemNotFoundException> { v.setLinks(entry.id, listOf(ObjectId.random())) }
            val album = v.createAlbum("Été", 1)
            v.addToAlbum(album.id, listOf(a.id))
            v.setAlbumCover(album.id, a.id)
            val a2 = v.replaceItem(a.id, photo(), source(content(40)), null)
            assertEquals(listOf(album.id), a2.albumIds)
            assertTrue(a2.favourite)
            assertEquals("pier", a2.caption)
            v.deleteForGood(b.id)
        }
        TestVaultsV2.open(fs).use { v ->
            val (note, a2) = v.manifest.items.partition { it.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_NOTE }.let { it.first.single() to it.second.single() }
            assertEquals(listOf(a2.id), note.linkedIds, "a replace relinks; a delete unlinks")
            assertEquals(listOf(1L, 2L), note.marksMs)
            assertEquals(a2.id, v.manifest.albums.single().coverItemId)
            assertEquals(2, fs.list("vault/files").size, "the replaced and deleted containers are gone")
        }
    }

    @Test
    fun theSweepRemovesOwnOrphansAndLeavesEveryoneElsesFiles() {
        val fs = MemoryFileSystem()
        val vaultId: ByteArray
        val area: Int
        TestVaultsV2.create(fs).use { v -> vaultId = v.vaultId; area = v.area }
        TestVaultsV2.open(fs).use { v ->
            // Its own orphan: a container written by it, never named.
            val orphan = ObjectId.random()
            v.change { v.writeContainer(ItemKind.BLOB, orphan, v.paths.tmpBlob(orphan), v.paths.blob(orphan)) { it.write(content(5)) } }
            // Another area's container: sealed under keys this area does not hold.
            val foreign = ObjectId.random()
            val sink = fs.openWrite("vault/files/${foreign.toHex()}.blob")
            ContainerV2Writer(sink, ItemKind.BLOB, ContainerContext.Vault(vaultId, (area + 1) % 3), foreign.toByteArray(),
                KeyRegionSealer.Wrapped(com.cairnlabs.core.crypto.SecretBytes.random(32))).apply { write(content(5)); finish() }
            sink.sync(); sink.close()
            assertEquals(1, v.sweepOrphans())
            assertFalse(fs.exists("vault/files/${orphan.toHex()}.blob"))
            assertTrue(fs.exists("vault/files/${foreign.toHex()}.blob"), "§12 rule 4: another area's file is left")
        }
    }

    @Test
    fun aChangeNeverTouchesAnotherAreasRecords() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val before = TestVaultsV2.othersSnapshot(fs, v.area)
            val bytes = List(3) { content(1_000, it) }
            val items = bytes.map { v.addItem(photo(), source(it), null) }
            v.deleteForGood(items[0].id)
            v.changeUnlockSecret(TestVaultsV2.otherPin, TestVaultsV2.hardware)
            v.enableFingerprint(TestVaultsV2::fakeSeal)
            assertEquals(before, TestVaultsV2.othersSnapshot(fs, v.area))
            val header = HeaderV2.decode(fs.readBytes("vault/vault.hdr"))
            for (other in (0..2).filter { it != v.area }) {
                for (role in SlotRole.entries) assertTrue(SlotsV2.isIntact(header.slot(SlotTable.index(other, role))))
            }
        }
    }

    @Test
    fun changingTheSecretKeepsEverythingElse() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> v.addItem(photo(), source(content(10)), null); v.changeUnlockSecret(TestVaultsV2.otherPin, TestVaultsV2.hardware) }
        assertFailsWith<WrongCredentialException> { TestVaultsV2.open(fs, TestVaultsV2.pin) }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { assertEquals(1, it.manifest.items.size) }
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).close() }
    }

    @Test
    fun theFingerprintOpensOnlyWhileTheAreaHoldsItsHash() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.enableFingerprint(TestVaultsV2::fakeSeal)
            assertTrue(v.fingerprintIsMine())
        }
        VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).use { assertTrue(it.fingerprintIsMine()) }
        // Turned off and an old slot put back: refused (W-5).
        val oldHeader = fs.readBytes("vault/vault.hdr")
        TestVaultsV2.open(fs).use { it.disableFingerprint() }
        val restored = HeaderV2.decode(fs.readBytes("vault/vault.hdr")).withSlot(2, HeaderV2.decode(oldHeader).slot(2))
        fs.writeDurably("vault/vault.hdr", restored.encode())
        assertFailsWith<FingerprintRefusedException> { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)) }
    }

    @Test
    fun lockingWipesAndRefusesFurtherUse() {
        val fs = MemoryFileSystem()
        val v = TestVaultsV2.create(fs)
        val item = v.addItem(photo(), source(content(10)), null)
        val opened = v.openItem(item.id)
        v.lock()
        assertTrue(v.isLocked)
        assertFailsWith<VaultLockedException> { v.addItem(photo(), source(content(1)), null) }
        assertFailsWith<VaultLockedException> { v.readThumbnail(item.id) }
        opened.close()
    }

    @Test
    fun anIndexThatGrowsStaysOpenable() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val long = "x".repeat(200)
            val items = (0 until 2_200).map { com.cairnlabs.core.format.v2.ItemV2(ObjectId.random(), ObjectId.random(), 5, "n", 1, 1, 1, preview = long) }
            v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, items = items)) }
        }
        val length = IndexFileV2.parse(fs.readBytes("vault/index")).recordLength
        assertTrue(length > 524_288, "$length")
        TestVaultsV2.open(fs).use { assertEquals(2_200, it.manifest.items.size) }
    }

    // ---- Lockout (§11) ------------------------------------------------------

    private class Clock(var now: Long, var boot: Long? = 1) : LockoutClock {
        override fun sinceBootMs() = now
        override fun bootCount() = boot
    }

    @Test
    fun wrongGuessesFallWithTimeNotWithARightEntry() {
        val clock = Clock(10_000)
        val hour = 3_600_000L
        val five = LockoutV2.wrongGuess(5, 30_000, clock)
        assertEquals(five.copy(lockoutMs = 0), LockoutV2.afterSuccess(five), "a right entry ends the delay, keeps the count")
        clock.now += hour
        assertEquals(5, LockoutV2.fall(five, clock).failedAttempts, "not yet two hours")
        clock.now += hour
        val fell = LockoutV2.fall(five, clock)
        assertEquals(4, fell.failedAttempts)
        assertEquals(five.lockoutStartedAt + 2 * hour, fell.lockoutStartedAt)
        clock.now += 9 * hour
        assertEquals(0, LockoutV2.fall(fell, clock).failedAttempts)
        // A reboot restarts the clock and gives no fall.
        val rebooted = LockoutV2.fall(five, Clock(5, boot = 2))
        assertEquals(5, rebooted.failedAttempts)
        assertEquals(5, rebooted.lockoutStartedAt)
    }

    @Test
    fun theCounterIsVersion3AndFailsClosed() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).close()
        val store = VaultStoreV2(fs)
        assertEquals(AttemptsState.Known(0), store.readAttempts())
        store.writeAttempts(AttemptsState.Known(7, 1, 2, 3))
        assertEquals(AttemptsState.Known(7, 1, 2, 3), store.readAttempts())
        fs.writeDurably("vault/vault.attempts", ByteArray(32))
        assertEquals(AttemptsState.Damaged, store.readAttempts())
    }
}
