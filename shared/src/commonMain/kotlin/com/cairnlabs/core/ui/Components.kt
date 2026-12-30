package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.EmberMotion
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberSheetHandle
import com.cairnlabs.core.ui.ember.EmberSwitch
import com.cairnlabs.core.ui.ember.LocalEmberBarButton
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.RiseIn
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** How open the iris is: the brand kit's three states, as a share of the ring's radius. */
object Iris {
    const val LOCKED = 0.125f
    const val RESTING = 0.325f
    const val OPEN = 0.6f
}

/**
 * The brand mark (brand kit, P8.3): a ring and six blades, each a side of a
 * hexagon of radius `opening × ring radius` extended out to the ring. The
 * blades turn slightly as the iris closes, like a real one. Decorative, so it
 * is hidden from screen readers.
 */
@Composable
fun IrisMark(
    opening: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    stroke: Dp = 2.dp,
) {
    Canvas(modifier.clearAndSetSemantics { }) {
        val w = stroke.toPx()
        val ringR = min(size.width, size.height) / 2 - w / 2
        val c = Offset(size.width / 2, size.height / 2)
        val h = (opening.coerceIn(0.02f, 0.95f)) * ringR
        val rotation = (Iris.RESTING - opening) * 46f
        drawCircle(color, radius = ringR, center = c, style = Stroke(w))
        val pts = List(6) {
            val a = (rotation - 90f + 60f * it) * (kotlin.math.PI.toFloat() / 180f)
            Offset(h * cos(a), h * sin(a))
        }
        for (i in 0 until 6) {
            val v = pts[i]
            val n = pts[(i + 1) % 6]
            val len = hypot(v.x - n.x, v.y - n.y)
            val dx = (v.x - n.x) / len
            val dy = (v.y - n.y) / len
            val b = v.x * dx + v.y * dy
            val t = -b + sqrt(b * b - (h * h - ringR * ringR))
            drawLine(color, c + n, c + Offset(v.x + t * dx, v.y + t * dy), w, StrokeCap.Round)
        }
    }
}

/** The mark, springing to [opening] whenever it changes (the lock and unlock movement). */
@Composable
fun AnimatedIris(opening: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, stroke: Dp = 2.dp) {
    val o by animateFloatAsState(opening, VaultMotion.mark(), label = "iris")
    IrisMark(o, modifier, color, stroke)
}

/**
 * Fades and rises into place the first time it is shown (docs/DESIGN.md:
 * "arrive smoothly"). [order] staggers siblings by 40 ms each, no further past
 * the eighth ([RiseIn]), and **stays 0 on a secret screen**. Leaving is never
 * animated here: content that goes, goes in the same frame. With "Remove
 * animations" on it is simply there.
 */
@Composable
fun Modifier.arrive(order: Int = 0): Modifier {
    val moving = animationsOn() && !LocalInSlidingPage.current
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    // Ember (Android): a list item's arrival, 300 ms `ease` (motion.md 10).
    val spec = if (com.cairnlabs.core.ui.ember.EmberMotion.active) com.cairnlabs.core.ui.ember.EmberMotion.ease<Float>(300, reduced = com.cairnlabs.core.ui.ember.EmberMotion.reduced) else VaultMotion.hero<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        if (order > 0) delay(if (com.cairnlabs.core.ui.ember.EmberMotion.active) order.coerceIn(0, RiseIn.MAX_ITEMS - 1) * com.cairnlabs.core.ui.ember.EmberMotion.StaggerMs.toLong() else RiseIn.delayMs(order))
        launch { fade.animateTo(1f, fadeSpec) }
        progress.animateTo(1f, spec)
    }
    return graphicsLayer {
        val p = progress.value
        alpha = fade.value.coerceIn(0f, 1f)
        // Ember (Android): a list item's arrival, 8 dp (motion.md 10); else the old 28 dp.
        translationY = (1f - p) * (if (EmberMotion.active) EMBER_ARRIVE_DP else 28f).dp.toPx()
    }
}

/** Ember's arrival distance for something new in a list or on a page (motion.md 10). */
internal const val EMBER_ARRIVE_DP = 8f

/**
 * P32.13: comes up from the bottom edge by its own height and fades in, with `move` (as [VaultMotion.bar]), the first
 * time it is shown; for a bar that sits at the bottom (the Undo bar). It leaves at once, like [arrive]'s users.
 */
@Composable
fun Modifier.barIn(): Modifier {
    val moving = animationsOn() && !LocalInSlidingPage.current
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.move<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        launch { fade.animateTo(1f, fadeSpec) }
        progress.animateTo(1f, spec)
    }
    return graphicsLayer {
        alpha = fade.value.coerceIn(0f, 1f)
        translationY = (1f - progress.value) * size.height
    }
}

/**
 * Zooms and fades in the first time it is shown, for full-screen overlays (the
 * viewer, the camera). Like [arrive], it never animates leaving: closing or
 * locking removes the overlay in the same frame, even when the app is in the
 * background and no frames are drawn.
 *
 * [backdrop], for the dark overlays, fills the whole place behind the zoom and
 * only fades, so the screen underneath never shows sharp in the rim the content
 * has not reached yet. [covered]: the place was already that colour, so the
 * backdrop is solid from the first frame. Nothing moves or shows but a solid
 * backdrop until [ready], for content that should arrive with its picture in it.
 * Once arrived the backdrop is no longer drawn: the content covers the place, and
 * the viewer's own black may then fade for its swipe down (P22.4).
 */
@Composable
fun Modifier.arriveZoom(backdrop: Color = Color.Unspecified, covered: Boolean = false, ready: Boolean = true): Modifier {
    val moving = animationsOn()
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    // Ember (Android): the container transform's open, 420 ms `nav` (motion.md 3); else the old quick pop.
    val spec = if (EmberMotion.active) VaultMotion.hero<Float>() else VaultMotion.snappy<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    val solid = remember { covered }
    val arrived = remember { mutableStateOf(!moving) }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        coroutineScope {
            launch { fade.animateTo(1f, fadeSpec) }
            progress.animateTo(1f, spec)
        }
        arrived.value = true
    }
    // Before the layer, so the backdrop is not scaled with the content.
    return drawBehind {
        if (backdrop.isSpecified && !arrived.value) drawRect(backdrop, alpha = if (solid) 1f else fade.value.coerceIn(0f, 1f))
    }.graphicsLayer {
        val p = progress.value
        alpha = fade.value.coerceIn(0f, 1f)
        // Ember (Android): the container transform's content scale, 0.92 to 1 (motion.md 3); else 0.94.
        val from = if (EmberMotion.active) EmberMotion.ContentFromScale else 0.94f
        val s = from + (1f - from) * p
        scaleX = s
        scaleY = s
    }
}

