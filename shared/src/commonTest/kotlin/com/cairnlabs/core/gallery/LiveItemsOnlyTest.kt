package com.cairnlabs.core.gallery

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.storage.StorageModel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P16.2c: an item in Recently deleted shows nowhere in the app: not in the
 * grid, its months, the scope count, an album and its cover, Audio, Files,
 * Notes, the Storage counts or the duplicate check.
 */
class LiveItemsOnlyTest {

    private val now = 1_800_000_000_000L
    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(mediaType: Long, mime: String, at: Long, bytes: ByteArray = AppVaults.content(2_000, seed = at.toInt())): ItemV2 =
        vault.addItem(
            NewItemV2(mediaType, mime, createdAt = at, addedAt = at, width = 10, height = 10, originalName = "n$at.pdf", title = "t$at", preview = "p", noteKind = 1),
            AppVaults.source(bytes),
            AppVaults.content(300, seed = at.toInt()),
        )

    private fun photo(at: Long, bytes: ByteArray = AppVaults.content(2_000, seed = at.toInt())) = add(ItemV2.MEDIA_PHOTO, "image/jpeg", at, bytes)

    private fun gallery() = GalleryModel(
        vault,
        object : ThumbnailSource<String> {
            override fun lease(id: ObjectId): ThumbnailLease<String>? = null
            override fun clear() {}
            override fun close() {}
        },
        { it() }, { it() }, { _, _ -> false }, now = { now },
    )

    @Test
    fun theGalleryGridMonthsAndCountsLeaveOutADeletedItem() {
        val a = photo(1)
        val b = photo(2)
        val m = gallery()
        assertEquals(2, m.items.size)
        vault.moveToRecentlyDeleted(listOf(a.id), now)
        m.refresh()
        assertEquals(listOf(b.id), m.items.map { it.id })
        assertEquals(1, m.sections.sumOf { it.count })
        assertEquals(1, m.inScope)
        // A model made while it is deleted never sees it either.
        val fresh = gallery()
        assertEquals(listOf(b.id), fresh.items.map { it.id })
        assertEquals(1, fresh.inScope)
        vault.moveToRecentlyDeleted(listOf(b.id), now)
        fresh.refresh()
        assertEquals(0, fresh.inScope, "an emptied gallery reads as empty")
        assertTrue(fresh.monthsAvailable.isEmpty())
    }

    @Test
    fun anAlbumCountsAndShowsOnlyLiveItemsAndItsCoverFallsBackThenReturns() {
        val a = photo(1)
        val b = photo(2)
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(a.id, b.id))
        vault.setAlbumCover(album.id, a.id)
        val m = gallery()
        assertEquals(a.id, m.albums.single().cover?.id)
        assertEquals(2, m.albums.single().count)

        vault.moveToRecentlyDeleted(listOf(a.id), now)
        m.refresh()
        assertEquals(b.id, m.albums.single().cover?.id, "the cover falls back to the next item")
        assertEquals(1, m.albums.single().count)
        m.openAlbum(album.id)
        m.refresh()
        assertEquals(listOf(b.id), m.items.map { it.id })

        vault.restore(listOf(a.id))
        m.refresh()
        assertEquals(a.id, m.albums.single().cover?.id, "the chosen cover returns when restored")
        assertEquals(2, m.albums.single().count)
    }

    @Test
    fun renamingARecordingChangesItsLabelAndEmptyGoesBackToTheAutomaticName() {
        val rec = add(ItemV2.MEDIA_AUDIO, "audio/aac", 1_763_000_000_000).let { vault.renameItem(it.id, ""); vault.items.first { x -> x.id == it.id } }
        val library = AudioLibrary(vault, { now })
        val automatic = library.automaticName(rec)
        assertEquals(automatic, library.label(rec))
        assertEquals(library.recordedAt(rec).substringAfterLast(", "), library.shortRecordedAt(rec).substringAfterLast(", "))

        library.rename(rec, "  Dentist  ")
        assertEquals("Dentist", library.label(library.groups.single().items.single()))
        assertEquals(false, library.renameFailed)

        library.rename(rec, "   ")
        assertEquals(automatic, library.label(library.groups.single().items.single()), "empty: the automatic name again")
    }

    @Test
    fun audioFilesAndNotesLeaveOutADeletedItem() {
        val audio = add(ItemV2.MEDIA_AUDIO, "audio/mp4", 10)
        val file = add(ItemV2.MEDIA_FILE, "application/pdf", 11)
        val note = add(ItemV2.MEDIA_NOTE, "application/x-vault-note", 12)
        val keepAudio = add(ItemV2.MEDIA_AUDIO, "audio/mp4", 13)
        val keepFile = add(ItemV2.MEDIA_FILE, "application/pdf", 14)
        val keepNote = add(ItemV2.MEDIA_NOTE, "application/x-vault-note", 15)
        vault.moveToRecentlyDeleted(listOf(audio.id, file.id, note.id), now)

        assertEquals(1, AudioLibrary(vault, { now }).count)
        assertEquals(listOf(keepAudio.id), AudioLibrary(vault, { now }).groups.flatMap { it.items }.map { it.id })
        val files = FilesLibrary(vault, { now })
        files.refresh()
        assertEquals(1, files.total)
        assertEquals(listOf(keepFile.id), files.rows.map { it.item.id })
        assertEquals(listOf(keepNote.id), NotesLibrary(vault).notes.map { it.id })
    }

    @Test
    fun theStorageCountsAndDuplicateCheckLeaveOutADeletedItem() {
        val bytes = AppVaults.content(3_000, seed = 9)
        photo(1, bytes)
        val copy = photo(2, bytes)
        photo(3, AppVaults.content(1_000, seed = 5))
        val model = StorageModel(vault, fs, { it() }, { it() }, now = { now }, bufferSize = 1000)
        model.load()
        assertEquals(3, assertNotNull(model.report).photos)
        model.findDuplicates()
        assertEquals(1, model.duplicates?.size)

        vault.moveToRecentlyDeleted(listOf(copy.id), now)
        model.load()
        assertEquals(2, assertNotNull(model.report).photos)
        model.findDuplicates()
        assertEquals(0, model.duplicates?.size, "the only copy left is not a duplicate")
    }
}
