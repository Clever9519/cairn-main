package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P20.4: folders on the Files tab, albums for files (manifest schema 7). */
class FoldersTest {

    private lateinit var vault: UnlockedVaultV2
    private val now = 1_794_657_600_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private var added = 0

    private fun addFile(name: String, at: Long = now): ItemV2 {
        val made = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = at, addedAt = at + added++, originalName = name),
            AppVaults.source(AppVaults.content(100)),
            null,
        )
        return vault.manifest.items.single { it.id == made.id }
    }

    /** An import that adds one file per handle, so an import into a folder can be followed. */
    private fun tab(): FilesTabModel {
        val library = FilesLibrary(vault, { now })
        val import = ImportModel(
            vault,
            { _, handle -> addFile(handle as String); ImportItemResult.ADDED },
            { it() }, { it() }, holdIdle = { ({}) }, onAdded = library::refresh,
        )
        return FilesTabModel(vault, library, import, { PdfOpen.CannotRead }, { _, _ -> }, { it() }, { it() }, now = { now })
    }

    @Test
    fun aNewFolderIsListedAndAFileMovedIntoItLeavesTheMainList() {
        val a = addFile("a.pdf")
        val b = addFile("b.pdf")
        val t = tab()
        assertNull(t.createFolder("Papers", listOf(a.id)))
        val lib = t.library
        assertEquals(listOf("Papers" to 1), lib.folders.map { it.folder.name to it.count })
        assertTrue(lib.showFolders)
        assertEquals(listOf(b.id), lib.rows.map { it.item.id }, "a file in a folder is shown in its folder only")
        lib.openFolder(lib.folders.single().folder.id)
        assertEquals("Papers", lib.openFolder?.name)
        assertFalse(lib.showFolders)
        assertEquals(listOf(a.id), lib.rows.map { it.item.id })
        lib.closeFolder()
        assertEquals(listOf(b.id), lib.rows.map { it.item.id })
    }

    @Test
    fun searchAndFavouritesLookInsideFoldersToo() {
        val a = addFile("lease.pdf")
        addFile("other.pdf")
        val t = tab()
        t.createFolder("Papers", listOf(a.id))
        val lib = t.library
        lib.setSearch(ItemSearch.terms("lease"))
        assertFalse(lib.showFolders)
        assertEquals(listOf(a.id), lib.rows.map { it.item.id })
    }

    @Test
    fun namesAreCheckedAmongFoldersOnly() {
        val t = tab()
        vault.createAlbum("Papers", 1) // a photo album of the same name does not count
        assertNull(t.createFolder("Papers"))
        assertEquals(AlbumNames.Problem.TAKEN, t.createFolder(" papers "))
        assertEquals(AlbumNames.Problem.EMPTY, t.createFolder("  "))
        assertEquals("Another folder has this name.", AlbumNames.message(AlbumNames.Problem.TAKEN, "folder"))
        val id = t.library.folders.single().folder.id
        assertNull(t.renameFolder(id, "Bills"))
        assertEquals("Bills", t.library.folders.single().folder.name)
        assertEquals(now, t.library.folders.single().folder.createdAt)
    }

    @Test
    fun addingRemovingAndDeletingKeepTheFiles() {
        val a = addFile("a.pdf")
        val b = addFile("b.pdf")
        val t = tab()
        t.createFolder("Papers")
        val id = t.library.folders.single().folder.id
        t.toggle(a.id)
        t.toggle(b.id)
        t.addToFolder(id, t.selection)
        assertTrue(t.selection.isEmpty(), "a move clears the selection")
        assertEquals(2, t.library.folders.single().count)
        assertTrue(t.library.everythingInFolders)
        t.library.openFolder(id)
        t.removeFromFolder(listOf(a.id))
        assertEquals(listOf(b.id), t.library.rows.map { it.item.id })
        t.deleteFolder(id)
        assertNull(t.library.openFolderId, "a deleted folder closes")
        assertEquals(setOf(a.id, b.id), t.library.rows.map { it.item.id }.toSet(), "its files stay")
    }

    @Test
    fun aPhotoCannotGoIntoAFolderAndTheProblemIsSaid() {
        val photo = vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", now, now), AppVaults.source(AppVaults.content(10)), null)
        val t = tab()
        t.createFolder("Papers")
        t.addToFolder(t.library.folders.single().folder.id, listOf(photo.id))
        assertEquals(FileProblem.FOLDER_NOT_CHANGED, t.problem)
    }

    @Test
    fun whatIsImportedOrScannedInAnOpenFolderGoesIntoIt() {
        val t = tab()
        t.createFolder("Papers")
        val id = t.library.folders.single().folder.id
        t.library.openFolder(id)
        t.add(listOf("one.pdf", "two.pdf"))
        t.refresh()
        assertEquals(setOf("one.pdf", "two.pdf"), t.library.rows.map { it.name }.toSet())
        val scan = addFile("Scan.pdf")
        t.scanned(scan, id)
        assertEquals(3, t.library.rows.size)
        // Imported at the top of the tab, nothing goes into a folder.
        t.library.closeFolder()
        t.add(listOf("loose.pdf"))
        t.refresh()
        assertEquals(listOf("loose.pdf"), t.library.rows.map { it.name })
        assertEquals(3, t.library.folders.single().count)
    }

    @Test
    fun aSavedScanIsShownInItsFolderWhateverWasFilteredOrSelected() {
        val t = tab()
        t.createFolder("Papers")
        val id = t.library.folders.single().folder.id
        val loose = addFile("loose.txt")
        t.refresh()
        t.library.select(FilesChip.OTHER)
        t.library.setFavouritesOnly(true)
        t.toggle(loose.id)
        val scan = addFile("Scan.pdf")
        t.scanned(scan, id)
        t.showSaved(id)
        assertEquals(FilesChip.ALL, t.library.chip)
        assertFalse(t.library.favouritesOnly)
        assertFalse(t.selecting)
        assertEquals(id, t.library.openFolderId)
        assertEquals(listOf("Scan.pdf"), t.library.rows.map { it.name })
        t.showSaved(null)
        assertNull(t.library.openFolderId)
        assertEquals(listOf("loose.txt"), t.library.rows.map { it.name })
    }

    @Test
    fun foldersAreNotAlbumsOnPhotos() {
        val t = tab()
        t.createFolder("Papers")
        vault.createAlbum("Été", 2)
        val gallery = GalleryModel(vault, NoThumbs, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { now })
        assertEquals(listOf("Été"), gallery.albums.map { it.album.name })
        assertEquals(listOf("Papers"), t.library.folders.map { it.folder.name })
    }

    private object NoThumbs : com.cairnlabs.core.gallery.ThumbnailSource<String> {
        override fun lease(id: com.cairnlabs.core.format.ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}
