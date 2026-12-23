package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.1: the engine's album calls (spec §6.3), and a crash at every step of each. */
class AlbumsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun files(fs: MemoryFileSystem) = fs.list("vault/files") + fs.list("vault/thumbs")

    @Test
    fun anAlbumIsCreatedRenamedAndDeletedAndSurvivesAReopen() {
        val fs = MemoryFileSystem()
        val album = TestVaults.create(fs).use { vault ->
            val a = vault.createAlbum("Trip 🌅", createdAt = 42)
            vault.renameAlbum(a.id, "Été")
            a
        }
        TestVaults.open(fs).use { vault ->
            val stored = vault.manifest.albums.single()
            assertEquals(album.id, stored.id)
            assertEquals("Été", stored.name)
            assertEquals(42, stored.createdAt)
            assertNull(stored.coverItemId)
            vault.deleteAlbum(album.id)
        }
        TestVaults.open(fs).use { assertTrue(it.manifest.albums.isEmpty()) }
    }

    @Test
    fun anItemCanBeInSeveralAlbumsAndDeletingAnAlbumKeepsItsItems() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val one = vault.addItem(photo(), source(content(500)), null)
            val two = vault.addItem(photo(), source(content(600)), null)
            val a = vault.createAlbum("A", 1)
            val b = vault.createAlbum("B", 2)
            vault.addToAlbum(a.id, listOf(one.id, two.id))
            vault.addToAlbum(b.id, listOf(one.id))
            assertEquals(listOf(a.id, b.id), vault.manifest.items.first { it.id == one.id }.albumIds)

            val before = files(fs)
            vault.deleteAlbum(a.id)
            assertEquals(2, vault.manifest.items.size, "no item is deleted")
            assertEquals(before, files(fs), "no item file is touched")
            assertEquals(listOf(b.id), vault.manifest.items.first { it.id == one.id }.albumIds)
            assertTrue(vault.manifest.items.first { it.id == two.id }.albumIds.isEmpty())
        }
    }

    @Test
    fun addingTwiceAndRemovingWhatIsNotThereWriteNothing() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(content(500)), null)
            val a = vault.createAlbum("A", 1)
            vault.addToAlbum(a.id, listOf(item.id))
            val generation = vault.manifest.generation
            vault.addToAlbum(a.id, listOf(item.id, item.id))
            assertEquals(generation, vault.manifest.generation, "already in: nothing written")
            assertEquals(listOf(a.id), vault.manifest.items.single().albumIds, "listed once")
            vault.removeFromAlbum(a.id, listOf(item.id))
            val after = vault.manifest.generation
            vault.removeFromAlbum(a.id, listOf(item.id))
            assertEquals(after, vault.manifest.generation, "already out: nothing written")
            vault.renameAlbum(a.id, "A")
            assertEquals(after, vault.manifest.generation, "same name: nothing written")
        }
    }

    @Test
    fun oneCommitForAWholeSelection() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val ids = (1..5).map { vault.addItem(photo(), source(content(300, seed = it)), null).id }
            val a = vault.createAlbum("A", 1)
            val generation = vault.manifest.generation
            vault.addToAlbum(a.id, ids)
            assertEquals(generation + 1, vault.manifest.generation)
            vault.removeFromAlbum(a.id, ids.take(3))
            assertEquals(generation + 2, vault.manifest.generation)
            assertEquals(2, vault.manifest.items.count { a.id in it.albumIds })
        }
    }

    @Test
    fun anUnknownItemOrAlbumThrowsAndWritesNothing() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(content(500)), null)
            val a = vault.createAlbum("A", 1)
            val generation = vault.manifest.generation
            val stranger = ObjectId.random()
            assertFailsWith<ItemNotFoundException> { vault.addToAlbum(a.id, listOf(item.id, stranger)) }
            assertTrue(vault.manifest.items.single().albumIds.isEmpty(), "all or nothing")
            assertFailsWith<ItemNotFoundException> { vault.removeFromAlbum(a.id, listOf(stranger)) }
            assertFailsWith<AlbumNotFoundException> { vault.addToAlbum(stranger, listOf(item.id)) }
            assertFailsWith<AlbumNotFoundException> { vault.renameAlbum(stranger, "x") }
            assertFailsWith<AlbumNotFoundException> { vault.deleteAlbum(stranger) }
            assertFailsWith<AlbumNotFoundException> { vault.setAlbumCover(stranger, null) }
            assertEquals(generation, vault.manifest.generation)
        }
    }

    @Test
    fun theCoverMustBeInTheAlbumAndGoesWhenItLeavesIt() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val one = vault.addItem(photo(), source(content(500)), null)
            val two = vault.addItem(photo(), source(content(600)), null)
            val a = vault.createAlbum("A", 1)
            vault.addToAlbum(a.id, listOf(one.id))
            assertFailsWith<IllegalArgumentException> { vault.setAlbumCover(a.id, two.id) }
            vault.setAlbumCover(a.id, one.id)
            assertEquals(one.id, vault.manifest.albums.single().coverItemId)

            vault.addToAlbum(a.id, listOf(two.id))
            vault.removeFromAlbum(a.id, listOf(two.id))
            assertEquals(one.id, vault.manifest.albums.single().coverItemId, "taking out another item keeps the cover")
            vault.removeFromAlbum(a.id, listOf(one.id))
            assertNull(vault.manifest.albums.single().coverItemId)

            vault.addToAlbum(a.id, listOf(two.id))
            vault.setAlbumCover(a.id, two.id)
            vault.deleteItem(two.id)
            assertNull(vault.manifest.albums.single().coverItemId, "deleting the cover item clears it")
        }
    }

    @Test
    fun albumChangesNeedTheVaultOpen() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val a = vault.createAlbum("A", 1)
        vault.lock()
        assertFailsWith<VaultLockedException> { vault.createAlbum("B", 2) }
        assertFailsWith<VaultLockedException> { vault.renameAlbum(a.id, "C") }
        assertFailsWith<VaultLockedException> { vault.deleteAlbum(a.id) }
    }

    @Test
    fun albumsAndMembershipSurviveABackupAndRestore() {
        val fs = MemoryFileSystem()
        val sink = MemorySink()
        val (album, item) = TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(content(500)), null)
            val a = vault.createAlbum("Trip", 7)
            vault.addToAlbum(a.id, listOf(item.id))
            vault.setAlbumCover(a.id, item.id)
            vault.exportBackup(sink, createdAt = 1)
            a to item
        }
        val restored = TestVaults.phrase().use { phrase ->
            VaultStore(MemoryFileSystem()).restoreFromBackup(
                MemorySource(sink.toByteArray()), phrase, TestVaults.pattern, FakeHardwareSecret(), TestVaults.PARAMETERS,
            )
        }
        restored.vault.use { vault ->
            val a = vault.manifest.albums.single()
            assertEquals("Trip", a.name)
            assertEquals(album.id, a.id)
            assertEquals(item.id, a.coverItemId)
            assertEquals(listOf(album.id), vault.manifest.items.single().albumIds)
        }
    }

    // ---- A crash at every step (as VaultCrashTest) -------------------------------

    /** Runs [operation] to count its steps, then crashes before each and checks the vault is in the old or new state. */
    private fun crashAtEveryStep(
        before: MemoryFileSystem,
        expected: Map<String, ByteArray>,
        operation: (UnlockedVault) -> Unit,
        state: (UnlockedVault) -> Any,
    ) {
        val old = TestVaults.open(before.copy()).use(state)
        val new = before.copy().let { fs -> TestVaults.open(fs).use(operation); TestVaults.open(fs).use(state) }
        val counter = CrashingFileSystem(before.copy())
        TestVaults.open(counter).use(operation)
        val steps = counter.steps
        val outcomes = mutableSetOf<Any>()
        for (step in 1..steps) {
            val disk = before.copy()
            assertFailsWith<SimulatedCrash>("step $step of $steps") {
                TestVaults.open(CrashingFileSystem(disk, step) as VaultFileSystem).use(operation)
            }
            val where = "crash before step $step of $steps"
            CrashChecks.recoverAndCheck(disk, expected, where = where)
            val got = TestVaults.open(disk).use(state)
            assertTrue(got == old || got == new, "$where: old or new state, was $got")
            outcomes += got
        }
        assertEquals(setOf(old, new), outcomes, "both outcomes occur across $steps steps")
    }

    private fun albumState(vault: UnlockedVault): Any =
        vault.manifest.albums.map { listOf(it.id, it.name, it.coverItemId) } to vault.manifest.items.map { it.id to it.albumIds }

    @Test
    fun crashDuringEveryAlbumChangeLeavesTheOldStateOrTheNew() {
        val before = MemoryFileSystem()
        val bytesOne = content(70_000, seed = 2)
        val bytesTwo = content(1_000, seed = 3)
        val (album, ids) = TestVaults.create(before).use { vault ->
            val one = vault.addItem(photo(), source(bytesOne), null)
            val two = vault.addItem(photo(), source(bytesTwo), null)
            val a = vault.createAlbum("A", 1)
            vault.addToAlbum(a.id, listOf(one.id))
            vault.setAlbumCover(a.id, one.id)
            a to listOf(one.id, two.id)
        }
        val expected = mapOf(ids[0].toHex() to bytesOne, ids[1].toHex() to bytesTwo)
        val operations: List<(UnlockedVault) -> Unit> = listOf(
            { it.renameAlbum(album.id, "B") },
            { it.addToAlbum(album.id, ids) },
            { it.removeFromAlbum(album.id, listOf(ids[0])) },
            { it.setAlbumCover(album.id, null) },
            { it.deleteAlbum(album.id) },
        )
        for (operation in operations) crashAtEveryStep(before, expected, operation, ::albumState)
    }

    @Test
    fun crashDuringCreateAlbumLeavesNoAlbumOrOne() {
        val before = MemoryFileSystem()
        TestVaults.create(before).close()
        // The id is random, so compare names only.
        crashAtEveryStep(before, emptyMap(), { it.createAlbum("New", 5) }) { v -> v.manifest.albums.map { it.name } }
    }
}
