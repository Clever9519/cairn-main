package com.cairnlabs.core.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.cairnlabs.core.ui.CatShapes
import com.cairnlabs.core.ui.SceneTime
import com.cairnlabs.core.ui.popCat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** `HeroDemo.astro`'s label for screen readers; under a disguise it names no app and no cat. */
internal fun heroDescription(name: String, cat: Boolean): String =
    "$name in use. A couple’s mirror selfie is taken in its camera and goes straight into its own Photos screen, marked encrypted. " +
        "Then Files is opened and a blood test report is scanned from there, cleaned up and saved in Files as a PDF, marked encrypted, " +
        "and the app locks. Beside the phone, $name’s encrypted vault counts one, then two, while the phone’s gallery and its cloud " +
        "backup both stay at zero." + (if (cat) " The cat watches from the top of the phone." else "")

/** The website's icons (`Icon.astro`), drawn as lines in their 24-unit box. */
private class HeroShapes {
    val cat = CatShapes()
    val shieldCheck = svg("M12 3 5 6v5c0 4.5 3 8.3 7 10 4-1.7 7-5.5 7-10V6l-7-3ZM9 12l2 2 4-4")
    val image = svg("M4 6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6ZM4 16l4.5-4.5L13 16l2.5-2.5L20 18M15.5 9.5a1.5 1.5 0 1 0 0-.01")
    val cloud = svg("M7 18a4.5 4.5 0 0 1-.6-8.96A6 6 0 0 1 18 9.5a4 4 0 0 1-.5 8.5H7Z")
}

/**
 * Where everything stands in a picture of [w]×[h] pixels: the website's phone layout on a narrow screen, `--w`, `--u`
 * and friends. The phone and the cards are centred as one group; the cat needs the room above the phone.
 */
private class HeroLayout(w: Float, val h: Float, d: Float) {
    val screenW = min(0.44f * w, 0.385f * h)
    val edge = screenW * 0.034f
    val u = screenW / 1080f
    val outer = screenW + 2 * edge
    val gap = max(8f * d, outer * 0.06f)
    val card = max(0f, min(min(192f * d, 0.52f * w), w - outer - gap))
    val inset = max(0f, (w - outer - card - gap) / 2)
    val phone = Rect(inset, h - (2400f * u + 2 * edge), inset + outer, h)
    val screen = Rect(phone.left + edge, phone.top + edge, phone.right - edge, phone.bottom - edge)
    val sideLeft = phone.right + gap

    /** A point of the 1080×2400 capture, in the picture's pixels: text is laid out there, never scaled. */
    fun x(px: Float): Float = screen.left + px * u
    fun y(px: Float): Float = screen.top + px * u
}

/** The December grid: slot i of three columns and two rows of 350 px tiles. */
private val COLS = floatArrayOf(8f, 366f, 723f)
private val ROWS = floatArrayOf(507f, 865f)
private const val TILE = 350f

private fun slot(i: Int): Offset = Offset(COLS[i % 3], ROWS[i / 3])

/** Files' list, one of its rows, and the new row's place. */
private const val LIST = 1265f
private const val ROW = 183f

private val FULL = Rect(0f, 0f, 1080f, 2400f)
private val FINDER = Rect(0f, 210f, 1080f, 1650f)
private val PAGE_HOME = rectOf(63f, 289f, 954f, 1348f)
private val PAGE_ICON = rectOf(79f, 1296f, 116f, 116f)

/**
 * Page 1's picture (P31.11, the website's hero since 2026-12-09). [time] runs the loop; [still] shows the website's
 * still instead (the photo landed, 6 items, the vault at 1). The cat is drawn only when [cat]; without it the PIN
 * screen's name and mark are painted over. [name] heads the vault card.
 */
