package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.recovery.WordsStep
import com.cairnlabs.core.ui.theme.VaultIcons

/** The words' text everywhere they show (P19.3–P19.6), so setup, Settings, a backup page and a decoy read alike. */
object RecoveryWordsText {
    const val TITLE = "Your 12 recovery words"
    fun body(secretName: String) =
        "They reset a forgotten $secretName, and you need them to restore a backup on any phone. " +
            "Write them down, or save them as a file you keep somewhere safe. Anyone with these words can open your backups."
    const val WROTE_DOWN = "I've written them down"
    const val SAVE_FILE = "Save as a file"
    const val SKIP = "Skip for now"
    const val SAVE_FAILED = "The file couldn't be saved. Nothing was written."
    const val SKIP_TITLE = "Skip saving your words?"
    const val SKIP_BODY =
        "Without them, a forgotten pattern or PIN can't be reset, and backups can't be turned on. " +
            "You can save them later in the Vault tab, under Backup and recovery."
    const val SKIP_CONFIRM = "Skip"
    const val SKIP_BACK = "Go back"
    const val NOT_KEPT =
        "Your words aren't kept on this phone, so they can't be shown here. Keep the paper or the file you saved: " +
            "you need it to reset a forgotten pattern or PIN and to restore a backup."

    // P21.8b (Backup board): the words are hidden until Show, and a line on how to keep them.
    const val SHOW = "Show the words"
    const val HIDDEN = "12 recovery words, hidden. Tap Show the words to see them."
    const val KEEP_NOTE = "Write them on paper. A photo of them in your gallery isn't safe."

    // P19.8: "Don't keep them on this phone", with two confirmations.
    const val DONT_KEEP = "Don't keep them on this phone"
    const val REMOVE_1_TITLE = "Remove the words from this phone?"
    const val REMOVE_1_BODY =
        "They can never be shown here again, not even with your pattern or PIN. Only do this if you've written them down or saved the file."
    const val REMOVE_1_CONTINUE = "Continue"
    const val REMOVE_2_TITLE = "This can't be undone"
    const val REMOVE_2_BODY =
        "If you lose the words, a forgotten pattern or PIN can't be reset and no backup can be restored."
    const val REMOVE_2_CONFIRM = "Remove for good"
    const val REMOVED_TITLE = "Removed from this phone"
    const val REMOVED_BODY =
        "Your words are no longer on this phone. Backups still open with them, so keep the paper or the file you saved."
    const val DONE = "Backups can be turned on now. Keep the words where you can find them, and away from your backups."

    /** The Settings row's detail (P19.4). */
    fun rowDetail(kept: Boolean, saved: Boolean): String = when {
        !kept -> "Not kept on this phone"
        saved -> "Saved"
        else -> "Not saved yet"
    }
    const val ROW_TITLE = "Recovery words"

    // P19.5: the backup pages.
    const val NEEDED_TITLE = "Save your recovery words first"
    const val NEEDED_DETAIL = "You need your 12 recovery words to restore this backup on any phone. Save them first."
    const val NEEDED_WRITE = "Show and write down"
    const val NEEDED_QUIET = "To restore, you'll need your 12 recovery words."
    const val SHOW_MINE = "Show my words"
}

/**
 * What each of the 12 cells draws (P21.8b): the word once [revealed], else nothing. A hidden word is never put on
 * screen at all (not drawn and then blurred, which older phones cannot blur), so a glance or a screenshot before
 * Show gets only the numbers.
 */
internal fun wordCells(words: List<String>, revealed: Boolean): List<String?> =
    if (revealed) words else List(words.size) { null }

/** "I've written them down" is for words that were seen: only once they are shown, and not while a file is saved. */
internal fun wroteDownEnabled(revealed: Boolean, busy: Boolean): Boolean = revealed && !busy

