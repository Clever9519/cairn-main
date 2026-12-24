package com.cairnlabs.core.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.animationsOn
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * The approved mascot set v3 (P36.5), ported number for number from docs/design/mascot-draft/moods-v3.py and
 * docs/brand/cairn/cairn-logo-asleep.svg, in their 100 x 100 box. A mood is a tree of shapes, so that
 * `CatMoodDrawingTest` can write it out and compare it with the source drawing. A mood takes its name and nothing else.
 */

/** The eight approved moods. */
enum class CatMood { HELLO, SAVED, NOT_LOOKING, ON_GUARD, SAY_CHEESE, CAREFUL, NOTHING_FOUND, ASLEEP }

/** A screen's cat: the old [old] pose in the original look (and on iPhone), the [mood] in Ember. */
@Composable
internal fun catPose(old: CatPose, mood: CatMood): CatPose = if (emberUi()) CatPose.Mood(mood) else old

/* ---- The shapes ---- */

internal enum class CatInk { FUR, CREAM, AMBER, ORANGE, RIM, MITT, WHITE, DISC, EYE }

internal sealed interface CatGeom {
    data class Line(val d: String) : CatGeom {
        /** Parsed when first drawn. */
        val path by lazy { PathParser().parsePathString(d).toPath() }
    }
    data class Circle(val cx: Float, val cy: Float, val r: Float) : CatGeom
    data class Ellipse(val cx: Float, val cy: Float, val rx: Float, val ry: Float) : CatGeom
    data class Box(val x: Float, val y: Float, val w: Float, val h: Float, val rx: Float) : CatGeom
}

/** An outline: [alpha] multiplies the ink's own; [round] is round caps, and round joins when [joined]. */
internal data class CatPen(val ink: CatInk, val width: Float, val round: Boolean = true, val joined: Boolean = round, val alpha: Float = 1f)

internal sealed interface CatStep {
    data class Shift(val x: Float, val y: Float) : CatStep
    data class Turn(val degrees: Float, val x: Float = 0f, val y: Float = 0f) : CatStep
    data class Grow(val by: Float) : CatStep
}

/** The parts that move, each about its own point. */
internal enum class CatPart(val x: Float, val y: Float) {
    TAIL(66f, 88f), SAVED_TAIL(62f, 74f), ASK_TAIL(81f, 77f), LOOK_TAIL(35f, 87f),
    EYES(50f, 57f), PAW(36f, 67f), JUMP(50f, 90f), SHADOW(50f, 92f), LOOK(60f, 60f),
}

internal sealed interface CatNode {
    data class Group(val steps: List<CatStep>, val part: CatPart?, val children: List<CatNode>) : CatNode
    data class Shape(val geom: CatGeom, val fill: CatInk?, val pen: CatPen? = null, val alpha: Float = 1f) : CatNode
}

private fun at(vararg steps: CatStep, children: List<CatNode>) = CatNode.Group(steps.toList(), null, children)
private fun part(part: CatPart, vararg children: CatNode) = CatNode.Group(emptyList(), part, children.toList())
private fun move(x: Float, y: Float) = CatStep.Shift(x, y)
private fun turn(degrees: Float, x: Float = 0f, y: Float = 0f) = CatStep.Turn(degrees, x, y)

private fun fill(d: String, ink: CatInk = CatInk.FUR) = CatNode.Shape(CatGeom.Line(d), ink)
private fun line(d: String, ink: CatInk, width: Float, joined: Boolean = true) =
    CatNode.Shape(CatGeom.Line(d), null, CatPen(ink, width, joined = joined))
private fun dot(cx: Float, cy: Float, r: Float, ink: CatInk) = CatNode.Shape(CatGeom.Circle(cx, cy, r), ink)
private fun oval(cx: Float, cy: Float, rx: Float, ry: Float, ink: CatInk = CatInk.FUR) = CatNode.Shape(CatGeom.Ellipse(cx, cy, rx, ry), ink)
private fun box(x: Float, y: Float, w: Float, h: Float, rx: Float, ink: CatInk) = CatNode.Shape(CatGeom.Box(x, y, w, h, rx), ink)

