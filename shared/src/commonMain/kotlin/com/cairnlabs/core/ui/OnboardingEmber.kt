package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.onboarding.LocalOnboardingImages
import com.cairnlabs.core.ui.onboarding.OnbImage
import com.cairnlabs.core.ui.onboarding.WebColors
import com.cairnlabs.core.ui.onboarding.WebIcons
import com.cairnlabs.core.ui.onboarding.picture
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.unlock.Assessment
import com.cairnlabs.core.unlock.PatternRules
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.StrengthWarning
import kotlinx.coroutines.delay

/*
 * P36.10: first-run setup in the new look, up to the vault: six pages that explain, then the PIN and the words'
 * wording. The pages after the vault exists are in StartPages.kt. Everything the pages say about safety is held to
 * docs/THREAT_MODEL.md (OnboardingTextTest).
 */

/** One line of an explaining page: a picture of it, what it is, and in a few words why it matters. */
internal class InfoRow(val icon: ImageVector, val title: String, val line: String, val pro: Boolean = false)

/** One explaining page. Its picture is drawn by its place ([OnboardingPicture]). */
internal class OnboardingPage(val title: String, val body: String? = null, val rows: List<InfoRow> = emptyList())

internal object OnboardingText {
    const val CONTINUE = "Continue"
    const val CREATE = "Create my vault"
    const val SKIP = "Skip"
    const val RESTORE = "I already have a backup"
    const val HOW = "How it works in detail"
    const val HOW_CLOSE = "Close"

    /** Under the rows of the backup page. */
    const val LOSE_BOTH = "Lose both your PIN and your words, and nobody can open the vault. Not even us."

    const val ONLY_YOU = "Only you know it. Copied files cannot be opened by guessing"

    fun wordsBody(secretName: String) =
        "You need them if you forget your $secretName, or to open a backup on a new phone. Made on this phone, and we never see them."

    val KINDS = listOf("Photos", "Videos", "Doc scans", "Files", "Recordings", "Notes")

    const val YOU_SEE = "What you see"
    const val IS_STORED = "What is stored"
    const val YOUR_PIN = "Your PIN"
    const val DECOY_PIN = "Decoy PIN"
    /** Under the rows of the Smart search page. */
    const val SMART_CHOICE = "Your choice: it stays off until you switch it on."
    const val SEARCHED = "beach"

    val BACKUP_PATH = listOf("Encrypted here", "Folder or Google Drive", "New phone")
}

/** The six pages, in order. The app's name is changed for the disguise's by [onboardingPages]. */
internal val ONBOARDING_PAGES = listOf(
    OnboardingPage(
        "An encrypted vault with its own camera",
        // Only the vault's own camera: the phone's camera app may keep a copy of its own (THREAT_MODEL T1).
        "Keep private photos, videos, documents, recordings and notes in one locked place, on your phone. " +
            "What its camera takes never goes to your gallery.",
    ),
    OnboardingPage(
        "Encrypted the moment you save it",
        rows = listOf(
            InfoRow(WebIcons.Padlock, "XChaCha20-Poly1305, 256-bit", "On every item, preview and name"),
            // Not "your key needs both": the 12 words open it without either.
            InfoRow(WebIcons.Chip, "Argon2id and Android Keystore", "Your PIN works only together with this phone"),
            InfoRow(WebIcons.Code, "libsodium", "Open-source and widely reviewed. No home-made crypto"),
        ),
    ),
    OnboardingPage(
        "Even we can't open it",
        rows = listOf(
            InfoRow(WebIcons.NoAccount, "No account", "No email, no phone number"),
            InfoRow(WebIcons.NoServer, "No servers of ours", "There is nowhere for us to keep a copy"),
            InfoRow(VaultIcons.VisibilityOff, "No ads, no tracking", "We collect nothing about you or how you use it"),
            InfoRow(WebIcons.Plane, "Works in flight mode", "Goes online only for Google Drive, Google Play and the Smart search downloads"),
        ),
    ),
    OnboardingPage(
        "Forced to open it? Use the other PIN",
        rows = listOf(
            InfoRow(WebIcons.Decoy, "Decoy vault", "A second PIN opens an everyday vault", pro = true),
            InfoRow(WebIcons.Bolt, "Duress PIN", "Opens the decoy and erases the real one on this phone", pro = true),
            InfoRow(WebIcons.Mask, DISGUISE_ROW, "Its icon and name look like Notes, Tools or Files", pro = true),
            InfoRow(WebIcons.Intruder, "Intruder photo", "Can take a photo after wrong tries", pro = true),
        ),
    ),
    OnboardingPage(
        "Find anything in your vault",
        "Smart search reads your things on this phone. Nothing is sent.",
        rows = listOf(
            InfoRow(VaultIcons.Image, "What's in a photo", "Beach, dog, food or a face"),
            InfoRow(VaultIcons.Description, "Words in photos and PDFs", "A receipt, a sign or an ID card"),
            InfoRow(VaultIcons.Mic, "What was said in a recording", "Turned into text you can search"),
        ),
    ),
    OnboardingPage(
        "Lose your phone, not your photos",
        "Turn on backup, to a folder or your Google Drive. It is encrypted before it leaves your phone, and Google cannot open it.",
        rows = listOf(InfoRow(VaultIcons.Key, "12 recovery words", "For when you forget your PIN, or open your backup on a new phone")),
    ),
)

