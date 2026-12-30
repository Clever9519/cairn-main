package com.cairnlabs.core.smart.text

import com.cairnlabs.core.scan.ScanArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Text in a photo taken sideways: which end a standing line starts at is found by reading, for the whole page, and its
 * lines come in the page's own order. The pages are drawn: a line is a bar, red where its text starts, its green its name.
 */
class SidewaysPageTest {
    @BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    /** A line of text at [x], [y] (its middle), [long] by [high] pixels, running [degrees] clockwise from "to the right". */
    private class Bar(val name: Int, val x: Int, val y: Int, val long: Int, val high: Int = 24, val degrees: Double = 0.0)

    private fun page(vararg bars: Bar, w: Int = 640, h: Int = 640): ScanArgb {
        val px = IntArray(w * h) { -1 }
        for (b in bars) {
            val ux = cos(b.degrees * PI / 180); val uy = sin(b.degrees * PI / 180)
            for (y in 0 until h) for (x in 0 until w) {
                val dx = x + 0.5 - b.x; val dy = y + 0.5 - b.y
                val a = dx * ux + dy * uy
                if (abs(a) > b.long / 2.0 || abs(-dx * uy + dy * ux) > b.high / 2.0) continue
                val color = if (a < -b.long / 4.0) 0xFF0000 else 0x0000FF
                px[y * w + x] = (0xFF shl 24) or color or ((b.name * 20) shl 8)
            }
        }
        return ScanArgb(px, w, h)
    }

    /**
     * Sees every bar, and reads its name: sure of it when the red end comes first, else less sure and wrong (its name in
     * capitals). It is surer of a line in [fooledBy] upside down.
     */
    private class Reader(private val fooledBy: Set<Int> = emptySet()) : OcrModels {
        var read = 0
        override val characters = ('a'..'i').map { it.toString() } + ('A'..'I').map { it.toString() }

        override fun detect(input: FloatArray, height: Int, width: Int): FloatArray {
            val plane = height * width
            // Paper is white: a bar's green is never above 180.
            return FloatArray(plane) { if (input[plane + it] < 0.6f) 0.9f else 0f }
        }

        override fun recognize(input: FloatArray, count: Int, width: Int): RecOutput {
            read += count
            val index = IntArray(count)
            val prob = FloatArray(count)
            val plane = PageReader.REC_HEIGHT * width
            for (n in 0 until count) {
                val at = n * 3 * plane + PageReader.REC_HEIGHT / 2 * width
                fun b(x: Int) = input[at + x]
                fun g(x: Int) = input[at + plane + x]
                fun r(x: Int) = input[at + 2 * plane + x]
                val bar = (0 until width).filter { x -> (b(x) > 0.95f && r(x) < -0.95f) || (r(x) > 0.95f && b(x) < -0.95f) }
                val rightWay = r(bar.first()) > 0f
                val name = ((g(bar[bar.size / 2]) + 1f) * 127.5f / 20f + 0.5f).toInt()
                index[n] = if (rightWay) name else name + 9
                prob[n] = if (rightWay != (name in fooledBy)) 0.95f else 0.7f
            }
            return RecOutput(1, index, prob)
        }
    }

    private fun read(img: ScanArgb, reader: Reader = Reader()) = PageReader(reader, TextFinder(maxSide = 640)).read(img)

    private fun List<ReadLine>.names() = joinToString("") { it.text.decodeToString() }

    /** Three rows, the second of two lines, as "abcd", on a page turned [turn] degrees clockwise, each line [tilts] off. */
    private fun turned(turn: Int, tilts: List<Double> = listOf(0.0, 0.0, 0.0, 0.0)): ScanArgb {
        val rows = listOf(Bar(1, 300, 120, 400), Bar(2, 170, 300, 200), Bar(3, 460, 300, 200), Bar(4, 280, 500, 360))
        return page(
            *rows.mapIndexed { i, b ->
                val (x, y) = when (turn) {
                    90 -> 640 - b.y to b.x
                    270 -> b.y to 640 - b.x
                    else -> b.x to b.y
                }
                Bar(b.name, x, y, b.long, b.high, turn + tilts[i])
            }.toTypedArray(),
        )
    }

    @Test
    fun anUprightPageIsReadOnceAsBefore() {
        for (tilts in listOf(listOf(0.0, 0.0, 0.0, 0.0), listOf(2.0, 2.0, 2.0, 2.0), listOf(-2.0, 1.0, -1.0, 2.0))) {
            val reader = Reader()
            assertEquals("abcd", read(turned(0, tilts), reader).names())
            assertEquals(4, reader.read, "each line once")
        }
    }

