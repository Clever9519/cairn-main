package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.pro.ProFeature
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.protection.DecoyError
import com.cairnlabs.core.protection.DecoyFindFlow
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DecoyStep
import com.cairnlabs.core.protection.DuressError
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.FingerprintDecoyNote
import com.cairnlabs.core.protection.DuressStep
import com.cairnlabs.core.protection.duressWording
import com.cairnlabs.core.protection.FindStep
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberSettingsRow
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.unlock.UnlockKind

/** "pattern" or "PIN", for the decoy's own words. */
private fun kindWord(kind: UnlockKind) = if (kind == UnlockKind.PATTERN) "pattern" else "PIN"

/**
 * P17.3 review M9: a share saved while locked (always on) and the locked camera seal to the vault opened last (spec
 * §14.4, V-1 (b); the stop case added by P12.1b, review P12-2). Said on the parent's own decoy pages, which only the owner sees; never on the share screen.
 */
internal const val DECOY_INBOX_NOTE =
    "After opening the decoy, open your real vault once: photos and files saved while the vault is locked go to the vault opened last. " +
        "If you may be stopped and made to open the decoy, open it last instead: what is added then shows in it, " +
        "and your real vault takes it in at its next unlock."

/** One point of an explainer (Privacy board, P21.8b): an icon, a short heading, the facts under it. */
internal class Point(val icon: ImageVector, val title: String, val detail: String, val tone: Tone = Tone.NEUTRAL)

/** What the decoy explainer says before anything is set up (P15.1 facts, Privacy board's headings). */
internal fun decoyPoints(): List<Point> = listOf(
    Point(VaultIcons.Visibility, "Looks exactly the same", "The same screens and the same unlock. Nothing on screen says which one is open."),
    Point(VaultIcons.PhotoLibrary, "Put a few ordinary things in it", "It starts empty. Some ordinary photos make it look used."),
    Point(
        VaultIcons.Key,
        "It has its own 12 words",
        "Shown at the end. This vault's words don't open it, and backups of this vault leave it out.",
    ),
    Point(VaultIcons.Delete, "You can delete it here", "At any time. Everything in it is then deleted for good."),
    Point(VaultIcons.Info, "Open your real vault after the decoy", DECOY_INBOX_NOTE, Tone.NEUTRAL),
)

/** What the duress explainer says (P15.2's help, word for word in DECISIONS "P15.2"), under the board's headings. */
internal fun duressPoints(kind: UnlockKind? = null): List<Point> = listOf(
    Point(VaultIcons.VisibilityOff, "Opens the decoy, and erases this vault", duressWording(DuressSetupFlow.Help.WHAT, kind)),
    Point(VaultIcons.Key, "Afterwards", duressWording(DuressSetupFlow.Help.AFTER, kind)),
    Point(VaultIcons.CloudOff, "What it can't reach", duressWording(DuressSetupFlow.Help.CANT_REACH, kind), Tone.NEUTRAL),
)

/** P27.4 (S11): the duress intro's headline and its three one-line points. Not the rows' texts: those stay as they were (T5). */
internal val DURESS_INTRO_TITLE: String = duressWording("A duress PIN erases this vault", null)
internal const val DURESS_HOW_IT_WORKS = "How it works"
internal val DURESS_INTRO_POINTS: List<Pair<ImageVector, String>> = listOf(
    VaultIcons.VisibilityOff to "Opens the decoy, as usual",
    VaultIcons.Delete to "Erases this vault at once",
    VaultIcons.CloudOff to "Backups made before stay",
)

/** The long rows of "How it works": today's three, with the second's "Afterwards," not repeated under its own title. */
internal fun duressSheetPoints(kind: UnlockKind? = null): List<Point> = duressPoints(kind).map { p ->
    if (p.title == "Afterwards") Point(p.icon, p.title, withoutAfterwards(p.detail), p.tone) else p
}

internal fun withoutAfterwards(text: String): String =
    if (text.startsWith("Afterwards, ")) text.removePrefix("Afterwards, ").replaceFirstChar { it.uppercase() } else text

/** The tick before a duress PIN is chosen (Privacy board). */
internal const val DURESS_UNDERSTAND = "I understand this erases this vault, and it can't be undone"

/** "Set up a duress PIN" waits for the tick. Only the button: when and how an erase runs is the flow's, unchanged. */
internal fun duressCanBegin(understood: Boolean): Boolean = understood