private fun two(value: Float): Float = (value * 100).roundToInt() / 100f

private fun eye(x: Float, dx: Float = 0f, dy: Float = 0f, r: Float = 7.6f, p: Float = 3.5f, h: Float = 54.2f): List<CatNode> = listOf(
    dot(x, 57f, r, CatInk.EYE),
    dot(x + dx, 57.8f + dy, p, CatInk.FUR),
    dot(two(x - 2.4f + dx * 0.3f), two(h + dy * 0.3f), if (r < 8) 1.67f else 2.1f, CatInk.WHITE),
)

/** A happy, closed eye. */
private fun arc(x: Float) = CatNode.Shape(
    CatGeom.Line("M${x - 7.2f} 59.5 Q$x 51 ${x + 7.2f} 59.5"), null, CatPen(CatInk.AMBER, 3.6f, joined = false),
)

private fun ear(left: Boolean, degrees: Float): CatNode {
    val d = if (left) "M27 47 L28 19 Q29 15 33 18 L47 33 Z" else "M73 47 L72 19 Q71 15 67 18 L53 33 Z"
    return at(
        turn(degrees, if (left) 46f else 54f, 34f),
        children = listOf(CatNode.Shape(CatGeom.Line(d), CatInk.FUR, CatPen(CatInk.FUR, 3f, round = false, joined = true))),
    )
}

/** The logo's own head. */
private fun head(
    eyes: List<CatNode>, tilt: Float = 0f, earLeft: Float = 0f, earRight: Float = 0f, dx: Float = 0f, dy: Float = 0f,
): CatNode = at(
    move(dx, dy), turn(tilt, 50f, 52f),
    children = listOf(
        at(
            move(50f, 33f), CatStep.Grow(0.72f), move(-50f, -50f),
            children = listOf(ear(true, earLeft), ear(false, earRight), oval(50f, 57f, 28f, 24f), part(CatPart.EYES, *eyes.toTypedArray())),
        ),
    ),
)

private const val TORSO_D = "M38 50 C30 59 27 74 30 87 Q31 91 37 91 H63 Q69 91 70 87 C73 74 70 59 62 50 Z"
private const val LOW_TAIL = "M66 85 C80 84 83 92 71 93 Q59 94.5 48 91.5"
private const val UP_TAIL = "M65 86 C80 86 84 76 80.5 67 C78 60 82 54 87 57"

private fun tail(d: String, about: CatPart = CatPart.TAIL, joined: Boolean = true) =
    part(about, line(d, CatInk.FUR, 6f, joined))

private val FEET: List<CatNode>
    get() = listOf("M38.5 91 Q38.5 85.5 44 85.5 Q49 85.5 49 91 Z", "M51 91 Q51 85.5 56 85.5 Q61.5 85.5 61.5 91 Z")
        .map { CatNode.Shape(CatGeom.Line(it), CatInk.FUR, CatPen(CatInk.RIM, 0.9f, round = false, alpha = 0.6f)) }

