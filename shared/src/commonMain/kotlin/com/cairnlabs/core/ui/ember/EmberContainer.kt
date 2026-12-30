package com.cairnlabs.core.ui.ember

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/*
 * What pages grow out of, without SharedTransitionLayout: Cairn routes with plain `when` blocks and overlay layers.
 * The tapped element records where it is ([emberOrigin]); the page it opens grows out of that spot and goes back into
 * it (EmberStage.kt, P36.4). The camera has its own way here, since its preview is never moved, faded or copied: the
 * window is cut to a growing rect ([emberReveal]) and only the controls move ([emberGrowContent]).
 */

/** Where each tappable origin was last drawn, in root coordinates. One per app window. */
@Stable
class EmberOrigins {
    private val rects = HashMap<String, Rect>()
    private val corners = HashMap<String, Dp>()
    private val skins = HashMap<String, Color>()
    private val owners = HashMap<String, Any>()

    fun put(key: String, rect: Rect, corner: Dp, owner: Any = key, skin: Color = Color.Transparent) {
        rects[key] = rect
        corners[key] = corner
        skins[key] = skin
        owners[key] = owner
    }

    /** Forgets [key] when the element that drew it last is gone, so nothing grows from or goes back to a stale spot. */
    fun remove(key: String, owner: Any) {
        if (owners[key] !== owner) return
        rects.remove(key)
        corners.remove(key)
        skins.remove(key)
        owners.remove(key)
    }

    /** Where it is on screen; null when it is not, or is scrolled or cut out of view. */
    fun rect(key: String): Rect? = rects[key]?.takeIf { it.width > 1f && it.height > 1f }

    /** Its colour, which the page wears as it leaves it and comes back. */
    fun skin(key: String): Color = skins[key] ?: Color.Transparent

    fun corner(key: String): Dp = corners[key] ?: 16.dp
}

/** The window's origins; null outside the Ember app, where both modifiers do nothing. */
val LocalEmberOrigins = staticCompositionLocalOf<EmberOrigins?> { null }

/** The keys that join an origin to the screen it opens (docs/android-ember-plan.md, "Container keys"). */
object EmberKeys {
    const val CAMERA = "camera"
    const val RECORDER = "recorder"
    const val NEW_NOTE = "note:new"

    /** The cat on the lock screen, which Photos opens out of (never recorded while disguised). */
    const val UNLOCK_CAT = "unlock:cat"

    /** The bar's Search button, which the search page opens out of. */
    const val SEARCH = "search:bar"
    fun album(id: Any): String = "album:$id"
    fun note(id: Any): String = "note:$id"
    fun file(id: Any): String = "file:$id"
    fun search(tab: Any): String = "search:$tab"
    fun settings(row: String): String = "settings:$row"
}

/** The buttons that make something new are orange; what else opens a page is a card or a quiet circle. */
private val ORANGE_ORIGINS = setOf(EmberKeys.CAMERA, EmberKeys.RECORDER, EmberKeys.NEW_NOTE)

/**
 * Records where this element is, so the screen it opens can grow out of it. [corner] is its own radius. [spot] (P36.12)
 * turns the element's whole place in the window into another one, such as the lock screen's door behind the cat.
 */
@Composable
fun Modifier.emberOrigin(key: String, corner: Dp = 16.dp, spot: ((Rect) -> Rect)? = null): Modifier {
    val origins = LocalEmberOrigins.current
    if (!emberUi() || origins == null) return this
    val owner = remember { Any() }
    DisposableEffect(origins, key) { onDispose { origins.remove(key, owner) } }
    val skin = if (key in ORANGE_ORIGINS) Ember.colors.coral else Ember.colors.surface1
    return onGloballyPositioned {
        val at = if (spot == null) it.boundsInRoot() else spot(Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat())))
        origins.put(key, at, corner, owner, skin)
    }
}

/**
 * For a screen whose own surface must not be clipped, faded or scaled (the camera's preview, P22.11): only what is
 * drawn over it grows out of the tapped spot. It starts at the spot's width, centred on it, and moves and scales to
 * its place while it fades in. Reduce motion: a 150 ms fade. Open only.
 */
