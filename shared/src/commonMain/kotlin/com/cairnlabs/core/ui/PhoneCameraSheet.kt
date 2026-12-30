package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.material3.CheckboxDefaults
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.emberUi

/**
 * The phone camera sheet's words (P8.17; shortened in P21.6 to Owner's one line, from the Camera board). The same
 * for a photo and a video. Only the words changed: the 60 s grace for a photo and the P8.7 rule for a video (no time
 * limit while it records, a lock and a deleted video when the screen turns off) are enforced as before.
 */
internal object PhoneCameraSheetText {
    const val TITLE = "Use your phone's camera"
    const val BODY =
        "Your phone maker's own camera gives you its sharpest photos and every mode it has. " +
            "What you take comes straight back into the vault."
    const val DONT_SHOW = "Don't show this again"
    const val OPEN = "Open phone camera"
    const val STAY = "Cancel"

    /** P36.21, asked for by Owner 2026-12-24: after each shot, before the phone's camera opens for the next one. */
    fun saved(mode: CaptureMode): String = when (mode) {
        CaptureMode.PHOTO -> "Photo saved to your vault"
        CaptureMode.VIDEO -> "Video saved to your vault"
    }
}

/** A tick and [PhoneCameraSheetText.saved], on the black cover between two phone-camera shots. It stands still. */
@Composable
internal fun PhoneShotSaved(mode: CaptureMode) {
    Column(
        Modifier.padding(horizontal = 32.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(VaultIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
        Text(
            PhoneCameraSheetText.saved(mode),
            style = if (emberUi()) Ember.type.screenTitle else MaterialTheme.typography.headlineSmall,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * P8.17: shown over the vault camera before the phone camera's first photo, and its first video, in each run of the
 * app, unless "Explain before the phone's camera opens" is off. "Open phone camera" is the one gradient button;
 * Cancel and Back keep the vault camera. A [VaultSheet], a window of this app, so it inherits FLAG_SECURE.
 * [mode] is what the phone camera will take; the words are the same for both.
 */
@Composable
internal fun PhoneCameraSheet(
    @Suppress("UNUSED_PARAMETER") mode: CaptureMode,
    onOpen: (dontShowAgain: Boolean) -> Unit,
    onStay: () -> Unit,
) {
    // "Don't show this again" is kept only if the owner goes on to open the phone camera.
    var dontShowAgain by remember { mutableStateOf(false) }
    // Ember (Android only): a coral tint circle (it is about capturing), Ember's title and body, an Ember checkbox.
    val ember = emberUi()
    VaultSheet(onDismiss = onStay) {
        if (ember) {
            EmberTintCircle(VaultIcons.MobileCamera, Ember.colors.tints.coral, size = 56.dp, modifier = Modifier.padding(top = 4.dp))
        } else {
            IconTile(VaultIcons.MobileCamera, Tone.INFO, size = 56.dp, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(if (ember) 16.dp else 14.dp))
        Text(PhoneCameraSheetText.TITLE, style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            PhoneCameraSheetText.BODY,
            style = if (ember) Ember.type.body else MaterialTheme.typography.bodyLarge,
            color = if (ember) Ember.colors.textSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(dontShowAgain, role = Role.Checkbox) { dontShowAgain = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ember) {
                // Checked is the inverse fill with its tick; the empty box keeps 3:1 (principles.md "Contrast").
                val c = Ember.colors
                Checkbox(
                    checked = dontShowAgain,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = c.inverse, checkmarkColor = c.onInverse, uncheckedColor = c.toggleOffEdge),
                )
            } else {
                Checkbox(checked = dontShowAgain, onCheckedChange = null)
            }
            Spacer(Modifier.width(12.dp))
            Text(PhoneCameraSheetText.DONT_SHOW, style = if (ember) Ember.type.body else MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PrimaryAction(PhoneCameraSheetText.OPEN, onClick = { onOpen(dontShowAgain) })
            QuietAction(PhoneCameraSheetText.STAY, onClick = onStay, modifier = Modifier.fillMaxWidth())
        }
    }
}
