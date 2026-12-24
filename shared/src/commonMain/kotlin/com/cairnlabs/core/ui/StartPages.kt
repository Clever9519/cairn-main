package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.pro.ProPrice
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.protection.CameraWhileLockedControl
import com.cairnlabs.core.protection.LockedShortcut
import com.cairnlabs.core.protection.ShortcutPinFlow
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.onboarding.WebColors
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** P36.10: the pages between the first camera and Photos, once the vault exists. */
internal enum class StartStep { PROOF, SHORTCUT, PRICE }

/** What the first camera put into the vault, and whether the phone's own camera app took it. [count]: a scan saved as photos is one a page. */
internal class FirstShot(val item: ItemV2, val byPhoneCamera: Boolean, val count: Int = 1) {
    val kind: String
        get() = when (item.mediaType) {
            ItemV2.MEDIA_PHOTO -> "photo"
            ItemV2.MEDIA_VIDEO -> "video"
            else -> "scan"
        }
}

/**
 * Where the pages after the first camera are (P36.10). Memory only, never saved state: a lock clears it with the rest
 * of [com.cairnlabs.core.HomeNav], and then they are over for good, so nobody is asked twice. The proof needs something
 * to show, so Skip leaves it out.
 */
internal class StartPages(val shot: FirstShot?, shortcut: Boolean, price: Boolean, val openAfter: Boolean = false) {
    val steps: List<StartStep> = buildList {
        if (shot != null) add(StartStep.PROOF)
        if (shortcut) add(StartStep.SHORTCUT)
        if (price) add(StartStep.PRICE)
    }
    private var at by mutableIntStateOf(0)

    /** The page showing; null once they are over. */
    val step: StartStep? get() = steps.getOrNull(at)

    fun next() {
        if (at < steps.size) at++
    }

    /** The page before; false on the first, where Back leaves for Photos. */
    fun back(): Boolean {
        if (at == 0) return false
        at--
        return true
    }
}

internal object StartText {
    const val CONTINUE = "Continue"

    fun saved(kind: String, count: Int = 1) = "$kind${if (count == 1) "" else "s"} encrypted in your vault"
    fun inApp(name: String) = "In $name"
    const val IN_GALLERY = "Copies in your gallery"

    /** The phone's own camera app may keep one, which the app cannot know (THREAT_MODEL T1). */
    const val BY_PHONE_CAMERA = "Your phone's camera app took this one. Some camera apps keep their own copy, so check your gallery."

    const val SHORTCUT_TITLE = "Keep it one tap away"
    const val SHORTCUT_BODY = "Put the private camera on your home screen. It opens for a photo, video or scan, without unlocking your vault."
    val SHORTCUT_TICKS = listOf("Goes straight into your vault", "Never shows in your gallery", "Your vault stays locked")
    const val ADD = "Add Camera to home screen"
    const val NOT_NOW = "Not now"
    const val TRY_AGAIN = "Try again"
    const val ADDED = "Added to your home screen"
    const val NOT_ADDED = "Not on your home screen yet. You can add it any time in the Vault tab."
    const val CANT_ADD = "This home screen doesn't let apps add icons. Touch and hold the app's icon to look for Camera there instead."

    /** Pro's part in it, for as long as the trial says so. */
    fun shortcutNote(status: ProStatus?): String? = (status as? ProStatus.Trial)?.let { "Free for ${trialDays(it.msLeft)}, then part of Pro" }

    fun priceTitle(status: ProStatus?): String =
        if (status is ProStatus.Trial) "Everything is free for ${trialDays(status.msLeft)}" else "Stay free, or get Pro"

    fun priceBody(status: ProStatus?): String =
        if (status is ProStatus.Trial) "Then choose. Pay once, or stay free." else "Pay once, or stay free. You can choose later."

    const val NEVER_LOCKED_AWAY = "Nothing you save is ever locked away, even if you never pay."
    /** Not a word that could be buying: the page shows a price, and this button never costs anything. */
    const val CONTINUE_FREE = "Continue for free"
    fun noCard(status: ProStatus?): String? = if (status is ProStatus.Trial) "No card. Nothing is charged when it ends." else null

    /** Google Play's own price, or none: never a price of ours. */
    fun price(price: ProPrice?): String =
        if (price is ProPrice.Known) "Pro is optional: ${price.text} once, no subscription." else "Pro is optional: one payment, no subscription."
}

/** How the shortcut page stands. */
internal enum class ShortcutState { OFFER, ASKING, ADDED, NOT_ADDED, CANT }

