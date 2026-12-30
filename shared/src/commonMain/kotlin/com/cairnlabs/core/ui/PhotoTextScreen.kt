package com.cairnlabs.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.smart.text.PdfPageText
import com.cairnlabs.core.smart.text.PdfShownText
import com.cairnlabs.core.smart.text.PhotoTextLine
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberSheetHandle
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import kotlin.math.hypot

/*
 * The text in a photo (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"): a "Text" button above the viewer's
 * bar, then the lines marked on the photo and listed in a sheet; a tap on either copies that line.
 */

internal const val TEXT_BUTTON = "Text"

/** Whether the viewer shows the "Text" button: bars up, a photo on screen at 1x, with saved text and reading on. */
internal fun showsTextButton(chrome: Boolean, photoShown: Boolean, hasText: Boolean, zoomed: Boolean): Boolean =
    chrome && photoShown && hasText && !zoomed

/**
 * Where a saved corner ([x], [y] from 0 to 65535 across the upright picture) is on screen: the picture of
 * [imageWidth] by [imageHeight] is fitted in [view] (ContentScale.Fit), then scaled by [scale] about the view's middle
 * and moved by [offset], as the viewer's zoom does it.
 */
internal fun textCornerOnScreen(x: Int, y: Int, view: Size, imageWidth: Int, imageHeight: Int, scale: Float, offset: Offset): Offset {
    val fit = fittedSize(view, imageWidth, imageHeight)
    val middle = Offset(view.width / 2f, view.height / 2f)
    val atOne = Offset((view.width - fit.width) / 2f + x / 65535f * fit.width, (view.height - fit.height) / 2f + y / 65535f * fit.height)
    return middle + (atOne - middle) * scale + offset
}

