package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.smartEntries
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The indexing loop (§27.3): only while unlocked and on screen, in batches, and nothing left behind by a lock. */
class SmartIndexerTest {
    private val fs = MemoryFileSystem()
    private val queue = ArrayDeque<() -> Unit>()
    private var onScreen = true

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun drain() { while (true) (queue.removeFirstOrNull() ?: return)() }

    /** Each file's size says which it is: a model sees only the file, never the item. */
    private fun add(v: UnlockedVaultV2, n: Int, type: Long = ItemV2.MEDIA_PHOTO) = List(n) { i ->
        v.addItem(NewItemV2(type, "image/jpeg", createdAt = 1, addedAt = 1_000L + i), AppVaults.source(AppVaults.content(50 + i, i)), null)
    }

    private inner class Words(override val modelId: String = "m1", val find: (Long) -> ByteArray? = { "w$it".encodeToByteArray() }) : SmartModel {
        override val kind = 1L
        val looked = ArrayList<Long>()
        val given = ArrayList<ByteArray>()
        var closed = 0
        /** Each rest, with how many items it had looked at by then. */
        val rests = ArrayList<Int>()
        override fun wants(item: ItemV2) = item.mediaType == ItemV2.MEDIA_PHOTO
        override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
            val addedAt = 1_000L + file.size - 50
            looked += addedAt
            return find(addedAt)?.let { given += it; SmartLook.Found(it) } ?: SmartLook.Unreadable
        }
        override fun close() { closed++ }
        override fun rest() { rests += looked.size }
    }

    @Test
    fun aModelRestsWhenItsRunHasNothingLeft() {
        // Review fix 2026-12-25: face grouping lets go of its sessions when reading is done, not only at the lock.
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true)
            add(v, 3)
            val model = Words()
            val loop = indexer(v, model)
            loop.start()
            drain()
            assertEquals(3, model.looked.size)
            assertTrue(model.rests.isNotEmpty() && model.rests.all { it == 3 }, "rested once all three were read")
            assertEquals(0, model.closed, "rest is not the lock's close")
            loop.start()
            drain()
            assertEquals(3, model.looked.size)
            assertTrue(model.rests.size >= 2, "a run with nothing to do rests too")
        }
    }

    @Test
    fun aFeatureWhoseModelIsNotDownloadedCountsAsOffUntilItIs() {
        // Owner 2026-12-25: a switch that is on waits for its model's download; nothing is planned or marked failed.
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true)
            add(v, 3)
            val model = Words()
            var ready = false
            val loop = indexer(v, NeedsModels(model) { ready })
            loop.start()
            drain()
            assertEquals(0, model.looked.size, "not downloaded: nothing read")
            ready = true
            loop.start()
            drain()
            assertEquals(3, model.looked.size, "downloaded and checked: read")
            assertEquals(3, v.smartIndexed(1L, "m1").size)
        }
    }

    private fun indexer(v: UnlockedVaultV2, vararg models: SmartModel) =
        SmartIndexer(v, models.toList(), { queue += it }, now = { 5_000L }, mayRun = { onScreen })

    @Test
    fun itLooksAtEachPictureOnceNewestFirstAndWipesWhatItWasGiven() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 25)
            add(v, 1, ItemV2.MEDIA_FILE)
            val generation = v.manifest.generation
            val model = Words()
            val loop = indexer(v, model)
            loop.start()
            drain()
            assertEquals(List(25) { 1_024L - it }, model.looked)
            assertEquals(25, v.smartIndexed(1, "m1").size)
            assertEquals("w1003", v.smartEntries(1, "m1", 5_000).values.map { it.decodeToString() }.single { it == "w1003" })
            assertEquals(generation + 2, v.manifest.generation, "20, then the last 5")
            assertTrue(model.given.all { a -> a.all { it == 0.toByte() } })

            loop.start()
            drain()
            assertEquals(25, model.looked.size, "nothing new, nothing done")
            assertEquals(generation + 2, v.manifest.generation)
        }
    }

    @Test
    fun aPictureAddedDuringARunIsLookedAtAfterIt() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 2)
            val model = Words()
            val loop = indexer(v, model)
            loop.start()
            queue.removeFirst()()
            add(v, 1)
            loop.start()
            drain()
            assertEquals(3, v.smartIndexed(1, "m1").size)
            assertEquals(3, model.looked.size)
        }
    }

    @Test
    fun aLockStopsItAndWipesWhatWaits() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        add(v, 5)
        val model = Words()
        val loop = indexer(v, model)
        loop.start()
        repeat(3) { queue.removeFirst()() } // the plan and two pictures
        assertEquals(2, model.looked.size)
        loop.stop()
        assertTrue(model.given.all { a -> a.all { it == 0.toByte() } }, "wiped before stop returns")
        v.close()
        drain()
        loop.start()
        drain()
        assertEquals(2, model.looked.size)
        assertEquals(1, model.closed)
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { assertTrue(it.manifest.smart?.shards.isNullOrEmpty()) }
    }

    /** 2026-12-25: a slow item (a recording's transcript, a long PDF) is kept as soon as it is read, so a lock loses none. */
    @Test
    fun aLockMidListKeepsWhatSlowItemsAlreadyFound() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        add(v, 5)
        var clock = 5_000L
        // Each item takes 30 s, as a recording's speech to text can.
        val model = Words { clock += 30_000L; "w$it".encodeToByteArray() }
        val loop = SmartIndexer(v, listOf(model), { queue += it }, now = { clock }, mayRun = { onScreen })
        loop.start()
        repeat(4) { queue.removeFirst()() } // the plan and three items
        assertEquals(3, model.looked.size)
        loop.stop()
        v.close()
        drain()
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use {
            assertEquals(3, it.smartIndexed(model.kind, model.modelId).size, "each slow item was kept when read")
        }
    }

    @Test
    fun quickItemsStillGoInTogether() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        add(v, 5)
        var clock = 5_000L
        val model = Words { clock += 1_000L; "w$it".encodeToByteArray() }
        val loop = SmartIndexer(v, listOf(model), { queue += it }, now = { clock }, mayRun = { onScreen })
        loop.start()
        repeat(4) { queue.removeFirst()() }
        loop.stop()
        v.close()
        drain()
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use {
            assertTrue(it.smartIndexed(model.kind, model.modelId).isEmpty(), "three quick items wait for the batch")
        }
    }

    @Test
    fun aPauseKeepsWhatWasReadBeforeTheRunEnds() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        add(v, 5)
        val model = Words()
        val loop = indexer(v, model)
        loop.start()
        repeat(3) { queue.removeFirst()() } // the plan and two items
        onScreen = false // heat, a low battery, or off screen
        drain()
        assertEquals(2, model.looked.size)
        assertEquals(2, v.smartIndexed(model.kind, model.modelId).size, "kept at the pause")
        onScreen = true
        loop.start()
        drain()
        assertEquals(5, model.looked.size, "the rest after the pause, the first two not again")
        assertEquals(5, v.smartIndexed(model.kind, model.modelId).size)
        loop.stop()
        v.close()
    }

    /** A model that is slow to see the lock: what it returns afterwards is wiped, not kept. */
    @Test
    fun whatAModelReturnsAfterTheLockIsWiped() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        add(v, 2)
        lateinit var loop: SmartIndexer
        val model = Words { loop.stop(); v.close(); byteArrayOf(9) }
        loop = indexer(v, model)
        loop.start()
        drain()
        assertEquals(1, model.looked.size)
        assertEquals(0, model.given.single().single())
    }

    @Test
    fun itRestsWhileTheAppIsOffScreenAndGoesOnAfter() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 4)
            val model = Words()
            val loop = indexer(v, model)
            loop.start()
            repeat(2) { queue.removeFirst()() }
            onScreen = false
            drain()
            assertEquals(1, model.looked.size)
            loop.start()
            drain()
            assertEquals(1, model.looked.size, "not started off screen")
            onScreen = true
            loop.start()
            drain()
            assertEquals(4, v.smartIndexed(1, "m1").size)
        }
    }

    @Test
    fun aPictureThatCannotBeReadIsLeftForTheNextUnlock() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 3)
            val model = Words { if (it == 1_001L) error("bad picture") else ByteArray(0) }
            val loop = indexer(v, model)
            loop.start()
            drain()
            loop.start()
            drain()
            assertEquals(3, model.looked.size, "tried once")
            assertEquals(2, v.smartIndexed(1, "m1").size)
        }
    }

    @Test
    fun aFullPhoneEndsTheRunQuietly() {
        AppVaults.create(fs).use { it.apply { setTextReadingOn(true); add(this, 25) } }
        val full = FailingFileSystem(fs)
        VaultStoreV2(full).unlock(AppVaults.pattern, AppVaults.hardware).use { v ->
            val model = Words()
            val loop = indexer(v, model)
            full.failWrites = true
            loop.start()
            drain()
            assertEquals(20, model.looked.size, "stopped at the first commit")
            assertTrue(model.given.all { a -> a.all { it == 0.toByte() } })
            assertTrue(v.manifest.smart?.shards.isNullOrEmpty())
        }
    }

    @Test
    fun aNewModelStartsOver() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 2)
            indexer(v, Words("m1")).start()
            drain()
            indexer(v, Words("m2")).start()
            drain()
            assertEquals(0, v.smartIndexed(1, "m1").size)
            assertEquals(2, v.smartIndexed(1, "m2").size)
        }
    }

    @Test
    fun withNoModelsNothingRuns() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 1)
            val generation = v.manifest.generation
            val loop = indexer(v)
            loop.start()
            loop.stop()
            assertTrue(queue.isEmpty())
            assertEquals(generation, v.manifest.generation)
        }
    }

    // Stop after two crashes: a marker of runs that began and never ended.
    private var marker = 0
    private val guard = SmartRunGuard(read = { marker }, write = { marker = it })

    @Test
    fun aRunThatEndsLeavesTheMarkerAtZero() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 3)
            var during = -1
            val model = Words(find = { during = marker; "w".encodeToByteArray() })
            SmartIndexer(v, listOf(model), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, guard = guard).start()
            drain()
            assertEquals(1, during, "counted while it ran")
            assertEquals(0, marker)
        }
    }

    @Test
    fun aRunWithNothingToDoCountsNothing() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            val loop = SmartIndexer(v, listOf(Words()), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, guard = guard)
            marker = 1
            loop.start()
            drain()
            assertEquals(1, marker, "no run began, so the last one's mark stays")
        }
    }

    @Test
    fun aStopForALockPutsItBack() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 3)
            val loop = SmartIndexer(v, listOf(Words()), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, guard = guard)
            loop.start()
            queue.removeFirst()()
            assertEquals(1, marker)
            loop.stop()
            assertEquals(0, marker)
        }
    }

    @Test
    fun twoRunsThatNeverEndedKeepItOffUntilTurnedOnAgain() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true) // §27.1: text is read only while on
            add(v, 2)
            marker = 2
            val model = Words()
            SmartIndexer(v, listOf(model), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, guard = guard).start()
            drain()
            assertTrue(model.looked.isEmpty())
            assertTrue(guard.tripped)
            guard.reset()
            SmartIndexer(v, listOf(model), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, guard = guard).start()
            drain()
            assertEquals(2, model.looked.size)
            assertEquals(0, marker)
        }
    }

    @Test
    fun theMarkerReadsOnlyAOneDigitCount() {
        assertEquals(0, SmartRunGuard.parse(null))
        assertEquals(0, SmartRunGuard.parse("x".encodeToByteArray()))
        assertEquals(0, SmartRunGuard.parse("12".encodeToByteArray()))
        assertEquals(2, SmartRunGuard.parse("2\n".encodeToByteArray()))
        marker = 9
        guard.begin()
        assertEquals(9, marker, "never past one digit")
    }

    // ---- Items that arrive while the vault is open (S25, 2026-12-26: recordings added in Audio were never read) -----

    /** A model of [kind] that wants [type]: what it looked at, and its last counts. */
    private inner class Kind(override val kind: Long, val type: Long) : SmartModel {
        override val modelId = "k$kind"
        var looks = 0
        override fun wants(item: ItemV2) = item.mediaType == type
        override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
            looks++
            return SmartLook.Found(byteArrayOf(1))
        }
    }

    @Test
    fun whateverArrivesIsReadWithoutBeingAskedAndNeverTwice() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true)
            v.setPhotoSearchOn(true)
            v.setSpeechOn(true)
            // A PDF's text, a photo, a recording's speech.
            val kinds = listOf(Kind(1L, ItemV2.MEDIA_FILE), Kind(2L, ItemV2.MEDIA_PHOTO), Kind(4L, ItemV2.MEDIA_AUDIO))
            val counts = HashMap<Long, SmartProgress>()
            val loop = SmartIndexer(v, kinds, { queue += it }, now = { 5_000L }, onProgress = { counts[it.kind] = it })
            loop.start()
            drain()
            for ((at, model) in kinds.withIndex()) {
                // One at a time, as Audio's + or the recorder adds them, then several.
                add(v, 1, model.type)
                drain()
                assertEquals(1, model.looks)
                add(v, 2, model.type)
                drain()
                assertEquals(3, model.looks, "kind ${model.kind}")
                assertEquals(3 to 3, counts.getValue(model.kind).let { it.done to it.total })
                assertEquals((at + 1) * 3, kinds.sumOf { it.looks }, "nothing else was read again")
            }
            loop.stop()
        }
    }

    @Test
    fun itemsRestoredFromRecentlyDeletedAreReadAndDeletedOnesLeaveTheCounts() {
        AppVaults.create(fs).use { v ->
            v.setSpeechOn(true)
            val (a, b) = add(v, 2, ItemV2.MEDIA_AUDIO)
            v.moveToRecentlyDeleted(listOf(a.id), 2_000L)
            val speech = Kind(4L, ItemV2.MEDIA_AUDIO)
            var last: SmartProgress? = null
            val loop = SmartIndexer(v, listOf(speech), { queue += it }, now = { 5_000L }, onProgress = { last = it })
            loop.start()
            drain()
            assertEquals(1, speech.looks)
            assertEquals(1, last?.total)
            v.restore(listOf(a.id))
            drain()
            assertEquals(2, speech.looks)
            assertEquals(2 to 2, last?.let { it.done to it.total })
            v.moveToRecentlyDeleted(listOf(b.id), 3_000L)
            drain()
            assertEquals(1 to 1, last?.let { it.done to it.total })
            assertEquals(2, speech.looks)
            loop.stop()
        }
    }

    @Test
    fun itsOwnCommitsAndOtherChangesNeverStartItAgain() {
        AppVaults.create(fs).use { v ->
            v.setTextReadingOn(true)
            val item = add(v, 1).single()
            val model = Words()
            val loop = indexer(v, model)
            loop.start()
            drain()
            assertEquals(1, v.smartIndexed(1L, "m1").size)
            v.setFavourite(item.id, true)
            v.setMemoriesOn(false)
            assertTrue(queue.isEmpty(), "the same items: nothing is asked for")
            assertEquals(1, model.looked.size)
            loop.stop()
        }
    }

    @Test
    fun nothingThatArrivesStartsItOnceStoppedOrOffScreen() {
        val v = AppVaults.create(fs).also { it.setTextReadingOn(true) }
        val model = Words()
        val loop = indexer(v, model)
        onScreen = false
        add(v, 1)
        drain()
        assertEquals(0, model.looked.size, "off screen: it waits")
        onScreen = true
        loop.start()
        drain()
        assertEquals(1, model.looked.size)
        add(v, 1)
        loop.stop()
        drain()
        assertEquals(1, model.looked.size, "the lock came first")
        assertNull(v.onItemsChanged, "a stopped loop is not told")
        add(v, 1)
        drain()
        assertEquals(1, model.looked.size)
        v.close()
    }
}
