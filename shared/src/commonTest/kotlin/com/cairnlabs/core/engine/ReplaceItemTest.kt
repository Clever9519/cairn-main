package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** P18.3: [UnlockedVault.replaceItem], an edited note swapped in by one commit (spec §6.5). */
class ReplaceItemTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val before = content(300, seed = 1)
    private val after = content(420, seed = 2)

    private fun note(title: String) = NewItem(
        ManifestItem.MEDIA_NOTE, "application/x-vault-note", createdAt = 10, addedAt = 20,
        title = title, preview = "p-$title", noteKind = NoteKind.TEXT,
    )

    @Test
    fun theNewVersionTakesTheOldOnesPlaceAndTheOldOneIsGone() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val first = vault.addItem(TestVaults.photo(), source(content(50)), null)
            val old = vault.addItem(note("old"), source(before), null)
            val last = vault.addItem(TestVaults.photo(), source(content(60)), null)
            val album = vault.createAlbum("A", 1)
            vault.addToAlbum(album.id, listOf(old.id))
            vault.setAlbumCover(album.id, old.id)

            val new = vault.replaceItem(old.id, note("new"), source(after), null)
            assertNotEquals(old.id, new.id, "a new id, so a new key and nonce prefix")
            assertEquals(listOf(first.id, new.id, last.id), vault.manifest.items.map { it.id }, "in the old one's place")
            assertEquals("new", new.title)
            assertEquals("p-new", new.preview)
            assertEquals(listOf(album.id), new.albumIds, "albums kept")
            assertEquals(new.id, vault.manifest.albums.single().coverItemId, "the cover follows")
            assertContentEquals(after, TestVaults.readAll(vault, new))
            assertTrue("${old.id.toHex()}.blob" !in fs.list("vault/files"))
            assertFailsWith<ItemNotFoundException> { vault.openItem(old.id) }
        }
    }

    @Test
    fun anUnknownItemWritesNothing() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val before = vault.manifest
            assertFailsWith<ItemNotFoundException> { vault.replaceItem(ObjectId.random(), note("x"), source(after), null) }
            assertEquals(before, vault.manifest)
            assertTrue(fs.list("vault/files").isEmpty())
            assertTrue(fs.list("vault/tmp").isEmpty())
        }
    }

    /** After a crash: exactly one note, the old version or the new one, and nothing else on disk. */
    private fun checkAfter(disk: VaultFileSystem, where: String, mustBeNew: Boolean) {
        VaultStore(disk).launchSweep()
        TestVaults.open(disk).use { vault ->
            val items = vault.manifest.items
            assertEquals(1, items.size, "$where: one note, never both or neither")
            val note = items.single()
            val bytes = TestVaults.readAll(vault, note)
            when (note.title) {
                "old" -> { assertTrue(!mustBeNew, "$where: a finished replace survives"); assertContentEquals(before, bytes, where) }
                "new" -> assertContentEquals(after, bytes, where)
                else -> error("$where: unexpected title ${note.title}")
            }
            vault.sweepOrphans()
            assertEquals(listOf("${note.id.toHex()}.blob"), disk.list("vault/files"), "$where: files/")
        }
        assertTrue(disk.list("vault/tmp").isEmpty(), "$where: tmp/")
    }

    private fun setUpOld(): Pair<MemoryFileSystem, ObjectId> {
        val fs = MemoryFileSystem()
        val id = TestVaults.create(fs).use { it.addItem(note("old"), source(before), null).id }
        return fs to id
    }

    @Test
    fun aCrashAtAnyStepLeavesTheOldVersionOrTheNew() {
        val (base, id) = setUpOld()
        val edit = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.replaceItem(id, note("new"), source(after), null) }; Unit }
        val counter = CrashingFileSystem(base.copy())
        edit(counter)
        for (step in 1..counter.steps) {
            val disk = base.copy()
            assertFailsWith<SimulatedCrash> { edit(CrashingFileSystem(disk, step)) }
            checkAfter(disk, "crash before step $step", mustBeNew = false)
        }
    }

    @Test
    fun aPowerCutAtAnyStepLeavesTheOldVersionOrTheNewAndAFinishedOneSurvives() {
        val (base, id) = setUpOld()
        val edit = { fs: VaultFileSystem -> TestVaults.open(fs).use { it.replaceItem(id, note("new"), source(after), null) }; Unit }
        val counter = CrashingFileSystem(PowerCutFileSystem.startingFrom(base.copy()))
        edit(counter)
        for (step in 1..counter.steps) {
            val live = PowerCutFileSystem.startingFrom(base.copy())
            assertFailsWith<SimulatedCrash> { edit(CrashingFileSystem(live, step)) }
            checkAfter(live.afterPowerCut(), "power cut before step $step", mustBeNew = false)
        }
        val live = PowerCutFileSystem.startingFrom(base.copy())
        edit(live)
        checkAfter(live.afterPowerCut(), "power cut after it returned", mustBeNew = true)
    }
}
