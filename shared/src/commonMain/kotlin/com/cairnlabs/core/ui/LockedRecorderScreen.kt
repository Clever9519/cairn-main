package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.text.font.FontFamily
import com.cairnlabs.core.ui.theme.VaultTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberSecondaryPill
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.LocalAppearance
import com.cairnlabs.core.ui.ember.ThemeMode
import com.cairnlabs.core.ui.ember.emberUi

/** The locked recorder's own words (P23.4), kept here so the tests and the help agree. */
object LockedRecorderText {
    /** After each recording, as the locked camera says after each capture. */
    const val UNLOCK_TO_HEAR = "Unlock to hear it in the vault."
    const val SAVED = "Saved. $UNLOCK_TO_HEAR"

    /** P32.4: under the waveform the whole time, as the locked camera's [LockedCameraText.BADGE] under its shutter. */
    const val BADGE = "Locked · unlock to hear these in the vault"
    const val NO_VAULT = "Set up the vault first. Open the app to make one; then the recorder works here."
    const val NOT_READY = "Set up the vault first: open the app and unlock it once; then the recorder works here."

    /** P24.5: the Record shortcut opened without Pro. */
    const val NEEDS_PRO = "Recording from your home screen is part of Pro."
    const val DENIED = "The microphone is not allowed. Unlock your phone, then open Record again to allow it."
    const val FAILED = "The recording stopped by error and was not saved."
    const val RECORD_ANOTHER = "Record another"
    const val DONE = "Done"
}

/**
 * P32.4: the locked recorder's theme is the vault's: the phone's light or dark setting (as `VaultApp`) and the bundled
 * [font]. [lightBars] is told whether the bar icons should be dark-on-light. The locked camera stays dark (P8.2).
 */
@Composable
fun LockedRecorderTheme(font: FontFamily?, lightBars: (Boolean) -> Unit, content: @Composable () -> Unit) {
    if (emberUi()) {
        EmberLockedRecorderTheme(font, lightBars, content)
        return
    }
    val dark = isSystemInDarkTheme()
    SideEffect { lightBars(!dark) }
    VaultTheme(dark = dark, font = font, content = content)
}

/**
 * Ember (Android only): as the vault's recorder, the person's Light / Dark / System choice (Settings > Appearance),
 * read from [LocalAppearance], which the window's `EmberRoot` provides; the phone's setting when there is none.
 */
@Composable
private fun EmberLockedRecorderTheme(font: FontFamily?, lightBars: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val phone = isSystemInDarkTheme()
    val dark = when (LocalAppearance.current?.mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM, null -> phone
    }
    SideEffect { lightBars(!dark) }
    VaultTheme(dark = dark, font = font, content = content)
}

/** The problem lines for the locked recorder: no vault is open, so none of them speaks of one locking. */
internal fun lockedRecorderProblemText(problem: RecorderProblem): String = when (problem) {
    RecorderProblem.NO_PERMISSION -> LockedRecorderText.DENIED
    RecorderProblem.COULD_NOT_START -> recorderProblemText(problem)
    RecorderProblem.FAILED, RecorderProblem.LOCKED -> LockedRecorderText.FAILED
    RecorderProblem.CANNOT_SEAL -> LockedRecorderText.NOT_READY
    RecorderProblem.STOPPED_EARLY, RecorderProblem.PHONE_FULL -> recorderProblemText(problem) + " " + LockedRecorderText.UNLOCK_TO_HEAR
}

/**
 * The locked recorder (P23.4, "Capture while locked"): the vault's recorder screen ([RecorderScreen], `locked`),
 * recording straight into the locked inbox, then a Saved page with Record another and Done. Name, note and favourite
 * are not offered. [start] says whether there is a vault to seal into ([LockedCameraStart], as the locked camera).
 */
