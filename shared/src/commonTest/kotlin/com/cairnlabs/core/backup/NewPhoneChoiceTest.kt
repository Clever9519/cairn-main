package com.cairnlabs.core.backup

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/DESIGN_CLOUD_2.md, part C, "The choice": the sizes, what fits and what is chosen at first. Round numbers for the files, so that the sums can be read. */
class NewPhoneChoiceTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_765_000_000_000L

    private fun item(kind: WhatKind?, daysAgo: Int, file: Long, preview: Long = 10) = BackupContents.Item(kind, now - daysAgo * day, file, preview)

    private val contents = BackupContents(
        listOf(
            item(WhatKind.PHOTOS, 5, 100),
            item(WhatKind.VIDEOS, 20, 1_000),
            item(WhatKind.PHOTOS, 60, 200),
            item(WhatKind.RECORDINGS, 80, 50),
            item(WhatKind.FILES, 300, 400),
            item(WhatKind.PHOTOS, 900, 800, preview = 0),
            item(null, 700, 7),
        ),
    )

    private fun choice(free: Long, total: Long = 10_000, of: BackupContents = contents) = NewPhoneChoice(of, free, total, now)

    /** Owner 2026-12-27: everything stays in the encrypted cloud unless the owner says otherwise. */
    @Test
    fun nothingComesAtFirstAndTheNewestStandsReady() {
        val c = choice(free = 9_000)
        assertEquals(WhatChoice.NOTHING, c.choice)
        assertEquals(emptySet(), c.kinds)
        assertEquals(WhatState.NO_KIND, c.state)
        assertEquals(WhatSize(0, 0), c.files)
        assertEquals(c.previewsAndNotes.bytes, c.bytes)
        assertEquals(c.lastThreeMonths, c.period, "stands ready")
        for (kind in WhatKind.entries) assertFalse(c.chosen().has(kind, now), "nothing comes, not even of today")

        c.choose(WhatChoice.NEWEST)
        assertEquals(WhatKind.entries.toSet(), c.kinds)
        assertEquals(c.lastThreeMonths to WhatState.FITS, c.period to c.state)
        c.tick(WhatKind.VIDEOS, false)
        c.choose(c.lastYear)
        // Another choice and back: what was picked under it still stands.
        c.choose(WhatChoice.EVERYTHING)
        assertEquals(WhatPeriod.Everything to c.everything.bytes, c.period to c.bytes)
        c.choose(WhatChoice.NOTHING)
        assertEquals(WhatState.NO_KIND to 67L, c.state to c.bytes)
        assertFalse(c.chosen().has(WhatKind.PHOTOS, now))
        c.choose(WhatChoice.NEWEST)
        assertEquals(c.lastYear to WhatKind.entries.toSet() - WhatKind.VIDEOS, c.period to c.kinds)
    }

    @Test
    fun everythingIsGreyWhenItDoesNotFitAndTheRoomIsSaid() {
        val c = choice(free = 2_417)
        assertTrue(c.canChoose(WhatChoice.NOTHING) && c.canChoose(WhatChoice.NEWEST))
        assertFalse(c.canChoose(WhatChoice.EVERYTHING))
        assertEquals(1_350L, c.room, "a tenth stays free, and the previews come in any case")
        assertTrue(choice(9_000).canChoose(WhatChoice.EVERYTHING))
        assertEquals(0L, choice(5).room)
        assertEquals(WhatState.DOES_NOT_FIT, choice(5).state, "not even the previews")
    }

    @Test
    fun sizesFollowTheChoices() {
        val c = choice(free = 9_000)
        c.choose(WhatChoice.NEWEST)
        assertEquals(WhatSize(7, 6 * 10 + 7), c.previewsAndNotes)
        assertEquals(WhatSize(6, 67 + 2_550), c.everything)
        assertEquals(c.lastThreeMonths, c.period, "ready at first")
        assertEquals(WhatKind.entries.toSet(), c.kinds)
        assertEquals(WhatSize(4, 1_350), c.files)
        assertEquals(67L + 1_350, c.bytes)
        assertEquals(9_000L - 67 - 1_350, c.freeAfter)
        assertEquals(1_000L, c.staysFree)
        assertEquals(listOf(WhatSize(2, 300), WhatSize(1, 1_000), WhatSize(1, 50), WhatSize(0, 0)), WhatKind.entries.map(c::ofKind))
        assertEquals(now - 900 * day, c.oldest)
        assertEquals(now - 5 * day, c.newest)

        c.tick(WhatKind.VIDEOS, false)
        assertEquals(WhatSize(3, 350), c.files)
        assertEquals(WhatSize(1, 1_000), c.ofKind(WhatKind.VIDEOS), "what it would add")
        c.choose(c.lastMonth)
        assertEquals(WhatSize(1, 100), c.files)
        c.choose(c.lastYear)
        assertEquals(WhatSize(4, 750), c.files)
        c.choose(WhatPeriod.Between(now - 301 * day, now - 60 * day))
        assertEquals(WhatSize(3, 650), c.files)
        assertTrue(c.chosen().has(WhatKind.PHOTOS, now - 60 * day), "both ends are in it")
        assertFalse(c.chosen().has(WhatKind.VIDEOS, now - 60 * day))
        // Everything is everything, whatever is ticked.
        c.choose(WhatPeriod.Everything)
        assertEquals(c.everything.bytes, c.bytes)
        assertEquals(WhatState.FITS, c.state)
    }

    @Test
    fun tenPercentStaysFree() {
        // 67 + 1,350 bytes and a tenth of 10,000: to the byte.
        fun newest(free: Long) = choice(free).also { it.choose(WhatChoice.NEWEST) }
        assertEquals(newest(2_417).let { it.lastThreeMonths to WhatState.FITS }, newest(2_417).let { it.period to it.state })
        val less = newest(2_416)
        assertEquals(less.lastMonth, less.period, "the first that fits")
        assertFalse(less.fits(less.lastThreeMonths) || less.fits(less.lastYear) || less.fits(WhatPeriod.Everything))
        less.choose(less.lastThreeMonths)
        assertEquals(WhatState.DOES_NOT_FIT, less.state)
        less.tick(WhatKind.VIDEOS, false)
        assertEquals(WhatState.FITS, less.state, "without the videos it does")

        val little = newest(1_067)
        assertTrue(little.previewsFit && little.onlyPreviewsFit)
        assertEquals(emptySet(), little.kinds)
        assertEquals(WhatState.NO_KIND, little.state)
        assertEquals(67L, little.bytes)

        val none = choice(1_066)
        assertFalse(none.previewsFit || none.onlyPreviewsFit)
        assertEquals(1_067L, none.neededForAnything)
        // Of a size that is no multiple of ten a little more stays free, not less.
        assertEquals(1_001L, PhoneRoom.staysFree(10_001))
        assertTrue(PhoneRoom.fits(Long.MAX_VALUE, Long.MAX_VALUE, 1L shl 40))
    }

    @Test
    fun nothingToChoose() {
        val empty = choice(free = 0, of = BackupContents(emptyList()))
        assertEquals(WhatState.EMPTY_BACKUP, empty.state)
        assertNull(empty.oldest)
        assertNull(empty.newest)
        val old = choice(9_000)
        old.choose(WhatPeriod.Between(now - 2_000 * day, now - 1_000 * day))
        assertEquals(WhatState.NOTHING_IN_THESE_DATES, old.state)
        for (kind in WhatKind.entries) old.tick(kind, false)
        assertEquals(WhatState.NO_KIND, old.state)
        assertEquals(67L, old.bytes)
    }

    @Test
    fun photosGoByWhenTheyWereTakenAndTheRestByWhenTheyWereAdded() {
        fun item(kind: Long, taken: Long, added: Long) = ItemV2(
            id = ObjectId.of(ByteArray(16) { 1 }), thumbId = ObjectId.of(ByteArray(16) { 2 }), mediaType = kind, mimeType = "a/b",
            plaintextSize = 1, createdAt = taken, addedAt = added,
        )
        assertEquals(5L, dateForChoice(item(ItemV2.MEDIA_PHOTO, 5, 9)))
        assertEquals(5L, dateForChoice(item(ItemV2.MEDIA_VIDEO, 5, 9)))
        assertEquals(9L, dateForChoice(item(ItemV2.MEDIA_PHOTO, 0, 9)), "not known")
        assertEquals(9L, dateForChoice(item(ItemV2.MEDIA_FILE, 5, 9)))
        assertEquals(9L, dateForChoice(item(ItemV2.MEDIA_AUDIO, 5, 9)))
        assertNull(WhatKind.of(item(ItemV2.MEDIA_NOTE, 5, 9)))
        assertEquals(WhatKind.FILES, WhatKind.of(item(99, 5, 9)))
    }
}