private const val DISGUISE_ROW = "Disguise"
internal const val SMART_ONBOARDING_PAGE = 4
internal const val BACKUP_ONBOARDING_PAGE = 5

/** The pages under [look]: its name, and under a disguise nothing that says there is one (setup after an erase). */
internal fun onboardingPages(look: AppLook): List<OnboardingPage> = ONBOARDING_PAGES.map { page ->
    OnboardingPage(
        valueBody(page.title, look),
        page.body?.let { valueBody(it, look) },
        page.rows.filter { look.showCat || it.title != DISGUISE_ROW },
    )
}

/** "How it works in detail": the three rows of page 2, in whole sentences. */
internal val HOW_DETAILS = listOf(
    InfoRow(WebIcons.Padlock, "XChaCha20-Poly1305, 256-bit", "This is the lock on what you save. Every item, every preview and every name is encrypted with it, using a 256-bit key."),
    InfoRow(
        WebIcons.Chip, "Argon2id and Android Keystore",
        "Your PIN works only together with a key held in this phone's secure hardware. Copied files cannot be opened by " +
            "guessing PINs on a computer. Without this phone, only your 12 recovery words open them.",
    ),
    InfoRow(WebIcons.Code, "libsodium", "The encryption comes from libsodium. It is open-source and widely reviewed. There is no home-made crypto."),
)

/** Under "Create my vault": what it costs. No price (rule 3), and no trial that is already used up on this phone. */
internal fun onboardingPriceLine(status: ProStatus?, trialUsedUp: Boolean): String = when {
    status is ProStatus.Pro -> PRO_OWNED
    status is ProStatus.Trial -> "Free for ${trialDays(status.msLeft)}, no card. Then stay free or pay once. No subscription."
    trialUsedUp || status is ProStatus.Pending -> "Stay free, or pay once for Pro. No subscription."
    else -> "Free for 7 days, no card. Then stay free or pay once. No subscription."
}

/** What the button of page [page] says; the last one starts the PIN. */
internal fun onboardingPrimary(page: Int): String = if (page >= ONBOARDING_PAGES.lastIndex) OnboardingText.CREATE else OnboardingText.CONTINUE

/* ---- The PIN page's words ---- */

internal fun freshEntryTitle(confirming: Boolean, pattern: Boolean): String =
    if (confirming) "Once more" else "Choose your ${if (pattern) "pattern" else "PIN"}"

internal fun freshEntryBody(confirming: Boolean, pattern: Boolean): String =
    (if (pattern && !confirming) "Connect at least ${PatternRules.MIN_DOTS} dots. " else "") +
        OnboardingText.ONLY_YOU + (if (pattern) " patterns" else " PINs") + " on a computer."

/**
 * The line under the circles: how long it may be, then how strong it is so far. What [entryHint] warns about it still
 * warns about, in the same words; only a PIN with nothing wrong is told more kindly that it can grow.
 */
