package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.memories.MemoryKind
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.ui.memoryCardLabel
import com.cairnlabs.core.ui.memoryName
import com.cairnlabs.core.ui.showsMemories
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The memories the grid offers and the one that is open, as the vault's items change. */
class GalleryMemoriesTest {
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    // 2026-12-23 and 2025-12-23, noon UTC.
    private val now = 1_798_027_200_000L
    private val lastYear = now - 365 * 86_400_000L

    private fun add(n: Int) = List(n) {
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = lastYear + it, addedAt = now + it), AppVaults.source(AppVaults.content(50, it)), null)
    }

    private fun model() = GalleryModel(vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = { now })

    @Test
    fun itShowsWhatWasTakenThisDayAndSaysSo() {
        val model = model()
        assertTrue(model.memories.isEmpty())
        add(3)
        model.refresh()
        val memory = model.memories.single()
        assertEquals(MemoryKind.ON_THIS_DAY, memory.kind)
        assertEquals("On this day, 2025", memoryName(memory))
        assertEquals("Memory: On this day, 2025, 3 items", memoryCardLabel(memory))
    }

    @Test
    fun offInThisAreaMeansNoRow() {
        add(3)
        val model = model()
        vault.setMemoriesOn(false)
        model.refresh()
        assertTrue(model.memories.isEmpty())
        vault.setMemoriesOn(true)
        model.refresh()
        assertEquals(1, model.memories.size)
    }

    @Test
    fun aDeletedHighlightLeavesTheOpenMemoryAndTheLastOneClosesIt() {
        val items = add(3)
        val model = model()
        val memory = model.memories.single()
        model.openMemory(memory)
        model.delete(listOf(items[1].id))
        assertEquals(memory.highlights.map { it.id } - items[1].id, model.openMemory?.highlights?.map { it.id })
        assertEquals(2, model.memories.single().total)
        model.delete(listOf(items[0].id, items[2].id))
        assertNull(model.openMemory)
        assertTrue(model.memories.isEmpty())
    }

    @Test
    fun aLockLeavesNothingOnScreen() {
        add(3)
        val model = model()
        model.openMemory(model.memories.single())
        model.locked()
        assertNull(model.openMemory)
        assertTrue(model.memories.isEmpty())
    }

    @Test
    fun theRowIsOnlyOnTheWholeOfPhotos() {
        add(3)
        val memories = model().memories
        fun shown(album: Boolean = false, searching: Boolean = false, filtered: Boolean = false, selecting: Boolean = false, bySize: Boolean = false) =
            showsMemories(memories, inAlbum = album, searching = searching, filtered = filtered, selecting = selecting, bySize = bySize)
        assertTrue(shown())
        assertFalse(shown(album = true))
        assertFalse(shown(searching = true))
        assertFalse(shown(filtered = true))
        assertFalse(shown(selecting = true))
        assertFalse(shown(bySize = true))
        assertFalse(showsMemories(emptyList(), inAlbum = false, searching = false, filtered = false, selecting = false, bySize = false))
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: com.cairnlabs.core.format.ObjectId): ThumbnailLease<String>? = null
        override fun clear() = Unit
        override fun close() = Unit
    }
}
