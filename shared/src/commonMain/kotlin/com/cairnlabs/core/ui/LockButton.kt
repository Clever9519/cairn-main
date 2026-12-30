package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberBarCircle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale

/**
 * The Lock button of the top bars (Photos, Audio, Files, Notes, and the Vault tab since P21.3). A tap locks;
 * it shrinks while pressed (P21.1), and the screen is gone in the frame the lock lands. **A long press is
 * lockdown** (P15.3, plan D5): it locks and turns fingerprint unlock off, with one short vibration
 * and nothing on screen. The long press is named for screen readers only, as an action on the
 * button, so TalkBack users have it too.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LockButton(onLock: () -> Unit, onLockdown: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier
            .size(48.dp)
            .pressScale()
            // Ember: in a top bar, the same floating circle as the other buttons (components.md 1).
            .emberBarCircle()
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onClick = onLock,
                onLongClickLabel = LOCKDOWN_ACTION_LABEL,
                // Compose already gives a long-press pulse by default; ours is the only one (review M2).
                hapticFeedbackEnabled = false,
                onLongClick = {
                    // One short vibration the owner feels; nothing on screen names what happened.
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLockdown()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(VaultIcons.Lock, contentDescription = "Lock")
    }
}

/**
 * P25.3: the place of the ⋮ on a tab with no menu (Audio, Notes, the Vault tab), so the Lock button sits at the same
 * spot on every tab. Empty and not focusable: a screen reader skips it.
 */
@Composable
internal fun MoreSlot() {
    Box(Modifier.size(48.dp))
}

/**
 * P26.4 (audit H9): opens the Vault tab, or the new look's left menu, where the settings are. Every tab's ⋮ ends with
 * "Settings", so the way to a setting is one look. Null where there is nothing to open (tests, the Vault tab itself).
 */
internal val LocalOpenSettings = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/** The ⋮ entry that goes with it: "Settings", or an entry with no action (the menu leaves it out). The new look has a button for it ([EmberSettingsButton]). */
@Composable
internal fun settingsEntry(): Pair<String, (() -> Unit)?> = "Settings" to LocalOpenSettings.current.takeUnless { com.cairnlabs.core.ui.ember.emberUi() }

/** What a screen reader offers for the long press. */
internal val LOCKDOWN_ACTION_LABEL get() = "Lock and turn off ${com.cairnlabs.core.unlock.BiometricWords.now.unlockInText}"
