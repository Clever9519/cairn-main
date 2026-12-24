package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.protection.LockedShortcut
import com.cairnlabs.core.protection.ShortcutPinFlow
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The words of the "added" sheet (P23.5; one Camera shortcut since P23.9). The post-setup shortcuts page is gone
 * (P24.5): the shortcut is offered on setup's sheet ([SetupShortcutText]), then from Get started and Vault settings.
 */
internal object ShortcutText {
    const val DONE = "Done"
    const val ADDED_TITLE = "Shortcut added to your home screen"
    const val ADDED_BODY = "Tap it any time. Your vault stays locked; only you can see what you saved."
    const val GOT_IT = "Got it"
}

/** P24.5 (plan F2, F3.4): the Camera shortcut sheet after the Private camera value page, the prototype's words. */
internal object SetupShortcutText {
    const val TITLE = "Add Camera to your home screen"
    const val BODY = "One tap opens the camera, without unlocking your vault."
    val TICKS = listOf(
        "Photos, videos and scans go straight into your vault",
        "They never show up in your gallery",
        "Your vault stays locked the whole time",
    )
    const val NOTE = "It starts working once your vault is set up."
    const val ADD = "Add Camera to home screen"
    const val SKIP = "Skip"
}

/** P23.5: the chip on the "Stays yours" value page (VAULT_FORMAT: 256-bit keys). */
internal const val ENCRYPTION_CHIP = "256-bit encryption, on this phone"

internal fun shortcutIcon(shortcut: LockedShortcut): ImageVector = when (shortcut) {
    LockedShortcut.CAPTURE -> VaultIcons.PhotoCamera
    LockedShortcut.SCAN -> VaultIcons.DocumentScanner
    LockedShortcut.RECORD -> VaultIcons.Mic
}

/** How long to wait for the launcher's question to take the window before taking it that none will come. */
private const val QUESTION_APPEARS_MS = 1_500L

/** A moment after the app is back in front, so the launcher has finished with the last question. */
private const val AFTER_QUESTION_MS = 300L

/**
 * P23.5: while a launcher question is out, waits for it to go (the window loses focus and gets it back, or never
 * loses it), then asks the next. Leaving the app for it would lock the vault and end this with the screen.
 */
@Composable
internal fun PinAnswerWatch(flow: ShortcutPinFlow) {
    val window = LocalWindowInfo.current
    val asking = flow.asking
    LaunchedEffect(flow, asking) {
        if (asking == null) return@LaunchedEffect
        val taken = withTimeoutOrNull(QUESTION_APPEARS_MS) { snapshotFlow { window.isWindowFocused }.first { !it } }
        if (taken != null) snapshotFlow { window.isWindowFocused }.first { it }
        delay(AFTER_QUESTION_MS)
        flow.answered()
    }
}

/** The value page after which setup offers the Camera shortcut: How it works (P31), which shows the camera. */
internal val SHORTCUT_AFTER_PAGE: Int = VALUE_PAGES.indexOfFirst { it.scene == ValueScene.HOW }

/**
 * P24.5 (plan F3.4): setup's Camera shortcut. Offered as the owner goes past the How it works page (Next or a swipe;
 * Skip goes straight to the picker), once; the launcher's question is watched; its outcome needs no sheet of its own
 * (Get started ticks itself from the phone once the vault exists). No vault exists yet, so no grace is involved.
 */
@Composable
internal fun SetupShortcut(flow: SetupFlow) {
    val page = flow.welcomePage
    LaunchedEffect(page) {
        if (SHORTCUT_AFTER_PAGE >= 0 && page > SHORTCUT_AFTER_PAGE) flow.offerShortcut()
    }
    val pins = flow.shortcutPins
    if (pins != null) {
        PinAnswerWatch(pins)
        val added = pins.added
        LaunchedEffect(added) { if (added != null) pins.dismiss() }
    }
    if (flow.shortcutAsk) SetupShortcutSheet(onAdd = flow::addShortcut, onSkip = flow::skipShortcut)
}

@Composable
private fun SetupShortcutSheet(onAdd: () -> Unit, onSkip: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    VaultSheet(onDismiss = onSkip) {
        Box(Modifier.size(52.dp).background(Brand.Gradient, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            Icon(VaultIcons.PhotoCamera, contentDescription = null, tint = Brand.OnEmber, modifier = Modifier.size(24.dp))
        }
        Text(
            SetupShortcutText.TITLE,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 14.dp, bottom = 4.dp).semantics { heading() },
        )
        Text(SetupShortcutText.BODY, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (line in SetupShortcutText.TICKS) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Ember: the ticks take the text colour; coral stays for the one accent (the shortcut's own icon above).
                    Icon(VaultIcons.Check, contentDescription = null, tint = if (emberUi()) Ember.colors.textPrimary else scheme.primary, modifier = Modifier.size(18.dp))
                    Text(line, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(SetupShortcutText.NOTE, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        PrimaryAction(SetupShortcutText.ADD, onAdd, Modifier.fillMaxWidth(), icon = VaultIcons.PhotoCamera)
        QuietAction(SetupShortcutText.SKIP, onSkip, Modifier.fillMaxWidth())
    }
}

/** "Shortcut added to your home screen": what was added, and what it does. */
@Composable
internal fun ShortcutsAddedSheet(added: List<LockedShortcut>, onDone: () -> Unit) {
    VaultSheet(onDismiss = onDone) {
        AccentDone()
        Text(
            ShortcutText.ADDED_TITLE,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp).semantics { heading() },
        )
        Text(
            ShortcutText.ADDED_BODY,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        for (s in added) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).background(Brand.Gradient, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                    Icon(shortcutIcon(s), contentDescription = null, tint = Brand.OnEmber, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(s.label, style = MaterialTheme.typography.titleSmall)
                    Text(s.addedDetail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        PrimaryAction(ShortcutText.GOT_IT, onDone)
    }
}

@Composable
private fun ColumnScope.AccentDone() {
    val ok = if (emberUi()) Ember.colors.success else LocalVaultAccents.current.ok
    Row(
        Modifier.align(Alignment.Start).background(ok.copy(alpha = 0.12f), CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(VaultIcons.Check, contentDescription = null, tint = ok, modifier = Modifier.size(14.dp))
        Text(ShortcutText.DONE, style = MaterialTheme.typography.labelMedium, color = ok)
    }
}
