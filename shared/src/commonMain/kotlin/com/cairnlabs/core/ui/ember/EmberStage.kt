package com.cairnlabs.core.ui.ember

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.doorBrush
import com.cairnlabs.core.ui.theme.animationsOn
import kotlin.math.hypot
import kotlin.math.max

/*
 * P36.4: how Ember's pages move (the prototype, docs/design/prototype/cairn/src/app.html: push, grow, pop, swap).
 * What may move, and for how long, is decided in EmberPictures.kt; this file only draws it.
 *
 * The page that is left is gone from the app in the same frame: its state, its effects, its Back. What moves is its
 * picture, a drawing recorded as it was last drawn. The page now shown is the real one from the first frame.
 * Nothing here moves the layout, only the drawing, so a tap always lands where the page will be.
 */

/** The open vault's pictures; null off Ember and while locked, where everything here stands still. */
internal val LocalEmberPictures = staticCompositionLocalOf<EmberPictures?> { null }

/** Less movement: the app's own Reduce motion, or the phone's "Remove animations". Every movement is then a short fade. */
@Composable
internal fun emberCalm(): Boolean = emberReduced() || !animationsOn()

/** Around the unlocked app, and only there. [vault]: the open one; another vault opens the pictures again. */
@Composable
internal fun EmberPicturesScope(pictures: EmberPictures, vault: Any?, content: @Composable () -> Unit) {
    if (!emberUi()) {
        content()
        return
    }
    remember(vault) { pictures.opened() }
    CompositionLocalProvider(LocalEmberPictures provides pictures, content = content)
}

/** While this is shown nothing is pictured: put it beside the camera and the scanner. */
@Composable
internal fun EmberNoPictures() {
    val pictures = LocalEmberPictures.current ?: return
    DisposableEffect(pictures) {
        val release = pictures.hold()
        onDispose { release() }
    }
}

/** What only fades in a wide window: the pages and tabs beside the rail, and what opens beside a list. */
private val FADES_WHEN_WIDE = setOf(EmberPlace.PAGE, EmberPlace.TABS, EmberPlace.TAB_BUTTONS, EmberPlace.GROUP, EmberPlace.EDITOR, EmberPlace.READER, EmberPlace.OVER_MENU, EmberPlace.SEARCH)

@Composable
private fun rememberEmberMovement(place: EmberPlace, pictures: EmberPictures, pictured: Boolean = true): EmberMovement<GraphicsLayer> {
    val graphics = LocalGraphicsContext.current
    val scope = rememberCoroutineScope()
    val movement = remember(pictures, graphics) {
        EmberMovement(place, pictures, scope, make = { if (pictured) graphics.createGraphicsLayer() else null }, free = graphics::releaseGraphicsLayer)
    }
    // P36.13: a page as wide as a tablet does not slide or grow across it, and a list keeps still beside its page.
    movement.calm = emberCalm() || (place in FADES_WHEN_WIDE && emberPanes().rail)
    DisposableEffect(movement) {
        pictures.add(place, movement)
        onDispose {
            movement.forget()
            pictures.remove(place, movement)
        }
    }
    return movement
}