/** The question before the decoy is deleted (P15.1), word for word as before. */
internal fun decoyDeleteText(duressOn: Boolean, kind: UnlockKind? = null): String =
    "Everything in it is deleted for good, and its pattern or PIN stops working" +
        (if (duressOn) duressWording(", and the duress PIN with it", kind) else "") + ". A decoy it set up " +
        "is deleted too. If it backs up automatically, that stops; copies already in a folder or on " +
        "Google Drive stay there. Nothing in this vault changes."

/** The points of an explainer as one card of rows. Nothing to tap: the rows only say. */
@Composable
private fun PointsGroup(points: List<Point>, modifier: Modifier = Modifier) {
    ListGroup(modifier) {
        for (p in points) ListRow(title = p.title, icon = p.icon, tone = p.tone, detail = p.detail)
    }
}

/** The top of an "it is on" page: a green tile, what is on, and how it opens. */
@Composable
private fun StatusCard(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier) {
    val ember = emberUi()
    Surface(
        // Ember: a surface1 card with 16 dp corners.
        color = if (ember) Ember.colors.surface1 else MaterialTheme.colorScheme.surfaceContainer,
        shape = if (ember) EmberShapes.Md else MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconTile(icon, Tone.OK, size = 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A step's lead line, left-aligned under the page's title. */
@Composable
private fun Lead(text: String) = Body(text, align = TextAlign.Start)

/**
 * Setting up a decoy (P15.1; Privacy board, P21.8b): explainer → its pattern or PIN → its own 12 words → done, one
 * screen per [DecoyStep]. The words are the same in every area: a decoy setting up its own decoy reads exactly this
 * (spec V-3).
 */
@Composable
fun DecoySetupScreen(
    flow: DecoySetupFlow,
    background: BackgroundSignal,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** P23.1: whether a decoy may be set up now; asked at the tap. */
    allowsSetup: () -> Boolean = { true },
    /** P27.4 (S22): "Open the decoy now" on the done page: the normal lock, then the unlock screen. */
    onOpenDecoy: () -> Unit = {},
    /** P12.1b part 2: show "Fingerprint unlock opens this vault, not the decoy" on the done page. */
    fingerprintNote: Boolean = false,
) {
    var needsPro by remember { mutableStateOf(false) }
    if (needsPro) ProSheet(ProReason.Feature(ProFeature.DECOY)) { needsPro = false }
    var skipping by remember { mutableStateOf(false) }
    // F26: the words' buttons stay at the bottom. Outside key(step), so the file picker keeps the same buttons.
    val actions: (@Composable ColumnScope.() -> Unit)? =
        if ((flow.step == DecoyStep.PHRASE || flow.step == DecoyStep.SAVING_FILE) && flow.words != null) {
            {
                RecoveryWordsActions(
                    revealed = flow.wordsShown,
                    onReveal = flow::showWords,
                    // P28.3: "I've written them down" asks onboarding's "Keep a copy in the app?", which has the remove choice.
                    onWroteDown = flow::wroteDown,
                    onSaveFile = flow::saveAsFile,
                    onSkip = { skipping = true },
                    busy = flow.step == DecoyStep.SAVING_FILE,
                    // P27.4 (S10): as onboarding's words page.
                    skipLabel = SpareKeyText.LATER,
                )
            }
        } else {
            null
        }
    StepColumn(modifier, actions = actions) {
        // key(step): every step gets fresh pad state, so the first entry's pad is gone before the confirm step's exists.
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) DecoyStep.ENTER else flow.step) {
            val words = flow.step == DecoyStep.PHRASE || flow.step == DecoyStep.SAVING_FILE
            // The decoy's words do not arrive (a secret screen, principle 3); every other step does.
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = if (words) Modifier else Modifier.arrive()) {
                when (flow.step) {
                    DecoyStep.EXPLAIN -> Explain({ if (allowsSetup()) flow.begin() else needsPro = true }, onDone)
                    DecoyStep.CHOOSE -> ChooseDecoyKind(flow)
                    DecoyStep.ENTER, DecoyStep.WARNINGS -> {
                        // P27.2 (S3): ✕ leaves the flow (what Back does); nothing is held then.
                        FlowHeader("", onDone)
                        // P27.10 (B2): a refused PIN's notice goes under the pad, so the keys don't move.
                        EnterSecret(
                            flow, background, confirming = false, allowOtherKind = flow.fixedKind == null, purpose = SecretPurpose.DECOY,
                            refused = flow.inUse,
                            notice = { NewSecretNotice(flow.inUse, flow.status::remainingMs, flow.status.failedAttempts, wipeArmed = false, sayInUse = false) },
                        )
                    }
                    DecoyStep.CONFIRM -> {
                        FlowHeader("", onDone)
                        EnterSecret(flow, background, confirming = true, allowOtherKind = flow.fixedKind == null, purpose = SecretPurpose.DECOY)
                    }
                    DecoyStep.CHECKING -> Creating("Checking")
                    DecoyStep.PHRASE, DecoyStep.SAVING_FILE -> DecoyPhrase(flow, skipping) { skipping = false }
                    DecoyStep.CREATING -> Creating("Setting up the decoy")
                    DecoyStep.DONE -> {
                        Spacer(Modifier.height(48.dp))
                        // P27.4 (S14): the one success hero, in the Ember tone.
                        HeroIcon(VaultIcons.CheckCircle)
                        Spacer(Modifier.height(24.dp))
                        Title("Your decoy is ready")
                        Body(
                            "To open it, lock the vault and enter the decoy's ${kindWord(flow.choice.kind)} on the unlock screen. " +
                                "Add some ordinary photos to it, so it looks used. It locks, and reminds you to back it up, like any vault.",
                        )
                        // P12.1b part 2 (Owner, 2026-12-08): a forced fingerprint opens this vault, not the decoy.
                        if (fingerprintNote) {
                            NoticeCard(
                                FingerprintDecoyNote.DECOY_PAGE,
                                tone = Tone.NEUTRAL,
                                icon = VaultIcons.Fingerprint,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                        // P27.4 (S22): during the trial, say once why this is allowed. No button.
                        if (proView().status is ProStatus.Trial) {
                            Text(
                                DECOY_TRIAL_NOTE,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        PrimaryAction("Done", onDone)
                        // P27.4 (S22): the quiet way in locks this vault the usual way, so the decoy's own PIN opens it.
                        QuietAction(OPEN_DECOY_NOW, onOpenDecoy)
                    }
                    DecoyStep.FAILED -> {
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.Error, tone = Tone.ERROR)
                        Spacer(Modifier.height(24.dp))
                        Title("The decoy was not set up")
                        Body(
                            when (flow.error) {
                                DecoyError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
                                DecoyError.LOCKED -> "The vault locked before the decoy was ready. Nothing of it is kept; set it up again."
                                DecoyError.NO_ROOM -> "This vault can't set up a decoy now."
                                else -> "Something went wrong. Nothing of it is kept, and trying again is safe."
                            },
                        )
                        Spacer(Modifier.height(20.dp))
                        if (flow.error == DecoyError.KEYSTORE_BUSY || flow.error == DecoyError.FAILED) {
                            PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
                        }
                        QuietAction("Cancel", onDone)
                    }
                }
            }
        }
    }
}

@Composable
private fun Explain(onBegin: () -> Unit, onCancel: () -> Unit) {
    // P26.4 (M4): ✕ top-left. P27.1 (S29): no title text in the header (the page has its own title); the hero is the decoy's icon, so the first point has another.
    FlowHeader("", onCancel)
    Spacer(Modifier.height(8.dp))
    HeroIcon(VaultIcons.VisibilityOff)
    Spacer(Modifier.height(20.dp))
    Title("A decoy vault")
    Body(
        "A second pattern or PIN that opens a separate, empty vault. If someone makes you unlock, open the decoy " +
            "instead. It looks and works like this one.",
    )
    Spacer(Modifier.height(8.dp))
    PointsGroup(decoyPoints())
    Spacer(Modifier.height(24.dp))
    PrimaryAction("Set up a decoy", onBegin)
    QuietAction("Cancel", onCancel)
}

internal const val OPEN_DECOY_NOW = "Open the decoy now"
internal const val DECOY_TRIAL_NOTE = "Decoy and duress are Pro, included in your trial."

/** Spec §2: the decoy uses the kind the unlock screen shows, so watching an unlock gives nothing away. */
@Composable
private fun ChooseDecoyKind(flow: DecoySetupFlow) {
    val fixed = flow.fixedKind
    if (fixed == null) {
        ChooseKind(flow, title = "How will the decoy unlock?")
        return
    }
    val word = kindWord(fixed)
    Spacer(Modifier.height(24.dp))
    Title("The decoy's $word")
    Body(
        "The unlock screen shows the ${if (fixed == UnlockKind.PATTERN) "pattern pad" else "PIN pad"} first, so the decoy " +
            "uses a $word too. Then nobody watching you unlock sees anything different.",
    )
    if (flow.screenReaderOn && fixed == UnlockKind.PATTERN) {
        NoticeCard(
            "A screen reader is on. The pattern pad cannot be used with a screen reader.",
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    KindCard(
        if (fixed == UnlockKind.PATTERN) VaultIcons.Pattern else VaultIcons.Pin,
        if (fixed == UnlockKind.PATTERN) "Pattern" else "PIN",
        "Choose one you don't use anywhere else, and not this vault's.",
        Modifier.arrive(1),
    ) { flow.choose(fixed) }
}

/** The decoy's own words (P19.6): the same panel and three choices as setup, hidden until Show. */
@Composable
private fun DecoyPhrase(flow: DecoySetupFlow, skipping: Boolean, onSkipClosed: () -> Unit) {
    val words = flow.words ?: return
    val word = kindWord(flow.choice.kind)
    RecoveryWordsPanel(
        words = words,
        secretName = word,
        revealed = flow.wordsShown,
        onReveal = flow::showWords,
        title = "The decoy's recovery words",
        body = "They open only the decoy, never this vault.",
        saveFailed = flow.saveFailed,
    )
    flow.keepAsk?.let { ask ->
        // P28.3: the same sheet as onboarding's (shared composable); the choices do what the decoy's buttons did.
        KeepWordsSheet(ask, word, onRemove = flow::removeWords, onKeep = flow::keepWords, onDismiss = flow::dismissKeepAsk, keepDetail = SpareKeyText.decoyKeepDetail(word))
    }
    if (skipping) {
        // Plan D3 and P19.6: the same question as setup, with what it costs the decoy.
        SkipWordsDialog(
            onSkip = { onSkipClosed(); flow.skipPhrase() },
            onBack = onSkipClosed,
            text = decoySkipWordsText(word),
        )
    }
}

/** What skipping the decoy's words costs it (plan D3, P19.6), and where they can be saved later. */
internal fun decoySkipWordsText(word: String): String =
    "Without them, a forgotten decoy $word can't be reset, and the decoy's backups can't be turned on. " +
        "You can save them later in the decoy's settings, under Encrypted backup. Your main vault is not affected."

/**
 * The parent's "Decoy vault" page (P15.1; Privacy board, P21.8b): it is on, how it opens, and Delete. Only a parent
 * reaches it; the duress PIN has its own row and page.
 */
@Composable
fun DecoyPage(
    onDelete: (onDone: (Boolean) -> Unit) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    duressOn: Boolean = false,
    kind: UnlockKind? = null,
    fingerprintNote: Boolean = false,
) {
    var confirming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    StepColumn(modifier) {
        key(deleting) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                if (deleting) {
                    Creating("Deleting the decoy")
                } else {
                    Spacer(Modifier.height(24.dp))
                    Title(com.cairnlabs.core.protection.ProtectionModel.DECOY_ROW_TITLE)
                    StatusCard(VaultIcons.VisibilityOff, "Decoy is on", "Opens with its own pattern or PIN on the unlock screen")
                    Spacer(Modifier.height(12.dp))
                    Lead(
                        "Keep some ordinary photos in it, so it looks used. Nothing in it names this vault.",
                    )
                    NoticeCard(DECOY_INBOX_NOTE, tone = Tone.NEUTRAL, icon = VaultIcons.Info)
                    // P12.1b part 2 (Owner, 2026-12-08): a forced fingerprint opens this vault, not the decoy.
                    if (fingerprintNote) {
                        NoticeCard(
                            FingerprintDecoyNote.DECOY_PAGE,
                            tone = Tone.NEUTRAL,
                            icon = VaultIcons.Fingerprint,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    if (failed) {
                        NoticeCard(
                            "The decoy could not be deleted. Try again.",
                            tone = Tone.ERROR,
                            onDismiss = { failed = false },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    if (emberUi()) {
                        // Ember: a destructive row says so in the danger colour (skill 29); the same tap, the same dialog.
                        Column(Modifier.fillMaxWidth().clip(EmberShapes.Md).background(Ember.colors.surface1)) {
                            EmberSettingsRow(
                                title = "Delete the decoy",
                                onClick = { confirming = true },
                                icon = VaultIcons.DeleteForever,
                                help = if (duressOn) {
                                    duressWording("Everything in it is erased, and the duress PIN stops working", kind)
                                } else {
                                    "Everything in it is erased"
                                },
                                danger = true,
                            )
                        }
                    } else ListGroup {
                        ListRow(
                            title = "Delete the decoy",
                            icon = VaultIcons.DeleteForever,
                            tone = Tone.ERROR,
                            detail = if (duressOn) {
                                duressWording("Everything in it is erased, and the duress PIN stops working", kind)
                            } else {
                                "Everything in it is erased"
                            },
                            end = RowEnd.Chevron,
                            onClick = { confirming = true },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietAction("Back", onBack)
                }
            }
        }
    }
    if (confirming) {
        VaultDialog(
            title = "Delete the decoy?",
            onDismiss = { confirming = false },
            confirm = DialogAction(
                "Delete",
                {
                    confirming = false
                    failed = false
                    deleting = true
                    onDelete { ok ->
                        deleting = false
                        if (ok) onBack() else failed = true
                    }
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Cancel", { confirming = false }),
            text = decoyDeleteText(duressOn, kind),
            icon = VaultIcons.DeleteForever,
            tone = Tone.ERROR,
        )
    }
}

/**
 * "Find my decoy" (P15.1, spec §10.4): only in the session of a repair that lost the index.
 * "Start again" is not offered (fix round, review I2): see [DecoyFindFlow].
 */
@Composable
fun DecoyFindScreen(flow: DecoyFindFlow, background: BackgroundSignal, showTrail: Boolean, onDone: () -> Unit, modifier: Modifier = Modifier) {
    StepColumn(modifier) {
        key(flow.step == FindStep.FOUND) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    FindStep.FOUND -> {
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.CheckCircle)
                        Spacer(Modifier.height(24.dp))
                        Title("Your decoy is back")
                        Body("It opens as before, and you can delete it from Settings › Disguise and decoy again.")
                        Spacer(Modifier.height(20.dp))
                        PrimaryAction("Done", onDone)
                    }
                    FindStep.ENTER, FindStep.CHECKING -> FindEntry(flow, background, showTrail, onDone)
                }
            }
        }
    }
}

@Composable
private fun FindEntry(flow: DecoyFindFlow, background: BackgroundSignal, showTrail: Boolean, onCancel: () -> Unit) {
    val pattern = flow.pad == UnlockKind.PATTERN
    val checking = flow.step == FindStep.CHECKING
    var remaining by remember { mutableStateOf(flow.status.remainingMs()) }
    LaunchedEffect(flow) {
        while (true) {
            remaining = flow.status.remainingMs()
            kotlinx.coroutines.delay(500)
        }
    }
    val waiting = remaining > 0
    Spacer(Modifier.height(24.dp))
    Title("Find your decoy")
    Box(Modifier.heightIn(min = 56.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        val (text, alarm) = when {
            checking -> "Checking…" to false
            waiting -> lockedText(remaining, flow.status.failedAttempts, flow.status.wipeArmed) to true
            flow.tryAgain -> "That could not be checked just now. Try again." to true
            flow.notFound -> (wipeWarning(flow.status.failedAttempts, flow.status.wipeArmed)?.let { "${DecoyFindFlow.NOT_FOUND} $it" } ?: DecoyFindFlow.NOT_FOUND) to true
            else -> ("The repair could not read which decoy this vault had. Enter the decoy's pattern or PIN to take it back. " +
                "Each try counts as a try on the unlock screen.") to false
        }
        Body(text, if (alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    key(flow.pad) {
        if (pattern) {
            val pad = rememberPatternPadState(background)
            LaunchedEffect(flow.notFound) { if (flow.notFound) pad.showError = true }
            PatternPad(
                state = pad,
                onPattern = flow::submit,
                showTrail = showTrail,
                enabled = !checking && !waiting,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(12.dp),
            )
        } else {
            val pad = rememberPinPadState(background)
            LaunchedEffect(flow.notFound) { if (flow.notFound) pad.showError = true }
            PinPad(state = pad, onPin = flow::submit, enabled = !checking && !waiting)
        }
    }
    Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
        if (checking) BusyIndicator(Modifier.size(44.dp))
    }
    QuietAction(if (pattern) "Use a PIN instead" else "Use a pattern instead", flow::switchPad, enabled = !checking)
    QuietAction("Cancel", onCancel, enabled = !checking)
}

/**
 * Above a new pattern or PIN's first entry (P15.1 fix round): the refusal, and while
 * a delay from counted tries runs, the unlock screen's own wait. No auto-wipe warning: a refusal never erases.
 */
@Composable
internal fun NewSecretNotice(
    inUse: Boolean,
    remainingMs: () -> Long,
    failedAttempts: Long,
    wipeArmed: Boolean,
    /** P27.10: false where the pad's hint line already says "Choose another pattern or PIN." */
    sayInUse: Boolean = true,
) {
    var remaining by remember { mutableStateOf(remainingMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            remaining = remainingMs()
            kotlinx.coroutines.delay(500)
        }
    }
    val wait = if (remaining > 0) lockedText(remaining, failedAttempts, wipeArmed) else if (inUse) wipeWarning(failedAttempts, wipeArmed) else null
    val text = listOfNotNull(if (inUse && sayInUse) DecoySetupFlow.IN_USE else null, wait).joinToString(" ")
    if (text.isNotEmpty()) NoticeCard(text, tone = Tone.ERROR, modifier = Modifier.padding(top = 16.dp))
}

/**
 * Setting up or changing the duress PIN (P15.2; Privacy board, P21.8b), one screen per [DuressStep]. The words are
 * the same in every area (THREAT_MODEL T5). Only the look changed: when and how the erase runs is the flow's and the
 * unlock's, as before.
 */
@Composable
fun DuressSetupScreen(
    flow: DuressSetupFlow,
    background: BackgroundSignal,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** P23.1: whether a duress PIN may be set up now; asked at the tap. A change is asked on [DuressPage]. */
    allowsSetup: () -> Boolean = { true },
) {
    var needsPro by remember { mutableStateOf(false) }
    if (needsPro) ProSheet(ProReason.Feature(ProFeature.DURESS_PIN)) { needsPro = false }
    fun say(text: String) = duressWording(text, flow.fixedKind)
    StepColumn(modifier) {
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) DuressStep.ENTER else flow.step) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    DuressStep.EXPLAIN -> DuressExplain(flow, { if (allowsSetup()) flow.begin() else needsPro = true }, onDone)
                    DuressStep.CHOOSE -> ChooseDuressKind(flow)
                    DuressStep.ENTER, DuressStep.WARNINGS -> {
                        FlowHeader("", onDone)
                        // P27.10 (B2): a refused PIN's notice goes under the pad, so the keys don't move.
                        EnterSecret(
                            flow, background, confirming = false, allowOtherKind = flow.fixedKind == null, purpose = SecretPurpose.DURESS,
                            refused = flow.inUse,
                            notice = { NewSecretNotice(flow.inUse, flow.status::remainingMs, flow.status.failedAttempts, wipeArmed = false, sayInUse = false) },
                        )
                    }
                    DuressStep.CONFIRM -> {
                        FlowHeader("", onDone)
                        EnterSecret(flow, background, confirming = true, allowOtherKind = flow.fixedKind == null, purpose = SecretPurpose.DURESS)
                    }
                    DuressStep.SAVING -> Creating(say("Saving the duress PIN"))
                    DuressStep.DONE -> {
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.CheckCircle)
                        Spacer(Modifier.height(24.dp))
                        Title(say(if (flow.changing) "The duress PIN is changed" else "The duress PIN is on"))
                        Body("Entered on the unlock screen, it opens the decoy and erases this vault. Keep it in your head, not on paper.")
                        NoticeCard(DuressSetupFlow.Help.DONT_TRY, tone = Tone.WARN, modifier = Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(20.dp))
                        PrimaryAction("Done", onDone)
                    }
                    DuressStep.FAILED -> {
                        Spacer(Modifier.height(48.dp))
                        HeroIcon(VaultIcons.Error, tone = Tone.ERROR)
                        Spacer(Modifier.height(24.dp))
                        Title(say("The duress PIN was not saved"))
                        Body(
                            when (flow.error) {
                                DuressError.KEYSTORE_BUSY -> "The phone's secure hardware is busy. Try again in a moment."
                                DuressError.LOCKED -> "The vault locked before it was saved. Set it up again."
                                DuressError.NO_DECOY -> "This vault has no decoy now."
                                else -> "Something went wrong. Trying again is safe."
                            },
                        )
                        Spacer(Modifier.height(20.dp))
                        if (flow.error == DuressError.KEYSTORE_BUSY || flow.error == DuressError.FAILED) {
                            PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
                        }
                        QuietAction("Cancel", onDone)
                    }
                }
            }
        }
    }
}

/**
 * The help (plan P15.2, word for word in DECISIONS "P15.2") as the board's three points, the law in its own card, and
 * the "I understand" tick before **Set up a duress PIN**. Only an area with a decoy gets here (its row opens nothing
 * before), and a change skips it.
 */
@Composable
private fun DuressExplain(flow: DuressSetupFlow, onBegin: () -> Unit, onCancel: () -> Unit) {
    var understood by remember { mutableStateOf(false) }
    var howItWorks by remember { mutableStateOf(false) }
    // P27.4 (S11): ✕, a warning hero, one headline, three one-line points; the long rows are behind "How it works".
    // The rows' own texts (ProtectionModel, THREAT_MODEL T5) are not touched: only this intro changed.
    FlowHeader("", onCancel)
    Spacer(Modifier.height(8.dp))
    HeroIcon(VaultIcons.Shield, tone = Tone.WARN)
    Spacer(Modifier.height(20.dp))
    Title(duressWording(DURESS_INTRO_TITLE, flow.fixedKind))
    ListGroup {
        for ((icon, line) in DURESS_INTRO_POINTS) ListRow(title = line, icon = icon)
    }
    VaultTextButton(onClick = { howItWorks = true }, modifier = Modifier.fillMaxWidth()) { Text(DURESS_HOW_IT_WORKS) }
    if (howItWorks) {
        VaultSheet(onDismiss = { howItWorks = false }, title = DURESS_HOW_IT_WORKS) {
            PointsGroup(duressSheetPoints(flow.fixedKind))
            Spacer(Modifier.height(16.dp))
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        duressWording(DuressSetupFlow.Help.LAW, flow.fixedKind),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = understood, role = Role.Checkbox, onValueChange = { understood = it })
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The row is the control; the box only shows it.
        if (emberUi()) EmberTickBox(understood) else Checkbox(checked = understood, onCheckedChange = null)
        Text(DURESS_UNDERSTAND, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
    Spacer(Modifier.height(12.dp))
    PrimaryAction(duressWording("Choose a duress PIN", flow.fixedKind), onBegin, enabled = duressCanBegin(understood))
    QuietAction("Cancel", onCancel)
}

/** Spec §2: the duress PIN uses the kind the unlock screen shows, so watching an unlock gives nothing away. */
@Composable
private fun ChooseDuressKind(flow: DuressSetupFlow) {
    val fixed = flow.fixedKind
    if (fixed == null) {
        ChooseKind(flow, title = "How will the duress unlock be entered?")
        return
    }
    val word = kindWord(fixed)
    Spacer(Modifier.height(24.dp))
    Title(if (flow.changing) "A new duress $word" else "The duress $word")
    Body(
        "The unlock screen shows the ${if (fixed == UnlockKind.PATTERN) "pattern pad" else "PIN pad"} first, so this one " +
            "is a $word too. Then nobody watching you unlock sees anything different.",
    )
    if (flow.screenReaderOn && fixed == UnlockKind.PATTERN) {
        NoticeCard(
            "A screen reader is on. The pattern pad cannot be used with a screen reader.",
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    KindCard(
        if (fixed == UnlockKind.PATTERN) VaultIcons.Pattern else VaultIcons.Pin,
        if (fixed == UnlockKind.PATTERN) "Pattern" else "PIN",
        "Not the decoy's and not this vault's. One you can enter calmly when someone is watching.",
        Modifier.arrive(1),
    ) { flow.choose(fixed) }
}

/**
 * The parent's "Duress PIN" page (P15.2, plan D4; Privacy board, P21.8b): it is on, and can be changed or removed.
 * Only an area with a decoy whose duress PIN is set reaches it.
 */
@Composable
fun DuressPage(
    onChange: () -> Unit,
    onRemove: (onDone: (Boolean) -> Unit) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    kind: UnlockKind? = null,
    /** P23.1: whether the duress PIN may be changed now; asked at the tap. Removing it never asks. */
    allowsChange: () -> Boolean = { true },
) {
    var needsPro by remember { mutableStateOf(false) }
    if (needsPro) ProSheet(ProReason.Feature(ProFeature.DURESS_PIN)) { needsPro = false }
    fun say(text: String) = duressWording(text, kind)
    var confirming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    StepColumn(modifier) {
        key(removing) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                if (removing) {
                    Creating(say("Removing the duress PIN"))
                } else {
                    Spacer(Modifier.height(24.dp))
                    Title(say(com.cairnlabs.core.protection.ProtectionModel.DURESS_ROW_TITLE))
                    StatusCard(VaultIcons.Shield, say("Duress PIN is on"), "Opens the decoy and erases this vault")
                    Spacer(Modifier.height(12.dp))
                    Lead(
                        "Entered on the unlock screen, it opens the decoy and silently erases this vault and every other " +
                            "vault in the app except the decoy.",
                    )
                    NoticeCard(DuressSetupFlow.Help.DONT_TRY, tone = Tone.WARN)
                    if (failed) {
                        NoticeCard(
                            say("The duress PIN could not be removed. Try again."),
                            tone = Tone.ERROR,
                            onDismiss = { failed = false },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    ListGroup {
                        ListRow(title = say("Change the duress PIN"), icon = VaultIcons.LockReset, end = RowEnd.Chevron, onClick = { if (allowsChange()) onChange() else needsPro = true })
                        ListRow(
                            title = say("Remove the duress PIN"),
                            icon = VaultIcons.Close,
                            tone = Tone.NEUTRAL,
                            detail = "The decoy stays",
                            end = RowEnd.Chevron,
                            onClick = { confirming = true },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietAction("Back", onBack)
                }
            }
        }
    }
    if (confirming) {
        VaultDialog(
            title = say("Remove the duress PIN?"),
            onDismiss = { confirming = false },
            confirm = DialogAction(
                "Remove",
                {
                    confirming = false
                    failed = false
                    removing = true
                    onRemove { ok ->
                        removing = false
                        if (ok) onBack() else failed = true
                    }
                },
                DialogStyle.FILLED,
            ),
            dismiss = DialogAction("Cancel", { confirming = false }),
            text = "It then opens nothing: on the unlock screen it counts as a wrong try. The decoy, its own pattern " +
                "or PIN, and this vault don't change.",
            icon = VaultIcons.Shield,
        )
    }
}

/**
 * "Turn fingerprint unlock back on?" (P15.3, plan D5), asked once after a lockdown, in the area the
 * fingerprint used to open and only after its pattern or PIN unlock. **Yes** shows the prompt
 * Settings uses; **No** leaves it off. Either way the question is not asked again
 * ([LockdownModel.declined] and [LockdownModel.turnBackOn] clear it). A lock while the prompt is up ends
 * the prompt without an answer, so the question comes back at the next unlock.
 */
@Composable
internal fun FingerprintBackDialog(
    vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2,
    model: com.cairnlabs.core.protection.LockdownModel,
    onDone: (com.cairnlabs.core.unlock.FingerprintSetup?) -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf<(() -> Unit)?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { cancel?.invoke() } }
    val no = {
        model.declined()
        onDone(null)
    }
    VaultDialog(
        title = FINGERPRINT_BACK_TITLE,
        onDismiss = { if (!busy) no() },
        confirm = DialogAction(
            "Yes",
            {
                busy = true
                cancel = model.turnBackOn(vault) { result ->
                    busy = false
                    cancel = null
                    onDone(result)
                }
            },
            DialogStyle.FILLED,
            enabled = !busy,
        ),
        dismiss = DialogAction("No", no, enabled = !busy),
        text = FINGERPRINT_BACK_TEXT,
        icon = VaultIcons.Fingerprint,
        dismissable = !busy,
    )
}

internal val FINGERPRINT_BACK_TITLE get() = "Turn ${com.cairnlabs.core.unlock.BiometricWords.now.unlockInText} back on?"
internal val FINGERPRINT_BACK_TEXT get() = "It is off now. Your pattern or PIN still works. Turn it on to open this vault with ${com.cairnlabs.core.unlock.BiometricWords.now.yoursInText} again."

/**
 * Ember's checkbox (skill: checklist): 22 dp, 6 dp corners, a 1.5 dp edge when off; the inverse fill and a tick when on.
 * It only shows the state: the row around it is the control, as with the Material box it stands in for.
 */
@Composable
internal fun EmberTickBox(checked: Boolean, modifier: Modifier = Modifier) {
    val c = Ember.colors
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier
                .size(22.dp)
                .clip(shape)
                .then(if (checked) Modifier.background(c.inverse) else Modifier.border(1.5.dp, c.toggleOffEdge, shape)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(VaultIcons.Check, contentDescription = null, tint = c.onInverse, modifier = Modifier.size(16.dp))
        }
    }
}
