package com.cairnlabs.core.smart.colour

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.text.DocumentKinds
import com.cairnlabs.core.smart.text.PictureWords
import com.cairnlabs.core.smart.text.ReadLine
import com.cairnlabs.core.smart.text.TextData
import com.cairnlabs.core.smart.text.TextFold
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Colours (§27.2.2) and document kinds from the words read (Owner 2026-12-24: colours and ID cards). */
class ColoursTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun name(r: Int, g: Int, b: Int) = Colours.NAMES[Colours.classify(argb(r, g, b))]
    private fun fold(s: String) = TextFold.fold(s.encodeToByteArray())
    private fun id(b: Int) = ObjectId.of(ByteArray(16) { b.toByte() })

    @Test
    fun pixelsGetTheirNames() {
        assertEquals("red", name(220, 30, 30))
        assertEquals("orange", name(250, 140, 20))
        assertEquals("yellow", name(240, 220, 40))
        assertEquals("green", name(40, 170, 60))
        assertEquals("blue", name(30, 80, 220))
        assertEquals("blue", name(80, 200, 230), "sky and teal count as blue")
        assertEquals("purple", name(130, 40, 200))
        assertEquals("pink", name(240, 100, 180))
        assertEquals("brown", name(120, 70, 30))
        assertEquals("black", name(10, 10, 12))
        assertEquals("white", name(245, 245, 240))
        assertEquals("grey", name(128, 128, 130))
    }

    @Test
    fun sharesAreMeasuredOverASmallCopy() {
        // Top half blue, bottom half white, 400 × 200: sampled every few pixels.
        val img = ScanArgb(IntArray(400 * 200) { i -> if (i / 400 < 100) argb(30, 80, 220) else argb(250, 250, 250) }, 400, 200)
        val data = Colours.measure(img)
        assertEquals(Colours.DATA_BYTES, data.size)
        assertEquals(1, data[0].toInt())
        val blue = Colours.share(data, Colours.NAMES.indexOf("blue"))
        val white = Colours.share(data, Colours.NAMES.indexOf("white"))
        assertTrue(blue in 120..135 && white in 120..135, "about half each: $blue, $white")
        assertEquals(0, Colours.share(data, Colours.NAMES.indexOf("red")))
    }

    @Test
    fun searchFindsAColourOverItsShare() {
        val words = ColourWords()
        val mostlyRed = ByteArray(12).also { it[0] = 1; it[1] = (255 * 30 / 100).toByte() }
        val aLittleRed = ByteArray(12).also { it[0] = 1; it[1] = (255 * 5 / 100).toByte() }
        val grey30 = ByteArray(12).also { it[0] = 1; it[11] = (255 * 30 / 100).toByte() }
        words.load(mapOf(id(1) to mostlyRed, id(2) to aLittleRed, id(3) to grey30))
        assertTrue(words.has(id(1), fold("Red")))
        assertTrue(words.has(id(1), fold("reds")))
        assertFalse(words.has(id(2), fold("red")), "5% is not a red photo")
        assertFalse(words.has(id(3), fold("gray")), "grey needs more, as most photos hold some")
        assertFalse(words.has(id(1), fold("car")), "not a colour")
        words.wipe()
        assertTrue(words.isEmpty)
    }

    private fun lines(vararg text: String) = text.map { fold(it) }

    @Test
    fun idCardsAndOtherDocumentsAreToldFromTheirWords() {
        assertEquals(DocumentKinds.ID, DocumentKinds.of(lines("Government of India", "Owner", "DOB: 01/01/1995", "MALE")))
        assertEquals(DocumentKinds.ID, DocumentKinds.of(lines("INCOME TAX DEPARTMENT", "Permanent Account Number Card")) and DocumentKinds.ID)
        assertEquals(DocumentKinds.ID, DocumentKinds.of(lines("Date of birth 12 Mar 1990", "Sex F", "Nationality")))
        assertTrue(DocumentKinds.of(lines("SUPERMART", "Qty 2", "Subtotal 300", "GST 18", "Total 354")) and DocumentKinds.RECEIPT != 0)
        assertTrue(DocumentKinds.of(lines("Electricity bill", "Bill date 01/12", "Amount due 1,240", "Due date 15/12")) and DocumentKinds.BILL != 0)
        assertTrue(DocumentKinds.of(lines("TAX INVOICE", "GSTIN 29AA")) and DocumentKinds.INVOICE != 0)
        assertTrue(DocumentKinds.of(lines("Warranty card", "1 year")) and DocumentKinds.WARRANTY != 0)
        assertTrue(DocumentKinds.of(lines("City Hospital", "Patient: A", "Tab Dolo 650 mg")) and DocumentKinds.MEDICAL != 0)
        assertEquals(0, DocumentKinds.of(lines("Happy birthday", "Love you")))
        assertEquals(0, DocumentKinds.of(lines("Total war")), "one weak word is no receipt")
    }

    @Test
    fun searchFindsDocumentsByKind() {
        val words = PictureWords()
        fun line(t: String) = ReadLine(t.encodeToByteArray(), IntArray(8) { 100 }, 90)
        words.load(
            mapOf(
                id(1) to TextData.encode(listOf(line("Unique Identification Authority of India"), line("Aadhaar"))),
                id(2) to TextData.encode(listOf(line("Store"), line("Receipt"), line("Total 120"))),
                id(3) to TextData.encode(listOf(line("Beach day"))),
            ),
        )
        assertTrue(words.has(id(1), fold("id")))
        assertTrue(words.has(id(1), fold("card")))
        assertTrue(words.has(id(1), fold("documents")))
        assertFalse(words.has(id(2), fold("id")))
        assertTrue(words.has(id(2), fold("receipts")))
        assertTrue(words.has(id(2), fold("document")))
        assertFalse(words.has(id(3), fold("document")))
        assertEquals(DocumentKinds.ID, words.kindsOf(id(1)))
        words.retain(setOf(id(2)))
        assertEquals(0, words.kindsOf(id(1)), "a photo that left takes its kind with it")
        words.wipe()
        assertEquals(0, words.kindsOf(id(2)))
    }
}
