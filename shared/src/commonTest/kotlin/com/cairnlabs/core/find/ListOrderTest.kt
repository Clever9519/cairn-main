package com.cairnlabs.core.find

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.audio.AudioShow
import com.cairnlabs.core.audio.AudioSort
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.files.FilesChip
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.files.FilesShow
import com.cairnlabs.core.files.FilesSort
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryView
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.notes.NotesShow
import com.cairnlabs.core.notes.NotesSort
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.7: the order and the filters of Audio, Files and Notes: what each shows, together, and that none is kept. */
class ListOrderTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val fs = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(item: NewItemV2, size: Int = 50, v: UnlockedVaultV2 = vault): ItemV2 =
        v.addItem(item, AppVaults.source(AppVaults.content(size)), null)

    private fun recording(name: String, at: Long, ms: Long, v: UnlockedVaultV2 = vault) =
        add(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/mp4", createdAt = at, addedAt = at, durationMs = ms, originalName = name), v = v)

    private fun file(name: String, at: Long, size: Int, mime: String = "application/pdf", source: Long = ItemV2.SOURCE_IMPORT) =
        add(NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = at, addedAt = at, originalName = name, source = source), size)

    private fun note(title: String, at: Long, preview: String = "", kind: Long = NoteKind.TEXT, links: List<ItemV2> = emptyList()) =
        add(NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", at, at, title = title, preview = preview, noteKind = kind, linkedIds = links.map { it.id }))

    private fun AudioLibrary.names() = groups.flatMap { it.items }.map { it.originalName }
    private fun FilesLibrary.names() = rows.map { it.name }
    private fun NotesLibrary.names() = notes.map { NotesLibrary.nameOf(it) }

    @Test
    fun audioIsOrderedByDateLengthAndName() {
        recording("bee", now - 1_000, 9_000)
        recording("Ant", now - day, 20_000)
        recording("cow", now - 5 * day, 9_000)
        val lib = AudioLibrary(vault, now = { now })
        assertEquals(listOf("bee", "Ant", "cow"), lib.names())
        assertEquals(listOf("Today", "Yesterday", "Earlier"), lib.groups.map { it.label })
        lib.setSort(AudioSort.OLDEST)
        assertEquals(listOf("cow", "Ant", "bee"), lib.names())
        assertEquals(listOf("Earlier", "Yesterday", "Today"), lib.groups.map { it.label })
        lib.setSort(AudioSort.LONGEST)
        assertEquals(listOf("Ant", "bee", "cow"), lib.names(), "equal lengths: newest first")
        assertEquals(listOf(""), lib.groups.map { it.label }, "no day headings")
        lib.setSort(AudioSort.NAME)
        assertEquals(listOf("Ant", "bee", "cow"), lib.names(), "capitals make no difference")
        assertTrue(AudioSort.OLDEST.byDate && !AudioSort.NAME.byDate)
    }

    @Test
    fun audioFilterOrderAndSearchWorkTogether() {
        val a = recording("talk a", now - 3_000, 1_000)
        val b = recording("talk b", now - 2_000, 5_000)
        val c = recording("walk", now - 1_000, 3_000)
        for (i in listOf(a, b, c)) vault.setCaption(i.id, "about it")
        val plain = recording("talk plain", now, 9_000)
        vault.setFavourite(plain.id, true)
        val lib = AudioLibrary(vault, now = { now })
        lib.setShow(AudioShow.WITH_NOTE)
        assertEquals(listOf("walk", "talk b", "talk a"), lib.names())
        lib.setSort(AudioSort.LONGEST)
        assertEquals(listOf("talk b", "walk", "talk a"), lib.names())
        lib.setSearch(ItemSearch.terms("talk"))
        assertEquals(listOf("talk b", "talk a"), lib.names(), "the order holds in a search, as on Photos")
        assertEquals(2, lib.shown)
        assertEquals(4, lib.count)
        lib.setFavouritesOnly(true)
        assertEquals(AudioShow.FAVOURITES, lib.show, "one filter at a time")
        assertEquals(listOf("talk plain"), lib.names())
        lib.setFavouritesOnly(false)
        assertEquals(AudioShow.ALL, lib.show)
        lib.setSearch(ItemSearch.terms("nothing like it"))
        assertTrue(lib.groups.isEmpty())
    }

    @Test
    fun filesAreOrderedAndFiltered() {
        val big = file("Zoo.pdf", now - 3, 900)
        val scan = file("lease.pdf", now - 2, 100, source = ItemV2.SOURCE_SCANNER)
        val text = file("Diary.txt", now - 1, 100, "text/plain")
        vault.setCaption(big.id, "signed")
        vault.setCaption(scan.id, "to renew")
        vault.setFavourite(text.id, true)
        val lib = FilesLibrary(vault, { now })
        assertEquals(listOf("Diary.txt", "lease.pdf", "Zoo.pdf"), lib.names())
        lib.setSort(FilesSort.OLDEST)
        assertEquals(listOf("Zoo.pdf", "lease.pdf", "Diary.txt"), lib.names())
        lib.setSort(FilesSort.LARGEST)
        assertEquals(listOf("Zoo.pdf", "Diary.txt", "lease.pdf"), lib.names(), "equal sizes: newest first")
        lib.setSort(FilesSort.NAME)
        assertEquals(listOf("Diary.txt", "lease.pdf", "Zoo.pdf"), lib.names())
        lib.setShow(FilesShow.WITH_NOTE)
        assertEquals(listOf("lease.pdf", "Zoo.pdf"), lib.names())
        lib.select(FilesChip.SCANS)
        assertEquals(listOf("lease.pdf"), lib.names(), "today's kind chip still narrows it")
        for (show in FilesShow.entries) {
            lib.setShow(show)
            assertEquals(show, lib.show)
        }
        lib.setShow(FilesShow.FAVOURITES)
        assertEquals(listOf("Diary.txt"), lib.names())
        lib.setShow(FilesShow.ALL)
        assertEquals(3, lib.rows.size)
        assertEquals(FilesSort.NAME, lib.sort, "a filter leaves the order")
    }

    @Test
    fun withANoteLooksInEveryFolderAsFavouritesDoes() {
        val filed = file("filed.pdf", now - 1, 10)
        file("loose.pdf", now, 10)
        vault.setCaption(filed.id, "words")
        val folder = vault.createAlbum("Papers", now, forFiles = true)
        vault.addToAlbum(folder.id, listOf(filed.id))
        val lib = FilesLibrary(vault, { now })
        assertEquals(listOf("loose.pdf"), lib.names())
        lib.setShow(FilesShow.WITH_NOTE)
        assertEquals(listOf("filed.pdf"), lib.names())
        assertFalse(lib.showFolders)
        lib.showAll(null)
        assertEquals(FilesShow.ALL, lib.show)
        lib.setSort(FilesSort.NAME)
        lib.openFolder(folder.id)
        assertEquals(listOf("filed.pdf"), lib.names())
    }

    @Test
    fun openingAFolderDropsWhatItDoesNotShowFromTheChoice() {
        val a = file("a.pdf", now, 10)
        val folder = vault.createAlbum("Papers", now, forFiles = true)
        val lib = FilesLibrary(vault, { now })
        lib.choice.toggle(a.id)
        lib.openFolder(folder.id)
        assertFalse(lib.choice.choosing)
    }

    @Test
    fun notesAreOrderedAndFiltered() {
        val photo = add(AppVaults.photo())
        note("milk", now - 4)
        note("", now - 3, preview = "☑ apples\n☐ pears", kind = NoteKind.CHECKLIST)
        note("Zebra", now - 2, links = listOf(photo))
        note("", now - 1, links = listOf(photo)) // no words at all
        note("diary", now, kind = NoteKind.JOURNAL, links = listOf(photo))
        val lib = NotesLibrary(vault)
        assertEquals(listOf("", "Zebra", "apples", "milk"), lib.names())
        lib.setSort(NotesSort.OLDEST)
        assertEquals(listOf("milk", "apples", "Zebra", ""), lib.names())
        lib.setSort(NotesSort.NAME)
        assertEquals(listOf("apples", "milk", "Zebra", ""), lib.names(), "a checklist by its first item; no words goes last")
        lib.setShow(NotesShow.WITH_ATTACHMENTS)
        assertEquals(listOf("Zebra", ""), lib.names(), "never a journal entry")
        lib.setSearch(ItemSearch.terms("zeb"))
        assertEquals(listOf("Zebra"), lib.names())
        lib.setSearch(emptyList())
        lib.setShow(NotesShow.CHECKLISTS)
        assertEquals(listOf("apples"), lib.names())
        assertEquals(4, lib.total)
    }

    private inner class Lists(v: UnlockedVaultV2, view: GalleryView) {
        val audio = AudioLibrary(v, now = { now }, view = view.audio)
        val files = FilesLibrary(v, { now }, view = view.files)
        val notes = NotesLibrary(v, view.notes)

        fun change() {
            audio.setSort(AudioSort.NAME)
            audio.setShow(AudioShow.WITH_NOTE)
            files.setSort(FilesSort.LARGEST)
            files.setShow(FilesShow.WITH_NOTE)
            files.select(FilesChip.PDFS)
            notes.setSort(NotesSort.NAME)
            notes.setShow(NotesShow.CHECKLISTS)
            audio.choice.start()
            files.choice.start()
            notes.choice.start()
        }

        fun isFresh() = audio.sort == AudioSort.NEWEST && audio.show == AudioShow.ALL &&
            files.sort == FilesSort.NEWEST && files.show == FilesShow.ALL && files.chip == FilesChip.ALL &&
            notes.sort == NotesSort.LAST_EDITED && notes.show == NotesShow.ALL &&
            !audio.choice.choosing && !files.choice.choosing && !notes.choice.choosing

        fun lock() {
            audio.locked()
            files.locked()
            notes.locked()
        }
    }

    @Test
    fun nothingOfItIsWrittenAndALockForgetsItInADecoyToo() {
        val pin = "4821".encodeToByteArray()
        AppVaults.phrase().use { vault.setUpDecoy(pin, it, AppVaults.hardware) }
        VaultStoreV2(fs).unlock(pin, AppVaults.hardware).use { decoy ->
            for (v in listOf(vault, decoy)) {
                val before = v.manifest
                val view = GalleryView()
                val lists = Lists(v, view)
                assertTrue(lists.isFresh())
                lists.change()
                assertFalse(lists.isFresh())
                assertEquals(before, v.manifest, "not one change to the index")
                assertEquals(AudioSort.NAME, Lists(v, view).audio.sort, "a visit to another page keeps it, as the grid's order")
                v.lock()
                lists.lock()
                assertTrue(lists.isFresh(), "gone in the lock itself")
                assertEquals(AudioSort.NEWEST, view.audio.sort)
            }
        }
        vault = AppVaults.open(fs)
        assertTrue(Lists(vault, GalleryView()).isFresh())
    }
}
