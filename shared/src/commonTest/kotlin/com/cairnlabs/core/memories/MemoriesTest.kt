package com.cairnlabs.core.memories

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.JournalDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoriesTest {
    private var next = 0

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        JournalDays.epochDay(year, month, day) * 86_400_000L + hour * 3_600_000L

    private fun item(
        createdAt: Long,
        type: Long = ItemV2.MEDIA_PHOTO,
        deletedAt: Long = 0,
        deleteAfter: Long = 0,
        source: Long = 0,
    ): ItemV2 {
        val n = ++next
        fun id(tag: Int) = ObjectId.of(ByteArray(16) { if (it == 0) tag.toByte() else (n shr ((it % 4) * 8)).toByte() })
        return ItemV2(
            id(1), id(2), type, "image/jpeg", 1, createdAt, addedAt = at(2026, 12, 1),
            deletedAt = deletedAt, deleteAfter = deleteAfter, source = source,
        )
    }

    private val now = at(2026, 12, 23)
    private fun of(items: List<ItemV2>, at: Long = now, offset: Int = 0) = Memories.of(items, at) { offset }
    private fun List<Memory>.onThisDay() = filter { it.kind == MemoryKind.ON_THIS_DAY }
    private fun List<Memory>.years() = filter { it.kind == MemoryKind.YEAR }

    @Test
    fun onThisDayIsOneMemoryForEachPastYearNewestFirst() {
        val items = listOf(item(at(2023, 12, 23)), item(at(2025, 12, 23)), item(at(2025, 12, 23, 9)))
        val memories = of(items)
        assertEquals(listOf(2025 to 2, 2023 to 1), memories.onThisDay().map { it.year to it.total })
    }

    @Test
    fun intruderPhotosAndScansAreNoMemories() {
        val day = at(2025, 12, 23)
        assertTrue(of(listOf(item(day, source = ItemV2.SOURCE_INBOX), item(day, source = ItemV2.SOURCE_SCANNER))).isEmpty())
        assertEquals(1, of(listOf(item(day, source = ItemV2.SOURCE_INBOX), item(day))).single().total)
    }

    @Test
    fun thisYearIsNeverAMemory() {
        assertTrue(of(List(6) { item(at(2026, 12, 23, it)) }).isEmpty())
    }

    @Test
    fun aThinDayWidensByThreeDaysAndNoMore() {
        val items = listOf(item(at(2025, 12, 23)), item(at(2025, 12, 20)), item(at(2025, 12, 26)), item(at(2025, 12, 19)))
        assertEquals(3, of(items).onThisDay().single().total)
    }

    @Test
    fun threeOnTheDayDoesNotWiden() {
        val items = List(3) { item(at(2025, 12, 23, it)) } + item(at(2025, 12, 22))
        assertEquals(3, of(items).onThisDay().single().total)
    }

    @Test
    fun theWindowCrossesNewYearIntoTheDayItRecalls() {
        val today = at(2027, 1, 1)
        // 30 December 2026 was two days ago: not a memory. 30 December 2025 recalls 1 January 2026.
        assertTrue(of(listOf(item(at(2026, 12, 30))), today).onThisDay().isEmpty())
        assertEquals(2026, of(listOf(item(at(2025, 12, 30))), today).onThisDay().single().year)
        // 2 January 2026 recalls 31 December 2025.
        assertEquals(2025, of(listOf(item(at(2026, 1, 2))), at(2026, 12, 31)).onThisDay().single().year)
    }

    @Test
    fun aLeapDayPhotoShowsAroundTheEndOfFebruary() {
        assertEquals(2024, of(listOf(item(at(2024, 2, 29))), at(2027, 2, 28)).onThisDay().single().year)
    }

    @Test
    fun aYearNeedsFive() {
        val four = List(4) { item(at(2024, 3, 1 + it)) }
        val five = List(5) { item(at(2023, 3, 1 + it)) }
        assertEquals(listOf(2023 to 5), of(four + five).years().map { it.year to it.total })
    }

    @Test
    fun aBigYearShowsTwentySpreadFromNewestToOldest() {
        val items = List(100) { item(at(2024, 1, 1) + it * 3_600_000L) }
        val memory = of(items).years().single()
        assertEquals(100, memory.total)
        assertEquals(Memories.HIGHLIGHTS, memory.highlights.size)
        assertEquals(items.last(), memory.highlights.first())
        assertEquals(items.first(), memory.highlights.last())
    }

    @Test
    fun onlyDatedPhotosAndVideosThatAreStillThereCount() {
        val kept = listOf(item(at(2025, 12, 23)), item(at(2025, 12, 23), ItemV2.MEDIA_VIDEO))
        val left = listOf(
            item(0),
            item(at(2025, 12, 23), ItemV2.MEDIA_NOTE),
            item(at(2025, 12, 23), ItemV2.MEDIA_FILE),
            item(at(2025, 12, 23), ItemV2.MEDIA_AUDIO),
            item(at(2025, 12, 23), deletedAt = at(2026, 1, 1)),
            item(at(2025, 12, 23), deleteAfter = at(2026, 1, 1)),
        )
        assertEquals(kept.toSet(), of(kept + left).onThisDay().single().highlights.toSet())
    }

    @Test
    fun theDayIsThePhonesDayNotUtcs() {
        // 22 December 20:00 UTC is 23 December at UTC+05:30.
        val items = listOf(item(at(2025, 12, 22, 20)))
        assertEquals(1, of(items, offset = 19_800_000).onThisDay().single().total)
    }

    @Test
    fun spreadKeepsShortListsWhole() {
        assertEquals(listOf(1, 2, 3), Memories.spread(listOf(1, 2, 3), 20))
    }
}
