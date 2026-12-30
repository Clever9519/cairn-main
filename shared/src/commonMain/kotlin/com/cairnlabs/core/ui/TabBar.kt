package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale
import kotlinx.coroutines.launch

/*
 * The tab bar of the Main board (P21.35): a floating frosted pill with a marker that slides to the picked tab. It and
 * the floating buttons stay while the content scrolls under them; the bar goes only while selecting.
 */

private val BAR_HEIGHT = 64.dp
private val BAR_MARGIN = 16.dp
private val BAR_CORNER = 22.dp

/** The height [VaultTabs] takes above the navigation bar inset: the pill and the gap under it. */
internal val TABS_HEIGHT = BAR_HEIGHT + BAR_MARGIN

/** [TABS_HEIGHT], or nothing where the tabs are in the rail at the side (P36.13). */
@Composable
internal fun tabsHeight(): Dp = if (com.cairnlabs.core.ui.ember.emberPanes().rail) 0.dp else TABS_HEIGHT

/** Where a picked tab's icon pops from (P21.3), as a share of its size. */
internal const val TAB_POP_FROM = 0.72f

/** How solid the bar is over the blurred content (the board's value; its words stay readable over a white photo). */
internal const val GLASS_TINT = 0.86f

/** How solid it is where nothing can be blurred (before Android 12): sharp content must not show behind the words. */
internal const val NO_BLUR_TINT = 0.97f

private val GLASS_BLUR = 18.dp

/**
 * What is drawn behind the bar, so the bar can draw it again blurred. Pictures live only in the recorded drawing,
 * never copied out to a bitmap, and it goes with the unlocked screen. [content] is null where blur is not supported.
 */
@Stable
internal class BarGlass(val content: GraphicsLayer?) {
    var origin by mutableStateOf(Offset.Zero)
}

internal val LocalGlass = staticCompositionLocalOf<BarGlass?> { null }

@Composable
internal fun rememberGlass(): BarGlass {
    val layer = rememberGraphicsLayer()
    return remember(layer) { BarGlass(layer.takeIf { BlurEffect(1f, 1f).isSupported() }) }
}

/** Lets the tabs inside share one [BarGlass] with their bar. Inside the unlocked screen only, so a lock drops it. */
@Composable
internal fun GlassScope(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlass provides rememberGlass(), content = content)
}

