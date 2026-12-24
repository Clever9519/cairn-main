package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.upgrade.UpgradeFlow
import com.cairnlabs.core.upgrade.UpgradeStep

/**
 * The one-time upgrade to the new vault format (P14.7), shown right after the
 * unlock that opened a v1 vault. [background] stops it if the app leaves the
 * screen; [onTurnOnFingerprint] is offered at the end when fingerprint unlock
 * was on before.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UpgradeScreen(
    flow: UpgradeFlow,
    background: BackgroundSignal,
    keepScreenOn: (Boolean) -> Unit,
    onTurnOnFingerprint: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(flow) {
        val remove = background { flow.cancel() }
        onDispose { remove() }
    }
    DisposableEffect(flow.step == UpgradeStep.RUNNING) {
        keepScreenOn(flow.step == UpgradeStep.RUNNING)
        onDispose { keepScreenOn(false) }
    }
    // P21.4: no board for the upgrade; built from the B2 pieces in the setup's style, with its step bar.
    StepColumn(modifier) {
        upgradeStepPlace(flow.step)?.let { StepBar(it) }
        key(flow.step) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    UpgradeStep.INTRO -> Intro(flow)
                    UpgradeStep.PHRASE -> Phrase(flow)
                    UpgradeStep.NEW_PHRASE -> NewPhrase(flow)
                    UpgradeStep.CONFIRM_NEW_PHRASE -> ConfirmNewPhrase(flow)
                    UpgradeStep.CHECKING -> Working("Checking", "This takes a few seconds.")
                    UpgradeStep.UNREADABLE -> Unreadable(flow)
                    UpgradeStep.NO_SPACE -> NoSpace(flow)
                    UpgradeStep.RUNNING -> Running(flow)
                    UpgradeStep.DONE -> Done(flow, onTurnOnFingerprint)
                    UpgradeStep.FAILED -> Failed(flow)
                }
            }
        }
    }
}

/** Where the upgrade is, for its step bar: the old words, the new ones, typing them back, the copy (P21.4). */
internal fun upgradeStepPlace(step: UpgradeStep): StepPlace? = when (step) {
    UpgradeStep.PHRASE -> StepPlace(0, 4)
    UpgradeStep.NEW_PHRASE -> StepPlace(1, 4)
    UpgradeStep.CONFIRM_NEW_PHRASE -> StepPlace(2, 4)
    UpgradeStep.CHECKING, UpgradeStep.UNREADABLE, UpgradeStep.NO_SPACE, UpgradeStep.RUNNING -> StepPlace(3, 4)
    UpgradeStep.INTRO, UpgradeStep.DONE, UpgradeStep.FAILED -> null
}

/** Roughly how long, from the bytes: about 40 MB a second on a mid-range phone, rounded up to whole minutes. */
internal fun upgradeEstimate(bytes: Long): String {
    val minutes = (bytes / (40L * 1024 * 1024 * 60)) + 1
    return if (minutes <= 1) "about a minute" else "about $minutes minutes"
}

@Composable
private fun Intro(flow: UpgradeFlow) {
    StepPage(VaultIcons.Shield, "A one-time upgrade", actions = {
        PrimaryAction("Continue", flow::start)
        QuietAction("Not now", flow::cancel)
    }) {
        StepWords(
            "This version of the app keeps your vault in a newer, stronger format. Your " +
                "${if (flow.itemCount == 1) "item is" else "${flow.itemCount} items are"} copied into it once, which " +
                "takes ${upgradeEstimate(flow.totalBytes)}. Your pattern or PIN stays the same.",
        )
        StepWords(
            "You will need your recovery words. Keep the app open until it is done: leaving it stops the upgrade, " +
                "safely, and it starts again the next time you unlock.",
        )
    }
}

/** The title and the line over the word slots; small in the new look, so slots, keypad and buttons fit (F26). */
@Composable
private fun WordsTitle(text: String) = if (emberUi()) EntryTitle(text) else Title(text)

@Composable
private fun WordsBody(text: String) = if (emberUi()) EntryBody(text) else Body(text)

