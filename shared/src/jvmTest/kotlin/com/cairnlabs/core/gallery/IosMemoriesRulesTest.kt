package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setSmartPeople
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rules the iPhone's Memories take from the shared model, which are Android's: what is in Recently Deleted is in no
 * memory, and comes back when restored; hiding a person takes them off People, not their photos out of a memory.
 */
class IosMemoriesRulesTest {
    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    private lateinit var vault: UnlockedVaultV2
    private val now = 1_798_027_200_000L
    private val lastYear = now - 365 * 86_400_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(n: Int) = List(n) {
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = lastYear + it, addedAt = now + it), AppVaults.source(AppVaults.content(50, it)), null)
    }

    private fun model(view: GalleryView = GalleryView()) = GalleryModel(vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = { now }, view = view)

    private fun GalleryModel<String>.inMemories() = memories.flatMapTo(HashSet()) { m -> m.highlights.map { it.id } }

    @Test
    fun whatIsInRecentlyDeletedIsInNoMemoryUntilItIsRestored() {
        val items = add(4)
        val model = model()
        assertEquals(items.map { it.id }.toSet(), model.inMemories())
        model.delete(listOf(items[2].id))
        assertEquals(items.map { it.id }.toSet() - items[2].id, model.inMemories())
        model.undoLastDelete()
        assertEquals(items.map { it.id }.toSet(), model.inMemories())
    }

    @Test
    fun aHiddenPersonLeavesPeopleButNotTheMemories() {
        val items = add(3)
        vault.setFacesOn(true)
        val view = GalleryView()
        val model = model(view)
        val faces = items.map { FaceRef(it.id, 0, 0, 0, 100, 100, 95, FloatArray(1)) }
        val hidden = PersonShown(faces, SmartPerson("Gone", listOf(faces.first().anchor), true))
        vault.setSmartPeople(listOfNotNull(hidden.person))
        view.smart.foundPeople(listOf(hidden))
        model.peopleFound()
        assertTrue(model.folders.people.isEmpty() && model.row.isEmpty(), "off People and the albums row")
        assertEquals(items.map { it.id }.toSet(), model.inMemories())
    }
}