/** On a tab's content, beside (never around) its tab bar: what the bar blurs. */
@Composable
internal fun Modifier.glassSource(): Modifier {
    // Ember's bar is solid and blurs nothing, so no drawing of the tab is kept for it.
    if (com.cairnlabs.core.ui.ember.emberUi()) return this
    val glass = LocalGlass.current ?: return this
    val layer = glass.content ?: return this
    return onGloballyPositioned { glass.origin = it.positionInRoot() }.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

/**
 * The bar's marker and icon pop. Every tab draws its own bar, so this is kept above them all and the marker
 * slides from where the last tab left it.
 */
@Stable
class TabsState(start: VaultTab) {
    internal val place = Animatable(start.ordinal.toFloat())
    internal val pop = Animatable(1f)
    internal var last = start
}

/** The floating bar for [VaultTab]. It keeps clear of the navigation bar's inset itself. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VaultTabs(
    selected: VaultTab,
    onSelect: (VaultTab) -> Unit,
    state: TabsState,
    modifier: Modifier = Modifier,
    /** The new look's Search button, where the old one has the Vault tab. */
    onSearch: () -> Unit = {},
) {
    if (com.cairnlabs.core.ui.ember.emberUi()) {
        EmberTabs(selected, onSelect, onSearch, state, modifier)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val slide = VaultMotion.hero<Float>()
    val spring = VaultMotion.bounce<Float>()
    LaunchedEffect(selected) {
        val moved = state.last != selected
        state.last = selected
        launch { state.place.animateTo(selected.ordinal.toFloat(), slide) }
        if (moved) state.pop.snapTo(TAB_POP_FROM)
        state.pop.animateTo(1f, spring)
    }
    val shape = RoundedCornerShape(BAR_CORNER)
    val glass = LocalGlass.current
    val direction = LocalLayoutDirection.current
    val strip = rememberGraphicsLayer()
    var place by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(start = BAR_MARGIN, end = BAR_MARGIN, bottom = BAR_MARGIN)
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .height(BAR_HEIGHT)
            .shadow(10.dp, shape)
            .clip(shape)
            .onGloballyPositioned { place = it.positionInRoot() }
            .drawBehind {
                val behind = glass?.content
                // Solid first: without it the sharp content under the bar would show through the blur.
                drawRect(scheme.surface)
                if (behind != null && !behind.isReleased) {
                    val blur = GLASS_BLUR.toPx()
                    strip.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                    val by = glass.origin - place
                    strip.record { translate(by.x, by.y) { drawLayer(behind) } }
                    drawLayer(strip)
                }
                drawRect(scheme.surfaceContainer, alpha = if (behind != null) GLASS_TINT else NO_BLUR_TINT)
            }
            .border(BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)), shape),
    ) {
        Box(
            Modifier
                .fillMaxWidth(1f / VaultTab.entries.size)
                .fillMaxHeight()
                .graphicsLayer {
                    val way = if (direction == LayoutDirection.Rtl) -1f else 1f
                    translationX = way * state.place.value * size.width
                }
                .padding(horizontal = 4.dp, vertical = 6.dp)
                // Over the glass, so it stands out whatever picture is behind the bar.
                .background(scheme.onSurface.copy(alpha = 0.10f), RoundedCornerShape(16.dp)),
        )
        Row(Modifier.fillMaxSize().selectableGroup()) {
            for (tab in VaultTab.entries) {
                val on = tab == selected
                val color = if (on) scheme.onSurface else scheme.onSurfaceVariant
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressScale()
                        .selectable(on, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(tab) },
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        tabIcon(tab),
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.graphicsLayer {
                            val size = if (on) state.pop.value else 1f
                            scaleX = size
                            scaleY = size
                        },
                    )
                    CappedText(TAB_FONT_SCALE) {
                        Text(tab.label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * Ember's bottom navigation (components.md "Pill navigation"): Photos, Audio, Files and Notes in one floating
 * pill track with a sliding indicator on the indicator spring, and Search as a detached circle beside it: a button,
 * not a tab, and the search page grows out of it (Owner, 2026-12-27; the Vault tab is the left menu now). A soft marker sits behind the picked tab and
 * glides to the new one (Owner, 2026-12-23). Labels always show. The track is
 * 64 dp tall, so [TABS_HEIGHT] and every tab's bottom padding stay as they are.
 */
@Composable
private fun EmberTabs(selected: VaultTab, onSelect: (VaultTab) -> Unit, onSearch: () -> Unit, state: TabsState, modifier: Modifier) {
    val c = com.cairnlabs.core.ui.ember.Ember.colors
    val inTrack = VaultTab.entries.filter { it != VaultTab.VAULT }
    EmberGlide(selected, state)
    val direction = LocalLayoutDirection.current
    Box(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(start = BAR_MARGIN, end = BAR_MARGIN, bottom = BAR_MARGIN)
            // Ember: the nav stops growing at 520 dp on wide windows and stays centred (components.md 2).
            .widthIn(max = com.cairnlabs.core.ui.ember.EmberAdaptive.NavMax)
            .fillMaxWidth()
            .height(BAR_HEIGHT),
    ) {
        // Three layers, so the marker glides under the words: the chrome, the marker, the tabs.
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(EMBER_GAP)) {
            Box(Modifier.weight(1f).fillMaxHeight().emberChrome(androidx.compose.foundation.shape.CircleShape, c.chrome))
            Box(Modifier.fillMaxHeight().aspectRatio(1f).emberChrome(androidx.compose.foundation.shape.CircleShape, c.chrome))
        }
        Box(
            Modifier.fillMaxSize().drawBehind {
                if (selected == VaultTab.VAULT) return@drawBehind
                // Read here, so the glide only redraws.
                val (left, width) = tabMarker(state.place.value, size.width, size.height, EMBER_GAP.toPx(), EMBER_TRACK_PAD.toPx(), EMBER_MARK_INSET.toPx())
                val inset = EMBER_MARK_INSET.toPx()
                val height = size.height - 2 * inset
                drawRoundRect(
                    c.indicator,
                    topLeft = Offset(if (direction == LayoutDirection.Rtl) size.width - left - width else left, inset),
                    size = androidx.compose.ui.geometry.Size(width, height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(height / 2f),
                )
            },
        )
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(EMBER_GAP)) {
            Row(Modifier.weight(1f).fillMaxHeight().padding(horizontal = EMBER_TRACK_PAD).selectableGroup()) {
                for (tab in inTrack) EmberTabItem(tab, tab == selected, onSelect, Modifier.weight(1f).fillMaxHeight())
            }
            EmberSearchItem(onSearch, Modifier.fillMaxHeight().aspectRatio(1f))
        }
    }
}

/** The marker glides to the picked tab: the same in the bar and in the rail, which share [state]. A page of the left menu is no tab. */
@Composable
internal fun EmberGlide(selected: VaultTab, state: TabsState) {
    val glide = com.cairnlabs.core.ui.ember.EmberMotion.springIndicator<Float>()
    val calm = com.cairnlabs.core.ui.ember.emberReduced()
    LaunchedEffect(selected) {
        state.last = selected
        if (selected == VaultTab.VAULT) return@LaunchedEffect
        if (calm) state.place.snapTo(selected.ordinal.toFloat()) else state.place.animateTo(selected.ordinal.toFloat(), glide)
    }
}

internal val EMBER_GAP = 8.dp
internal val EMBER_TRACK_PAD = 6.dp
internal val EMBER_MARK_INSET = 4.dp

/**
 * The marker's left edge and width, in the bar's pixels, for [place] (a tab's ordinal, or between two while it
 * glides). The tabs share the track, which is the bar less [gap] and the circle beside it (as wide as the bar is
 * [height]). A spring that passes the last tab a little goes towards that circle, where it would sit [inset] inside.
 */
internal fun tabMarker(place: Float, width: Float, height: Float, gap: Float, trackPad: Float, inset: Float): Pair<Float, Float> {
    val inTrack = VaultTab.entries.size - 1
    val slot = (width - height - gap - 2 * trackPad) / inTrack
    val lastInTrack = (inTrack - 1).toFloat()
    if (place <= lastInTrack) return (trackPad + place * slot) to slot
    // A spring may pass its end a little: the line carries on past the circle.
    val t = place - lastInTrack
    val from = trackPad + lastInTrack * slot
    return (from + (width - height + inset - from) * t) to (slot + (height - 2 * inset - slot) * t)
}

/** Ember's floating chrome (a hairline, and a soft shadow in light), clipped so a press ripples inside it. */
@Composable
internal fun Modifier.emberChrome(shape: androidx.compose.ui.graphics.Shape, fill: androidx.compose.ui.graphics.Color): Modifier =
    emberFloating(shape, fill).clip(shape)

@Composable
internal fun EmberTabItem(tab: VaultTab, on: Boolean, onSelect: (VaultTab) -> Unit, modifier: Modifier) {
    val c = com.cairnlabs.core.ui.ember.Ember.colors
    val ink by androidx.compose.animation.animateColorAsState(
        if (on) c.coralText else c.textTertiary,
        com.cairnlabs.core.ui.ember.EmberMotion.quick(),
        label = "tab ink",
    )
    EmberBarItem(
        tabIcon(tab), tab.label, ink, strong = on,
        modifier
            .pressScale()
            .clip(androidx.compose.foundation.shape.CircleShape)
            .selectable(on, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(tab) },
    )
}

/** The round Search button beside the four tabs, in the bar and in the rail. The search page grows out of it and goes back into it. */
@Composable
internal fun EmberSearchItem(onSearch: () -> Unit, modifier: Modifier) {
    EmberBarItem(
        VaultIcons.Search, SEARCH_LABEL, com.cairnlabs.core.ui.ember.Ember.colors.textTertiary, strong = false,
        modifier
            .emberOrigin(com.cairnlabs.core.ui.ember.EmberKeys.SEARCH, corner = BAR_HEIGHT / 2)
            .pressScale()
            .clip(androidx.compose.foundation.shape.CircleShape)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onSearch),
    )
}

internal const val SEARCH_LABEL = "Search"

@Composable
private fun EmberBarItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, ink: androidx.compose.ui.graphics.Color, strong: Boolean, modifier: Modifier) {
    Column(
        modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        CappedText(BAR_FONT_SCALE) {
            // 11 sp and capped at BAR_FONT_SCALE, so "Photos" stays inside its round marker on a 320 dp phone.
            Text(
                label,
                color = ink,
                style = com.cairnlabs.core.ui.ember.Ember.type.caption.copy(
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (strong) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}

internal fun tabIcon(tab: VaultTab): androidx.compose.ui.graphics.vector.ImageVector = when (tab) {
    VaultTab.PHOTOS -> VaultIcons.Image
    VaultTab.AUDIO -> VaultIcons.GraphicEq
    VaultTab.FILES -> VaultIcons.Folder
    VaultTab.NOTES -> VaultIcons.StickyNote
    VaultTab.VAULT -> VaultIcons.Shield
}