/** A foreleg: wide at the shoulder, narrowing to the wrist, then a round paw with two toe lines. */
private fun leg(
    x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, w0: Float, w1: Float, toes: CatInk = CatInk.RIM,
): List<CatNode> {
    val left = mutableListOf<String>()
    val right = mutableListOf<String>()
    var dx = 0f
    var dy = 0f
    for (i in 0..18) {
        val t = i / 18f
        val x = (1 - t) * (1 - t) * x0 + 2 * t * (1 - t) * x1 + t * t * x2
        val y = (1 - t) * (1 - t) * y0 + 2 * t * (1 - t) * y1 + t * t * y2
        dx = 2 * (1 - t) * (x1 - x0) + 2 * t * (x2 - x1)
        dy = 2 * (1 - t) * (y1 - y0) + 2 * t * (y2 - y1)
        val n = hypot(dx, dy).let { if (it == 0f) 1f else it }
        val w = (w0 + (w1 - w0) * (1 - (1 - t).pow(1.6f))) / 2
        left += "${two(x - dy / n * w)} ${two(y + dx / n * w)}"
        right += "${two(x + dy / n * w)} ${two(y - dx / n * w)}"
    }
    val angle = ((atan2(dy, dx) * 180 / kotlin.math.PI.toFloat() + 90) * 10).roundToInt() / 10f
    val r = w1 / 2 * 1.2f
    val toe = "M${two(-r * 0.36f)} ${two(-r * 1.32f)}v${two(r * 0.62f)}M${two(r * 0.36f)} ${two(-r * 1.32f)}v${two(r * 0.62f)}"
    return listOf(
        fill("M" + (left + right.reversed()).joinToString(" L") + "Z"),
        at(
            move(x2, y2), turn(angle),
            children = listOf(
                oval(0f, two(-r * 0.35f), two(r * 1.08f), two(r * 1.12f)),
                line(toe, toes, 1f, joined = false),
            ),
        ),
    )
}

private fun open(dx: Float = 0f, dy: Float = 0f, r: Float, p: Float, h: Float, left: Float, right: Float) =
    eye(left, dx, dy, r, p, h) + eye(right, dx, dy, r, p, h)

private fun hello(): List<CatNode> = listOf(
    at(
        move(3f, 0f),
        children = listOf(tail(UP_TAIL), at(turn(-4f, 50f, 91f), children = listOf(fill(TORSO_D)))) + FEET + listOf(
            head(open(0.3f, 0f, 8.8f, 4.5f, 53.8f, 39.6f, 60.4f), tilt = -9f, dx = -2f, dy = 0.5f),
            part(CatPart.PAW, *leg(38f, 68f, 24f, 68f, 20.5f, 52.5f, 18f, 10.5f).toTypedArray()),
        ),
    ),
)

private fun saved(): List<CatNode> = listOf(
    part(CatPart.SHADOW, CatNode.Shape(CatGeom.Ellipse(50f, 92f, 16f, 2f), CatInk.FUR, alpha = 0.28f)),
    part(
        CatPart.JUMP,
        *(
            listOf<CatNode>(tail("M60 74 C74 78 79 74 80 67 C81 61 87 61 88 65", CatPart.SAVED_TAIL, joined = false)) +
                leg(43f, 71f, 39f, 79f, 35f, 82f, 15f, 10f) +
                leg(57f, 71f, 61f, 79f, 65f, 82f, 15f, 10f) +
                fill("M39 48 C33 54 30.5 64 32 71 C33.5 79 41 82 50 82 C59 82 66.5 79 68 71 C69.5 64 67 54 61 48 Z") +
                leg(41f, 62f, 26f, 61f, 22f, 46f, 18f, 10.5f) +
                leg(59f, 62f, 74f, 61f, 78f, 46f, 18f, 10.5f) +
                head(listOf(arc(40f), arc(60f)), dy = -1.5f, earLeft = -5f, earRight = 5f)
            ).toTypedArray(),
    ),
)

private fun mitt(x: Float, y: Float, degrees: Float) = at(
    move(x, y), turn(degrees),
    children = listOf(
        fill("M-6.6 15 C-7.6 8 -7.6 4 -7.4 0 C-7 -8.6 7 -8.6 7.4 0 C7.6 4 7.6 8 6.6 15 Z"),
        line("M-6.9 11 C-7.6 7 -7.6 4 -7.4 0 C-7 -8.6 7 -8.6 7.4 0 C7.6 4 7.6 7 6.9 11", CatInk.MITT, 1.4f, joined = false),
        line("M-2.4 -4.9v3.4M2.4 -4.9v3.4", CatInk.MITT, 1.4f, joined = false),
    ),
)

