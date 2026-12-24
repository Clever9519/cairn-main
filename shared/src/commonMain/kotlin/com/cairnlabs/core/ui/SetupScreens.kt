package com.cairnlabs.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.setup.KeepAsk
import com.cairnlabs.core.setup.PhraseEntry
import com.cairnlabs.core.setup.SetupError
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.setup.SetupStep
import com.cairnlabs.core.ui.onboarding.BackupScene
import com.cairnlabs.core.ui.onboarding.BACKUP_WIDTH
import com.cairnlabs.core.ui.onboarding.BackupTimeline
import com.cairnlabs.core.ui.onboarding.CREAM_GROUND
import com.cairnlabs.core.ui.onboarding.EMBER_GROUND
import com.cairnlabs.core.ui.onboarding.Ground
import com.cairnlabs.core.ui.onboarding.HeroScene
import com.cairnlabs.core.ui.onboarding.WebIcons
import com.cairnlabs.core.ui.onboarding.HowArt
import com.cairnlabs.core.ui.onboarding.HowDrawing
import com.cairnlabs.core.ui.onboarding.HowSideCat
import com.cairnlabs.core.ui.onboarding.HowTimeline
import com.cairnlabs.core.ui.onboarding.Line
import com.cairnlabs.core.ui.onboarding.LocalOnboardingImages
import com.cairnlabs.core.ui.onboarding.LocalScenePalette
import com.cairnlabs.core.ui.onboarding.ScenePalette
import com.cairnlabs.core.ui.onboarding.WEB_SCENE
import androidx.compose.ui.graphics.Color
import com.cairnlabs.core.ui.onboarding.OnboardingImages
import com.cairnlabs.core.ui.onboarding.WebColors
import com.cairnlabs.core.ui.onboarding.groundAt
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.unlock.Assessment
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.PatternGrid
import com.cairnlabs.core.unlock.PatternRules
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.StrengthWarning
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberChevron
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.EmberTile
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi

/**
 * First-run setup (P5.2; redesigned P8.3): one screen per [SetupStep]. All
 * state lives in [flow]. Each step arrives; the step before is gone at once.
 */
@Composable
fun SetupScreen(
    flow: SetupFlow,
    background: BackgroundSignal,
    modifier: Modifier = Modifier,
    notice: String? = null,
    /** "Restore from a backup" on the welcome screen (P10.2); null where it is not offered. */
    onRestore: (() -> Unit)? = null,
    /** The welcome screen's name and mark: the disguise's while one is on, as after an erase (P21 review, question 24). */
    look: AppLook = AppLook.Own,
    /** Phase 31: the welcome's pictures, made when the welcome is first shown. */
    newImages: () -> OnboardingImages? = { null },
    /** Phase 31: true while the welcome's light grounds are up, so the bar icons go dark. */
    onLightGround: (Boolean) -> Unit = {},
) {
    // F26: the value screens' and the words' buttons stay at the bottom. Outside key(step), so the file picker or the
    // skip question keeps the same buttons.
    // The value screens' pager (P22 B8) is the flow's page made visible: Next, Back, Skip and the system Back change
    // the flow's page and the pager follows; a drag changes the pager and the flow follows once it settles.
    // P36.10: Ember has five pages of its own ([EmberWelcome]), kept with the flow in the same way.
    val pages = if (emberUi()) ONBOARDING_PAGES.size else VALUE_PAGES.size
    val pager = rememberPagerState(initialPage = flow.welcomePage.coerceIn(0, pages - 1)) { pages }
    if (flow.step == SetupStep.WELCOME) ValuePagerSync(flow, pager)
    val welcome = flow.step == SetupStep.WELCOME
    // Ember (Android): the welcome is on the app's own canvas, so the bar icons go dark only on a light one.
    val lightGround = if (emberUi()) welcome && !Ember.colors.isDark else welcome
    DisposableEffect(lightGround) {
        onLightGround(lightGround)
        onDispose { onLightGround(false) }
    }
    val actions: (@Composable ColumnScope.() -> Unit)? = when {
        setupWordsOnScreen(flow.step) -> ({ PhraseActions(flow) })
        else -> null
    }
    // "Your key is set" once the repeat matched (Onboarding v3, P21.33): the step went from the repeat to the words.
    var keySet by remember { mutableStateOf<String?>(null) }
    var lastStep by remember { mutableStateOf(flow.step) }
    // Where the step before was, for the side a step comes in from (P22 B8).
    val trail = remember { StepTrail() }
    val slide = remember(flow.step) { setupSlide(trail.last, flow.step).also { trail.last = flow.step } }
    if (lastStep != flow.step) {
        // P24.3: a PIN repeat goes on by itself, so it says (and reads out) that it matched.
        if (lastStep == SetupStep.CONFIRM && flow.step == SetupStep.SHOW_PHRASE) keySet = if (flow.kind == UnlockKind.PIN) PIN_MATCHED else keySetText(UnlockKind.PATTERN)
        lastStep = flow.step
    }
    // The ground is drawn before [modifier], which keeps clear of the bars, so it runs under them too.
    val grounds = valueGrounds()
    val ground = if (welcome) Modifier.drawBehind { drawRect(groundAt(grounds, pager.position()).paper) } else Modifier
    Box(Modifier.fillMaxSize().then(ground).then(modifier)) {
    if (welcome) {
        val images = remember { newImages() }
        CompositionLocalProvider(LocalOnboardingImages provides images, LocalScenePalette provides scenePalette()) {
            StepSlide(slide) { if (emberUi()) EmberWelcome(flow, pager, notice, look, onRestore) else Welcome(flow, pager, notice, look, onRestore) }
        }
    } else StepColumn(Modifier, actions = actions) {
        // How far through setup (Onboarding v3): pattern or PIN, the secret, its repeat, the words (P19.3: no typing
        // back). Outside key(step), so it stays while the steps under it change.
        // P36.10: Ember's pages say what they are in their titles, and the room goes to the pad and the words.
        setupStepPlace(flow.step)?.takeUnless { emberUi() }?.let { StepBar(it) }
        // key(step): every step gets fresh pad state, so the first entry's pad
        // is wiped before the confirm step's pad exists.
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) SetupStep.ENTER else flow.step) {
          StepSlide(slide) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                // The words do not arrive (a secret screen, principle 3); every other step does.
                modifier = if (setupWordsOnScreen(flow.step)) Modifier else Modifier.arrive(),
            ) {
                when (flow.step) {
                    // The welcome has its own layout above: its picture takes what its words leave (P31).
                    SetupStep.WELCOME -> Unit
                    SetupStep.NEEDS_SCREEN_LOCK -> NeedsScreenLock(flow)
                    SetupStep.ENTER, SetupStep.WARNINGS -> EnterSecret(flow, background, confirming = false, purpose = SecretPurpose.SETUP, look = look)
                    SetupStep.CONFIRM -> EnterSecret(flow, background, confirming = true, purpose = SecretPurpose.SETUP, look = look)
                    SetupStep.SHOW_PHRASE, SetupStep.SAVING_FILE, SetupStep.CONFIRM_SKIP -> ShowPhrase(flow, look)
                    SetupStep.CREATING -> SetupCreating()
                    SetupStep.FAILED -> Failed(flow)
                    // The vault is handed over in this step; the app then shows the Ready screen over it.
                    SetupStep.DONE -> SetupCreating()
                }
            }
          }
        }
    }
    Toast(keySet, { keySet = null }, Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp), icon = VaultIcons.CheckCircle)
    // P24.5: the Camera shortcut sheet, once, after the Private camera value page. P36.10: Ember has a page for it
    // instead, once the vault exists ([StartPages]).
    if (!emberUi()) SetupShortcut(flow)
    }
}

/** Holds the step before this one, so a step knows which side it lies on. */
internal class StepTrail {
    var last: SetupStep? = null
}

