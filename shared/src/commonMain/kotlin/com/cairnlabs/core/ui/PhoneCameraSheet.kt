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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.ui.theme.VaultIcons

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
    VaultSheet(onDismiss = onStay) {
        IconTile(VaultIcons.MobileCamera, Tone.INFO, size = 56.dp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(14.dp))
        Text(PhoneCameraSheetText.TITLE, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(PhoneCameraSheetText.BODY, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(dontShowAgain, role = Role.Checkbox) { dontShowAgain = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = dontShowAgain, onCheckedChange = null)
            Spacer(Modifier.width(12.dp))
            Text(PhoneCameraSheetText.DONT_SHOW, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PrimaryAction(PhoneCameraSheetText.OPEN, onClick = { onOpen(dontShowAgain) })
            QuietAction(PhoneCameraSheetText.STAY, onClick = onStay, modifier = Modifier.fillMaxWidth())
        }
    }
}
