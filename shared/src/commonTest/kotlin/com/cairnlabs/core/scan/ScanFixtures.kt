package com.cairnlabs.core.scan

import androidx.compose.ui.graphics.ImageBitmap
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import kotlin.math.roundToInt
import kotlin.random.Random

/** A page picture that only counts its wipes. */
internal class FakeScanImage(override val width: Int = 1000, override val height: Int = 1400) : ScanImage {
    var wipes = 0
        private set
    val wiped: Boolean get() = wipes > 0

    override fun toImageBitmap(): ImageBitmap = throw UnsupportedOperationException("not drawn in a JVM test")

    override fun wipe() {
        wipes++
    }
}

/** The phone side, faked: decodes anything but an empty array, "renders" a picture, writes a recognisable PDF. */
internal class FakeScanPlatform : ScanPlatform {
    val decoded = mutableListOf<FakeScanImage>()
    val rendered = mutableListOf<FakeScanImage>()
    val jpegsSeen = mutableListOf<ByteArray>()
    var pdfOk = true
    var photosDecoded = 0
    val photoIds = mutableListOf<com.cairnlabs.core.format.ObjectId>()
    var lastSpecs: List<ScanPageSpec> = emptyList()
    val thumbnails = mutableListOf<FakeScanImage>()
    var pagesWritten = 0
    var thumbnailsFail = false

    /** P32.3: each decoded picture is 1000 + the first byte wide, so a test reads the pages' order back. */
    var widthFromFirstByte = false

    /** Runs after each page of a PDF, with the number written so far: a test locks the vault or ends the scan here. */
    var afterPage: (Int) -> Unit = {}

    override fun decodeJpeg(jpeg: ByteArray): ScanImage? {
        jpegsSeen += jpeg
        if (jpeg.isEmpty()) return null
        // P32.3: a test can tell pages apart by the first byte of what they were made from.
        return FakeScanImage(if (widthFromFirstByte) 1000 + jpeg[0] else 1000).also { decoded += it }
    }

    override fun decodePhoto(vault: UnlockedVaultV2, item: ItemV2): ScanImage? {
        photosDecoded++
        photoIds += item.id
        return FakeScanImage(1654, 1240).also { decoded += it }
    }

    override fun thumbnail(image: ScanImage, maxSide: Int): ScanImage? {
        if (thumbnailsFail) return null
        return FakeScanImage(maxSide, maxSide).also { thumbnails += it }
    }

    /** P34: the marks and flatness each render was asked for. */
    val renderedMarks = mutableListOf<List<PageMark>>()
    val renderedFlat = mutableListOf<Boolean>()

    /** Runs in the middle of each render: what the owner does meanwhile. */
    var whileRendering: () -> Unit = {}

    override fun render(image: ScanImage, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): ScanImage? {
        val (w, h) = ScanMath.outputSize(quad, longSide)
        renderedMarks += marks
        renderedFlat += flat
        whileRendering()
        return FakeScanImage(w, h).also { rendered += it }
    }

    var lastLongSide = 0

    /** P34: what the last PDF was asked for. */
    var lastJpegQuality = 0
    var lastWatermark: String? = null

    override fun writePdf(
        pages: List<ScanPageSpec>,
        longSide: Int,
        sink: ByteSink,
        jpegQuality: Int,
        watermark: String?,
        stopped: () -> Boolean,
    ): Boolean {
        lastSpecs = pages
        lastLongSide = longSide
        lastJpegQuality = jpegQuality
        lastWatermark = watermark
        if (!pdfOk) return false
        for (page in pages) {
            if (stopped()) return false
            pagesWritten++
            afterPage(pagesWritten)
        }
        if (stopped()) return false
        val bytes = PDF_PREFIX + pages.size.toString().encodeToByteArray() + PDF_MARKER.encodeToByteArray()
        sink.write(bytes, 0, bytes.size)
        return true
    }

    var photosMade = 0
    var photoFails = false
    val photos = mutableListOf<ScanPhoto>()

