package com.cairnlabs.core.smart.text

import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.scan.ScanArgb
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Private gallery 2b: words read from pictures, kept as bytes, searched as bytes. */
class TextSearchTest {
    @kotlin.test.BeforeTest
    fun setUp() = com.cairnlabs.core.crypto.VaultCrypto.initialize()

    @AfterTest
    fun reset() {
        ItemSearch.pictureWords = null
    }

    private fun line(text: String, confidence: Int = 90) =
        ReadLine(text.encodeToByteArray(), intArrayOf(0, 0, 65535, 0, 65535, 1000, 0, 1000), confidence)

    private fun id(n: Int) = ObjectId.of(ByteArray(16) { n.toByte() })

    private fun fold(s: String) = TextFold.fold(s.encodeToByteArray()).decodeToString()

    @Test
    fun foldingLowersEveryCharacterAndDropsCommasInNumbers() {
        assertEquals("invoice 2316 total", fold("INVOICE 2,316 Total"))
        assertEquals("a, b", fold("A, B"), "a comma between words stays")
        assertEquals("1,a", fold("1,A"), "and after a digit but before a letter")
        assertEquals("café ₹500 ÉTÉ".lowercase(), fold("CAFÉ ₹500 ÉTÉ"))
        assertEquals("straße", fold("STRAßE"))
    }

    @Test
    fun foldingKeepsBrokenBytesAsTheyAre() {
        val broken = byteArrayOf(0x41, 0xC3.toByte(), 0x42, 0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte())
        val folded = TextFold.fold(broken)
        assertEquals(0x61, folded[0].toInt())
        assertEquals(broken.size, folded.size)
    }

    @Test
    fun containsFindsAWordInsideALine() {
        val hay = TextFold.fold("Boarding gate 42".encodeToByteArray())
        assertTrue(TextFold.contains(hay, TextFold.fold("GATE".encodeToByteArray())))
        assertTrue(TextFold.contains(hay, ByteArray(0)))
        assertFalse(TextFold.contains(hay, TextFold.fold("seat".encodeToByteArray())))
    }

    @Test
    fun dataRoundTripsAndKeepsReadingOrder() {
        val data = TextData.encode(listOf(line("Total 500"), line("Thank you", 60)))
        val back = TextData.decode(data)
        assertEquals(listOf("Total 500", "Thank you"), back.map { it.text.decodeToString() })
        assertEquals(listOf(90, 60), back.map { it.confidence })
        assertContentEquals(intArrayOf(0, 0, 65535, 0, 65535, 1000, 0, 1000), back[0].corners)
    }

    @Test
    fun noLinesIsEmptyData() {
        assertEquals(0, TextData.encode(emptyList()).size)
        assertTrue(TextData.decode(ByteArray(0)).isEmpty())
    }

    @Test
    fun dataStaysUnderTheEntryLimitWithWholeLines() {
        val long = "x".repeat(1000)
        val data = TextData.encode(List(200) { line(long) })
        assertTrue(data.size <= SmartShardCodec.MAX_ENTRY_BYTES, "${data.size}")
        assertTrue(TextData.decode(data).all { it.text.size == 1000 }, "no line is cut")
    }

    @Test
    fun aReaderDropsBadLinesAndUnparsableData() {
        assertTrue(TextData.decode(byteArrayOf(0x0A, 0x7F, 0x01)).isEmpty())
        val bad = TextData.encode(listOf(ReadLine("ok".encodeToByteArray(), intArrayOf(1, 2, 3), 50), line("fine")))
        assertEquals(listOf("fine"), TextData.decode(bad).map { it.text.decodeToString() })
    }

    @Test
    fun pictureWordsMatchPerLineAndWipeAtTheLock() {
        val a = id(1)
        val words = PictureWords()
        val data = TextData.encode(listOf(line("Boarding pass"), line("Gate 42")))
        words.load(mapOf(a to data))
        assertTrue(words.has(a, TextFold.fold("gate".encodeToByteArray())))
        assertFalse(words.has(a, TextFold.fold("pass gate".encodeToByteArray())), "never across two lines")
        words.wipe()
        assertTrue(words.isEmpty)
        assertFalse(words.has(a, TextFold.fold("gate".encodeToByteArray())))
    }

    @Test
    fun wordsOfAnItemThatLeftAreWipedAtOnce() {
        val a = id(1); val b = id(2)
        val words = PictureWords()
        words.load(mapOf(a to TextData.encode(listOf(line("Gate 42"))), b to TextData.encode(listOf(line("Seat 9")))))
        words.retain(setOf(b))
        assertFalse(words.has(a, TextFold.fold("gate".encodeToByteArray())))
        assertTrue(words.has(b, TextFold.fold("seat".encodeToByteArray())))
    }

