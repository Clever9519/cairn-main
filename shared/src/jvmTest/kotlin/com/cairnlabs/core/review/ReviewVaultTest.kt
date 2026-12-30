package com.cairnlabs.core.review

import com.cairnlabs.core.audio.AudioCapture
import com.cairnlabs.core.audio.AudioCaptureEvents
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.audio.RecordingDraft
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.moveExtrasTo
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.ViewerModel
import com.cairnlabs.core.ui.clipNote
import com.cairnlabs.core.ui.stillThere
import java.io.File
import java.io.IOException
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewVaultTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String> = error("not asked for")
        override fun clear() = Unit
        override fun close() = Unit
    }

    private fun UnlockedVaultV2.add(addedAt: Long, seed: Int = addedAt.toInt()): ItemV2 =
        addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = addedAt, addedAt = addedAt), AppVaults.source(AppVaults.content(3_000, seed)), null)

    /**
     * Fix 3 (8d398b1d) reads the page again after a sync. With the viewer open on a photo, "Delete this photo now?" asked about whatever was at that place when
     * it was drawn, and its words name no photo. It is held from the tap now.
     */
    @Test
    fun deleteNowInTheViewerNeverDeletesAnotherPhotoThanTheOneAskedAbout() = AppVaults.create(MemoryFileSystem()).use { vault ->
        val screen = File("src/commonMain/kotlin/com/cairnlabs/core/ui/ViewerScreen.kt").readText()
        // The lines this test repeats: the photo is held from the tap, and the question goes with it.
        assertTrue("{ confirmDelete = current }" in screen && "val asked = stillThere(confirmDelete, items)" in screen && "deleted.deleteNow(listOf(asked.id))" in screen)
        val asked = vault.add(1)
        val other = vault.add(2)
        vault.moveToRecentlyDeleted(listOf(other.id), 1_000)
        vault.moveToRecentlyDeleted(listOf(asked.id), 2_000)
        val page = RecentlyDeletedModel(vault, NoThumbnails, { it() }, { it() }) { 3_000 }
        val viewer = ViewerModel<String>({ page.viewable }, 0, { PhotoResult.Failed }, { it() }, { it() })
        viewer.show(0)
        val atTheQuestion = page.viewable.getOrNull(viewer.index)
        assertEquals(asked.id, viewer.current!!.id, "the photo on screen, and the question is asked")

        // A sync brings in that the other phone took this very photo back, and the page hears of it (VaultApp.kt:3015-3016).
        vault.restore(listOf(asked.id))
        page.refresh()

        // The owner answers the question.
        val target = stillThere(atTheQuestion, page.viewable)
        if (target != null) page.deleteNow(listOf(target.id))
        assertTrue(vault.manifest.items.any { it.id == other.id }, "a photo nobody asked about was deleted for good")
    }

    /**
     * The same question on a slower road, which `main` has too: opening the page starts the 30-day clean-up on the vault's thread. If the photo in the viewer
     * goes with it while "Delete this photo now?" is up, it was the oldest and stood last, so the pager falls back to the photo before it.
     */
    @Test
    fun deleteNowNeverDeletesAnotherPhotoWhenTheCleanUpTakesTheOneAskedAbout() = AppVaults.create(MemoryFileSystem()).use { vault ->
        val screen = File("src/commonMain/kotlin/com/cairnlabs/core/ui/ViewerScreen.kt").readText()
        assertTrue("{ confirmDelete = current }" in screen && "val asked = stillThere(confirmDelete, items)" in screen && "deleted.deleteNow(listOf(asked.id))" in screen)
        val day = 24L * 60 * 60 * 1000
        val due = vault.add(1)
        val other = vault.add(2)
        vault.moveToRecentlyDeleted(listOf(due.id), day)
        vault.moveToRecentlyDeleted(listOf(other.id), 20 * day)
        val waiting = ArrayDeque<() -> Unit>()
        val page = RecentlyDeletedModel(vault, NoThumbnails, { waiting += it }, { it() }) { 32 * day }
        page.start()
        val viewer = ViewerModel<String>({ page.viewable }, 1, { PhotoResult.Failed }, { it() }, { it() })
        viewer.show(1)
        val atTheQuestion = page.viewable.getOrNull(viewer.index)
        assertEquals(due.id, viewer.current!!.id, "the photo on screen, and the question is asked")

        waiting.removeFirst()() // the clean-up has its turn
        viewer.show(viewer.index) // the pager settles on the last page there is

        val target = stillThere(atTheQuestion, page.viewable)
        if (target != null) page.deleteNow(listOf(target.id))
        while (waiting.isNotEmpty()) waiting.removeFirst()()
        assertTrue(vault.manifest.items.any { it.id == other.id }, "a photo with 18 days left, that nobody asked about, was deleted for good")
    }

    /** Fix 5 (73cc70ee) joins the notes, however long that gets; a note is at most 2,000 characters everywhere else, and its editor cuts what is beyond. */
    @Test
    fun aJoinedNoteIsNotCutWhenItIsEdited() = AppVaults.create(MemoryFileSystem()).use { vault ->
        val kept = vault.add(1, seed = 1)
        val extra = vault.add(2, seed = 1)
        vault.setCaption(kept.id, "a".repeat(1_500))
        vault.setCaption(extra.id, "b".repeat(1_490) + " the end")
        vault.moveExtrasTo(kept.id, listOf(extra.id), 1_000)
        val note = vault.manifest.items.single { it.id == kept.id }.caption
        assertTrue(note.endsWith("the end"))
        // The owner opens the note, adds one word in front, takes three letters away for it, and saves (ui/ItemNotes.kt, GalleryModel.setNote).
        val editor = File("src/commonMain/kotlin/com/cairnlabs/core/ui/ItemNotes.kt").readText()
        assertTrue("mutableStateOf(initial)" in editor && "val limit = ItemNotes.limitFor(initial)" in editor && "text = clipNote(it, text, limit)" in editor)
        val limit = ItemNotes.limitFor(note)
        assertEquals(note, clipNote("Goa. $note", note, limit), "it cannot get longer, and its end is not pushed out")
        val shorter = clipNote(note.drop(5), note, limit)
        val typed = clipNote("Goa. $shorter", shorter, limit)
        assertEquals(note.length, typed.length)
        val m = GalleryModel(vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = { 5_000 })
        m.setNote(kept.id, typed)
        val saved = vault.manifest.items.single { it.id == kept.id }.caption
        assertTrue(saved.startsWith("Goa. a") && saved.endsWith("the end"), "the second note's text is gone")
        // Once it is no longer than others may be, it is a note like any other.
        assertEquals(ItemNotes.MAX_CHARS, clipNote("x".repeat(3_000), "x", ItemNotes.limitFor("x")).length)
        for (model in listOf("files/FilesTabModel.kt", "audio/AudioLibrary.kt")) {
            assertTrue("ItemNotes.clean(text, ItemNotes.limitFor(item.caption))" in File("src/commonMain/kotlin/com/cairnlabs/core/$model").readText(), "two scans combined too")
        }
    }

    /** A phone with [room] bytes left: a write that finds none fails, as on a real one. */
    private class Phone(val fs: MemoryFileSystem) : VaultFileSystem by fs {
        var limit = Long.MAX_VALUE
        private val used get() = fs.allFiles().sumOf { fs.size(it) }
        val room get() = if (limit == Long.MAX_VALUE) limit else (limit - used).coerceAtLeast(0)
        override fun usableSpace() = room
        private fun need(n: Long) { if (limit != Long.MAX_VALUE && n > room) throw IOException("No space left on device") }
        override fun writeDurably(path: String, bytes: ByteArray) {
            need(bytes.size.toLong() - (if (fs.exists(path)) fs.size(path) else 0)); fs.writeDurably(path, bytes)
        }
        override fun openWrite(path: String): FileSink = sink(fs.openWrite(path))
        override fun openAppend(path: String): FileSink = sink(fs.openAppend(path))
        private fun sink(to: FileSink) = object : FileSink by to {
            override fun write(bytes: ByteArray, offset: Int, length: Int) { need(length.toLong()); to.write(bytes, offset, length) }
        }
    }

    private class FakeCapture : AudioCapture {
        lateinit var events: AudioCaptureEvents
        var stops = 0
        override fun start(events: AudioCaptureEvents): Boolean { this.events = events; return true }
        override fun pause() {}
        override fun resume() {}
        override fun stop() { stops++ }
    }

    /** Fix 7 (9df0425a) keeps 16 MB for "the index written anew". The index is a file of three records, and it is written whole beside the old one. */
    private fun recordOnAFullPhone(items: Int, note: String = "") {
        val phone = Phone(MemoryFileSystem())
        // The host's own line (AndroidAppHost.kt, newAudioRecorder): with or without the index's own size.
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        val less = "indexSize = { files.size(vault.paths.index) }," in host.substringAfter("override fun newAudioRecorder(").substringBefore(".also { audioRecorder = it }")
        AppVaults.create(phone).use { vault ->
            val one = vault.add(1)
            val r = Random(7)
            vault.change {
                vault.commitIndex(vault.manifest.copy(generation = vault.manifest.generation + 1, items = vault.manifest.items + List(items) {
                    ItemV2(ObjectId.random { n -> r.nextBytes(n) }, ObjectId.random { n -> r.nextBytes(n) }, ItemV2.MEDIA_PHOTO, "image/jpeg", 4_000_000, 1_700_000_000_000 + it, 1_700_000_000_000 + it,
                        width = 4000, height = 3000, originalName = "IMG_20261227_%06d.jpg".format(it), caption = note)
                }))
            }
            val index = phone.size("vault/index")
            println("ITEMS $items INDEX ${index / 1024} KB = ${"%.1f".format(index / 1048576.0)} MB")
            val capture = FakeCapture()
            val m = AudioRecorderModel(
                newCapture = { capture }, beginDraft = { RecordingDraft.inVault(vault.beginItem()) }, makeThumbnail = { null }, main = { it() },
                clock = { 1_763_000_000_000 }, freeSpace = phone::usableSpace, indexSize = { if (less) phone.size("vault/index") else 0L },
            )
            m.start()
            val sound = ByteArray(300_000) { (it * 13 % 251).toByte() }
            for (at in sound.indices step 512) capture.events.onAudio(sound, at, minOf(512, sound.size - at))
            // The phone fills up: at this look there is still just enough by the recorder's own rule, at the next, 5 s on, there is not.
            phone.limit = phone.fs.allFiles().sumOf { phone.fs.size(it) } + AudioRecorderModel.roomToSave(300_000L) + (if (less) index else 0L) - 1
            capture.events.onLevel(0.5f, 60_000)
            assertEquals(1, capture.stops, "it stops while there should be room")
            capture.events.onEnded(60_000, failed = false)
            assertEquals(RecorderProblem.PHONE_FULL, m.problem, "items $items, index ${index / 1024} KB")
            assertEquals(1, m.savedCount)
            assertContentEquals(AppVaults.content(3_000, 1), AppVaults.readAll(vault, one))
        }
    }

    @Test
    fun aRecordingIsKeptOnAFullPhoneSmallVault() = recordOnAFullPhone(1_000)

    @Test
    fun aRecordingIsKeptOnAFullPhoneLargeVault() = recordOnAFullPhone(60_000)
}
