package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.unit.dp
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
fun VaultTabs(selected: VaultTab, onSelect: (VaultTab) -> Unit, state: TabsState, modifier: Modifier = Modifier) {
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

internal fun tabIcon(tab: VaultTab): androidx.compose.ui.graphics.vector.ImageVector = when (tab) {
    VaultTab.PHOTOS -> VaultIcons.Image
    VaultTab.AUDIO -> VaultIcons.GraphicEq
    VaultTab.FILES -> VaultIcons.Folder
    VaultTab.NOTES -> VaultIcons.StickyNote
    VaultTab.VAULT -> VaultIcons.Shield
}