@Composable
internal fun HeroScene(time: SceneTime, still: Boolean, cat: Boolean, name: String, modifier: Modifier = Modifier) {
    val images = LocalOnboardingImages.current
    val shapes = remember { HeroShapes() }
    val text = rememberTextMeasurer()
    val family = MaterialTheme.typography.labelLarge.fontFamily
    val palette = LocalScenePalette.current
    Canvas(modifier.semantics { contentDescription = heroDescription(name, cat) }) {
        scene = palette
        val l = HeroLayout(size.width, size.height, density)
        val seconds = time.ms / 1000f
        val t = if (still) HeroTimeline.STILL_AT else seconds % HeroTimeline.LOOP
        val ink = Ink(text, family)
        phone(l, shapes, images, ink, t, if (still) 0f else seconds, cat)
        cards(l, shapes, ink, t, name)
        if (cat) perch(l, shapes, t, if (still) 10f else seconds)
    }
}

/** The palette of the drawing under way: set as each frame starts, read by the parts below (all on one thread). */
private var scene: ScenePalette = WEB_SCENE

/** What text is drawn with. */
private class Ink(val measurer: TextMeasurer, val family: FontFamily?)

/* ---- the phone ---- */

private fun DrawScope.phone(l: HeroLayout, s: HeroShapes, images: OnboardingImages?, ink: Ink, t: Float, seconds: Float, cat: Boolean) {
    roundRect(WebColors.badge, l.phone, l.screenW * 0.15f)
    roundRect(WebColors.nightRule, l.phone.deflate(0.75f * density), l.screenW * 0.15f, style = Stroke(1.5f * density))
    val clip = Path().apply { addRoundRect(RoundRect(l.screen, CornerRadius(l.screenW * 0.118f))) }
    clipPath(clip) {
        drawRect(WebColors.badge, l.screen.topLeft, l.screen.size)
        // In DOM order: the camera, Files (under the scanner), the scanner, its corners, the clean page, the Photos screen.
        layer(HeroTimeline.camAlpha.at(t)) { inScreen(l) { camera(images, t, seconds) } }
        layer(HeroTimeline.filesAlpha.at(t)) { files(l, s, images, ink, t) }
        if (HeroTimeline.scanShown.at(t) > 0f) {
            inScreen(l) {
                withTransform({ translate(0f, 2400f * HeroTimeline.scanRise.at(t)) }) {
                    picture(images.picture(OnbImage.SCAN), FULL)
                    shutter(2026.5f, HeroTimeline.scanShutter.at(t))
                }
            }
        }
        if (HeroTimeline.cornersShown.at(t) > 0f) inScreen(l) { picture(images.picture(OnbImage.CORNERS), FULL) }
        val polish = HeroTimeline.polishAlpha.at(t)
        if (polish > 0f) {
            inScreen(l) {
                val bottom = 2400f * (1f + HeroTimeline.polishDrop.at(t))
                clipRect(0f, 0f, 1080f, bottom) { picture(images.picture(OnbImage.LOOK), FULL, alpha = polish * HeroTimeline.polishFade.at(t)) }
                val sweep = HeroTimeline.sweep.at(t)
                if (sweep > 0f) drawRect(scene.accent, Offset(0f, bottom - 12f), Size(1080f, 12f), alpha = sweep)
            }
        }
        layer(HeroTimeline.albumAlpha.at(t)) { album(l, s, images, ink, t) }
        inScreen(l) {
            val flash = HeroTimeline.flash.at(t)
            if (flash > 0f) roundRect(WebColors.badgeInk, FINDER, 62f, alpha = flash)
            if (HeroTimeline.photoShown.at(t) > 0f) {
                // Square, like the tile it becomes; it keeps the top of the picture, a little left of centre.
                val to = Rect(slot(0), Size(TILE, TILE))
                picture(images.picture(OnbImage.PHOTO), lerp(FINDER, to, HeroTimeline.photoMove.at(t)), alignX = 0.46f, alignY = 0f)
            }
            if (HeroTimeline.pageShown.at(t) > 0f) {
                picture(images.picture(OnbImage.PAGE), lerp(PAGE_HOME, PAGE_ICON, HeroTimeline.pageMove.at(t)), alignY = 0f)
            }
            val pin = HeroTimeline.pinShown.at(t)
            if (pin > 0f) pinPane(images, t, pin, cat)
            for (tap in HeroTimeline.taps) {
                val alpha = tap.alpha.at(t)
                if (alpha > 0f) drawCircle(scene.accentTo, 95f * tap.scale.at(t), Offset(tap.x, tap.y), alpha = alpha)
            }
        }
    }
    drawCircle(WebColors.night3, 23f * l.u, Offset(l.phone.center.x, l.screen.top + 45f * l.u))
}

