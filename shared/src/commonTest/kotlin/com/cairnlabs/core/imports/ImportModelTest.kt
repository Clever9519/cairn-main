package com.cairnlabs.core.imports

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.importDetail
import com.cairnlabs.core.ui.Tone
import com.cairnlabs.core.ui.importSummary
import com.cairnlabs.core.ui.importTone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P6.2: the import loop, its progress and its stops, with a real vault in memory. */
class ImportModelTest {

    private lateinit var vault: UnlockedVaultV2
    private var refreshes = 0
    private var holds = 0
    private var releases = 0
    private var model: ImportModel? = null

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** "ok" adds a photo; "bad" fails; "text" is not media; "lock" locks the vault mid-item; "cancel" asks to cancel. */
    private fun importOne(v: UnlockedVaultV2, item: Any): ImportItemResult = when (item) {
        "ok" -> {
            v.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 2),
                AppVaults.source(AppVaults.content(2_000)),
                null,
            )
            ImportItemResult.ADDED
        }
        "bad" -> throw IllegalStateException("unreadable")
        "text" -> ImportItemResult.NOT_MEDIA
        "located" -> ImportItemResult.LOCATION_NOT_REMOVED
        "older" -> ImportItemResult.ANOTHER_FILE
        "lock" -> {
            v.lock()
            v.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 2), AppVaults.source(ByteArray(10)), null)
            ImportItemResult.ADDED
        }
        "cancel" -> {
            model!!.cancel()
            ImportItemResult.ADDED.also { importOne(v, "ok") }
        }
        else -> error(item)
    }

    private fun model() = ImportModel(
        vault, ::importOne, { it() }, { it() },
        holdIdle = { holds++; ({ releases++ }) },
        onAdded = { refreshes++ },
    ).also { model = it }

    /** P21.11 F5: sound files come from the file picker, so the card must not send anyone to the gallery. */
    @Test
    fun theCardSaysWhereTheOriginalsOfEachKindOfImportAre() {
        val sounds = ImportModel(vault, ::importOne, { it() }, { it() }, holdIdle = { ({}) }, onAdded = {}, soundFiles = true)
        sounds.start(listOf("ok"))
        val said = importDetail(sounds)!!
        assertFalse("gallery" in said, said)
        assertTrue("where you picked them from" in said, said)
        val photos = model()
        photos.start(listOf("ok"))
        assertTrue("still in your gallery" in importDetail(photos)!!)
        val none = model()
        none.start(listOf("bad"))
        assertEquals(null, importDetail(none))
    }

    /** P21.14 F9: each run's card is brought into view once, and a card already read is not. */
    @Test
    fun eachRunsCardWaitsToBeShownOnce() {
        val m = model()
        assertFalse(m.unseen)
        m.start(listOf("ok"))
        assertTrue(m.unseen, "a new card")
        m.seen()
        assertFalse(m.unseen)
        assertTrue(m.finished, "seeing the card does not dismiss it")
        m.start(listOf("ok"))
        assertTrue(m.unseen, "the next run, over a card still showing")
        m.dismiss()
        assertFalse(m.unseen, "nothing left to show")
        m.start(emptyList())
        assertFalse(m.unseen)
    }

    @Test
    fun everyItemIsAddedAndTheGalleryRefreshesForEach() {
        val m = model()
        m.start(listOf("ok", "ok", "ok"))
        assertEquals(3, m.added)
        assertEquals(3, m.processed)
        assertEquals(3, vault.manifest.items.size)
        assertEquals(3, refreshes)
        assertTrue(m.finished)
        assertFalse(m.running)
        assertEquals("3 added.", importSummary(m))
    }

    @Test
    fun aBadItemDoesNotStopTheRest() {
        val m = model()
        m.start(listOf("ok", "bad", "text", "ok"))
        assertEquals(2, m.added)
        assertEquals(1, m.failed)
        assertEquals(1, m.notMedia)
        assertEquals(2, vault.manifest.items.size)
        assertEquals("2 added. 1 could not be added. 1 was not a photo or video.", importSummary(m))
    }

    @Test
    fun anItemWhoseLocationCouldNotBeRemovedIsCountedAndNotAdded() {
        val m = model()
        m.start(listOf("ok", "located", "located"))
        assertEquals(1, m.added)
        assertEquals(2, m.locationNotRemoved)
        assertEquals(0, m.failed)
        assertEquals(1, vault.manifest.items.size)
        assertEquals("1 added. 2 were not added: their location could not be removed.", importSummary(m))
        m.start(listOf("located"))
        assertEquals("0 added. 1 was not added: its location could not be removed.", importSummary(m))
    }

    @Test
    fun aFileThatIsNotTheOnePickedIsCountedNamedAndNotAdded() {
        val m = model()
        m.start(listOf("ok", "older"))
        assertEquals(1, m.added)
        assertEquals(listOf<Any>("ok"), m.addedHandles)
        assertEquals("1 added. 1 was not added: Android handed over a different file than the one you picked. Add it from the Files tab instead.", importSummary(m))
        assertEquals(Tone.WARN, importTone(m))
        m.start(listOf("older", "older"))
        assertEquals("0 added. 2 were not added: Android handed over different files than the ones you picked. Add them from the Files tab instead.", importSummary(m))
        m.start(listOf("ok"))
        assertEquals("1 added.", importSummary(m), "a new import starts at none")
    }

    @Test
    fun cancelStopsAfterTheItemInProgress() {
        val m = model()
        m.start(listOf("ok", "cancel", "ok", "ok"))
        assertTrue(m.cancelled)
        assertEquals(2, vault.manifest.items.size, "the first, and the one in progress; none after")
        assertTrue(importSummary(m).endsWith("Stopped."))
    }

    @Test
    fun aLockStopsItAndKeepsWhatWasAdded() {
        val m = model()
        m.start(listOf("ok", "lock", "ok"))
        assertTrue(m.stoppedByLock)
        assertEquals(1, m.added)
        assertEquals(0, m.failed, "a lock is not a failed item")
        assertTrue(vault.isLocked)
    }

    @Test
    fun theIdleLockIsHeldForTheWholeImportAndReleasedAfter() {
        val m = model()
        m.start(listOf("ok", "bad"))
        assertEquals(1, holds)
        assertEquals(1, releases)
        m.start(listOf("ok"))
        assertEquals(2, holds)
        assertEquals(2, releases)
    }

    @Test
    fun nothingPickedStartsNothing() {
        val m = model()
        m.start(emptyList())
        assertFalse(m.running)
        assertFalse(m.finished)
        assertEquals(0, holds)
    }

    /** P16.5: handles 1, 2, 3 by number; [results] says how each goes, "lock" locks the vault mid-item. */
    private fun numbered(results: Map<Int, Any>) = ImportModel(
        vault,
        { v, handle ->
            when (val r = results.getValue(handle as Int)) {
                "lock" -> {
                    v.lock()
                    error("locked")
                }
                ImportItemResult.ADDED -> importOne(v, "ok")
                else -> r as ImportItemResult
            }
        },
        { it() }, { it() },
        holdIdle = { ({}) },
        onAdded = {},
    )

    @Test
    fun addedHandlesListOnlyAddedOnes() {
        val m = numbered(mapOf(1 to ImportItemResult.ADDED, 2 to ImportItemResult.FAILED, 3 to ImportItemResult.ADDED))
        m.start(listOf(1, 2, 3))
        assertEquals(listOf<Any>(1, 3), m.addedHandles)
        m.start(listOf(2))
        assertEquals(emptyList(), m.addedHandles, "a new import starts a new list")
    }

    @Test
    fun aLockPartWayKeepsWhatWasAddedAndStops() {
        val m = numbered(mapOf(1 to ImportItemResult.ADDED, 2 to "lock", 3 to ImportItemResult.ADDED))
        m.start(listOf(1, 2, 3))
        assertTrue(m.stoppedByLock)
        assertEquals(listOf<Any>(1), m.addedHandles)
    }

    @Test
    fun dismissClearsTheSummary() {
        val m = model()
        m.start(listOf("ok"))
        m.dismiss()
        assertFalse(m.finished)
    }
}
