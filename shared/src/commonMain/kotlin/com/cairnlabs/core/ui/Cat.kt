package com.cairnlabs.core.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.riseIn
import kotlin.math.min

/*
 * Cairn's cat (P21.2), drawn on a Compose canvas from the shapes on the brand
 * and empty-state boards (docs/design/prototype/Brand.dc.html, Empty.dc.html,
 * Unlock.dc.html). It is decoration: screen readers skip it, and nothing it does
 * says anything about what is in the vault.
 */

/** Where the cat's pupils look. */
enum class Glance { AHEAD, LEFT, RIGHT }

/** What the cat is doing. */
sealed interface CatPose {
    /** The face on the Ember disc: the app's own mark. */
    data object Face : CatPose

    /** Sitting, its tail wrapped round its paws. */
    data class Sitting(val glance: Glance = Glance.AHEAD) : CatPose

    /** Peeking over a ledge. */
    data class Peeking(val glance: Glance = Glance.AHEAD) : CatPose

    /** Curled up asleep. It never moves. */
    data object Asleep : CatPose

    /**
     * The face with its paws, which come up over its eyes while [covering].
     * **Only a Boolean** ("is something being typed"), never what is typed or
     * how much of it (DESIGN.md principle 4).
     */
    data class CoveringEyes(val covering: Boolean) : CatPose

    /**
     * One of the eight approved moods on the orange circle (P36.5, `CatMoods.kt`). Ember only, and it takes
     * **only a mood's name**: nothing about the vault, the area or what is typed.
     */
    data class Mood(val mood: CatMood) : CatPose
}

/** How far up the paws are: all the way over the eyes, or out of sight. */
internal fun pawsLift(covering: Boolean): Float = if (covering) 1f else 0f

/** The size a pose is drawn at unless the caller gives another. */
internal fun catSize(pose: CatPose): DpSize = when (pose) {
    is CatPose.Peeking -> DpSize(170.dp, 136.dp)
    CatPose.Asleep -> DpSize(180.dp, 126.dp)
    else -> DpSize(150.dp, 150.dp)
}

/** The box a pose's shapes are drawn in, in the boards' own units. */
private fun artBox(pose: CatPose): Size = when (pose) {
    is CatPose.Peeking -> Size(100f, 80f)
    CatPose.Asleep -> Size(120f, 84f)
    else -> Size(100f, 100f)
}

/** The moving parts: how open the eyes are (1 is open), the tail's turn in degrees, the peek's bob. */
private class CatMotion(val blink: () -> Float, val tail: () -> Float, val bob: () -> Float)

private val STILL = CatMotion(blink = { 1f }, tail = { 0f }, bob = { 0f })

/** A blink every 5.5 s, a tail flick every 4 s, a slow bob every 4.5 s (the boards' timings). */
@Composable
private fun movingCat(): CatMotion {
    val transition = rememberInfiniteTransition(label = "cat")
    val blink by transition.animateFloat(
        1f,
        1f,
        infiniteRepeatable(
            keyframes {
                durationMillis = 5_500
                1f at 5_060
                0.08f at 5_225
                1f at 5_390
            },
        ),
        label = "blink",
    )
    val tail by transition.animateFloat(
        0f,
        0f,
        infiniteRepeatable(
            keyframes {
                durationMillis = 4_000
                0f at 2_800 using FastOutSlowInEasing
                -8f at 3_200 using FastOutSlowInEasing
                4f at 3_600 using FastOutSlowInEasing
            },
        ),
        label = "tail",
    )
    val bob by transition.animateFloat(
        0f,
        0f,
        infiniteRepeatable(
            keyframes {
                durationMillis = 4_500
                0f at 0 using FastOutSlowInEasing
                5f at 2_025
                5f at 2_475 using FastOutSlowInEasing
            },
        ),
        label = "bob",
    )
    // Read through functions, so only the drawing is redone each frame.
    return CatMotion({ blink }, { tail }, { bob })
}

private val FUR = Brand.Cat
private val EYE_CENTRE = Color(0xFFFFE08A)
private val EYE_EDGE = Color(0xFFFFB13B)

/** The warm edge that lifts black fur off a dark page. */
private val RIM = Color(0xFFFFBE8C)
private val GLOW = Color(0xFFFF783C)
private val LEDGE = Color(0xFF3A2C26)

private fun path(data: String): Path = PathParser().parsePathString(data).toPath()

