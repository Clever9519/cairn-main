package com.cairnlabs.core.ui.onboarding

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.min

internal fun svg(data: String): Path = PathParser().parsePathString(data).toPath()

/** Draws [draw] in a [w]×[h] box of the drawing's own units, fitted and centred. */
internal fun DrawScope.inViewBox(w: Float, h: Float, draw: DrawScope.() -> Unit) {
    val s = min(size.width / w, size.height / h)
    withTransform({
        translate((size.width - w * s) / 2, (size.height - h * s) / 2)
        scale(s, s, Offset.Zero)
    }, draw)
}

internal fun DrawScope.roundRect(color: Color, rect: Rect, radius: Float, alpha: Float = 1f, style: androidx.compose.ui.graphics.drawscope.DrawStyle = androidx.compose.ui.graphics.drawscope.Fill) {
    drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(radius), alpha = alpha, style = style)
}

/** [image] filling [rect] (cropped to its shape, as `object-fit: cover` at [alignX] [alignY]), corners rounded. Missing: a dark block. */
internal fun DrawScope.picture(image: ImageBitmap?, rect: Rect, radius: Float = 0f, alpha: Float = 1f, alignX: Float = 0.5f, alignY: Float = 0.5f) {
    if (rect.width <= 0f || rect.height <= 0f) return
    val body: DrawScope.() -> Unit = {
        if (image == null) {
            drawRect(WebColors.night3, rect.topLeft, rect.size, alpha = alpha)
        } else {
            val scale = maxOf(rect.width / image.width, rect.height / image.height)
            val w = image.width * scale
            val h = image.height * scale
            clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                withTransform({
                    translate(rect.left - (w - rect.width) * alignX, rect.top - (h - rect.height) * alignY)
                    scale(scale, scale, Offset.Zero)
                }) {
                    drawImage(
                        image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero, IntSize(image.width, image.height),
                        alpha = alpha, filterQuality = FilterQuality.Medium,
                    )
                }
            }
        }
    }
    if (radius <= 0f) body() else clipPath(Path().apply { addRoundRect(RoundRect(rect, CornerRadius(radius))) }) { body() }
}

/** A line of [text], [size] of the current units high, centred on [x] with its baseline at [baseline]. */
internal fun DrawScope.caption(
    measurer: TextMeasurer,
    text: String,
    x: Float,
    baseline: Float,
    size: Float,
    color: Color,
    family: FontFamily?,
    alpha: Float = 1f,
) {
    if (alpha <= 0f) return
    val laid = measurer.measure(text, TextStyle(color = color, fontSize = size.toSp(), fontWeight = FontWeight.SemiBold, fontFamily = family), softWrap = false)
    drawText(laid, topLeft = Offset(x - laid.size.width / 2f, baseline - laid.firstBaseline), alpha = alpha)
}

internal fun rectOf(x: Float, y: Float, w: Float, h: Float): Rect = Rect(Offset(x, y), Size(w, h))