private fun notLooking(): List<CatNode> = listOf(
    at(
        move(48.5f, 53f), CatStep.Grow(0.91f), move(-53.5f, -54f),
        children = listOf(
            tail("M81 77 C94 77 96 68 91.5 62 C88 57 92 52 95.5 55", CatPart.ASK_TAIL),
            fill("M36 58 C44 44 58 36.5 68 40 C81 45 88 60 86 75 C85.6 81 80 82 74 82 H27 C20 82 17 80 17 75.5 Q17 70 23 66 Z"),
            at(
                move(-13f, 18.5f),
                children = listOf(
                    head(emptyList(), tilt = -3f, earLeft = -14f, earRight = 14f),
                    mitt(41.4f, 42f, 9f),
                    mitt(57.8f, 42f, -9f),
                ),
            ),
        ),
    ),
)

private fun hook(x: Float, y: Float, degrees: Float) = at(
    move(x, y), turn(degrees),
    children = listOf(
        fill("M-5.6 -1 Q-5.6 5.4 0 5.4 Q5.6 5.4 5.6 -1 Q5 -5.6 0 -5.6 Q-5 -5.6 -5.6 -1 Z"),
        line("M-1.9 2v3.2M1.9 2v3.2", CatInk.CREAM, 0.9f, joined = false),
    ),
)

private fun onGuard(): List<CatNode> {
    // Cheeks pushed up: smiling eyes.
    val eyes = open(0.3f, -1.4f, 8.6f, 4.3f, 53.6f, 39.8f, 60.2f) + oval(39.8f, 70.4f, 10f, 8.4f) + oval(60.2f, 70.4f, 10f, 8.4f)
    return listOf(
        tail("M66 87 C82 87 86 78 82 70 C79 64 82 58 86 57"),
        fill(TORSO_D),
        line("M40 62 Q31 60 35 60.5", CatInk.FUR, 10f),
        line("M60 62 Q69 60 65 60.5", CatInk.FUR, 10f),
        fill("M50 57 L69 61 V73 C69 83.5 60.5 90 50 94 C39.5 90 31 83.5 31 73 V61 Z", CatInk.CREAM),
        line("M42 76 l5.8 5.8 l10.8 -11.4", CatInk.ORANGE, 4.6f),
        hook(35.9f, 62.3f, 4f),
        hook(64.1f, 62.3f, -4f),
        head(eyes, tilt = -4f, dx = -0.5f, dy = 0.4f),
    )
}

private fun sayCheese(): List<CatNode> {
    val camera = listOf(
        box(43f, 52f, 14f, 9f, 2.8f, CatInk.CREAM),
        box(31f, 56.5f, 38f, 25.5f, 6f, CatInk.CREAM),
        dot(50f, 69.2f, 9f, CatInk.FUR),
        dot(50f, 69.2f, 5f, CatInk.ORANGE),
        dot(48.2f, 67.3f, 1.4f, CatInk.CREAM),
    )
    return listOf(tail(UP_TAIL), at(turn(3f, 50f, 91f), children = listOf(fill(TORSO_D)))) + FEET + listOf(
        head(eye(39.8f, 0.3f, 0f, 8.6f, 4.4f, 53.8f) + arc(60f), tilt = 8f, dx = 2f, dy = -1f),
        at(
            move(-1f, 1f), turn(-5f, 50f, 70f),
            children = listOf(
                fill("M39 56 C29 58 24 66 25.5 73 Q27 79 33 78 L40 70 Z"),
                fill("M61 56 C71 58 76 66 74.5 73 Q73 79 67 78 L60 70 Z"),
            ) + camera + hook(33f, 73f, -90f) + hook(67f, 73f, 90f),
        ),
    )
}