@Composable
fun Modifier.emberGrowContent(key: String?): Modifier {
    if (!emberUi()) return this
    val origins = LocalEmberOrigins.current
    val reduced = emberReduced()
    val source = remember { key?.let { origins?.rect(it) } }
    val progress = remember { Animatable(0f) }
    val holder = remember { CoordinatesHolder() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        progress.animateTo(1f, if (reduced) EmberMotion.quick(EmberMotion.FadeMs) else EmberMotion.nav(EmberMotion.ContainerOpenMs))
    }
    if (reduced) return graphicsLayer { alpha = progress.value }
    return onPlaced { holder.coordinates = it }.graphicsLayer {
        val p = progress.value
        alpha = contentAlpha(p)
        val placed = holder.coordinates?.takeIf { it.isAttached }
        if (p < 1f && source != null && placed != null && placed.size.width > 0) {
            val from = source.translate(-placed.positionInRoot())
            val w = placed.size.width.toFloat()
            val h = placed.size.height.toFloat()
            val s = growStartScale(from.width, w) + (1f - growStartScale(from.width, w)) * p
            scaleX = s
            scaleY = s
            translationX = (from.center.x - w / 2f) * (1f - p)
            translationY = (from.center.y - h / 2f) * (1f - p)
        } else {
            val s = EmberMotion.ContentFromScale + (1f - EmberMotion.ContentFromScale) * p
            scaleX = s
            scaleY = s
        }
    }
}

/**
 * A clip-only grow, for a screen whose surface must never be faded or scaled (the camera's preview, P22.11): the
 * screen is cut to a rounded rect that grows from the tapped spot to the whole window, 380 ms on `nav`, with the
 * 0.6 scrim behind it. Nothing in it moves or fades; it is only shown more of each frame. Nothing recorded for
 * [key], or reduce motion: it is simply there.
 */
@Composable
fun Modifier.emberReveal(key: String?): Modifier {
    if (!emberUi()) return this
    val origins = LocalEmberOrigins.current
    val reduced = emberReduced()
    val source = remember { key?.let { origins?.rect(it) } }
    val corner = remember { key?.let { origins?.corner(it) } ?: 16.dp }
    val skin = remember { key?.let { origins?.skin(it) } ?: Color.Transparent }
    if (reduced || source == null) return this
    val progress = remember { Animatable(0f) }
    val holder = remember { CoordinatesHolder() }
    // The camera's page is built first; the movement's time starts after its first frame (P36.16).
    LaunchedEffect(Unit) {
        withFrameNanos { }
        progress.animateTo(1f, EmberMotion.nav(EmberMotion.ContainerOpenMs))
    }
    return onPlaced { holder.coordinates = it }
        .drawWithContent {
            val p = progress.value
            if (p < 1f) drawRect(Color.Black.copy(alpha = EmberMotion.ContainerScrim * p))
            drawContent()
            // The button's own colour leaves over the first part, as on every page that grows (P36.16). The camera itself
            // is opened only after the movement, so this never lies over a preview.
            val worn = emberSkinOpening(p)
            if (worn > 0f && skin.alpha > 0f) {
                val origin = holder.coordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
                val grown = GrowShape(source.translate(-origin), p, corner.toPx(), 28.dp.toPx())
                drawOutline(grown.createOutline(size, layoutDirection, this), skin.copy(alpha = skin.alpha * worn))
            }
        }
        .graphicsLayer {
            val p = progress.value
            if (p < 1f) {
                val origin = holder.coordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
                clip = true
                shape = GrowShape(source.translate(-origin), p, corner.toPx(), 28.dp.toPx())
            } else {
                clip = false
            }
        }
}

/** The scale the grown content starts at: the tapped spot's width over the screen's, never under 0.2. */
internal fun growStartScale(spotWidth: Float, screenWidth: Float): Float =
    if (screenWidth <= 0f) 1f else (spotWidth / screenWidth).coerceIn(0.2f, 1f)

private class CoordinatesHolder {
    var coordinates: LayoutCoordinates? = null
}

/** The content's alpha over the open: 0 until 90 ms, 1 from 330 ms. */
internal fun contentAlpha(p: Float): Float =
    ((p - EmberMotion.ContentFadeFrom) / (EmberMotion.ContentFadeTo - EmberMotion.ContentFadeFrom)).coerceIn(0f, 1f)

/** The growing container's rounded rect at [p]: from [from] to the full size, corners [start] -> [mid] -> 0. */
internal class GrowShape(private val from: Rect, private val p: Float, private val start: Float, private val mid: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        fun lerp(a: Float, b: Float) = a + (b - a) * p
        val rect = Rect(lerp(from.left, 0f), lerp(from.top, 0f), lerp(from.right, size.width), lerp(from.bottom, size.height))
        val radius = if (p < 0.5f) start + (mid - start) * (p * 2f) else mid * (1f - (p - 0.5f) * 2f)
        return Outline.Rounded(RoundRect(rect, CornerRadius(radius.coerceAtLeast(0f))))
    }
}