    /** Runs after each page photo is made. */
    var afterPhoto: (Int) -> Unit = {}

    override fun photo(page: ScanPageSpec, longSide: Int): ScanPhoto? {
        lastLongSide = longSide
        if (photoFails) return null
        photosMade++
        // P34: a B&W page is a grey PNG.
        val mime = if (page.cleanUp == CleanUp.BLACK_WHITE) ScanModel.PNG_MIME else ScanModel.JPEG_MIME
        val made = ScanPhoto("$PDF_MARKER page $photosMade".encodeToByteArray(), null, 1240, 1754, mime)
        photos += made
        afterPhoto(photosMade)
        return made
    }

    /**
     * P34.3: the small copy the finder and Smart scan look at; null (the default) gives no copy, so pages keep the
     * whole photo and the look before, as before P34. Every copy handed out is kept here, to check it was zeroed.
     */
    var pixelsFor: ((ScanImage, Int) -> ScanArgb?)? = null
    val pixelCopies = mutableListOf<ScanArgb>()

    override fun pixels(image: ScanImage, maxSide: Int): ScanArgb? = pixelsFor?.invoke(image, maxSide)?.also { pixelCopies += it }

    /** P34.3: the card sheets made, and the specs they were made from. */
    var cardSheets = mutableListOf<FakeScanImage>()
    var cardSpecs = mutableListOf<Pair<ScanPageSpec, ScanPageSpec>>()
    var cardFails = false

    override fun cardSheet(front: ScanPageSpec, back: ScanPageSpec): ScanImage? {
        cardSpecs += front to back
        if (cardFails) return null
        return FakeScanImage(CardSheet.WIDTH, CardSheet.HEIGHT).also { cardSheets += it }
    }

    /** P34.3: the corner model the scanner opens; null (the default) is none, as on a PC. */
    var net: (() -> CornerNet?)? = null
    var netsOpened = 0

    override fun openCornerNet(): CornerNet? {
        netsOpened++
        return net?.invoke()
    }

    companion object {
        val PDF_PREFIX = "%PDF-1.4\n".encodeToByteArray()
        const val PDF_MARKER = "FAKE-PLAINTEXT-SCAN-MARKER-0123456789"
        fun expectedPdf(pages: Int): ByteArray = PDF_PREFIX + pages.toString().encodeToByteArray() + PDF_MARKER.encodeToByteArray()
    }
}

/**
 * Page photos drawn here, the same every run (P34, Sealed Scan's PageFixtures): a tilted sheet on a dark desk, lit
 * from one side, with sensor noise, so every step of the page work has real work to do. Corners are normalised.
 */
internal object ScanPageFixtures {
    class Page(val name: String, val img: ScanArgb, val quad: ScanQuad)

    private val quad = ScanQuad(ScanPoint(0.06f, 0.05f), ScanPoint(0.95f, 0.07f), ScanPoint(0.93f, 0.96f), ScanPoint(0.04f, 0.94f))

    /** Lines of print, a blue stamp, a red one, highlighter, ruled lines and specks on white paper. */
    fun letter(w: Int = 2250, h: Int = 3000) = draw("letter", w, h, paper = intArrayOf(236, 232, 224), seed = 1) { x, y, rnd ->
        val u = x.toFloat() / w
        val v = y.toFloat() / h
        when {
            v in 0.12f..0.62f && u in 0.14f..0.86f && (y / 28) % 2 == 0 && (x / 17) % 7 != 0 && (x + y / 28 * 5) % 11 < 6 -> intArrayOf(40, 38, 42)
            (u - 0.7f) * (u - 0.7f) + (v - 0.75f) * (v - 0.75f) * 1.8f in 0.006f..0.009f -> intArrayOf(40, 60, 170)
            u in 0.18f..0.36f && v in 0.72f..0.76f && (x / 9 + y / 9) % 3 == 0 -> intArrayOf(180, 40, 45)
            u in 0.15f..0.6f && v in 0.65f..0.675f -> intArrayOf(240, 230, 90)
            v in 0.8f..0.92f && y % 90 < 3 && u in 0.12f..0.88f -> intArrayOf(90, 90, 95)
            rnd.nextInt(4000) == 0 -> intArrayOf(60, 60, 60)
            else -> null
        }
    }