internal fun freshEntryHint(mismatch: Boolean, tooShort: Boolean, confirming: Boolean, pattern: Boolean, drawn: Assessment?, typed: Assessment?): EntryHint? {
    val today = entryHint(mismatch, tooShort, confirming, pattern, drawn, typed)
    if (mismatch || tooShort) return today
    if (confirming) return EntryHint(if (pattern) "Draw the same pattern again" else "Enter the same PIN again", Tone.NEUTRAL)
    if (pattern) return today
    val length = typed?.length ?: 0
    return when {
        length < PinRules.MIN_DIGITS -> EntryHint("${PinRules.MIN_DIGITS} to ${PinRules.MAX_DIGITS} digits. Longer is safer.", Tone.NEUTRAL)
        (typed!!.warnings - StrengthWarning.SHORT).isNotEmpty() -> today
        StrengthWarning.SHORT in typed.warnings -> EntryHint("${PinRules.MIN_DIGITS} is enough. Add more to make it stronger.", Tone.NEUTRAL)
        length >= PinRules.MAX_DIGITS -> EntryHint("Strong. This is the longest.", Tone.OK)
        length >= STRONG_DIGITS -> EntryHint("Strong. You can still add more.", Tone.OK)
        else -> EntryHint("Good. You can still add more.", Tone.OK)
    }
}

/** The careful cat over the 12 words: only in the app's own look, and only where the words still fit under it. */
@Composable
internal fun WordsCat(look: AppLook) {
    val tall = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } >= WORDS_CAT_FROM
    if (look.showCat && tall) Cat(CatPose.Mood(CatMood.CAREFUL), Modifier.padding(bottom = 6.dp).size(64.dp))
}

private val WORDS_CAT_FROM = 780.dp

/* ---- The six pages ---- */

/**
 * The six explaining pages (P36.10): a line of six parts and Skip on top, the page, which follows the finger, and
 * its button at the bottom. With large text or on a short screen a page scrolls, buttons and all.
 */
@Composable
internal fun EmberWelcome(flow: SetupFlow, pager: PagerState, notice: String?, look: AppLook, onRestore: (() -> Unit)?) {
    if (!emberUi()) return
    val pages = remember(look) { onboardingPages(look) }
    val fontScale = LocalDensity.current.fontScale
    var how by remember { mutableStateOf(false) }
    val actions: @Composable (Int) -> Unit = { page -> PageActions(flow, page, onRestore, onHow = { how = true }) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val pinned = pinsActions(fontScale, maxHeight)
        val tight = maxHeight < TIGHT_BELOW
        val tiny = maxHeight < TINY_BELOW
        val tall = maxHeight >= TALL_FROM
        Column(Modifier.widthIn(max = 480.dp).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(start = GUTTER, end = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Parts(pager, Modifier.weight(1f))
                QuietAction(OnboardingText.SKIP, flow::continueFromWelcome, Modifier.padding(start = 8.dp))
            }
            HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f), beyondViewportPageCount = 1, verticalAlignment = Alignment.Top, key = { it }) { i ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val room = maxHeight
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = room).padding(horizontal = GUTTER, vertical = 8.dp),
                            verticalArrangement = if (tall) Arrangement.Center else Arrangement.Top,
                        ) {
                            if (i == 0) SetupNotices(flow, notice)
                            OnboardingPicture(i, look, tight, tiny, shown = pager.settledPage == i)
                            PageWords(pages[i], tight)
                            if (i == SMART_ONBOARDING_PAGE) {
                                Text(
                                    OnboardingText.SMART_CHOICE,
                                    style = Ember.type.meta,
                                    color = Ember.colors.textPrimary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(top = if (tight) 10.dp else 16.dp),
                                )
                            }
                            if (i == BACKUP_ONBOARDING_PAGE) {
                                LoseBoth(tight)
                            }
                            if (!pinned) Column(Modifier.padding(top = 16.dp)) { actions(i) }
                        }
                    }
                }
            }
            if (pinned) Column(Modifier.padding(horizontal = GUTTER).padding(top = 8.dp, bottom = 8.dp)) { actions(flow.welcomePage) }
        }
    }
    if (how) HowSheet { how = false }
}

private val GUTTER = 24.dp
private val TIGHT_BELOW = 700.dp
/** A 320×568 phone: smaller pictures, so the main button shows under them. */
private val TINY_BELOW = 560.dp
private val TALL_FROM = 900.dp