/** The shapes, parsed once for each cat on screen. */
internal class CatShapes {
    val leftEar = path("M27 47L28 19Q29 15 33 18L47 33Z")
    val rightEar = path("M73 47L72 19Q71 15 67 18L53 33Z")
    val largeEars = listOf(leftEar, rightEar).map { ear ->
        Path().apply {
            addPath(ear)
            transform(Matrix().apply { scale(EARS_LARGE, EARS_LARGE) })
        }
    }
    val closedEyes = path("M33 58Q40 63 47 58M53 58Q60 63 67 58")
    val body = path("M38 50C30 59 27 74 30 87Q31 91 37 91H63Q69 91 70 87C73 74 70 59 62 50Z")
    val tail = path("M66 85C80 84 83 92 71 93Q59 94.5 48 91.5")
    val leftPaw = path("M38.5 91Q38.5 85.5 44 85.5Q49 85.5 49 91Z")
    val rightPaw = path("M51 91Q51 85.5 56 85.5Q61.5 85.5 61.5 91Z")
    val sleepingTail = path("M96 66Q110 72 98 80Q80 84 58 80")
    val zees = path("M86.5 28.5H91.5L86.5 34H91.5M94.5 19.5H98L94.5 23.5H98")
}

/** How much larger [CatShapes.largeEars] are than the ears: past any size the head is drawn at. */
private const val EARS_LARGE = 8f

/** Where the tail leaves the body: it turns about this point. */
private val TAIL_ROOT = Offset(66f, 85f)

/** The glow's rings: how far each reaches past the shape, and how strong it is. */
private val GLOW_RINGS = listOf(
    8f to 0.014f, 6.8f to 0.018f, 5.6f to 0.022f, 4.5f to 0.027f,
    3.5f to 0.033f, 2.6f to 0.042f, 1.7f to 0.055f, 0.9f to 0.07f,
)

/**
 * The cat in [pose]. It blinks, flicks its tail or bobs as the pose allows,
 * and holds still when the system's "Remove animations" setting is on.
 */
@Composable
fun Cat(
    pose: CatPose,
    modifier: Modifier = Modifier,
    /** P36.12: false leaves out the Ember disc of [CatPose.CoveringEyes], for the lock screen's door, which is one. */
    disc: Boolean = true,
    /** It never moves: a picture beside a title. */
    still: Boolean = false,
) {
    if (pose is CatPose.Mood) {
        MoodCat(pose.mood, modifier.size(catSize(pose)))
        return
    }
    val shapes = remember { CatShapes() }
    val motion = if (pose != CatPose.Asleep && !still && animationsOn()) movingCat() else STILL
    val lift by animateFloatAsState(
        pawsLift(pose is CatPose.CoveringEyes && pose.covering),
        VaultMotion.bounce(),
        label = "paws",
    )
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(catSize(pose)).clearAndSetSemantics { }) {
        val bare = !disc && pose is CatPose.CoveringEyes
        val box = if (bare) HEAD_BOX else artBox(pose)
        val scale = min(size.width / box.width, size.height / box.height)
        withTransform({
            translate((size.width - box.width * scale) / 2, (size.height - box.height * scale) / 2)
            scale(scale, scale, Offset.Zero)
        }) {
            when (pose) {
                CatPose.Face -> face(shapes, motion.blink(), lift = 0f)
                is CatPose.CoveringEyes -> if (bare) head(shapes, motion.blink(), lift, to = Offset(32f, 36f), scale = 1f) else face(shapes, motion.blink(), lift)
                is CatPose.Sitting -> sitting(shapes, pose.glance, motion)
                is CatPose.Peeking -> peeking(shapes, pose.glance, motion)
                CatPose.Asleep -> asleep(shapes, quiet)
                is CatPose.Mood -> Unit // drawn by MoodCat above
            }
        }
    }
}

/** Maps the head's own units into the pose's box: [to] is where [from] lands, at [scale]. */
private inline fun DrawScope.place(to: Offset, scale: Float, from: Offset, draw: DrawScope.() -> Unit) {
    withTransform({
        translate(to.x - from.x * scale, to.y - from.y * scale)
        scale(scale, scale, Offset.Zero)
    }) { draw() }
}

