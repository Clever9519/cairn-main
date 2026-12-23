package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.AlbumNotFoundException
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P34.5 fix round: [UnlockedVaultV2.addReplacing], new items in and the originals to Recently deleted in one index
 * commit (combine and split of the doc scanner), so a lock, a failure or a crash leaves all or nothing.
 */
class AddReplacingTest {

    private val now = 1_800_000_000_000L

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun file(name: String) = NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", 1, 1, originalName = name, source = ItemV2.SOURCE_SCANNER)

    private fun addFile(v: UnlockedVaultV2, name: String, seed: Int) = v.addItem(file(name), source(content(300, seed)), null)

    private fun note(links: List<ObjectId>) =
        NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", 1, 1, title = "t", preview = "p", noteKind = 1, linkedIds = links)

    private fun part(
        name: String,
        bytes: ByteArray,
        takesOver: Set<ObjectId> = emptySet(),
        albums: List<ObjectId> = emptyList(),
        favourite: Boolean = false,
        caption: String = "",
        deleteAfter: Long = 0,
        links: List<ObjectId> = emptyList(),
        onContent: () -> Unit = {},
    ) = NewItemPartV2(
        item = file(name).copy(caption = caption, deleteAfter = deleteAfter, linkedIds = links),
        content = { write -> write(source(bytes)); onContent() },
        albumIds = albums,
        favourite = favourite,
        takesOver = takesOver,
    )

    /** The `files/` and `thumbs/` the index names, against what is on disk. */
    private fun assertDiskMatchesIndex(fs: VaultFileSystem, v: UnlockedVaultV2, where: String) {
        assertEquals(v.manifest.items.map { "${it.id.toHex()}.blob" }.sorted(), fs.list("vault/files").sorted(), "$where: files/")
        assertEquals(v.manifest.items.map { "${it.thumbId.toHex()}.thumb" }.sorted(), fs.list("vault/thumbs").sorted(), "$where: thumbs/")
    }

    @Test
    fun oneCommitAddsThePartsAndMovesTheOriginals() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val folder = v.createAlbum("Bills", 1, forFiles = true)
            val other = v.createAlbum("Other", 1, forFiles = true)
            val a = addFile(v, "A.pdf", 1)
            val b = addFile(v, "B.pdf", 2)
            val photo = v.addItem(TestVaultsV2.photo(), source(content(40)), null)
            v.addToAlbum(folder.id, listOf(a.id))
            v.addToAlbum(other.id, listOf(b.id))
            v.setAlbumCover(folder.id, a.id)
            v.setAlbumCover(other.id, b.id)
            v.setDeleteAfter(listOf(a.id), now + 5_000)
            val referrer = v.addItem(note(listOf(photo.id, a.id, b.id)), source(content(20)), null)
            val generation = v.manifest.generation

            val made = v.addReplacing(
                listOf(
                    part(
                        "AB.pdf", content(500, 9), takesOver = setOf(a.id, b.id), albums = listOf(folder.id),
                        favourite = true, caption = "note", deleteAfter = now + 5_000,
                        // A link to an original is pointed at the new item; one to itself is dropped.
                        links = listOf(photo.id, a.id, b.id),
                    ),
                ),
                listOf(a.id, b.id),
                now,
            ).single()