/** Draws the content into [movement]'s picture as it draws it; without a picture where there may be none. */
private fun Modifier.pictured(movement: EmberMovement<GraphicsLayer>, pictured: Boolean = true): Modifier = drawWithContent {
    val layer = movement.layer(pictured)
    if (layer == null) {
        drawContent()
    } else {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

private val DrawScope.rtl: Boolean get() = layoutDirection == LayoutDirection.Rtl

/** The place on screen, for turning an origin's place in the window into one in this drawing. */
private class Placed {
    var at = Offset.Zero
}

private fun Modifier.placed(place: Placed): Modifier = onPlaced { place.at = it.positionInRoot() }

/** What a page grows out of and goes back into: its place in this drawing, its corner and its colour. */
private class EmberSpot(val rect: Rect, val corner: Float, val skin: Color)

private fun Density.spotOf(movement: EmberMovement<*>, origins: EmberOrigins?, at: Offset): EmberSpot? {
    val key = movement.spot
    val rect = key?.let { origins?.rect(it) } ?: movement.source ?: return null
    return EmberSpot(rect.translate(-at), (key?.let { origins?.corner(it) } ?: 16.dp).toPx(), key?.let { origins?.skin(it) } ?: Color.Transparent)
}

/** How far the shown page is grown, and the spot's colour over it; null when nothing grows or shrinks it. */
private class Growing(val spot: EmberSpot, val open: Float, val skin: Float)

private fun Density.growing(movement: EmberMovement<*>, origins: EmberOrigins?, at: Offset): Growing? {
    val pull = movement.pull
    val growing = movement.move == EmberMove.GROW && !movement.calm
    val pulled = movement.move == EmberMove.NONE && pull > 0f && movement.grown
    if (!growing && !pulled) return null
    val spot = spotOf(movement, origins, at) ?: return null
    return if (growing) Growing(spot, movement.progress, emberSkinOpening(movement.progress)) else Growing(spot, 1f - pull * GROWN_PULL, 0f)
}

/**
 * On the shown page while it grows out of its spot or is pulled back towards it: the dim behind, then the page clipped
 * by its own layer to the growing rounded rect (no drawn path, P36.16), with the spot's colour over it.
 */
private fun Modifier.emberGrowClip(movement: EmberMovement<*>, origins: EmberOrigins?, at: () -> Offset): Modifier =
    drawBehind { growing(movement, origins, at())?.let { dim(it.open) } }
        .graphicsLayer {
            val g = growing(movement, origins, at())
            clip = g != null
            shape = if (g == null) RectangleShape else GrowShape(g.spot.rect, g.open, g.spot.corner, g.spot.corner)
        }
        .drawWithContent {
            drawContent()
            growing(movement, origins, at())?.let { skin(it.spot, it.skin) }
        }

private fun DrawScope.dim(open: Float) = drawRect(Color.Black.copy(alpha = EmberMotion.ContainerScrim * open))

private fun DrawScope.skin(spot: EmberSpot, skin: Float) {
    if (skin > 0f && spot.skin.alpha > 0f) drawRect(spot.skin.copy(alpha = spot.skin.alpha * skin))
}

/** The dimmed page behind, then the picture [layer] cut by its own outline to [open] of the way from the spot. */
private fun DrawScope.shrunk(spot: EmberSpot, open: Float, skin: Float, layer: GraphicsLayer) {
    dim(open)
    val outline = GrowShape(spot.rect, open, spot.corner, spot.corner).createOutline(size, layoutDirection, this) as Outline.Rounded
    val r = outline.roundRect
    layer.setRoundRectOutline(Offset(r.left, r.top), Size(r.width, r.height), r.topLeftCornerRadius.x)
    layer.clip = true
    drawLayer(layer)
    if (skin > 0f && spot.skin.alpha > 0f) drawRoundRect(spot.skin.copy(alpha = spot.skin.alpha * skin), Offset(r.left, r.top), Size(r.width, r.height), r.topLeftCornerRadius)
}

/** A shape in the spot's colour going back into it, for a layer that has no picture (the camera). */
private fun DrawScope.shrunkBlank(spot: EmberSpot, open: Float, skin: Float, fill: Color) {
    dim(open)
    val r = (GrowShape(spot.rect, open, spot.corner, spot.corner).createOutline(size, layoutDirection, this) as Outline.Rounded).roundRect
    drawRoundRect(fill, Offset(r.left, r.top), Size(r.width, r.height), r.topLeftCornerRadius)
    if (skin > 0f && spot.skin.alpha > 0f) drawRoundRect(spot.skin.copy(alpha = spot.skin.alpha * skin), Offset(r.left, r.top), Size(r.width, r.height), r.topLeftCornerRadius)
}

/** A picture fading away. Its alpha belongs to the layer, which is let go right after, so it is never put back. */
private fun DrawScope.fading(layer: GraphicsLayer, alpha: Float) {
    layer.clip = false
    layer.alpha = alpha.coerceIn(0f, 1f)
    drawLayer(layer)
}

private class LastKey<K> {
    var key: K? = null
}

/**
 * A place that shows one page at a time ([key]); [move] says how one takes another's place, [spot] which origin a page
 * grows out of, and [pictured] which pages may leave a picture at all. Off Ember: only [content].
 *
 * Under a Back gesture the page follows the finger. The page underneath is not running, and a picture of it could not
 * be kept that long (A1), so the plain canvas shows there until the finger lets go.
 */
@Composable
internal fun <K : Any> EmberStage(
    place: EmberPlace,
    key: K,
    move: (from: K?, to: K) -> EmberMove,
    spot: (K) -> String? = { null },
    pictured: (K) -> Boolean = { true },
    content: @Composable () -> Unit,
) {
    val pictures = LocalEmberPictures.current
    if (!emberUi() || pictures == null) {
        content()
        return
    }
    val movement = rememberEmberMovement(place, pictures)
    val origins = LocalEmberOrigins.current
    val last = remember(movement) { LastKey<K>() }
    if (last.key != key) {
        val from = last.key
        last.key = key
        val asked = move(from, key)
        val at = when (asked) {
            EmberMove.GROW -> spot(key)
            EmberMove.SHRINK -> from?.let(spot)
            else -> null
        }
        movement.turn(asked, at, at?.let { origins?.rect(it) })
    }
    LaunchedEffect(movement, key) {
        movement.run({ EmberMotion.pageMove(it, movement.calm) }) { movement.spot?.let { origins?.rect(it) } != null }
    }
    val may = pictured(key)
    val canvas = Ember.colors.bg
    val placed = remember { Placed() }
    Box(Modifier.fillMaxSize().placed(placed).drawWithContent { stage(movement, spotOf(movement, origins, placed.at), canvas) }) {
        key(key) {
            // Its own layer, so a movement only moves it and does not draw it again.
            Box(Modifier.fillMaxSize().emberGrowClip(movement, origins) { placed.at }.pictured(movement, may).background(canvas)) { content() }
        }
    }
}

private fun ContentDrawScope.stage(movement: EmberMovement<GraphicsLayer>, spot: EmberSpot?, canvas: Color) {
    val p = movement.progress
    val left = movement.left
    val move = movement.move
    val pull = movement.pull
    when {
        move == EmberMove.NONE && pull > 0f -> {
            drawRect(canvas)
            if (movement.grown && spot != null) {
                drawContent()
            } else {
                clipRect { translate(left = emberShiftPulled(pull, rtl) * size.width) { this@stage.drawContent() } }
            }
        }
        move == EmberMove.NONE -> drawContent()
        movement.calm -> {
            drawContent()
            if (left != null) fading(left, 1f - p)
        }
        move == EmberMove.GROW && spot != null -> {
            if (left != null) drawLayer(left) else drawRect(canvas)
            drawContent()
        }
        move == EmberMove.SHRINK && spot != null -> {
            drawContent()
            if (left != null) shrunk(spot, 1f - p, emberSkinClosing(p), left)
        }
        else -> clipRect {
            translate(left = emberShiftIn(move, p, rtl) * size.width) { this@stage.drawContent() }
            if (left != null) {
                left.clip = false
                // Cut to its own page: the left menu's card stands past the window's end, and would be drawn over the new page.
                translate(left = emberShiftOut(move, p, rtl) * size.width) { clipRect { drawLayer(left) } }
            }
        }
    }
}

// ---- Layers over the tabs: the note editor, the file reader, the recorder, the camera ----

/**
 * What lets a layer over the tabs come out of what was tapped and go back into it. The layer itself still ends in the
 * same frame, its state, its effects and its Back with it; only its picture goes back ([EmberRetractBack]). With no
 * picture (the camera) a plain black shape goes back. Null off Ember.
 */
@Stable
class EmberRetract internal constructor(internal val movement: EmberMovement<GraphicsLayer>, internal val picture: Boolean) {
    internal var key: String? = null
    internal val placed = PlacedRef()
}

/** [Placed] for a public class. */
internal class PlacedRef {
    var at = Offset.Zero
}

@Composable
internal fun rememberEmberRetract(place: EmberPlace, picture: Boolean = true): EmberRetract? {
    val pictures = LocalEmberPictures.current
    if (!emberUi() || pictures == null) return null
    val movement = rememberEmberMovement(place, pictures, picture)
    return remember(movement) { EmberRetract(movement, picture) }
}

/**
 * On the root of a layer over the tabs: it comes out of the origin recorded for [key], or is pushed in when there is
 * none on screen, follows a Back gesture, and is pictured as it draws. The camera (no picture) only notes the key:
 * its preview is never moved, faded or copied.
 */
@Composable
fun Modifier.emberRetractFrom(retract: EmberRetract?, key: String?): Modifier {
    if (retract == null) return this
    retract.key = key
    if (!retract.picture) return this
    val movement = retract.movement
    val origins = LocalEmberOrigins.current
    val placed = retract.placed
    return onPlaced { placed.at = it.positionInRoot() }
        .emberGrowClip(movement, origins) { placed.at }
        .drawWithContent {
            val p = movement.progress
            val pull = movement.pull
            val move = movement.move
            when {
                move == EmberMove.PUSH && !movement.calm ->
                    clipRect { translate(left = emberShiftIn(move, p, rtl) * size.width) { this@drawWithContent.drawContent() } }
                move == EmberMove.NONE && pull > 0f && !(movement.grown && spotOf(movement, origins, placed.at) != null) ->
                    clipRect { translate(left = emberShiftPulled(pull, rtl) * size.width) { this@drawWithContent.drawContent() } }
                else -> drawContent()
            }
        }
        .graphicsLayer { alpha = if (movement.calm && movement.move != EmberMove.NONE) movement.progress else 1f }
        .pictured(movement)
}

private class WasOpen {
    var open = false
}

/**
 * Right after where the layer is drawn: runs its opening, and draws its closing once [open] turns false. The picture
 * goes back into the spot in 300 ms while the page behind lightens, or is pushed out to the side it came from.
 * [container]: what goes back when there is no picture. A lock takes the layer's parent and the picture in one frame.
 */
@Composable
fun EmberRetractBack(retract: EmberRetract?, open: Boolean, container: Color = Ember.colors.bg, modifier: Modifier = Modifier) {
    if (retract == null) return
    val movement = retract.movement
    val origins = LocalEmberOrigins.current
    val was = remember(retract) { WasOpen() }
    if (was.open != open) {
        was.open = open
        val key = retract.key
        movement.begin(if (open) EmberMove.GROW else EmberMove.SHRINK, key, key?.let { origins?.rect(it) })
    }
    LaunchedEffect(movement, open) {
        movement.run({ EmberMotion.pageMove(it, movement.calm) }) { movement.spot?.let { origins?.rect(it) } != null }
    }
    val placed = remember { Placed() }
    Box(
        modifier.fillMaxSize().placed(placed).drawBehind {
            val move = movement.move
            val left = movement.left
            val p = movement.progress
            val spot = spotOf(movement, origins, placed.at)
            when {
                move != EmberMove.SHRINK && move != EmberMove.BACK -> Unit
                movement.calm -> if (left != null) fading(left, 1f - p)
                // Whole again, if it was already on its way into the spot when the spot went away.
                move == EmberMove.BACK -> if (left != null) clipRect { left.clip = false; translate(left = emberShiftOut(move, p, rtl) * size.width) { drawLayer(left) } }
                spot == null -> Unit
                left != null -> shrunk(spot, 1f - p, emberSkinClosing(p), left)
                !retract.picture -> shrunkBlank(spot, 1f - p, emberSkinClosing(p), container)
            }
        },
    )
}

/** Around the tabs: they move aside for a layer that is pushed in over them, and come back with the finger. */
@Composable
internal fun Modifier.emberUnder(): Modifier {
    val pictures = LocalEmberPictures.current
    if (!emberUi() || pictures == null) return this
    return drawWithContent {
        val shift = emberUnderShift(pictures.over, rtl)
        if (shift == 0f) drawContent() else clipRect { translate(left = shift * size.width) { this@drawWithContent.drawContent() } }
    }.graphicsLayer { }
}

// ---- The tabs ----

/** A tab change: each page moves as one, its top bar with it, and its floating buttons; the bottom bar stays. */
@Stable
internal class EmberTabStage(val page: EmberMovement<GraphicsLayer>, val buttons: EmberMovement<GraphicsLayer>) {
    var pageAt = Offset.Zero
    var width = 0f
    var buttonsAt = Offset.Zero
    var leftButtonsAt = Offset.Zero

    fun begin(move: EmberMove) {
        leftButtonsAt = buttonsAt
        page.turn(move)
        buttons.turn(move)
    }

    suspend fun run() {
        try {
            page.run({ EmberMotion.pageMove(it, page.calm) })
        } finally {
            // The buttons have no time of their own. A newer change has already begun when this one was cancelled.
            if (page.move == EmberMove.NONE) buttons.land()
        }
    }
}

internal val LocalEmberTabs = staticCompositionLocalOf<EmberTabStage?> { null }

/** The home tabs' stage, with [tab] now shown; null off Ember. */
@Composable
internal fun rememberEmberTabs(tab: VaultTab): EmberTabStage? {
    val pictures = LocalEmberPictures.current
    if (!emberUi() || pictures == null) return null
    val page = rememberEmberMovement(EmberPlace.TABS, pictures)
    val buttons = rememberEmberMovement(EmberPlace.TAB_BUTTONS, pictures)
    val stage = remember(page, buttons) { EmberTabStage(page, buttons) }
    val last = remember(stage) { LastKey<VaultTab>() }
    if (last.key != tab) {
        // The left menu's pages stand where the tabs do, but [EmberPlace.OVER_MENU] moves them.
        val move = if (tab == VaultTab.VAULT || last.key == VaultTab.VAULT) EmberMove.NONE else emberTabMove(last.key, tab)
        last.key = tab
        stage.begin(move)
    }
    LaunchedEffect(stage, tab) { stage.run() }
    return stage
}

/** On a tab's page, its top bar included: all of it moves with the one before it. */
@Composable
internal fun Modifier.emberTabPage(): Modifier {
    val stage = LocalEmberTabs.current ?: return this
    val canvas = Ember.colors.bg
    return onPlaced {
        stage.pageAt = it.positionInRoot()
        stage.width = it.size.width.toFloat()
    }.drawWithContent {
        val page = stage.page
        val move = page.move
        val p = page.progress
        if (move == EmberMove.NONE) {
            drawContent()
            return@drawWithContent
        }
        clipRect {
            if (page.calm) {
                this@drawWithContent.drawContent()
                drawRect(canvas.copy(alpha = 1f - p))
                page.left?.let { fading(it, 1f - p) }
                stage.buttons.left?.let { translate(stage.leftButtonsAt.x - stage.pageAt.x, stage.leftButtonsAt.y - stage.pageAt.y) { fading(it, 1f - p) } }
            } else {
                translate(left = emberShiftIn(move, p, rtl) * size.width) { this@drawWithContent.drawContent() }
                translate(left = emberShiftOut(move, p, rtl) * size.width) {
                    page.left?.let { drawLayer(it) }
                    stage.buttons.left?.let { translate(stage.leftButtonsAt.x - stage.pageAt.x, stage.leftButtonsAt.y - stage.pageAt.y) { drawLayer(it) } }
                }
            }
        }
    }.graphicsLayer { }.pictured(stage.page)
}

/** On a tab's floating buttons: they come in with their page. */
@Composable
internal fun Modifier.emberTabButtons(): Modifier {
    val stage = LocalEmberTabs.current ?: return this
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return onPlaced { stage.buttonsAt = it.positionInRoot() }
        .graphicsLayer {
            val move = stage.page.move
            when {
                move == EmberMove.NONE -> Unit
                stage.page.calm -> alpha = stage.page.progress
                else -> translationX = emberShiftIn(move, stage.page.progress, rtl) * stage.width
            }
        }
        .pictured(stage.buttons)
}

// ---- The unlock ----

/**
 * After an unlock Photos opens out of the cat's circle in 420 ms. The pad is gone in the same frame: behind the circle
 * there is only the canvas and the circle's own orange, drawn here, never a picture of the lock screen. While disguised
 * there is no cat on the lock screen, so nothing was recorded and it is a plain fade, as with less movement. Nothing
 * here knows which vault opened: a decoy opens the same way. Nothing waits for it, and a lock removes it with the app.
 */
@Composable
internal fun EmberUnlock(content: @Composable () -> Unit) {
    val origins = LocalEmberOrigins.current
    val calm = emberCalm()
    val cat = remember { if (calm) null else origins?.rect(EmberKeys.UNLOCK_CAT) }
    val opening = remember { UnlockOpening() }
    LaunchedEffect(opening) {
        emberRun(0f, if (cat == null) EmberMotion.quick(EmberMotion.FadeMs) else EmberMotion.page(EmberMotion.UnlockMs), calm, UNLOCK_MAX_MS) { opening.progress = it }
    }
    val canvas = Ember.colors.bg
    val orange = remember(cat) { cat?.let { doorBrush(it) } }
    Box(
        Modifier
            .fillMaxSize()
            .drawWithContent {
                val p = opening.progress
                if (cat == null || orange == null || p >= 1f) {
                    drawContent()
                    return@drawWithContent
                }
                drawRect(canvas)
                drawCircle(orange, radius = cat.width / 2f, center = cat.center)
                val circle = Rect(cat.center, unlockRadius(cat.center.x, cat.center.y, size.width, size.height) * p)
                clipPath(Path().apply { addOval(circle) }) { this@drawWithContent.drawContent() }
            }
            .graphicsLayer { alpha = if (cat == null) opening.progress else 1f },
    ) { content() }
}

/** No picture is involved, so a slow first frame of Photos may take its time; the app is usable under it all the same. */
private const val UNLOCK_MAX_MS = 1_000L

private class UnlockOpening {
    var progress by mutableFloatStateOf(0f)
}

/** The radius that reaches the farthest corner of the window from the cat. */
internal fun unlockRadius(x: Float, y: Float, width: Float, height: Float): Float = hypot(max(x, width - x), max(y, height - y))