/** Draws in the 1080×2400 capture's pixels. */
private inline fun DrawScope.inScreen(l: HeroLayout, crossinline draw: DrawScope.() -> Unit) {
    withTransform({
        translate(l.screen.left, l.screen.top)
        scale(l.u, l.u, Offset.Zero)
    }) { draw() }
}

/** A pane faded as a whole (CSS `opacity` on a group). */
private inline fun DrawScope.layer(alpha: Float, crossinline draw: DrawScope.() -> Unit) {
    if (alpha <= 0f) return
    if (alpha >= 1f) return draw()
    drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), Paint().apply { this.alpha = alpha }) }
    draw()
    drawIntoCanvas { it.restore() }
}

/** The pane grown to [scale] about the screen's middle (`under()` brings a screen in from 1.04). */
private inline fun DrawScope.grown(l: HeroLayout, scale: Float, crossinline draw: DrawScope.() -> Unit) {
    if (scale == 1f) return draw()
    withTransform({ scale(scale, scale, l.screen.center) }) { draw() }
}

private fun DrawScope.camera(images: OnboardingImages?, t: Float, seconds: Float) {
    picture(images.picture(OnbImage.CAMERA), FULL)
    val finder = Path().apply { addRoundRect(RoundRect(FINDER, CornerRadius(62f))) }
    clipPath(finder) {
        withTransform({
            scale(1.07f, 1.07f, Offset(540f, 210f + 0.3f * 1440f))
            translate(HeroTimeline.handX(seconds) / 100f * 1080f, HeroTimeline.handY(seconds) / 100f * 1440f)
        }) { picture(images.picture(OnbImage.PHOTO), FINDER) }
    }
    val thumb = HeroTimeline.thumb.at(t)
    if (thumb > 0f) {
        withTransform({ scale(thumb, thumb, Offset(929f, 2195f)) }) {
            picture(images.picture(OnbImage.THUMB), rectOf(845f, 2111f, 168f, 168f), radius = 40f)
        }
    }
    shutter(2096.5f, HeroTimeline.camShutter.at(t))
}

private fun DrawScope.shutter(top: Float, disc: Float) {
    val centre = Offset(540f, top + 98f)
    drawCircle(WebColors.badge, 98f, centre)
    drawCircle(WebColors.badgeInk, 88f * disc, centre)
}

/** The PIN capture. It carries the app's name and cat, so under a disguise that strip is left out. */
private val NAME_STRIP = Rect(0f, 200f, 1080f, 630f)

private fun DrawScope.pinPane(images: OnboardingImages?, t: Float, alpha: Float, cat: Boolean) {
    withTransform({ translate(0f, 2400f * HeroTimeline.pinSlide.at(t)) }) {
        val capture = images.picture(OnbImage.UNLOCK)
        if (cat) {
            picture(capture, FULL, alpha = alpha)
        } else {
            // Never drawn, not covered over: a see-through cover on a fading picture would let the name show.
            clipRect(NAME_STRIP.left, NAME_STRIP.top, NAME_STRIP.right, NAME_STRIP.bottom, ClipOp.Difference) { picture(capture, FULL, alpha = alpha) }
            drawRect(WebColors.night, NAME_STRIP.topLeft, NAME_STRIP.size, alpha = alpha)
        }
    }
}

/* ---- the Photos screen: five of December's photos, the new one first, and the empty half saying what it is ---- */

