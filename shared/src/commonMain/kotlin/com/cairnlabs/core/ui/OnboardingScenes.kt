package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberReduced
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.ui.theme.animationsOn
import kotlin.math.min

/*
 * The Onboarding v3 board's pictures (P21.33), drawn from its SVGs in its own units: the person at the laptop with
 * the cat (Ready), the cloud and the two phones. Decoration only:
 * screen readers skip them, and they read nothing from the vault. Small motion (a typing hand, the cat's tail, tiles
 * falling, a marching arc) stops with the system's "Remove animations".
 */

/** What the person at the laptop is doing. */
internal enum class PersonMood {
    /** Typing, the cat sitting beside (welcome). */
    IDLE,

    /** One arm up (Ready). */
    HAPPY,
}

/** Which value screen: the website's hero, How it works and backup (P31; their art is in `onboarding/`). */
internal enum class ValueScene { HERO, HOW, SPARE_KEY }

/* ---- colours, from the board's :root ---- */

private val HOODIE = Color(0xFF3B2A22)
private val HOOD = Color(0xFF2A1D17)
private val LID = Color(0xFF1E1613)
private val SKIN = Color(0xFFF1C6A4)
private val HAIR = Color(0xFF140E0B)
private val FRAME = Color(0xFF1E1410)
private val CAT_LINE = Color(0x29FFFFFF)
private val EYE = Color(0xFF1B1530)
private val MOUTH = Color(0xFF7A3E3E)
private val FLOOR = Color(0x73FF6A2B)
private val EMBER_A = Color(0xFFFF5A1F)
private val EMBER_B = Color(0xFFFFA53A)
private val CAT_EYE = Color(0xFFFFD166)
private val PHONE = Color(0xFF141010)
private val PHONE_LINE = Color(0x29FFFFFF)
private val ROSE = Color(0xFFFF6B8B)
private val ON_EMBER = Color(0xFF1A0E07)

private fun path(data: String): Path = PathParser().parsePathString(data).toPath()

private val ember get() = Brush.linearGradient(listOf(EMBER_A, EMBER_B))

/** Draws [draw] in a [w]×[h] box of the board's units, fitted and centred. */
private fun DrawScope.inBox(w: Float, h: Float, draw: DrawScope.() -> Unit) {
    val s = min(size.width / w, size.height / h)
    withTransform({
        translate((size.width - w * s) / 2, (size.height - h * s) / 2)
        scale(s, s, Offset.Zero)
    }, draw)
}

/**
 * One scene's clock: milliseconds that add up only while the scene runs, and hold where they are while it does not.
 * A page that leaves mid-swipe freezes; one that comes back goes on from there (P22.16).
 */
internal class SceneTime {
    var ms by mutableLongStateOf(0L)
        private set

    /** Back to the start, for a scene that plays once per arrival (P31). */
    fun reset() {
        ms = 0L
    }

    /** Adds the frame's [dtMs] when [running]; a long gap (a hitch) counts as at most [MAX_STEP_MS]. */
    fun advance(dtMs: Long, running: Boolean) {
        if (running) ms += dtMs.coerceIn(0L, MAX_STEP_MS)
    }

    companion object {
        const val MAX_STEP_MS = 100L
    }
}

/** A 0..1 value [ms] into a loop of [periodMs]: up and back down when [reverse], else up and start again. Linear. */
internal fun loopValue(ms: Long, periodMs: Int, reverse: Boolean): Float {
    if (!reverse) return (ms % periodMs).toFloat() / periodMs
    val phase = (ms % (2L * periodMs)).toFloat() / periodMs
    return if (phase <= 1f) phase else 2f - phase
}

/**
 * The scene's clock. It runs while the page is in view ([LocalSceneActive]) and animations are on, and pauses
 * otherwise; it never restarts or jumps. Read [SceneTime.ms] only in the draw phase.
 */
