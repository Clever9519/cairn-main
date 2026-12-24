package com.cairnlabs.core.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import com.cairnlabs.core.ui.CatShapes
import com.cairnlabs.core.ui.Glance
import com.cairnlabs.core.ui.popCat

/** `scenes.backup` in `src/scripts/slides.ts` as data: once per arrival, then the last frame. */
internal object BackupTimeline {
    /** The last move is the leaning cat's blink: `pop()` at 4 s, its blink 1.3 s into that. */
    const val END = 5.5f

    /** The captions in the drawing's order: encrypted backup, 12 words, lost phone, new phone. */
    val captions = listOf(1.4f, 1.8f, 0.9f, 2.3f).map { Line(0f, Track(it, 0.4f, 0f, 1f, Ease.p3Out)) }

    val oldDrop = Line(0f, Track(0.35f, 0.8f, 0f, 1f, Ease.bounceOut))
    val oldShown = Line(0f, Track(0.35f, 0.15f, 0f, 1f, Ease.p3Out))
    val crack = Line(0f, Track(0.68f, 0.1f, 0f, 1f, Ease.p3Out))
    val way1 = Line(0f, Track(1.1f, 0.4f, 0f, 1f, Ease.p3Out))
    val safe = Line(0f, Track(1.2f, 0.6f, 0f, 1f, Ease.backOut(1.7f)))
    val slip = Line(0f, Track(1.6f, 0.5f, 0f, 1f, Ease.p3Out))
    val words = List(12) { Line(0f, Track(1.75f + it * 0.05f, 0.2f, 0f, 1f, Ease.p3Out)) }
    val spin = Line(0f, Track(2.4f, 0.8f, 0f, 360f, Ease.p3InOut))
    val way2 = Line(0f, Track(2.75f, 0.4f, 0f, 1f, Ease.p3Out))
    val newPhone = Line(0f, Track(2f, 0.7f, 0f, 1f, Ease.p3Out))
    val pictures = List(4) { Line(0f, Track(2.95f + it * 0.14f, 0.6f, 0f, 1f, Ease.p3Out)) }
    val tick = Line(0f, Track(3.95f, 0.45f, 0f, 1f, Ease.backOut(2f)))
    val done = Line(0f, Track(4.1f, 0.3f, 0f, 1f, Ease.p3Out))
    val catPaws = Line(0f, Track(4f, 0.15f, 0f, 1f, Ease.p3Out))
    val catHead = Line(64f, Track(4.05f, 0.7f, 64f, 0f, Ease.backOut(1.6f)))
    fun catShown(t: Float): Boolean = t >= 3.99f
    fun catShut(t: Float): Boolean = t >= 5.31f && t < 5.48f
}

internal const val BACKUP_DESCRIPTION =
    "A lost phone with a cracked screen. Its encrypted backup and 12 recovery words bring every photo back on a new phone"

private class BackupShapes {
    val cat = CatShapes()
    val way1 = svg("M96 176C104 110 138 84 186 80")
    val way2 = svg("M276 88C318 96 334 108 350 132")
    val crack = svg("M41 250l26 12 12-18 18 34 38-22M79 244l-8-30 10-21M97 278l-6 36 18 26-8 47M91 314l-28 18")
    val shackle = svg("M218 78V67a12 12 0 0 1 24 0v11")
    val hole = svg("M230 87v8")
    val tick = svg("M387 310.500l7 7 13-14.500")
}

private val PICTURES = listOf(OnbImage.SELFIE, OnbImage.HUG, OnbImage.BEACH, OnbImage.SNOW)

/** The part of the drawing that is shown: the website lets the leaning cat spill past its 520 units, a phone cannot. */
private const val BACKUP_LEFT = 20f
internal const val BACKUP_WIDTH = 532f

/** Page 3's picture (`BackupArt.astro`, 520×430), [t] seconds in. The leaning cat is drawn only when [cat]. */
@Composable
internal fun BackupScene(t: () -> Float, cat: Boolean, modifier: Modifier = Modifier) {
    val images = LocalOnboardingImages.current
    val s = remember { BackupShapes() }
    val text = rememberTextMeasurer()
    val family = MaterialTheme.typography.labelLarge.fontFamily
    val palette = LocalScenePalette.current
    Canvas(modifier.semantics { contentDescription = BACKUP_DESCRIPTION }) {
        scene = palette
        inViewBox(BACKUP_WIDTH, 430f) { withTransform({ translate(-BACKUP_LEFT, 0f) }) { draw(s, images, text, family, t(), cat) } }
    }
}

/** The palette of the drawing under way: set as each frame starts, read by the parts below (all on one thread). */
private var scene: ScenePalette = WEB_SCENE

