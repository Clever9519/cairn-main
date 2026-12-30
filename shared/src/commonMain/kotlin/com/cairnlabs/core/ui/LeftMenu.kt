package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberMove
import com.cairnlabs.core.ui.ember.EmberPlace
import com.cairnlabs.core.ui.ember.EmberStage
import com.cairnlabs.core.ui.ember.LocalEmberTabs
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberList
import com.cairnlabs.core.ui.ember.emberRun
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.emberWindowWidth
import com.cairnlabs.core.ui.theme.Lines
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlinx.coroutines.launch

/*
 * The new look's left menu, in place of the Vault tab (Owner 2026-12-27; docs/HANDOFF.md): what was on that tab lies
 * under the four tabs' page, which moves aside as a card. This file has the movement, and the button that opens it; the
 * menu's own rows are the Vault tab's ([SettingsScreen]). Off Ember none of it is there.
 */

/** Something needs the owner: the dot on the settings button. Asked while the button is drawn, so only that is drawn again. */
internal val LocalSettingsWait = compositionLocalOf<() -> Boolean> { { false } }

internal const val CLOSE_SETTINGS = "Close settings"

/** What a screen reader calls the settings button. */
internal fun settingsButtonLabel(waits: Boolean): String = if (waits) needsYouLabel("Settings") else "Settings"

/** What a screen reader says for a button or a row with the yellow dot. */
internal fun needsYouLabel(name: String): String = "$name, needs you"

/** The yellow dot: something there needs the owner. */
@Composable
internal fun EmberDot(modifier: Modifier = Modifier) {
    val c = Ember.colors
    Box(modifier.size(10.dp).background(if (c.isDark) c.warning else c.coral, CircleShape))
}

/** The settings button at the start of the four tabs' top row, with a yellow dot while something needs the owner. */
@Composable
internal fun EmberSettingsButton(modifier: Modifier = Modifier) {
    val open = LocalOpenSettings.current ?: return
    val waits = LocalSettingsWait.current()
    val c = Ember.colors
    Box(modifier) {
        EmberCircleButton(VaultIcons.Lines, settingsButtonLabel(waits), open)
        if (waits) {
            // The canvas around it keeps it apart from the button's lines and edge.
            Box(Modifier.align(Alignment.TopEnd).background(c.bg, CircleShape).padding(2.dp)) { EmberDot() }
        }
    }
}

/** How much of the page stays in view beside the menu, and how wide the menu gets in a wide window. */
private val CARD_LEFT = 72.dp
private val MENU_GAP = 4.dp
private val MENU_MAX = 400.dp

/** The menu's width in a window [window] wide. */
internal fun menuWidth(window: Dp): Dp = (window - CARD_LEFT - MENU_GAP).coerceAtMost(MENU_MAX)

private const val CARD_SCALE = 0.96f
private val CARD_CORNER = 28.dp

/** Let go here or further closed, the menu closes; so does a quick flick, in dp a second. */
internal const val MENU_LETS_GO = 0.6f
internal const val MENU_FLICK = 600f

/** Whether the menu closes when the finger lets go: [open] is how far open it still is, [flick] how fast it goes towards closed. */
internal fun menuCloses(open: Float, flick: Float): Boolean = flick >= MENU_FLICK || (flick > -MENU_FLICK && open <= MENU_LETS_GO)

/**
 * [content] with [menu] under it: while [open], the content is a card at the window's end, and a tap on it, a finger towards
 * the start, or Back ([onClose]) closes the menu. The menu is there only while some of it shows. Off Ember: [content].
 */