private fun careful(): List<CatNode> {
    val eyes = open(1f, 0.2f, 8.6f, 4.8f, 54f, 40f, 60f) +
        fill("M28 54.6 L28 44 H48 L44 47.4 Z") + fill("M72 54.6 L72 44 H52 L56 47.4 Z")
    val lines = listOf(Triple(70.5f, 65.5f, 6f), Triple(70.5f, 71.2f, 6f), Triple(70.5f, 76.9f, 6f), Triple(70.5f, 82.6f, 3.6f))
        .flatMap { (x, y, w) ->
            listOf(dot(x, y, 1.25f, CatInk.ORANGE), line("M${x + 3.2f} ${y}h$w", CatInk.FUR, 1.9f, joined = false))
        }
    return listOf(
        at(
            move(-5f, 0f),
            children = listOf(
                tail(LOW_TAIL),
                at(turn(-3f, 50f, 91f), children = listOf(fill("M37 54 C29 62 27 75 29 87 Q30 91 37 91 H63 Q69 91 70 87 C72 75 70 62 63 54 Z"))),
            ) + FEET + head(eyes, tilt = -6f, dx = -1f, dy = 3.5f, earLeft = -9f, earRight = 9f),
        ),
        at(move(1.5f, -5f), turn(7f, 73f, 75f), children = listOf<CatNode>(box(62.5f, 60.5f, 20f, 28f, 2.8f, CatInk.CREAM)) + lines),
        at(children = leg(50f, 70f, 57f, 63f, 62.5f, 68.5f, 18f, 10.5f, CatInk.CREAM)),
    )
}

private fun nothingFound(): List<CatNode> {
    val glass = at(
        turn(9f, 60f, 38f),
        children = listOf(
            line("M66.5 47 L74.5 61", CatInk.CREAM, 4f, joined = false),
            dot(60.6f, 37.4f, 11.4f, CatInk.FUR),
            dot(60.6f, 37.4f, 9f, CatInk.EYE),
            dot(60.9f, 38.3f, 4.6f, CatInk.FUR),
            dot(57.6f, 34.2f, 2f, CatInk.WHITE),
            CatNode.Shape(CatGeom.Circle(60.6f, 37.4f, 11.4f), null, CatPen(CatInk.CREAM, 3f, round = false)),
        ),
    )
    return listOf(
        tail("M35 87 C22 88 17 81 19.5 74 C22 67.5 12.5 67 13.5 60 C14.5 54 22.5 54.5 22.5 59.5", CatPart.LOOK_TAIL),
        at(turn(2f, 50f, 91f), children = listOf(fill(TORSO_D))),
    ) + FEET + listOf(
        head(eye(38f, h = 55.8f) + fill("M29 46 H48 V53.4 H29 Z"), tilt = -6f, dy = 1f),
        part(
            CatPart.LOOK,
            at(move(1f, -1f), children = listOf(glass)),
            *leg(60f, 70f, 78f, 74f, 74.5f, 61.5f, 18f, 10.5f).toTypedArray(),
        ),
    )
}

/** The logo's sleeping cat (cairn-logo-asleep.svg), with its two z's. It never moves. */
private fun asleep(): List<CatNode> = listOf(
    at(
        move(48.6f, 60f), CatStep.Grow(0.94f), move(-50f, -60f),
        children = listOf(
            fill("M34 58 C44 47 58 44 67 46.5 C79 50 85.5 62 84 74 Q83.4 79.5 77 79.5 H24.5 Q17.8 79.5 17.8 74.8 Q17.8 70 23 66 Z"),
            line("M80 73.5 C94 72.5 97 80.5 85 81.5 Q73 83 62 80", CatInk.FUR, 6f, joined = false),
            at(
                move(36f, 54.5f), CatStep.Grow(0.72f), move(-50f, -57f),
                children = listOf(
                    ear(true, 0f),
                    ear(false, 0f),
                    oval(50f, 57f, 28f, 24f),
                    line("M32.8 57 Q40 64.5 47.2 57 M52.8 57 Q60 64.5 67.2 57", CatInk.AMBER, 3.4f, joined = false),
                ),
            ),
        ) + listOf("M24.5 79.5 Q24.5 74 30.0 74 Q35.0 74 35.0 79.5 Z", "M37 79.5 Q37 74 42.5 74 Q47.5 74 47.5 79.5 Z")
            .map { CatNode.Shape(CatGeom.Line(it), CatInk.FUR, CatPen(CatInk.RIM, 0.9f, round = false, alpha = 0.6f)) },
    ),
    line("M61 25h6.4l-6.4 7.4h6.4M70.5 14.5h4.6l-4.6 5.4h4.6", CatInk.FUR, 2.2f),
)