/**
 * The 12 words in two columns (P19.3, plan G3; Backup board, P21.8b): hidden until **Show the words**. The ways to keep
 * them are [RecoveryWordsActions], which stay at the bottom of the screen (F26). Whether they are shown is the flow's
 * (F21), so it goes when the words do. The words are the wordlist's own strings and are not kept by this screen.
 *
 * A secret screen (DESIGN principles 3 and 4): nothing here animates, in or out, and nothing reads a word to move. A
 * lock removes it with its page in the same frame.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecoveryWordsPanel(
    words: List<String>,
    secretName: String,
    revealed: Boolean,
    onReveal: () -> Unit,
    saveFailed: Boolean = false,
    /** Another explanation under the title (decoy setup, P19.6); null: the usual one. */
    title: String = RecoveryWordsText.TITLE,
    body: String? = null,
    /** False where the page's main button shows them (Ember: [ShowOrWroteDown]). */
    showHere: Boolean = !emberUi(),
) {
    val scheme = MaterialTheme.colorScheme
    // Tight, so that the words, their note and the buttons under them fit one screen at the usual text size (F26).
    Title(title)
    Text(
        body ?: RecoveryWordsText.body(secretName),
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
    )
    if (saveFailed) NoticeCard(RecoveryWordsText.SAVE_FAILED, tone = Tone.ERROR, modifier = Modifier.padding(bottom = 8.dp))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val cells = wordCells(words, revealed)
        Surface(
            // Ember (Android): the words on a surface-1 card with 24 dp corners; else the old container.
            color = if (emberUi()) Ember.colors.surface1 else scheme.surfaceContainer,
            shape = if (emberUi()) EmberShapes.Lg else MaterialTheme.shapes.extraLarge,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (revealed) Modifier else Modifier.clearAndSetSemantics { contentDescription = RecoveryWordsText.HIDDEN }),
        ) {
            Box(Modifier.padding(12.dp)) {
                WordGrid(count = cells.size) { i, cellModifier ->
                    Surface(color = scheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = cellModifier) {
                        Row(Modifier.padding(vertical = 8.dp, horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", modifier = Modifier.widthIn(min = 26.dp), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                            val word = cells[i]
                            if (word != null) {
                                Text(word, style = MaterialTheme.typography.titleMedium)
                            } else {
                                // A soft bar where the word goes: no letters, so it gives nothing away, blurred or not.
                                Box(
                                    Modifier
                                        .padding(vertical = 4.dp)
                                        .size(width = 64.dp, height = 14.dp)
                                        .blur(3.dp)
                                        .background(scheme.onSurfaceVariant.copy(alpha = 0.35f), CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!revealed && showHere) {
            TonalAction(RecoveryWordsText.SHOW, onReveal, Modifier.widthIn(max = 280.dp).padding(horizontal = 24.dp), icon = VaultIcons.Visibility)
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp, start = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(VaultIcons.Info, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Text(RecoveryWordsText.KEEP_NOTE, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

/**
 * The ways to keep the words (P19.3, P19.2), under [RecoveryWordsPanel]: "I've written them down" (no typing back), then
 * "Save as a file" beside "Skip for now" or "Cancel", then "Don't keep them on this phone". The two that say the owner
 * has the words, or let them go, wait for Show (F27).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecoveryWordsActions(
    revealed: Boolean,
    onReveal: () -> Unit,
    onWroteDown: () -> Unit,
    onSaveFile: () -> Unit,
    onSkip: (() -> Unit)? = null,
    /** P19.8: "Don't keep them on this phone"; runs only after both confirmations. Null: no button. */
    onDontKeep: (() -> Unit)? = null,
    /** Settings' page: leave without saying how they are kept. */
    onCancel: (() -> Unit)? = null,
    busy: Boolean = false,
    /** P27.4 (S10): the decoy's words page says what onboarding's does: "Later", "Remove from this phone". */
    skipLabel: String = RecoveryWordsText.SKIP,
    dontKeepLabel: String = RecoveryWordsText.DONT_KEEP,
) {
    // DESIGN principle 2: the one gradient button. The other ways are quiet, side by side when they fit.
    if (emberUi()) ShowOrWroteDown(revealed, busy, onReveal, onWroteDown)
    else PrimaryAction(RecoveryWordsText.WROTE_DOWN, onWroteDown, icon = VaultIcons.Check, enabled = wroteDownEnabled(revealed, busy))
    var confirming by remember { mutableIntStateOf(0) }
    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center) {
        QuietAction(if (busy) "Saving…" else RecoveryWordsText.SAVE_FILE, onSaveFile, enabled = !busy, color = MaterialTheme.colorScheme.primary)
        if (onSkip != null) QuietAction(skipLabel, onSkip, enabled = !busy)
        if (onCancel != null) QuietAction("Cancel", onCancel)
    }
    if (onDontKeep != null) {
        QuietAction(dontKeepLabel, { confirming = 1 }, enabled = wroteDownEnabled(revealed, busy))
        RemoveWordsConfirm(stage = confirming, onNext = { confirming = 2 }, onRemove = { confirming = 0; onDontKeep() }, onBack = { confirming = 0 })
    }
}

/** "Skip saving your words?" (plan G5): Skip goes on with the words not saved; Go back shows the same words. */
@Composable
internal fun SkipWordsDialog(onSkip: () -> Unit, onBack: () -> Unit, text: String = RecoveryWordsText.SKIP_BODY) {
    // P21.4: the B2 dialog. Going back to the words is the filled answer; Skip is the quiet way on.
    VaultDialog(
        title = RecoveryWordsText.SKIP_TITLE,
        onDismiss = onBack,
        confirm = DialogAction(RecoveryWordsText.SKIP_BACK, onBack, DialogStyle.FILLED),
        dismiss = DialogAction(RecoveryWordsText.SKIP_CONFIRM, onSkip),
        text = text,
        icon = VaultIcons.Key,
        tone = Tone.WARN,
    )
}

/**
 * Ember's one main button under the words (P36.10): "Show the words", then "I've written them down". A tap by mistake
 * does nothing: each waits a moment after it comes up. The PIN pad's OK was where this button is, so a quick extra tap
 * there would show the words by itself.
 */
@Composable
internal fun ShowOrWroteDown(shown: Boolean, busy: Boolean, onReveal: () -> Unit, onWroteDown: () -> Unit) {
    var settled by remember(shown) { mutableStateOf(false) }
    LaunchedEffect(shown) {
        kotlinx.coroutines.delay(WROTE_DOWN_WAIT_MS)
        settled = true
    }
    if (shown) PrimaryAction(RecoveryWordsText.WROTE_DOWN, onWroteDown, enabled = settled && wroteDownEnabled(shown, busy))
    else PrimaryAction(RecoveryWordsText.SHOW, onReveal, enabled = settled && !busy)
}

/** The steps of [RecoveryWordsScreen] that show the words themselves: nothing arrives there (a secret screen). */
internal fun wordsOnScreen(step: WordsStep): Boolean = step == WordsStep.SHOW || step == WordsStep.SAVING_FILE

/**
 * Settings > Recovery words (P19.4; Backup board, P21.8b): the secret first, the current pattern or PIN (never the
 * fingerprint, plan G8), then the words, hidden until Show, with "I've written them down" and "Save as a file"; either
 * marks them saved. A vault made before P19.1 keeps none.
 */
@Composable
fun RecoveryWordsScreen(
    flow: com.cairnlabs.core.recovery.RecoveryWordsFlow,
    background: BackgroundSignal,
    showTrail: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Outside key(step), so saving a file (another step) keeps the same buttons.
    val actions: (@Composable ColumnScope.() -> Unit)? = if (wordsOnScreen(flow.step) && flow.words != null) {
        {
            RecoveryWordsActions(
                revealed = flow.wordsShown,
                onReveal = flow::showWords,
                onWroteDown = flow::wroteDown,
                onSaveFile = flow::saveAsFile,
                onDontKeep = flow::dontKeep,
                onCancel = onDone,
                busy = flow.step == WordsStep.SAVING_FILE,
            )
        }
    } else {
        null
    }
    StepColumn(modifier, actions = actions) {
        androidx.compose.runtime.key(flow.step) {
            // The other steps arrive; the words do not (principle 3).
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = if (wordsOnScreen(flow.step)) Modifier else Modifier.arrive(),
            ) {
                when (flow.step) {
                    WordsStep.NOT_KEPT -> Outcome(VaultIcons.Info, Tone.INFO, RecoveryWordsText.TITLE, RecoveryWordsText.NOT_KEPT, onDone)
                    WordsStep.CURRENT, WordsStep.CHECKING -> {
                        // P26.4 (M4): a full-screen flow: ✕ and a title, the shared pad under it.
                        FlowHeader("Enter your ${flow.secretName}", onDone)
                        Current(flow, background, showTrail, onDone)
                    }
                    WordsStep.SHOW, WordsStep.SAVING_FILE -> {
                        val words = flow.words
                        if (words != null) {
                            RecoveryWordsPanel(
                                words = words,
                                secretName = flow.secretName,
                                revealed = flow.wordsShown,
                                onReveal = flow::showWords,
                                saveFailed = flow.saveFailed,
                            )
                        }
                    }
                    WordsStep.REMOVED -> Outcome(VaultIcons.CheckCircle, Tone.OK, RecoveryWordsText.REMOVED_TITLE, RecoveryWordsText.REMOVED_BODY, onDone)
                    WordsStep.DONE -> Outcome(VaultIcons.CheckCircle, Tone.OK, "Your words are saved", RecoveryWordsText.DONE, onDone)
                }
            }
        }
    }
}

/** An end step: the icon, what is now true, and Done. */
@Composable
private fun Outcome(icon: ImageVector, tone: Tone, title: String, body: String, onDone: () -> Unit) {
    Spacer(Modifier.height(48.dp))
    HeroIcon(icon, tone = tone)
    Spacer(Modifier.height(24.dp))
    Title(title)
    Body(body)
    Spacer(Modifier.height(20.dp))
    PrimaryAction("Done", onDone)
}

/**
 * On every backup page (P19.5, plan G7): while the words are not saved, the reason no backup can be made and the two
 * ways to save them (both open Recovery words, after the pattern or PIN); once saved, one quiet line and a link.
 * The buttons and the link move to their own line when there is no room beside (P21.8a, large text).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WordsNeededBlock(wordsSaved: Boolean, onWords: () -> Unit, modifier: Modifier = Modifier) {
    if (!wordsSaved) {
        NoticeCard(
            text = RecoveryWordsText.NEEDED_TITLE,
            detail = RecoveryWordsText.NEEDED_DETAIL,
            icon = VaultIcons.Key,
            tone = Tone.ERROR,
            // P26.4 (M3): a standard card: one primary button and a quiet text one, not two text links off the column.
            action = {
                Column(Modifier.fillMaxWidth()) {
                    PrimaryAction(RecoveryWordsText.NEEDED_WRITE, onWords)
                    QuietAction(RecoveryWordsText.SAVE_FILE, onWords, Modifier.fillMaxWidth())
                }
            },
            modifier = modifier,
        )
    } else {
        FlowRow(modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                RecoveryWordsText.NEEDED_QUIET,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            // No side padding: on its own line it starts where the sentence does.
            VaultTextButton(onClick = onWords, contentPadding = PaddingValues(vertical = 8.dp)) { Text(RecoveryWordsText.SHOW_MINE) }
        }
    }
}

/**
 * The two confirmations before "Don't keep them on this phone" (P19.8; P21.8b: the B2 dialog). [stage] 1: what it
 * means, Continue or Go back; stage 2, in rose: it can't be undone, Remove for good or Go back. 0 shows nothing. Back
 * or a tap outside is Go back.
 */
@Composable
internal fun RemoveWordsConfirm(stage: Int, onNext: () -> Unit, onRemove: () -> Unit, onBack: () -> Unit) {
    when (stage) {
        1 -> VaultDialog(
            title = RecoveryWordsText.REMOVE_1_TITLE,
            onDismiss = onBack,
            confirm = DialogAction(RecoveryWordsText.REMOVE_1_CONTINUE, onNext, DialogStyle.FILLED),
            dismiss = DialogAction(RecoveryWordsText.SKIP_BACK, onBack),
            text = RecoveryWordsText.REMOVE_1_BODY,
            icon = VaultIcons.Warning,
            tone = Tone.WARN,
        )
        2 -> VaultDialog(
            title = RecoveryWordsText.REMOVE_2_TITLE,
            onDismiss = onBack,
            confirm = DialogAction(RecoveryWordsText.REMOVE_2_CONFIRM, onRemove, DialogStyle.DANGER),
            dismiss = DialogAction(RecoveryWordsText.SKIP_BACK, onBack),
            text = RecoveryWordsText.REMOVE_2_BODY,
            icon = VaultIcons.Warning,
            tone = Tone.ERROR,
        )
        else -> Unit
    }
}
