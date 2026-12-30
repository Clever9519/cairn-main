package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.engine.VaultUnrepairableException
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.unlock.LockoutPolicy
import com.cairnlabs.core.unlock.RepairError
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.RepairStep
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockStep
import kotlinx.coroutines.delay
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberUi

/**
 * The unlock screen (P5.3; redesigned P8.3). [onRepair] opens the
 * recovery-phrase reset for the given reason: "forgot" from the pad, or one of
 * the problem screens.
 */
@Composable
fun UnlockScreen(
    flow: UnlockFlow,
    background: BackgroundSignal,
    onRepair: (RepairReason) -> Unit,
    modifier: Modifier = Modifier,
    showTrail: Boolean = true,
    /** A line above the pad, such as "Unlock to save 3 items into the vault." (P9.2). */
    note: String? = null,
    /** The name and mark at the top: the disguise's while one is on (P21 review, question 24). */
    look: AppLook = AppLook.Own,
    /** P36.12: true while the lock screen's orange door is behind the phone's own icons at the top. */
    onLightGround: (Boolean) -> Unit = {},
) {
    val padUp = flow.step == UnlockStep.ENTER || flow.step == UnlockStep.CHECKING
    // Ember: the cat's door, never under a disguise.
    val door = if (emberUi() && look.showCat && padUp) remember { LockDoor() } else null
    StepColumn(Modifier.lockDoor(door, onLightGround).then(modifier), centerVertically = padUp) {
        when (flow.step) {
            UnlockStep.ENTER, UnlockStep.CHECKING -> Pad(flow, background, onRepair, showTrail, note, look, door)
            UnlockStep.KEY_GONE -> Problem(
                icon = VaultIcons.Key,
                title = KEY_GONE_TITLE,
                body = KEY_GONE_BODY,
                onRepair = { onRepair(RepairReason.KEY_GONE) },
                onBack = flow::backToPad,
            )
            UnlockStep.DAMAGED -> Problem(
                icon = VaultIcons.Warning,
                title = DAMAGED_TITLE,
                body = DAMAGED_BODY,
                onRepair = { onRepair(RepairReason.DAMAGED) },
                onBack = flow::backToPad,
            )
            UnlockStep.ROLLBACK -> Problem(
                icon = VaultIcons.Warning,
                title = ROLLBACK_TITLE,
                body = ROLLBACK_BODY,
                onRepair = { onRepair(RepairReason.ROLLBACK) },
                onBack = flow::backToPad,
            )
        }
    }
}