/** The head's silhouette, widened by [reach] for the glow. */
private fun DrawScope.headGlow(s: CatShapes, reach: Float, color: Color) {
    val line = Stroke(3f + reach * 2, join = StrokeJoin.Round)
    drawPath(s.leftEar, color, style = line)
    drawPath(s.rightEar, color, style = line)
    drawOval(color, Offset(22f - reach, 33f - reach), Size(56f + reach * 2, 48f + reach * 2))
}

private fun DrawScope.headFur(s: CatShapes) {
    // P36.12: Android 8 stretches a small path's picture under a scaled canvas, which leaves soft edges, so the ears are
    // drawn from outlines made large, on a canvas shrunk by as much.
    val line = Stroke(3f * EARS_LARGE, join = StrokeJoin.Round)
    withTransform({ scale(1f / EARS_LARGE, 1f / EARS_LARGE, Offset.Zero) }) {
        for (ear in s.largeEars) {
            drawPath(ear, FUR)
            drawPath(ear, FUR, style = line)
        }
    }
    drawOval(FUR, Offset(22f, 33f), Size(56f, 48f))
}

/** The two open eyes, shut to [blink] of their height and faded to [alpha]. */
private fun DrawScope.eyes(glance: Glance, blink: Float, alpha: Float = 1f) {
    val look = when (glance) {
        Glance.AHEAD -> 0f
        Glance.LEFT -> -2.2f
        Glance.RIGHT -> 2.2f
    }
    for (x in listOf(40f, 60f)) {
        withTransform({ scale(1f, blink, Offset(x, 57f)) }) {
            val iris = Brush.radialGradient(listOf(EYE_CENTRE, EYE_EDGE), center = Offset(x - 1.5f, 54.7f), radius = 11.4f)
            drawCircle(iris, 7.6f, Offset(x, 57f), alpha = alpha)
            drawCircle(FUR, 3.5f, Offset(x + look, 57.8f), alpha = alpha)
            drawCircle(Color.White, 1.7f, Offset(x - 2.4f, 54.2f), alpha = alpha)
        }
    }
}

/** A paw: fur with a warm rim. */
private fun DrawScope.paw(shape: Path) {
    drawPath(shape, FUR)
    drawPath(shape, RIM, alpha = 0.55f, style = Stroke(0.9f))
}

/** The two paws over the eyes, [lift] of the way up (drawn in the head's own units). */
private fun DrawScope.pawsOverEyes(lift: Float) {
    val up = lift.coerceIn(0f, 1f)
    if (up <= 0f) return
    // They rise from just below; the spring may carry them a little past the eyes.
    for (x in listOf(40f, 60f)) {
        val corner = Offset(x - 11f, 48f + (1f - lift) * 14f)
        drawOval(FUR, corner, Size(22f, 18f), alpha = up)
        drawOval(RIM, corner, Size(22f, 18f), alpha = 0.6f * up, style = Stroke(1.5f))
        // Two toe lines, so they read as paws.
        for (toe in listOf(-3.6f, 3.6f)) {
            val top = Offset(x + toe, corner.y + 1.4f)
            drawLine(RIM, top, top + Offset(0f, 4.6f), strokeWidth = 1.3f, cap = StrokeCap.Round, alpha = 0.6f * up)
        }
    }
}

/** The blink at [ms] into the endless loop (the boards' 5.5 s keyframes), for a clock that can pause. */
internal fun catBlinkAt(ms: Long): Float {
    val t = (ms % 5_500L).toInt()
    return when {
        t < 5_060 -> 1f
        t < 5_225 -> 1f + (0.08f - 1f) * ((t - 5_060) / 165f)
        t < 5_390 -> 0.08f + (1f - 0.08f) * ((t - 5_225) / 165f)
        else -> 1f
    }
}

/** The tail's turn in degrees at [ms] into the endless loop (the boards' 4 s flick), for a clock that can pause. */
internal fun catTailAt(ms: Long): Float {
    val t = (ms % 4_000L).toInt()
    return when {
        t < 2_800 -> 0f
        t < 3_200 -> -8f * FastOutSlowInEasing.transform((t - 2_800) / 400f)
        t < 3_600 -> -8f + 12f * FastOutSlowInEasing.transform((t - 3_200) / 400f)
        else -> 4f * (1f - (t - 3_600) / 400f)
    }
}