@Composable
fun LockedRecorderScreen(
    start: LockedCameraStart,
    model: AudioRecorderModel?,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    /** False until the window may record (a cold start's launch sweep has not run yet): a blank screen, nothing started. */
    ready: Boolean = true,
    /** P24.5: Open the app, on [LockedCameraStart.NEEDS_PRO]: the unlock, then the Pro sheet. */
    onOpenApp: () -> Unit = onClose,
) {
    if (start == LockedCameraStart.NEEDS_PRO) {
        LockedRecorderMessage(LockedRecorderText.NEEDS_PRO, onClose, open = onOpenApp)
        return
    }
    if (!ready) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
        return
    }
    if (start != LockedCameraStart.READY || model == null) {
        LockedRecorderMessage(if (start == LockedCameraStart.NO_VAULT) LockedRecorderText.NO_VAULT else LockedRecorderText.NOT_READY, onClose)
        return
    }
    // The recordings this screen has already said "Saved" for; the recorder page shows again for Record another.
    var shown by remember { mutableIntStateOf(model.savedCount) }
    if (model.savedCount > shown) {
        LockedRecorderSaved(
            // It may have stopped by itself: then why, beside that it is saved.
            text = model.problem?.let(::lockedRecorderProblemText) ?: LockedRecorderText.SAVED,
            onAnother = { shown = model.savedCount },
            onDone = onClose,
        )
    } else {
        // RecorderScreen starts recording as it opens, and calls this once the recording has ended.
        RecorderScreen(model, onClose = { if (model.savedCount <= shown) onClose() }, onOpenSettings = onOpenSettings, locked = true)
    }
}

@Composable
private fun LockedRecorderSaved(text: String, onAnother: () -> Unit, onDone: () -> Unit) {
    if (emberUi()) {
        EmberLockedRecorderPage(text, saved = true) {
            PrimaryAction(LockedRecorderText.RECORD_ANOTHER, onAnother, Modifier.fillMaxWidth(), icon = VaultIcons.MicFilled)
            EmberSecondaryPill(LockedRecorderText.DONE, onDone, Modifier.fillMaxWidth())
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(scheme.surface).safeDrawingPadding().padding(16.dp)) {
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(VaultIcons.MicFilled, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(48.dp))
            Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            PrimaryAction(LockedRecorderText.RECORD_ANOTHER, onAnother, Modifier.fillMaxWidth(), icon = VaultIcons.MicFilled)
            VaultTextButton(onClick = onDone) { Text(LockedRecorderText.DONE) }
        }
    }
}

@Composable
private fun LockedRecorderMessage(text: String, onClose: () -> Unit, open: (() -> Unit)? = null) {
    if (emberUi()) {
        EmberLockedRecorderPage(text, saved = false) {
            if (open != null) {
                PrimaryAction(LockedCameraText.OPEN_APP, open, Modifier.fillMaxWidth())
                EmberSecondaryPill("Close", onClose, Modifier.fillMaxWidth())
            } else {
                PrimaryAction("Close", onClose, Modifier.fillMaxWidth())
            }
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(scheme.surface).safeDrawingPadding().padding(16.dp)) {
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            if (open != null) PrimaryAction(LockedCameraText.OPEN_APP, open)
            VaultTextButton(onClick = onClose) { Text("Close") }
        }
    }
}

/**
 * Ember (Android only): the locked recorder's Saved and message pages on the canvas: a coral microphone circle,
 * the words, then full-width pills with one primary (components.md 32 and 35).
 */
@Composable
private fun EmberLockedRecorderPage(text: String, saved: Boolean, actions: @Composable () -> Unit) {
    val c = Ember.colors
    Box(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().padding(16.dp)) {
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EmberTintCircle(VaultIcons.MicFilled, c.tints.coral, size = 64.dp)
            Spacer(Modifier.height(20.dp))
            Text(text, style = if (saved) Ember.type.screenTitle else Ember.type.body, color = c.textPrimary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(32.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
        }
    }
}