@Composable
private fun Pad(flow: UnlockFlow, background: BackgroundSignal, onRepair: (RepairReason) -> Unit, showTrail: Boolean, note: String? = null, look: AppLook = AppLook.Own, door: LockDoor? = null) {
    var remaining by remember { mutableLongStateOf(flow.remainingMs()) }
    LaunchedEffect(flow) {
        // Twice a second is enough for a countdown in seconds.
        while (true) {
            remaining = flow.remainingMs()
            delay(500)
        }
    }
    val pattern = flow.kind == UnlockKind.PATTERN
    val checking = flow.step == UnlockStep.CHECKING
    val locked = remaining > 0
    val what = if (pattern) "pattern" else "PIN"
    // P5.4b: offer the fingerprint once as the screen opens (not on iPhone, P33.6), and close it if the screen goes.
    DisposableEffect(flow) {
        flow.opened()
        onDispose { flow.stop() }
    }
    val status = unlockStatus(pattern, remaining, checking, flow.tryAgain, flow.wrong, flow.failedAttempts, flow.wipeArmed)
    // P32.14: the pad is on screen from the first frame, with nothing rising. It is the screen seen most often, many
    // times a day, so it does not animate in (Emil Kowalski's frequency rule); a key pressed at once lands where it shows.

    // key(kind): switching pads wipes the old one. The cat sits inside it, so it reads the pad it is above.
    key(flow.kind) {
        val patternPad = if (pattern) rememberPatternPadState(background) else null
        val pinPad = if (pattern) null else rememberPinPadState(background)
        // P36.1: a small screen gets a smaller mark and less space, so the pad's last row shows.
        val short = LocalShortPage.current
        val ember = emberUi()
        // Ember: also under a notice or a wait, so the way in under the keys (the fingerprint) stays in view.
        val crowded = note != null || flow.fingerprintNotice != null || flow.counterWasDamaged || locked
        val snug = short || (ember && (crowded || LocalPageHeight.current < SNUG_LOCK_BELOW))
        if (!short && !ember) Spacer(Modifier.height(8.dp))
        // DESIGN principle 4: the paws follow "digits typed > 0" or "a finger on the pattern pad", nothing else.
        // Under a disguise, its icon and name instead (P21 review, question 24): the cat would give it away.
        if (look.showCat) {
            // Ember: Photos opens out of the door behind the cat (P36.4, P36.12); it records only where that is.
            val spot = doorOf()
            Column(
                Modifier.fillMaxWidth().doorSlot(door).emberOrigin(EmberKeys.UNLOCK_CAT) { spot(it) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val size = if (ember) Modifier.size(doorCatSize(LocalPageHeight.current, crowded)) else Modifier.size(if (short) SHORT_MARK else 112.dp)
                Cat(CatPose.CoveringEyes(catCoversEyes(pinPad?.length ?: 0, patternPad?.touching == true)), size, disc = !ember)
                if (ember) DoorName(look.name, short)
            }
        } else {
            DisguisedMark(look, if (short) SHORT_MARK else 88.dp)
        }
        // Ember (Android): the name in the screen-title face, on the door when there is one; colours from the theme.
        if (!ember || !look.showCat) {
            Spacer(Modifier.height(if (short) 4.dp else 10.dp))
            Text(look.name, style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.headlineSmall)
        }
        Spacer(Modifier.height(if (ember && !snug) 10.dp else 6.dp))

        // P9.2: why the vault was opened: items shared from another app wait for this unlock.
        note?.let { NoticeCard(it, icon = VaultIcons.AddPhotoAlternate, modifier = Modifier.padding(vertical = 6.dp)) }
        flow.fingerprintNotice?.let { NoticeCard(it, tone = Tone.ERROR, modifier = Modifier.padding(vertical = 6.dp)) }
        if (flow.counterWasDamaged) {
            NoticeCard(
                COUNTER_DAMAGED,
                tone = Tone.ERROR,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }

        // One status line, a fixed height so the pad never moves.
        if (ember) LockStatusLine(status, checking, snug) else Box(Modifier.heightIn(min = 32.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                status.line,
                style = MaterialTheme.typography.bodyLarge,
                color = if (status.alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (locked) {
            // The wait as a countdown ring; the fingerprint below still works (P21.4).
            Spacer(Modifier.height(12.dp))
            ProgressRing(
                progress = { waitFraction(remaining, flow.failedAttempts, flow.counterWasDamaged) },
                label = countdown(remaining),
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(10.dp))
            Body(WAIT_TEXT, modifier = Modifier.widthIn(max = 300.dp))
        }
        status.warning?.let {
            NoticeCard(it, tone = Tone.ERROR, icon = VaultIcons.Warning, modifier = Modifier.padding(vertical = 6.dp))
        }

        Box(contentAlignment = Alignment.Center) {
            if (patternPad != null) {
                LaunchedEffect(flow.wrong) { if (flow.wrong) patternPad.showError = true }
                PatternPad(
                    state = patternPad,
                    onPattern = flow::submit,
                    showTrail = showTrail,
                    enabled = !checking && !locked,
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(12.dp),
                )
            } else if (pinPad != null) {
                LaunchedEffect(flow.wrong) { if (flow.wrong) pinPad.showError = true }
                PinPad(state = pinPad, onPin = flow::submit, enabled = !checking && !locked, showDots = !locked, compact = ember && snug)
            }
        }
    }

    // Ember says "Checking…" with its mark in the status line, so the keys get this room.
    val ember = emberUi()
    if (!ember) Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
        if (checking) BusyIndicator(Modifier.size(40.dp))
    }
    // Quiet text buttons; the fingerprint keeps its tonal pill, and works during a wait.
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (flow.fingerprintOffered) {
            val short = LocalShortPage.current
            if (ember && !short) Spacer(Modifier.height(4.dp))
            VaultTonalButton(onClick = flow::useFingerprint, enabled = !checking, modifier = if (ember) Modifier.heightIn(min = 48.dp) else Modifier) {
                Icon(VaultIcons.Fingerprint, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text("Use ${com.cairnlabs.core.unlock.BiometricWords.now.name}")
            }
            if (!ember || !short) Spacer(Modifier.height(4.dp))
        }
        // Spec v2 §2 (W-15): always here, in every install, so it says nothing about which areas exist.
        val links: @Composable () -> Unit = {
            QuietAction(if (pattern) "Use a PIN instead" else "Use a pattern instead", flow::switchKind, enabled = !checking)
            QuietAction("Forgot your $what?", { onRepair(RepairReason.FORGOT) })
        }
        if (ember) LockLinks(links) else links()
    }
}

/** P36.1: the cat, or the disguise's mark, on a short page. */
internal val SHORT_MARK = 56.dp


@Composable
private fun Problem(icon: ImageVector, title: String, body: String, onRepair: () -> Unit, onBack: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
        StepPage(icon, title, Tone.ERROR, actions = {
            PrimaryAction(USE_RECOVERY_WORDS, onRepair, icon = VaultIcons.Key)
            QuietAction("Back", onBack)
        }) { StepWords(body) }
    }
}

/** The recovery-phrase reset and repair (P5.3, decision 5). Each step arrives; the last one is gone at once. */
@Composable
fun RepairScreen(flow: RepairFlow, background: BackgroundSignal, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    StepColumn(modifier) {
        // P21.4: the step bar stays while the steps under it change.
        repairStepPlace(flow.step)?.let { StepBar(it) }
        // The warning is the same page as the entry, with the same pad (P22.13).
        key(if (flow.warned) RepairStep.ENTER else flow.step) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.arrive()) {
                when (flow.step) {
                    RepairStep.PHRASE -> RepairPhrase(flow, background, onCancel)
                    // P27.2 (S13): CHOOSE_KIND is never entered; the PIN pad comes first.
                    RepairStep.CHOOSE_KIND, RepairStep.ENTER, RepairStep.WARNINGS -> EnterSecret(
                        flow, background, confirming = false, purpose = SecretPurpose.REPAIR,
                        // As Change PIN: a refused one is said by the dots, its wait under the pad.
                        refused = flow.inUse,
                        notice = { NewSecretNotice(flow.inUse, flow.status::remainingMs, flow.status.failedAttempts, wipeArmed = false, sayInUse = false) },
                    )
                    RepairStep.CONFIRM -> EnterSecret(flow, background, confirming = true, purpose = SecretPurpose.REPAIR)
                    RepairStep.REPAIRING -> Working(repairWorkingTitle(flow.reason))
                    RepairStep.CONSENT -> Consent(flow, onCancel)
                    RepairStep.FAILED -> RepairFailed(flow, onCancel)
                }
            }
        }
    }
}

@Composable
private fun RepairPhrase(flow: RepairFlow, background: BackgroundSignal, onCancel: () -> Unit) {
    EntryTitle(
        repairTitle(flow.reason),
    )
    when (flow.error) {
        RepairError.INVALID_PHRASE -> NoticeCard(
            INVALID_WORDS_TEXT,
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        RepairError.WRONG_PHRASE -> NoticeCard(
            REPAIR_WRONG_WORDS,
            tone = Tone.ERROR,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        else -> EntryBody(REPAIR_WORDS_BODY)
    }
    // The words again after a refused choice: why, and the wait.
    NewSecretNotice(flow.inUse, flow.status::remainingMs, flow.status.failedAttempts, wipeArmed = false)
    TwelveWordEntry(
        wrong = emptySet(),
        submitLabel = "Continue",
        onSubmit = flow::phraseEntered,
        onCancel = onCancel,
        shakeOn = flow.error?.takeIf { it == RepairError.INVALID_PHRASE || it == RepairError.WRONG_PHRASE },
        busy = flow.checking,
        background = background,
    )
}

/** Where a repair is, for its step bar: the words, then the new PIN with its repeat (P27.1 S12: two steps; the re-sealing keeps the full bar). */
internal fun repairStepPlace(step: RepairStep): StepPlace? = when (step) {
    RepairStep.PHRASE -> StepPlace(0, 2)
    RepairStep.CHOOSE_KIND, RepairStep.ENTER, RepairStep.WARNINGS, RepairStep.CONFIRM -> StepPlace(1, 2)
    RepairStep.REPAIRING, RepairStep.CONSENT -> StepPlace(1, 2)
    RepairStep.FAILED -> null
}

@Composable
private fun Working(title: String) {
    Spacer(Modifier.height(96.dp))
    BusyIndicator(Modifier.size(72.dp))
    Spacer(Modifier.height(28.dp))
    Title(title)
    Body(TAKES_A_FEW_SECONDS)
}

@Composable
private fun Consent(flow: RepairFlow, onCancel: () -> Unit) {
    val n = flow.unreadableCount
    StepPage(VaultIcons.Warning, repairConsentTitle(n), Tone.ERROR, barred = true, actions = {
        PrimaryAction(repairConsentButton(n), flow::agreeToLeaveOut)
        QuietAction("Cancel", onCancel)
    }) { StepWords(repairConsentBody(n)) }
}

@Composable
private fun RepairFailed(flow: RepairFlow, onCancel: () -> Unit) {
    StepPage(VaultIcons.Error, REPAIR_FAILED_TITLE, Tone.ERROR, actions = {
        if (flow.error != RepairError.UNREPAIRABLE) PrimaryAction("Try again", flow::retry, icon = VaultIcons.RestartAlt)
        QuietAction(if (flow.error == RepairError.UNREPAIRABLE) "Back" else "Cancel", onCancel)
    }) { StepWords(repairFailedText(flow.error, flow.unrepairableReason == VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED)) }
}