@Composable
internal fun rememberSceneTime(): SceneTime {
    val time = remember { SceneTime() }
    // Ember's Reduce motion (Android) holds the scenes on a still frame (motion.md 12).
    val running = animationsOn() && !emberReduced() && LocalSceneActive.current
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            time.advance((now - last) / 1_000_000L, running = true)
            last = now
        }
    }
    return time
}

/** A 0..1 value that loops on the scene's clock, or [still] when animations are off. */
@Composable
private fun looping(ms: Int, reverse: Boolean = true, still: Float = 0f, time: SceneTime = rememberSceneTime()): State<Float> {
    if (!animationsOn() || emberReduced()) return remember { mutableFloatStateOf(still) }
    return remember(ms, reverse) { derivedStateOf { loopValue(time.ms, ms, reverse) } }
}

/* ---- the person at the laptop ---- */

private class PersonShapes {
    val hoodie = path("M64 180Q66 112 118 104L142 104Q194 112 196 180Z")
    val base = path("M66 172L194 172L204 180L56 180Z")
    val arm = path("M168 118Q190 92 196 70L206 74Q200 100 176 126Z")
    val smile = path("M123 89Q130 95 137 89")
    val grin = path("M120 87Q130 98 140 87")
    val happyEyes = path("M116 73Q120 69 124 73M136 73Q140 69 144 73")
    val leftEar = path("M27 47L28 19Q29 15 33 18L47 33Z")
    val rightEar = path("M73 47L72 19Q71 15 67 18L53 33Z")
}

private val HAIR_BLOBS = listOf(
    Triple(103f, 54f, 15f), Triple(117f, 41f, 17f), Triple(136f, 37f, 17f), Triple(153f, 47f, 15f),
    Triple(162f, 60f, 9f), Triple(98f, 64f, 8f), Triple(126f, 47f, 12f),
)

@Composable
internal fun PersonScene(mood: PersonMood, modifier: Modifier = Modifier) {
    val shapes = remember { PersonShapes() }
    val cat = remember { CatShapes() }
    val time = rememberSceneTime()
    val typing by looping(280, time = time)
    Box(modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            inBox(260f, 186f) {
                drawOval(FLOOR, Offset(12f, 169f), Size(236f, 18f))
                if (mood == PersonMood.HAPPY) drawPath(shapes.arm, HOODIE)
                drawPath(shapes.hoodie, HOODIE)
                withTransform({}) {
                    drawOval(HOOD, Offset(84f, 58f), Size(92f, 76f))
                    drawCircle(SKIN, 6f, Offset(96f, 74f))
                    drawCircle(SKIN, 6f, Offset(164f, 74f))
                    drawCircle(SKIN, 34f, Offset(130f, 70f))
                    for ((x, y, r) in HAIR_BLOBS) drawCircle(HAIR, r, Offset(x, y))
                    val mouthStroke = Stroke(2.4f, cap = StrokeCap.Round)
                    if (mood == PersonMood.HAPPY) {
                        drawPath(shapes.happyEyes, MOUTH, style = mouthStroke)
                    } else {
                        drawCircle(EYE, 3.2f, Offset(116f, 73f))
                        drawCircle(EYE, 3.2f, Offset(144f, 73f))
                    }
                    for (x in listOf(104f, 134f)) {
                        drawRoundRect(Color(0x24FFFFFF), Offset(x, 63f), Size(22f, 18f), CornerRadius(7f))
                        drawRoundRect(FRAME, Offset(x, 63f), Size(22f, 18f), CornerRadius(7f), style = Stroke(3f))
                    }
                    drawLine(FRAME, Offset(126f, 71f), Offset(134f, 71f), 3f)
                    drawPath(
                        when (mood) {
                            PersonMood.IDLE -> shapes.smile
                            PersonMood.HAPPY -> shapes.grin
                        },
                        MOUTH,
                        style = mouthStroke,
                    )
                }
                if (mood == PersonMood.HAPPY) drawCircle(SKIN, 8f, Offset(203f, 70f))
                // Hands on the keys, tapping in turn.
                drawOval(SKIN, Offset(90f, 162.5f - typing * 2f), Size(18f, 11f))
                if (mood != PersonMood.HAPPY) drawOval(SKIN, Offset(152f, 162.5f - (1f - typing) * 2f), Size(18f, 11f))
                drawRoundRect(LID, Offset(80f, 112f), Size(100f, 62f), CornerRadius(7f))
                drawRoundRect(CAT_LINE, Offset(80f, 112f), Size(100f, 62f), CornerRadius(7f), style = Stroke(1f))
                // The app's mark on the lid: the cat's face on the Ember disc.
                drawCircle(ember, 12f, Offset(130f, 143f))
                catHead(shapes, Offset(130f, 144f), 0.2f, Offset(50f, 50f), eyes = true, plainEyes = true)
                drawPath(shapes.base, LID)
                // The cat beside the laptop: the logo's sitting cat, looking at the person (P22.16). It runs on the
                // scene's clock, so it pauses with the page.
                withTransform({
                    translate(CAT_AT.x, CAT_AT.y)
                    scale(CAT_SCALE, CAT_SCALE, Offset.Zero)
                }) {
                    sittingCat(
                        cat,
                        Glance.LEFT,
                        blink = catBlinkAt(time.ms),
                        tail = catTailAt(time.ms),
                    )
                }
            }
        }
    }
}