/** The six parts, filled up to where the finger is. */
@Composable
private fun Parts(pager: PagerState, modifier: Modifier) {
    val c = Ember.colors
    val count = pager.pageCount
    Row(
        modifier.clearAndSetSemantics { contentDescription = "Page ${pager.currentPage + 1} of $count" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(count) { i ->
            Box(
                Modifier.weight(1f).height(4.dp).drawBehind {
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(c.outline, cornerRadius = round)
                    val part = (pager.position() - i + 1f).coerceIn(0f, 1f)
                    if (part > 0f) drawRoundRect(c.coral, size = Size(size.width * part, size.height), cornerRadius = round)
                },
            )
        }
    }
}

/** What today's first page also says: an erased vault, a waiting share, and words that are no longer valid (F23). */
@Composable
private fun SetupNotices(flow: SetupFlow, notice: String?) {
    val room = Modifier.padding(bottom = 12.dp)
    notice?.let { NoticeCard(it, tone = Tone.ERROR, modifier = room) }
    if (flow.phraseDiscarded) NoticeCard(PHRASE_DISCARDED, tone = Tone.ERROR, modifier = room)
}

/** One main button, and one place under it that is kept on every page, so the button never moves. */
@Composable
private fun PageActions(flow: SetupFlow, page: Int, onRestore: (() -> Unit)?, onHow: () -> Unit) {
    PrimaryAction(onboardingPrimary(page), { if (page >= ONBOARDING_PAGES.lastIndex) flow.continueFromWelcome() else flow.showWelcomePage(page + 1) })
    Box(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        when (page) {
            // P10.2: the only place a restore is offered, since it never replaces a vault.
            0 -> if (onRestore != null) QuietAction(OnboardingText.RESTORE, onRestore, Modifier.fillMaxWidth(), color = Ember.colors.textPrimary)
            1 -> QuietAction(OnboardingText.HOW, onHow, Modifier.fillMaxWidth(), color = Ember.colors.textPrimary)
            BACKUP_ONBOARDING_PAGE -> Text(
                onboardingPriceLine(LocalPro.current?.let { proView().status }, flow.trialUsedUp()),
                style = Ember.type.help.copy(lineBreak = LineBreak.Heading),
                color = Ember.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PageWords(page: OnboardingPage, tight: Boolean) {
    val c = Ember.colors
    val gap = if (tight) 10.dp else 16.dp
    PageHeading(page.title, tight, Modifier.padding(top = if (tight) 14.dp else 22.dp))
    page.body?.let { Text(it, style = if (tight) Ember.type.meta else Ember.type.body, color = c.textSecondary, modifier = Modifier.padding(top = 8.dp)) }
    if (page.rows.isNotEmpty()) InfoRows(page.rows, Modifier.padding(top = gap), gap)
}

/** A page's heading, at the left as in the approved prototype. */
@Composable
internal fun PageHeading(text: String, tight: Boolean, modifier: Modifier = Modifier) {
    // Balanced lines: "free for 7 days" is never cut before its last word.
    val style = (if (tight) Ember.type.headline.copy(fontSize = 24.sp, lineHeight = 29.sp) else Ember.type.headline).copy(lineBreak = LineBreak.Heading)
    Text(text, style = style, color = Ember.colors.textPrimary, modifier = modifier.fillMaxWidth().semantics { heading() })
}

@Composable
internal fun InfoRows(rows: List<InfoRow>, modifier: Modifier = Modifier, gap: Dp = 16.dp) {
    val c = Ember.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in rows) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(row.icon, contentDescription = null, tint = c.coralText, modifier = Modifier.padding(top = 1.dp).size(24.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.title, style = Ember.type.rowTitle.copy(fontWeight = FontWeight.Bold), color = c.textPrimary, modifier = Modifier.weight(1f, fill = false))
                        if (row.pro) ProPill()
                    }
                    if (row.line.isNotEmpty()) Text(row.line, style = Ember.type.meta, color = c.textSecondary, modifier = Modifier.padding(top = 1.dp))
                }
            }
        }
    }
}

