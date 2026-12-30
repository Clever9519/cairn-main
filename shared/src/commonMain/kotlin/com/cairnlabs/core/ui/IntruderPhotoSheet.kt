package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.intruder.IntruderPhoto
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/** The sheet's choices: Off, then each count the settings file can hold (P17.4). */
internal fun intruderChoices(): List<Int> = listOf(0) + AppSettings.INTRUDER_CHOICES

/** A choice's chip: "Off", "Every try", "After 3". */
internal fun intruderChipLabel(after: Int): String = when (after) {
    0 -> IntruderPhoto.OFF
    1 -> "Every try"
    else -> "After $after"
}

/**
 * Settings, Privacy and disguise, "Photo after wrong tries" (P17.4, plan E3; Privacy board, P21.8b): what it does, the
 * choice as chips (Off or after 1, 2, 3, 5 or 10 wrong tries, applied at once), then the rest of the help (never
 * leaves the phone, the camera light, where it is saved, §14.1). Where the Camera permission is off, a card says no
 * photo is taken and offers to ask (here, never on the unlock screen). The same in every area (T5). A window of the
 * app, so it inherits FLAG_SECURE.
 *
 * @param after the current choice: 0 for off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IntruderPhotoSheet(
    after: Int,
    onChoose: (Int) -> Unit,
    cameraAllowed: Boolean,
    onAllowCamera: () -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var details by remember { mutableStateOf(false) }
    VaultSheet(onDismiss = onClose, title = IntruderPhoto.SHEET_TITLE) {
        // P26.4 (M13): one line, then the choice; the two caveats that matter stay in view, the rest folds away.
        Text(IntruderPhoto.SHORT, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        // The one radio list (M2); no second "Off". It applies at once and stays open, so the camera card can show.
        if (emberUi()) {
            // Ember's selection list (skill 26): the chosen count in the link colour with a check, no radio.
            val c = Ember.colors
            Column(Modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1).selectableGroup()) {
                for (n in intruderChoices()) {
                    val picked = n == after
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = picked, role = Role.RadioButton, onClick = { if (n != after) onChoose(n) })
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(IntruderPhoto.choiceLabel(n), style = Ember.type.body, color = if (picked) c.link else c.textPrimary, modifier = Modifier.weight(1f))
                        if (picked) androidx.compose.material3.Icon(VaultIcons.Check, contentDescription = null, tint = c.link, modifier = Modifier.size(22.dp))
                    }
                }
            }
        } else ListGroup(Modifier.selectableGroup()) {
            for (n in intruderChoices()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceContainer)
                        .selectable(selected = n == after, role = Role.RadioButton, onClick = { if (n != after) onChoose(n) })
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = n == after, onClick = null)
                    Spacer(Modifier.size(12.dp))
                    Text(IntruderPhoto.choiceLabel(n), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (after != 0 && !cameraAllowed) {
            NoticeCard(
                IntruderPhoto.CAMERA_OFF,
                tone = Tone.WARN,
                icon = VaultIcons.PhotoCamera,
                action = { VaultTextButton(onClick = onAllowCamera) { Text(IntruderPhoto.ALLOW_CAMERA) } },
                modifier = Modifier.padding(top = 14.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        for (line in IntruderPhoto.CAVEATS) {
            Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        }
        // P26.10 (B9): Done sits above the folding help, so it stays in reach when "How it works" opens.
        Spacer(Modifier.height(6.dp))
        PrimaryAction("Done", onClose)
        VaultTextButton(onClick = { details = !details }) { Text(if (details) "Hide how it works" else "How it works") }
        if (details) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (line in IntruderPhoto.HELP) {
                    Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}