            assertEquals(generation + 1, v.manifest.generation, "one commit")
            assertContentEquals(content(500, 9), TestVaultsV2.readAll(v, made))
            assertEquals(listOf(folder.id), made.albumIds)
            assertTrue(made.favourite)
            assertEquals("note", made.caption)
            assertEquals(now + 5_000, made.deleteAfter)
            assertEquals(listOf(photo.id), made.linkedIds)
            assertEquals(listOf(photo.id, made.id), v.manifest.items.first { it.id == referrer.id }.linkedIds, "the referrer follows, once")
            assertEquals(made.id, v.manifest.albums.first { it.id == folder.id }.coverItemId, "the cover follows")
            assertEquals(b.id, v.manifest.albums.first { it.id == other.id }.coverItemId, "not in that folder: its cover stays")
            assertEquals(setOf(a.id, b.id), v.recentlyDeleted.map { it.id }.toSet())
            assertTrue(v.recentlyDeleted.all { it.deletedAt == now && it.deleteAfter == 0L }, "a hand delete ends the originals' timers")
            // The Undo of a hand delete gives the timer back, as for any delete.
            v.undoDelete(listOf(a.id), now)
            assertEquals(now + 5_000, v.items.first { it.id == a.id }.deleteAfter)
            assertDiskMatchesIndex(fs, v, "after")
        }
    }

    @Test
    fun aLockAfterTheContentIsWrittenButBeforeTheCommitKeepsNothing() {
        val fs = MemoryFileSystem()
        val a = TestVaultsV2.create(fs).use { v ->
            val a = addFile(v, "A.pdf", 1)
            val vault = v
            assertFailsWith<VaultLockedException> {
                v.addReplacing(listOf(part("A1.pdf", content(400, 3), setOf(a.id)), part("A2.pdf", content(200, 4))), listOf(a.id), now) {
                    vault.lock()
                }
            }
            a
        }
        assertEquals(2, fs.list("vault/files").size + fs.list("vault/thumbs").size, "the new containers were destroyed")
        TestVaultsV2.open(fs).use { v ->
            assertEquals(listOf(a.id), v.items.map { it.id }, "the original is untouched")
            assertTrue(v.recentlyDeleted.isEmpty())
            assertEquals(1, v.manifest.items.size, "no new item")
            assertEquals(0L, v.manifest.items.single().deletedAt)
            assertEquals(0, v.sweepOrphans())
            assertDiskMatchesIndex(fs, v, "after the unlock")
        }
    }

    @Test
    fun containersALockLeavesBehindAreSweptAfterTheNextUnlock() {
        val fs = MemoryFileSystem()
        // As if the process died mid-way: the destroy in the failure path never ran.
        val keep = object : VaultFileSystem by fs {
            var frozen = false
            override fun rename(from: String, to: String) = if (frozen) throw IllegalStateException("gone") else fs.rename(from, to)
        }
        val a = TestVaultsV2.create(keep).use { v ->
            val a = addFile(v, "A.pdf", 1)
            val vault = v
            assertFailsWith<VaultLockedException> {
                v.addReplacing(listOf(part("A1.pdf", content(400, 3), setOf(a.id))), listOf(a.id), now) {
                    vault.lock()
                    keep.frozen = true
                }
            }
            a
        }
        assertEquals(2, fs.list("vault/files").size, "the original and an orphan")
        TestVaultsV2.open(fs).use { v ->
            assertEquals(listOf(a.id), v.items.map { it.id })
            assertEquals(2, v.sweepOrphans(), "its content and thumbnail containers")
            assertDiskMatchesIndex(fs, v, "after the sweep")
        }
    }

    @Test
    fun aFailureInTheFolderStepKeepsNothing() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val folder = v.createAlbum("Bills", 1, forFiles = true)
            val a = addFile(v, "A.pdf", 1)
            v.addToAlbum(folder.id, listOf(a.id))
            val before = v.manifest.items
            // The folder goes while the content is written: the commit refuses, and what was written is destroyed.
            assertFailsWith<AlbumNotFoundException> {
                v.addReplacing(listOf(part("A1.pdf", content(400, 3), setOf(a.id), albums = listOf(folder.id)) { v.deleteAlbum(folder.id) }), listOf(a.id), now)
            }
            assertEquals(before.map { it.id }, v.manifest.items.map { it.id })
            assertEquals(listOf(a.id), v.items.map { it.id })
            assertDiskMatchesIndex(fs, v, "after")
        }
    }

    @Test
    fun anUnknownFolderOrAnAlbumForAFileIsRefusedBeforeAnythingIsWritten() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = addFile(v, "A.pdf", 1)
            val album = v.createAlbum("Trip", 1)
            var asked = false
            val ask = NewItemPartV2(file("x.pdf"), { asked = true }, albumIds = listOf(ObjectId.random()))
            assertFailsWith<AlbumNotFoundException> { v.addReplacing(listOf(ask), listOf(a.id), now) }
            val wrong = NewItemPartV2(file("x.pdf"), { asked = true }, albumIds = listOf(album.id))
            assertFailsWith<IllegalArgumentException> { v.addReplacing(listOf(wrong), listOf(a.id), now) }
            assertFalse(asked, "no content was asked for")
            assertEquals(listOf(a.id), v.items.map { it.id })
            assertDiskMatchesIndex(fs, v, "after")
        }
    }

    @Test
    fun aStopBeforeTheCommitDestroysWhatWasWritten() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            val a = addFile(v, "A.pdf", 1)
            assertFailsWith<IllegalStateException> {
                v.addReplacing(listOf(part("A1.pdf", content(400, 3), setOf(a.id)), part("A2.pdf", content(100, 4))), listOf(a.id), now) {
                    throw IllegalStateException("stopped")
                }
            }
            assertEquals(listOf(a.id), v.items.map { it.id })
            assertTrue(v.recentlyDeleted.isEmpty())
            assertDiskMatchesIndex(fs, v, "after")
        }
    }

    @Test
    fun aCrashAtAnyStepLeavesTheOriginalOrTheParts() {
        val base = MemoryFileSystem()
        val original = content(300, 1)
        val id = TestVaultsV2.create(base).use { v -> v.addItem(file("A.pdf"), source(original), null).id }
        val op = { fs: VaultFileSystem ->
            TestVaultsV2.open(fs).use { v ->
                v.addReplacing(listOf(part("A1.pdf", content(400, 3), setOf(id)), part("A2.pdf", content(200, 4))), listOf(id), now)
            }
            Unit
        }
        val counter = CrashingFileSystem(base.copy())
        op(counter)
        for (step in 1..counter.steps) {
            val disk = base.copy()
            assertFailsWith<SimulatedCrash> { op(CrashingFileSystem(disk, step)) }
            val where = "crash before step $step of ${counter.steps}"
            VaultStoreV2(disk).launchSweep()
            TestVaultsV2.open(disk).use { v ->
                val shown = v.items.map { it.originalName }.sorted()
                if (shown == listOf("A.pdf")) {
                    assertEquals(1, v.manifest.items.size, "$where: the original alone")
                    assertContentEquals(original, TestVaultsV2.readAll(v, v.items.single()), where)
                } else {
                    assertEquals(listOf("A1.pdf", "A2.pdf"), shown, "$where: both parts, never one")
                    assertEquals(listOf(id), v.recentlyDeleted.map { it.id }, where)
                    assertContentEquals(content(400, 3), TestVaultsV2.readAll(v, v.items.first { it.originalName == "A1.pdf" }), where)
                }
                v.sweepOrphans()
                assertDiskMatchesIndex(disk, v, where)
            }
        }
    }
}
