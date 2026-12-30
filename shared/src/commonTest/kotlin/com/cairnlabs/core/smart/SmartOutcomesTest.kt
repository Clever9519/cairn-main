package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.FeatureProgress
import com.cairnlabs.core.ui.ReadNow
import com.cairnlabs.core.ui.SmartRow
import com.cairnlabs.core.ui.SmartRowKind
import com.cairnlabs.core.ui.SmartText
import com.cairnlabs.core.ui.rowState
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the loop makes of each way a look can end (review 9.1, 9.4, 9.9 and F1 to F3, 2026-12-25), and what
 * [smartReadStates] says of it. The models' kinds are ones no switch belongs to.
 */
class SmartOutcomesTest {
    private val fs = MemoryFileSystem()
    private val queue = ArrayDeque<() -> Unit>()
    private var onScreen = true
    private val progress = ArrayList<SmartProgress>()

    /** What happened, in order: "9 look 50", "9 rest", "9 close". */
    private val log = ArrayList<String>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun drain() { while (true) (queue.removeFirstOrNull() ?: return)() }

    /** Each file's size is 50 and its number, oldest first: a model sees only the file. */
    private fun add(v: UnlockedVaultV2, n: Int, type: Long = ItemV2.MEDIA_PHOTO) = List(n) { i ->
        v.addItem(NewItemV2(type, "image/jpeg", createdAt = 1, addedAt = 1_000L + i), AppVaults.source(AppVaults.content(50 + i, i)), null)
    }