@Composable
private fun Phrase(flow: UpgradeFlow) {
    if (!emberUi()) Spacer(Modifier.height(16.dp))
    Eyebrow("Recovery words")
    WordsTitle("Your recovery words")
    when {
        flow.invalidPhrase -> NoticeCard(
            INVALID_WORDS_TEXT,
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        flow.wrongPhrase -> NoticeCard(
            "These words do not open this vault. Check each one against your paper.",
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        else -> WordsBody("The twelve words you wrote down when you set up the vault. The upgraded vault uses the same ones.")
    }
    TwelveWordEntry(
        wrong = emptySet(),
        submitLabel = "Continue",
        onSubmit = flow::phraseEntered,
        secondary = { QuietAction("I don't have my words", flow::noPhrase) },
        shakeOn = if (flow.invalidPhrase || flow.wrongPhrase) (flow.invalidPhrase to flow.wrongPhrase) else null,
    )
}

@Composable
private fun NewPhrase(flow: UpgradeFlow) {
    val words = flow.newWords ?: return
    Spacer(Modifier.height(16.dp))
    Eyebrow("New recovery words")
    Title("Write down your new recovery words")
    Body(
        "On paper, in this order. They replace your old words, which will no longer open the vault. They are the only " +
            "way back in if you forget your pattern or PIN or lose this phone. Never store the words on this phone.",
    )
    Spacer(Modifier.height(8.dp))
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.padding(14.dp)) {
            WordGrid(count = words.size) { i, cellModifier ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = cellModifier) {
                    Row(Modifier.padding(vertical = 12.dp, horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", modifier = Modifier.widthIn(min = 26.dp), style = MaterialTheme.typography.labelLarge, color = if (emberUi()) Ember.colors.textSecondary else MaterialTheme.colorScheme.primary)
                        if (emberUi()) SlotText(words[i], MaterialTheme.typography.titleMedium) else Text(words[i], style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(24.dp))
    PrimaryAction("I've written it down", flow::newPhraseWrittenDown, icon = VaultIcons.Check)
    QuietAction("I found my old words", flow::backToPhrase)
}

@Composable
private fun ConfirmNewPhrase(flow: UpgradeFlow) {
    val wrong = flow.wrongPositions
    if (!emberUi()) Spacer(Modifier.height(16.dp))
    WordsTitle("Type your new words back")
    if (wrong.isNotEmpty()) {
        NoticeCard(wrongWordsText(wrong), tone = Tone.ERROR, modifier = Modifier.padding(bottom = 12.dp))
    } else {
        WordsBody("All twelve, in order, so a copying mistake is caught now and not on the day you need them.")
    }
    TwelveWordEntry(
        wrong = wrong,
        submitLabel = "Check",
        onSubmit = { flow.checkNewPhrase(it) },
        secondary = { QuietAction("Show the words", flow::showNewPhraseAgain) },
        shakeOn = wrong.takeIf { it.isNotEmpty() },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Working(title: String, body: String) {
    Spacer(Modifier.height(96.dp))
    BusyIndicator(Modifier.size(72.dp))
    Spacer(Modifier.height(28.dp))
    Title(title)
    Body(body)
}

@Composable
private fun Unreadable(flow: UpgradeFlow) {
    val n = flow.unreadable.size
    StepPage(VaultIcons.Warning, if (n == 1) "1 item cannot be opened" else "$n items cannot be opened", Tone.ERROR, barred = true, actions = {
        PrimaryAction("Leave ${if (n == 1) "it" else "them"} out and continue", flow::leaveOutUnreadable)
        QuietAction("Stop", flow::cancel)
    }) {
        StepWords(
            "The upgrade can continue without ${if (n == 1) "it" else "them"}; everything else comes across. If you stop, " +
                "nothing has been changed and your vault stays as it is.",
        )
    }
}

@Composable
private fun NoSpace(flow: UpgradeFlow) {
    val mb = { b: Long -> (b + 1_048_575) / 1_048_576 }
    StepPage(VaultIcons.Warning, "Not enough free space", Tone.ERROR, barred = true, actions = {
        PrimaryAction("Try again", flow::checkSpaceAgain)
        QuietAction("Not now", flow::cancel)
    }) {
        StepWords(
            "The upgrade needs room for a second copy while it works: about ${mb(flow.neededBytes)} MB, and " +
                "${mb(flow.availableBytes)} MB is free. Free up about ${mb(flow.neededBytes - flow.availableBytes)} MB " +
                "on this phone, then try again. Nothing has been changed.",
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Running(flow: UpgradeFlow) {
    Spacer(Modifier.height(56.dp))
    val progress by animateFloatAsState(flow.progress, VaultMotion.progress(), label = "upgrade")
    ProgressRing({ progress }, label = "${(flow.progress.coerceIn(0f, 1f) * 100).toInt()}%")
    Spacer(Modifier.height(20.dp))
    Title("Upgrading your vault")
    Body("Keep the app open. If it closes, your vault is safe and the upgrade starts again next time.")
}

@Composable
private fun Done(flow: UpgradeFlow, onTurnOnFingerprint: (() -> Unit)?) {
    val offer = flow.fingerprintWasOn && onTurnOnFingerprint != null
    StepPage(VaultIcons.CheckCircle, "Your vault is upgraded", Tone.OK, actions = {
        PrimaryAction("Open the vault", flow::openVault)
        if (offer) QuietAction("Open and turn on ${com.cairnlabs.core.unlock.BiometricWords.now.name}", { flow.openVault(); onTurnOnFingerprint?.invoke() })
    }) {
        StepWords("Everything was copied and checked, and the old copy was removed.")
        if (offer) StepWords("${com.cairnlabs.core.unlock.BiometricWords.now.unlock} is off for now. Turn it on again in Vault › Unlock and lock, or now.")
    }
}

@Composable
private fun Failed(flow: UpgradeFlow) {
    StepPage(VaultIcons.Warning, "The upgrade stopped", Tone.ERROR, actions = { PrimaryAction("OK", flow::cancel) }) {
        StepWords("Your vault is as it was. It will try again the next time you unlock.")
    }
}
