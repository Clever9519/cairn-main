package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.Page
import com.cairnlabs.core.ui.ember.EmberMove
import com.cairnlabs.core.ui.ember.EmberPlace
import com.cairnlabs.core.ui.ember.EmberStage
import com.cairnlabs.core.ui.theme.animationsOn
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Where a Vault page comes in from (P22 B5). [NONE]: it shows at once, as the tabs do.
 * Never for the pattern and PIN pads, the recovery words, the camera or the scanner
 * (DESIGN principles 3 and 4), and never when the page is the home tabs.
 */
enum class SlideFrom(val sign: Int) { NONE(0), RIGHT(1), LEFT(-1) }

/** Pages with a secret on them: they show in one frame, with nothing moving. */
private val STILL_PAGES = setOf(Page.HOME, Page.CHANGE_SECRET, Page.DECOY_SETUP, Page.DURESS_SETUP, Page.DECOY_FIND, Page.RECOVERY_WORDS)

/** How deep a page sits, so that opening one goes in from the right and leaving it back goes in from the left. */
private fun depth(page: Page): Int = when (page) {
    Page.HOME -> 0
    Page.DRIVE_BACKUPS, Page.RECOVERY_WORDS, Page.DURESS_SETUP, Page.RECENTLY_DELETED -> 2
    else -> 1
}

/**
 * The slide of the page that is now shown, a plain function of the page before it and this one. [from]
 * is null for the first page after an unlock. Going deeper, or sideways, comes from the right; coming
 * back up from the left. The old page is simply gone.
 */
internal fun pageSlide(from: Page?, to: Page): SlideFrom = when {
    from == null || from == to || to in STILL_PAGES -> SlideFrom.NONE
    depth(to) >= depth(from) -> SlideFrom.RIGHT
    else -> SlideFrom.LEFT
}

/** True inside a sliding page: its screens' own [arrive] and [riseIn] would only add a second movement. */
internal val LocalInSlidingPage = compositionLocalOf { false }

/** Kept on the one place that holds the page before this one. */
internal class PageTrail {
    var last: Page? = null
}

/** Dp a page slides. */
const val PAGE_SLIDE_DP = 24

/**
 * A page opened: its background is solid from the first frame; only the content slides [PAGE_SLIDE_DP] dp
 * and fades in (`move` and `fadeIn`). Leaving is never animated: when the page changes this one is gone in
 * the same frame, a lock included. Call with `key(page)` so each page starts fresh.
 */
@Composable
fun PageSlide(from: SlideFrom, content: @Composable () -> Unit) {
    // Ember: [EmberPageStage] around it moves the page.
    if (from == SlideFrom.NONE || com.cairnlabs.core.ui.ember.emberUi()) {
        content()
        return
    }
    val moving = animationsOn()
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.move<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        coroutineScope {
            launch { fade.animateTo(1f, fadeSpec) }
            progress.animateTo(1f, spec)
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = fade.value.coerceIn(0f, 1f)
                translationX = from.sign * (1f - progress.value) * PAGE_SLIDE_DP.dp.toPx()
            },
        ) {
            CompositionLocalProvider(LocalInSlidingPage provides true) { content() }
        }
    }
}

/**
 * The gallery after an unlock, the first frame only: it arrives whole, from 0.96 and a fade (`move`,
 * `fadeIn`), never staggered; `move`, not the bouncier `hero`, since it plays at every unlock (P32.14). It only
 * changes how the first frames are drawn: nothing waits for it, not
 * the first frame, not [com.cairnlabs.core.AppHost.galleryShown], and a decoy's gallery arrives the same.
 * With "Remove animations" on it is simply there.
 */
@Composable
fun UnlockArrival(content: @Composable () -> Unit) {
    // Ember: Photos opens out of the cat's circle (P36.4).
    if (com.cairnlabs.core.ui.ember.emberUi()) {
        com.cairnlabs.core.ui.ember.EmberUnlock(content)
        return
    }
    val moving = animationsOn()
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.move<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        coroutineScope {
            launch { fade.animateTo(1f, fadeSpec) }
            progress.animateTo(1f, spec)
        }
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            val p = progress.value
            alpha = fade.value.coerceIn(0f, 1f)
            val s = UNLOCK_FROM + (1f - UNLOCK_FROM) * p
            scaleX = s
            scaleY = s
        },
    ) { content() }
}

const val UNLOCK_FROM = 0.96f

/**
 * Where a first-run setup step comes in from (P22 B8), a plain function of the step before and this one. Only
 * the steps that carry no secret move: the picker (P24.2), the screen-lock step and a failure. The value screens have their own
 * pager, the pattern and PIN pads and the words never move (DESIGN principles 3 and 4), and the making of the
 * vault shows at once.
 */
internal fun setupSlide(from: com.cairnlabs.core.setup.SetupStep?, to: com.cairnlabs.core.setup.SetupStep): SlideFrom {
    val moves = setOf(com.cairnlabs.core.setup.SetupStep.NEEDS_SCREEN_LOCK, com.cairnlabs.core.setup.SetupStep.FAILED)
    return when {
        from == null || from == to || to !in moves -> SlideFrom.NONE
        to.ordinal >= from.ordinal -> SlideFrom.RIGHT
        else -> SlideFrom.LEFT
    }
}

