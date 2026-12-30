package com.cairnlabs.core.smart.text

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Text reading on iPhone (2026-12-29): the pictures go into the few sizes Core ML takes with nothing changed and the rest
 * marked, only the picture's part comes back, and no copy of a picture or a line outlives its call.
 */
class RoomOcrModelsTest {
    /** Answers with what it was given (the first colour), and keeps the arrays to look at after the call. */
    private class Nets(val fail: Boolean = false) : TextNetworks {
        val seen = ArrayList<FloatArray>()
        val sizes = ArrayList<Pair<Int, Int>>()
        val copies = ArrayList<FloatArray>()
        var closed = false

        private fun take(room: FloatArray, h: Int, w: Int) {
            assertEquals(3 * h * w, room.size)
            seen += room
            copies += room.copyOf()
            sizes += h to w
            check(!fail) { "no" }
        }

        override fun find(room: FloatArray, height: Int, width: Int): FloatArray {
            take(room, height, width)
            return room.copyOf(height * width).also { seen += it }
        }

        override fun read(room: FloatArray, width: Int, steps: Int, index: IntArray, prob: FloatArray) {
            take(room, PageReader.REC_HEIGHT, width)
            for (t in 0 until steps) {
                index[t] = seen.size * 1000 + t
                prob[t] = room[t]
            }
        }

        override fun close() {
            closed = true
        }
    }

    private fun picture(count: Int, h: Int, w: Int) = FloatArray(count * 3 * h * w) { (it % 251) / 125f - 1f }

    @Test
    fun aPictureGoesTopLeftIntoTheNextSizeUpAndOnlyItsPartComesBack() {
        val nets = Nets()
        val input = picture(1, 704, 928)
        val before = input.copyOf()
        val out = RoomOcrModels(nets, listOf("a")).detect(input, 704, 928)
        assertEquals(listOf(960 to 960), nets.sizes)
        assertContentEquals(before.copyOf(704 * 928), out, "the first colour, row by row")
        assertContentEquals(before, input, "the caller's own array is the caller's to wipe")
        val room = nets.copies.single()
        for (c in 0 until 3) for (y in listOf(0, 703, 704, 959)) for (x in listOf(0, 927, 928, 959)) {
            val want = if (y < 704 && x < 928) before[(c * 704 + y) * 928 + x] else TextRooms.PAD
            assertEquals(want, room[(c * 960 + y) * 960 + x], "$c $y $x")
        }
        assertTrue(nets.seen.all { a -> a.all { it == 0f } }, "the room and the map are wiped")
    }

    @Test
    fun everySizeTheReaderAsksForHasARoom() {
        assertEquals(960 to 960, TextRooms.find(32, 960))
        assertEquals(1920 to 1440, TextRooms.find(1920, 1440))
        assertEquals(1440 to 1920, TextRooms.find(1088, 1920))
        assertEquals(1920 to 1440, TextRooms.find(992, 640))
        assertEquals(1920 to 1920, TextRooms.find(1920, 1472))
        assertFailsWith<IllegalArgumentException> { TextRooms.find(1952, 100) }
        assertEquals(listOf(320, 640, 640, 1280, 3200), listOf(320, 321, 640, 641, 1281).map(TextRooms::read))
        assertEquals(PageReader.REC_MAX_WIDTH, TextRooms.READ.last())
        assertEquals(PageReader.REC_MIN_WIDTH, TextRooms.READ.first())
        assertTrue(TextRooms.FIND.any { it.first >= PageReader.READ_SIDE && it.second >= PageReader.READ_SIDE })
        assertTrue(TextRooms.FIND.first().let { it.first >= PageReader.QUICK_SIDE && it.second >= PageReader.QUICK_SIDE })
        assertTrue(TextRooms.FIND.all { it.first % 32 == 0 && it.second % 32 == 0 })
        assertFailsWith<IllegalArgumentException> { TextRooms.read(3201) }
        // As Android's reader answers (checked against its file for each of these widths, tools/text_coreml_export.py).
        assertEquals(listOf(40, 40, 40, 40, 40, 41, 65, 400), listOf(320, 321, 322, 323, 324, 325, 523, 3200).map(TextRooms::steps))
    }

    @Test
    fun linesAreReadOneByOneAndEachGivesItsOwnPlaces() {
        val nets = Nets()
        val lines = picture(2, 48, 400)
        val out = RoomOcrModels(nets, listOf("a")).recognize(lines, 2, 400)
        assertEquals(listOf(48 to 640, 48 to 640), nets.sizes)
        assertEquals(50, out.steps)
        assertEquals(List(50) { 1000 + it } + List(50) { 2000 + it }, out.index.toList())
        assertEquals(lines[0], out.prob[0])
        assertEquals(lines[3 * 48 * 400], out.prob[50], "the second line's own first pixel")
        assertTrue(nets.copies.all { it[400] == TextRooms.PAD && it[399] != TextRooms.PAD })
        assertTrue(nets.seen.all { a -> a.all { it == 0f } })
    }

    @Test
    fun aFailureWipesTooAndIsPassedOn() {
        val nets = Nets(fail = true)
        assertFailsWith<IllegalStateException> { RoomOcrModels(nets, listOf("a")).detect(picture(1, 64, 64), 64, 64) }
        assertFailsWith<IllegalStateException> { RoomOcrModels(nets, listOf("a")).recognize(picture(1, 48, 320), 1, 320) }
        assertTrue(nets.seen.size == 2 && nets.seen.all { a -> a.all { it == 0f } })
    }

    @Test
    fun theBestClassIsTheFirstOfEqualsAsOnAndroid() {
        val index = IntArray(3) { -1 }
        val prob = FloatArray(3) { -1f }
        TextRooms.best(floatArrayOf(0.1f, 0.7f, 0.7f, 0.9f, 0f, 0f, 1f, 1f, 1f), 3, 2, index, prob)
        assertEquals(listOf(1, 0, -1), index.toList(), "only the places asked for")
        assertEquals(listOf(0.7f, 0.9f, -1f), prob.toList())
        assertFailsWith<IllegalArgumentException> { TextRooms.best(FloatArray(5), 3, 2, index, prob) }
    }

    @Test
    fun closingClosesTheNetworksAndTheCharactersAreTheModels() {
        val nets = Nets()
        val characters = listOf("a", "b")
        val models = RoomOcrModels(nets, characters)
        assertSame(characters, models.characters)
        models.close()
        assertTrue(nets.closed)
    }
}
