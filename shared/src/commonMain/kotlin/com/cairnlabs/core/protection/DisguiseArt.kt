package com.cairnlabs.core.protection

/**
 * The geometry of the four launcher icons, on the 108 x 108 adaptive canvas, inside its 66 dp safe zone. The
 * Android vector drawables (`androidApp/src/main/res/drawable/ic_launcher_*` and `ic_disguise_*`) carry the
 * same path data; the Settings page draws these for its previews. `BrandResourcesTest` and
 * `DisguiseResourcesTest` fail if the two drift apart.
 *
 * The app's own is [Cat], Cairn's face (`docs/brand/cairn`, P21.1). The three disguises (P15.4) are drawn
 * as lines 2.6 wide with round caps and joins; all are original shapes (a page, three sliders, a folder) that
 * copy no real app's icon.
 */
object DisguiseArt {
    const val CANVAS = 108f
    const val STROKE = 2.6f

    /** Light ink for every disguise (the foreground layer). */
    const val INK: Long = 0xFFF4EBDD

    class Icon(
        /** The background colour, ARGB. */
        val background: Long,
        /** Path data drawn as strokes. */
        val strokes: List<String>,
        /** Path data drawn filled. */
        val fills: List<String>,
    )

    val notes = Icon(
        background = 0xFF2E5E5A,
        strokes = listOf(
            "M62,30L70,38L70,72Q70,78 64,78L44,78Q38,78 38,72L38,36Q38,30 44,30Z",
            "M62,30L62,38L70,38",
            "M45,50L62,50M45,59L62,59M45,68L54,68",
        ),
        fills = emptyList(),
    )

    val tools = Icon(
        background = 0xFF39455C,
        strokes = listOf(
            "M34,40L74,40M34,54L74,54M34,68L74,68",
        ),
        fills = listOf(
            "M45,40A5,5 0,1 1,55,40A5,5 0,1 1,45,40Z",
            "M57,54A5,5 0,1 1,67,54A5,5 0,1 1,57,54Z",
            "M39,68A5,5 0,1 1,49,68A5,5 0,1 1,39,68Z",
        ),
    )

    val files = Icon(
        background = 0xFF5A4636,
        strokes = listOf(
            "M32,40Q32,34 38,34L48,34L54,41L70,41Q76,41 76,47L76,70Q76,76 70,76L38,76Q32,76 32,70Z",
            "M32,52L76,52",
        ),
        fills = emptyList(),
    )

    /**
     * The app's own icon: the black cat's face on the Ember gradient (top left to bottom right). Each ear is
     * filled and outlined; each eye is filled from [EYE_CENTRE] at its [eyeCentres] outwards to [EYE_EDGE];
     * the pupils are fur, the glints white.
     */
    object Cat {
        const val BACKGROUND_START: Long = 0xFFFF5A1F
        const val BACKGROUND_END: Long = 0xFFFFA53A
        const val FUR: Long = 0xFF120D0B
        const val EYE_CENTRE: Long = 0xFFFFE08A
        const val EYE_EDGE: Long = 0xFFFFB13B
        const val GLINT: Long = 0xFFFFFFFF
        const val EAR_STROKE = 1.9f
        const val EYE_GRADIENT_RADIUS = 7.22f

        val ears = listOf(
            "M39.43,54.03L40.06,36.29Q40.69,33.75 43.23,35.65L52.1,45.16Z",
            "M68.57,54.03L67.94,36.29Q67.31,33.75 64.77,35.65L55.9,45.16Z",
        )
        const val HEAD = "M36.26,60.36A17.74,15.21 0,1 1,71.74,60.36A17.74,15.21 0,1 1,36.26,60.36Z"
        val eyes = listOf(
            "M42.85,60.36A4.82,4.82 0,1 1,52.48,60.36A4.82,4.82 0,1 1,42.85,60.36Z",
            "M55.52,60.36A4.82,4.82 0,1 1,65.15,60.36A4.82,4.82 0,1 1,55.52,60.36Z",
        )

        /** Where each eye's gradient starts, as x and y. */
        val eyeCentres = listOf(46.7f to 58.92f, 59.37f to 58.92f)

        val pupils = listOf(
            "M45.45,60.87A2.22,2.22 0,1 1,49.88,60.87A2.22,2.22 0,1 1,45.45,60.87Z",
            "M58.12,60.87A2.22,2.22 0,1 1,62.55,60.87A2.22,2.22 0,1 1,58.12,60.87Z",
        )
        val glints = listOf(
            "M45.09,58.59A1.06,1.06 0,1 1,47.2,58.59A1.06,1.06 0,1 1,45.09,58.59Z",
            "M57.76,58.59A1.06,1.06 0,1 1,59.87,58.59A1.06,1.06 0,1 1,57.76,58.59Z",
        )
    }

    /** The art of a disguise, or null for the app's own icon ([Cat]). */
    fun of(disguise: Disguise): Icon? = when (disguise) {
        Disguise.DEFAULT -> null
        Disguise.NOTES -> notes
        Disguise.TOOLS -> tools
        Disguise.FILES -> files
    }
}