    /** An ID card or a photo print: mostly picture, hardly any bare paper. */
    fun picture(w: Int = 2250, h: Int = 3000) = draw("picture", w, h, paper = intArrayOf(70, 110, 150), seed = 2) { x, y, _ ->
        val u = x.toFloat() / w
        val v = y.toFloat() / h
        when {
            u in 0.15f..0.55f && v in 0.15f..0.5f -> intArrayOf((u * 300).toInt(), (v * 400).toInt(), 90 + (x + y) % 60)
            v in 0.6f..0.7f && u in 0.2f..0.8f && (x / 20) % 3 != 0 -> intArrayOf(20, 20, 30)
            v > 0.82f -> intArrayOf(210, 215, 205)
            else -> null
        }
    }

    /** A pink form, landscape, with a filled black box. */
    fun pinkForm(w: Int = 3000, h: Int = 2250) = draw("pinkForm", w, h, paper = intArrayOf(240, 190, 205), seed = 3) { x, y, _ ->
        val u = x.toFloat() / w
        val v = y.toFloat() / h
        when {
            u in 0.6f..0.85f && v in 0.15f..0.3f -> intArrayOf(15, 15, 18)
            v in 0.4f..0.85f && (y % 110 < 4 || (x % 420 < 4 && u in 0.1f..0.9f)) -> intArrayOf(80, 70, 90)
            v in 0.15f..0.35f && u in 0.1f..0.5f && (y / 24) % 3 == 0 && (x + y) % 13 < 7 -> intArrayOf(50, 45, 60)
            else -> null
        }
    }

    private fun draw(name: String, w: Int, h: Int, paper: IntArray, seed: Int, ink: (Int, Int, Random) -> IntArray?): Page {
        val rnd = Random(seed)
        val px = IntArray(w * h)
        val q = quad.scaled(w.toFloat(), h.toFloat())
        for (y in 0 until h) {
            val v = y.toFloat() / h
            // The sheet's left and right edges on this row.
            val left = q.topLeft.x + (q.bottomLeft.x - q.topLeft.x) * v
            val right = q.topRight.x + (q.bottomRight.x - q.topRight.x) * v
            for (x in 0 until w) {
                val u = x.toFloat() / w
                val top = q.topLeft.y + (q.topRight.y - q.topLeft.y) * u
                val bottom = q.bottomLeft.y + (q.bottomRight.y - q.bottomLeft.y) * u
                val onSheet = x >= left && x <= right && y >= top && y <= bottom
                val c = if (onSheet) ink(x, y, rnd) ?: paper else intArrayOf(52, 44, 38)
                // A lamp off to the upper left, and a soft shadow across the lower right.
                var light = 1.08f - 0.3f * u - 0.18f * v
                if (u + v > 1.45f) light *= 0.82f
                val noise = rnd.nextInt(-5, 6)
                fun ch(i: Int) = ((c[i] * light).roundToInt() + noise).coerceIn(0, 255)
                px[y * w + x] = (0xFF shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
            }
        }
        return Page(name, ScanArgb(px, w, h), quad)
    }
}

/** A corner model that answers [answer] (or throws, or counts), for the finder's tests: the real one runs on the phone (Q4). */
internal class FakeCornerNet(private val answer: () -> FloatArray?) : CornerNet {
    var runs = 0
        private set
    var closed = false
        private set
    val inputsSeen = mutableListOf<FloatArray>()

    override fun run(input: FloatArray): FloatArray? {
        runs++
        inputsSeen += input
        if (closed) return null
        return answer()
    }

    override fun close() {
        closed = true
    }
}