/** Where the sitting cat's 100-unit box lands beside the laptop, and how big: about as tall as the lid. */
private val CAT_AT = Offset(193f, 112.2f)
private const val CAT_SCALE = 0.7f

/** The cat's head from the logo, [scale]d so that [from] in its 100-unit box lands on [at]. */
private fun DrawScope.catHead(s: PersonShapes, at: Offset, scale: Float, from: Offset, eyes: Boolean, plainEyes: Boolean = false) {
    withTransform({
        translate(at.x, at.y)
        scale(scale, scale, Offset.Zero)
        translate(-from.x, -from.y)
    }) {
        val dark = Color(0xFF120D0B)
        drawPath(s.leftEar, dark)
        drawPath(s.leftEar, dark, style = Stroke(3f, join = StrokeJoin.Round))
        drawPath(s.rightEar, dark)
        drawPath(s.rightEar, dark, style = Stroke(3f, join = StrokeJoin.Round))
        drawOval(dark, Offset(22f, 33f), Size(56f, 48f))
        if (!plainEyes) {
            // A faint rim, so the black head reads on the dark page.
            val rim = Stroke(2.5f, join = StrokeJoin.Round)
            drawPath(s.leftEar, CAT_LINE, style = rim)
            drawPath(s.rightEar, CAT_LINE, style = rim)
            drawOval(CAT_LINE, Offset(22f, 33f), Size(56f, 48f), style = rim)
            drawOval(dark, Offset(23.5f, 34.5f), Size(53f, 45f))
        }
        if (!eyes) return@withTransform
        for (x in listOf(40f, 60f)) {
            drawCircle(CAT_EYE, 7.6f, Offset(x, 57f))
            if (!plainEyes) {
                drawCircle(dark, 3.5f, Offset(x, 57.8f))
                drawCircle(Color.White, 1.67f, Offset(x - 2.4f, 54.2f))
            }
        }
    }
}

/* ---- "Stays yours": the cloud ---- */