/** Keeps the pager and the flow's page together (P22 B8, F22). Only while the value screens are the step. */
@Composable
private fun ValuePagerSync(flow: SetupFlow, pager: PagerState) {
    val move = VaultMotion.move<Float>()
    val moving = animationsOn()
    // The page the flow asked the pager to go to, while it is on its way: a settle on any other page on the way
    // is not the person's drag and must not be sent back to the flow.
    val going = remember { intArrayOf(-1) }
    LaunchedEffect(flow.welcomePage) {
        val target = flow.welcomePage.coerceIn(0, pager.pageCount - 1)
        if (pager.currentPage == target && pager.currentPageOffsetFraction == 0f) return@LaunchedEffect
        going[0] = target
        try {
            if (moving) pager.animateScrollToPage(target, animationSpec = move) else pager.scrollToPage(target)
        } finally {
            if (going[0] == target) going[0] = -1
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { if (going[0] < 0 && it != flow.welcomePage) flow.showWelcomePage(it) }
    }
}

/** How long each of the first tasks shows before it ticks; the last ticks only when the vault exists. */
internal const val CREATING_TICK_MS = 700L

/**
 * Making the vault (Onboarding v3): three lines that tick in turn. The first two tick on a timer, since the work is one
 * call; the last stays under way until the vault exists, when the Ready screen replaces this one.
 */
@Composable
private fun SetupCreating() {
    var ticked by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (ticked < CREATING_TASKS.size - 1) {
            kotlinx.coroutines.delay(CREATING_TICK_MS)
            ticked++
        }
    }
    Spacer(Modifier.height(96.dp))
    BusyIndicator(Modifier.size(72.dp))
    Spacer(Modifier.height(28.dp))
    Title("Creating your vault")
    Spacer(Modifier.height(12.dp))
    Column(Modifier.fillMaxWidth().widthIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CREATING_TASKS.forEachIndexed { i, label ->
            val done = i < ticked
            val now = i == ticked
            // Ember (Android): the ticks in the text colour, as its checklist; coral stays for create and capture.
            val tick = if (emberUi()) Ember.colors.textPrimary else MaterialTheme.colorScheme.primary
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // The tick draws when its task is done; the timer above never waits for it (P22 B8).
                DrawnTick(
                    done = done,
                    doneColor = tick,
                    ringColor = if (done) tick else MaterialTheme.colorScheme.onSurface.copy(alpha = if (now) 0.6f else 0.25f),
                    checkColor = MaterialTheme.colorScheme.background,
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (done || now) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Where a step bar is: segment [index] (from 0) of [count]. */
internal data class StepPlace(val index: Int, val count: Int) {
    init {
        require(count > 0 && index in 0 until count)
    }

    /** "2 of 4": drawn beside the bar and read out by screen readers as "Step 2 of 4". */
    val label: String get() = "${index + 1} of $count"
}

/** Where first-run setup is, for its step bar: the key, its repeat, the 12 words (Onboarding v3 "1/3", P21.33). */
internal fun setupStepPlace(step: SetupStep): StepPlace? = when (step) {
    SetupStep.ENTER, SetupStep.WARNINGS -> StepPlace(0, 3)
    SetupStep.CONFIRM -> StepPlace(1, 3)
    SetupStep.SHOW_PHRASE, SetupStep.SAVING_FILE, SetupStep.CONFIRM_SKIP -> StepPlace(2, 3)
    SetupStep.WELCOME, SetupStep.NEEDS_SCREEN_LOCK, SetupStep.CREATING, SetupStep.FAILED, SetupStep.DONE -> null
}

/**
 * The step bar of setup, restore, repair and Change PIN (Onboarding v3, Security): a segment per step, filled up to
 * the current one, and "2 of 4". It reads only which step is showing, never what was typed.
 */
@Composable
internal fun StepBar(place: StepPlace, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    // Ember (Android): progress fills in the text colour on the outline grey, never coral.
    val ember = emberUi()
    val on = if (ember) Ember.colors.textPrimary else scheme.primary
    val off = if (ember) Ember.colors.outline else scheme.onSurface.copy(alpha = 0.12f)
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 12.dp)
            .clearAndSetSemantics { contentDescription = "Step ${place.label}" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(place.count) { i ->
                val color by animateColorAsState(
                    if (i <= place.index) on else off,
                    VaultMotion.fadeIn(),
                    label = "step segment",
                )
                Box(Modifier.weight(1f).height(4.dp).background(color, CircleShape))
            }
        }
        Text(place.label, style = MaterialTheme.typography.labelMedium.tabular(), color = scheme.onSurfaceVariant)
    }
}

/** A small capitals line over a step's title (Onboarding v3's eyebrow). */
@Composable
internal fun Eyebrow(text: String, modifier: Modifier = Modifier) {
    if (emberUi()) {
        // Ember never sets words in capitals: the label in sentence case, quiet, over the title.
        Text(
            emberCase(text),
            style = Ember.type.label,
            color = Ember.colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = modifier.fillMaxWidth().padding(bottom = 6.dp),
        )
        return
    }
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
}

/**
 * A label for Ember, which never shows words in capitals: one written all in capitals is set in sentence case (with
 * PIN kept), anything else as written. The words themselves are unchanged.
 */
internal fun emberCase(text: String): String {
    if (text != text.uppercase()) return text
    val sentence = text.lowercase().replaceFirstChar { it.titlecase() }
    return Regex("\\bpin\\b", RegexOption.IGNORE_CASE).replace(sentence, "PIN")
}

@Composable
private fun Welcome(flow: SetupFlow, pager: PagerState, notice: String?, look: AppLook, onRestore: (() -> Unit)?) {
    // The value screens (P31). The page is the flow's, so the system Back can step through them (F22).
    val page = flow.welcomePage
    val grounds = valueGrounds()
    val ground by remember(pager, grounds) { derivedStateOf { groundAt(grounds, pager.position()) } }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pinned = pinsActions(fontScale, maxHeight)
        val compact = maxHeight < COMPACT_BELOW
        // With large text or a short screen the whole welcome scrolls, buttons and all (as StepColumn does).
        val pageHeight = if (pinned) null else SCROLLING_PAGE
        Column(
            if (pinned) Modifier.fillMaxSize() else Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val column = Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = WELCOME_GUTTER)
            Row(column.padding(top = if (compact) 4.dp else 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (look.showCat) Cat(CatPose.Face, Modifier.size(30.dp).border(1.5.dp, ground.ink.copy(alpha = 0.4f), CircleShape)) else DisguisedMark(look, 30.dp)
                Spacer(Modifier.size(10.dp))
                Text(look.name, style = MaterialTheme.typography.titleMedium, color = ground.ink, modifier = Modifier.weight(1f))
                if (valueShowsSkip(page)) QuietAction("Skip", flow::continueFromWelcome, color = ground.ink)
            }
            if (page == 0) {
                // On the theme's own surface, so a notice reads the same on the Ember ground.
                val card = column.padding(bottom = 8.dp).background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
                notice?.let { NoticeCard(it, tone = Tone.ERROR, modifier = card) }
                if (flow.phraseDiscarded) {
                    NoticeCard(
                        PHRASE_DISCARDED,
                        tone = Tone.ERROR,
                        modifier = card,
                    )
                }
            }
            // The value screens sit in a pager that follows the finger (P22 B8); a page and its picture move together,
            // and only the pages in view run their scenes. P22.18: all pages are laid out and each sits at the top, so
            // nothing moves up or down while a page slides in.
            HorizontalPager(
                pager,
                Modifier.fillMaxWidth().then(if (pinned) Modifier.weight(1f) else Modifier),
                beyondViewportPageCount = VALUE_PAGES.lastIndex,
                verticalAlignment = Alignment.Top,
                key = { it },
            ) { i -> ValuePageContent(pager, i, look, compact, pageHeight) }
            Column(column.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                WelcomeActions(flow, pager, onRestore)
            }
        }
    }
}

/** Where the pager is, as one number: 1.5 is half way between pages 1 and 2. */
internal fun PagerState.position(): Float = currentPage + currentPageOffsetFraction

/** Under this much height (a 360×640 phone) the words are set smaller. */
private val COMPACT_BELOW = 700.dp

/** A page's height when the welcome scrolls instead of fitting. */
private val SCROLLING_PAGE = 520.dp
private val WELCOME_GUTTER = 24.dp

/** The least the picture shrinks to; below that the page scrolls. */
private val MIN_PICTURE = 150.dp

/**
 * One value screen (P31): the website's picture and words, moving together with the page. [height] null fills the
 * pager. The picture takes what the words leave. Its scene runs while any of the page is in view.
 */
@Composable
internal fun ValuePageContent(pager: PagerState, i: Int, look: AppLook = AppLook.Own, compact: Boolean = false, height: Dp? = null) {
    val p = VALUE_PAGES[i]
    val inView by remember(pager, i) { derivedStateOf { sceneVisible(pager.position(), i) } }
    val ground = valueGrounds()[i]
    CompositionLocalProvider(LocalSceneActive provides inView) {
        BoxWithConstraints((if (height == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(height)).clipToBounds()) {
            val room = maxHeight
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                val column = Modifier.widthIn(max = 480.dp).fillMaxWidth()
                when (p.scene) {
                    ValueScene.HERO -> {
                        val time = rememberSceneTime()
                        PictureOverWords(
                            room,
                            column,
                            picture = { tall ->
                                HeroScene(time, still = !animationsOn(), cat = look.showCat, name = look.name, Modifier.fillMaxWidth().height(tall).padding(horizontal = WELCOME_GUTTER).clipToBounds())
                            },
                            words = { HeroWords(p, look, ground, compact) },
                        )
                    }
                    ValueScene.HOW -> HowPage(p, look, ground, compact, room, rememberArrivalSeconds(pager, i, HowTimeline.END), column)
                    ValueScene.SPARE_KEY -> {
                        val t = rememberArrivalSeconds(pager, i, BackupTimeline.END)
                        PictureOverWords(
                            room,
                            column,
                            shape = BACKUP_SHAPE,
                            picture = { tall ->
                                BackupScene(t, cat = look.showCat, Modifier.fillMaxWidth().height(tall).padding(horizontal = BACKUP_GUTTER))
                            },
                            words = { SpareKeyWords(p, look, ground, compact, t) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The seconds since page [i] arrived, for a scene that plays once: it starts when most of the page is in view, holds
 * while it leaves and starts over once it is gone. With "Remove animations" it is [end]: the last frame.
 */
@Composable
private fun rememberArrivalSeconds(pager: PagerState, i: Int, end: Float): () -> Float {
    if (!animationsOn()) return { end }
    val time = remember { SceneTime() }
    val arrived by remember(pager, i) { derivedStateOf { kotlin.math.abs(pager.position() - i) < ARRIVED_WITHIN } }
    val gone = !LocalSceneActive.current
    LaunchedEffect(gone) { if (gone) time.reset() }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (time.ms < end * 1000) {
            val now = withFrameNanos { it }
            time.advance((now - last) / 1_000_000L, running = true)
            last = now
        }
    }
    return remember(time) { { time.ms / 1000f } }
}

private const val ARRIVED_WITHIN = 0.7f

/**
 * [words] measured first, then [picture] in what is left of [room] (at least [MIN_PICTURE]), drawn above them. A
 * picture with a [shape] (width over height) takes no more height than its width can fill, and the two then stand
 * together in the middle of the room, so a tall screen leaves no gap between them.
 */
@Composable
private fun PictureOverWords(room: Dp, modifier: Modifier, picture: @Composable (Dp) -> Unit, words: @Composable () -> Unit, shape: Float? = null) {
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val below = subcompose("words", words).map { it.measure(loose) }
        val wordsHeight = below.sumOf { it.height }
        val left = maxOf(MIN_PICTURE.roundToPx(), room.roundToPx() - wordsHeight)
        val widest = shape?.let { ((constraints.maxWidth - 2 * BACKUP_GUTTER.roundToPx()) / it).toInt() }
        val free = if (widest == null) left else minOf(left, maxOf(MIN_PICTURE.roundToPx(), widest))
        val above = subcompose("picture") { picture(free.toDp()) }.map { it.measure(loose) }
        val picturesHeight = above.sumOf { it.height }
        val content = picturesHeight + wordsHeight
        val tall = if (shape == null) content else maxOf(content, room.roundToPx())
        layout(constraints.maxWidth, tall) {
            var y = (tall - content) / 2
            for (placeable in above + below) {
                placeable.place(0, y)
                y += placeable.height
            }
        }
    }
}

@Composable
private fun PageTitle(text: String, ground: Ground, compact: Boolean, align: TextAlign, modifier: Modifier = Modifier) {
    if (emberUi()) {
        // Ember's intro page: the serif display headline; the screen title on a short screen.
        Text(
            text,
            style = if (compact) Ember.type.screenTitle else Ember.type.headline,
            color = ground.ink,
            textAlign = align,
            modifier = modifier.fillMaxWidth().semantics { heading() },
        )
        return
    }
    Text(
        text,
        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = ground.ink,
        textAlign = align,
        modifier = modifier.fillMaxWidth().semantics { heading() },
    )
}

@Composable
private fun PageBody(text: String, ground: Ground, compact: Boolean, align: TextAlign, modifier: Modifier = Modifier) {
    if (emberUi()) {
        Text(text, style = if (compact) Ember.type.help else Ember.type.body, color = ground.ink2, textAlign = align, modifier = modifier.fillMaxWidth())
        return
    }
    Text(
        text,
        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge,
        color = ground.ink2,
        textAlign = align,
        modifier = modifier.fillMaxWidth(),
    )
}

/** The website's dark pill: the badge, the three "No ..." chips and the flight-mode line. */
@Composable
private fun DarkPill(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    // A line too long for the screen breaks at its dot, not wherever it runs out.
    var split by remember(text) { mutableStateOf(false) }
    if (emberUi()) {
        // Ember (Android): a quiet chip on the raised surface; the words in the text colour.
        val c = Ember.colors
        Row(
            modifier.background(c.surface3, if (split) RoundedCornerShape(18.dp) else CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(14.dp))
            Text(
                if (split) text.replace(" · ", "\n") else text,
                style = Ember.type.help,
                color = c.textPrimary,
                textAlign = TextAlign.Center,
                onTextLayout = { if (it.lineCount > 1 && " · " in text) split = true },
            )
        }
        return
    }
    Row(
        modifier.background(WebColors.night, if (split) RoundedCornerShape(18.dp) else CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = WebColors.ember, modifier = Modifier.size(14.dp))
        Text(
            if (split) text.replace(" · ", "\n") else text,
            style = MaterialTheme.typography.labelSmall,
            letterSpacing = 0.sp,
            color = WebColors.cream,
            textAlign = TextAlign.Center,
            onTextLayout = { if (it.lineCount > 1 && " · " in text) split = true },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroWords(p: ValuePage, look: AppLook, ground: Ground, compact: Boolean) {
    val gap = if (compact) 6.dp else 12.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = WELCOME_GUTTER).padding(top = gap), horizontalAlignment = Alignment.CenterHorizontally) {
        DarkPill(OFFLINE_BADGE, icon = VaultIcons.Lock)
        PageTitle(p.title, ground, compact, TextAlign.Center, Modifier.padding(top = gap))
        PageBody(valueBody(p.body, look), ground, compact, TextAlign.Center, Modifier.padding(top = gap))
        FlowRow(Modifier.padding(top = gap), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (chip in p.chips) DarkPill(chip.text, icon = chip.icon)
        }
    }
}

/** A word block rising into place as [shown] goes from 0 to 1. */
private fun Modifier.rises(t: () -> Float, shown: Line, by: Dp): Modifier = graphicsLayer {
    val p = shown.at(t())
    alpha = p.coerceIn(0f, 1f)
    translationY = by.toPx() * (1f - p)
}

@Composable
private fun SpareKeyWords(p: ValuePage, look: AppLook, ground: Ground, compact: Boolean, t: () -> Float) {
    val gap = if (compact) 6.dp else 12.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = WELCOME_GUTTER).padding(top = gap), horizontalAlignment = Alignment.CenterHorizontally) {
        PageEyebrow(p.eyebrow, ground, TextAlign.Center)
        PageTitle(p.title, ground, compact, TextAlign.Center)
        PageBody(valueBody(p.body, look), ground, compact, TextAlign.Center, Modifier.padding(top = gap))
        p.proof?.let { DarkPill(it, Modifier.padding(top = gap), p.proofIcon) }
    }
}

@Composable
private fun PageEyebrow(text: String, ground: Ground, align: TextAlign) {
    if (emberUi()) {
        Text(emberCase(text), style = Ember.type.label, color = ground.ink2, textAlign = align, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
        return
    }
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ground.ink2,
        textAlign = align,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )
}

/** Page 2, as the website's phone layout: the heading with the cat at the side, then a row per step. */
@Composable
private fun HowPage(p: ValuePage, look: AppLook, ground: Ground, compact: Boolean, room: Dp, t: () -> Float, modifier: Modifier) {
    val gap = if (compact) 4.dp else 10.dp
    // Where each drawing stands, so the vault's prints can fly in from the phones above it.
    val tops = remember { mutableStateListOf(0f, 0f) }
    var drawn by remember { mutableIntStateOf(0) }
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val head = subcompose("head") {
            Box(Modifier.fillMaxWidth()) {
                if (look.showCat) {
                    HowSideCat(t, Modifier.align(Alignment.BottomEnd).size(width = if (compact) 34.dp else 52.dp, height = if (compact) 60.dp else 92.dp))
                }
                Column(Modifier.padding(horizontal = WELCOME_GUTTER).padding(top = gap, end = if (look.showCat) 24.dp else 0.dp)) {
                    PageEyebrow(p.eyebrow, ground, TextAlign.Start)
                    PageTitle(p.title, ground, compact, TextAlign.Start, Modifier.rises(t, HowTimeline.title, 28.dp))
                    PageBody(valueBody(p.body, look), ground, compact, TextAlign.Start, Modifier.padding(top = gap).rises(t, HowTimeline.lead, 28.dp))
                }
            }
        }.map { it.measure(loose) }
        val headHeight = head.sumOf { it.height }
        val share = (maxOf(MIN_PICTURE.roundToPx(), room.roundToPx() - headHeight) / HOW_STEPS.size).toDp()
        val steps = subcompose("steps") {
            Column(Modifier.fillMaxWidth().padding(horizontal = WELCOME_GUTTER)) {
                HOW_STEPS.forEachIndexed { i, step ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = share).rises(t, HowTimeline.rows[i], 90.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val wide = ((share - gap) * 340f / 250f).coerceAtMost(if (compact) HOW_DRAWING_COMPACT else HOW_DRAWING_MAX)
                        HowDrawing(
                            HowArt.entries[i],
                            t,
                            look.showCat,
                            Modifier.size(width = wide, height = wide * 250f / 340f).onGloballyPositioned {
                                if (i < 2) tops[i] = it.positionInRoot().y
                                if (i == 1) drawn = it.size.width
                            },
                            rowAbove = { if (i == 1 && drawn > 0) (tops[1] - tops[0]) * 340f / drawn else 0f },
                        )
                        Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
                            Text(
                                "${i + 1}. " + valueBody(step.title, look),
                                style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = ground.ink,
                            )
                            Text(
                                valueBody(step.line, look),
                                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                color = ground.ink2,
                            )
                        }
                    }
                }
            }
        }.map { it.measure(loose) }
        layout(constraints.maxWidth, headHeight + steps.sumOf { it.height }) {
            var y = 0
            for (placeable in head + steps) {
                placeable.place(0, y)
                y += placeable.height
            }
        }
    }
}

/** The backup drawing's box, and the narrow margin that lets it be as large as the screen allows. */
private const val BACKUP_SHAPE = BACKUP_WIDTH / 430f
private val BACKUP_GUTTER = 8.dp

private val HOW_DRAWING_MAX = 156.dp

/** On a short screen the drawings are narrower, so the words beside them wrap less and the page fits. */
private val HOW_DRAWING_COMPACT = 104.dp

/** Under a value screen: the dots, Next or Get started, and Back or (on the first) the restore. */
@Composable
private fun ColumnScope.WelcomeActions(flow: SetupFlow, pager: PagerState, onRestore: (() -> Unit)?) {
    val page = flow.welcomePage
    val grounds = valueGrounds()
    val ground by remember(pager, grounds) { derivedStateOf { groundAt(grounds, pager.position()) } }
    // On Ember the button is the website's dark one, with cream words; on cream it is the Ember gradient. It changes
    // over half way, whole: any mix of the two is a dull brown that reads as a disabled button.
    val onCream by remember(pager) { derivedStateOf { onCreamButton(pager.position()) } }
    PageDots(pager, VALUE_PAGES.size)
    Spacer(Modifier.height(10.dp))
    if (emberUi()) {
        // Ember (Android): the main action is the inverse pill on every page.
        PrimaryAction(
            valuePrimaryLabel(page),
            { if (page == VALUE_PAGES.lastIndex) flow.continueFromWelcome() else flow.showWelcomePage(page + 1) },
        )
    } else GroundAction(
        valuePrimaryLabel(page),
        { if (page == VALUE_PAGES.lastIndex) flow.continueFromWelcome() else flow.showWelcomePage(page + 1) },
        fill = Brush.linearGradient(if (onCream) listOf(WebColors.emberFrom, WebColors.emberTo) else listOf(WebColors.night, WebColors.night)),
        content = if (onCream) WebColors.onEmber else WebColors.cream,
    )
    // P10.2: the only place a restore is offered, since it never replaces a vault.
    if (page == 0) {
        if (onRestore != null) QuietAction(HAVE_A_BACKUP, onRestore, color = ground.ink)
    } else {
        QuietAction("Back", flow::back, color = ground.ink)
    }
}

/** One of the welcome's value screens (P31: the website's hero, How it works and backup). */
/** One of page 1's pills. */
internal class Chip(val text: String, val icon: ImageVector)

internal class ValuePage(
    val eyebrow: String,
    val title: String,
    val body: String,
    val proof: String?,
    val scene: ValueScene,
    /** The proof pill's icon. */
    val proofIcon: ImageVector = VaultIcons.Check,
    /** The dark pills under page 1's words (P31.11: the website hero's three, with its icons). */
    val chips: List<Chip> = emptyList(),
)

/** The website's words, fitted to a phone. They say only what the app really does. */
internal val VALUE_PAGES = listOf(
    ValuePage(
        "",
        WELCOME_1_TITLE,
        WELCOME_1_BODY,
        proof = null,
        scene = ValueScene.HERO,
        chips = listOf(
            Chip(WELCOME_1_CHIPS[0], WebIcons.ShieldCheck),
            Chip(WELCOME_1_CHIPS[1], WebIcons.User),
            Chip(WELCOME_1_CHIPS[2], WebIcons.WifiOff),
        ),
    ),
    ValuePage(
        WELCOME_2_EYEBROW,
        WELCOME_2_TITLE,
        WELCOME_2_BODY,
        proof = null,
        scene = ValueScene.HOW,
    ),
    ValuePage(
        WELCOME_3_EYEBROW,
        WELCOME_3_TITLE,
        WELCOME_3_BODY,
        proof = WELCOME_3_PROOF,
        scene = ValueScene.SPARE_KEY,
        proofIcon = VaultIcons.Flight,
    ),
)

/** The website's grounds, page by page: Ember, cream, Ember. */
internal val VALUE_GROUNDS = listOf(EMBER_GROUND, CREAM_GROUND, EMBER_GROUND)

/** The scenes' colours: the website's on the old look; under Ember its accent, white on it, and its text colours. */
@Composable
private fun scenePalette(): ScenePalette {
    if (!emberUi()) return WEB_SCENE
    val c = Ember.colors
    return remember(c) { ScenePalette(c.coral, Brand.GradientStart, Brand.GradientEnd, c.onCoral, c.textPrimary, c.textTertiary) }
}

/** The value screens' grounds: the website's on the old look; Ember's canvas and text colours on every page under Ember. */
@Composable
private fun valueGrounds(): List<Ground> {
    if (!emberUi()) return VALUE_GROUNDS
    val c = Ember.colors
    return remember(c) { List(VALUE_GROUNDS.size) { Ground(c.bg, c.textPrimary, c.textSecondary) } }
}
private const val CREAM_PAGE = 1

/** Whether the pager at [position] is nearer the cream page than an Ember one. */
internal fun onCreamButton(position: Float): Boolean = dotNearness(position, CREAM_PAGE) >= 0.5f

/**
 * A value screen's proof line as the board's chip (P21.33): an Ember-edged pill with its icon. Says what the app does,
 * nothing about what is in it.
 */
@Composable
internal fun ProofChip(text: String, icon: ImageVector, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    if (emberUi()) {
        // Ember (Android): a quiet chip on the raised surface, no coral edge.
        val c = Ember.colors
        Row(
            modifier.heightIn(min = 32.dp).background(c.surface3, CircleShape).padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(14.dp))
            Text(text, style = Ember.type.help, color = c.textPrimary)
        }
        return
    }
    Row(
        modifier
            .heightIn(min = 32.dp)
            .background(scheme.primary.copy(alpha = 0.08f), CircleShape)
            .border(1.dp, scheme.primary.copy(alpha = 0.28f), CircleShape)
            .padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = scheme.onSurface)
    }
}

/**
 * P24.R: a value page's words, with the app's name replaced by the disguise's while one is on (setup after an erase
 * keeps the disguise, so the pages must not say what the app is).
 */
internal fun valueBody(body: String, look: AppLook): String = body.replace(AppLook.Own.name, look.name)

/** "Next" on every value screen but the last, whose button starts setup ("Create my vault"). */
internal fun valuePrimaryLabel(page: Int): String = if (page >= VALUE_PAGES.lastIndex) WELCOME_LAST else WELCOME_NEXT

/** Skip, top right, on every value screen but the last; it goes straight to the PIN (P26.2). */
internal fun valueShowsSkip(page: Int): Boolean = page < VALUE_PAGES.lastIndex


/**
 * The value screens' dots: the current one long and Ember, following the drag (P22 B8): each dot's length
 * and colour are read from where the pager is, in the draw phase. Decoration; the buttons say where you are.
 */
@Composable
private fun PageDots(pager: PagerState, count: Int) {
    // Ember (Android): 6 dp dots, the current one stretched to 20 dp, in the text colour; still read from the drag.
    val grounds = valueGrounds()
    val dot = if (emberUi()) 6.dp else 8.dp
    Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            Box(
                Modifier
                    .layout { measurable, constraints ->
                        val here = dotNearness(pager.currentPage + pager.currentPageOffsetFraction, i)
                        val w = (dot + 14.dp * here).roundToPx()
                        val h = dot.roundToPx()
                        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
                        layout(w, h) { placeable.place(0, 0) }
                    }
                    .drawBehind {
                        val here = dotNearness(pager.currentPage + pager.currentPageOffsetFraction, i)
                        val ink = groundAt(grounds, pager.position()).ink
                        drawRoundRect(
                            lerp(ink.copy(alpha = 0.25f), ink, here),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f),
                        )
                    },
            )
        }
    }
}

