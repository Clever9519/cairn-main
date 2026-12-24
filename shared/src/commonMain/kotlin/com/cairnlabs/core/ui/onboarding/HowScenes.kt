package com.cairnlabs.core.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.cairnlabs.core.ui.CatShapes
import com.cairnlabs.core.ui.Glance
import com.cairnlabs.core.ui.popCat
import com.cairnlabs.core.ui.sittingCat

/** The three drawings of the website's `HowArt.astro`, each in its 340×250 box. */
internal enum class HowArt(private val label: String, private val plainLabel: String = label) {
    SHOOT("Two phones: one takes a photo, the other scans a page"),
    VAULT("The photo and the page go into a locked vault. The gallery and cloud sync are crossed out"),
    YOU(
        "While a PIN is typed, a person at a laptop looks away and the cat covers its eyes",
        "While a PIN is typed, a person at a laptop looks away",
    ),
    ;

    fun description(cat: Boolean): String = if (cat) label else plainLabel
}

private class HowShapes {
    val cat = CatShapes()
    val hillBack = svg("M42 148 Q76 112 108 138 T154 130 V180 H42Z")
    val hillFront = svg("M42 160 Q82 138 154 160 V180 H42Z")
    val frame = svg("M59 62v-10h10M127 52h10v10M59 152v10h10M127 162h10v-10")
    val corners = svg("M203 68v-12h12M269 56h12v12M203 146v12h12M269 158h12v-12")
    val title = svg("M219 75h26")
    val lines = (0..4).map { svg("M219 ${87 + it * 11}h${if (it == 4) 22 else 46}") }
    val printHillBack = svg("M-34 24 Q-14 2 6 18 T34 13 V44 H-34Z")
    val printHillFront = svg("M-34 31 Q-9 18 34 31 V44 H-34Z")
    val pageTitle = svg("M-21 -28h24")
    val pageLines = (0..4).map { svg("M-21 ${-16 + it * 11}h${if (it == 4) 20 else 42}") }
    val shackle = svg("M100 153v-11a15 15 0 0 1 30 0v11")
    val keyhole = svg("M115 167v8")
    val mountains = svg("M-25 15l14-15 11 11 7-7 18 17")
    val cross = svg("M-34 29L34 -31")
    val cloud = svg("M-17 20a14 14 0 0 1-2-28 20 20 0 0 1 38-3 15.5 15.5 0 0 1 0 31Z")
    val hoodie = svg("M64 180Q66 112 118 104L142 104Q194 112 196 180Z")
    val glasses = svg("M111 63h8a7 7 0 0 1 7 7v4a7 7 0 0 1-7 7h-8a7 7 0 0 1-7-7v-4a7 7 0 0 1 7-7ZM141 63h8a7 7 0 0 1 7 7v4a7 7 0 0 1-7 7h-8a7 7 0 0 1-7-7v-4a7 7 0 0 1 7-7ZM126 71h8")
    val mouth = svg("M124 90Q130 93 136 90")
    val base = svg("M66 172L194 172L204 180L56 180Z")
}

/**
 * One drawing, [t] seconds into `scenes.how` ([HowTimeline.END] or later is the last frame). [rowAbove] is how far the
 * drawing above stands over this one, in this drawing's units: where the vault's two prints fly in from.
 */
@Composable
internal fun HowDrawing(art: HowArt, t: () -> Float, cat: Boolean, modifier: Modifier = Modifier, rowAbove: () -> Float = { 0f }) {
    val shapes = remember { HowShapes() }
    val palette = LocalScenePalette.current
    Canvas(modifier.semantics { contentDescription = art.description(cat) }) {
        scene = palette
        inViewBox(340f, 250f) {
            val now = t()
            drawOval(scene.accent, Offset(18f, 222f), Size(304f, 22f), alpha = 0.28f)
            when (art) {
                HowArt.SHOOT -> shoot(shapes, now)
                HowArt.VAULT -> vault(shapes, now, rowAbove())
                HowArt.YOU -> you(shapes, now, cat)
            }
        }
    }
}

/** The palette of the drawing under way: set as each frame starts, read by the parts below (all on one thread). */
private var scene: ScenePalette = WEB_SCENE