/**
 * A horizontal shake for a wrong pattern, PIN or phrase. Call [shake]; apply
 * [modifier] to what should move.
 */
@Stable
class Shake {
    internal val offset = Animatable(0f)

    suspend fun shake() {
        offset.snapTo(0f)
        offset.animateTo(0f, spring(dampingRatio = 0.25f, stiffness = 900f), initialVelocity = 2400f)
    }

    val modifier: Modifier get() = Modifier.graphicsLayer { translationX = offset.value }
}

@Composable
fun rememberShake(): Shake = remember { Shake() }

/**
 * A centred, scrolling column for one-step screens (setup, unlock, repair), at
 * most 480 dp wide. [centerVertically] sits short content in the middle of
 * the screen instead of at the top.
 *
 * [actions] are the step's buttons. Where [pinsActions] allows, they stay at
 * the bottom of the screen and only [content] scrolls above them (F26); else
 * they follow the content and scroll with it.
 *
 * P32.12: it tells a keypad on the page how tall the scrolling area and the page are ([LocalPageRoom]), so the pad
 * can make its keys smaller instead of pushing its bottom row under the fold on a short phone.
 */
@Composable
fun StepColumn(
    modifier: Modifier = Modifier,
    centerVertically: Boolean = false,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val room = remember { PageRoom() }
    // P36.13: on a tall tablet the step is a page of its own in the middle, so its buttons stay near what they are about.
    val apart = actions != null && emberUi() && com.cairnlabs.core.ui.ember.emberWidthClass().wide
    val page = if (apart) Modifier.heightIn(max = com.cairnlabs.core.ui.ember.EmberAdaptive.StepMaxHeight) else Modifier
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BoxWithConstraints(page.fillMaxSize()) {
        val pinned = actions?.takeIf { pinsActions(fontScale, maxHeight) }
        val following = actions?.takeIf { pinned == null }
        val minHeight = if (centerVertically) maxHeight else 0.dp
        val column = Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 24.dp)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.weight(1f).fillMaxWidth().onSizeChanged { room.viewport = it.height }.verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                // The page's own height is read inside the centring box, so a short page reads short, not the screen's height.
                Box(column.heightIn(min = minHeight), contentAlignment = if (centerVertically) Alignment.Center else Alignment.TopCenter) {
                    Column(
                        Modifier.fillMaxWidth().onSizeChanged { room.content = it.height }
                            .padding(top = 16.dp, bottom = if (pinned == null) 16.dp else 0.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val short = this@BoxWithConstraints.maxHeight < SHORT_PAGE_BELOW
                        CompositionLocalProvider(LocalPageRoom provides room) {
                            CompositionLocalProvider(LocalShortPage provides short, LocalPageHeight provides this@BoxWithConstraints.maxHeight) {
                                content()
                                following?.invoke(this)
                            }
                        }
                    }
                }
            }
            if (pinned != null) {
                Column(column.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, content = pinned)
            }
        }
    } }
}

/**
 * P32.12: how tall a [StepColumn]'s scrolling area ([viewport]) and its page ([content], padding included) are, in px.
 * The column writes both at each layout; a keypad on the page reads them to fit ([fittedSize]).
 */
@Stable
internal class PageRoom {
    var viewport by mutableIntStateOf(0)
    var content by mutableIntStateOf(0)
}

/** P36.1: a [StepColumn] under this tall (a 320 x 568 phone) draws its unlock or setup page tighter, so the pad fits. */
internal val SHORT_PAGE_BELOW = 580.dp
internal val LocalShortPage = staticCompositionLocalOf { false }

/** P36.12: how tall the [StepColumn] around this point is; 0 outside one. */
internal val LocalPageHeight = staticCompositionLocalOf { 0.dp }

/** The [PageRoom] of the [StepColumn] around this point; null outside one (a pad there keeps its full size). */
internal val LocalPageRoom = staticCompositionLocalOf<PageRoom?> { null }

/**
 * P32.12: the size of a pad's elastic part so that its page needs no scroll. [rows] of it are stacked (four rows of PIN
 * keys; one pattern square), so each row gives up a share of the page's overflow, or takes a share of its spare
 * height; never smaller than [least] (still easy to hit) or larger than [most] (the size on a tall phone). All in px.
 * Below [least] the page scrolls, as it did before.
 */
internal fun fittedSize(viewport: Int, content: Int, current: Float, rows: Int, least: Float, most: Float): Float =
    (current + (viewport - content).toFloat() / rows).coerceIn(least, most)

/**
 * Whether a step's buttons stay at the bottom of the screen: at ordinary text sizes on an upright phone. With large
 * text, or on a short screen, pinned buttons would leave too little room to read in, so they scroll with the page.
 */
internal fun pinsActions(fontScale: Float, height: Dp): Boolean = fontScale <= PIN_MAX_FONT_SCALE && height >= PIN_MIN_HEIGHT

private const val PIN_MAX_FONT_SCALE = 1.15f
private val PIN_MIN_HEIGHT = 560.dp

/**
 * The one header of a pushed page or a full-screen flow (P26.4, audit M4): a ← (a page) or ✕ (a flow) at the top left,
 * then its title. Every such screen draws this, not a centred title with a button at the bottom.
 */
@Composable
internal fun FlowHeader(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, back: Boolean = false) {
    val ember = emberUi()
    Row(modifier.fillMaxWidth().padding(top = if (ember) 8.dp else 4.dp, bottom = if (ember) 12.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // P36.8, Ember: the same floating circle as in a page's top bar.
        CompositionLocalProvider(LocalEmberBarButton provides ember) {
            VaultIconButton(onClick = onClose) {
                Icon(if (back) VaultIcons.ArrowBack else VaultIcons.Close, contentDescription = if (back) "Back" else "Close")
            }
        }
        val style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.titleLarge
        Text(title, style = style, modifier = Modifier.padding(start = if (ember) 12.dp else 4.dp).semantics { heading() })
    }
}

/** A step's title. */
@Composable
internal fun Title(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.headlineMedium,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(bottom = 12.dp),
    )
}

/** A paragraph under a title. Muted unless a [color] says otherwise. */
@Composable
internal fun Body(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Center,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        textAlign = align,
        modifier = modifier.fillMaxWidth().padding(bottom = 10.dp),
    )
}

/* ---- Buttons ---- */

/** The brand kit's button: a pill at least this tall. */
internal val BUTTON_HEIGHT = 56.dp

/** How faded something that can't be pressed is. */
private const val DISABLED_ALPHA = 0.4f