    @Test
    fun aLoneStandingMarkOnAnUprightPageCostsNothing() {
        // A "1" or an "l" stands, but is no sideways line.
        val reader = Reader()
        read(page(Bar(1, 300, 120, 400), Bar(2, 300, 300, 400), Bar(3, 580, 300, 40, high = 20, degrees = 90.0)), reader)
        assertEquals(3, reader.read)
    }

    @Test
    fun aPageOnEitherSideIsReadTheRightWayInItsOwnOrder() {
        for (turn in listOf(90, 270)) {
            val reader = Reader()
            val lines = read(turned(turn), reader)
            assertEquals("abcd", lines.names(), "$turn")
            assertEquals(8, reader.read, "each line both ways")
            // The corners start at the text's own top left and go clockwise.
            for (l in lines) {
                val c = l.corners
                assertTrue(if (turn == 90) c[3] > c[1] && c[6] < c[0] else c[3] < c[1] && c[6] > c[0], "$turn: ${c.toList()}")
            }
        }
    }

    @Test
    fun aSmallTiltEitherSideOfUprightChangesNothing() {
        for (turn in listOf(90, 270)) {
            for (tilts in listOf(listOf(1.0, 1.0, 1.0, 1.0), listOf(-1.0, -1.0, -1.0, -1.0), listOf(3.0, 3.0, 3.0, 3.0), listOf(-3.0, -3.0, -3.0, -3.0), listOf(0.5, -0.5, -1.0, 1.0))) {
                assertEquals("abcd", read(turned(turn, tilts)).names(), "$turn $tilts")
            }
        }
    }

    @Test
    fun theWholePageDecidesNotOneLine() {
        for (turn in listOf(90, 270)) assertEquals("abcd", read(turned(turn), Reader(fooledBy = setOf(2))).names(), "$turn")
    }

    @Test
    fun aShortSidewaysPageIsReadBothWaysToo() {
        for (turn in listOf(90.0, 270.0)) assertEquals("a", read(page(Bar(1, 300, 300, 50, degrees = turn))).names())
    }

    @Test
    fun onAMixedPageOnlyTheStandingLineIsReadTwice() {
        for (turn in listOf(90.0, 270.0)) {
            // Level lines, and one up the margin: the page is upright.
            val reader = Reader()
            val lines = read(page(Bar(1, 300, 120, 400), Bar(2, 300, 200, 400), Bar(3, 300, 500, 400), Bar(4, 590, 350, 260, degrees = turn)), reader)
            assertEquals(5, reader.read)
            assertEquals("abc", lines.names().replace("d", ""), "the level lines keep their order")
            assertTrue("d" in lines.names(), "and the margin is read the right way")
        }
        // A page on its side with one level line on it.
        val reader = Reader()
        val lines = read(page(Bar(1, 560, 300, 400, degrees = 90.0), Bar(2, 480, 300, 400, degrees = 91.0), Bar(3, 400, 300, 400, degrees = 89.0), Bar(4, 180, 560, 160)), reader)
        assertEquals("abcd", lines.names())
        assertEquals(7, reader.read)
    }

    @Test
    fun orderFollowsTheTurn() {
        fun line(name: String, vararg c: Int) = ReadLine(name.encodeToByteArray(), c, 90)
        val right = line("right", 60000, 5000, 60000, 30000, 57000, 30000, 57000, 5000)
        val left = line("left", 20000, 5000, 20000, 30000, 17000, 30000, 17000, 5000)
        val beside = line("beside", 60200, 35000, 60200, 60000, 57200, 60000, 57200, 35000)
        assertEquals(listOf("right", "beside", "left"), PageReader.readingOrder(listOf(left, beside, right), PageReader.PageTurn.DOWN).map { it.text.decodeToString() })
        val turned = listOf(left, beside, right).map { l -> ReadLine(l.text, IntArray(8) { l.corners[(it + 4) % 8] }, 90) }
        assertEquals(listOf("left", "beside", "right"), PageReader.readingOrder(turned, PageReader.PageTurn.UP).map { it.text.decodeToString() })
    }

    @Test
    fun aStopWipesAndGivesNothing() {
        var asked = 0
        assertTrue(PageReader(Reader(), TextFinder(maxSide = 640)).read(turned(90)) { ++asked < 4 }.isEmpty())
        assertEquals(4, asked, "between two batches of a page read both ways")
    }
}
