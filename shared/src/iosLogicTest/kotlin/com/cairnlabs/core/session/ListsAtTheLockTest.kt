package com.cairnlabs.core.session

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.camera.arraySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.notes.NoteEditorModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Final review, finding 4: what the iPhone's tabs rest on when they let go of their lists and their note inside the lock. */
class ListsAtTheLockTest {
    /** Why the tabs swap their lists at a lock: the old ones keep every name, and new ones on a locked vault are empty. */
    @Test
    fun aListMadeOnALockedVaultIsEmpty() {
        VaultCrypto.initialize()
        val vault = AppVaults.create(MemoryFileSystem())
        for ((type, mime) in listOf(ItemV2.MEDIA_FILE to "text/plain", ItemV2.MEDIA_AUDIO to "audio/aac")) {
            vault.addItem(NewItemV2(mediaType = type, mimeType = mime, createdAt = 1, addedAt = 1, originalName = "Name"), arraySource(ByteArray(8)), null)
        }
        val files = FilesLibrary(vault, now = { 2L })
        val audio = AudioLibrary(vault, now = { 2L })
        assertTrue(files.rows.isNotEmpty() && audio.groups.isNotEmpty())
        vault.lock()
        files.refresh()
        audio.refresh()
        assertTrue(files.rows.isNotEmpty() && audio.groups.isNotEmpty())
        assertTrue(FilesLibrary(vault, now = { 2L }).let { it.rows.isEmpty() && it.folders.isEmpty() && it.total == 0 })
        assertTrue(AudioLibrary(vault, now = { 2L }).let { it.groups.isEmpty() && it.count == 0 })
    }

    @Test
    fun aBlankNoteOnALockedVaultHoldsAndSavesNothing() {
        VaultCrypto.initialize()
        val vault = AppVaults.create(MemoryFileSystem())
        vault.lock()
        for (kind in listOf(NoteKind.TEXT, NoteKind.CHECKLIST, NoteKind.JOURNAL)) {
            val blank = NoteEditorModel(vault, null, kind, worker = { error("nothing to do") }, main = { it() }, clock = { 1_000L })
            assertEquals("" to "", blank.title to blank.body)
            assertEquals(kind to false, blank.kind to blank.changed)
            assertTrue(blank.attached().isEmpty() && !blank.saveNow {})
        }
    }

    @Test
    fun whatWasInRecentlyDeletedIsNotListedAfterTheLock() {
        VaultCrypto.initialize()
        val vault = AppVaults.create(MemoryFileSystem())
        val item = vault.addItem(NewItemV2(mediaType = ItemV2.MEDIA_FILE, mimeType = "text/plain", createdAt = 1, addedAt = 1, originalName = "Name"), arraySource(ByteArray(8)), null)
        vault.moveToRecentlyDeleted(listOf(item.id), now = 5L)
        val none = object : ThumbnailSource<Unit> {
            override fun lease(id: ObjectId): ThumbnailLease<Unit>? = null
            override fun leaseIfCached(id: ObjectId): ThumbnailLease<Unit>? = null
            override fun clear() {}
            override fun close() {}
        }
        val page = RecentlyDeletedModel(vault, none, worker = { it() }, main = { it() }, now = { 6L })
        page.toggle(item.id)
        assertEquals(1, page.items.size)
        vault.lock()
        page.dispose()
        page.locked()
        page.refresh()
        assertTrue(page.items.isEmpty() && page.viewable.isEmpty() && page.selection.isEmpty())
    }
}
