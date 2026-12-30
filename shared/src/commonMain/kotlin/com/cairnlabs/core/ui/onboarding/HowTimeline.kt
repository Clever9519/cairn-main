package com.cairnlabs.core.ui.onboarding

/** `scenes.how` in `src/scripts/slides.ts` as data. It plays once as the page arrives and holds its last frame. */
internal object HowTimeline {
    /** The website's last move is the tail's wag: it starts at 4.2 s and runs six 0.35 s legs. */
    const val END = 6.3f

    val press1 = Line(1f, yoyo(1f, 0.12f, 1f, 0.72f))
    val press2 = Line(1f, yoyo(2.3f, 0.12f, 1f, 0.72f))
    val flash = Line(0f, set(1.12f, 0.9f), Track(1.13f, 0.35f, 0.9f, 0f, Ease.p3Out))

    /** `fly()`: how far along each print is from its phone's screen to the vault, and its fading in. */
    val flyPhoto = Line(0f, Track(1.2f, 1f, 0f, 1f, Ease.p2InOut))
    val photoShown = Line(0f, Track(1.2f, 0.12f, 0f, 1f, Ease.p1Out))
    val flyPage = Line(0f, Track(2.45f, 1f, 0f, 1f, Ease.p2InOut))
    val pageShown = Line(0f, Track(2.45f, 0.12f, 0f, 1f, Ease.p1Out))
    val disc = Line(1f, yoyo(2f, 0.14f, 1f, 1.05f) + yoyo(3.25f, 0.14f, 1f, 1.05f))

    val cross1 = Line(0f, Track(2f, 0.3f, 0f, 1f, Ease.p3Out))
    val cross2 = Line(0f, Track(3.25f, 0.3f, 0f, 1f, Ease.p3Out))
    val scanLine = Line(0f, set(1.6f, -48f), Track(1.61f, 0.6f, -48f, 48f, Ease.p1InOut), Track(2.4f, 0.4f, 48f, 0f, Ease.p2Out))
    val head = Line(8f, Track(3.4f, 0.5f, 8f, 0f, Ease.p3InOut))
    val pupils = Line(4f, Track(3.4f, 0.3f, 4f, 0f, Ease.p3Out))
    val pin = List(4) { Line(0f, Track(3.4f + it * 0.2f, 0.22f, 0f, 1f, Ease.p3Out)) }
    val paws = Line(0f, Track(3.55f, 0.4f, 0f, 1f, Ease.p3Out))
    val wag = Line(0f, yoyo(4.2f, 0.35f, 0f, -8f, legs = 6))

    /** The cat at the page's side: `pop()` at 0.9 s. */
    val sidePaws = Line(0f, Track(0.9f, 0.15f, 0f, 1f, Ease.p3Out))
    val sideHead = Line(64f, Track(0.95f, 0.7f, 64f, 0f, Ease.backOut(1.6f)))
    fun sideShut(t: Float): Boolean = t >= 2.21f && t < 2.38f

    /** The words rising: the title out of its line, then the line under it, then the three rows. 0 is not yet there. */
    val title = Line(0f, Track(0.05f, 1.1f, 0f, 1f, Ease.expoOut))
    val lead = Line(0f, Track(0.35f, 0.9f, 0f, 1f, Ease.p3Out))
    val rows = List(3) { Line(0f, Track(0.2f + it * 0.12f, 0.9f, 0f, 1f, Ease.p3Out)) }
}