private val DRAWINGS: Map<CatMood, Lazy<List<CatNode>>> = CatMood.entries.associateWith { mood ->
    lazy {
        val body = when (mood) {
            CatMood.HELLO -> hello()
            CatMood.SAVED -> saved()
            CatMood.NOT_LOOKING -> notLooking()
            CatMood.ON_GUARD -> onGuard()
            CatMood.SAY_CHEESE -> sayCheese()
            CatMood.CAREFUL -> careful()
            CatMood.NOTHING_FOUND -> nothingFound()
            CatMood.ASLEEP -> asleep()
        }
        listOf<CatNode>(dot(50f, 50f, 48f, CatInk.DISC)) + body
    }
}

/** A mood's drawing, the orange circle first. */
internal fun catDrawing(mood: CatMood): List<CatNode> = DRAWINGS.getValue(mood).value

/* ---- The small life ---- */

/** Where the moving parts are. The default is at rest: the source drawing itself. */
internal data class CatFrame(
    val blink: Float = 1f,
    val tail: Float = 0f,
    val paw: Float = 0f,
    val jump: Float = 0f,
    val shadow: Float = 1f,
    val lookTurn: Float = 0f,
    val lookShift: Float = 0f,
)

/** Whether [mood] moves at all: never asleep, with less movement (the phone's or the app's), or off screen. */
internal fun catMoves(mood: CatMood, animationsOn: Boolean, reduced: Boolean, onScreen: Boolean): Boolean =
    mood != CatMood.ASLEEP && animationsOn && !reduced && onScreen

private val EASE = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

/** CSS keyframes: [points] are (place in the loop, value), eased between each two. */
private fun keys(at: Float, vararg points: Pair<Float, Float>, easing: Easing = EASE): Float {
    val next = points.indexOfFirst { it.first >= at }.coerceAtLeast(1)
    val (from, a) = points[next - 1]
    val (to, b) = points[next]
    return a + (b - a) * easing.transform(((at - from) / (to - from)).coerceIn(0f, 1f))
}

/** How long Saved waits, then how long its one jump lasts. */
private const val JUMP_WAIT_MS = 200L
private const val JUMP_MS = 1_000L

/** [mood] at [ms] after it started moving (the source's 4 s loop). Saved jumps once. */
internal fun catFrame(mood: CatMood, ms: Long): CatFrame {
    if (mood == CatMood.ASLEEP) return CatFrame()
    val t = (ms % 4_000L) / 4_000f
    val jump = if (mood == CatMood.SAVED) ((ms - JUMP_WAIT_MS).toFloat() / JUMP_MS).coerceIn(0f, 1f) else 0f
    return CatFrame(
        blink = keys(t, 0f to 1f, 0.46f to 1f, 0.485f to 0.08f, 0.51f to 1f, 1f to 1f, easing = LinearEasing),
        tail = keys(t, 0f to -4f, 0.5f to 5f, 1f to -4f),
        paw = if (mood == CatMood.HELLO) {
            keys(t, 0f to 0f, 0.08f to -13f, 0.18f to 9f, 0.28f to -13f, 0.38f to 9f, 0.5f to 0f, 1f to 0f)
        } else {
            0f
        },
        jump = keys(jump, 0f to 0f, 0.15f to 2.5f, 0.5f to -3f, 0.85f to 2.5f, 1f to 0f),
        shadow = keys(jump, 0f to 1f, 0.15f to 1f, 0.5f to 0.78f, 0.85f to 1f, 1f to 1f),
        lookTurn = if (mood == CatMood.NOTHING_FOUND) keys(t, 0f to -2f, 0.5f to 3f, 1f to -2f) else 0f,
        lookShift = if (mood == CatMood.NOTHING_FOUND) keys(t, 0f to 0f, 0.5f to 2f, 1f to 0f) else 0f,
    )
}

