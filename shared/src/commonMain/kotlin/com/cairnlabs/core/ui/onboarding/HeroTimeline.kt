package com.cairnlabs.core.ui.onboarding

import com.cairnlabs.core.ui.Glance

/**
 * `src/scripts/hero-demo.ts` as data (P31.11): a photo is taken and shrinks into the Photos screen as its newest tile; the
 * vault card beside the phone counts it in while the gallery and cloud cards stay at 0. Then Files opens from the bar,
 * its Doc scan button opens the scanner, a page is shot, squared up and cleaned, and lands at the top of Files as a PDF,
 * counted in the same way; the app locks and everything is put back behind the PIN screen. The hand drifts under it all.
 * Screen places are pixels of a 1080×2400 capture.
 */
internal object HeroTimeline {
    const val LOOP = 15.9f
    const val HAND_LOOP = 7f

    /** The moment the website's still shows: the photo landed, 6 items, the vault at 1, nothing else moving. */
    const val STILL_AT = 4.89f

    class Tap(val x: Float, val y: Float, val at: Float) {
        val scale = Line(1.5f, Track(at, 0.22f, 1.5f, 0.85f, Ease.p2Out), Track(at + 0.22f, 0.3f, 0.85f, 1.15f, Ease.p1Out))
        val alpha = Line(0f, Track(at, 0.22f, 0f, 0.6f, Ease.p2Out), Track(at + 0.22f, 0.3f, 0.6f, 0f, Ease.p1Out))
    }

    /** The shutter, Files in the bar, Doc scan, the scan shutter, Look, Done. */
    val taps: List<Tap> = listOf(
        Tap(540f, 2195f, 0.9f), Tap(540f, 2190f, 4.9f), Tap(863f, 2011f, 5.9f), Tap(540f, 2125f, 7.1f), Tap(563f, 1811f, 8.4f), Tap(896f, 2232f, 10.2f),
    )

    val camShutter = Line(1f, yoyo(0.9f + 0.16f, 0.11f, 1f, 0.8f))
    val scanShutter = Line(1f, yoyo(7.1f + 0.16f, 0.11f, 1f, 0.8f))
    val flash = Line(
        0f,
        set(1.2f, 0.9f), Track(1.21f, 0.35f, 0.9f, 0f, Ease.p2Out),
        set(7.4f, 0.9f), Track(7.41f, 0.35f, 0.9f, 0f, Ease.p2Out),
    )
    val thumb = Line(0f, Track(1.35f, 0.4f, 0f, 1f, Ease.backOut(1.8f)), set(14.4f, 0f))

    /* ---- the panes: `under()` fades the old one out and brings the new one in from 1.04 ---- */

    val camAlpha = Line(1f, Track(2f, 0.18f, 1f, 0f, Ease.p1In), set(14.4f, 1f))
    val albumAlpha = Line(0f, Track(2.12f, 0.45f, 0f, 1f, Ease.p2Out), set(5.1f, 0f))
    val albumScale = Line(1f, Track(2.12f, 0.45f, 1.04f, 1f, Ease.p2Out))
    val filesAlpha = Line(0f, set(5.1f, 1f), set(6.56f, 0f), Track(10.57f, 0.45f, 0f, 1f, Ease.p2Out), set(14.4f, 0f))
    val filesScale = Line(1f, Track(10.57f, 0.45f, 1.04f, 1f, Ease.p2Out))

    /** The scanner, shown, and how far below the screen it is (1 all below, 0 in place). */
    val scanShown = Line(0f, set(6.1f, 1f), set(9.6f, 0f))
    val scanRise = Line(1f, Track(6.1f, 0.45f, 1f, 0f, Ease.p3Out))
    val cornersShown = Line(0f, set(7.4f, 1f), set(9.6f, 0f))

    /** The clean page coming down over the grey one: -1 is all above the screen, 0 all over it. */
    val polishAlpha = Line(0f, set(8.65f, 1f), Track(10.45f, 0.18f, 1f, 0f, Ease.p1In))
    val polishDrop = Line(-1f, Track(8.66f, 0.9f, -1f, 0f, Ease.sineInOut))
    val polishFade = Line(1f, Track(10.4f, 0.3f, 1f, 0.3f, Ease.p1Out), set(14.4f, 1f))
    val sweep = Line(0f, set(8.65f, 1f), Track(9.56f, 0.15f, 1f, 0f, Ease.p1Out))

    /* ---- the photo ---- */