    private inner class Fake(
        override val kind: Long = 9L,
        val on: () -> Boolean = { true },
        val answer: (Int, () -> Boolean) -> SmartLook = { _, _ -> SmartLook.Found(byteArrayOf(7)) },
    ) : SmartModel {
        override val modelId = "m"
        val looked = ArrayList<Int>()
        val given = ArrayList<ByteArray>()
        override fun wants(item: ItemV2) = item.mediaType == ItemV2.MEDIA_PHOTO
        override fun isOn(vault: UnlockedVaultV2) = on()
        override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
            val n = (file.size - 50).toInt()
            looked += n
            log += "$kind look $n"
            return answer(n, keepGoing).also { if (it is SmartLook.Found) given += it.data }
        }
        override fun rest() { log += "$kind rest" }
        override fun close() { log += "$kind close" }
    }

    private fun loop(v: UnlockedVaultV2, vararg models: SmartModel) =
        SmartIndexer(v, models.toList(), { queue += it }, now = { 5_000L }, mayRun = { onScreen }, onProgress = { progress += it })

    private fun last(kind: Long = 9L) = progress.last { it.kind == kind }

    @Test
    fun failuresAndFilesNotHereAreCountedApartAndDoneIsOnlyResults() = AppVaults.create(fs).use { v ->
        val items = add(v, 6)
        fs.delete(v.paths.blob(items[2].id))
        val model = Fake { n, _ -> if (n == 4) SmartLook.Unreadable else if (n == 1) error("bad") else SmartLook.Found(byteArrayOf(7)) }
        val loop = loop(v, model)
        loop.start()
        drain()
        assertEquals(listOf(5, 4, 3, 1, 0), model.looked, "the one not here was never looked at")
        assertEquals(SmartProgress(9L, done = 3, total = 6, running = false, failed = 2, notHere = 1), last())
        assertEquals(0, last().left)
        assertTrue(progress.any { it.running })
        assertEquals(setOf(items[5].id, items[3].id, items[0].id), v.smartIndexed(9L, "m"))
        // The same counts when a run has nothing left to do, and nothing is tried twice in one unlock.
        loop.start()
        drain()
        assertEquals(5, model.looked.size)
        assertEquals(SmartProgress(9L, 3, 6, running = false, failed = 2, notHere = 1), last())
        assertEquals(
            listOf(SmartReadState.READ, SmartReadState.UNREADABLE, SmartReadState.NOT_HERE, SmartReadState.READ, SmartReadState.UNREADABLE, SmartReadState.READ),
            v.smartReadStates(items.map { it.id }, listOf(model), loop.tried).let { s -> items.map { s.getValue(it.id) } },
        )
        // The next unlock's loop knows nothing of them: tried once more.
        val next = Fake()
        loop(v, next).start()
        drain()
        assertEquals(listOf(4, 1), next.looked)
    }

    @Test
    fun resultsStayWhenOnlyTheFileIsGone() = AppVaults.create(fs).use { v ->
        val items = add(v, 2)
        val loop = loop(v, Fake())
        loop.start()
        drain()
        items.forEach { fs.delete(v.paths.blob(it.id)) }
        loop.start()
        drain()
        assertEquals(2, v.smartIndexed(9L, "m").size)
        assertEquals(SmartProgress(9L, 2, 2, running = false), last())
        assertEquals(setOf(SmartReadState.READ), v.smartReadStates(items.map { it.id }, listOf(Fake()), loop.tried).values.toSet())
    }

    @Test
    fun anOlderModelsResultStaysButIsNotCountedAsRead() = AppVaults.create(fs).use { v ->
        // §27.3 (2026-12-25): the current model is "m"; "old" had read both, and only the first one's file is here.
        val items = add(v, 2)
        v.addSmartEntries(9L, "old", items.map { SmartEntry(it.id, byteArrayOf(1)) })
        fs.delete(v.paths.blob(items[1].id))
        val model = Fake()
        val loop = loop(v, model)
        loop.start()
        drain()
        assertEquals(listOf(0), model.looked)
        assertEquals(SmartProgress(9L, done = 1, total = 2, running = false, notHere = 1), last())
        assertEquals(setOf(items[1].id), v.smartIndexed(9L, "old"), "it could not be made again")
        assertEquals(
            mapOf(items[0].id to SmartReadState.READ, items[1].id to SmartReadState.NOT_HERE),
            v.smartReadStates(items.map { it.id }, listOf(model), loop.tried),
        )
    }

    @Test
    fun aFileThatGoesDuringARunIsNotAFailure() = AppVaults.create(fs).use { v ->
        val items = add(v, 3)
        val model = Fake { n, _ ->
            if (n == 2) fs.delete(v.paths.blob(items[1].id))
            if (n == 0) { fs.delete(v.paths.blob(items[0].id)); SmartLook.Unreadable } else SmartLook.Found(byteArrayOf(7))
        }
        val loop = loop(v, model)
        loop.start()
        drain()
        assertEquals(listOf(2, 0), model.looked)
        assertEquals(SmartProgress(9L, 1, 3, running = false, notHere = 2), last())
    }

    @Test
    fun aModelThatWouldNotLoadStopsAloneAndIsAskedOnce() = AppVaults.create(fs).use { v ->
        val items = add(v, 3)
        var bad = true
        val a = Fake(9L) { _, _ -> if (bad) SmartLook.NoModel else SmartLook.Found(byteArrayOf(1)) }
        val b = Fake(10L)
        val loop = loop(v, a, b)
        loop.start()
        drain()
        assertEquals(listOf(2), a.looked, "one try, not one for each item")
        assertEquals(3, b.looked.size, "the other model went on")
        assertEquals(SmartProgress(9L, 0, 3, running = false, noModel = true), last(9L))
        assertEquals(3, last(9L).left, "unread, not failed")
        assertEquals(SmartProgress(10L, 3, 3, running = false), last(10L))
        assertEquals(setOf(SmartReadState.NO_MODEL), v.smartReadStates(items.map { it.id }, listOf(a, b), loop.tried).values.toSet())
        loop.start()
        drain()
        assertEquals(1, a.looked.size, "not again in this unlock")
        // Its files came again: once more, and the model forgets its own failed load first.
        bad = false
        log.clear()
        loop.modelCameBack(10L)
        drain()
        assertEquals(1, a.looked.size)
        assertFalse("10 close" in log, "nothing for a model that had not failed")
        loop.modelCameBack(9L)
        drain()
        assertTrue(log.indexOf("9 close") in 0 until log.indexOf("9 look 2"))
        assertEquals(SmartProgress(9L, 3, 3, running = false), last(9L))
    }

    @Test
    fun aLoadThatThrowsWhileLookingIsTheModelsFault() = AppVaults.create(fs).use { v ->
        add(v, 3)
        val model = Fake { n, _ -> if (n == 1) throw ModelNotLoaded() else SmartLook.Found(byteArrayOf(1)) }
        loop(v, model).start()
        drain()
        assertEquals(listOf(2, 1), model.looked)
        assertEquals(1, v.smartIndexed(9L, "m").size, "what was found before it is kept")
        assertEquals(SmartProgress(9L, 1, 3, running = false, noModel = true), last())
    }

    @Test
    fun aPauseDuringAnItemKeepsAFinishedResultAndWhatWaits() {
        val v = AppVaults.create(fs)
        val items = add(v, 4)
        // The third item is finished although the screen went off while it was read.
        val model = Fake { n, _ -> if (n == 1) onScreen = false; SmartLook.Found(byteArrayOf(7)) }
        loop(v, model).start()
        drain()
        assertEquals(listOf(3, 2, 1), model.looked)
        assertEquals(setOf(items[3].id, items[2].id, items[1].id), v.smartIndexed(9L, "m"))
        assertEquals(SmartProgress(9L, 3, 4, running = false), last())
        v.close()
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { assertEquals(3, it.smartIndexed(9L, "m").size, "saved, not only counted") }
    }

    @Test
    fun anItemStoppedByAPauseIsNeitherReadNorFailed() = AppVaults.create(fs).use { v ->
        add(v, 2)
        val model = Fake { n, keepGoing ->
            if (n == 0 && onScreen) onScreen = false
            if (keepGoing()) SmartLook.Found(byteArrayOf(7)) else SmartLook.Stopped
        }
        val loop = loop(v, model)
        loop.start()
        drain()
        assertEquals(SmartProgress(9L, 1, 2, running = false), last())
        onScreen = true
        // The same loop reads it after the pause.
        loop.start()
        queue.removeFirst()()
        assertEquals(1, last().left)
        assertTrue(last().running)
        drain()
        assertFalse(loop.tried.isUnreadable(9L, v.manifest.items.minBy { it.addedAt }.id))
    }

    @Test
    fun aLockDuringAnItemSavesNothing() {
        val v = AppVaults.create(fs)
        add(v, 4)
        lateinit var loop: SmartIndexer
        val model = Fake { n, _ -> if (n == 1) { loop.stop(); v.close() }; SmartLook.Found(byteArrayOf(7)) }
        loop = loop(v, model)
        loop.start()
        drain()
        assertEquals(listOf(3, 2, 1), model.looked)
        assertTrue(model.given.all { it.single() == 0.toByte() }, "every result wiped, the last one too")
        assertTrue("9 close" in log)
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { assertTrue(it.smartIndexed(9L, "m").isEmpty()) }
    }

    @Test
    fun eachModelRestsBeforeTheNextOneStarts() = AppVaults.create(fs).use { v ->
        add(v, 2)
        loop(v, Fake(9L), Fake(10L)).start()
        drain()
        assertEquals(listOf("9 look 1", "9 look 0", "9 rest", "10 look 1", "10 look 0", "10 rest"), log.take(6))
        assertFalse("9 close" in log || "10 close" in log)
    }

    @Test
    fun aFeatureTurnedBackOnIsReadyDuringALongRunOnlyWithNothingLeftForIt() = AppVaults.create(fs).use { v ->
        add(v, 2)
        var on = true
        var midway: () -> Unit = {}
        val text = Fake(9L, on = { on })
        val slow = Fake(10L) { _, _ -> midway(); SmartLook.Found(byteArrayOf(7)) }
        val loop = loop(v, text, slow)
        fun line(p: SmartProgress?) = rowState(SmartRow(SmartRowKind.TEXT, on = true, progress = p, saved = 2), null, reading = loop.busy).line
        val lines = ArrayList<String>()
        // What the row says while the worker is busy with the other feature's item, so no new run can be planned.
        midway = {
            on = false
            assertEquals(emptyList(), loop.finished(setOf(9L)), "off: nothing is said of it")
            on = true
            loop.start()
            lines += line(loop.finished(setOf(9L)).singleOrNull())
            assertEquals(emptyList(), loop.finished(setOf(10L)), "still reading")
            // The page is told only of what it asked for.
            assertEquals(emptyList(), loop.finished(emptySet()))
            if (lines.size == 1) add(v, 1)
        }
        loop.start()
        drain()
        assertEquals(SmartRowKind.TEXT.examples, lines[0])
        assertEquals("Waiting to be read", lines[1], "a photo came meanwhile: the saved count alone cannot tell")
        assertEquals(SmartRowKind.TEXT.examples, line(last()))
        loop.stop()
        assertEquals(emptyList(), loop.finished(setOf(9L)))
    }

    @Test
    fun aModelsOwnOrderIsKept() = AppVaults.create(fs).use { v ->
        add(v, 3)
        val oldestFirst = object : SmartModel by Fake(9L) {
            override fun inOrder(items: List<ItemV2>) = items.reversed()
        }
        loop(v, oldestFirst, Fake(10L)).start()
        drain()
        assertEquals(listOf("9 look 0", "9 look 1", "9 look 2", "9 rest", "10 look 2"), log.take(5))
    }

    /** F3: the vault must not stay open for results that cannot be saved, and the page must not say it is ready. */
    @Test
    fun aFailedSaveLetsGoOfReadNowAndCountsNothing() {
        AppVaults.create(fs).use { add(it, 3) }
        val full = FailingFileSystem(fs)
        VaultStoreV2(full).unlock(AppVaults.pattern, AppVaults.hardware).use { v ->
            fun shown() = listOf(FeatureProgress("Text in photos", last()))
            fun row() = rowState(SmartRow(SmartRowKind.TEXT, on = true, progress = last()), null, reading = false)
            full.failWrites = true
            val model = Fake()
            val loop = loop(v, model)
            loop.start()
            queue.removeFirst()()
            assertTrue(ReadNow.holds(shown(), loop.busy, null), "while it reads")
            drain()
            assertEquals(SmartProgress(9L, 0, 3, running = false, notSaved = true), last())
            assertFalse(ReadNow.holds(shown(), loop.busy, null))
            assertEquals(SmartText.NOT_SAVED, row().line, "never says all is read")
            assertTrue(model.given.all { it.single() == 0.toByte() })
            // Room again, and something starts the loop: it holds again, then all is read.
            full.failWrites = false
            loop.start()
            queue.removeFirst()()
            assertTrue(ReadNow.holds(shown(), loop.busy, null))
            assertFalse(last().notSaved, "a new run starts clean")
            drain()
            assertFalse(ReadNow.holds(shown(), loop.busy, null))
            assertEquals(SmartRowKind.TEXT.examples, row().line)
        }
    }

    @Test
    fun readStatesAskOnlyFeaturesThatAreOnAndReadThatKind() = AppVaults.create(fs).use { v ->
        val photos = add(v, 2)
        val sound = add(v, 1, ItemV2.MEDIA_AUDIO).single()
        val ids = (photos + sound).map { it.id }
        val tried = SmartTried()
        assertEquals(setOf(SmartReadState.READ), v.smartReadStates(ids, listOf(Fake(on = { false })), tried).values.toSet(), "off is not asked about")
        val states = v.smartReadStates(ids, listOf(Fake()), tried)
        assertEquals(listOf(SmartReadState.WAITING, SmartReadState.WAITING, SmartReadState.READ), ids.map { states.getValue(it) })
        // On, its model not downloaded: the file is still needed.
        assertEquals(SmartReadState.WAITING, v.smartReadStates(ids, listOf(NeedsModels(Fake()) { false }), tried).getValue(photos[0].id))
        // One feature could not read it, another has not looked: waiting. Its model would not load: no model.
        tried.unreadable(9L, photos[0].id)
        assertEquals(SmartReadState.WAITING, v.smartReadStates(ids, listOf(Fake(9L), Fake(10L)), tried).getValue(photos[0].id))
        tried.notLoaded(10L)
        assertEquals(SmartReadState.NO_MODEL, v.smartReadStates(ids, listOf(Fake(9L), Fake(10L)), tried).getValue(photos[0].id))
        assertEquals(SmartReadState.UNREADABLE, v.smartReadStates(ids, listOf(Fake(9L)), tried).getValue(photos[0].id))
        // An id that is not in the vault has no answer, and only what is asked is answered.
        v.deleteForGood(sound.id)
        assertEquals(setOf(photos[1].id), v.smartReadStates(listOf(photos[1].id, sound.id), listOf(Fake()), tried).keys)
        assertNull(v.smartReadStates(emptyList(), listOf(Fake()), tried)[photos[0].id])
    }
}