@Composable
internal fun EmberLeftMenu(open: Boolean, onClose: () -> Unit, menu: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (!emberUi()) {
        content()
        return
    }
    val calm = emberCalm()
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Back from a page of the menu finds it open, without a movement of its own.
    val at = remember { Animatable(if (open) 1f else 0f) }
    var fade by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(open, calm) {
        val to = if (open) 1f else 0f
        if (at.value == to) return@LaunchedEffect
        if (calm) {
            // Less movement: it is there, and only its light comes up.
            fade = 0f
            at.snapTo(to)
            emberRun(0f, EmberMotion.quick(EmberMotion.FadeMs), calm = true) { fade = it }
        } else {
            at.animateTo(to, EmberMotion.page(EmberMotion.PushMs))
        }
    }
    val shown by remember { derivedStateOf { at.value > 0f } }
    val width = menuWidth(emberWindowWidth())
    val away = with(LocalDensity.current) { (width + MENU_GAP).toPx() }
    val drag = rememberDraggableState { by -> scope.launch { at.snapTo((at.value + (if (rtl) -by else by) / away).coerceIn(0f, 1f)) } }
    val density = LocalDensity.current.density
    val c = Ember.colors
    val dim = if (c.isDark) 0.35f else 0.2f
    val card = Modifier.graphicsLayer {
        val p = at.value
        if (p <= 0f) return@graphicsLayer
        translationX = (if (rtl) -away else away) * p
        val s = 1f - (1f - CARD_SCALE) * p
        scaleX = s
        scaleY = s
        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
        // One size for the whole way, so the phone does not cut the page anew for each picture of the movement.
        shape = RoundedCornerShape(CARD_CORNER)
        clip = true
    }
    Box(
        Modifier.fillMaxSize().background(c.bg).graphicsLayer { alpha = fade }.draggable(
            drag, Orientation.Horizontal, enabled = open,
            onDragStopped = { speed ->
                val flick = (if (rtl) speed else -speed) / density
                if (menuCloses(at.value, flick)) onClose() else at.animateTo(1f, EmberMotion.page(EmberMotion.PushMs))
            },
        ),
    ) {
        if (open || shown) {
            // The tabs' own movement is the card's, not the menu's.
            CompositionLocalProvider(LocalEmberTabs provides null) {
                Box(Modifier.fillMaxHeight().emberList(width).then(if (open) Modifier else Modifier.clearAndSetSemantics { })) { menu() }
            }
        }
        // While the menu is open the page is only a picture of where the owner was: nothing on it is read out or tapped.
        Box(
            Modifier.fillMaxSize().then(if (open) Modifier.clearAndSetSemantics { } else Modifier).then(card)
                .drawWithContent {
                    drawContent()
                    val p = at.value
                    if (p > 0f) {
                        drawRect(Color.Black.copy(alpha = dim * p))
                        drawRoundRect(c.outline, cornerRadius = CornerRadius(CARD_CORNER.toPx()), style = Stroke(2.dp.toPx()), alpha = p)
                    }
                },
        ) { content() }
        if (open) {
            Box(
                Modifier.fillMaxSize().then(card)
                    .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = CLOSE_SETTINGS },
            )
        }
    }
}

/** A page the menu's rows open, [over] the menu and the tabs: it is pushed in, and Back finds them as they were. Off Ember: [content]. */
@Composable
internal fun EmberOverTheMenu(over: Boolean, content: @Composable () -> Unit) {
    EmberStage(
        EmberPlace.OVER_MENU,
        key = over,
        move = { from, to -> if (from == null || from == to) EmberMove.NONE else if (to) EmberMove.PUSH else EmberMove.BACK },
        content = content,
    )
}

/**
 * A tab, whose search page grows out of [button] (an [com.cairnlabs.core.ui.ember.EmberKeys] key) and goes back into it. The
 * keyboard has no part in it: the button is where it was, whatever the keyboard does. Off Ember: [content].
 */
@Composable
internal fun EmberSearchStage(open: Boolean, button: String, content: @Composable () -> Unit) {
    EmberStage(
        EmberPlace.SEARCH,
        key = open,
        move = { from, to -> if (from == null || from == to) EmberMove.NONE else if (to) EmberMove.GROW else EmberMove.SHRINK },
        spot = { button },
        content = content,
    )
}