@Composable
internal fun CloudScene(modifier: Modifier = Modifier) {
    val cloud = remember { path("M78 104Q56 104 56 82Q56 60 80 60Q86 32 118 32Q142 32 152 50Q160 40 176 40Q204 40 208 66Q234 68 234 88Q234 104 214 104Z") }
    val fall by looping(4500, reverse = false, still = 0f)
    val text = rememberTextMeasurer()
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val screen = MaterialTheme.colorScheme.surfaceContainerHigh
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    Canvas(modifier.clearAndSetSemantics { }) {
        inBox(300f, 300f) {
            drawPath(cloud, surface)
            drawPath(cloud, Color(0x24FFFFFF), style = Stroke(2f))
            label(text, "SOMEONE ELSE'S SERVER", Offset(150f, 124f), muted)
            drawRoundRect(PHONE, Offset(96f, 150f), Size(108f, 140f), CornerRadius(20f))
            drawRoundRect(PHONE_LINE, Offset(96f, 150f), Size(108f, 140f), CornerRadius(20f), style = Stroke(2f))
            drawRoundRect(screen, Offset(104f, 160f), Size(92f, 104f), CornerRadius(12f))
            drawCircle(primary, 7f, Offset(150f, 276f))
            // Three photos leave the cloud and drop into the phone, in turn.
            val tiles = listOf(
                Triple(96f, 56f, Brush.linearGradient(listOf(Color(0xFFFFB86B), Color(0xFF6B3FA0)))),
                Triple(134f, 50f, Brush.verticalGradient(listOf(Color(0xFF8FD3FE), Color(0xFF0B3C5D)))),
                Triple(172f, 58f, Brush.linearGradient(listOf(Color(0xFFF6D5E5), Color(0xFF8E3B6A)))),
            )
            tiles.forEachIndexed { i, (x, y, brush) ->
                val p = ((fall * 1.2f - i * 0.08f).coerceIn(0f, 1f))
                val tx = x + (150f - 17f - x) * p
                val ty = y + (200f - y) * p
                val alpha = if (p >= 1f) 0f else 1f - p * 0.3f
                drawRoundRect(brush, Offset(tx, ty), Size(34f, 34f), CornerRadius(8f), alpha = alpha)
            }
        }
    }
}

private fun DrawScope.label(text: TextMeasurer, s: String, centre: Offset, color: Color) {
    val laid = text.measure(s, TextStyle(color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp))
    // The board's units are about one dp; text is measured in pixels, so it is scaled back to the box.
    val k = 1f / density
    withTransform({ scale(k, k, centre) }) {
        drawText(laid, topLeft = Offset(centre.x - laid.size.width / 2f, centre.y - laid.size.height / 2f))
    }
}

/* ---- "Never lost": old phone to new phone ---- */

@Composable
internal fun PhonesScene(modifier: Modifier = Modifier) {
    val arc = remember { path("M78 150Q150 70 222 150") }
    val lock = remember { path("M71 200h14v12H71zM73.5 200v-3a4.5 4.5 0 0 1 9 0v3") }
    val march by looping(1200, reverse = false)
    val travel by looping(4000)
    val text = rememberTextMeasurer()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val screen = MaterialTheme.colorScheme.surfaceContainerHigh
    Canvas(modifier.clearAndSetSemantics { }) {
        inBox(300f, 300f) {
            drawPath(arc, Color(0x66FFB067), style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 7f), -march * 13f)))
            drawCircle(Color(0x1FFF6A2B), 70f, Offset(222f, 210f))
            for (x in listOf(36f, 180f)) {
                drawRoundRect(PHONE, Offset(x, 150f), Size(84f, 120f), CornerRadius(16f))
                drawRoundRect(PHONE_LINE, Offset(x, 150f), Size(84f, 120f), CornerRadius(16f), style = Stroke(2f))
                drawRoundRect(screen, Offset(x + 7f, 159f), Size(70f, 88f), CornerRadius(10f))
            }
            // The sealed package rides the arc from the old phone to the new one.
            val t = travel
            val ax = (1 - t) * (1 - t) * 78f + 2 * (1 - t) * t * 150f + t * t * 222f
            val ay = (1 - t) * (1 - t) * 150f + 2 * (1 - t) * t * 70f + t * t * 150f
            withTransform({ translate(ax - 78f, ay - 203f) }) {
                drawRoundRect(ember, Offset(57f, 182f), Size(42f, 42f), CornerRadius(12f))
                drawPath(lock, ON_EMBER, style = Stroke(2.2f, join = StrokeJoin.Round))
            }
            label(text, "OLD PHONE", Offset(78f, 288f), muted)
            label(text, "NEW PHONE", Offset(222f, 288f), muted)
        }
    }
}
