package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.cairnlabs.core.ui.theme.pressScale

/*
 * Material's buttons with the press scale (P21.9: every button shrinks a little while pressed). Screens use these, not
 * Material's own (`MotionAccessSourceTest`). Each keeps Material's 48 dp touch target, so don't size one below it.
 * The exception is the keys that type a secret (the PIN keys in SecretPads.kt, the word keypad in PhraseKeypad.kt):
 * they gain no motion (DESIGN.md principle 4).
 */

/** A round icon button. Its icon needs a content description: it is all a screen reader has. */
@Composable
internal fun VaultIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        shapes = IconButtonDefaults.shapes(),
        modifier = Modifier.pressScale(enabled).then(modifier),
        enabled = enabled,
        colors = colors,
        content = content,
    )
}

/** A filled round icon button (play and pause, pause while recording). */
@Composable
internal fun VaultFilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(),
    content: @Composable () -> Unit,
) {
    FilledIconButton(onClick = onClick, modifier = Modifier.pressScale(enabled).then(modifier), enabled = enabled, colors = colors, content = content)
}

/** A text button, in a bar, a card or a row. */
@Composable
internal fun VaultTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.pressScale(enabled).then(modifier),
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        content = content,
    )
}

/** A small tonal button. */
@Composable
internal fun VaultTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.pressScale(enabled).then(modifier),
        enabled = enabled,
        colors = colors,
        content = content,
    )
}

/** A filled Ember button in a bar (Save in the photo editor). A screen's one main action is [PrimaryAction]. */
@Composable
internal fun VaultButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Button(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = Modifier.pressScale(enabled).then(modifier), enabled = enabled, content = content)
}