    @Test
    fun searchFindsAPhotoByTheWordsInIt() {
        val photo = ItemV2(id(3), id(4), ItemV2.MEDIA_PHOTO, "image/jpeg", 5, 6, 7)
        val words = PictureWords()
        words.load(mapOf(photo.id to TextData.encode(listOf(line("INVOICE 2,316")))))
        assertFalse(ItemSearch.matches(photo, listOf("invoice")))
        ItemSearch.pictureWords = words
        assertTrue(ItemSearch.matches(photo, listOf("invoice", "2316")))
        assertFalse(ItemSearch.matches(photo, listOf("invoice", "receipt")), "every word must be somewhere")
    }

    @Test
    fun theReaderFindsLinesAndKeepsWhatItIsSureOf() {
        val models = FakeModels()
        val img = ScanArgb(IntArray(200 * 100) { 0xFFFFFFFF.toInt() }, 200, 100)
        val lines = PageReader(models, TextFinder(maxSide = 256)).read(img)
        assertEquals(listOf("ab"), lines.map { it.text.decodeToString() })
        assertEquals(90, lines.single().confidence)
        assertTrue(lines.single().corners.all { it in 0..65535 })
    }

    @Test
    fun theReaderStopsWhenToldTo() {
        val img = ScanArgb(IntArray(200 * 100) { -1 }, 200, 100)
        assertTrue(PageReader(FakeModels(), TextFinder(maxSide = 256)).read(img) { false }.isEmpty())
    }

    @Test
    fun aPictureWhereTheQuickLookFindsNothingIsNotReadInFull() {
        // A large picture: first a look at QUICK_SIDE, then the full one only if it found a line.
        val img = ScanArgb(IntArray(2400 * 1200) { -1 }, 2400, 1200)
        val blank = Counting(sees = false)
        assertTrue(PageReader(blank).read(img).isEmpty())
        assertEquals(listOf(PageReader.QUICK_SIDE), blank.sides, "one quick look, no full one, nothing read")
        assertEquals(0, blank.reads)

        val text = Counting(sees = true)
        assertEquals(listOf("ab"), PageReader(text).read(img).map { it.text.decodeToString() })
        assertEquals(listOf(PageReader.QUICK_SIDE, PageReader.READ_SIDE), text.sides, "the quick look, then the full one")

        // A small picture gets the full look only.
        val small = Counting(sees = true)
        PageReader(small).read(ScanArgb(IntArray(800 * 400) { -1 }, 800, 400))
        assertEquals(1, small.sides.size)
    }

    /** Records the longest side of every look; sees a line or not. */
    private class Counting(private val sees: Boolean) : OcrModels {
        val sides = mutableListOf<Int>()
        var reads = 0
        override val characters = listOf("a", "b")
        override fun detect(input: FloatArray, height: Int, width: Int): FloatArray {
            sides += maxOf(height, width)
            return FloatArray(height * width) { i ->
                val y = i / width; val x = i % width
                if (sees && y in height / 3 until 2 * height / 3 && x in width / 8 until 7 * width / 8) 0.9f else 0f
            }
        }
        override fun recognize(input: FloatArray, count: Int, width: Int): RecOutput {
            reads++
            return RecOutput(steps = 4, index = IntArray(count * 4) { intArrayOf(1, 0, 2, 0)[it % 4] }, prob = FloatArray(count * 4) { 0.9f })
        }
    }

    @Test
    fun ctcMergesRepeatsAndDropsBlanksIntoBytes() {
        val reader = PageReader(FakeModels())
        val out = RecOutput(steps = 6, index = intArrayOf(1, 1, 0, 1, 2, 0), prob = FloatArray(6) { 0.5f })
        val (text, score) = reader.decode(out, 0)
        assertEquals("aab", text.decodeToString())
        assertEquals(0.5f, score)
    }

    @Test
    fun trimmingAndOrder() {
        assertEquals("ab", PageReader.trim("  ab ".encodeToByteArray()).decodeToString())
        val top = ReadLine("top".encodeToByteArray(), intArrayOf(100, 100, 900, 100, 900, 300, 100, 300), 90)
        val right = ReadLine("right".encodeToByteArray(), intArrayOf(5000, 120, 9000, 120, 9000, 320, 5000, 320), 90)
        val low = ReadLine("low".encodeToByteArray(), intArrayOf(100, 5000, 900, 5000, 900, 5200, 100, 5200), 90)
        assertEquals(listOf("top", "right", "low"), PageReader.readingOrder(listOf(low, right, top)).map { it.text.decodeToString() })
    }

    /** A detector that sees one line across the middle, and a reader that reads "ab" there, sure at 0.9. */
    private class FakeModels : OcrModels {
        override val characters = listOf("a", "b")
        override fun detect(input: FloatArray, height: Int, width: Int) = FloatArray(height * width) { i ->
            val y = i / width; val x = i % width
            if (y in height / 3 until 2 * height / 3 && x in width / 8 until 7 * width / 8) 0.9f else 0f
        }
        override fun recognize(input: FloatArray, count: Int, width: Int) =
            RecOutput(steps = 4, index = IntArray(count * 4) { intArrayOf(1, 0, 2, 0)[it % 4] }, prob = FloatArray(count * 4) { 0.9f })
    }
}