/** The line under a tap at [at], among [quads] (four corners each, clockwise): inside one, else the nearest within [slop]. */
internal fun lineAt(at: Offset, quads: List<List<Offset>>, slop: Float): Int? {
    var best: Int? = null
    var near = slop
    for ((i, q) in quads.withIndex()) {
        var inside = false
        var d = Float.MAX_VALUE
        var j = q.size - 1
        for (k in q.indices) {
            val a = q[k]
            val b = q[j]
            if ((a.y > at.y) != (b.y > at.y) && at.x < (b.x - a.x) * (at.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            d = minOf(d, distanceToEdge(at, a, b))
            j = k
        }
        if (inside) return i
        if (d <= near) {
            near = d
            best = i
        }
    }
    return best
}

/** How far [at] is from the line from [a] to [b]. */
private fun distanceToEdge(at: Offset, a: Offset, b: Offset): Float {
    val abx = b.x - a.x
    val aby = b.y - a.y
    val length = abx * abx + aby * aby
    val t = if (length <= 0f) 0f else (((at.x - a.x) * abx + (at.y - a.y) * aby) / length).coerceIn(0f, 1f)
    return hypot(at.x - a.x - t * abx, at.y - a.y - t * aby)
}

/** "Copy all" for a photo: every line, one per line. */
internal fun photoCopyAll(lines: List<PhotoTextLine>): PdfShownText.CopyAll = PdfShownText.all(listOf(PdfPageText(0, lines.map { it.text })))

/** The "Text" pill above the viewer's bar. */
@Composable
internal fun PhotoTextButton(onClick: () -> Unit, modifier: Modifier = Modifier) = EmberTokensFor(emberUi()) {
    PhotoTextButtonBody(onClick = onClick, modifier = modifier)
}

@Composable
private fun PhotoTextButtonBody(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Ember.colors
    Row(
        modifier
            .heightIn(min = 48.dp)
            .background(c.surface3, CircleShape)
            .emberClickable(CircleShape, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(VaultIcons.TextLetter, contentDescription = null, tint = c.coralText, modifier = Modifier.size(20.dp))
        Text(TEXT_BUTTON, style = Ember.type.label, color = c.textPrimary)
    }
}

/**
 * The photo with its [lines] marked, over the sheet that lists them. [onCopy] takes a line or everything and answers
 * with what to say, or null when the phone shows its own.
 */
@Composable
internal fun PhotoTextScreen(
    item: ItemV2,
    image: ImageBitmap,
    lines: List<PhotoTextLine>,
    onCopy: (text: String, done: (String?) -> Unit) -> Unit,
    onClose: () -> Unit,
) = EmberTokensFor(emberUi()) {
    PhotoTextScreenBody(item = item, image = image, lines = lines, onCopy = onCopy, onClose = onClose)
}

@Composable
private fun PhotoTextScreenBody(
    item: ItemV2,
    image: ImageBitmap,
    lines: List<PhotoTextLine>,
    onCopy: (text: String, done: (String?) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    val c = Ember.colors
    val scope = rememberCoroutineScope()
    val zoom = remember(item.id) { ZoomState(scope) }
    var view by remember { mutableStateOf(Size.Zero) }
    var copied by remember(item.id) { mutableStateOf<Int?>(null) }
    var notice by remember(item.id) { mutableStateOf<String?>(null) }
    fun quads(): List<List<Offset>> = lines.map { line ->
        List(4) { textCornerOnScreen(line.corners[it * 2], line.corners[it * 2 + 1], view, image.width, image.height, zoom.scale, zoom.offset) }
    }
    fun say(said: String?, cut: Boolean) {
        notice = when {
            said == com.cairnlabs.core.COPY_PDF_TEXT_FAILED -> com.cairnlabs.core.COPY_TEXT_FAILED
            cut -> PDF_TEXT_COPIED_PART
            else -> said
        }
    }
    fun copyLine(i: Int) {
        copied = i
        onCopy(lines[i].text) { say(it, false) }
    }
    val tapSlop = with(LocalDensity.current) { 12.dp.toPx() }
    val currentTap by rememberUpdatedState<(Offset) -> Unit> { at -> lineAt(at, quads(), tapSlop)?.let(::copyLine) }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.bg)) {
        val sheetMost = maxHeight * if (largeText()) 0.6f else 0.48f
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
                Box(Modifier.fillMaxSize().padding(top = 64.dp).clipToBounds()) {
                    ZoomableImage(image, item, current = true, seen = true, onTap = {}, onZoomed = {}, shared = zoom, onTapAt = { currentTap(it) }, onSize = { view = it })
                    Canvas(Modifier.fillMaxSize()) {
                        for ((i, q) in quads().withIndex()) {
                            val path = Path().apply {
                                moveTo(q[0].x, q[0].y)
                                for (k in 1..3) lineTo(q[k].x, q[k].y)
                                close()
                            }
                            drawPath(path, c.coral.copy(alpha = if (i == copied) 0.55f else 0.32f))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    EmberCircleButton(VaultIcons.ArrowBack, "Back", onClose, fill = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                    Spacer(Modifier.weight(1f))
                    EmberCircleButton(VaultIcons.Close, "Close text", onClose, fill = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                }
            }
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = sheetMost)
                    .background(c.bgSheet, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmberSheetHandle()
                Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(PDF_TEXT_TITLE, style = Ember.type.screenTitle, color = c.textPrimary, modifier = Modifier.weight(1f).semantics { heading() })
                    Box(
                        Modifier.heightIn(min = 48.dp).emberClickable(CircleShape) {
                            val all = photoCopyAll(lines)
                            onCopy(all.text) { say(it, all.cut) }
                        }.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(PDF_TEXT_COPY_ALL, style = Ember.type.label, color = c.coralText) }
                }
                notice?.let { NoticeCard(it, onDismiss = { notice = null }, modifier = Modifier.padding(vertical = 4.dp)) }
                LazyColumn(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    items(lines.size) { i ->
                        val on = i == copied
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (on) c.coralChip else Color.Transparent, RoundedCornerShape(12.dp))
                                .emberClickable(RoundedCornerShape(12.dp)) { copyLine(i) }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(lines[i].text, style = Ember.type.body, color = c.textPrimary, modifier = Modifier.weight(1f).padding(end = 12.dp))
                            Icon(
                                VaultIcons.Copy,
                                contentDescription = null,
                                tint = if (on) c.coralText else c.textTertiary,
                                modifier = Modifier.size(20.dp).semantics { contentDescription = "Copy" },
                            )
                        }
                    }
                }
            }
        }
    }
}