/** 1 when the pager is exactly on dot [dot], falling to 0 a page away. */
internal fun dotNearness(position: Float, dot: Int): Float = (1f - kotlin.math.abs(position - dot)).coerceIn(0f, 1f)


@Composable
private fun NeedsScreenLock(flow: SetupFlow) {
    Spacer(Modifier.height(40.dp))
    HeroIcon(VaultIcons.Lock)
    Spacer(Modifier.height(24.dp))
    Eyebrow("Before we start")
    Title("First, lock your phone")
    Body(
        "Your vault's key is kept in this phone's secure hardware, which relies on the phone's own screen lock. " +
            "Set a PIN, pattern or password for the phone, then come back.",
    )
    Spacer(Modifier.height(20.dp))
    PrimaryAction("Open settings", flow::openScreenLockSettings)
    QuietAction("I've set one, check again", flow::recheckScreenLock)
}

@Composable
internal fun ChooseKind(flow: ChoosesNewSecret, title: String = "How do you want to unlock?") {
    Spacer(Modifier.height(24.dp))
    Eyebrow("Your PIN")
    Title(title)
    if (flow.screenReaderOn) {
        NoticeCard(
            "A screen reader is on. The pattern pad cannot be used with a screen reader, so choose a PIN.",
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
    val sixDots = Assessment(UnlockKind.PATTERN, 6, true, emptySet(), PatternGrid.countPatterns(6))
    val eightDigits = Assessment(UnlockKind.PIN, 8, true, emptySet(), 100_000_000L)
    Spacer(Modifier.height(8.dp))
    KindCard(VaultIcons.Pattern, "Pattern", "Quick to draw. ${sixDots.worthText()}", Modifier.arrive(1)) { flow.choose(UnlockKind.PATTERN) }
    Spacer(Modifier.height(12.dp))
    KindCard(VaultIcons.Pin, "PIN", "Stronger. ${eightDigits.worthText()}", Modifier.arrive(2)) { flow.choose(UnlockKind.PIN) }
}

@Composable
internal fun KindCard(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (emberUi()) {
        EmberChoiceCard(icon, title, detail, modifier, chevron = true, onClick = onClick)
        return
    }
    // P21.4: a card like the boards' option rows: a tinted tile, the title, what it is worth, a chevron.
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().pressScale(),
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, Tone.INFO, size = 48.dp)
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(VaultIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Entering a new pattern or PIN, or its repeat (Onboarding v3, P21.33). Everything is said in place, under the dots:
 * how many digits, whether it is easy to guess ("Easy to guess. Someone could try it first." and why), "Good." or
 * "Strong.", and a mismatch. A guessable PIN can still be used: Continue goes on, since the warning was on screen
 * (P5.1: warn, don't block). A pattern is judged when it is drawn, so its warning and "Use this anyway" come up on the
 * same page (P22.13, [ChoosesNewSecret.warned]), with the pattern still drawn. A touch on the pad, Back or leaving the
 * app drops it with its button, so the button never uses a pattern that is not on the pad. Nothing moves for them.
 */
@Composable
internal fun EnterSecret(
    flow: ChoosesNewSecret,
    background: BackgroundSignal,
    confirming: Boolean,
    allowOtherKind: Boolean = true,
    /** P27.1 (S1): which flow this pad is in; it words the eyebrow, title and body. [SecretPurpose.SETUP] is first-run setup's pad (P24.3): the small cat, its own titles. */
    purpose: SecretPurpose,
    /** P24.R: setup's look. The cat only in the app's own look, never under a disguise (as the Welcome header). */
    look: AppLook = AppLook.Own,
    /** P27.10 (B1): a line only the first page has (Change PIN's kept-kind note). It sits in the header, whose room is the same on both pages. */
    chooseNotice: String? = null,
    /** P27.10 (B2): a notice that comes and goes while entering (a refused PIN, a wait). Drawn under the pad, so the keys never move for it. */
    notice: (@Composable () -> Unit)? = null,
    /** P27.10 (B2): the last one was refused (it opens a vault here): said in the hint line by the dots until a key is touched. */
    refused: Boolean = false,
) {
    val setup = purpose == SecretPurpose.SETUP
    // P36.10: first-run setup's page in the new look.
    val fresh = setup && emberUi()
    val pattern = flow.choice.kind == UnlockKind.PATTERN
    val warned = flow.warned && pattern && !confirming
    var tooShort by remember(pattern) { mutableStateOf(false) }
    val pinPad = if (pattern) null else rememberPinPadState(background)
    val patternPad = if (pattern) rememberPatternPadState(background) else null
    // P36.1: on a short page the cat goes and the text moves under the pad, so the pad's last row shows.
    val short = LocalShortPage.current
    if (setup && look.showCat) {
        // P24.3 (plan F3.6): it covers its eyes while anything is entered. It reads the count and the touch only
        // (DESIGN principle 4); nothing on the keys or dots moves for it, and Remove animations gives the still pose.
        // P36.10: the new look's page has the still logo, which nothing typed can move.
        if (fresh) {
            if (!short) Cat(CatPose.Face, Modifier.padding(bottom = 10.dp).size(56.dp))
        } else if (!short) {
            Cat(CatPose.CoveringEyes(catCoversEyes(pinPad?.length ?: 0, patternPad?.touching == true)), Modifier.size(44.dp))
            Spacer(Modifier.height(4.dp))
        }
    } else {
        Spacer(Modifier.height(4.dp))
    }
    // P24.9: setup's title already says PIN or pattern; without the eyebrow the page fits without scrolling.
    // P27.2 (S21), P27.10 (B1): both pages' headers are laid out, the other one invisible and silent, so the header
    // takes the room of the taller one and the keys sit at the same y on "Choose" and "Once more", whatever the
    // wording, the font size or the extra lines of the first page.
    val eyebrow = secretEyebrow(purpose, pattern)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        for (page in listOf(false, true)) {
            val shown = page == confirming
            Column(
                Modifier.fillMaxWidth().then(if (shown) Modifier else Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (eyebrow != null) Eyebrow(eyebrow)
                Title(if (fresh) freshEntryTitle(page, pattern) else setupEntryTitle(purpose, page, pattern))
                if (fresh) {
                    if (!short) Body(freshEntryBody(page, pattern))
                } else if (!short) Body(setupEntryBody(purpose, page, pattern))
                if (!page) {
                    // P27.2 (S3): the decoy and duress pads are in the kind the unlock screen shows; why, under the title.
                    if (!allowOtherKind && !short) fixedKindReason(purpose, pattern)?.let { Body(it) }
                    chooseNotice?.let { NoticeCard(it, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                    if (flow.screenReaderOn && purpose.choosesKindHere()) {
                        // As the old kind page: the pattern pad cannot be used with a screen reader, so only the PIN pad is offered.
                        NoticeCard(
                            "A screen reader is on. The pattern pad cannot be used with a screen reader, so choose a PIN.",
                            tone = Tone.ERROR,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                    if (flow.screenReaderOn && pattern && !allowOtherKind) {
                        // P27.8: the decoy's or duress pattern, whose kind is fixed: what the skipped kind page said (P27.2 S3).
                        NoticeCard(
                            "A screen reader is on. The pattern pad cannot be used with a screen reader.",
                            tone = Tone.ERROR,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                }
            }
        }
    }
    // P24.3, P27.2 (F1): the repeat of a PIN goes on by itself in every flow once it is as long as the first, so it has no button.
    val continuesAt = if (confirming && pinPad != null) flow.repeatContinuesAt else null
    val refusedHint = refused && !confirming && !warned && !tooShort && (pinPad?.length ?: 0) == 0 && patternPad?.touching != true
    val hint = if (refusedHint) EntryHint(com.cairnlabs.core.protection.DecoySetupFlow.IN_USE, Tone.ERROR) else (if (fresh) ::freshEntryHint else ::entryHint)(
        flow.choice.mismatch,
        tooShort,
        confirming,
        pattern,
        if (warned) flow.choice.assessment else null,
        if (!confirming && pinPad != null) pinPad.assessment() else null,
    )
    // A fixed height, so the pad never moves when the hint changes. P27.10 (B2): the room is that of the tallest hint
    // ("Easy to guess" and its longest reason), laid out unseen on both pages, so neither a warning nor the repeat moves the keys.
    val hintLine: @Composable () -> Unit = { Box(Modifier.heightIn(min = 44.dp).fillMaxWidth().padding(top = 2.dp), contentAlignment = Alignment.TopCenter) {
        if (pattern && !confirming) PatternHintRoom()
        Column(Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(EASY_TO_GUESS, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            Text(longestWarningText(flow.choice.kind), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
        if (hint != null) {
            val scheme = MaterialTheme.colorScheme
            val color = if (emberUi()) {
                // Ember (Android): its status colours, as text only.
                val c = Ember.colors
                when (hint.tone) {
                    Tone.ERROR -> c.danger
                    Tone.WARN -> c.warning
                    Tone.OK -> c.success
                    else -> c.textSecondary
                }
            } else when (hint.tone) {
                Tone.ERROR -> scheme.error
                Tone.WARN -> scheme.tertiary
                Tone.OK -> LocalVaultAccents.current.ok
                else -> scheme.onSurfaceVariant
            }
            // Read out when it comes up under the drawn pattern; a PIN's changes at every key and is not.
            Column(
                modifier = if (warned) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(hint.line, style = MaterialTheme.typography.labelLarge, color = color, textAlign = TextAlign.Center)
                hint.why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center) }
            }
        }
    } }
    // P36.10: under the circles on the new look's PIN page, over the pad everywhere else.
    if (!fresh || pinPad == null) hintLine()
    val onPin: (com.cairnlabs.core.crypto.SecretBytes) -> Unit = { secret ->
        if (confirming) {
            flow.confirmed(secret)
            if (flow.choice.mismatch) pinPad?.showError = true
        } else {
            flow.entered(secret)
            // The warning was under the dots while it was typed: Continue means "use it" (P21.33).
            if (flow.choice.hasFirst && flow.choice.assessment?.warnings?.isNotEmpty() == true) flow.useAnyway()
        }
    }
    if (continuesAt != null && pinPad != null) {
        val submit by androidx.compose.runtime.rememberUpdatedState(onPin)
        // Read at each key: compared only at the first PIN's length or more (two keys in one frame), never shorter.
        LaunchedEffect(pinPad, continuesAt) {
            snapshotFlow { pinPad.length }.collect { typed -> if (repeatAutoSubmits(typed, continuesAt)) pinPad.submit(submit) }
        }
    }
    if (patternPad != null) {
        val pad = patternPad
        if (!confirming) {
            // Leaving the app takes the drawing off the pad, so it takes the choice too.
            DisposableEffect(flow, background) {
                val remove = background { if (flow.warned) flow.tryAnother() }
                onDispose { remove() }
            }
            // Back drops the choice: its drawing goes with it. A touch has cleared the pad itself.
            LaunchedEffect(warned) { if (!warned && !pad.touching) pad.clear() }
        }
        PatternPad(
            state = pad,
            onStart = {
                tooShort = false
                // Asked of the flow, not of this composition, which can be a frame behind the touch.
                if (!confirming && flow.warned) flow.tryAnother()
            },
            onPattern = { secret ->
                if (confirming) {
                    flow.confirmed(secret)
                    if (flow.choice.mismatch) pad.showError = true
                } else {
                    flow.entered(secret)
                }
            },
            onTooShort = { tooShort = true },
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(12.dp),
        )
    } else if (pinPad != null) {
        // P26.2 (L4): the same pad as unlock and the PIN check: ⌫ left, ✓ right; the ✓ is the Continue.
        // On the repeat the ✓ waits for the first PIN's length, so it never compares a shorter entry (P24.3).
        if (fresh) PinPad(state = pinPad, onPin = onPin, compact = true, okFrom = continuesAt ?: PinRules.MIN_DIGITS, choosing = !confirming, underDots = hintLine)
        else PinPad(state = pinPad, onPin = onPin, compact = setup, okFrom = continuesAt ?: PinRules.MIN_DIGITS)
    }
    Spacer(Modifier.height(8.dp))
    notice?.invoke()
    when {
        // Setup's repeat goes on by itself (P24.3): no button that could compare a shorter entry.
        pinPad != null && continuesAt != null -> Unit
        // The ✓ key (enabled from PinRules.MIN_DIGITS) is the Continue (P26.2); no button under the pad.
        pinPad != null -> Unit
        // Its place is kept while there is nothing to use, so nothing under the pad moves.
        !confirming -> Box(if (warned) Modifier else Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }) {
            PrimaryAction(USE_ANYWAY, { if (flow.warned) flow.useAnyway() }, enabled = warned)
        }
    }
    if (confirming) {
        QuietAction("Start over", flow::startOver)
    } else if (allowOtherKind && !(flow.screenReaderOn && purpose.choosesKindHere())) {
        // A decoy is set up in the kind the unlock screen shows (spec §2): no switch there.
        var timings by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            QuietAction(if (pattern) "Use a PIN instead" else "Use a pattern instead", { flow.choose(if (pattern) UnlockKind.PIN else UnlockKind.PATTERN) })
            // P27.2 (S13): what each is worth moved off the two big cards onto an (i) beside the link.
            if (purpose.choosesKindHere()) {
                VaultIconButton(onClick = { timings = true }) {
                    Icon(VaultIcons.Info, contentDescription = "How strong is each?")
                }
            }
        }
        if (timings) KindTimingsSheet { timings = false }
    }
    if (short) {
        Body(if (fresh) freshEntryBody(confirming, pattern) else setupEntryBody(purpose, confirming, pattern))
        if (!allowOtherKind && !confirming) fixedKindReason(purpose, pattern)?.let { Body(it) }
    }
}

/** What a pattern and a PIN are worth against a malware that tries them (the two lines the kind cards had). */
@Composable
private fun KindTimingsSheet(onDismiss: () -> Unit) {
    val sixDots = Assessment(UnlockKind.PATTERN, 6, true, emptySet(), PatternGrid.countPatterns(6))
    val eightDigits = Assessment(UnlockKind.PIN, 8, true, emptySet(), 100_000_000L)
    VaultSheet(onDismiss = onDismiss, title = "Pattern or PIN?") {
        Text("Pattern. Quick to draw. ${sixDots.worthText()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text("PIN. Stronger. ${eightDigits.worthText()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
    }
}

/** The room a pattern's longest hint needs at this width and text size, so the pad does not move when one comes up. */
@Composable
private fun PatternHintRoom() {
    for (warning in listOf(StrengthWarning.SHORT, StrengthWarning.STRAIGHT_LINES, StrengthWarning.COMMON_SHAPE)) {
        Column(Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(EASY_TO_GUESS, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            Text(warningText(warning, UnlockKind.PATTERN), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ShowPhrase(flow: SetupFlow, look: AppLook) {
    val words = flow.words ?: return
    val ember = emberUi()
    // Onboarding v3's spare-key page (P21.33). P36.10: Ember has the careful cat in place of the label over the title.
    if (!ember) Eyebrow(SpareKeyText.EYEBROW) else WordsCat(look)
    RecoveryWordsPanel(
        words = words,
        revealed = flow.wordsShown,
        onReveal = flow::showWords,
        secretName = if (flow.kind == UnlockKind.PATTERN) "pattern" else "PIN",
        saveFailed = flow.saveFailed,
        title = SpareKeyText.TITLE,
        body = if (ember) OnboardingText.wordsBody(if (flow.kind == UnlockKind.PATTERN) "pattern" else "PIN") else SpareKeyText.body(if (flow.kind == UnlockKind.PATTERN) "pattern" else "PIN"),
    )
    if (flow.step == SetupStep.CONFIRM_SKIP) SkipSpareKeySheet(if (flow.kind == UnlockKind.PATTERN) "pattern" else "PIN", onShow = flow::skipCancelled, onSkip = flow::skipConfirmed)
    flow.keepAsk?.let { ask -> KeepWordsSheet(ask, if (flow.kind == UnlockKind.PATTERN) "pattern" else "PIN", onRemove = flow::removeWords, onKeep = flow::keepWords, onDismiss = flow::dismissKeepAsk) }
}

/**
 * Under the words (Onboarding v3, P21.33): "I've written them down", then "Save as a file" and "Later" side by side.
 * Either way of saving asks next whether to keep them in the app ([KeepWordsSheet]); there is no separate "Don't
 * keep them" button. The two that say the owner has the words wait for Show (F27).
 */
@Composable
private fun PhraseActions(flow: SetupFlow) {
    val busy = flow.step == SetupStep.SAVING_FILE
    if (emberUi()) {
        ShowOrWroteDown(flow.wordsShown, busy, onReveal = flow::showWords, onWroteDown = flow::wroteDown)
    } else PrimaryAction(RecoveryWordsText.WROTE_DOWN, flow::wroteDown, icon = VaultIcons.Check, enabled = wroteDownEnabled(flow.wordsShown, busy))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TonalAction(if (busy) "Saving…" else RecoveryWordsText.SAVE_FILE, flow::saveAsFile, Modifier.weight(1f), enabled = !busy)
        QuietAction(SpareKeyText.LATER, flow::skip, Modifier.weight(1f), enabled = !busy)
    }
}

/** How long "Show the words", and "I've written them down" in its place, wait after they come up. */
internal const val WROTE_DOWN_WAIT_MS = 700L

/** "Skip your spare key?" (Onboarding v3; plan G5): showing the words again is the filled answer. */
@Composable
private fun SkipSpareKeySheet(secretName: String, onShow: () -> Unit, onSkip: () -> Unit) {
    VaultSheet(onDismiss = onShow, title = SpareKeyText.SKIP_TITLE) {
        Text(SpareKeyText.skipBody(secretName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        PrimaryAction(SpareKeyText.SKIP_SHOW, onShow)
        QuietAction(SpareKeyText.SKIP_CONFIRM, onSkip, Modifier.fillMaxWidth())
    }
}

/**
 * After "I've written them down" or a saved file (P21.33): remove the words from this phone, or keep them in the app.
 * Closing it goes back to the words.
 */
@Composable
internal fun KeepWordsSheet(
    ask: KeepAsk,
    secretName: String,
    onRemove: () -> Unit,
    onKeep: () -> Unit,
    onDismiss: () -> Unit,
    /** Where the kept words are seen again; the decoy says its own Vault tab (P28.5). */
    keepDetail: String = SpareKeyText.keepDetail(secretName),
) {
    VaultSheet(onDismiss = onDismiss) {
        IconTile(if (ask == KeepAsk.FILE) VaultIcons.Description else VaultIcons.Check, Tone.INFO, size = 48.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            if (ask == KeepAsk.FILE) SpareKeyText.KEEP_TITLE_FILE else SpareKeyText.KEEP_TITLE_PAPER,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (ask == KeepAsk.FILE) SpareKeyText.keepBodyFile(secretName) else SpareKeyText.keepBodyPaper(secretName),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        KeepOption(VaultIcons.VisibilityOff, SpareKeyText.REMOVE, SpareKeyText.REMOVE_DETAIL, onRemove)
        Spacer(Modifier.height(10.dp))
        KeepOption(VaultIcons.Visibility, SpareKeyText.KEEP, keepDetail, onKeep)
        Spacer(Modifier.height(12.dp))
        Text(
            SpareKeyText.CANT_UNDO,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** One answer of [KeepWordsSheet], as the board's option rows: a tinted tile, what it does, why. */
@Composable
private fun KeepOption(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    if (emberUi()) {
        EmberChoiceCard(icon, title, detail, Modifier, chevron = false, onClick = onClick)
        return
    }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().pressScale(),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, Tone.INFO, size = 40.dp)
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Ember's choice row (Android), for the kind cards and the keep-or-remove answers: one grouped row on its own, a tinted
 * tile, the title, the whole line under it (never cut), and a chevron where it opens the next step.
 */
@Composable
private fun EmberChoiceCard(icon: ImageVector, title: String, detail: String, modifier: Modifier, chevron: Boolean, onClick: () -> Unit) {
    val c = Ember.colors
    Row(
        modifier
            .fillMaxWidth()
            .background(c.surface2, EmberShapes.Md)
            .emberClickable(EmberShapes.Md, 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EmberTile(icon, c.tints.coral, size = 40.dp)
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.listTitle, color = c.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(detail, style = Ember.type.meta, color = c.textSecondary)
        }
        if (chevron) {
            Spacer(Modifier.size(12.dp))
            EmberChevron()
        }
    }
}

/** The title over the word slots: small, so that the slots, the keypad and the buttons fit one screen (F26). */
@Composable
internal fun EntryTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { heading() },
    )
}

/** A line under [EntryTitle]. */
@Composable
internal fun EntryBody(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}

/**
 * Twelve numbered slots filled from [PhraseKeypad] (P5.2), for confirming a
 * new phrase and for typing one in to reset or repair (P5.3). The words are
 * the wordlist's own strings and are cleared when the screen leaves.
 */
@Composable
internal fun TwelveWordEntry(
    wrong: Set<Int>,
    submitLabel: String,
    onSubmit: (List<String>) -> Unit,
    secondary: @Composable () -> Unit = {},
    /** Cancel, beside the submit button so that both fit under the keypad (F26). Null: no Cancel. */
    onCancel: (() -> Unit)? = null,
    /** Not null after words that were refused (not a phrase, or not this vault's): the slots shake once (P21.4). */
    shakeOn: Any? = null,
    /**
     * True while the words are being checked (F28): the submit button reads "Checking…" and is off, and key and slot
     * taps do nothing, so the words checked are the words on screen. No new motion.
     */
    busy: Boolean = false,
) {
    val shake = rememberShake()
    LaunchedEffect(shakeOn) { if (shakeOn != null) shake.shake() }
    val entered = remember { mutableStateListOf<String?>().apply { repeat(RecoveryPhrase.WORD_COUNT) { add(null) } } }
    var current by remember { mutableIntStateOf(0) }
    val entry = remember { PhraseEntry() }
    DisposableEffect(Unit) {
        onDispose {
            // The typed words and letters leave with the screen.
            for (i in entered.indices) entered[i] = null
            entry.clear()
        }
    }
    Box(shake.modifier) { WordGrid(count = RecoveryPhrase.WORD_COUNT) { i, cellModifier ->
        val selected = i == current
        val isWrong = i in wrong
        // Ember (Android): the slot being filled is ringed, and its letters set, in the text colour; coral is not a state.
        val mark = if (emberUi()) Ember.colors.textPrimary else MaterialTheme.colorScheme.primary
        val borderColor by animateColorAsState(
            when {
                selected -> mark
                isWrong -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outlineVariant
            },
            VaultMotion.fadeIn(),
            label = "slot border",
        )
        val borderWidth by animateDpAsState(if (selected) 2.dp else 1.dp, VaultMotion.snappy(), label = "slot width")
        Row(
            cellModifier
                .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.medium)
                .border(borderWidth, borderColor, MaterialTheme.shapes.medium)
                .clickable(role = Role.Button) { if (!busy) { current = i; entry.clear() } }
                .padding(vertical = 6.dp, horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${i + 1}", modifier = if (emberUi()) Modifier.widthIn(min = 24.dp) else Modifier.width(34.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // P27.3: what is being typed shows in the highlighted slot, with a caret; an empty one says what to do.
            val typedNow = if (selected) entry.typed else ""
            val word = entered[i]
            when {
                typedNow.isNotEmpty() -> SlotText(typedNow + "▏", MaterialTheme.typography.titleMedium, mark)
                word != null -> SlotText(word, MaterialTheme.typography.titleMedium)
                selected -> SlotText("Type the word", MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } }
    // Compact (FEEDBACK 2026-11-17: the screen scrolled): slots, keys and gaps are tight so the
    // twelve slots, the keypad and the buttons fit on one phone screen.
    Spacer(Modifier.height(6.dp))
    PhraseKeypad(entry, onWord = { word ->
        entered[current] = word
        // On to the next empty slot, if any.
        val next = (1..RecoveryPhrase.WORD_COUNT).map { (current + it) % RecoveryPhrase.WORD_COUNT }.firstOrNull { entered[it] == null }
        if (next != null) current = next
    }, modifier = Modifier.widthIn(max = 480.dp), acceptsInput = !busy)
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onCancel != null) QuietAction("Cancel", onCancel)
        PrimaryAction(
            if (busy) "Checking…" else submitLabel,
            { if (!busy) onSubmit(entered.map { it!! }) },
            Modifier.weight(1f),
            enabled = !busy && entered.all { it != null },
        )
    }
    secondary()
}

/** One line in a word's slot. P36.12: in the new look it is set smaller where it would be cut (a narrow phone, large text). */
@Composable
internal fun SlotText(text: String, style: TextStyle, color: Color = Color.Unspecified) {
    if (!emberUi()) {
        Text(text, style = style, color = color, maxLines = 1)
        return
    }
    val sizes = remember(style.fontSize) { TextAutoSize.StepBased(minFontSize = 6.5.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp) }
    Text(text, style = style, color = color, maxLines = 1, softWrap = false, autoSize = sizes)
}

@Composable
internal fun WordGrid(count: Int, cell: @Composable (index: Int, modifier: Modifier) -> Unit) {
    // Two columns, numbered down the first column then the second, as on paper.
    val rows = (count + 1) / 2
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in 0 until 2) {
                    val i = c * rows + r
                    if (i < count) cell(i, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Long work (Argon2id, saving, re-sealing): the expressive loading indicator. */
@Composable
internal fun Creating(title: String = CREATING_TITLE, body: String = TAKES_A_FEW_SECONDS) {
    Spacer(Modifier.height(96.dp))
    BusyIndicator(Modifier.size(72.dp))
    Spacer(Modifier.height(28.dp))
    Title(title)
    Body(body)
}

@Composable
private fun Failed(flow: SetupFlow) {
    Spacer(Modifier.height(40.dp))
    HeroIcon(VaultIcons.Error, tone = Tone.ERROR)
    Spacer(Modifier.height(24.dp))
    Title(SETUP_FAILED_TITLE)
    Body(setupFailedText(flow.error))
    Spacer(Modifier.height(20.dp))
    PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
}

/** The setup steps that show the 12 words: nothing arrives there (DESIGN principle 3, P21.8b). */
internal fun setupWordsOnScreen(step: SetupStep): Boolean =
    step == SetupStep.SHOW_PHRASE || step == SetupStep.SAVING_FILE || step == SetupStep.CONFIRM_SKIP
