package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P10.6a: a new vault can leave out an item whose piece is missing or damaged. */
class NewVaultSkipTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bodies = listOf(content(150_000, 1), content(400, 2), content(9_000, 3))
    // Lazy: libsodium is initialized in setUp, after the fields.
    private val albumA by lazy { Album(ObjectId.random(), "A", 1, null) }
    private val albumB by lazy { Album(ObjectId.random(), "B", 2, null) }

    /** Three items: item 1 is album B's cover, item 2 links to item 1. */
    private fun items(): Pair<List<ItemV2>, List<Album>> {
        val ids = List(3) { ObjectId.random() }
        val items = ids.mapIndexed { i, id ->
            ItemV2(
                id, ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", bodies[i].size.toLong(), 1_600_000_000_000, 1_700_000_000_000L + i,
                albumIds = if (i == 1) listOf(albumB.id) else emptyList(),
                linkedIds = if (i == 2) listOf(ids[1]) else emptyList(),
            )
        }
        return items to listOf(albumA, albumB.copy(coverItemId = ids[1]))
    }

    private fun build(
        fs: MemoryFileSystem,
        items: List<ItemV2>,
        albums: List<Album>,
        failItem: Int? = null,
        failThumbnail: Int? = null,
        progress: MutableList<Int> = mutableListOf(),
    ): BuiltVault {
        val contents = NewVaultContents(
            generation = 5,
            items = items,
            albums = albums,
            areaSettings = null,
            lastBackupAt = 0,
            writeItem = { i, sink ->
                if (i == failItem) {
                    // Part-way through, as a fault in a restore's second pass would.
                    sink.write(bodies[i], 0, bodies[i].size / 2)
                    throw SkipItemException()
                }
                sink.write(bodies[i], 0, bodies[i].size)
            },
            writeThumbnail = { i, sink ->
                if (i == failThumbnail) {
                    sink.write(content(500, 9), 0, 500)
                    throw SkipItemException()
                }
                val t = content(1_000, 10 + i)
                sink.write(t, 0, t.size)
            },
        )
        return TestVaultsV2.phrase().use { p ->
            buildNewVault(
                fs, VaultCrypto::randomBytes, 1, PathsV2.STAGING, contents, p, TestVaultsV2.pin, hardware,
                TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS, AttemptsV2.encode(0),
            ) { done, _ -> progress += done }
        }
    }

    private fun assertNoFilesFor(fs: MemoryFileSystem, item: ItemV2) {
        val stage = PathsV2(PathsV2.STAGING)
        for (p in listOf(stage.blob(item.id), stage.thumb(item.thumbId), stage.tmpBlob(item.id), stage.tmpThumb(item.thumbId))) {
            assertFalse(fs.exists(p), "$p is left in the stage")
        }
        assertTrue(fs.list(stage.tmp).isEmpty(), "nothing is left in tmp/")
    }

    @Test
    fun aSkippedItemIsLeftOutAndItsReferencesCleared() {
        val fs = MemoryFileSystem()
        val (items, albums) = items()
        val progress = mutableListOf<Int>()
        val built = build(fs, items, albums, failItem = 1, progress = progress)
        try {
            assertEquals(listOf(items[0].id, items[2].id), built.manifest.items.map { it.id })
            assertEquals(1, built.leftOut)
            assertEquals(listOf(1, 2, 3), progress, "the skipped item still counts")
            assertNull(built.manifest.albums.single { it.id == albumB.id }.coverItemId)
            assertEquals(albumA, built.manifest.albums.single { it.id == albumA.id })
            assertTrue(built.manifest.items.single { it.id == items[2].id }.linkedIds.isEmpty())
            assertNoFilesFor(fs, items[1])
            val stage = PathsV2(PathsV2.STAGING)
            assertEquals(2, fs.list(stage.files).size)
            assertEquals(2, fs.list(stage.thumbs).size)
        } finally {
            built.keys.close()
        }

        // The vault built is whole: it opens and the two items read back.
        fs.rename(PathsV2.STAGING, PathsV2.LIVE)
        TestVaultsV2.open(fs).use { v ->
            assertEquals(2, v.manifest.items.size)
            assertContentEquals(bodies[0], TestVaultsV2.readAll(v, v.manifest.items[0]))
            assertContentEquals(bodies[2], TestVaultsV2.readAll(v, v.manifest.items[1]))
        }
    }

    @Test
    fun aSkipInTheThumbnailAlsoRemovesTheWrittenItem() {
        val fs = MemoryFileSystem()
        val (items, albums) = items()
        val built = build(fs, items, albums, failThumbnail = 0)
        try {
            assertEquals(1, built.leftOut)
            assertEquals(listOf(items[1].id, items[2].id), built.manifest.items.map { it.id })
            assertNoFilesFor(fs, items[0])
        } finally {
            built.keys.close()
        }
    }

    @Test
    fun aBuildWithNoSkipLeavesNothingOut() {
        val fs = MemoryFileSystem()
        val (items, albums) = items()
        val built = build(fs, items, albums)
        try {
            assertEquals(0, built.leftOut)
            assertSame(items, built.manifest.items)
            assertSame(albums, built.manifest.albums)
        } finally {
            built.keys.close()
        }
    }

    @Test
    fun withoutItemsWithNothingGoneChangesNothing() {
        val (items, albums) = items()
        val (keptItems, keptAlbums) = withoutItems(items, albums, emptySet())
        assertSame(items, keptItems)
        assertSame(albums, keptAlbums)

        // An id that names nothing changes nothing either.
        val (sameItems, sameAlbums) = withoutItems(items, albums, setOf(ObjectId.random()))
        assertEquals(items.size, sameItems.size)
        for ((a, b) in items.zip(sameItems)) assertSame(a, b)
        assertEquals(albums, sameAlbums)
    }
}