/** [pinned]: it is on the home screen now. [ended]: the launcher's question came to an end. */
internal fun shortcutState(supported: Boolean, pinned: Boolean, asking: Boolean, ended: Boolean): ShortcutState = when {
    pinned -> ShortcutState.ADDED
    !supported -> ShortcutState.CANT
    asking -> ShortcutState.ASKING
    ended -> ShortcutState.NOT_ADDED
    else -> ShortcutState.OFFER
}

/** Loads a picture of an item from the vault into memory; the answer lets go of it and wipes it. */
internal typealias PictureOf = (ItemV2, (ImageBitmap?) -> Unit) -> () -> Unit

/** The pages after the first camera (P36.10): the proof, the Camera shortcut, the price. [onDone] goes to Photos. */
@Composable
internal fun StartPagesScreen(
    pages: StartPages,
    look: AppLook,
    notice: String?,
    onDismissNotice: () -> Unit,
    shortcut: CameraWhileLockedControl?,
    pictureOf: PictureOf,
    onLightGround: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    if (!emberUi()) return
    val step = pages.step
    LaunchedEffect(step) { if (step == null) onDone() }
    DisposableEffect(step) {
        // The proof's page is orange in both themes, so the phone's own icons over it are dark.
        onLightGround(step == StartStep.PROOF)
        onDispose { onLightGround(false) }
    }
    val next = {
        onDismissNotice()
        pages.next()
    }
    val said: @Composable () -> Unit = {
        notice?.let {
            NoticeCard(it, onDismiss = onDismissNotice, modifier = Modifier.padding(bottom = 16.dp).background(Ember.colors.surface1, EmberShapes.Md))
        }
    }
    key(step) {
        when (step) {
            StartStep.PROOF -> pages.shot?.let { ProofPage(it, look, said, pictureOf, next) }
            StartStep.SHORTCUT -> shortcut?.let { ShortcutPage(it, look, said, next) }
            StartStep.PRICE -> PricePage(look, said, next)
            null -> Unit
        }
    }
}

/* ---- The proof ---- */

private const val PICTURE_WAIT_MS = 1_200L
private const val FLIGHT_MS = 700

/**
 * The photo just taken, shown out of the vault, and how many copies the gallery has. The picture is decrypted into
 * memory only and is wiped when the page goes or the vault locks.
 */