private fun DrawScope.face(s: CatShapes, blink: Float, lift: Float) {
    drawCircle(
        Brush.linearGradient(listOf(Brand.GradientStart, Brand.GradientEnd), start = Offset(2f, 2f), end = Offset(98f, 98f)),
        radius = 48f,
        center = Offset(50f, 50f),
    )
    head(s, blink, lift, to = Offset(50f, 51f), scale = 0.86f)
}

/** The head alone, a little room round it. */
private val HEAD_BOX = Size(64f, 72f)

/** The head with its eyes, or its paws over them, its middle at [to]. */
private fun DrawScope.head(s: CatShapes, blink: Float, lift: Float, to: Offset, scale: Float) {
    val up = lift.coerceIn(0f, 1f)
    place(to = to, scale = scale, from = Offset(50f, 48f)) {
        headFur(s)
        eyes(Glance.AHEAD, blink, alpha = 1f - up)
        pawsOverEyes(lift)
    }
}

private fun DrawScope.sitting(s: CatShapes, glance: Glance, motion: CatMotion) =
    sittingCat(s, glance, motion.blink(), motion.tail(), lift = 0f, ground = true)

/**
 * The sitting cat (N1) in its 100-unit box: [blink] and [tail] from the caller's clock, the paws [lift]ed over its
 * eyes (1 is all the way), and the Ember ground oval under it only when [ground]. The onboarding picture draws it
 * beside the laptop (P22.16).
 */
internal fun DrawScope.sittingCat(s: CatShapes, glance: Glance, blink: Float, tail: Float, lift: Float = 0f, ground: Boolean = false, glows: Boolean = true) {
    if (ground) drawOval(Brand.Ember, Offset(20f, 91.5f), Size(60f, 7f), alpha = 0.35f)
    for ((reach, strength) in if (glows) GLOW_RINGS else emptyList()) {
        val glow = GLOW.copy(alpha = strength)
        drawPath(s.body, glow, style = Stroke(reach * 2, join = StrokeJoin.Round))
        place(to = Offset(50f, 33f), scale = 0.72f, from = Offset(50f, 50f)) { headGlow(s, reach, glow) }
    }
    drawPath(s.body, FUR)
    withTransform({ rotate(tail, TAIL_ROOT) }) {
        // The rim shows the tail where it lies across the body.
        drawPath(s.tail, RIM, alpha = 0.22f, style = Stroke(7.4f, cap = StrokeCap.Round))
        drawPath(s.tail, FUR, style = Stroke(6f, cap = StrokeCap.Round))
    }
    paw(s.leftPaw)
    paw(s.rightPaw)
    place(to = Offset(50f, 33f), scale = 0.72f, from = Offset(50f, 50f)) {
        headFur(s)
        eyes(glance, blink, alpha = 1f - lift.coerceIn(0f, 1f))
        pawsOverEyes(lift)
    }
}

/**
 * The peeking cat with no ledge of its own (the website's `CatPop`, P31): it comes up from behind the caller's edge,
 * which is at y=63 of its 100 units, [drop] units down while it pops, with its paws over the edge at [paws] strength.
 */
internal fun DrawScope.popCat(s: CatShapes, glance: Glance, blink: Float, drop: Float = 0f, paws: Float = 1f) {
    clipRect(-30f, -60f, 130f, 63f) {
        withTransform({ translate(0f, drop) }) {
            place(to = Offset(50f, 44f), scale = 0.85f, from = Offset(50f, 55f)) {
                headFur(s)
                eyes(glance, blink)
            }
        }
    }
    for (x in listOf(29f, 71f)) {
        drawOval(FUR, Offset(x - 7.5f, 58f), Size(15f, 10f), alpha = paws)
        drawOval(RIM, Offset(x - 7.5f, 58f), Size(15f, 10f), alpha = 0.55f * paws, style = Stroke(0.9f))
    }
}

private fun DrawScope.peeking(s: CatShapes, glance: Glance, motion: CatMotion) {
    withTransform({ translate(0f, motion.bob()) }) {
        place(to = Offset(50f, 44f), scale = 0.85f, from = Offset(50f, 55f)) {
            for ((reach, strength) in GLOW_RINGS) headGlow(s, reach, GLOW.copy(alpha = strength))
            headFur(s)
            eyes(glance, motion.blink())
        }
    }
    // The ledge hides the chin; the paws hold on to it.
    drawRoundRect(LEDGE, Offset(4f, 62f), Size(92f, 16f), CornerRadius(6f))
    drawRoundRect(RIM, Offset(9f, 62f), Size(82f, 2f), CornerRadius(1f), alpha = 0.25f)
    for (x in listOf(29f, 71f)) {
        drawOval(FUR, Offset(x - 7.5f, 58f), Size(15f, 10f))
        drawOval(RIM, Offset(x - 7.5f, 58f), Size(15f, 10f), alpha = 0.55f, style = Stroke(0.9f))
    }
}