/**
 * The shared body of the filled buttons: a full-width pill that shrinks while
 * pressed. [fill] paints it when the colour is a gradient, which a button's own
 * colours can't hold.
 */
@Composable
private fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    icon: ImageVector?,
    container: Color,
    content: Color,
    fill: Brush? = null,
    border: BorderStroke? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        border = border,
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container,
            disabledContentColor = content,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BUTTON_HEIGHT)
            .pressScale(enabled)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .then(if (fill != null) Modifier.background(fill, CircleShape) else Modifier),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.MediumContainerHeight)))
            Spacer(Modifier.size(10.dp))
        }
        Text(text, style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight), textAlign = TextAlign.Center)
    }
}

/** The primary action on a ground of its own (P31's welcome): the caller's [fill] and words' colour. */
@Composable
internal fun GroundAction(text: String, onClick: () -> Unit, fill: Brush, content: Color, modifier: Modifier = Modifier) {
    PillButton(text, onClick, modifier, enabled = true, icon = null, container = Color.Transparent, content = content, fill = fill)
}

/**
 * The one thing to do next on a screen: the Ember gradient with dark text.
 * **At most one per screen** (DESIGN.md principle 2); anything else is a
 * [TonalAction] or a [QuietAction].
 */
@Composable
fun PrimaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    if (emberUi()) {
        // Ember: the main action is the inverse of the canvas, white on dark and black on light.
        val c = Ember.colors
        PillButton(text, onClick, modifier, enabled, icon, container = c.inverse, content = c.onInverse)
        return
    }
    PillButton(text, onClick, modifier, enabled, icon, container = Color.Transparent, content = Brand.OnEmber, fill = Brand.Gradient)
}

/**
 * A main button that makes something new (a photo, a recording, a note): on the empty pages, as the floating
 * Camera, Record, Doc scan and New note. In Ember it takes the brand gradient with dark text, in both themes;
 * every other main button is [PrimaryAction]. The old look draws both the same.
 */
@Composable
fun CreateAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    if (emberUi()) {
        PillButton(text, onClick, modifier, enabled, icon, container = Color.Transparent, content = Brand.OnEmber, fill = Brand.Gradient)
        return
    }
    PrimaryAction(text, onClick, modifier, enabled, icon)
}

/** A second choice beside or under the primary one: a filled pill on the raised colour. */
@Composable
fun TonalAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    if (emberUi()) {
        // Ember's secondary pill: outlined, on the canvas in dark and on white in light.
        val c = Ember.colors
        PillButton(
            text, onClick, modifier, enabled, icon,
            container = if (c.isDark) Color.Transparent else c.surface1, content = c.textPrimary,
            border = BorderStroke(1.dp, c.outline),
        )
        return
    }
    val scheme = MaterialTheme.colorScheme
    PillButton(text, onClick, modifier, enabled, icon, container = scheme.surfaceContainerHighest, content = scheme.onSurface)
}

/** An action that can't be undone (delete for good, erase): rose, and [text] says what it does in words. */
@Composable
fun DangerAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    if (emberUi()) {
        // Ember: a destructive action is danger-coloured words, never a loud pill.
        val c = Ember.colors
        PillButton(text, onClick, modifier, enabled, icon, container = Color.Transparent, content = c.danger, border = BorderStroke(1.dp, c.outline))
        return
    }
    val scheme = MaterialTheme.colorScheme
    PillButton(text, onClick, modifier, enabled, icon, container = scheme.errorContainer, content = scheme.onErrorContainer)
}

/** A quiet text action under the primary one: muted, unless a [color] says otherwise. */
@Composable
fun QuietAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Color.Unspecified) {
    VaultTextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Text(text, color = color, textAlign = TextAlign.Center)
    }
}

/* ---- Tones and tiles ---- */

/**
 * What a piece is about. It picks the tint of an icon tile, a notice card or a
 * row's value: [INFO] Ember, [WARN] amber (it can wait), [ERROR] rose, [OK]
 * green (only after something really succeeded), [NEUTRAL] none.
 */
enum class Tone { INFO, WARN, ERROR, OK, NEUTRAL }

/** A tone's tile: its background, and the colour of the icon on it. */
@Composable
internal fun toneTile(tone: Tone): Pair<Color, Color> {
    if (emberUi()) {
        // Ember's content tints: coral for info, amber, a danger wash, green; neutral is a plain surface.
        val c = Ember.colors
        return when (tone) {
            Tone.INFO -> c.tints.coral.container to c.tints.coral.content
            Tone.WARN -> c.tints.amber.container to c.tints.amber.content
            Tone.ERROR -> c.danger.copy(alpha = 0.16f) to c.danger
            Tone.OK -> c.tints.green.container to c.tints.green.content
            Tone.NEUTRAL -> c.surface3 to c.textSecondary
        }
    }
    val scheme = MaterialTheme.colorScheme
    val accent = when (tone) {
        Tone.INFO -> scheme.primary
        Tone.WARN -> scheme.tertiary
        Tone.ERROR -> scheme.error
        Tone.OK -> LocalVaultAccents.current.ok
        Tone.NEUTRAL -> return scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    return accent.copy(alpha = 0.14f) to accent
}

/** An icon in its tinted rounded square, for rows, notice cards and dialogs. Decorative. */
@Composable
internal fun IconTile(icon: ImageVector, tone: Tone, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val (container, content) = toneTile(tone)
    Box(modifier.size(size).background(container, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(size / 2 + 1.dp))
    }
}

/** A large icon in a soft tonal circle, at the top of a one-step screen. */
@Composable
fun HeroIcon(icon: ImageVector, modifier: Modifier = Modifier, tone: Tone = Tone.INFO) {
    val (container, content) = toneTile(tone)
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.extraLarge, modifier = modifier.size(80.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(36.dp)) }
    }
}

/* ---- Rows, switches and chips ---- */

/** A card that holds [ListRow]s, with a hairline between them. */
@Composable
fun ListGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (emberUi()) {
        // Ember's settings card: surface1 rows with 16 dp corners, split by 1 dp lines of the canvas colour.
        Surface(color = Ember.colors.bg, shape = RoundedCornerShape(18.dp), modifier = modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        // The 1 dp gap between rows shows this colour: the hairline, with none above the first or below the last.
        color = scheme.outlineVariant,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
    }
}

/** What ends a [ListRow]. */
sealed interface RowEnd {
    data object None : RowEnd

    /** The row opens a page or a sheet. */
    data object Chevron : RowEnd

    /** The row is a switch: a tap anywhere on it turns it. */
    class Toggle(val checked: Boolean, val onChange: (Boolean) -> Unit) : RowEnd