@Composable
private fun ProofPage(shot: FirstShot, look: AppLook, said: @Composable () -> Unit, pictureOf: PictureOf, onNext: () -> Unit) {
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var tried by remember { mutableStateOf(false) }
    DisposableEffect(shot) {
        val letGo = pictureOf(shot.item) {
            picture = it
            tried = true
        }
        onDispose {
            picture = null
            letGo()
        }
    }
    val calm = emberCalm()
    val flight = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(tried) {
        if (!tried) delay(PICTURE_WAIT_MS)
        flight.animateTo(1f, EmberMotion.ease(FLIGHT_MS))
    }
    val landed = flight.value > 0.85f
    Box(Modifier.fillMaxSize().background(Brand.Gradient)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val tight = maxHeight < 700.dp
            StepColumn(
                centerVertically = maxHeight >= 900.dp,
                actions = { GroundAction(StartText.CONTINUE, onNext, fill = SolidColor(WebColors.night), content = WebColors.cream) },
            ) {
                said()
                Column(
                    Modifier.fillMaxWidth().clearAndSetSemantics {
                        contentDescription = "${shot.count} " + StartText.saved(shot.kind, shot.count)
                        heading()
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Drawn once the photo has landed, so its one jump is for that.
                    Box(Modifier.size(if (tight) 88.dp else 124.dp)) {
                        if (look.showCat && landed) Cat(CatPose.Mood(CatMood.SAVED), Modifier.fillMaxSize())
                    }
                    CappedText(1.3f) {
                        Text(
                            if (landed) "${shot.count}" else "0",
                            style = Ember.type.headline.copy(fontSize = if (tight) 48.sp else 64.sp, lineHeight = if (tight) 52.sp else 68.sp, fontWeight = FontWeight.Black),
                            color = Brand.OnEmber,
                        )
                    }
                    Text(StartText.saved(shot.kind, shot.count), style = Ember.type.listTitle.copy(fontWeight = FontWeight.Bold), color = Brand.OnEmber, textAlign = TextAlign.Center)
                }
                Column(Modifier.padding(top = if (tight) 12.dp else 20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.fillMaxWidth().background(WebColors.night, EmberShapes.Lg).padding(12.dp)) {
                        CountRow(StartText.inApp(look.name), if (landed) "${shot.count}" else "0", Brand.GradientEnd, Modifier.padding(horizontal = 4.dp).padding(bottom = 10.dp))
                        Box(Modifier.fillMaxWidth().aspectRatio(if (tight) 2.2f else 16f / 9f)) {
                            Box(
                                Modifier.fillMaxSize()
                                    .graphicsLayer {
                                        val left = 1f - flight.value
                                        translationY = -left * 200.dp.toPx()
                                        rotationZ = -5f * left
                                        alpha = (flight.value * 3f).coerceAtMost(1f)
                                    }
                                    .clip(EmberShapes.Md)
                                    .background(WebColors.night3),
                                contentAlignment = Alignment.Center,
                            ) {
                                val shown = picture
                                if (shown != null) {
                                    Image(shown, contentDescription = "The ${shot.kind} you just took", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                } else {
                                    Icon(VaultIcons.Encrypted, contentDescription = null, tint = WebColors.sand, modifier = Modifier.size(36.dp))
                                }
                            }
                            Box(
                                Modifier.align(Alignment.BottomEnd).padding(10.dp).size(36.dp).background(WebColors.night.copy(alpha = 0.85f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Icon(VaultIcons.LockFilled, contentDescription = null, tint = Brand.GradientEnd, modifier = Modifier.size(18.dp)) }
                        }
                    }
                    Box(Modifier.fillMaxWidth().background(WebColors.night, EmberShapes.Lg).padding(horizontal = 16.dp, vertical = 14.dp)) {
                        if (shot.byPhoneCamera) Text(StartText.BY_PHONE_CAMERA, style = Ember.type.meta, color = WebColors.cream)
                        else CountRow(StartText.IN_GALLERY, "0", WebColors.cream)
                    }
                }
                Spacer(Modifier.height(BEFORE_ACTIONS))
            }
        }
    }
}

@Composable
private fun CountRow(text: String, count: String, countColor: Color, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Ember.type.rowTitle.copy(fontWeight = FontWeight.Bold), color = WebColors.cream, modifier = Modifier.weight(1f))
        Text(count, style = Ember.type.screenTitle.copy(fontWeight = FontWeight.ExtraBold), color = countColor)
    }
}

/* ---- The Camera shortcut ---- */

/**
 * "Keep it one tap away": the same shortcut, and the same question from the launcher, as Get started and Vault
 * settings. No grace is taken for the question: if the phone counts it as leaving the app, the vault locks.
 */
@Composable
private fun ShortcutPage(control: CameraWhileLockedControl, look: AppLook, said: @Composable () -> Unit, onNext: () -> Unit) {
    val pins = remember(control) { ShortcutPinFlow(control) }
    PinAnswerWatch(pins)
    val supported = remember(control) { control.pinSupported() }
    // An old Scan icon opens the same camera (as in Get started).
    val pinned = remember(control, pins.added) { control.pinned().any { it != LockedShortcut.RECORD } }
    val state = shortcutState(supported, pinned, asking = pins.asking != null, ended = pins.added != null)
    val add = { pins.start(listOf(LockedShortcut.CAPTURE)) }
    val status = LocalPro.current?.let { proView().status }
    PageOnCanvas(
        said,
        actions = {
            when (state) {
                ShortcutState.OFFER, ShortcutState.ASKING -> PrimaryAction(StartText.ADD, add, enabled = state == ShortcutState.OFFER)
                else -> PrimaryAction(StartText.CONTINUE, onNext)
            }
            // The place is kept, so the main button does not move under a finger.
            Box(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp)) {
                when (state) {
                    ShortcutState.OFFER, ShortcutState.ASKING -> QuietAction(StartText.NOT_NOW, onNext, Modifier.fillMaxWidth())
                    ShortcutState.NOT_ADDED -> QuietAction(StartText.TRY_AGAIN, add, Modifier.fillMaxWidth())
                    ShortcutState.ADDED, ShortcutState.CANT -> Unit
                }
            }
        },
    ) { tight ->
        HomeScreenPicture(look, added = state == ShortcutState.ADDED)
        PageHeading(StartText.SHORTCUT_TITLE, tight, Modifier.padding(top = if (tight) 16.dp else 24.dp))
        Text(StartText.SHORTCUT_BODY, style = Ember.type.body, color = Ember.colors.textSecondary, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        InfoRows(StartText.SHORTCUT_TICKS.map { InfoRow(VaultIcons.Check, it, "") }, Modifier.padding(top = 16.dp), gap = 10.dp)
        val line = when (state) {
            ShortcutState.ADDED -> StartText.ADDED
            ShortcutState.NOT_ADDED -> StartText.NOT_ADDED
            ShortcutState.CANT -> StartText.CANT_ADD
            ShortcutState.OFFER, ShortcutState.ASKING -> StartText.shortcutNote(status)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp).heightIn(min = 40.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state == ShortcutState.ADDED) Icon(VaultIcons.CheckCircleFilled, contentDescription = null, tint = Ember.colors.success, modifier = Modifier.size(22.dp))
            line?.let { Text(it, style = Ember.type.meta, color = if (state == ShortcutState.OFFER) Ember.colors.textSecondary else Ember.colors.textPrimary) }
        }
    }
}

