package com.cairnlabs.core.smart

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.FeatureProgress
import com.cairnlabs.core.ui.ReadNow
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [SmartIndexer.busy] and Read now's hold on it (2026-12-25), step by step: letting go for one frame locks a vault whose
 * last touch is long ago, so the hold has no gap from a download's end to the last item, and ends in every way it can.
 */
class SmartBusyTest {
    private val fs = MemoryFileSystem()
    private val queue = ArrayDeque<() -> Unit>()
    private var pause: SmartPause? = null
    private var onScreen = true
    private var marker = 0
    private val progress = HashMap<Long, SmartProgress>()
    private val downloads = HashMap<Long, ModelDownload>()

    /** What the screen was told, in order. */
    private val told = ArrayList<Boolean>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun add(v: UnlockedVaultV2, n: Int) = repeat(n) { i ->
        v.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1_000L + i), AppVaults.source(AppVaults.content(50, i)), null)
    }

    private open inner class Fake(override val kind: Long, val answer: () -> SmartLook = { SmartLook.Found(byteArrayOf(7)) }) : SmartModel {
        override val modelId = "m"
        var on = true
        override fun wants(item: ItemV2) = true
        override fun isOn(vault: UnlockedVaultV2) = on
        override fun look(file: SmartFile, keepGoing: () -> Boolean) = answer()
    }

    private fun downloaded(model: SmartModel) = NeedsModels(model) { downloads.getValue(model.kind).ready }

    private fun loop(v: UnlockedVaultV2, vararg models: SmartModel, guard: SmartRunGuard? = null, mayRun: () -> Boolean = { onScreen && pause == null }): SmartIndexer {
        lateinit var loop: SmartIndexer
        loop = SmartIndexer(
            v, models.toList(), { queue += it }, now = { 5_000L }, mayRun = mayRun, guard = guard,
            onProgress = { progress[it.kind] = it }, onBusy = { told += loop.busy },
        )
        return loop
    }

    private fun holds(loop: SmartIndexer, vararg kinds: Long) =
        ReadNow.holds(kinds.map { FeatureProgress("f$it", progress[it], download = downloads[it]) }, loop.busy, pause)

    /** Runs all that is queued, looking at the hold after each task: true while anything is left. */
    private fun heldToTheEnd(loop: SmartIndexer, vararg kinds: Long) {
        var n = 0
        while (queue.isNotEmpty()) {
            assertTrue(holds(loop, *kinds), "after $n tasks, ${queue.size} left: $progress")
            queue.removeFirst()()
            n++
        }
    }

    @Test
    fun fromADownloadsEndThroughASecondModelMidRunToTheLastItemWithoutAGap() = AppVaults.create(fs).use { v ->
        add(v, 3)
        downloads[9L] = ModelDownload(ModelDownload.State.DOWNLOADING)
        downloads[10L] = ModelDownload(ModelDownload.State.QUEUED)
        val loop = loop(v, downloaded(Fake(9L)), downloaded(Fake(10L)))
        loop.start()
        assertFalse(loop.busy, "nothing can be read yet")
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertFalse(loop.busy)
        assertTrue(holds(loop, 9L, 10L), "the downloads hold")

        // The first download ends: in one turn of the main thread it is shown as ready and the run is asked for. Other
        // work (vectors, faces) is queued on the worker before it.
        downloads[10L] = ModelDownload(ModelDownload.State.FAILED)
        downloads[9L] = ModelDownload.READY
        repeat(3) { queue += {} }
        loop.modelCameBack(9L)
        loop.start()
        assertTrue(loop.busy, "before start returns")
        repeat(6) {
            assertTrue(holds(loop, 9L, 10L), "waiting, planning, reading: $it")
            queue.removeFirst()()
        }
        assertTrue(progress.getValue(9L).running)

        // The second one ends in the middle of the run, which does not know of it.
        downloads[10L] = ModelDownload.READY
        loop.modelCameBack(10L)
        loop.start()
        heldToTheEnd(loop, 9L, 10L)
        assertEquals(3, v.smartIndexed(9L, "m").size)
        assertEquals(3, v.smartIndexed(10L, "m").size, "the whole second feature was read")
        assertFalse(loop.busy)
        assertFalse(holds(loop, 9L, 10L), "nothing left: let go")
        assertEquals(listOf(true, false), told, "one hold, let go once")
    }

    @Test
    fun itemsAddedDuringARunAreHeldForToo() = AppVaults.create(fs).use { v ->
        add(v, 2)
        val loop = loop(v, Fake(9L))
        loop.start()
        repeat(2) { queue.removeFirst()() }
        add(v, 2)
        loop.start()
        heldToTheEnd(loop, 9L)
        assertEquals(4, v.smartIndexed(9L, "m").size)
        assertFalse(holds(loop, 9L))
        assertEquals(listOf(true, false), told)
    }

    @Test
    fun aRunWithNothingToReadLetsGoOnceItIsPlanned() = AppVaults.create(fs).use { v ->
        val loop = loop(v, Fake(9L))
        loop.start()
        assertTrue(holds(loop, 9L))
        queue.removeFirst()()
        assertFalse(holds(loop, 9L))
        assertTrue(queue.isEmpty())
    }

    @Test
    fun itIsNotBusyWhenTheLoopMayNotGo() = AppVaults.create(fs).use { v ->
        add(v, 1)
        val model = Fake(9L)
        val guard = SmartRunGuard(read = { marker }, write = { marker = it })
        val loop = loop(v, model, guard = guard)
        fun refused(why: String) {
            loop.start()
            assertFalse(loop.busy, why)
            while (queue.isNotEmpty()) queue.removeFirst()()
            assertFalse(loop.busy, why)
        }
        model.on = false
        refused("every model off")
        model.on = true
        onScreen = false
        refused("off screen")
        onScreen = true
        pause = SmartPause.HOT
        refused("paused")
        pause = null
        marker = SmartRunGuard.LIMIT
        refused("stopped after two crashes")
        guard.reset()
        loop.start()
        assertTrue(loop.busy)
        loop.stop()
        refused("stopped for good")
        assertTrue(v.smartIndexed(9L, "m").isEmpty())
    }

    /** One run that never ended: the next one's own mark makes two, which must not read as "stopped after crashes". */
    @Test
    fun theMarkOfTheRunGoingOnIsNotACrash() = AppVaults.create(fs).use { v ->
        add(v, 2)
        marker = 1
        val loop = loop(v, Fake(9L), guard = SmartRunGuard(read = { marker }, write = { marker = it }))
        loop.start()
        queue.removeFirst()()
        assertEquals(2, marker)
        add(v, 1)
        loop.start()
        heldToTheEnd(loop, 9L)
        assertEquals(3, v.smartIndexed(9L, "m").size)
        assertFalse(loop.busy)
        assertEquals(0, marker)
    }

    @Test
    fun aPauseLetsGoAndItsEndHoldsAgain() = AppVaults.create(fs).use { v ->
        add(v, 3)
        val loop = loop(v, Fake(9L))
        loop.start()
        repeat(2) { queue.removeFirst()() }
        pause = SmartPause.BATTERY_LOW
        assertFalse(holds(loop, 9L), "at once, before the loop sees it")
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertFalse(loop.busy)
        pause = null
        loop.start()
        heldToTheEnd(loop, 9L)
        assertFalse(holds(loop, 9L))
        assertEquals(3, v.smartIndexed(9L, "m").size)
    }

    @Test
    fun aLockLetsGoBeforeStopReturns() {
        val v = AppVaults.create(fs)
        add(v, 2)
        val loop = loop(v, Fake(9L))
        loop.start()
        repeat(2) { queue.removeFirst()() }
        loop.start()
        loop.stop()
        assertFalse(loop.busy, "with a run going on and one asked for")
        v.close()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertFalse(loop.busy)
        assertEquals(listOf(true, false), told)
    }

    @Test
    fun aFailedSaveAFailedLoadAndBadFilesLetGo() {
        AppVaults.create(fs).use { add(it, 2) }
        val full = FailingFileSystem(fs)
        VaultStoreV2(full).unlock(AppVaults.pattern, AppVaults.hardware).use { v ->
            full.failWrites = true
            val saves = loop(v, Fake(9L))
            saves.start()
            heldToTheEnd(saves, 9L)
            assertFalse(holds(saves, 9L), "not saved")
            full.failWrites = false
            val loads = loop(v, Fake(9L) { throw ModelNotLoaded() })
            loads.start()
            heldToTheEnd(loads, 9L)
            assertFalse(holds(loads, 9L), "no model")
            val bad = loop(v, Fake(9L) { error("bad") })
            bad.start()
            heldToTheEnd(bad, 9L)
            assertFalse(holds(bad, 9L), "none could be read")
        }
    }

    @Test
    fun anExceptionWhilePlanningOrBetweenItemsLetsGo() = AppVaults.create(fs).use { v ->
        add(v, 2)
        var planning = true
        val model = object : Fake(9L) {
            override fun wants(item: ItemV2) = if (planning) error("planning") else true
        }
        val loop = loop(v, model)
        loop.start()
        assertTrue(loop.busy)
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertFalse(loop.busy)

        planning = false
        var broken = false
        val second = loop(v, Fake(9L), mayRun = { if (broken) error("asking the phone") else true })
        second.start()
        repeat(2) { queue.removeFirst()() }
        assertTrue(second.busy)
        broken = true
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertFalse(second.busy)
        // And it can start again after.
        broken = false
        second.start()
        heldToTheEnd(second, 9L)
        assertEquals(2, v.smartIndexed(9L, "m").size)
        assertFalse(second.busy)
    }
}