private val TILES = listOf(OnbImage.TILE0, OnbImage.TILE1, OnbImage.TILE2, OnbImage.TILE3, OnbImage.TILE4)

private fun DrawScope.album(l: HeroLayout, s: HeroShapes, images: OnboardingImages?, ink: Ink, t: Float) {
    grown(l, HeroTimeline.albumScale.at(t)) {
        inScreen(l) {
            picture(images.picture(OnbImage.VAULT), FULL)
            TILES.forEachIndexed { i, image ->
                val at = lerp(slot(i), slot(i + 1), HeroTimeline.tileMove[i].at(t))
                picture(images.picture(image), Rect(at, Size(TILE, TILE)))
            }
            if (HeroTimeline.photoTile.at(t) > 0f) {
                picture(images.picture(OnbImage.TILE_PHOTO), Rect(slot(0), Size(TILE, TILE)))
                badge(s, Offset(slot(0).x + TILE - 21f - 52.5f, slot(0).y + 21f + 52.5f), 52.5f, HeroTimeline.photoBadge.at(t))
            }
        }
        // "6 items", right-aligned, its number dropping in.
        val size = 36f * l.u
        val style = style(ink, size, FontWeight.Medium, WebColors.sand)
        val word = ink.measurer.measure(" items", style)
        val right = l.x(1036f)
        val top = l.y(421f)
        drawText(word, topLeft = Offset(right - word.size.width, top + (size - word.size.height) / 2))
        val number = ink.measurer.measure(if (HeroTimeline.sixItems.at(t) > 0f) "6" else "5", style)
        val drop = HeroTimeline.itemsDrop.at(t) * number.size.height
        drawText(number, topLeft = Offset(right - word.size.width - number.size.width, top + (size - number.size.height) / 2 + drop))
        safeNote(l, s, ink)
    }
}

/** Under the grid, centred between it and the buttons: a shield in an Ember disc over "Encrypted on this phone". */
private fun DrawScope.safeNote(l: HeroLayout, s: HeroShapes, ink: Ink) {
    val disc = 176f * l.u
    val gap = 26f * l.u
    // Never below 9 px: on a small phone it goes onto two lines.
    val size = max(9f * density, 60f * l.u)
    val words = ink.measurer.measure(
        "Encrypted on this phone",
        style(ink, size, FontWeight.SemiBold, WebColors.cream).copy(textAlign = TextAlign.Center, lineHeight = (size * 1.15f).toSp()),
        constraints = Constraints(maxWidth = (0.88f * l.screenW).roundToInt().coerceAtLeast(1)),
    )
    val total = disc + gap + words.size.height
    val top = l.y(1214f) + (723f * l.u - total) / 2
    val cx = l.screen.center.x
    drawCircle(scene.accent, disc / 2, Offset(cx, top + disc / 2))
    icon(s.shieldCheck, Offset(cx, top + disc / 2), 126f * l.u, 2.2f, scene.onAccent)
    drawText(words, topLeft = Offset(cx - words.size.width / 2f, top + disc + gap))
}

/* ---- Files: its count, three rows that move down one, the new PDF on top, and the buttons and bar over them ---- */