private fun DrawScope.shoot(s: HowShapes, t: Float) {
    for (x in listOf(42f, 186f)) roundRect(WebColors.night, rectOf(x, 30f, 112f, 204f), 19f)
    clipPath(Path().apply { addRoundRect(RoundRect(rectOf(50f, 42f, 96f, 130f), CornerRadius(11f))) }) {
        drawRect(Brush.verticalGradient(0f to WebColors.dusk, 0.8f to WebColors.glow, startY = 42f, endY = 172f), Offset(50f, 42f), Size(96f, 130f))
        drawCircle(WebColors.eyeLight, 15f, Offset(108f, 112f))
        drawPath(s.hillBack, WebColors.hoodie, alpha = 0.8f)
        drawPath(s.hillFront, WebColors.hood)
        val flash = HowTimeline.flash.at(t)
        if (flash > 0f) drawRect(WebColors.cream, Offset(50f, 42f), Size(96f, 130f), alpha = flash)
    }
    drawPath(s.frame, WebColors.cream, style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    roundRect(WebColors.desk, rectOf(194f, 42f, 96f, 130f), 11f)
    withTransform({ rotate(-4f, Offset(242f, 107f)) }) {
        roundRect(WebColors.badgeInk, rectOf(211f, 63f, 62f, 88f), 3f)
        drawPath(s.title, WebColors.umber, style = Stroke(4f, cap = StrokeCap.Round))
        for (line in s.lines) drawPath(line, WebColors.sand, style = Stroke(2.6f, cap = StrokeCap.Round))
    }
    drawPath(s.corners, scene.accent, style = Stroke(3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    roundRect(scene.accent, rectOf(200f, 105f + HowTimeline.scanLine.at(t), 84f, 3f), 1.5f)
    listOf(98f to HowTimeline.press1.at(t), 242f to HowTimeline.press2.at(t)).forEach { (x, press) ->
        drawCircle(WebColors.badgeInk, 16f, Offset(x, 203f), style = Stroke(3f))
        drawCircle(WebColors.badgeInk, 11.5f * press, Offset(x, 203f))
    }
}

private fun DrawScope.vault(s: HowShapes, t: Float, rowAbove: Float) {
    // From the middle of the phone's screen in the drawing above (98,107 and 242,107) to where the print rests.
    val photoLeft = 1f - HowTimeline.flyPhoto.at(t)
    withTransform({ translate(84f + 14f * photoLeft, 74f + (33f - rowAbove) * photoLeft) }) {
        flyingPhoto(s, HowTimeline.photoShown.at(t))
    }
    val pageLeft = 1f - HowTimeline.flyPage.at(t)
    withTransform({ translate(146f + 96f * pageLeft, 70f + (37f - rowAbove) * pageLeft) }) {
        flyingPage(s, HowTimeline.pageShown.at(t))
    }
    val pulse = HowTimeline.disc.at(t)
    withTransform({ scale(pulse, pulse, Offset(115f, 162f)) }) {
        drawCircle(Brush.linearGradient(listOf(scene.accentFrom, scene.accentTo), start = Offset(45f, 92f), end = Offset(185f, 232f)), 70f, Offset(115f, 162f))
        val lock = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        roundRect(scene.onAccent, rectOf(92f, 153f, 46f, 36f), 6f, style = lock)
        drawPath(s.shackle, scene.onAccent, style = lock)
        drawPath(s.keyhole, scene.onAccent, style = lock)
    }
    val line = Stroke(2.4f, join = StrokeJoin.Round)
    withTransform({ translate(268f, 64f) }) {
        roundRect(scene.quietOnGround, rectOf(-29f, -24f, 58f, 46f), 9f, style = line)
        drawPath(s.mountains, scene.quietOnGround, style = line)
        drawCircle(scene.quietOnGround, 4f, Offset(11f, -11f), style = line)
        cross(s, HowTimeline.cross1.at(t))
    }
    withTransform({ translate(268f, 168f) }) {
        drawPath(s.cloud, scene.quietOnGround, style = line)
        cross(s, HowTimeline.cross2.at(t))
    }
}

private fun DrawScope.cross(s: HowShapes, drawn: Float) {
    if (drawn <= 0f) return
    withTransform({ scale(drawn, drawn, Offset(-34f, 29f)) }) { drawPath(s.cross, WebColors.signalDeep, style = Stroke(4f, cap = StrokeCap.Round)) }
}

private fun DrawScope.flyingPhoto(s: HowShapes, alpha: Float) {
    if (alpha <= 0f) return
    withTransform({ rotate(-11f, Offset.Zero) }) {
        val print = rectOf(-30f, -40f, 60f, 80f)
        clipPath(Path().apply { addRoundRect(RoundRect(print, CornerRadius(8f))) }) {
            drawRect(Brush.verticalGradient(0f to WebColors.dusk, 0.8f to WebColors.glow, startY = -40f, endY = 40f), print.topLeft, print.size, alpha = alpha)
            drawCircle(WebColors.eyeLight, 9.5f, Offset(6f, 2f), alpha = alpha)
            drawPath(s.printHillBack, WebColors.hoodie, alpha = 0.8f * alpha)
            drawPath(s.printHillFront, WebColors.hood, alpha = alpha)
        }
        roundRect(WebColors.creamRule, rectOf(-32f, -42f, 64f, 84f), 10f, alpha = alpha, style = Stroke(1.5f))
        roundRect(WebColors.badgeInk, print, 8f, alpha = alpha, style = Stroke(3f))
    }
}

private fun DrawScope.flyingPage(s: HowShapes, alpha: Float) {
    if (alpha <= 0f) return
    withTransform({ rotate(9f, Offset.Zero) }) {
        val page = rectOf(-30f, -40f, 60f, 80f)
        roundRect(WebColors.badgeInk, page, 5f, alpha = alpha)
        roundRect(WebColors.creamRule, page, 5f, alpha = alpha, style = Stroke(1.5f))
        drawPath(s.pageTitle, WebColors.umber, alpha = alpha, style = Stroke(4f, cap = StrokeCap.Round))
        for (line in s.pageLines) drawPath(line, WebColors.sand, alpha = alpha, style = Stroke(2.6f, cap = StrokeCap.Round))
    }
}

private val HAIR = listOf(
    Triple(103f, 54f, 15f), Triple(117f, 41f, 17f), Triple(136f, 37f, 17f), Triple(153f, 47f, 15f),
    Triple(162f, 60f, 9f), Triple(98f, 64f, 8f), Triple(126f, 47f, 12f),
)

private fun DrawScope.you(s: HowShapes, t: Float, cat: Boolean) {
    withTransform({
        translate(8f, 16f)
        scale(1.22f, 1.22f, Offset.Zero)
    }) {
        drawPath(s.hoodie, WebColors.hoodie)
        withTransform({ rotate(-8f + HowTimeline.head.at(t), Offset(130f, 110f)) }) {
            drawOval(WebColors.hood, Offset(84f, 58f), Size(92f, 76f))
            drawCircle(WebColors.skin, 6f, Offset(96f, 74f))
            drawCircle(WebColors.skin, 6f, Offset(164f, 74f))
            drawCircle(WebColors.skin, 34f, Offset(130f, 70f))
            for ((x, y, r) in HAIR) drawCircle(WebColors.night, r, Offset(x, y))
            val look = HowTimeline.pupils.at(t)
            drawCircle(WebColors.night, 3.2f, Offset(112f + look, 73f))
            drawCircle(WebColors.night, 3.2f, Offset(140f + look, 73f))
            drawPath(s.glasses, WebColors.night, style = Stroke(3f))
            drawPath(s.mouth, WebColors.mouth, style = Stroke(2.4f, cap = StrokeCap.Round))
        }
        drawOval(WebColors.skin, Offset(90f, 162.5f), Size(18f, 11f))
        drawOval(WebColors.skin, Offset(152f, 162.5f), Size(18f, 11f))
        roundRect(WebColors.night2, rectOf(80f, 112f, 100f, 62f), 7f)
        drawCircle(Brush.linearGradient(listOf(scene.accentFrom, scene.accentTo), start = Offset(117f, 130f), end = Offset(143f, 156f)), 13f, Offset(130f, 143f))
        // The app's mark on the lid, and the cat: not under a disguise.
        if (cat) lidMark(s.cat)
        drawPath(s.base, WebColors.night2)
        if (cat) {
            withTransform({
                translate(188f, 102f)
                scale(0.8f, 0.8f, Offset.Zero)
            }) { sittingCat(s.cat, Glance.AHEAD, blink = 1f, tail = HowTimeline.wag.at(t), lift = HowTimeline.paws.at(t), glows = false) }
        }
    }
    roundRect(WebColors.night, rectOf(232f, 30f, 92f, 36f), 18f)
    for (i in 0..3) {
        val shown = HowTimeline.pin[i].at(t)
        if (shown > 0f) drawCircle(scene.accent, 4.8f * shown, Offset(254f + i * 16f, 48f))
    }
}

private fun DrawScope.lidMark(s: CatShapes) {
    withTransform({
        translate(130f, 144f)
        scale(0.22f, 0.22f, Offset.Zero)
        translate(-50f, -50f)
    }) {
        for (ear in listOf(s.leftEar, s.rightEar)) {
            drawPath(ear, WebColors.night)
            drawPath(ear, WebColors.night, style = Stroke(3f, join = StrokeJoin.Round))
        }
        drawOval(WebColors.night, Offset(22f, 33f), Size(56f, 48f))
        drawCircle(WebColors.amber, 7.6f, Offset(40f, 57f))
        drawCircle(WebColors.amber, 7.6f, Offset(60f, 57f))
    }
}

/** The cat peeking in from the page's right edge (`CatPop`, turned a quarter), [t] seconds into the scene. */
@Composable
internal fun HowSideCat(t: () -> Float, modifier: Modifier = Modifier) {
    val shapes = remember { CatShapes() }
    Canvas(modifier) {
        val now = t()
        val k = size.height / 100f
        withTransform({
            translate(size.width - 63f * k, size.height)
            rotate(-90f, Offset.Zero)
            scale(k, k, Offset.Zero)
        }) { popCat(shapes, Glance.AHEAD, if (HowTimeline.sideShut(now)) 0.05f else 1f, drop = HowTimeline.sideHead.at(now), paws = HowTimeline.sidePaws.at(now)) }
    }
}