private class DrawnApp(val name: String, val color: Color)

private val DRAWN_APPS = listOf(
    DrawnApp("Phone", Color(0xFF3D4A5C)), DrawnApp("Messages", Color(0xFF4C5A45)), DrawnApp("Music", Color(0xFF5A4A5C)),
    DrawnApp("Maps", Color(0xFF5C5340)), DrawnApp("Mail", Color(0xFF40565C)),
)

/** A home screen with the Camera icon on it. The page's words say what it is, so it is not read out. */
@Composable
private fun HomeScreenPicture(look: AppLook, added: Boolean) {
    val c = Ember.colors
    val calm = emberCalm()
    val scope = rememberCoroutineScope()
    val pop = remember { Animatable(1f) }
    LaunchedEffect(added) {
        if (added && !calm) scope.launch {
            pop.snapTo(0.6f)
            pop.animateTo(1f, EmberMotion.springMenu())
        }
    }
    Box(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
        Column(
            Modifier.fillMaxWidth().padding(top = 40.dp).background(c.surface2, RoundedCornerShape(28.dp)).padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            for (row in 0 until 2) Row {
                for (n in row * 3 until row * 3 + 3) {
                    val app = DRAWN_APPS.getOrNull(n)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (app != null) {
                            Box(Modifier.padding(5.dp).size(52.dp).background(app.color, EmberShapes.Md))
                        } else {
                            Box(
                                Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                                    .border(2.dp, c.coral, RoundedCornerShape(20.dp)).padding(5.dp).size(52.dp).background(Brand.Gradient, EmberShapes.Md),
                                contentAlignment = Alignment.Center,
                            ) { Icon(VaultIcons.PhotoCamera, contentDescription = null, tint = Brand.OnEmber, modifier = Modifier.size(28.dp)) }
                        }
                        CappedText(1.3f) {
                            Text(
                                app?.name ?: LockedShortcut.CAPTURE.label,
                                style = Ember.type.caption.copy(fontWeight = if (app == null) FontWeight.Bold else FontWeight.Normal),
                                color = if (app == null) c.textPrimary else c.textSecondary,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
        if (look.showCat) Cat(CatPose.Mood(CatMood.SAY_CHEESE), Modifier.align(Alignment.TopEnd).padding(end = 16.dp).size(64.dp))
    }
}

/* ---- The price ---- */

/**
 * "Everything is free for 7 days". Google Play is asked for the price only here: the page exists only over an open
 * vault, it connects as it comes and lets go as it leaves (rule 3). Nothing is bought here.
 */
@Composable
private fun PricePage(look: AppLook, said: @Composable () -> Unit, onNext: () -> Unit) {
    val pro = LocalPro.current
    DisposableEffect(pro) {
        pro?.open()
        onDispose { pro?.close() }
    }
    val c = Ember.colors
    val status = proView().status
    PageOnCanvas(
        said,
        actions = {
            PrimaryAction(StartText.CONTINUE_FREE, onNext)
            Box(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
                StartText.noCard(status)?.let { Text(it, style = Ember.type.help, color = c.textSecondary, textAlign = TextAlign.Center) }
            }
        },
    ) { tight ->
        PriceHero(StartText.priceTitle(status), StartText.priceBody(status), if (look.showCat) CatPose.Mood(CatMood.HELLO) else null, tight)
        ProTable(PRO_TABLE, highlight = null)
        // Small and said as a choice: a large price over the button read as a bill (Owner, 2026-12-23).
        Text(StartText.price(pro?.price), style = Ember.type.help, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        Text(StartText.NEVER_LOCKED_AWAY, style = Ember.type.help.copy(lineBreak = LineBreak.Heading), color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

/** Between a page and its buttons where they scroll with it. */
private val BEFORE_ACTIONS = 16.dp

/** A start page on the app's own canvas: today's one-step column, clear of the bars, in the middle of a tall window. */
@Composable
private fun PageOnCanvas(said: @Composable () -> Unit, actions: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.(tight: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Ember.colors.bg).safeDrawingPadding()) {
        val tight = maxHeight < 700.dp
        StepColumn(centerVertically = maxHeight >= 900.dp, actions = actions) {
            said()
            content(tight)
            Spacer(Modifier.height(BEFORE_ACTIONS))
        }
    }
}