@Composable
private fun ProPill() {
    Text(
        PRO_TAG,
        style = Ember.type.caption.copy(fontWeight = FontWeight.Bold),
        color = Ember.colors.textPrimary,
        modifier = Modifier.background(Ember.colors.surface3, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun LoseBoth(tight: Boolean) {
    val c = Ember.colors
    Text(
        OnboardingText.LOSE_BOTH,
        style = Ember.type.meta.copy(fontWeight = FontWeight.Medium),
        color = c.textPrimary,
        modifier = Modifier.padding(top = if (tight) 10.dp else 16.dp).fillMaxWidth().background(c.surface2, EmberShapes.Md).padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
internal fun HowSheet(onDismiss: () -> Unit) {
    VaultSheet(onDismiss = onDismiss, title = OnboardingText.HOW) {
        InfoRows(HOW_DETAILS, Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(20.dp))
        TonalAction(OnboardingText.HOW_CLOSE, onDismiss)
    }
}

/* ---- The pictures ---- */

/** Page [i]'s picture. The words beside it say all of it, so none is read out. */
@Composable
private fun OnboardingPicture(i: Int, look: AppLook, tight: Boolean, tiny: Boolean, shown: Boolean) {
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
        when (i) {
            0 -> KindsBox(look, tight)
            1 -> SeenAndStored(if (tiny) 5 else if (tight) 6 else 9)
            2 -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val side = if (tiny) 96.dp else if (tight) 132.dp else 176.dp
                if (look.showCat) Cat(CatPose.Mood(CatMood.NOT_LOOKING), Modifier.size(side)) else DisguisedMark(look, 96.dp)
            }
            3 -> TwoVaults(if (tiny) 1.4f else if (tight) 1f else 0.8f)
            SMART_ONBOARDING_PAGE -> SearchPicture(tight, tiny, shown)
            BACKUP_ONBOARDING_PAGE -> BackupPath(tight)
        }
    }
}

@Composable
internal fun OnbPicture(image: OnbImage, modifier: Modifier) {
    val picture = LocalOnboardingImages.current.picture(image)
    if (picture == null) Box(modifier.background(Ember.colors.surface3))
    else Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}

private val TILE_INK = WebColors.cream
private val TILE_GROUND = WebColors.night2

/** Page 1: the name, and the six kinds of things in one Ember box. */
@Composable
private fun KindsBox(look: AppLook, tight: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (look.showCat) Cat(CatPose.Face, Modifier.size(32.dp)) else DisguisedMark(look, 32.dp)
        Text(look.name, style = Ember.type.sectionTitle, color = Ember.colors.textPrimary)
    }
    val icons = listOf(null, VaultIcons.PlayArrowFilled, VaultIcons.DocumentScanner, VaultIcons.Folder, VaultIcons.GraphicEq, VaultIcons.StickyNote)
    val pictures = listOf(OnbImage.BEACH, OnbImage.SNOW)
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().background(Brand.Gradient, EmberShapes.Lg).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (row in 0 until 2) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in row * 3 until row * 3 + 3) {
                Box(Modifier.weight(1f).aspectRatio(if (tight) 1.25f else 1f).clip(EmberShapes.Md).background(TILE_GROUND)) {
                    pictures.getOrNull(n)?.let {
                        OnbPicture(it, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                    }
                    icons[n]?.let { Icon(it, contentDescription = null, tint = if (n < pictures.size) TILE_INK else Brand.GradientEnd, modifier = Modifier.padding(10.dp).size(24.dp)) }
                    CappedText(1.15f) {
                        Text(
                            OnboardingText.KINDS[n],
                            style = (if (tight) Ember.type.caption else Ember.type.help).copy(fontWeight = FontWeight.Bold),
                            color = TILE_INK,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Visible,
                            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = if (tight) 8.dp else 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Page 2: a photo, and what is on the phone's disk in its place. The bytes are made up. */
@Composable
private fun SeenAndStored(rows: Int) {
    // Whole rows of bytes, at one size whatever the text size is: they are a picture.
    Row(Modifier.fillMaxWidth().height(24.dp + BYTES_ROW * rows).clip(EmberShapes.Lg)) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            OnbPicture(OnbImage.HUG, Modifier.fillMaxSize())
            SideLabel(OnboardingText.YOU_SEE, Modifier.align(Alignment.BottomStart))
        }
        Box(Modifier.weight(1f).fillMaxHeight().background(TILE_GROUND)) {
            CappedText(1f) {
                Text(
                    STORED_BYTES,
                    style = Ember.type.mono.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = Brand.GradientEnd.copy(alpha = 0.75f),
                    maxLines = rows,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(horizontal = 12.dp).padding(top = 12.dp),
                )
            }
            SideLabel(OnboardingText.IS_STORED, Modifier.align(Alignment.BottomStart))
        }
    }
}

private val BYTES_ROW = 19.dp

internal const val STORED_BYTES =
    "06 2e 9f 41 c3 7a d8 15 b6 0c 5d e2 94 38 a1 77 fb 20 6c 83 4e 19 d5 aa 52 e9 0b 7f 31 c8 66 9d " +
        "f4 2a 8b 17 dc 50 a3 6e 09 bf 72 e5 3c 91 48 d6 1f ba 85 07 ec 5a 23 9e 70 c4 1b 6d f8 34 a9 02 97 4b e0 5e"

@Composable
private fun SideLabel(text: String, modifier: Modifier) {
    CappedText(1.3f) {
        Text(
            text,
            style = Ember.type.caption.copy(fontWeight = FontWeight.Bold),
            color = TILE_INK,
            modifier = modifier.padding(10.dp).background(WebColors.night, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** Page 4: what each PIN opens. The everyday side is drawn, not photographed. */
@Composable
private fun TwoVaults(tile: Float) {
    val mine = listOf(OnbImage.BEACH, OnbImage.TILE3, OnbImage.HUG, OnbImage.TILE0, OnbImage.SNOW, OnbImage.TILE4)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (side in 0 until 2) Column(Modifier.weight(1f).background(Ember.colors.surface2, EmberShapes.Md).padding(10.dp)) {
            Text(
                if (side == 0) OnboardingText.YOUR_PIN else OnboardingText.DECOY_PIN,
                style = Ember.type.help.copy(fontWeight = FontWeight.Bold),
                color = Ember.colors.textPrimary,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (row in 0 until 2) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (n in row * 3 until row * 3 + 3) {
                        val place = Modifier.weight(1f).aspectRatio(tile).clip(EmberShapes.Xs)
                        if (side == 0) OnbPicture(mine[n], place) else EverydayTile(n, place)
                    }
                }
            }
        }
    }
}

/**
 * Page 5: "beach" typed into a search field, then the beach pictures light up once, only while the page is [shown];
 * with less movement it stands there finished.
 */
@Composable
private fun SearchPicture(tight: Boolean, tiny: Boolean, shown: Boolean) {
    val c = Ember.colors
    val moving = animationsOn() && !emberReduced()
    val word = OnboardingText.SEARCHED
    var typed by remember { mutableIntStateOf(0) }
    var lit by remember { mutableStateOf(false) }
    LaunchedEffect(shown, moving) {
        if (!shown || !moving || lit) return@LaunchedEffect
        delay(300)
        while (typed < word.length) {
            typed++
            delay(110)
        }
        delay(150)
        lit = true
    }
    val done = lit || !moving
    val faded by animateFloatAsState(if (done) 0.3f else 1f, VaultMotion.fadeIn())
    Column(
        Modifier.fillMaxWidth().background(c.surface1, EmberShapes.Lg).padding(if (tiny) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (tiny) 4.dp else 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(if (tiny) 32.dp else if (tight) 40.dp else 46.dp).background(c.surface3, CircleShape).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(VaultIcons.Search, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
            CappedText(1.2f) { Text(if (moving) word.take(typed) else word, style = Ember.type.meta, color = c.textPrimary, maxLines = 1) }
        }
        // On the shortest phones one row, so that Continue stays in view.
        for (row in 0 until if (tiny) 1 else 2) Row(horizontalArrangement = Arrangement.spacedBy(if (tiny) 4.dp else 8.dp)) {
            for (n in row * 3 until row * 3 + 3) {
                val found = n in BEACH_TILES
                Box(
                    Modifier.weight(1f).aspectRatio(if (tiny) 2.1f else if (tight) 1.6f else 1.3f)
                        .alpha(if (found) 1f else faded)
                        .then(if (found && done) Modifier.border(2.dp, c.coral, EmberShapes.Xs) else Modifier)
                        .clip(EmberShapes.Xs),
                ) {
                    val image = SEARCH_PICTURES[n]
                    if (image != null) OnbPicture(image, Modifier.fillMaxSize()) else EverydayTile(if (n == 2) 2 else 1, Modifier.fillMaxSize())
                }
            }
        }
    }
}

/** The six pictures; null is a drawn one: the sea, or the sand. [BEACH_TILES] are those "beach" finds. */
private val SEARCH_PICTURES = listOf(OnbImage.BEACH, OnbImage.HUG, null, OnbImage.TILE3, null, OnbImage.TILE1)
private val BEACH_TILES = setOf(0, 2, 4)

private class Scene(val sky: Color, val far: Color, val near: Color, val sun: Color)

private val EVERYDAY = listOf(
    Scene(Color(0xFFBFE0F2), Color(0xFF7FA98A), Color(0xFF4E7D5B), Color(0xFFFFF1C2)),
    Scene(Color(0xFFF7D9B0), Color(0xFFD9A066), Color(0xFFB87B45), Color(0xFFFFF6E0)),
    Scene(Color(0xFFCFE8EC), Color(0xFF6FB1BE), Color(0xFF3F8494), Color(0xFFFFFFFF)),
    Scene(Color(0xFFE7E1F2), Color(0xFFA79CC2), Color(0xFF776A99), Color(0xFFFFE9C9)),
    Scene(Color(0xFFF3E6C8), Color(0xFFB9BD6E), Color(0xFF8A9046), Color(0xFFFFFDF0)),
    Scene(Color(0xFFD6E6F5), Color(0xFF9DB4CC), Color(0xFF64809E), Color(0xFFFFF4D6)),
)

/** A plain landscape: a sun and two hills. */
@Composable
private fun EverydayTile(n: Int, modifier: Modifier) {
    val s = EVERYDAY[n]
    Canvas(modifier.background(s.sky)) {
        val w = size.width
        val h = size.height
        drawCircle(s.sun, radius = w * 0.13f, center = Offset(w * (0.25f + 0.1f * n), h * 0.26f))
        fun hill(color: Color, left: Float, top: Float, right: Float) = drawPath(
            Path().apply {
                moveTo(0f, h * left)
                quadraticTo(w * 0.5f, h * top, w, h * right)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            },
            color,
        )
        val lean = if (n % 2 == 0) 0.12f else -0.12f
        hill(s.far, 0.62f + lean, 0.42f, 0.62f - lean)
        hill(s.near, 0.84f - lean, 0.66f, 0.80f + lean)
    }
}

/** Page 6: this phone, the backup, a new phone. */
@Composable
private fun BackupPath(tight: Boolean) {
    val c = Ember.colors
    val icons = listOf(WebIcons.Phone, VaultIcons.Cloud, WebIcons.Phone)
    val side = if (tight) 60.dp else 76.dp
    Row(Modifier.fillMaxWidth().padding(top = if (tight) 4.dp else 16.dp), verticalAlignment = Alignment.Top) {
        icons.forEachIndexed { i, icon ->
            val last = i == icons.lastIndex
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                        val r = size.height / 2
                        val edge = side.toPx() / 2 + 6.dp.toPx()
                        var x = 0f
                        while (x <= size.width) {
                            val from = x < size.width / 2 - edge && i > 0
                            val to = x > size.width / 2 + edge && !last
                            if (from || to) drawCircle(c.textTertiary, radius = r, center = Offset(x, r))
                            x += 10.dp.toPx()
                        }
                    }
                    Box(
                        Modifier.size(side).then(if (last) Modifier.background(Brand.Gradient, CircleShape) else Modifier.background(c.surface3, CircleShape)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(icon, contentDescription = null, tint = if (last) Brand.OnEmber else c.textPrimary, modifier = Modifier.size(side * 0.42f)) }
                }
                CappedText(1.3f) {
                    Text(
                        OnboardingText.BACKUP_PATH[i],
                        style = Ember.type.help.copy(fontWeight = FontWeight.Medium),
                        color = c.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp).widthIn(max = 110.dp),
                    )
                }
            }
        }
    }
}