    val photoShown = Line(0f, set(1.9f, 1f), set(3.31f, 0f))
    val photoMove = Line(0f, Track(2.5f, 0.8f, 0f, 1f, Ease.p3InOut))
    val photoTile = Line(0f, set(3.3f, 1f), set(14.4f, 0f))
    val photoBadge = Line(0f, Track(3.4f, 0.45f, 0f, 1f, Ease.backOut(2.4f)))

    /** December's five, each moving along one slot (0 where it began, 1 one slot on). */
    val tileMove = List(5) { i -> Line(0f, Track(2.6f + i * 0.04f, 0.5f, 0f, 1f, Ease.p2InOut), set(14.4f, 0f)) }

    /** The Photos count shows 6 (else 5), and its number's drop, in parts of its height. */
    val sixItems = Line(0f, set(3.4f, 1f), set(14.4f, 0f))
    val itemsDrop = Line(0f, Track(3.4f, 0.45f, -0.35f, 0f, Ease.backOut(3f)))

    /* ---- the page ---- */

    val pageShown = Line(0f, set(10.4f, 1f), set(11.76f, 0f))
    val pageMove = Line(0f, Track(10.95f, 0.8f, 0f, 1f, Ease.p3InOut))

    /** Files' three rows moving down one (0 to 1), and the new row coming in at the top. */
    val listShift = Line(0f, Track(10.9f, 0.5f, 0f, 1f, Ease.p2InOut), set(14.4f, 0f))
    val rowShown = Line(0f, set(11.75f, 1f), set(14.4f, 0f))
    val rowName = Line(0f, Track(11.75f, 0.3f, 0f, 1f, Ease.p1Out))
    val rowMeta = Line(0f, Track(11.81f, 0.3f, 0f, 1f, Ease.p1Out))
    val rowBadge = Line(0f, Track(11.85f, 0.45f, 0f, 1f, Ease.backOut(2.4f)))
    val tenFiles = Line(0f, set(11.85f, 1f), set(14.4f, 0f))
    val filesDrop = Line(0f, Track(11.85f, 0.45f, -0.35f, 0f, Ease.backOut(3f)))

    /* ---- the cards beside the phone ---- */

    /** What the vault card says (0, 1, 2), whether it is lit, and its pill's pop. */
    val vaultCount = Line(0f, set(3.55f, 1f), set(12f, 2f), set(14.4f, 0f))
    val vaultLit = Line(0f, set(3.55f, 1f), set(14.4f, 0f))
    val vaultPop = Line(1f, Track(3.55f, 0.45f, 1.35f, 1f, Ease.backOut(3f)), Track(12f, 0.45f, 1.35f, 1f, Ease.backOut(3f)))

    /** `stayEmpty()`: the gallery card (0) and the cloud card (1) each shake and light their 0, twice a loop. */
    private val EMPTY_AT = floatArrayOf(3.6f, 12.05f)
    private val SHAKE = floatArrayOf(0f, -5f, 5f, -3f, 0f)
    const val PING_FOR = 1.1f

    fun pinged(t: Float, card: Int): Boolean = EMPTY_AT.any { val from = it + card * 0.18f; t >= from && t < from + PING_FOR }

    /** Its shake, in dp. */
    fun shake(t: Float, card: Int): Float = EMPTY_AT.sumOf { keys(t, it + card * 0.18f, 0.42f, SHAKE).toDouble() }.toFloat()

    /* ---- the lock ---- */

    val pinShown = Line(0f, Track(13.7f, 0.35f, 0f, 1f, Ease.p2Out), set(15.41f, 0f))
    val pinSlide = Line(0f, Track(14.9f, 0.5f, 0f, -1f, Ease.p3InOut), set(15.41f, 0f))
    const val BLINK_AT = 13.9f
    const val BLINK_FOR = 0.2f

    /* ---- the cat on the phone ---- */

    /** It watches what moves: the prints on the screen (to its left), the cards (to its right). */
    fun glance(t: Float): Glance = when {
        t in 2.5f..3.3f || t in 10.95f..11.75f -> Glance.LEFT
        t in 3.5f..4.7f || t in 11.95f..13.2f -> Glance.RIGHT
        else -> Glance.AHEAD
    }

    fun handX(t: Float): Float = keys(t % HAND_LOOP, 0f, HAND_LOOP, floatArrayOf(0f, 2f, -1.5f, 1f, 0f), Ease.sineInOut)

    fun handY(t: Float): Float = keys(t % HAND_LOOP, 0f, HAND_LOOP, floatArrayOf(0f, -1.5f, 1.5f, -2f, 0f), Ease.sineInOut)

    /** The cat's first rise over the phone's edge (the website's CSS: 900 ms after 300 ms), in its own units. */
    val catRise = Line(64f, Track(0.3f, 0.9f, 64f, 0f, Ease.expoOut))
}