    /** A text button of its own at the end ("Empty", "Remove"), apart from a tap on the rest of the row. */
    class Action(val label: String, val onClick: () -> Unit, val enabled: Boolean = true) : RowEnd
}

/**
 * A row at least 64 dp tall: an icon tile, a [title] with an optional
 * [detail] under it in its [detailTone], an optional [value] in its [valueTone], then [end].
 * [onClick] is for rows that are not switches. The tile is neutral (P32.17): a row names a [tone] only where the
 * colour means something (amber, green, rose, a folder's own colour, the Pro star).
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: Tone = Tone.NEUTRAL,
    detail: String? = null,
    value: String? = null,
    valueTone: Tone = Tone.NEUTRAL,
    end: RowEnd = RowEnd.None,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    /** A [detail] that is a state, not a help line, takes its tone (P32.16: "Recovery words not saved" in amber). */
    detailTone: Tone = Tone.NEUTRAL,
    /** A small label after the title ([proTag]). */
    tag: String? = null,
    /** P36.13 (Ember): the page this row opens is open beside the list. */
    open: Boolean = false,
    /** On the page's own ground, not in a card (Ember: the left menu's rows). */
    plain: Boolean = false,
    /** Ember: the yellow dot of the settings button at the row's end; a screen reader says "needs you" after the title. */
    needsYou: Boolean = false,
    /** A second line under [detail], in amber: it waits for the owner. */
    waits: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val act = when {
        // P22.6: the row toggles itself, so its tick is here, once per toggle (the switch inside only shows the state).
        end is RowEnd.Toggle -> Modifier.toggleable(end.checked, enabled = enabled, role = Role.Switch, onValueChange = { on ->
            haptic.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            end.onChange(on)
        })
        onClick != null -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        else -> Modifier
    }
    Row(
        modifier
            .fillMaxWidth()
            .then(if (plain) Modifier.clip(MaterialTheme.shapes.large) else Modifier)
            .background(if (emberUi()) (if (open) Ember.colors.surface3 else if (plain) Color.Transparent else Ember.colors.surface1) else scheme.surfaceContainer)
            .then(act)
            .heightIn(min = if (emberUi()) 56.dp else 64.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(start = 14.dp, top = 10.dp, end = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) IconTile(icon, tone)
        // With large text the value goes under the words: beside them it squeezed the title into a narrow column.
        // P36.13: so did a list beside its page.
        val under = largeText() || com.cairnlabs.core.ui.ember.LocalNarrowList.current || valueUnderTitle(tag, value)
        val valueColor = if (valueTone == Tone.NEUTRAL) scheme.onSurfaceVariant else toneTile(valueTone).second
        val valueStyle = MaterialTheme.typography.bodySmall.tabular()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (needsYou) Box(Modifier.clearAndSetSemantics { text = AnnotatedString(needsYouLabel(title)) }) { TaggedTitle(title, tag) } else TaggedTitle(title, tag)
            if (detail != null) {
                val detailColor = if (detailTone == Tone.NEUTRAL) scheme.onSurfaceVariant else toneTile(detailTone).second
                Text(detail, style = MaterialTheme.typography.bodySmall, color = detailColor)
            }
            if (waits != null) Text(waits, style = MaterialTheme.typography.bodySmall, color = toneTile(Tone.WARN).second)
            if (value != null && under) Text(value, style = valueStyle, color = valueColor)
        }
        if (value != null && !under) {
            Text(value, style = valueStyle, color = valueColor, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = if (emberUi()) 156.dp else 140.dp))
        }
        if (needsYou) EmberDot()
        when (end) {
            RowEnd.None -> Unit
            RowEnd.Chevron ->
                Icon(VaultIcons.ChevronRight, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            // The row is the control, so the switch only shows its state.
            is RowEnd.Toggle -> VaultSwitch(end.checked, onCheckedChange = null, enabled = enabled)
            is RowEnd.Action -> VaultTextButton(onClick = end.onClick, enabled = enabled && end.enabled) { Text(end.label) }
        }
    }
}

/** A long value beside a title that also has a label leaves the title a letter or two a line, so it goes under it. */
internal fun valueUnderTitle(tag: String?, value: String?): Boolean = tag != null && value != null && value.length > LONG_VALUE

private const val LONG_VALUE = 10

/** A row's title, with its small label after it when it has one. */
@Composable
private fun TaggedTitle(title: String, tag: String?) {
    val scheme = MaterialTheme.colorScheme
    val style = if (emberUi()) Ember.type.rowTitle else MaterialTheme.typography.titleSmall
    if (tag == null) {
        Text(title, style = style, color = scheme.onSurface)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = style, color = scheme.onSurface, modifier = Modifier.weight(1f, fill = false))
        TitleTag(tag)
    }
}

/** The small "Pro" or "Trial" label after a title ([proTag]). Neutral (P32.18): it says something, it is not a button. */
@Composable
internal fun TitleTag(text: String) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainerHighest, contentColor = scheme.onSurface, shape = CircleShape) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

/** The switch: solid Ember when on (the gradient is kept for a screen's one main action). */
@Composable
fun VaultSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    if (emberUi()) {
        // Ember's 52 x 32 toggle; its own tick when it is the control, none when a row toggles itself.
        EmberSwitch(checked, modifier, enabled, onCheckedChange)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    Switch(
        checked = checked,
        // P22.6: a tick as it toggles; a row that toggles itself passes null and gives its own (ListRow).
        onCheckedChange = onCheckedChange?.let { change ->
            { on: Boolean ->
                haptic.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                change(on)
            }
        },
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            uncheckedThumbColor = scheme.onSurfaceVariant,
            uncheckedTrackColor = scheme.surfaceContainerHighest,
            uncheckedBorderColor = scheme.outline,
        ),
    )
}

/**
 * A pill at least 36 dp tall that filters or picks: solid Ember when [selected]. [count] is shown after the label,
 * [trailing] after that (the arrow of a chip that opens a menu).
 */
@Composable
fun VaultChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    count: String? = null,
    enabled: Boolean = true,
    trailing: ImageVector? = null,
) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(if (count == null) label else "$label  $count", style = MaterialTheme.typography.labelLarge) },
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp)) } },
        trailingIcon = trailing?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp)) } },
        shape = CircleShape,
        colors = if (emberUi()) emberChipColors() else FilterChipDefaults.filterChipColors(
            containerColor = scheme.surfaceContainer,
            labelColor = scheme.onSurface,
            iconColor = scheme.onSurfaceVariant,
            selectedContainerColor = scheme.primary,
            selectedLabelColor = scheme.onPrimary,
            selectedLeadingIconColor = scheme.onPrimary,
            selectedTrailingIconColor = scheme.onPrimary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = if (emberUi()) Ember.colors.outline else scheme.outlineVariant,
            selectedBorderColor = if (emberUi()) Ember.colors.indicatorEdge else Color.Transparent,
        ),
        modifier = modifier.pressScale(enabled).heightIn(min = 36.dp),
    )
}