private fun DrawScope.asleep(s: CatShapes, quiet: Color) {
    drawOval(Brand.Ember, Offset(12f, 75.5f), Size(100f, 9f), alpha = 0.4f)
    for ((reach, strength) in GLOW_RINGS) {
        val glow = GLOW.copy(alpha = strength)
        drawOval(glow, Offset(32f - reach, 51f - reach), Size(68f + reach * 2, 30f + reach * 2))
        place(to = Offset(38f, 54f), scale = 0.5f, from = Offset(50f, 57f)) { headGlow(s, reach * 2, glow) }
    }
    drawPath(s.sleepingTail, FUR, style = Stroke(6f, cap = StrokeCap.Round))
    drawOval(FUR, Offset(32f, 51f), Size(68f, 30f))
    place(to = Offset(38f, 54f), scale = 0.5f, from = Offset(50f, 57f)) {
        // A thin rim keeps the head apart from the body behind it.
        drawOval(RIM, Offset(22f, 33f), Size(56f, 48f), alpha = 0.18f, style = Stroke(5f))
        headFur(s)
        drawPath(s.closedEyes, Brand.Amber, style = Stroke(2.6f, cap = StrokeCap.Round))
    }
    drawPath(s.zees, quiet, style = Stroke(1.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/* ---- Empty states ---- */

private const val SMALL_CAT = 0.66f

/**
 * A screen or list with nothing in it: the cat in [pose], with a small [bubble]
 * icon floating beside it, the [title], what to do about it, and [actions].
 * A whole screen's state [rises] into place. One inside a list or grid, under
 * chips or a search, holds still: there it shares the screen with plaintext,
 * and would rise again each time it scrolled back. Either way it leaves at once.
 */
@Composable
internal fun EmptyState(
    pose: CatPose,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    bubble: ImageVector? = null,
    rises: Boolean = true,
    /** A smaller cat and closer gaps, where something above leaves less room. */
    small: Boolean = false,
    /** P36.14: closer still, on the shortest phones, with [shortCat] in place of the pose's own size. */
    snug: Boolean = false,
    shortCat: Dp? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(modifier.widthIn(max = 480.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(if (rises) Modifier.riseIn(0) else Modifier) {
            Cat(
                pose,
                when {
                    shortCat != null -> Modifier.size(shortCat)
                    small || snug -> Modifier.size(catSize(pose) * SMALL_CAT)
                    else -> Modifier
                },
            )
            // A mood says it with its own props, and the bubble would cover its ears and z's.
            if (bubble != null && pose !is CatPose.Mood) Bubble(bubble, Modifier.align(Alignment.TopEnd).offset(x = 26.dp, y = 14.dp))
        }
        Spacer(Modifier.height(if (snug) 4.dp else if (small) 8.dp else 20.dp))
        Column((if (rises) Modifier.riseIn(1) else Modifier).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            if (body != null) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = if (snug) 4.dp else 8.dp).widthIn(max = 320.dp),
                )
            }
        }
        if (actions != null) {
            Spacer(Modifier.height(if (snug) 10.dp else if (small) 16.dp else 24.dp))
            Column(
                (if (rises) Modifier.riseIn(2) else Modifier).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (snug) 8.dp else 10.dp),
                content = actions,
            )
        }
    }
}

/** The floating icon beside the cat; still when animations are removed. */
@Composable
private fun Bubble(icon: ImageVector, modifier: Modifier) {
    val float = if (animationsOn()) {
        val transition = rememberInfiniteTransition(label = "bubble")
        transition.animateFloat(
            0f,
            0f,
            infiniteRepeatable(
                keyframes {
                    durationMillis = 3_200
                    0f at 0 using FastOutSlowInEasing
                    -6f at 1_600 using FastOutSlowInEasing
                },
            ),
            label = "float",
        )
    } else {
        null
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainer,
        contentColor = scheme.primary,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.graphicsLayer { translationY = (float?.value ?: 0f).dp.toPx() }.size(52.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp)) }
    }
}
