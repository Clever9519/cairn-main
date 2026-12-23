package com.cairnlabs.core.history

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P17.5 (spec §23): the event's 16 bytes and the history item's bytes round-trip, and anything else is refused. */
class HistoryEventTest {

    private val wrong = HistoryEvent(HistoryKind.WRONG_GUESS, 1_763_700_000_123)
    private val unlock = HistoryEvent(HistoryKind.UNLOCK, 1_763_700_050_000)

    @Test
    fun anEventIsSixteenBytesVersionKindReservedAndTime() {
        val bytes = HistoryCodec.encodeEvent(wrong)
        assertEquals(16, bytes.size)
        assertEquals(1, bytes[0].toInt(), "version")
        assertEquals(1, bytes[1].toInt(), "kind: a wrong guess")
        for (i in 2 until 8) assertEquals(0, bytes[i].toInt(), "reserved is 0")
        var time = 0L
        for (i in 0 until 8) time = time or ((bytes[8 + i].toLong() and 0xFF) shl (8 * i))
        assertEquals(wrong.atMs, time, "u64 little-endian milliseconds")
        assertEquals(2, HistoryCodec.encodeEvent(unlock)[1].toInt(), "kind: an unlock")
        assertEquals(wrong, HistoryCodec.decodeEvent(bytes))
        assertEquals(unlock, HistoryCodec.decodeEvent(HistoryCodec.encodeEvent(unlock)))
    }

    @Test
    fun theReservedBytesAreCarriedAsTheyAreForTheIntruderPhotosLink() {
        val linked = HistoryEvent(HistoryKind.WRONG_GUESS, 5, reserved = 0xAB_CDEF_0123_45L)
        val bytes = HistoryCodec.encodeEvent(linked)
        assertEquals(linked, HistoryCodec.decodeEvent(bytes))
        assertEquals(linked, HistoryCodec.decodeHistory(HistoryCodec.encodeHistory(listOf(linked))).single())
        assertFailsWith<IllegalArgumentException> { HistoryEvent(HistoryKind.UNLOCK, 5, reserved = 1L shl 48) }
    }

    @Test
    fun anEventThatIsNotOneIsRefused() {
        val good = HistoryCodec.encodeEvent(wrong)
        assertNull(HistoryCodec.decodeEvent(good.copyOf(15)), "too short")
        assertNull(HistoryCodec.decodeEvent(good + 0), "too long")
        assertNull(HistoryCodec.decodeEvent(ByteArray(0)))
        for (version in listOf(0, 2, 255)) assertNull(HistoryCodec.decodeEvent(good.copyOf().also { it[0] = version.toByte() }), "version $version")
        for (kind in listOf(0, 3, 255)) assertNull(HistoryCodec.decodeEvent(good.copyOf().also { it[1] = kind.toByte() }), "kind $kind")
        assertNull(HistoryCodec.decodeEvent(good.copyOf().also { it[15] = 0x80.toByte() }), "a negative time")
        assertFailsWith<IllegalArgumentException> { HistoryEvent(HistoryKind.UNLOCK, -1) }
    }

    @Test
    fun aHistoryIsVersionCountThenEventsNewestFirst() {
        val bytes = HistoryCodec.encodeHistory(listOf(unlock, wrong))
        assertEquals(3 + 2 * 16, bytes.size)
        assertEquals(1, bytes[0].toInt(), "version")
        assertEquals(2, bytes[1].toInt())
        assertEquals(0, bytes[2].toInt(), "u16 little-endian count")
        assertEquals(listOf(unlock, wrong), HistoryCodec.decodeHistory(bytes), "stored as given (the merge puts them newest first)")
        assertContentEquals(byteArrayOf(1, 0, 0), HistoryCodec.encodeHistory(emptyList()))
        assertEquals(emptyList(), HistoryCodec.decodeHistory(HistoryCodec.encodeHistory(emptyList())))
    }

    @Test
    fun theHistoryKeepsTheLatestFiveHundred() {
        val many = (1..600).map { HistoryEvent(HistoryKind.WRONG_GUESS, it * 1_000L) }
        val bytes = HistoryCodec.encodeHistory(HistoryCodec.newestFirst(many))
        assertEquals(3 + 500 * 16, bytes.size)
        val read = HistoryCodec.decodeHistory(bytes)
        assertEquals(500, read.size)
        assertEquals(600_000L, read.first().atMs)
        assertEquals(101_000L, read.last().atMs, "the oldest hundred are gone")
        assertEquals(500, HistoryCodec.merge(many.take(500), many.drop(500)).size)
        assertEquals(600_000L, HistoryCodec.merge(many.take(500), many.drop(500)).first().atMs)
    }

    @Test
    fun aBadHistoryReadsAsEmpty() {
        val good = HistoryCodec.encodeHistory(listOf(wrong, unlock))
        assertEquals(emptyList(), HistoryCodec.decodeHistory(ByteArray(0)))
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good.copyOf(2)), "no count")
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good.copyOf(good.size - 1)), "a short last event")
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good + 0), "a byte too many")
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good.copyOf().also { it[0] = 2 }), "version")
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good.copyOf().also { it[1] = 3 }), "the count disagrees with the length")
        assertEquals(emptyList(), HistoryCodec.decodeHistory(good.copyOf().also { it[3 + 16 + 1] = 9 }), "one bad event spoils the whole")
        val over = ByteArray(3 + 501 * 16).also { it[0] = 1; it[1] = (501 and 0xFF).toByte(); it[2] = (501 ushr 8).toByte() }
        assertEquals(emptyList(), HistoryCodec.decodeHistory(over), "a count over 500")
    }

    @Test
    fun theMergeCountsTheSameEntryOnceNewestFirst() {
        val a = HistoryEvent(HistoryKind.WRONG_GUESS, 10)
        val b = HistoryEvent(HistoryKind.WRONG_GUESS, 20)
        val c = HistoryEvent(HistoryKind.UNLOCK, 30)
        val merged = HistoryCodec.merge(listOf(b, a), listOf(a, b, c))
        assertEquals(listOf(c, b, a), merged, "a merge run again after a crash adds nothing twice")
        assertTrue(HistoryCodec.merge(emptyList(), emptyList()).isEmpty())
    }

    /** Review M1: a wrong clock can misplace an entry but never push real ones out: only the tail of the held history is dropped. */
    @Test
    fun aMergeDropsOnlyTheTailOfWhatWasHeldWhateverTheNewEntriesTimes() {
        val held = (500 downTo 1).map { HistoryEvent(HistoryKind.WRONG_GUESS, it * 1_000L) }
        val ancient = HistoryEvent(HistoryKind.WRONG_GUESS, 0)
        val merged = HistoryCodec.merge(held, listOf(ancient))
        assertEquals(500, merged.size)
        assertEquals(ancient, merged.first(), "the new entry is first, the held ones follow in their stored order")
        assertEquals(held.first(), merged[1])
        assertEquals(held[498], merged.last(), "the oldest held entry went, not the new one")
        val twoNew = HistoryCodec.merge(held, listOf(HistoryEvent(HistoryKind.UNLOCK, 5), HistoryEvent(HistoryKind.WRONG_GUESS, 9)))
        assertEquals(listOf(9L, 5L), twoNew.take(2).map { it.atMs }, "newest first among themselves")
    }
}