/* ---- Bar actions and sheet rows ---- */

/**
 * An icon over a short word, in a bar of a few of them (the grid's selection bar,
 * the viewer's bottom bar). [description] is read instead of [label] when the word
 * alone doesn't say what a tap will do. [iconModifier] moves the icon alone.
 */
@Composable
internal fun BarAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    description: String? = null,
    iconModifier: Modifier = Modifier,
) {
    val color = if (tint == Color.Unspecified) LocalContentColor.current else tint
    Column(
        modifier
            .pressScale(enabled)
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = 2.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = iconModifier.size(22.dp))
        CappedText(BAR_FONT_SCALE) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* ---- Floating buttons and the switch with halves (P21.7) ---- */

/**
 * A tab's or an editor's one thing to do next, as wide as its words: the Ember gradient with dark text
 * (principle 2, so **at most one on a screen**, and never beside a [PrimaryAction]).
 */
@Composable
internal fun GradientPill(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier
            .pressScale(enabled)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .shadow(if (enabled) 8.dp else 0.dp, CircleShape)
            .clip(CircleShape)
            .background(Brand.Gradient)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = BUTTON_HEIGHT)
            .padding(start = 20.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // The create pill: the brand gradient with dark text, in both looks and both themes (P36.3).
        Icon(icon, contentDescription = null, tint = Brand.OnEmber)
        // Ember: the same words as the Camera button on Photos (P36.7).
        val words = if (emberUi()) Ember.type.label.copy(fontSize = Ember.type.body.fontSize, fontWeight = FontWeight.Bold) else MaterialTheme.typography.titleSmall
        Text(label, style = words, color = Brand.OnEmber)
    }
}

/** The square button beside a floating [GradientPill], on the raised colour: a second way to add. */
@Composable
internal fun SquareButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        modifier = modifier.size(BUTTON_HEIGHT).pressScale(),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = description) }
    }
}

/** A pill cut into [options], the picked one solid Ember (never the gradient): Notes | Journal, Note | Checklist. */
@Composable
internal fun PillSwitch(
    options: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Halves that cannot be picked now (P34.5: an ID card sheet has no Edges), dimmed. */
    disabledOptions: Set<Int> = emptySet(),
) {
    val scheme = MaterialTheme.colorScheme
    // One Ember fill that slides to the picked half (P22 B11, `move`); read in the draw phase.
    val place by animateFloatAsState(selected.toFloat(), VaultMotion.move<Float>().orAtOnce(), label = "pill fill")
    // Ember: the picked half is the indicator pill with plain text, like the nav (no coral fill).
    val ember = emberUi()
    val fillColor = if (ember) Ember.colors.indicator else scheme.primary
    val onInk = if (ember) Ember.colors.textPrimary else scheme.onPrimary
    Row(
        modifier
            .heightIn(min = BUTTON_HEIGHT)
            .height(IntrinsicSize.Min)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clip(CircleShape)
            .background(scheme.surfaceContainer)
            .border(1.dp, scheme.outlineVariant, CircleShape)
            .padding(4.dp)
            .drawBehind {
                if (options.isEmpty()) return@drawBehind
                val w = size.width / options.size
                drawRoundRect(
                    fillColor,
                    topLeft = androidx.compose.ui.geometry.Offset(place * w, 0f),
                    size = androidx.compose.ui.geometry.Size(w, size.height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f),
                )
            },
    ) {
        options.forEachIndexed { index, label ->
            val on = index == selected
            val ink by animateColorAsState(if (on) onInk else scheme.onSurfaceVariant, VaultMotion.fadeIn(), label = "half ink")
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .alpha(if (index in disabledOptions) DISABLED_ALPHA else 1f)
                    .selectable(selected = on, enabled = enabled && index !in disabledOptions, role = Role.Tab) { onPick(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = ink,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A row of a sheet that offers more than yes or no: an icon and what it does. Not [enabled]: it is grey, and a screen reader says so. */
@Composable
internal fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (enabled) Modifier else Modifier.alpha(DISABLED_ROW))
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

private const val DISABLED_ROW = 0.38f

/* ---- Sheets and dialogs (DESIGN.md "Questions, sheets and bars") ---- */

/**
 * A bottom sheet, for anything that explains: what a thing does, what it costs,
 * a choice with more than yes or no. It opens fully, scrolls if it must, and
 * keeps the window's secure flag (no policy is passed).
 */
@Composable
fun VaultSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    /** The space under the last piece; less only where a sheet would not fit the shortest phone. */
    bottom: Dp = 24.dp,
    /** Under the rest, and there while the rest scrolls. */
    foot: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Ember (Android): on Medium and wider windows the sheet floats, 560 dp at most, its four corners rounded, 16 dp
    // above the navigation bar (components.md "Every bottom sheet"). Phones keep the full-width sheet.
    val floating = emberUi() && com.cairnlabs.core.ui.ember.emberWidthClass().wide
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = if (floating) modifier.padding(bottom = 16.dp) else modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = if (floating) com.cairnlabs.core.ui.ember.EmberAdaptive.SheetMax else BottomSheetDefaults.SheetMaxWidth,
        shape = if (floating) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (emberUi()) Ember.colors.bgSheet else MaterialTheme.colorScheme.surfaceContainerLow,
        scrimColor = if (emberUi()) Ember.colors.scrimSheet else BottomSheetDefaults.ScrimColor,
        dragHandle = { if (emberUi()) EmberSheetHandle() else BottomSheetDefaults.DragHandle() },
    ) {
        WindowCountsAsUse()
        val room = if (foot == null) Modifier else Modifier.weight(1f, fill = false)
        Column(room.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = bottom)) {
            if (title != null) {
                // Its own colour: a sheet drawn over all pages has none to go by.
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 10.dp).semantics { heading() },
                )
            }
            content()
        }
        foot?.invoke()
    }
}

/** How a dialog's button looks. */
enum class DialogStyle {
    /** A text button. */
    PLAIN,

    /** Filled Ember: the answer the dialog is there to get. */
    FILLED,

    /** Rose: deletes, moves away or erases. */
    DANGER,
}

/** One of a [VaultDialog]'s buttons. */
class DialogAction(val label: String, val onClick: () -> Unit, val style: DialogStyle = DialogStyle.PLAIN, val enabled: Boolean = true)