private fun DrawScope.draw(s: BackupShapes, images: OnboardingImages?, text: TextMeasurer, family: FontFamily?, t: Float, cat: Boolean) {
    val dashes = Stroke(4f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 11f)))
    drawPath(s.way1, scene.onGround, alpha = BackupTimeline.way1.at(t), style = dashes)
    drawPath(s.way2, scene.onGround, alpha = BackupTimeline.way2.at(t), style = dashes)
    lostPhone(s, t)
    disc(s, t)
    val cap = { i: Int, label: String, x: Float, y: Float ->
        caption(text, label, x, y, 18f, scene.onGround, family, BackupTimeline.captions[i].at(t))
    }
    cap(0, "Encrypted backup", 230f, 154f)
    words(t)
    cap(1, "Your 12 words", 234f, 346f)
    if (cat && BackupTimeline.catShown(t)) {
        // It leans on the new phone's side, drawn before the phone so the phone is its edge.
        withTransform({
            rotate(90f, Offset(470f, 226f))
            translate(408f, 147.8f)
            scale(1.24f, 1.24f, Offset.Zero)
            translate(0f, -8f)
        }) { popCat(s.cat, Glance.AHEAD, if (BackupTimeline.catShut(t)) 0.05f else 1f, drop = BackupTimeline.catHead.at(t), paws = BackupTimeline.catPaws.at(t)) }
    }
    newPhone(s, images, text, family, t)
    cap(2, "Lost phone", 88f, 424f)
    cap(3, "New phone", 397f, 424f)
}

private fun DrawScope.lostPhone(s: BackupShapes, t: Float) {
    val alpha = BackupTimeline.oldShown.at(t)
    if (alpha <= 0f) return
    val left = 1f - BackupTimeline.oldDrop.at(t)
    withTransform({
        translate(0f, -170f * left)
        rotate(22f * left, Offset(88f, 290f))
        rotate(-13f, Offset(88f, 290f))
    }) {
        val shell = rectOf(34f, 186f, 108f, 208f)
        roundRect(WebColors.badge, shell, 19f, alpha = alpha)
        roundRect(WebColors.nightRule, shell, 19f, alpha = alpha, style = Stroke(1.5f))
        roundRect(WebColors.night3, rectOf(41f, 193f, 94f, 194f), 13f, alpha = alpha)
        drawPath(s.crack, WebColors.sand, alpha = alpha * BackupTimeline.crack.at(t), style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun DrawScope.disc(s: BackupShapes, t: Float) {
    val grown = BackupTimeline.safe.at(t)
    if (grown <= 0f) return
    val centre = Offset(230f, 80f)
    withTransform({
        scale(grown, grown, centre)
        rotate(BackupTimeline.spin.at(t), centre)
    }) {
        drawCircle(WebColors.night, 50f, centre)
        drawCircle(WebColors.night2, 40f, centre)
        drawCircle(WebColors.nightRule, 40f, centre, style = Stroke(2f))
        drawPath(s.shackle, scene.accent, style = Stroke(6.5f, cap = StrokeCap.Round))
        roundRect(scene.accent, rectOf(210f, 76f, 40f, 30f), 7f)
        drawPath(s.hole, WebColors.night, style = Stroke(5f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.words(t: Float) {
    val up = BackupTimeline.slip.at(t)
    if (up <= 0f) return
    withTransform({ translate(0f, 60f * (1f - up)) }) {
        roundRect(WebColors.cream, rectOf(172f, 196f, 124f, 124f), 14f, alpha = up)
        for (i in 0 until 12) {
            val written = BackupTimeline.words[i].at(t)
            if (written <= 0f) continue
            val width = if (i % 3 == 1) 34f else 44f
            roundRect(WebColors.umber, rectOf(186f + (i / 6) * 52f, 211f + (i % 6) * 16.5f, width * written, 8f), 4f, alpha = up)
        }
    }
}

private fun DrawScope.newPhone(s: BackupShapes, images: OnboardingImages?, text: TextMeasurer, family: FontFamily?, t: Float) {
    val up = BackupTimeline.newPhone.at(t)
    if (up <= 0f) return
    withTransform({ translate(0f, 90f * (1f - up)) }) {
        val shell = rectOf(322f, 104f, 150f, 292f)
        val screen = rectOf(330f, 112f, 134f, 276f)
        roundRect(WebColors.badge, shell, 25f, alpha = up)
        roundRect(WebColors.nightRule, shell, 25f, alpha = up, style = Stroke(1.5f))
        roundRect(WebColors.night2, screen, 17f, alpha = up)
        clipPath(Path().apply { addRoundRect(RoundRect(screen, CornerRadius(17f))) }) {
            PICTURES.forEachIndexed { i, name ->
                val landed = BackupTimeline.pictures[i].at(t)
                if (landed <= 0f) return@forEachIndexed
                val rect = rectOf(334f + (i % 2) * 64.5f, 142f + (i / 2) * 64.5f, 61.5f, 61.5f)
                val far = 1f - landed
                val k = 0.3f + 0.7f * landed
                withTransform({
                    translate(-150f * far, -70f * far)
                    scale(k, k, rect.center)
                }) { picture(images.picture(name), rect, alpha = landed) }
            }
        }
        val tick = BackupTimeline.tick.at(t)
        if (tick > 0f) {
            withTransform({ scale(tick, tick, Offset(397f, 310f)) }) {
                drawCircle(scene.accent, 21f, Offset(397f, 310f))
                drawPath(s.tick, scene.onAccent, style = Stroke(5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        caption(text, "Everything’s back", 397f, 356f, 14f, WebColors.cream, family, BackupTimeline.done.at(t))
    }
}