/* ---- Drawing ---- */

/** The mood's cat. It runs a frame clock only while it moves, and only the drawing is redone each frame. */
@Composable
internal fun MoodCat(mood: CatMood, modifier: Modifier) {
    var onScreen by remember { mutableStateOf(false) }
    val running = catMoves(mood, animationsOn(), emberReduced(), onScreen)
    // Kept while still, so that Saved's jump happens once, not again after scrolling back.
    val clock = remember(mood) { mutableLongStateOf(0L) }
    LaunchedEffect(running, mood) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.longValue += (now - last) / 1_000_000L
            last = now
        }
    }
    val outlines = remember { CatOutlines() }
    Canvas(
        modifier
            .onGloballyPositioned { onScreen = !it.boundsInWindow().isEmpty }
            .clearAndSetSemantics { },
    ) {
        val frame = if (running) catFrame(mood, clock.longValue) else CatFrame()
        val scale = size.minDimension / 100f
        withTransform({
            translate((size.width - 100f * scale) / 2, (size.height - 100f * scale) / 2)
            scale(scale, scale, Offset.Zero)
        }) {
            for (node in catDrawing(mood)) node(node, frame, scale, outlines)
        }
    }
}

/**
 * P36.8: each outline at the size it is drawn, made once and kept while the cat is on screen. Android 8 and 8.1 draw
 * a path under a scaled canvas by stretching a picture of the small path, which leaves its edges soft.
 */
private class CatOutlines {
    private val made = HashMap<Pair<String, Float>, Path>()

    fun at(line: CatGeom.Line, scale: Float): Path = made.getOrPut(line.d to scale) {
        Path().apply {
            addPath(line.path)
            transform(Matrix().apply { scale(scale, scale) })
        }
    }
}

/** [scale] is how much the canvas enlarges a shape here: the fit to the cat's box, times every [CatStep.Grow]. */
private fun DrawScope.node(node: CatNode, frame: CatFrame, scale: Float, outlines: CatOutlines) {
    when (node) {
        is CatNode.Shape -> shape(node, scale, outlines)
        is CatNode.Group -> withTransform({
            for (step in node.steps) {
                when (step) {
                    is CatStep.Shift -> translate(step.x, step.y)
                    is CatStep.Turn -> rotate(step.degrees, Offset(step.x, step.y))
                    is CatStep.Grow -> scale(step.by, step.by, Offset.Zero)
                }
            }
            val part = node.part ?: return@withTransform
            val about = Offset(part.x, part.y)
            when (part) {
                CatPart.TAIL, CatPart.SAVED_TAIL, CatPart.ASK_TAIL, CatPart.LOOK_TAIL -> rotate(frame.tail, about)
                CatPart.EYES -> scale(1f, frame.blink, about)
                CatPart.PAW -> rotate(frame.paw, about)
                CatPart.JUMP -> translate(0f, frame.jump)
                CatPart.SHADOW -> scale(frame.shadow, 1f, about)
                CatPart.LOOK -> {
                    translate(frame.lookShift, 0f)
                    rotate(frame.lookTurn, about)
                }
            }
        }) {
            val inside = node.steps.fold(scale) { s, step -> if (step is CatStep.Grow) s * step.by else s }
            for (child in node.children) node(child, frame, inside, outlines)
        }
    }
}