/**
 * A centred dialog, for a short yes or no question. [text] says what happens,
 * and says so in words if it can't be undone. [dismiss] is the quiet way out;
 * a tap outside and Back call [onDismiss], unless [dismissable] is false (work
 * under way, which only a button stops). It keeps the window's secure flag
 * (no policy is passed).
 */
@Composable
fun VaultDialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: DialogAction?,
    dismiss: DialogAction?,
    modifier: Modifier = Modifier,
    text: String? = null,
    icon: ImageVector? = null,
    tone: Tone = Tone.INFO,
    dismissable: Boolean = true,
    /** P26.10 (B4): a third, quiet button beside [dismiss] (e.g. "Remove from album"); wraps below when it does not fit. */
    extra: DialogAction? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val body: (@Composable () -> Unit)? = if (text == null && content == null) {
        null
    } else {
        {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium)
                content?.invoke(this)
            }
        }
    }
    val tile: (@Composable () -> Unit)? = icon?.let { { IconTile(it, tone, size = 44.dp) } }
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val quiet: (@Composable () -> Unit)? = dismiss?.let {
        if (extra == null) {
            { DialogButton(it, quiet = true) }
        } else {
            {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.End) {
                    DialogButton(extra, quiet = true)
                    DialogButton(it, quiet = true)
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        // It pops in. Leaving is never animated.
        modifier = modifier.arriveZoom(),
        // The secure policy stays at its default (inherit), whatever [dismissable] says.
        properties = DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable),
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = if (emberUi()) emberDialogColor() else MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = tile,
        // P26.7 (L14): the title starts where the body does (Material centres it under an icon).
        title = {
            WindowCountsAsUse()
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Start, modifier = Modifier.fillMaxWidth())
        },
        text = body,
        confirmButton = { if (confirm != null) DialogButton(confirm, quiet = false) },
        dismissButton = quiet,
    )
}

@Composable
private fun DialogButton(action: DialogAction, quiet: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val ember = emberUi()
    val colors = if (ember) emberDialogButtonColors(action.style, quiet) else when (action.style) {
        DialogStyle.PLAIN -> ButtonDefaults.textButtonColors(contentColor = if (quiet) scheme.onSurfaceVariant else scheme.primary)
        DialogStyle.FILLED -> ButtonDefaults.buttonColors(containerColor = scheme.primary, contentColor = scheme.onPrimary)
        DialogStyle.DANGER -> ButtonDefaults.buttonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
    }
    Button(
        onClick = action.onClick,
        enabled = action.enabled,
        shape = CircleShape,
        colors = colors,
        // Ember: the quiet answer is an outlined pill beside the main one.
        border = if (ember && quiet && action.style == DialogStyle.PLAIN) BorderStroke(1.dp, Ember.colors.outline) else null,
        modifier = Modifier.heightIn(min = 44.dp).pressScale(action.enabled),
    ) { Text(action.label) }
}

/**
 * The one menu of the app: every other file uses this, never Material's own, so a touch in it restarts the idle lock
 * (`OwnerUse.kt`; `OwnerUseSourceTest` checks it). It keeps the window's secure flag (no policy is passed).
 */
@Composable
internal fun VaultMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.material3.MenuDefaults.shape,
    containerColor: Color = androidx.compose.material3.MenuDefaults.containerColor,
    content: @Composable ColumnScope.() -> Unit,
) {
    val used = LocalOwnerUse.current
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        // Only a tap outside or Back calls this. The menu's own window hears that tap, its content does not.
        onDismissRequest = {
            used(com.cairnlabs.core.session.OwnerUse.ACTIVE)
            onDismiss()
        },
        modifier = Modifier.countsAsUse(used),
        shape = shape,
        containerColor = containerColor,
        content = content,
    )
}

/* ---- Toast and Undo bar ---- */

/** How long a [Toast] stays. */
internal const val TOAST_MS = 2_400L

/**
 * A short word near the bottom of the screen that something happened, gone
 * after [TOAST_MS]. Drawn in the app's own window, so the secure flag covers it
 * (a phone toast is another window). A null [message] draws nothing.
 */
