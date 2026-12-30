package com.cairnlabs.core.storage

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.countOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.6: the storage report, duplicates found byte for byte, and deleting extra copies. */
class StorageModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val queued = ArrayDeque<() -> Unit>()
    private var inline = true

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(bytes: ByteArray, addedAt: Long, video: Boolean = false, mime: String = if (video) "video/mp4" else "image/jpeg", thumb: Boolean = true): ItemV2 =
        vault.addItem(
            NewItemV2(if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO, mime, createdAt = addedAt, addedAt = addedAt),
            AppVaults.source(bytes),
            if (thumb) AppVaults.content(300, seed = addedAt.toInt()) else null,
        )

    // A small buffer, so a comparison takes several reads.
    private fun model() = StorageModel(vault, fs, { if (inline) it() else queued += it }, { it() }, now = { 5_000L }, bufferSize = 1000)

    @Test
    fun theReportCountsEachKindAndTheFilesOnDisk() {
        add(AppVaults.content(5_000, seed = 1), 1)
        add(AppVaults.content(7_000, seed = 2), 2)
        add(AppVaults.content(90_000, seed = 3), 3, video = true)
        add(AppVaults.content(400, seed = 4), 4, mime = "application/octet-stream", thumb = false) // a photo by type, as a repair adopts one
        val m = model()
        m.load()
        val r = assertNotNull(m.report)
        assertEquals(3, r.photos, "counted by media type, not MIME type")
        assertEquals(0, r.others)
        assertEquals(12_400L, r.photoBytes)
        assertEquals(1, r.videos)
        assertEquals(90_000L, r.videoBytes)
        val thumbs = fs.list("vault/thumbs").sumOf { fs.size("vault/thumbs/$it") }
        assertEquals(thumbs, r.thumbnailBytes)
        assertTrue(r.onDisk > 12_400L + 90_000L, "encrypted, the vault takes more than its content")
        assertEquals(fs.usableSpace(), r.free)
    }

    @Test
    fun recentlyDeletedIsCountedApartButStillTakesRoomOnTheDisk() {
        val a = add(AppVaults.content(5_000, seed = 1), 1)
        val b = add(AppVaults.content(7_000, seed = 2), 2)
        val m = model()
        m.load()
        val before = assertNotNull(m.report)
        assertEquals(0, before.recentlyDeleted)
        vault.moveToRecentlyDeleted(listOf(b.id), 9_000L)
        m.load()
        val after = assertNotNull(m.report)
        assertEquals(1, after.photos, "the live count leaves it out")
        assertEquals(1, after.recentlyDeleted)
        assertEquals(com.cairnlabs.core.gallery.RecentlyDeleted.sizeOf(listOf(vault.recentlyDeleted.single())), after.recentlyDeletedBytes)
        assertEquals(before.onDisk, after.onDisk, "the files are still on the phone")
        assertEquals(before.thumbnailBytes, after.thumbnailBytes)
        assertTrue(a.plaintextSize > 0)
    }

    @Test
    fun emptyingRecentlyDeletedErasesItAndReadsTheReportAgain() {
        val a = add(AppVaults.content(5_000, seed = 1), 1)
        val b = add(AppVaults.content(7_000, seed = 2), 2)
        vault.moveToRecentlyDeleted(listOf(b.id), 9_000L)
        val m = model()
        m.load()
        val onDiskBefore = assertNotNull(m.report).onDisk
        var done = false
        m.emptyRecentlyDeleted { done = true }
        assertTrue(done)
        assertEquals(listOf(a.id), vault.manifest.items.map { it.id })
        val r = assertNotNull(m.report)
        assertEquals(0, r.recentlyDeleted)
        assertTrue(r.onDisk < onDiskBefore, "the room is freed")
        assertNull(m.message)
    }

    /** Spec v2 §17 (P14.7): only this vault's own files count, never a decoy's in the same folder. */
    @Test
    fun aDecoysFilesAreNotCounted() {
        add(AppVaults.content(5_000, seed = 1), 1)
        val decoyPin = "1379".encodeToByteArray()
        com.cairnlabs.core.engine.v2.TestVaultsV2.otherPhrase().use { p -> vault.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        val alone = model().also { it.load() }.report!!
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { decoy ->
            decoy.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(800_000, seed = 9)), null)
        }
        val after = model().also { it.load() }.report!!
        assertEquals(1, after.photos)
        assertEquals(alone.thumbnailBytes, after.thumbnailBytes)
        assertTrue(after.onDisk - alone.onDisk < 100_000, "the decoy's 800 KB item is not counted (only the shared index may grow)")
    }

    /** P18.1: recordings have their own row, not "other items". */
    @Test
    fun recordingsAreCountedOnTheirOwn() {
        add(AppVaults.content(5_000, seed = 1), 1)
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", createdAt = 2, addedAt = 2, durationMs = 3_000),
            AppVaults.source(AppVaults.content(40_000, seed = 2)),
            null,
        )
        val m = model()
        m.load()
        val r = assertNotNull(m.report)
        assertEquals(1, r.photos)
        assertEquals(1, r.recordings)
        assertEquals(40_000L, r.recordingBytes)
        assertEquals(0, r.others)
    }

    /** P18.3: notes have their own row too. */
    @Test
    fun notesAreCountedOnTheirOwn() {
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", createdAt = 1, addedAt = 1, title = "t", noteKind = 1),
            AppVaults.source(AppVaults.content(300, seed = 3)),
            null,
        )
        val m = model()
        m.load()
        val r = assertNotNull(m.report)
        assertEquals(1, r.notes)
        assertEquals(300L, r.noteBytes)
        assertEquals(0, r.others)
    }

    private fun addFile(bytes: ByteArray, name: String, addedAt: Long, mime: String = "application/pdf"): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = addedAt, addedAt = addedAt, originalName = name, source = ItemV2.SOURCE_IMPORT),
            AppVaults.source(bytes),
            null,
        )

    /** P16.5: files have their own row, not Photos and not "other items". */
    @Test
    fun filesHaveTheirOwnRow() {
        add(AppVaults.content(5_000, seed = 1), 1)
        addFile(AppVaults.content(30_000, seed = 2), "a.pdf", 2)
        addFile(AppVaults.content(12_000, seed = 3), "b.txt", 3, mime = "text/plain")
        val m = model()
        m.load()
        val r = assertNotNull(m.report)
        assertEquals(1, r.photos)
        assertEquals(5_000L, r.photoBytes)
        assertEquals(2, r.files)
        assertEquals(42_000L, r.fileBytes)
        assertEquals(0, r.others)
    }

    /** P16.5: the same bytes under two names are one duplicate group. */
    @Test
    fun twoIdenticalFilesAreDuplicates() {
        val bytes = AppVaults.content(4_000, seed = 11)
        val first = addFile(bytes.copyOf(), "Lease.pdf", 1)
        val second = addFile(bytes.copyOf(), "Lease (1).pdf", 2)
        addFile(AppVaults.content(4_000, seed = 12), "Other.pdf", 3)
        val m = model()
        m.findDuplicates()
        val groups = assertNotNull(m.duplicates)
        assertEquals(listOf(listOf(first.id, second.id)), groups.map { g -> g.items.map { it.id } })
        assertEquals(1, m.extraCount)
    }

    @Test
    fun onlyTheSameSizeAndTypeAreCandidates() {
        val a = add(AppVaults.content(3_000, seed = 1), 1)
        val b = add(AppVaults.content(3_000, seed = 2), 2)
        add(AppVaults.content(3_000, seed = 3), 3, mime = "image/png")
        add(AppVaults.content(3_001, seed = 1), 4)
        assertEquals(listOf(setOf(a.id, b.id)), DuplicateCandidates.of(vault.manifest.items).map { g -> g.map { it.id }.toSet() })
    }

    @Test
    fun onlyTrueCopiesAreGroupedAndTheOldestIsKeptByDefault() {
        val bytes = AppVaults.content(4_500, seed = 7)
        val later = add(bytes.copyOf(), 20)
        val first = add(bytes.copyOf(), 10)
        val differs = bytes.copyOf().also { it[4_499] = (it[4_499] + 1).toByte() } // same size, last byte differs
        add(differs, 30)
        add(AppVaults.content(100, seed = 9), 40)
        val m = model()
        m.findDuplicates()
        val groups = assertNotNull(m.duplicates)
        assertEquals(1, groups.size)
        assertEquals(listOf(first.id, later.id), groups.single().items.map { it.id }, "oldest added first")
        assertEquals(first.id, m.kept(groups.single()))
        assertEquals(1, m.extraCount)
        assertEquals(4_500L, groups.single().extraBytes)
        assertFalse(m.checking)
        assertEquals(1f, m.progress)
    }

    @Test
    fun threeCopiesAndTwoGroupsAmongOneSize() {
        val x = AppVaults.content(2_000, seed = 1)
        val y = AppVaults.content(2_000, seed = 2)
        add(x.copyOf(), 1); add(y.copyOf(), 2); add(x.copyOf(), 3); add(y.copyOf(), 4); add(x.copyOf(), 5)
        val m = model()
        m.findDuplicates()
        assertEquals(listOf(3, 2), m.duplicates!!.map { it.items.size }, "largest saving first")
        assertEquals(3, m.extraCount)
    }

    @Test
    fun deletingKeepsTheChosenCopyAndItTakesTheOthersAlbums() {
        val bytes = AppVaults.content(3_000, seed = 5)
        val a = add(bytes.copyOf(), 1)
        val b = add(bytes.copyOf(), 2)
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(a.id))
        val m = model()
        m.findDuplicates()
        val group = m.duplicates!!.single()
        m.choose(group, b.id)
        assertEquals(b.id, m.kept(group))
        m.choose(group, com.cairnlabs.core.format.ObjectId.random()) // not in the group: ignored
        assertEquals(b.id, m.kept(group))
        var done = false
        m.deleteExtraCopies { done = true }
        assertTrue(done)
        val left = vault.items.single()
        assertEquals(1, vault.recentlyDeleted.size, "the extra copy waits in Recently deleted")
        assertEquals(a.id, vault.recentlyDeleted.single().id)
        assertEquals(b.id, left.id)
        assertEquals(listOf(album.id), left.albumIds, "the album keeps its picture")
        assertEquals(emptyList(), m.duplicates)
        assertNull(m.message)
        assertEquals(1, m.report!!.photos, "the report is read again")
    }

    /** P21.8a: Undo brings the copies back, takes the kept one out of the album it joined, and shows the check again. */
    @Test
    fun undoBringsTheCopiesBackAsTheyWere() {
        val bytes = AppVaults.content(3_000, seed = 5)
        val a = add(bytes.copyOf(), 1)
        val b = add(bytes.copyOf(), 2)
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(a.id))
        val m = model()
        m.findDuplicates()
        val group = m.duplicates!!.single()
        m.choose(group, b.id)
        m.deleteExtraCopies()
        assertEquals(listOf(a.id), m.moved, "what the Undo bar offers back")

        var done = false
        m.undoDelete { done = true }

        assertTrue(done)
        assertEquals(emptyList(), vault.recentlyDeleted)
        assertEquals(listOf(album.id), vault.items.single { it.id == a.id }.albumIds)
        assertEquals(emptyList(), vault.items.single { it.id == b.id }.albumIds, "it joined only for the move")
        assertEquals(listOf(a.id, b.id), m.duplicates!!.single().items.map { it.id })
        assertEquals(b.id, m.kept(m.duplicates!!.single()), "the choice stands")
        assertEquals(emptyList(), m.moved)
        assertNull(m.message)
        assertFalse(m.deleting)
        assertEquals(2, m.report!!.photos, "the report is read again")
    }

    @Test
    fun undoLeavesAnAlbumTheKeptCopyWasAlreadyIn() {
        val bytes = AppVaults.content(3_000, seed = 5)
        val a = add(bytes.copyOf(), 1)
        val b = add(bytes.copyOf(), 2)
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(a.id, b.id))
        val m = model()
        m.findDuplicates()
        m.deleteExtraCopies()
        m.undoDelete()
        assertEquals(listOf(album.id), vault.items.single { it.id == a.id }.albumIds)
        assertEquals(listOf(album.id), vault.items.single { it.id == b.id }.albumIds)
    }

    @Test
    fun onceTheBarIsGoneThereIsNothingToUndo() {
        val bytes = AppVaults.content(3_000, seed = 5)
        add(bytes.copyOf(), 1)
        add(bytes.copyOf(), 2)
        val m = model()
        m.findDuplicates()
        m.deleteExtraCopies()
        m.clearUndo()
        assertEquals(emptyList(), m.moved)
        var done = false
        m.undoDelete { done = true }
        assertFalse(done)
        assertEquals(1, vault.recentlyDeleted.size)
    }

    @Test
    fun aNewCheckAndEmptyingEndTheUndo() {
        val bytes = AppVaults.content(3_000, seed = 5)
        add(bytes.copyOf(), 1)
        add(bytes.copyOf(), 2)
        val m = model()
        m.findDuplicates()
        m.deleteExtraCopies()
        m.findDuplicates()
        assertEquals(emptyList(), m.moved)

        add(bytes.copyOf(), 3)
        m.findDuplicates()
        m.deleteExtraCopies()
        assertEquals(1, m.moved.size)
        m.emptyRecentlyDeleted()
        assertEquals(emptyList(), m.moved, "they are gone for good")
        assertEquals(emptyList(), vault.recentlyDeleted)
        assertNull(m.message)
    }

    @Test
    fun aLockBeforeUndoChangesNothing() {
        val bytes = AppVaults.content(3_000, seed = 5)
        add(bytes.copyOf(), 1)
        add(bytes.copyOf(), 2)
        val m = model()
        m.findDuplicates()
        m.deleteExtraCopies()
        vault.close()
        m.undoDelete()
        assertFalse(m.deleting)
        assertNull(m.message)
    }

    @Test
    fun stoppingSaysSoAndDeletesNothing() {
        val bytes = AppVaults.content(30_000, seed = 5)
        add(bytes.copyOf(), 1)
        add(bytes.copyOf(), 2)
        inline = false
        val m = model()
        m.findDuplicates()
        assertTrue(m.checking)
        m.cancel()
        queued.removeFirst()()
        assertFalse(m.checking)
        assertEquals("Stopped. Nothing was deleted.", m.message)
        assertNull(m.duplicates)
        assertEquals(2, vault.manifest.items.size)
    }

    @Test
    fun aLockMidCheckEndsItWithoutAWord() {
        val bytes = AppVaults.content(3_000, seed = 5)
        add(bytes.copyOf(), 1)
        add(bytes.copyOf(), 2)
        inline = false
        val m = model()
        m.findDuplicates()
        vault.close()
        queued.removeFirst()()
        assertFalse(m.checking)
        assertNull(m.message)
        assertNull(m.duplicates)
    }

    @Test
    fun counts() {
        assertEquals("1 photo", countOf(1, "photo"))
        assertEquals("3 extra copies", countOf(3, "extra copy", "extra copies"))
    }
}