private fun DrawScope.files(l: HeroLayout, s: HeroShapes, images: OnboardingImages?, ink: Ink, t: Float) {
    grown(l, HeroTimeline.filesScale.at(t)) {
        inScreen(l) {
            picture(images.picture(OnbImage.FILES), FULL)
            picture(images.picture(OnbImage.FILES_LIST), rectOf(0f, LIST + ROW * HeroTimeline.listShift.at(t), 1080f, 544.5f))
            if (HeroTimeline.rowShown.at(t) > 0f) {
                picture(images.picture(OnbImage.FILE_ROW), rectOf(0f, LIST, 1080f, 178.5f))
                badge(s, Offset(150f + 32f, LIST + 10.7f + 32f), 32f, HeroTimeline.rowBadge.at(t))
            }
        }
        if (HeroTimeline.rowShown.at(t) > 0f) {
            fileLine(l, ink, "Blood test report.pdf", 1305f, 40f, FontWeight.SemiBold, WebColors.cream, HeroTimeline.rowName.at(t))
            fileLine(l, ink, "PDF · 1 page · Today", 1362f, 33f, FontWeight.Normal, WebColors.sand, HeroTimeline.rowMeta.at(t))
        }
        val size = 44f * l.u
        val count = ink.measurer.measure(if (HeroTimeline.tenFiles.at(t) > 0f) "10 files" else "9 files", style(ink, size, FontWeight.Normal, WebColors.sand))
        val drop = HeroTimeline.filesDrop.at(t) * count.size.height
        drawText(count, topLeft = Offset(l.x(45f), l.y(347f) + (size - count.size.height) / 2 + drop))
        inScreen(l) { picture(images.picture(OnbImage.FILES_OVER), rectOf(0f, 1900f, 1080f, 499.5f)) }
    }
}

/** One of the new row's two lines, its top at [top] of the capture, sliding in from a little to the left. */
private fun DrawScope.fileLine(l: HeroLayout, ink: Ink, words: String, top: Float, px: Float, weight: FontWeight, color: Color, shown: Float) {
    if (shown <= 0f) return
    val size = px * l.u
    val laid = ink.measurer.measure(words, style(ink, size, weight, color), maxLines = 1, softWrap = false)
    drawText(laid, topLeft = Offset(l.x(233f - 28f * (1f - shown)), l.y(top) + (size - laid.size.height) / 2), alpha = shown)
}

/** New in the vault, encrypted: an Ember disc with a shield, ringed in shadow, popping in as [pop] goes to 1. */
private fun DrawScope.badge(s: HeroShapes, centre: Offset, radius: Float, pop: Float) {
    if (pop <= 0f) return
    withTransform({ scale(pop, pop, centre) }) {
        drawCircle(Color.Black, radius + 6f, centre, alpha = 0.25f)
        drawCircle(scene.accent, radius, centre)
        icon(s.shieldCheck, centre, radius * 2 * 0.62f, 2.4f, scene.onAccent)
    }
}