@Composable
fun Toast(message: String?, onGone: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    if (message == null) return
    val gone by rememberUpdatedState(onGone)
    val scheme = MaterialTheme.colorScheme
    key(message) {
        val ember = emberUi()
        // P32.14: when its time is up it fades out quickly, then goes. Anything else that takes it away (a lock, a new
        // screen) takes it in the same frame, with its parent (DESIGN principle 3).
        val leaving = rememberTimedLeave(TOAST_MS) { gone() }
        Surface(
            // Ember: a snackbar is an inverse pill.
            color = if (ember) Ember.colors.inverse else scheme.surfaceContainerLowest,
            contentColor = if (ember) Ember.colors.onInverse else scheme.onSurface,
            shape = CircleShape,
            border = if (ember) null else BorderStroke(1.dp, scheme.outlineVariant),
            shadowElevation = 6.dp,
            modifier = modifier.padding(horizontal = 16.dp).arriveZoom().graphicsLayer { alpha = leaving.value }
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                Modifier.heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(message, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * P32.14: the opacity of something that goes on its own after [afterMs]: 1, then a quick fade (`fadeOut`) when the
 * time is up, then [onGone]. With "Remove animations" on it goes at once. Only the time running out fades it; whatever
 * else removes it does so in the same frame.
 */
@Composable
internal fun rememberTimedLeave(afterMs: Long, key: Any? = Unit, onGone: () -> Unit): androidx.compose.runtime.State<Float> {
    val gone by rememberUpdatedState(onGone)
    val moving = animationsOn()
    val alpha = remember(key) { Animatable(1f) }
    val spec = VaultMotion.fadeOut<Float>()
    LaunchedEffect(key) {
        delay(afterMs)
        if (moving) alpha.animateTo(0f, spec)
        gone()
    }
    return alpha.asState()
}

/** How long the Undo bar stays after a delete (P16.2). */
internal const val UNDO_MS = 5_000L

/**
 * The Undo bar's time: open for [durationMs] from when it was shown, and for
 * one Undo. [elapsedMs] says how long ago that was, from a clock that only goes
 * forwards.
 */
class UndoCountdown(private val durationMs: Long = UNDO_MS, private val elapsedMs: () -> Long) {
    private var used = false

    val open: Boolean get() = !used && elapsedMs() < durationMs

    val remainingMs: Long get() = (durationMs - elapsedMs()).coerceIn(0L, durationMs)

    /** How much of the countdown line is left, from 1 down to 0. */
    val fraction: Float get() = remainingMs.toFloat() / durationMs

    /** Runs [action] and returns true, if the bar is still open. */
    fun undo(action: () -> Unit): Boolean {
        if (!open) return false
        used = true
        action()
        return true
    }
}

/** "Undo" and its countdown line on Ember's inverse bar: a deep orange on cream (dark), a pale one on near-black (light). */
internal fun emberUndoInk(c: com.cairnlabs.core.ui.ember.EmberColors): Color = if (c.isDark) Color(0xFFB8420C) else c.coralChip

/** The Undo bar's words for what the last delete moved (P36.7): how many, when it is more than one. */
internal fun movedToDeletedText(count: Int): String =
    if (count > 1) "$count moved to Recently deleted" else "Moved to Recently deleted"

/** What a delete did not move (P36.7); the rest is in the Undo bar's count. */
internal fun deleteFailedText(count: Int): String = "$count could not be deleted. Try again."

/** As [deleteFailedText], for the Audio tab. */
internal fun recordingsNotDeletedText(count: Int): String =
    if (count == 1) "The recording could not be deleted. Try again." else deleteFailedText(count)

/**
 * "Moved to Recently deleted · Undo", for [UNDO_MS] after a delete (P16.2), with
 * a line that runs down. [shown] is what the last delete moved; empty hides it.
 * [onTimeout] runs when the time is up. The time is kept by a clock, not by an
 * animation, so "Remove animations" changes nothing about it.
 */
@Composable
internal fun UndoBar(
    shown: List<com.cairnlabs.core.format.ObjectId>,
    onUndo: () -> Unit,
    onTimeout: () -> Unit,
    modifier: Modifier = Modifier,
    text: String = "Moved to Recently deleted",
) {
    if (shown.isEmpty()) return
    UndoPill(shown, text, detail = null, onUndo = onUndo, onTimeout = onTimeout, modifier = modifier)
}

/** [UndoBar]'s pill for any change: [change] is new for each one and starts the time again; [detail] is a second line. */
@Composable
internal fun UndoPill(
    change: Any,
    text: String,
    detail: String?,
    /** Null: a message with nothing to take back. */
    onUndo: (() -> Unit)?,
    onTimeout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val countdown = remember(change) {
        val start = TimeSource.Monotonic.markNow()
        UndoCountdown { start.elapsedNow().inWholeMilliseconds }
    }
    var left by remember(countdown) { mutableFloatStateOf(1f) }
    val timeout by rememberUpdatedState(onTimeout)
    // P32.14: at the end of its time it fades out quickly, then goes; an Undo or a lock takes it at once.
    val leaving = rememberTimedLeave(countdown.remainingMs, key = countdown) { timeout() }
    LaunchedEffect(countdown) {
        while (countdown.remainingMs > 0) withFrameNanos { left = countdown.fraction }
    }
    // Ember: orange words that read on the inverse pill (cream in dark, near-black in light).
    val accent = if (emberUi()) emberUndoInk(Ember.colors) else MaterialTheme.colorScheme.inversePrimary
    // Keyed by the delete, so a second one comes up again. It leaves at once.
    key(countdown) {
        Surface(
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = RoundedCornerShape(if (emberUi()) 18.dp else 16.dp),
            shadowElevation = 6.dp,
            modifier = modifier.emberReadable(com.cairnlabs.core.ui.ember.EmberAdaptive.SheetMax).padding(horizontal = 16.dp).fillMaxWidth().barIn().graphicsLayer { alpha = leaving.value }
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Box {
                Row(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = if (detail == null) 14.dp else 8.dp)) {
                        Text(text, style = MaterialTheme.typography.labelLarge)
                        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall)
                    }
                    if (onUndo != null) {
                        VaultTextButton(
                            onClick = { countdown.undo(onUndo) },
                            colors = ButtonDefaults.textButtonColors(contentColor = accent),
                        ) { Text("Undo") }
                    }
                }
                // The line is read while drawing, so each frame redraws it without recomposing the bar.
                Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 4.dp).height(3.dp)) {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(accent.copy(alpha = 0.25f), cornerRadius = radius)
                    drawRoundRect(accent, size = Size(size.width * left, size.height), cornerRadius = radius)
                }
            }
        }
    }
}

/* ---- Notice cards ---- */

/**
 * A card with a tinted icon, for notices, warnings and results. [tone] picks
 * the kind: info, warning, error, ok or neutral. [onDismiss] adds a close
 * button: the card folds away, then calls it.
 */
