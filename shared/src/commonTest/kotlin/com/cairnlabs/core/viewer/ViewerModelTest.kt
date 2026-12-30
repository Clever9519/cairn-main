package com.cairnlabs.core.viewer

import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P6.3: which photos the viewer keeps decoded, and when it lets them go. */
class ViewerModelTest {

    private fun item(n: Int, video: Boolean = false) = ItemV2(
        id = ObjectId.random { size -> Random(n).nextBytes(size) },
        thumbId = ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO,
        mimeType = if (video) "video/mp4" else "image/jpeg",
        plaintextSize = 100,
        createdAt = 0,
        addedAt = n.toLong(),
        width = 0,
        height = 0,
        durationMs = 0,
        albumIds = emptyList(),
        modifiedOnImport = false,
    )

    private class FakeLease(val id: ObjectId) : ThumbnailLease<String> {
        var closed = false
        override val value: String get() = "photo"
        override fun close() { closed = true }
    }

    private val leases = mutableListOf<FakeLease>()
    private val loads = mutableListOf<ObjectId>()
    private var result: (ItemV2) -> PhotoResult<String> = { item ->
        PhotoResult.Shown(FakeLease(item.id).also { leases += it })
    }
    private val pending = ArrayDeque<() -> Unit>()

    private var list = (1..6).map { item(it) }

    private fun model(start: Int, deferred: Boolean = false) = ViewerModel(
        items = { list },
        startIndex = start,
        photos = { item -> loads += item.id; result(item) },
        worker = { task -> if (deferred) pending.addLast(task) else task() },
        main = { it() },
    )

    private fun runPending() {
        while (pending.isNotEmpty()) pending.removeFirst()()
    }

    private fun open(): Set<ObjectId> = leases.filter { !it.closed }.map { it.id }.toSet()

    @Test
    fun thePhotoOnScreenAndOneEitherSideAreDecoded() {
        val m = model(2)
        m.show(2)
        assertEquals(setOf(list[1].id, list[2].id, list[3].id), open())
        assertIs<PageState.Shown<String>>(m.state(list[2]))
        assertEquals(PageState.Loading, m.state(list[5]), "far away: not loaded")
    }

    @Test
    fun theOneOnScreenIsLoadedFirst() {
        val m = model(2, deferred = true)
        m.show(2)
        runPending()
        assertEquals(list[2].id, loads.first())
    }

    @Test
    fun swipingLetsGoOfWhatFallsOutOfTheWindow() {
        val m = model(1)
        m.show(1)
        m.show(2)
        m.show(3)
        assertEquals(setOf(list[2].id, list[3].id, list[4].id), open())
        assertEquals(5, loads.size, "each photo decoded once: 0, 1, 2, then 3, then 4")
        assertEquals(PageState.Loading, m.state(list[0]))
    }

    @Test
    fun aPhotoThatArrivesAfterItLeftTheWindowIsLetGoAtOnce() {
        val m = model(0, deferred = true)
        m.show(0) // queues 0 and 1
        m.show(4) // 0 and 1 are no longer wanted
        runPending()
        assertEquals(setOf(list[3].id, list[4].id, list[5].id), open())
        assertTrue(leases.filter { it.id == list[0].id || it.id == list[1].id }.all { it.closed })
    }

    @Test
    fun videosAreNotDecodedHere() {
        list = listOf(item(1), item(2, video = true), item(3))
        val m = model(1)
        m.show(1)
        assertEquals(PageState.Video, m.state(list[1]))
        assertTrue(list[1].id !in loads)
        assertEquals(2, open().size)
    }

    @Test
    fun tooLargeAndFailedAreShownAsSuch() {
        result = { item -> if (item.id == list[0].id) PhotoResult.TooLarge else PhotoResult.Failed }
        val m = model(0)
        m.show(0)
        assertEquals(PageState.TooLarge, m.state(list[0]))
        assertEquals(PageState.Failed, m.state(list[1]))
    }

    @Test
    fun aLoaderThatThrowsCountsAsFailed() {
        result = { throw IllegalStateException("bad") }
        val m = model(0)
        m.show(0)
        assertEquals(PageState.Failed, m.state(list[0]))
    }

    /** Only in the backup: the page says so, and it is read again once its file has come. */
    @Test
    fun aPhotoOfTheBackupIsReadAgainOnceItIsHere() {
        val m = model(0, deferred = true)
        val gone = hashSetOf(list[0].id)
        result = { item -> if (item.id in gone) PhotoResult.Failed else PhotoResult.Shown(FakeLease(item.id).also { leases += it }) }
        m.away = { it.id in gone }
        m.show(0)
        runPending()
        assertEquals(PageState.Away, m.state(list[0]))
        assertIs<PageState.Shown<String>>(m.state(list[1]))
        gone.clear()
        m.again(list[0].id)
        assertEquals(PageState.Away, m.state(list[0]), "what it shows stays until then")
        runPending()
        assertIs<PageState.Shown<String>>(m.state(list[0]))
        loads.clear()
        m.again(list[0].id)
        m.again(list[5].id)
        runPending()
        assertTrue(loads.isEmpty(), "it shows already, and the other is on no page")
    }

    @Test
    fun aFileThatComesWhileItsPageIsBeingReadIsNotMissed() {
        val m = model(0, deferred = true)
        var there = false
        result = { item -> if (there) PhotoResult.Shown(FakeLease(item.id).also { leases += it }) else PhotoResult.Failed }
        m.show(0)
        pending.removeFirst().let { read -> m.again(list[0].id); read() }
        there = true
        runPending()
        assertIs<PageState.Shown<String>>(m.state(list[0]))
        m.dispose()
        m.again(list[0].id)
        assertTrue(leases.all { it.closed })
    }

    @Test
    fun afterADeleteTheNextItemTakesItsPlace() {
        val m = model(2)
        m.show(2)
        val deleted = list[2]
        list = list - deleted
        m.show(m.index)
        assertEquals(list[2], m.current, "the item after it")
        assertTrue(leases.first { it.id == deleted.id }.closed)
    }

    @Test
    fun deletingTheLastItemShowsTheOneBefore() {
        val m = model(5)
        m.show(5)
        list = list.dropLast(1)
        m.show(m.index)
        assertEquals(list.last(), m.current)
    }

    @Test
    fun anEmptyListLetsGoOfEverything() {
        val m = model(0)
        m.show(0)
        list = emptyList()
        m.show(0)
        assertNull(m.current)
        assertTrue(open().isEmpty())
    }

    @Test
    fun disposeLetsGoOfEverythingAndIgnoresLateArrivals() {
        val m = model(2, deferred = true)
        m.show(2)
        pending.removeFirst()()
        m.dispose()
        runPending()
        assertTrue(open().isEmpty())
    }
}