/**
 * A step coming in [PAGE_SLIDE_DP] dp from its side and fading in (`move`, `fadeIn`); the step before is gone
 * at once. Own [arrive] and [riseIn] stand down inside. Never taller than its content, so it can sit in a
 * scrolling column. Call under `key(step)`.
 */
@Composable
fun StepSlide(from: SlideFrom, content: @Composable () -> Unit) {
    if (from == SlideFrom.NONE) {
        content()
        return
    }
    if (com.cairnlabs.core.ui.ember.emberUi()) {
        EmberPush(from, fill = false, content = content)
        return
    }
    val moving = animationsOn()
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.move<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        coroutineScope {
            launch { fade.animateTo(1f, fadeSpec) }
            progress.animateTo(1f, spec)
        }
    }
    Box(
        Modifier.graphicsLayer {
            alpha = fade.value.coerceIn(0f, 1f)
            translationX = from.sign * (1f - progress.value) * PAGE_SLIDE_DP.dp.toPx()
        },
    ) {
        CompositionLocalProvider(LocalInSlidingPage provides true) { content() }
    }
}


/** False for a picture that is not in view at all: its scene clock pauses where it is (P22.16), it never snaps. */
internal val LocalSceneActive = compositionLocalOf { true }

/**
 * Whether value page [page] shows any of itself when the pager is at [position] (`currentPage + offsetFraction`).
 * Both pages of a swipe are visible, so both keep moving; it flips only when a page is wholly off screen (P22.16).
 */
internal fun sceneVisible(position: Float, page: Int): Boolean = kotlin.math.abs(position - page) < 1f

/**
 * Fades in the first time it is shown (`fadeIn`), for what arrives with a search (its chips). Leaving is
 * not animated: it goes in the frame the search closes. With "Remove animations" on it is simply there.
 */
@Composable
fun Modifier.fadeArrive(): Modifier {
    val moving = animationsOn()
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) { if (fade.value < 1f) fade.animateTo(1f, spec) }
    return graphicsLayer { alpha = fade.value.coerceIn(0f, 1f) }
}

/**
 * Ember's step motion. A setup step that moves comes in from its side, 100 % of the width to 0 in 300 ms, as a page
 * does (P36.4); the step before is gone in the same frame, since setup never keeps a picture. Reduce motion: a 150 ms
 * fade (motion.md 12).
 */
@Composable
private fun EmberPush(from: SlideFrom, fill: Boolean, content: @Composable () -> Unit) {
    val moving = animationsOn()
    val reduced = com.cairnlabs.core.ui.ember.emberReduced()
    val progress = remember { Animatable(if (moving && from != SlideFrom.NONE) 0f else 1f) }
    val spec = com.cairnlabs.core.ui.ember.EmberMotion.page<Float>(com.cairnlabs.core.ui.ember.EmberMotion.PushMs, calm = reduced)
    val way = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -from.sign else from.sign
    LaunchedEffect(Unit) {
        if (progress.value < 1f) progress.animateTo(1f, spec)
    }
    val layer = Modifier.graphicsLayer {
        val p = progress.value
        if (reduced) alpha = p else translationX = way * (1f - p) * size.width
    }
    if (fill) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Box(Modifier.fillMaxSize().then(layer)) {
                CompositionLocalProvider(LocalInSlidingPage provides true) { content() }
            }
        }
    } else {
        Box(layer) { CompositionLocalProvider(LocalInSlidingPage provides true) { content() } }
    }
}

/** How an Ember page change moves (P36.4): deeper comes from the right, back goes out to the right. */
internal enum class EmberPageMove { NONE, PUSH, POP }

/**
 * Opening a page pushes the one it came from out to the left; leaving it pushes it back out to the right. A page with a
 * secret on it (the pads, the words) shows and goes in one frame, and nothing of it is kept to move (DESIGN principles
 * 3 and 4). The first page after an unlock has its own arrival.
 */
internal fun emberPageMove(from: Page?, to: Page): EmberPageMove = when {
    from == null || from == to -> EmberPageMove.NONE
    to != Page.HOME && to in STILL_PAGES -> EmberPageMove.NONE
    from != Page.HOME && from in STILL_PAGES -> EmberPageMove.NONE
    depth(to) >= depth(from) -> EmberPageMove.PUSH
    else -> EmberPageMove.POP
}

/** Whether a page may be drawn into the picture that moves when it is left: never one with a secret on it. */
internal fun emberPagePictured(page: Page): Boolean = page == Page.HOME || page !in STILL_PAGES

/**
 * Ember's push and pop (P36.4): both pages move together, 300 ms. The page that was shown is gone from the app in the
 * same frame as ever (its effects, its Back, its state); only its picture moves ([EmberStage]). Off Android: [content].
 */
@Composable
internal fun EmberPageStage(page: Page, content: @Composable () -> Unit) {
    EmberStage(
        EmberPlace.PAGE,
        key = page,
        move = { from, to ->
            when (emberPageMove(from, to)) {
                EmberPageMove.NONE -> EmberMove.NONE
                EmberPageMove.PUSH -> EmberMove.PUSH
                EmberPageMove.POP -> EmberMove.BACK
            }
        },
        pictured = ::emberPagePictured,
    ) {
        CompositionLocalProvider(LocalInSlidingPage provides (com.cairnlabs.core.ui.ember.emberUi() || LocalInSlidingPage.current)) { content() }
    }
}