@Composable
fun NoticeCard(
    text: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.INFO,
    icon: ImageVector = noticeIcon(tone),
    detail: String? = null,
    onDismiss: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
    /** [action] at the end of the line rather than under the text: the card is then one row high (F25). */
    actionBeside: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    var closing by remember(text, detail) { mutableStateOf(false) }
    // The caller's modifier goes on the outside, where a lazy list looks for its item's animation.
    FoldAway(folded = closing, onFolded = { onDismiss?.invoke() }, modifier = modifier) {
        val ember = emberUi()
        Surface(
            // Ember: a banner on surface3; only an error keeps an edge.
            color = if (ember) Ember.colors.surface3 else scheme.surfaceContainer,
            contentColor = scheme.onSurface,
            shape = MaterialTheme.shapes.medium,
            border = if (ember && tone != Tone.ERROR) null else BorderStroke(1.dp, if (tone == Tone.ERROR) scheme.error.copy(alpha = 0.3f) else scheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            val edge = if (actionBeside) 8.dp else 14.dp
            val dismiss: (@Composable () -> Unit)? = onDismiss?.let {
                {
                    VaultIconButton(onClick = { closing = true }, modifier = Modifier.padding(start = 4.dp)) {
                        Icon(VaultIcons.Close, contentDescription = "Dismiss", tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
            val words: @Composable () -> Unit = {
                // With a detail under it the line is a title; alone it is a sentence.
                Text(text, style = if (detail != null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            // P36.7 (Ember, large text): between the icon and the X the words get one narrow column, so they take the
            // card's whole width under those two, and the buttons come under the words.
            if (ember && largeText()) {
                Column(Modifier.padding(start = 14.dp, top = edge, bottom = 12.dp, end = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(icon, tone, size = 38.dp)
                        Spacer(Modifier.weight(1f))
                        dismiss?.invoke()
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp, end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        words()
                        action?.invoke()
                    }
                }
            } else Row(Modifier.padding(start = 14.dp, top = edge, bottom = if (actionBeside) edge else 12.dp, end = if (onDismiss != null) 4.dp else 14.dp)) {
                IconTile(icon, tone, size = 38.dp)
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f).align(Alignment.CenterVertically), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    words()
                    if (!actionBeside) action?.invoke()
                }
                if (actionBeside && action != null) Box(Modifier.align(Alignment.CenterVertically)) { action() }
                dismiss?.invoke()
            }
        }
    }
}

/** The icon a notice card of this tone has unless it is given another. */
internal fun noticeIcon(tone: Tone): ImageVector = when (tone) {
    Tone.WARN -> VaultIcons.Warning
    Tone.ERROR -> VaultIcons.Error
    Tone.OK -> VaultIcons.CheckCircle
    Tone.INFO, Tone.NEUTRAL -> VaultIcons.Info
}

/**
 * Slides [content] in from above if it [arrives], and folds it shut to the side
 * once [folded], then calls [onFolded]. This is only for a card dismissed while
 * its screen stays: a screen that closes or locks takes its cards with it in
 * the same frame (principle 3).
 */
@Composable
private fun FoldAway(
    folded: Boolean,
    onFolded: () -> Unit,
    modifier: Modifier = Modifier,
    arrives: Boolean = false,
    onArrived: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val state = remember { MutableTransitionState(!arrives) }
    state.targetState = !folded
    val done by rememberUpdatedState(onFolded)
    val arrived by rememberUpdatedState(onArrived)
    LaunchedEffect(state.isIdle, state.currentState, folded) {
        if (!state.isIdle) return@LaunchedEffect
        if (folded && !state.currentState) done()
        if (!folded && state.currentState) arrived()
    }
    val size = VaultMotion.move<IntSize>()
    val slide = VaultMotion.move<IntOffset>()
    val fade = VaultMotion.fadeIn<Float>()
    AnimatedVisibility(
        visibleState = state,
        modifier = modifier,
        enter = expandVertically(size) + slideInVertically(slide) { -it / 4 } + fadeIn(fade),
        exit = shrinkVertically(size) + slideOutHorizontally(slide) { it / 8 } + fadeOut(fade),
    ) { content() }
}

/** Where a card in a [NoticeStack] is: sliding in, staying, or folding away. */
enum class NoticePhase { ARRIVING, SHOWN, LEAVING }

/** A card in a [NoticeStack]: [key] says which notice it is, [content] what it says now. */
data class NoticeEntry<T>(val key: String, val content: T, val phase: NoticePhase)

/**
 * The notice cards of one screen, in the order they came. A card slides in
 * once, changes where it is (an import's progress turning into "42 added" is
 * the same card), and folds away before it leaves the list. [NoticeColumn]
 * draws it.
 */
@Stable
class NoticeStack<T> {
    var entries: List<NoticeEntry<T>> by mutableStateOf(emptyList())
        private set

    /** Shows [content] under [key]: a new card at the end, or the card with that key changed where it is. */
    fun add(key: String, content: T) {
        val at = entries.indexOfFirst { it.key == key }
        entries = if (at < 0) {
            entries + NoticeEntry(key, content, NoticePhase.ARRIVING)
        } else {
            val old = entries[at]
            // One on its way out comes back; any other keeps its phase.
            val phase = if (old.phase == NoticePhase.LEAVING) NoticePhase.ARRIVING else old.phase
            entries.toMutableList().also { it[at] = NoticeEntry(key, content, phase) }
        }
    }

    /** Starts folding the card away. It stays in [entries] until [folded]. */
    fun dismiss(key: String) = move(key, NoticePhase.LEAVING)

    /** The card has slid in. */
    fun arrived(key: String) {
        if (entries.any { it.key == key && it.phase == NoticePhase.ARRIVING }) move(key, NoticePhase.SHOWN)
    }

    /** The card has folded away: it goes, unless it came back meanwhile. */
    fun folded(key: String) {
        entries = entries.filterNot { it.key == key && it.phase == NoticePhase.LEAVING }
    }

    private fun move(key: String, phase: NoticePhase) {
        entries = entries.map { if (it.key == key) it.copy(phase = phase) else it }
    }
}

/** Draws a [NoticeStack], 10 dp under each card. [card] draws one, usually as a [NoticeCard]. */
@Composable
fun <T> NoticeColumn(stack: NoticeStack<T>, modifier: Modifier = Modifier, card: @Composable (NoticeEntry<T>) -> Unit) {
    Column(modifier) {
        for (entry in stack.entries) {
            key(entry.key) {
                FoldAway(
                    folded = entry.phase == NoticePhase.LEAVING,
                    onFolded = { stack.folded(entry.key) },
                    arrives = entry.phase == NoticePhase.ARRIVING,
                    onArrived = { stack.arrived(entry.key) },
                ) {
                    Box(Modifier.padding(bottom = 10.dp)) { card(entry) }
                }
            }
        }
    }
}

/* ---- Progress ring ---- */

/**
 * A 96 dp ring filled to [progress] (0 to 1), with [label] in the middle (a
 * percentage, or the seconds left of a wait). [progress] is read while drawing.
 */
@Composable
fun ProgressRing(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    label: String? = null,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    Box(
        modifier.size(96.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f) },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val width = 7.dp.toPx()
            val corner = Offset(width / 2, width / 2)
            val area = Size(size.width - width, size.height - width)
            drawArc(track, 0f, 360f, useCenter = false, topLeft = corner, size = area, style = Stroke(width))
            val sweep = 360f * progress().coerceIn(0f, 1f)
            if (sweep > 0f) {
                drawArc(color, -90f, sweep, useCenter = false, topLeft = corner, size = area, style = Stroke(width, cap = StrokeCap.Round))
            }
        }
        if (label != null) Text(label, style = MaterialTheme.typography.titleLarge.tabular())
    }
}

/* ---- Ember colours for the parts above (Android only; docs/android-ember-plan.md) ---- */

@Composable
private fun emberChipColors(): androidx.compose.material3.SelectableChipColors {
    val c = Ember.colors
    return FilterChipDefaults.filterChipColors(
        containerColor = Color.Transparent,
        labelColor = c.textSecondary,
        iconColor = c.textSecondary,
        selectedContainerColor = c.indicator,
        selectedLabelColor = c.textPrimary,
        selectedLeadingIconColor = c.textPrimary,
        selectedTrailingIconColor = c.textPrimary,
    )
}

/** Ember's dialog card: surface2 on dark, white on light. */
@Composable
private fun emberDialogColor(): Color = Ember.colors.let { c -> if (c.isDark) c.surface2 else c.surface1 }

@Composable
private fun emberDialogButtonColors(style: DialogStyle, quiet: Boolean): androidx.compose.material3.ButtonColors {
    val c = Ember.colors
    return when (style) {
        DialogStyle.PLAIN -> ButtonDefaults.textButtonColors(contentColor = if (quiet) c.textPrimary else c.textPrimary)
        DialogStyle.FILLED -> ButtonDefaults.buttonColors(containerColor = c.inverse, contentColor = c.onInverse)
        DialogStyle.DANGER -> ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = c.onInverse)
    }
}