/** A 24-unit line icon, [size] wide, centred on [centre]. */
private fun DrawScope.icon(path: Path, centre: Offset, size: Float, stroke: Float, color: Color) {
    val k = size / 24f
    withTransform({
        translate(centre.x - size / 2, centre.y - size / 2)
        scale(k, k, Offset.Zero)
    }) { drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
}

/* ---- the three cards beside the phone ---- */

private fun DrawScope.cards(l: HeroLayout, s: HeroShapes, ink: Ink, t: Float, name: String) {
    if (l.card < 40f * density) return
    val em = l.card * 0.062f
    val h = 3.825f * em
    val gap = 0.45f * em
    val bottom = l.phone.bottom - (l.phone.height) * 0.3f
    var top = bottom - 3 * h - 2 * gap
    val count = HeroTimeline.vaultCount.at(t).roundToInt()
    card(l, s, ink, em, top, h, s.shieldCheck, 2.2f, name, "Encrypted vault", count.toString(), lit = HeroTimeline.vaultLit.at(t) > 0f, vault = true, pop = HeroTimeline.vaultPop.at(t), shake = 0f)
    top += h + gap
    card(l, s, ink, em, top, h, s.image, 2f, "Phone gallery", "No new photos", "0", lit = HeroTimeline.pinged(t, 0), vault = false, pop = 1f, shake = HeroTimeline.shake(t, 0) * density)
    top += h + gap
    card(l, s, ink, em, top, h, s.cloud, 2f, "Cloud backup", "Nothing uploaded", "0", lit = HeroTimeline.pinged(t, 1), vault = false, pop = 1f, shake = HeroTimeline.shake(t, 1) * density)
}

private fun DrawScope.card(
    l: HeroLayout,
    s: HeroShapes,
    ink: Ink,
    em: Float,
    top: Float,
    h: Float,
    mark: Path,
    stroke: Float,
    title: String,
    line: String,
    number: String,
    lit: Boolean,
    vault: Boolean,
    pop: Float,
    shake: Float,
) {
    val left = l.sideLeft + shake
    val box = Rect(left, top, left + l.card, top + h)
    roundRect(WebColors.badge, box, 1.15f * em)
    roundRect(Color.White, box.deflate(0.5f * density), 1.15f * em, alpha = 0.06f, style = Stroke(1f * density))
    val cy = box.center.y
    // The mark in its disc: Ember on the vault's card.
    val disc = 2.3f * em
    val discCentre = Offset(left + 0.85f * em + disc / 2, cy)
    drawCircle(if (vault) scene.accent else WebColors.night3, disc / 2, discCentre)
    icon(mark, discCentre, 1.2f * em, stroke, if (vault) scene.onAccent else scene.accentTo)
    // The count's pill on the right, Ember once lit.
    val bold = style(ink, em, FontWeight.Bold, if (lit) scene.onAccent else WebColors.badgeInk)
    val digits = ink.measurer.measure(number, bold)
    val pillW = max(1.9f * em, digits.size.width + 0.9f * em)
    val pill = Rect(box.right - 0.85f * em - pillW, cy - 0.95f * em, box.right - 0.85f * em, cy + 0.95f * em)
    withTransform({ scale(pop, pop, pill.center) }) {
        roundRect(if (lit) scene.accent else WebColors.night3, pill, 0.95f * em)
        drawText(digits, topLeft = Offset(pill.center.x - digits.size.width / 2f, pill.center.y - digits.size.height / 2f))
    }
    // The two lines between them, cut short with an ellipsis when the card is narrow.
    val textLeft = discCentre.x + disc / 2 + 0.7f * em
    val room = (pill.left - 0.7f * em - textLeft).roundToInt().coerceAtLeast(1)
    val head = ink.measurer.measure(title, style(ink, em, FontWeight.SemiBold, WebColors.badgeInk), overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room))
    val sub = ink.measurer.measure(line, style(ink, 0.86f * em, FontWeight.Normal, WebColors.sand), overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room))
    val headLine = 1.25f * em
    val subLine = 1.25f * 0.86f * em
    val textTop = cy - (headLine + subLine) / 2
    drawText(head, topLeft = Offset(textLeft, textTop + (headLine - head.size.height) / 2))
    drawText(sub, topLeft = Offset(textLeft, textTop + headLine + (subLine - sub.size.height) / 2))
}

/** Text [px] picture pixels high, whatever the phone's text size: it is part of the drawing. */
private fun DrawScope.style(ink: Ink, px: Float, weight: FontWeight, color: Color): TextStyle =
    TextStyle(color = color, fontSize = (px / fontScale).toSp(), fontWeight = weight, fontFamily = ink.family)

/* ---- the cat, holding on to the phone's top edge ---- */

private fun DrawScope.perch(l: HeroLayout, s: HeroShapes, t: Float, seconds: Float) {
    val width = 0.42f * l.outer
    val unit = width / 100f
    val left = l.phone.right - 0.12f * l.outer - width
    val shut = t >= HeroTimeline.BLINK_AT && t < HeroTimeline.BLINK_AT + HeroTimeline.BLINK_FOR
    withTransform({
        translate(left, l.phone.top - 63f * unit)
        scale(unit, unit, Offset.Zero)
    }) { popCat(s.cat, HeroTimeline.glance(t), if (shut) 0.05f else 1f, drop = HeroTimeline.catRise.at(seconds)) }
}

/* ---- helpers ---- */

private fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f

private fun lerp(a: Offset, b: Offset, f: Float): Offset = Offset(lerp(a.x, b.x, f), lerp(a.y, b.y, f))

private fun lerp(a: Rect, b: Rect, f: Float): Rect = Rect(lerp(a.left, b.left, f), lerp(a.top, b.top, f), lerp(a.right, b.right, f), lerp(a.bottom, b.bottom, f))
