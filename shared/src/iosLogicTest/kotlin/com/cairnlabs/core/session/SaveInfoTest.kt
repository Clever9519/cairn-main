package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Info's note and name, saved while the grid's model may be busy with another change. */
class SaveInfoTest {
    private lateinit var vault: UnlockedVaultV2
    private lateinit var id: ObjectId
    private val worker = ArrayDeque<() -> Unit>()
    private val later = ArrayDeque<() -> Unit>()
    private var lock: (() -> Unit)? = null
    private var released = false
    private var failures = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        id = vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 10, addedAt = 10), AppVaults.source(AppVaults.content(100)), null).id
    }

    @AfterTest
    fun tearDown() = vault.close()

    private val source = object : ThumbnailSource<Any> {
        override fun lease(id: ObjectId): ThumbnailLease<Any>? = null
        override fun clear() {}
        override fun close() {}
    }

    private fun model() = GalleryModel(vault, source, { worker.addLast(it) }, { it() }, { _, _ -> false }, now = { 1_000L })

    private fun save(model: GalleryModel<*>, note: String?, name: String?) = saveInfo(
        model, vault, id, note, name,
        later = { later.addLast(it) },
        addLockListener = { listener ->
            lock = listener
            ({ released = true })
        },
        failed = { failures++ },
    )

    private fun run() {
        var turns = 0
        while ((worker.isNotEmpty() || later.isNotEmpty()) && turns++ < 50) {
            worker.removeFirstOrNull()?.invoke() ?: later.removeFirst().invoke()
        }
    }

    private val item get() = vault.items.first { it.id == id }

    @Test
    fun theNameIsKeptAfterTheNote() {
        save(model(), "A day out", "Beach.jpg")
        run()
        assertEquals("A day out", item.caption)
        assertEquals("Beach.jpg", item.originalName)
        assertTrue(released)
        assertEquals(0, failures)
    }

    @Test
    fun bothWaitWhileTheModelIsBusy() {
        val model = model()
        model.setNote(id, "first")
        assertTrue(model.albumBusy)
        save(model, "second", "Beach.jpg")
        run()
        assertEquals("second", item.caption)
        assertEquals("Beach.jpg", item.originalName)
    }

    @Test
    fun aLockLetsGoOfWhatWaits() {
        val model = model()
        model.setNote(id, "first")
        save(model, "second", "Beach.jpg")
        lock?.invoke()
        worker.clear()
        run()
        assertTrue(later.isEmpty())
        assertEquals("", item.caption)
        assertEquals("", item.originalName)
    }
}