/** An ink's flat colour; the two gradients are made in [brush]. */
internal fun catColor(ink: CatInk): Color = when (ink) {
    CatInk.FUR -> Color(0xFF120D0B)
    CatInk.CREAM -> Color(0xFFFBF5F0)
    CatInk.AMBER -> Color(0xFFFFC65C)
    CatInk.ORANGE -> Color(0xFFFF5A1F)
    CatInk.RIM -> Color(255, 190, 140, 140)
    CatInk.MITT -> Color(0xFFE0A277)
    CatInk.WHITE, CatInk.DISC, CatInk.EYE -> Color.White
}

/** As the source's gradients, which are measured across each circle's own box. */
private fun brush(ink: CatInk, geom: CatGeom): Brush? {
    val circle = geom as? CatGeom.Circle ?: return null
    return when (ink) {
        CatInk.DISC -> Brush.linearGradient(
            listOf(Color(0xFFFF5A1F), Color(0xFFFFA53A)),
            start = Offset(circle.cx - circle.r, circle.cy - circle.r),
            end = Offset(circle.cx + circle.r, circle.cy + circle.r),
        )
        CatInk.EYE -> Brush.radialGradient(
            listOf(Color(0xFFFFE08A), Color(0xFFFFB13B)),
            center = Offset(circle.cx - 0.2f * circle.r, circle.cy - 0.3f * circle.r),
            radius = 1.5f * circle.r,
        )
        else -> null
    }
}

private fun DrawScope.shape(shape: CatNode.Shape, scale: Float, outlines: CatOutlines) {
    val geom = shape.geom
    // A path is drawn already enlarged, on a canvas shrunk back by as much; its pen is enlarged with it.
    val line = (geom as? CatGeom.Line)?.takeIf { scale > 0f }?.let { outlines.at(it, scale) }
    fun put(ink: CatInk, alpha: Float, style: DrawStyle) {
        if (line == null) {
            draw(geom, ink, alpha, style)
            return
        }
        val color = catColor(ink)
        val enlarged = if (style is Stroke) Stroke(style.width * scale, style.miter, style.cap, style.join) else style
        withTransform({ scale(1f / scale, 1f / scale, Offset.Zero) }) {
            drawPath(line, color, alpha = color.alpha * alpha, style = enlarged)
        }
    }
    shape.fill?.let { put(it, shape.alpha, Fill) }
    shape.pen?.let { pen ->
        val style = Stroke(
            pen.width,
            cap = if (pen.round) StrokeCap.Round else StrokeCap.Butt,
            join = if (pen.joined) StrokeJoin.Round else StrokeJoin.Miter,
        )
        put(pen.ink, pen.alpha, style)
    }
}

private fun DrawScope.draw(geom: CatGeom, ink: CatInk, alpha: Float, style: DrawStyle) {
    val brush = brush(ink, geom)
    val color = catColor(ink)
    when (geom) {
        is CatGeom.Line -> drawPath(geom.path, color, alpha = color.alpha * alpha, style = style)
        is CatGeom.Circle -> {
            val centre = Offset(geom.cx, geom.cy)
            if (brush != null) {
                drawCircle(brush, geom.r, centre, alpha = alpha, style = style)
            } else {
                drawCircle(color, geom.r, centre, alpha = color.alpha * alpha, style = style)
            }
        }
        is CatGeom.Ellipse -> drawOval(
            color, Offset(geom.cx - geom.rx, geom.cy - geom.ry), Size(geom.rx * 2, geom.ry * 2), alpha = color.alpha * alpha, style = style,
        )
        is CatGeom.Box -> drawRoundRect(
            color, Offset(geom.x, geom.y), Size(geom.w, geom.h), CornerRadius(geom.rx), alpha = color.alpha * alpha, style = style,
        )
    }
}
