package com.cairnlabs.core.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P34: the page finder (Sealed Scan's ScanEngineTest, rewired): resampling, edge snapping and the finder, on photos
 * drawn here with known corners. The real corner model runs only on the phone (Q4); here a fake stands in for it.
 */
class ScanFinderTest {

    internal class Scene(
        val img: ScanArgb,
        /** Corners in pixels: top-left, top-right, bottom-right, bottom-left as x, y pairs. */
        val corners: FloatArray,
    )

    internal companion object {
        /**
         * A page of size [pw] x [ph] turned by [angle] degrees, centred at ([cx], [cy]), on a desk of colour [desk], lit
         * from one side. Edges are anti-aliased (4x4 samples per pixel), so the true corner is known to a fraction of
         * a pixel.
         */
        fun scene(
            w: Int = 1200, h: Int = 900,
            cx: Float = 600f, cy: Float = 460f, pw: Float = 520f, ph: Float = 690f, angle: Float = 8f,
            paper: IntArray = intArrayOf(250, 249, 244), desk: IntArray = intArrayOf(236, 238, 240),
            ink: IntArray = intArrayOf(30, 30, 35), light: Float = 0.12f, seed: Int = 1,
        ): Scene {
            val a = angle * PI / 180.0
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            fun toImage(u: Float, v: Float) = floatArrayOf(cx + (u - pw / 2) * ca - (v - ph / 2) * sa, cy + (u - pw / 2) * sa + (v - ph / 2) * ca)
            val corners = floatArrayOf(*toImage(0f, 0f), *toImage(pw, 0f), *toImage(pw, ph), *toImage(0f, ph))
            val rnd = Random(seed)
            val px = IntArray(w * h)
            val c = FloatArray(3)
            for (y in 0 until h) for (x in 0 until w) {
                c.fill(0f)
                for (sy in 0 until 4) for (sx in 0 until 4) {
                    val ix = x + (sx + 0.5f) / 4
                    val iy = y + (sy + 0.5f) / 4
                    val dx = ix - cx
                    val dy = iy - cy
                    val u = dx * ca + dy * sa + pw / 2
                    val v = -dx * sa + dy * ca + ph / 2
                    val col = if (u in 0f..pw && v in 0f..ph) {
                        val line = ((v - 60f) / 22f)
                        val inText = v > 60f && v < ph - 60f && u > 50f && u < pw - 50f - (line.toInt() % 5) * 30f &&
                            (line - line.toInt()) < 0.4f
                        if (inText) ink else paper
                    } else {
                        desk
                    }
                    for (k in 0..2) c[k] += col[k] / 16f
                }
                val lit = 1f - light * x / w
                val n = rnd.nextInt(-2, 3)
                px[y * w + x] = (0xFF shl 24) or
                    ((c[0] * lit + n).roundToInt().coerceIn(0, 255) shl 16) or
                    ((c[1] * lit + n).roundToInt().coerceIn(0, 255) shl 8) or
                    (c[2] * lit + n).roundToInt().coerceIn(0, 255)
            }
            return Scene(ScanArgb(px, w, h), corners)
        }

        /** Largest corner error of [q] (0..1 coordinates) against the scene, as a share of the long side. */
        fun error(s: Scene, q: ScanQuad): Float {
            val got = q.toArray()
            var worst = 0f
            for (i in 0 until 4) {
                val d = hypot(got[2 * i] * s.img.width - s.corners[2 * i], got[2 * i + 1] * s.img.height - s.corners[2 * i + 1])
                worst = max(worst, d)
            }
            return worst / max(s.img.width, s.img.height)
        }

        /** What a corner model says for [s]: its corners as shares of the picture, each moved by [off], and a score. */
        fun answer(s: Scene, off: Float = 0f, logit: Float = 4f): FloatArray = FloatArray(9) { i ->
            when {
                i == 8 -> logit
                i % 2 == 0 -> s.corners[i] / s.img.width + off
                else -> s.corners[i] / s.img.height - off
            }
        }
    }

    // ------------------------------------------------------------------ resampling

    @Test
    fun resampleKeepsAFlatColourFlat() {
        val img = ScanArgb(IntArray(300 * 200) { 0xFF808080.toInt() }, 300, 200)
        val out = Resample.rgb(img, 0f, 0f, 300f, 200f, 37, 23)
        assertEquals(37 * 23 * 3, out.size)
        assertTrue(out.all { abs(it - 128f) < 0.01f })
    }

    @Test
    fun resampleAveragesInsteadOfPicking() {
        // Fine stripes, one pixel black, one white: shrinking must give grey, not black or white.
        val img = ScanArgb(IntArray(400 * 40) { if ((it % 400) % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, 400, 40)
        val out = Resample.rgb(img, 0f, 0f, 400f, 40f, 40, 4)
        assertTrue(out.all { it in 100f..155f }, "stripes should average to grey")
        val small = Resample.fit(img, 100)
        assertEquals(100, small.width)
        assertEquals(10, small.height)
        assertTrue(Resample.fit(small, 200) === small, "a small enough picture is not copied")
    }

    // ------------------------------------------------------------------ edge snapping

    @Test
    fun snapMovesARoughOutlineOntoTheEdgeOfAWhitePageOnAWhiteDesk() {
        val s = scene()
        val rough = s.corners.copyOf()
        val r = Random(5)
        for (i in rough.indices) rough[i] += r.nextInt(-25, 26).toFloat() // about 2% off, like the model alone
        val features = ScanEdgeSnap.Features.of(s.img)
        val out = ScanEdgeSnap.snap(features, rough, thorough = true)
        assertEquals(4, out.found, "all four sides should be found on the edge")
        var worst = 0f
        for (i in 0 until 4) worst = max(worst, hypot(out.corners[2 * i] - s.corners[2 * i], out.corners[2 * i + 1] - s.corners[2 * i + 1]))
        assertTrue(worst < 2.5f, "corners should land within 2.5 px, were $worst px off")
        features.wipe()
        assertTrue(features.y.all { it == 0f } && features.cb.all { it == 0f } && features.cr.all { it == 0f }, "the planes are zeroed")
    }

    @Test
    fun snapLeavesAnOutlineAloneWhenThereIsNoEdge() {
        val flat = ScanArgb(IntArray(800 * 600) { 0xFFF0F0F0.toInt() }, 800, 600)
        val start = floatArrayOf(100f, 100f, 700f, 100f, 700f, 500f, 100f, 500f)
        val out = ScanEdgeSnap.snap(ScanEdgeSnap.Features.of(flat), start, thorough = true)
        assertEquals(0, out.found)
        for (i in start.indices) assertTrue(abs(out.corners[i] - start[i]) < 1f)
    }

    // ------------------------------------------------------------------ the finder

    @Test
    fun withoutTheModelAContrastyPageIsStillFound() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val found = assertNotNull(ScanFinder(null).find(s.img))
        assertTrue(error(s, found.quad) < 0.004f, "error ${error(s, found.quad)}")
        assertTrue(ScanMath.isUsableNormalised(found.quad), "the outline is normalised")
    }

    @Test
    fun aNetThatThrowsIsTheSameAsNone() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val none = assertNotNull(ScanFinder(null).find(s.img)).quad
        val broken = FakeCornerNet { throw IllegalStateException("model failed") }
        val found = assertNotNull(ScanFinder(broken).find(s.img))
        assertEquals(none, found.quad, "a model that fails leaves the fallback's outline")
        assertTrue(broken.runs >= 1)
    }

    @Test
    fun aDoubtfulGuessFallsBackToTheEdgeFinder() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val unsure = FakeCornerNet { answer(s, off = 0.2f, logit = -5f) }
        val found = assertNotNull(ScanFinder(unsure).find(s.img))
        assertTrue(error(s, found.quad) < 0.004f, "the far-off, unsure guess is not used: ${error(s, found.quad)}")
    }

    /** P33.23, iPhone: "no page" is believed, so a wall or a desk is never outlined (Owner, build 19). */
    private class Final(private val net: CornerNet, override val sidesNeeded: Int = 0) : CornerNet by net {
        override val noPageIsFinal: Boolean get() = true
        override fun guess(img: ScanArgb, mirror: Boolean) = CornerModel.guess(this, img, mirror)
    }

    @Test
    fun aFinderWhoseNoIsFinalIsBelieved() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        assertNull(ScanFinder(Final(FakeCornerNet { answer(s, off = 0.2f, logit = -5f) })).find(s.img))
        assertNotNull(ScanFinder(Final(FakeCornerNet { answer(s) })).find(s.img))
        // One that fails has not said no: the fallback looks.
        assertNotNull(ScanFinder(Final(FakeCornerNet { throw IllegalStateException("model failed") })).find(s.img))
    }

    @Test
    fun anOutlineOnAPlainWallNeedsRealEdges() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val wall = ScanArgb(IntArray(640 * 480) { 0xFFDEDAD1.toInt() }, 640, 480)
        val sure = Final(FakeCornerNet { answer(s) }, sidesNeeded = 2)
        assertNull(ScanFinder(sure).find(wall, thorough = false))
        assertNotNull(ScanFinder(sure).find(s.img, thorough = false))
    }

    @Test
    fun aSureGuessIsSnappedOntoTheEdgeOfAWhitePageOnAWhiteDesk() {
        // White on white: the edge finder alone does not see this page; the model's rough corners do.
        val s = scene(w = 640, h = 480, cx = 320f, cy = 245f, pw = 280f, ph = 370f)
        val net = FakeCornerNet { answer(s, off = 0.012f) }
        val found = assertNotNull(ScanFinder(net).find(s.img, thorough = false))
        assertTrue(error(s, found.quad) < 0.006f, "corner off by ${error(s, found.quad) * 100}% of the frame")
        assertTrue(found.confidence > 0.6f)
        val live = assertNotNull(ScanFinder(net).detect(s.img, thorough = false))
        assertEquals(found.quad, live.quad)
    }

    @Test
    fun theModelsInputIsZeroedAfterEveryRun() {
        val s = scene(w = 640, h = 480, cx = 320f, cy = 245f, pw = 280f, ph = 370f)
        val net = FakeCornerNet { answer(s) }
        ScanFinder(net).find(s.img, thorough = true)
        assertEquals(2, net.runs, "a photo is shown to the model twice, the second time mirrored")
        for (input in net.inputsSeen) {
            assertEquals(CornerModel.SIDE * CornerModel.SIDE * 3, input.size)
            assertTrue(input.all { it == 0f }, "camera frames are plaintext: the model's input is zeroed")
        }
    }

    @Test
    fun aClosedFinderClosesItsNetAndFallsBack() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val net = FakeCornerNet { answer(s, off = 0.2f) }
        val finder = ScanFinder(net)
        finder.close()
        assertTrue(net.closed)
        val found = assertNotNull(finder.find(s.img))
        assertTrue(error(s, found.quad) < 0.004f, "a closed net gives nothing, so the fallback finds the page")
    }

    @Test
    fun anEmptyDeskOrATinyPictureIsNoPage() {
        val r = Random(9)
        val desk = ScanArgb(IntArray(640 * 480) { (0xFF shl 24) or ((150 + r.nextInt(6)) * 0x010101) }, 640, 480)
        assertNull(ScanFinder(null).find(desk))
        assertNull(ScanFinder(null).find(ScanArgb(IntArray(10 * 10), 10, 10)))
    }

    @Test
    fun refineKeepsTheLiveOutlineWhenThePhotoDisagreesAndFallsBackWhenNothingIsSeen() {
        val s = scene(desk = intArrayOf(70, 60, 50))
        val finder = ScanFinder(null)
        val found = assertNotNull(finder.find(s.img)).quad
        assertEquals(found, finder.refine(s.img, null), "nothing live: the photo's own outline")
        val nearby = found.lerp(ScanQuad.UNIT, 0.02f)
        assertEquals(found, finder.refine(s.img, nearby), "close to the live outline: the sharper photo wins")
        val elsewhere = ScanQuad(ScanPoint(0.05f, 0.05f), ScanPoint(0.45f, 0.05f), ScanPoint(0.45f, 0.5f), ScanPoint(0.05f, 0.5f))
        assertEquals(elsewhere, finder.refine(s.img, elsewhere), "far from it (a hand came in): the live outline stays")
        val flat = ScanArgb(IntArray(400 * 300) { 0xFFF0F0F0.toInt() }, 400, 300)
        assertEquals(ScanQuad.inset(1, 1, 0.02f), finder.refine(flat, null), "nothing seen: the fallback")
    }
}
